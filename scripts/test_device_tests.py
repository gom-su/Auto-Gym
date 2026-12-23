import importlib.util
import pathlib
import unittest

spec = importlib.util.spec_from_file_location("device_tests", pathlib.Path(__file__).with_name("device_tests.py"))
device_tests = importlib.util.module_from_spec(spec)
spec.loader.exec_module(device_tests)

APP = device_tests.APP


def report(output, seconds=1.0):
    result = device_tests.Report()
    for number, line in enumerate(output.strip("\n").splitlines()):
        result.feed(line, number * seconds)
    result.close(100.0)
    return {"class": f"{APP}.Fictional", "shard": 1, "seconds": 9, "tests": result.tests, "problem": result.problem}


def test_case(name, code, extra="", total=1):
    values = f"INSTRUMENTATION_STATUS: class={APP}.Fictional\nINSTRUMENTATION_STATUS: numtests={total}\nINSTRUMENTATION_STATUS: test={name}\n"
    return f"{values}INSTRUMENTATION_STATUS_CODE: 1\n{extra}{values}INSTRUMENTATION_STATUS_CODE: {code}\n"


END = "INSTRUMENTATION_RESULT: stream=\n\nOK (1 test)\n\nINSTRUMENTATION_CODE: -1\n"


class ReportTest(unittest.TestCase):
    def test_a_passed_class(self):
        entry = report(test_case("first", 0, total=2) + test_case("second", 0, total=2) + END)
        self.assertEqual("passed", device_tests.outcome(entry))
        self.assertEqual(["first", "second"], [t["name"] for t in entry["tests"]])

    def test_a_failure_keeps_its_whole_stack(self):
        entry = report(test_case("broken", -2, "INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: Missing: Hoy\n\tat Fictional.kt:3\n") + END)
        self.assertEqual("failed", device_tests.outcome(entry))
        self.assertEqual("java.lang.AssertionError: Missing: Hoy\n\tat Fictional.kt:3", entry["tests"][0]["detail"])
        self.assertEqual("Missing: Hoy", device_tests.reason(entry["tests"][0]["detail"]))

    def test_a_class_that_only_skips_is_not_passed(self):
        skipped = "INSTRUMENTATION_STATUS: stack=org.junit.AssumptionViolatedException: Another plan is active\n"
        self.assertEqual("skipped", device_tests.outcome(report(test_case("one", -4, skipped) + END)))
        self.assertEqual("passed", device_tests.outcome(report(test_case("one", -4, skipped, 2) + test_case("two", 0, total=2) + END)))

    def test_a_crash_a_missing_test_and_no_tests_are_failures(self):
        started = test_case("crashes", 0).split("INSTRUMENTATION_STATUS_CODE: 1\n")[0] + "INSTRUMENTATION_STATUS_CODE: 1\n"
        crash = report(started + "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n")
        self.assertEqual(("failed", "crashes"), (device_tests.outcome(crash), crash["tests"][0]["name"]))
        self.assertIn("Process crashed", crash["problem"])
        self.assertEqual("failed", device_tests.outcome(report(test_case("only", 0, total=2) + END)))
        self.assertEqual("failed", device_tests.outcome(report("INSTRUMENTATION_RESULT: stream=\n\nOK (0 tests)\n\nINSTRUMENTATION_CODE: -1")))


class PlanTest(unittest.TestCase):
    def test_every_file_with_tests_is_planned(self):
        files = [p for p in device_tests.SOURCES.rglob("*.kt") if "@Test fun" in p.read_text(encoding="utf-8")]
        self.assertGreaterEqual(len(device_tests.find_classes()), len(files))

    def test_shards_hold_each_class_once_and_the_import_follows_its_export(self):
        classes = device_tests.find_classes()
        shards = [names for _, names in device_tests.split(classes, 6, {"WorkoutDeviceTest": 500})]
        self.assertEqual(sorted(classes), sorted(name for names in shards for name in names))
        together = next(names for names in shards if device_tests.FRESH in names)
        self.assertEqual(together.index(device_tests.EXPORTER) + 1, together.index(device_tests.FRESH))

    def test_the_filter_takes_names_with_or_without_package_and_rejects_others(self):
        classes = [f"{APP}.A", f"{APP}.B", f"{APP}.C"]
        self.assertEqual([f"{APP}.A", f"{APP}.C"], device_tests.select(classes, f" C, {APP}.A"))
        self.assertEqual(classes, device_tests.select(classes, ""))
        with self.assertRaises(SystemExit):
            device_tests.select(classes, "A; echo")


class SummaryTest(unittest.TestCase):
    def test_a_class_without_result_or_only_skipped_is_not_green(self):
        passed = report(test_case("fine", 0) + END)
        self.assertTrue(device_tests.summarize([passed["class"]], [passed])[1])
        text, green = device_tests.summarize([passed["class"], f"{APP}.Lost"], [passed])
        self.assertFalse(green)
        self.assertIn("| Lost | ❌ not run |", text)
        skipped = report(test_case("one", -4, "INSTRUMENTATION_STATUS: stack=org.junit.AssumptionViolatedException: needs a watch\n") + END)
        text, green = device_tests.summarize([skipped["class"]], [skipped])
        self.assertFalse(green)
        self.assertIn("needs a watch", text)


if __name__ == "__main__":
    unittest.main()
