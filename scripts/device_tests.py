#!/usr/bin/env python3
"""Runs the app's device tests one class at a time, each on its own clean install (docs/DEVICE_TESTS.md).

  plan     finds the test classes in the sources and splits them into shards of similar length
  run      runs classes on one emulator and records what happened to each test
  summary  joins the results of every shard; succeeds only if every class ran and nothing failed

Used by .github/workflows/device-tests.yml. `run` REMOVES the installed app and empties Downloads: it has only been used on the
emulators of that workflow.
"""
import argparse
import json
import os
import pathlib
import re
import subprocess
import sys
import threading
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
SOURCES = ROOT / "app/src/androidTest/java"
# Seconds each class took on GitHub, only to balance the shards: a class that is missing here still runs.
DURATIONS = ROOT / "scripts/device_test_seconds.json"
APP = "com.example.workoutpoc"
QA_APP = APP + ".ci.exchangeqa"
RUNNER = "androidx.test.runner.AndroidJUnitRunner"
FRESH = APP + ".ExchangeFreshInstallTest"
EXPORTER = APP + ".ExchangeDeviceTest"
CLASS_TIMEOUT = 600
STATUS = {0: "passed", -1: "failed", -2: "failed", -3: "skipped", -4: "skipped"}


def find_classes():
    """Every top-level class with a @Test. A file with tests and no class would be a test nobody runs: stop there."""
    found = []
    for path in sorted(SOURCES.rglob("*.kt")):
        text = path.read_text(encoding="utf-8")
        if not re.search(r"^\s*@Test\b", text, re.M):
            continue
        package = re.search(r"^package ([\w.]+)", text, re.M).group(1)
        starts = [(m.start(), m.group(1)) for m in re.finditer(r"^(?:(?:internal|open|public) )*class (\w+)", text, re.M)]
        ends = [start for start, _ in starts[1:]] + [len(text)]
        names = [f"{package}.{name}" for (start, name), end in zip(starts, ends) if re.search(r"^\s*@Test\b", text[start:end], re.M)]
        if not names:
            raise SystemExit(f"{path} has tests but no top-level class was found")
        found += names
    return found


def select(classes, wanted):
    """Classes named in [wanted] (separated by commas or spaces, with or without package); all when it is empty."""
    names = [name for name in re.split(r"[\s,]+", wanted.strip()) if name]
    if not names:
        return classes
    chosen = []
    for name in names:
        matches = [c for c in classes if name in (c, c.rsplit(".", 1)[1])]
        if not matches:
            raise SystemExit("There is no such device test class. Known classes: " + " ".join(c.rsplit(".", 1)[1] for c in classes))
        chosen += matches
    return [c for c in classes if c in chosen]


def split(classes, count, seconds):
    """Longest first into the emptiest shard. The fresh install check needs the file its exporter leaves: they stay together."""
    usual = sorted(seconds.values())[len(seconds) // 2] if seconds else 60
    cost = lambda name: seconds.get(name.rsplit(".", 1)[1], usual)
    units = [[c] for c in classes if c != FRESH]
    if FRESH in classes:
        units = [u for u in units if u != [EXPORTER]] + [[EXPORTER, FRESH]]
    shards = [[0, []] for _ in range(min(count, len(units)))]
    for unit in sorted(units, key=lambda u: (-sum(map(cost, u)), u)):
        shard = min(shards, key=lambda s: s[0])
        shard[0] += sum(map(cost, unit))
        shard[1] += unit
    return shards


def plan(args):
    seconds = json.loads(DURATIONS.read_text(encoding="utf-8")) if DURATIONS.exists() else {}
    classes = select(find_classes(), os.environ.get("CLASSES", ""))
    shards = split(classes, args.shards, seconds)
    for number, (total, names) in enumerate(shards, 1):
        print(f"Shard {number}: about {total} s: " + " ".join(n.rsplit(".", 1)[1] for n in names))
    planned = [name for _, names in shards for name in names]
    matrix = {"include": [{"shard": number, "classes": ",".join(names)} for number, (_, names) in enumerate(shards, 1)]}
    output = f"matrix={json.dumps(matrix)}\nclasses={','.join(planned)}\n"
    if "GITHUB_OUTPUT" in os.environ:
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as file:
            file.write(output)
    else:
        print(output)


class Report:
    """Reads the output of `am instrument -r`: which tests ran, how each one ended and how long it took."""

    def __init__(self):
        self.tests, self.expected, self.finished, self.problem = [], 0, False, None
        self._values, self._key, self._started = {}, None, None

    def feed(self, line, now):
        if line.startswith("INSTRUMENTATION_STATUS: "):
            self._key, _, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            self._values[self._key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            self._end(int(line.split(": ")[1]), now)
        elif line.startswith("INSTRUMENTATION_CODE: "):
            self._key, self.finished = None, True
        elif line.startswith(("INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED", "INSTRUMENTATION_RESULT: shortMsg", "INSTRUMENTATION_RESULT: longMsg")):
            self._key, self.problem = None, self.problem or line.strip()
        elif line.startswith("INSTRUMENTATION_"):
            self._key = None
        elif self._key:
            self._values[self._key] += "\n" + line

    def _end(self, code, now):
        values, self._values, self._key = self._values, {}, None
        self.expected = int(values.get("numtests", self.expected))
        if code == 1:
            self._started = (values["test"], now)
        elif code in STATUS and "test" in values:
            began = self._started[1] if self._started and self._started[0] == values["test"] else now
            self._started = None
            self.tests.append({"name": values["test"], "status": STATUS[code], "seconds": round(now - began, 1),
                               "detail": values.get("stack", "").strip()})

    def close(self, now):
        """A test that never reported its end, or fewer tests than announced, is a failure and not a shorter class."""
        if self._started:
            self.tests.append({"name": self._started[0], "status": "failed", "seconds": round(now - self._started[1], 1),
                               "detail": self.problem or "The test did not finish"})
            self._started = None
        if not self.problem and (not self.finished or len(self.tests) != self.expected or not self.tests):
            self.problem = f"{len(self.tests)} of {self.expected} tests reported a result"
        elif self.problem and all(t["status"] != "failed" for t in self.tests):
            pass  # the class failed outside its tests; summary() shows the problem itself


def outcome(entry):
    if entry.get("problem") or any(t["status"] == "failed" for t in entry["tests"]):
        return "failed"
    if all(t["status"] == "skipped" for t in entry["tests"]):
        return "skipped"
    return "passed"


class Device:
    def __init__(self, serial, apks, output):
        self.base = ["adb", "-s", serial]
        self.apks, self.output = pathlib.Path(apks), pathlib.Path(output)

    def adb(self, *command, check=True, timeout=120):
        done = subprocess.run([*self.base, *command], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout)
        if check and done.returncode:
            raise RuntimeError(f"adb {' '.join(command)}: {(done.stdout + done.stderr).strip()}")
        return done.stdout.strip()

    def clean(self, keep_downloads):
        for package in (APP, QA_APP):
            for name in (package, package + ".test"):
                self.adb("uninstall", name, check=False)
        if not keep_downloads:
            self.adb("shell", "rm -rf /sdcard/Download/*")
        self.adb("shell", "input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; cmd statusbar collapse; input keyevent KEYCODE_HOME")

    def install(self, prefix):
        for name in (f"{prefix}.apk", f"{prefix}-androidTest.apk"):
            self.adb("install", "-t", str(self.apks / name), timeout=300)

    def run_class(self, name):
        """Clean install, then the class. Whatever goes wrong ends up in its entry, so the next class still runs."""
        short, began = name.rsplit(".", 1)[1], time.monotonic()
        folder, report, extra, package = self.output / "failures" / short, Report(), [], APP
        folder.mkdir(parents=True, exist_ok=True)
        try:
            self.clean(keep_downloads=name == FRESH)
            if name == FRESH:
                exported = [f for f in self.adb("shell", "ls /sdcard/Download").split() if re.fullmatch(r"ent-02-export-\d+\.json", f)]
                if not exported:
                    raise RuntimeError(f"{EXPORTER} left no exported file to import")
                package, extra = QA_APP, ["-e", "exchangeExportFile", exported[-1]]
            self.install("exchangeqa" if package == QA_APP else "app")
            self.adb("logcat", "-c", check=False)
            with open(folder / "logcat.txt", "wb") as log:
                logcat = subprocess.Popen([*self.base, "logcat", "-v", "threadtime"], stdout=log, stderr=subprocess.STDOUT)
                try:
                    self.instrument(name, package, extra, report, folder)
                finally:
                    logcat.terminate(); logcat.wait()
        except (RuntimeError, subprocess.TimeoutExpired) as error:
            report.problem = report.problem or str(error)
        entry = {"class": name, "tests": report.tests, "problem": report.problem, "seconds": round(time.monotonic() - began)}
        if outcome(entry) == "failed":
            self.evidence(package, folder)
        else:
            for file in folder.iterdir():
                file.unlink()
            folder.rmdir()
        return entry

    def instrument(self, name, package, extra, report, folder):
        command = [*self.base, "shell", "am", "instrument", "-w", "-r", "-e", "class", name,
                   "-e", "runnerBuilder", APP + ".FailureScreenshotBuilder", *extra, f"{package}.test/{RUNNER}"]
        process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
        late = threading.Timer(CLASS_TIMEOUT, process.kill)
        late.start()
        try:
            with open(folder / "instrumentation.txt", "w", encoding="utf-8") as log:
                for line in process.stdout:
                    log.write(line)
                    report.feed(line.rstrip("\r\n"), time.monotonic())
            process.wait()
        finally:
            if not late.is_alive():
                report.problem = f"Stopped after {CLASS_TIMEOUT} s"
                self.adb("shell", "am", "force-stop", package, check=False)
            late.cancel()
        report.close(time.monotonic())

    def evidence(self, package, folder):
        try:
            with open(folder / "screen-after.png", "wb") as image:
                subprocess.run([*self.base, "exec-out", "screencap", "-p"], stdout=image, timeout=60)
            self.adb("pull", f"/sdcard/Android/data/{package}/files/device-test-failures", str(folder), check=False)
        except subprocess.TimeoutExpired as error:
            print(f"No evidence: {error}")


def run(args):
    if not args.serial.startswith("emulator-"):
        raise SystemExit("Only for emulators: each class starts by removing the installed app and its data")
    output = pathlib.Path(args.output)
    output.mkdir(parents=True, exist_ok=True)
    device, entries = Device(args.serial, args.apks, output), []
    for name in args.classes.split(","):
        entry = device.run_class(name)
        entry["shard"] = args.shard
        entries.append(entry)
        # Written after each class: if the emulator dies, what did run is still reported.
        (output / f"results-{args.shard}.json").write_text(json.dumps(entries, indent=1), encoding="utf-8")
        counts = count(entry)
        print(f"{outcome(entry):8} {name.rsplit('.', 1)[1]} ({entry['seconds']} s): "
              f"{counts['passed']} passed, {counts['failed']} failed, {counts['skipped']} skipped", flush=True)
        for test in entry["tests"]:
            if test["status"] != "passed":
                print(f"  {test['status']}: {test['name']}\n    " + "\n    ".join(test["detail"].splitlines()[:12]), flush=True)
        if entry["problem"]:
            print(f"  {entry['problem']}", flush=True)
    sys.exit(any(outcome(entry) == "failed" for entry in entries))


def count(entry):
    return {status: sum(t["status"] == status for t in entry["tests"]) for status in ("passed", "failed", "skipped")}


def reason(detail):
    """The first line of a stack trace, without the exception's name."""
    line = detail.splitlines()[0] if detail else "No reason given"
    return re.sub(r"^[\w.$]+(?:Exception|Error|Failure):\s*", "", line)[:300]


def summarize(planned, entries):
    """The summary in Markdown, and whether the run is green: every planned class ran and nothing failed."""
    results = {entry["class"]: entry for entry in entries}
    rows, notes, green, totals = [], [], True, {"passed": 0, "failed": 0, "skipped": 0}
    marks = {"passed": "✅ passed", "failed": "❌ failed", "skipped": "⚠️ skipped", "missing": "❌ not run"}
    code = lambda text: "`" + text.replace("`", "'").replace("|", "¦") + "`"
    for name in planned:
        short, entry = name.rsplit(".", 1)[1], results.get(name)
        state = outcome(entry) if entry else "missing"
        green = green and state == "passed"
        counts = count(entry) if entry else {"passed": 0, "failed": 0, "skipped": 0}
        for status, number in counts.items():
            totals[status] += number
        rows.append(("missing failed skipped passed".split().index(state), short,
                     f"| {short} | {marks[state]} | {counts['passed']} | {counts['failed']} | {counts['skipped']} | "
                     f"{entry['seconds'] if entry else '–'} | {entry['shard'] if entry else '–'} |"))
        if not entry:
            notes.append(f"- **{short}** did not run: its shard stopped before it.")
            continue
        if entry["problem"]:
            notes.append(f"- **{short}** failed: {code(entry['problem'])}")
        notes += [f"- **{short}** · {t['name']} {t['status']}: {code(reason(t['detail']))}" for t in entry["tests"] if t["status"] != "passed"]
    text = [f"### Device tests: {'every class ran and passed' if green else 'NOT green'}",
            f"{len(planned)} classes, {totals['passed']} tests passed, {totals['failed']} failed, {totals['skipped']} skipped.", "",
            "| Class | Result | Passed | Failed | Skipped | Seconds | Shard |", "|---|---|--:|--:|--:|--:|--:|"]
    text += [row for _, _, row in sorted(rows)]
    if notes:
        text += ["", *sorted(notes)]
    if not green:
        text += ["", "The output, logcat and screenshots of each failed class are in the run's `failures-<shard>` artifacts."]
    return "\n".join(text) + "\n", green


def summary(args):
    entries = [entry for path in sorted(pathlib.Path(args.results).rglob("results-*.json")) for entry in json.loads(path.read_text(encoding="utf-8"))]
    text, green = summarize([name for name in os.environ["PLANNED"].split(",") if name], entries)
    print(text)
    if "GITHUB_STEP_SUMMARY" in os.environ:
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as file:
            file.write(text)
    # Ready to replace DURATIONS when the shards drift apart.
    print(json.dumps({e["class"].rsplit(".", 1)[1]: e["seconds"] for e in sorted(entries, key=lambda e: e["class"])}, indent=2))
    sys.exit(not green)


def main():
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(required=True)
    planner = commands.add_parser("plan")
    planner.add_argument("--shards", type=int, required=True)
    planner.set_defaults(action=plan)
    runner = commands.add_parser("run")
    runner.add_argument("--serial", required=True)
    runner.add_argument("--classes", required=True)
    runner.add_argument("--apks", required=True)
    runner.add_argument("--output", required=True)
    runner.add_argument("--shard", type=int, default=1)
    runner.set_defaults(action=run)
    joiner = commands.add_parser("summary")
    joiner.add_argument("--results", required=True)
    joiner.set_defaults(action=summary)
    args = parser.parse_args()
    args.action(args)


if __name__ == "__main__":
    main()
