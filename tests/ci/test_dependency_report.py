import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts" / "ci"))
import dependency_report as reporting


class ReportingTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.jar = self.root / "scanner.jar"
        self.jar.write_bytes(b"scanner")
        self.output = self.root / "report"
        self.output.mkdir()

    @staticmethod
    def capture(repo, output):
        (output / "module-000.json").write_text('{"fixture":"root"}', encoding="utf-8")
        (output / "module-001.json").write_text('{"fixture":"api"}', encoding="utf-8")
        return [{"module_path": ".", "tree": "module-000.json"},
                {"module_path": "services/api", "tree": "module-001.json"}]

    def generate(self, scanner_statuses, snapshot="fresh"):
        def acquire(output, **kwargs):
            if snapshot == "invalid":
                raise ValueError("invalid archive")
            (output / "advisories").mkdir()
            return {"status": snapshot, "sha256": "d" * 64}

        def scanner(command, **kwargs):
            outcome = next(scanner_statuses)
            if snapshot in {"invalid", "stale"}:
                self.assertNotIn("--advisories", command)
                report = None
            else:
                self.assertIn("--fail-on-match", command)
                if outcome == "io":
                    return subprocess.CompletedProcess(command, 2, b"", b"unable to read inventory")
                report = {
                    "findings": [{"advisoryId": "TEST"}] if "match" in outcome else [],
                    "warnings": ["unsupported range"] if "partial" in outcome else [],
                }
            code = 3 if "match" in outcome else 4 if "partial" in outcome else 0
            content = {"inventory": {"dependencies": [{"coordinate": {}}]}, "advisories": report}
            return subprocess.CompletedProcess(command, code, json.dumps(content).encode(), b"")

        with (patch.object(reporting, "tool_output", side_effect=["revision", "", "", "maven", "java"]),
              patch.object(reporting.maven_inventory, "capture", side_effect=self.capture),
              patch.object(reporting.osv_snapshot, "acquire", side_effect=acquire),
              patch.object(reporting.subprocess, "run", side_effect=scanner)):
            status = reporting.run_report(self.root, self.jar, self.output)
        manifest = json.loads((self.output / "manifest.json").read_text())
        self.assertEqual(status, manifest["status"])
        self.assertEqual("revision", manifest["build"]["revision"])
        self.assertEqual(hashlib.sha256(b"scanner").hexdigest(), manifest["build"]["scanner_sha256"])
        return manifest

    def test_retains_separate_reports_and_build_provenance(self):
        manifest = self.generate(iter(["clear", "match"]))
        self.assertEqual("matches", manifest["status"])
        self.assertEqual([".", "services/api"], [item["module_path"] for item in manifest["modules"]])
        self.assertEqual(0, manifest["modules"][0]["matches"])
        self.assertEqual(1, manifest["modules"][1]["matches"])
        for module in manifest["modules"]:
            raw_tree = (self.output / module["tree"]).read_bytes()
            self.assertEqual(hashlib.sha256(raw_tree).hexdigest(), module["tree_sha256"])
            self.assertTrue((self.output / module["report"]).is_file())

    def test_incomplete_takes_precedence_but_preserves_matches(self):
        manifest = self.generate(iter(["clear", "partial-match"]))
        self.assertEqual("incomplete", manifest["status"])
        self.assertEqual(1, manifest["modules"][1]["warnings"])
        self.assertEqual(1, manifest["modules"][1]["matches"])

    def test_stale_retains_inventory_without_evaluating_policy(self):
        manifest = self.generate(iter(["clear", "clear"]), snapshot="stale")
        self.assertEqual("stale", manifest["status"])
        self.assertEqual({"inventory_only"}, {module["status"] for module in manifest["modules"]})
        self.assertTrue(manifest["snapshot"]["sha256"])

    def test_invalid_snapshot_retains_inventory_and_diagnostic(self):
        manifest = self.generate(iter(["clear", "clear"]), snapshot="invalid")
        self.assertEqual("invalid", manifest["status"])
        self.assertIsNone(manifest["snapshot"])
        self.assertEqual({"inventory_only"}, {module["status"] for module in manifest["modules"]})
        self.assertEqual(["Advisory snapshot: invalid archive"], manifest["errors"])

    def test_module_failure_never_masks_report_for_other_modules(self):
        manifest = self.generate(iter(["io", "match"]))
        self.assertEqual("invalid", manifest["status"])
        self.assertEqual("invalid", manifest["modules"][0]["status"])
        self.assertNotIn("report", manifest["modules"][0])
        self.assertEqual("matches", manifest["modules"][1]["status"])
