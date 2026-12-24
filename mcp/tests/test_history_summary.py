"""A context with its older weeks summarised, as the app exports it (HistorySummaryTest). Run: python -m unittest discover -s mcp/tests"""
import copy
import importlib.util
import json
import os
import tempfile
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
spec = importlib.util.spec_from_file_location("auto_gym_mcp", os.path.join(ROOT, "mcp", "auto_gym_mcp.py"))
mcp = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mcp)
# Four trained weeks of one program: weeks 1 and 2 are summarised, 3 and 4 are complete, and week 5 is the next one.
with open(os.path.join(ROOT, "mcp", "examples", "training-context-summarised.json"), encoding="utf-8") as f:
    EXPORTED = json.load(f)
PROGRAM = "ciclo-1"


class HistorySummaryTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.path = os.path.join(self.folder.name, "context.json")
        self.data = copy.deepcopy(EXPORTED)
        self.server = mcp.Server(self.path, os.path.join(self.folder.name, "outbox"))

    def tearDown(self):
        self.folder.cleanup()

    def call(self, name, args=None):
        with open(self.path, "w", encoding="utf-8") as f:
            json.dump(self.data, f, ensure_ascii=False)
        return self.server.call(name, args)

    def refused(self, message, name, args=None):
        with self.assertRaises(mcp.ToolError) as e:
            self.call(name, args)
        self.assertIn(message, str(e.exception))

    def proposal(self, prefix="c1-s5", **overrides):
        brief = self.data["context"]["nextWeeks"][0]
        week = {"id": prefix, "name": "Semana 5", "version": 1, "days": [{"id": f"{prefix}-A", "name": "Día A", "exercises": [
            {"id": f"{prefix}-A-x", "exerciseId": "sentadilla-hack", "name": "Sentadilla hack", "sets": [
                {"id": f"{prefix}-A-x-1", "reps": 10, "rir": 2, "load": {"value": 62.5, "unit": "KG", "basis": "TOTAL"}, "restSeconds": 105}]}]}]}
        return {"proposalId": "p", "version": 1, "programId": PROGRAM, "blockId": brief["blockId"], "week": week, "differences": ["x"], "reasons": ["x"], **overrides}

    def test_the_summary_reaches_the_agent_as_exported(self):
        self.assertEqual(3, self.data["schemaVersion"])
        self.assertEqual(self.data, self.call("get_training_context"))
        self.assertEqual(["c1-s1", "c1-s2"], [w["weekId"] for w in self.data["context"]["historySummary"]["weeks"]])
        description = next(t for t in self.server.TOOLS if t["name"] == "get_training_context")["description"]
        self.assertIn("not missing data", description)

    def test_the_brief_finds_its_weeks_although_the_program_does_not_carry_all(self):
        # Week 4 is the second one the program carries: its position is not its number.
        self.assertEqual(["c1-s3", "c1-s4"], [w["id"] for b in self.data["context"]["programs"][0]["blocks"] for w in b["weeks"]])
        result = self.call("get_next_week_brief", {"programId": PROGRAM})
        self.assertEqual((4, "c1-s4", 4), (result["referenceWeek"]["number"], result["referenceWeek"]["plan"]["id"], len(result["referenceWeek"]["sessions"])))
        self.assertEqual((3, "c1-s3", 4), (result["previousWeek"]["number"], result["previousWeek"]["plan"]["id"], len(result["previousWeek"]["sessions"])))
        self.assertEqual({"completeWeeks", "from", "to", "message"}, set(result["historySummary"]))

    def test_a_proposal_cannot_take_the_ids_of_a_summarised_week(self):
        for taken in ("c1-s1", "c1-s2", "c1-s3"):
            self.refused("reutiliza IDs guardados", "create_week_proposal", self.proposal(taken))
        # Week 1 is summarised; week 15 only looks like it.
        for new in ("c1-s5", "c1-s15"):
            self.assertEqual("pendiente", self.call("create_week_proposal", self.proposal(new))["status"])

    def test_a_program_that_is_only_in_the_summary_still_takes_proposals(self):
        context = self.data["context"]
        old = {"id": "viejo", "name": "Viejo", "blocks": [{"id": "viejo-b1", "name": "Base", "weeks": 3}]}
        context["historySummary"]["programs"].append(old)
        self.assertEqual("pendiente", self.call("create_week_proposal", self.proposal(programId="viejo", blockId="viejo-b1"))["status"])
        self.refused("no existe en ese programa", "create_week_proposal", self.proposal(programId="viejo", blockId="otro"))
        self.refused("no está en el contexto", "create_week_proposal", self.proposal(programId="desconocido", blockId="viejo-b1"))

    def test_the_version_and_the_summary_go_together(self):
        for version, message in ((2, "historial resumido"), (4, "de una versión que este servidor conozca")):
            self.data["schemaVersion"] = version
            self.refused(message, "get_training_context")
        self.data["schemaVersion"] = 3
        del self.data["context"]["historySummary"]
        self.refused("historial resumido", "get_training_context")


if __name__ == "__main__":
    unittest.main()
