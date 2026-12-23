"""Size limits: the same packages the app takes (ExchangeSizeTest). Run: python -m unittest discover -s mcp/tests"""
import importlib.util
import json
import os
import tempfile
import time
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
spec = importlib.util.spec_from_file_location("auto_gym_mcp", os.path.join(ROOT, "mcp", "auto_gym_mcp.py"))
mcp = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mcp)
LIMIT = mcp.MAX_BYTES


def compact(data):
    return json.dumps(data, ensure_ascii=False, separators=(",", ":"))


def context(sessions=(), goals=()):
    return {"schemaVersion": 2, "type": "TrainingContext", "importId": "sized", "createdAt": "2026-12-23T12:00:00Z", "context": {
        "programs": [], "phase": None, "history": {"sessions": list(sessions)}, "rules": [], "goals": list(goals)}}


def history(sets):
    """Sessions of 25 sets, as the app exports them."""
    return [{"id": f"session-{s}", "sessionPlanId": f"day-{s}", "status": "COMPLETED", "startedAt": "2026-01-05T17:30:00Z", "endedAt": "2026-01-05T18:45:00Z",
             "notes": "Última repetición lenta, técnica estable.", "sets": [
                 {"id": f"session-{s}:{i}", "prescriptionId": f"day-{s}-sentadilla-{i}", "exerciseId": "sentadilla", "status": "COMPLETED", "reps": 10, "rir": 2,
                  "load": {"value": 62.5, "unit": "KG", "basis": "TOTAL"}, "completedAt": "2026-01-05T17:32:33.417Z", "notes": None} for i in range(25)],
             "cardio": [], "programId": "cycle"} for s in range(sets // 25)]


def sized(size):
    """A context whose content is exactly [size] bytes, accents included."""
    full = ["é" * 5000] * ((size - 1000) // 10_003)
    rest = size - len(compact(context(goals=full + ["x"])).encode()) + 1
    goals = full + (["x" * rest] if rest <= 10_000 else ["x" * 5000, "x" * (rest - 5003)])
    data = context(goals=goals)
    assert len(compact(data).encode()) == size
    return data


class ContextSizeTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.path = os.path.join(self.folder.name, "context.json")

    def tearDown(self):
        self.folder.cleanup()

    def load(self, text):
        with open(self.path, "wb") as f:
            f.write(text if isinstance(text, bytes) else text.encode("utf-8"))
        return mcp.load_context(self.path)

    def refused(self, text):
        with self.assertRaises(mcp.ToolError) as e:
            self.load(text)
        self.assertIn("Vuelve a exportarlo desde la app", str(e.exception))

    def test_a_long_history_is_read_however_it_is_laid_out(self):
        data = context(history(2_400))
        self.assertGreater(len(json.dumps(data, ensure_ascii=False, indent=4).encode()), LIMIT)
        for text in (compact(data), json.dumps(data, ensure_ascii=False, indent=2), json.dumps(data, ensure_ascii=False, indent=4)):
            self.assertEqual(data, self.load(text))

    def test_the_limit_is_the_content_and_not_the_layout(self):
        exact, over = sized(LIMIT), sized(LIMIT + 1)
        for indent in (None, 4):
            layout = {"separators": (",", ":")} if indent is None else {"indent": indent}
            self.assertEqual(exact, self.load(json.dumps(exact, ensure_ascii=False, **layout)))
            self.refused(json.dumps(over, ensure_ascii=False, **layout))

    def test_only_the_whitespace_between_tokens_is_free(self):
        # The same table as ExchangeSizeTest.
        for text, size in (("", 0), (" \t\r\n", 0), ('{ "a" : [ 1 , 2 ] }', 11), ('{"a b": " c "}', 13), ('"a\\" b" 1', 8), ('"\\\\" 1', 5),
                           ('"é €" \U0001F4AA', 12), ('"sin cerrar  ', 13), ("\u00a0", 2)):
            self.assertEqual(size, mcp.content_bytes(text.encode("utf-8")), text)

    def test_huge_or_hostile_files_are_refused_quickly(self):
        started = time.monotonic()
        self.refused(b" " * (mcp.MAX_TEXT_BYTES + 1))
        self.refused(b"[" * (LIMIT + 1))
        self.refused(b'"' + b'\\"' * LIMIT)
        self.refused(b'"\\' * LIMIT)
        self.assertLess(time.monotonic() - started, 20)

    def test_the_agent_and_the_outbox_get_the_compact_text(self):
        data = context(history(2_400))
        self.load(compact(data))
        server = mcp.Server(self.path, os.path.join(self.folder.name, "outbox"))
        reply = server.handle({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "get_training_context"}})
        self.assertEqual(compact(data), reply["result"]["content"][0]["text"])
        result = server._write("WeekProposal", "proposal", {"id": "p"})
        with open(result["file"], encoding="utf-8") as f:
            text = f.read()
        self.assertEqual(compact(json.loads(text)), text)

    def test_what_the_server_writes_fits_what_the_app_reads(self):
        outbox = os.path.join(self.folder.name, "outbox")
        self.load(compact(context()))
        key = "agk1.test." + "A" * 43
        for server in (mcp.Server(self.path, outbox), mcp.Server(self.path, outbox, key)):
            with self.assertRaises(mcp.ToolError) as e:
                server._write("WeekProposal", "proposal", {"reasons": ["x" * LIMIT]})
            self.assertIn("Acorta", str(e.exception))
        self.assertEqual([], os.listdir(outbox))


if __name__ == "__main__":
    unittest.main()
