import io
import json
import tempfile
import unittest
from contextlib import redirect_stderr
from pathlib import Path

from closecircle_sim import cli
from closecircle_sim.api import is_local


class CliTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.state = Path(self.dir.name) / "current.json"

    def tearDown(self):
        self.dir.cleanup()

    def main(self, *argv):
        err = io.StringIO()
        with redirect_stderr(err):
            code = cli.main(["--state", str(self.state), *argv])
        return code, err.getvalue()

    def test_only_this_machine_is_allowed_unless_asked(self):
        self.assertTrue(is_local("http://localhost:8080"))
        self.assertTrue(is_local("http://127.0.0.1:8081/"))
        self.assertFalse(is_local("https://closecircle.onrender.com"))
        code, err = self.main("setup", "--base-url", "https://closecircle.onrender.com")
        self.assertEqual(1, code)
        self.assertIn("--allow-remote", err)

    def test_commands_need_a_setup_first(self):
        code, err = self.main("status")
        self.assertEqual(1, code)
        self.assertIn("Run setup first", err)

    def test_a_saved_remote_state_is_refused_too(self):
        self.state.write_text(json.dumps({"baseUrl": "https://example.org", "accounts": []}), encoding="utf-8")
        code, err = self.main("status")
        self.assertEqual(1, code)
        self.assertIn("not on this machine", err)

    def test_setup_does_not_overwrite_an_existing_state(self):
        self.state.write_text("{}", encoding="utf-8")
        code, err = self.main("setup")
        self.assertEqual(1, code)
        self.assertIn("already exists", err)

    def test_setup_checks_its_arguments_before_calling_the_api(self):
        self.assertIn("between 1 and 9", self.main("setup", "--members", "10")[1])
        self.assertIn("--center must look like", self.main("setup", "--center", "north")[1])
        self.assertIn("out of range", self.main("setup", "--center", "91,0")[1])

    def test_verify_refuses_unknown_scenarios(self):
        code, err = self.main("verify", "SE-09")
        self.assertEqual(1, code)
        self.assertIn("unknown scenario SE-09", err)

    def test_an_unreachable_backend_is_reported_plainly(self):
        code, err = self.main("setup", "--base-url", "http://127.0.0.1:9")
        self.assertEqual(1, code)
        self.assertIn("cannot reach the API", err)


if __name__ == "__main__":
    unittest.main()
