import contextlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import check_contrast  # noqa: E402

FIXTURE = HERE / "fixture_tokens.json"


class ContrastTest(unittest.TestCase):
    def test_black_on_white_is_21(self):
        self.assertAlmostEqual(check_contrast.ratio("#FFFFFF", "#000000"), 21.0, places=2)

    def test_767676_on_white_passes_aa(self):
        self.assertGreaterEqual(check_contrast.ratio("#767676", "#FFFFFF"), 4.5)

    def test_the_fixture_passes(self):
        # The shared fixture keeps the old tabStart, so give the copy the shipped one.
        data = json.loads(FIXTURE.read_text())
        data["gradient"]["tabStart"] = "#C74F1E"
        self.assertEqual(check_contrast.check(data), [])

    def test_the_old_tab_start_fails_against_white(self):
        data = json.loads(FIXTURE.read_text())
        data["gradient"]["tabStart"] = "#CF5524"
        failures = check_contrast.check(data)
        self.assertEqual(len([f for f in failures if "gradient tabStart/white" in f]), 1, failures)
        self.assertIn("gradient tabStart/white: 4.22:1, needs 4.5:1", failures)

    def test_the_shipped_tokens_pass(self):
        shipped = json.loads(check_contrast.DEFAULT_TOKENS.read_text())
        self.assertEqual(check_contrast.check(shipped), [])

    def test_ink_equal_to_paper_fails_and_names_the_pair(self):
        data = json.loads(FIXTURE.read_text())
        data["colors"]["light"]["ink"] = data["colors"]["light"]["paper"]
        failures = check_contrast.check(data)
        self.assertTrue(any("light" in f and "ink/paper" in f for f in failures), failures)

    def test_main_exits_one_on_a_failing_pair(self):
        data = json.loads(FIXTURE.read_text())
        data["colors"]["dark"]["slate"] = data["colors"]["dark"]["paper"]
        path = Path(tempfile.mkdtemp()) / "t.json"
        path.write_text(json.dumps(data))
        with contextlib.redirect_stderr(io.StringIO()), contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(check_contrast.main(["--tokens", str(path)]), 1)

    def run_main(self, path):
        err = io.StringIO()
        with contextlib.redirect_stderr(err), contextlib.redirect_stdout(io.StringIO()):
            code = check_contrast.main(["--tokens", str(path)])
        return code, err.getvalue()

    def test_a_missing_colour_exits_one_without_a_traceback(self):
        data = json.loads(FIXTURE.read_text())
        del data["colors"]["dark"]["ok"]
        path = Path(tempfile.mkdtemp()) / "t.json"
        path.write_text(json.dumps(data))
        code, err = self.run_main(path)
        self.assertEqual(code, 1)
        self.assertIn("missing key: colors.dark.ok", err)

    def test_a_malformed_json_file_exits_one(self):
        path = Path(tempfile.mkdtemp()) / "t.json"
        path.write_text("{not json")
        code, err = self.run_main(path)
        self.assertEqual(code, 1)
        self.assertIn("tokens error:", err)


if __name__ == "__main__":
    unittest.main()
