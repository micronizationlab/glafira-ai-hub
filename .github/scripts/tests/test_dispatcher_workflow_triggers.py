from pathlib import Path
import re
import unittest


WORKFLOW = (
    Path(__file__).resolve().parents[2]
    / "workflows"
    / "glafira-project-dispatcher.yml"
)


class DispatcherWorkflowTriggerTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.workflow = WORKFLOW.read_text(encoding="utf-8")

    def test_push_trigger_includes_main(self):
        match = re.search(
            r"(?ms)^  push:\n(.*?)(?=^  [a-zA-Z_][a-zA-Z0-9_-]*:|\Z)",
            self.workflow,
        )
        self.assertIsNotNone(match, "Dispatcher push trigger is missing")
        self.assertRegex(
            match.group(1),
            r"(?m)^\s+- main\s*$",
            "Dispatcher must run after pushes to main",
        )

    def test_pull_request_trigger_includes_closed(self):
        match = re.search(
            r"(?ms)^  pull_request:\n(.*?)(?=^  [a-zA-Z_][a-zA-Z0-9_-]*:|\Z)",
            self.workflow,
        )
        self.assertIsNotNone(match, "Dispatcher pull_request trigger is missing")
        self.assertRegex(
            match.group(1),
            r"(?m)^\s+types:.*\bclosed\b",
            "Dispatcher must reconcile when a PR is closed or merged",
        )


if __name__ == "__main__":
    unittest.main()
