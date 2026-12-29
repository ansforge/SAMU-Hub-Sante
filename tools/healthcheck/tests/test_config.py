import os
import subprocess
import sys
import unittest


def load_config(**variables):
    """Load the module in a new process, as it is evaluated at import."""
    env = {k: v for k, v in os.environ.items() if not k.startswith("CLIENT_PATH_")}
    return subprocess.run(
        [sys.executable, "-c", "import config; print(config.CLIENT_PATH_SETTINGS)"],
        env={**env, **variables},
        capture_output=True,
        text=True,
    )


class ClientPathConfigTestCase(unittest.TestCase):
    def test_invalid_values_are_ignored_when_disabled(self):
        result = load_config(CLIENT_PATH_PORT="abc", CLIENT_PATH_PERIOD="0")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "None")

    def test_enabled_without_host_refuses_to_start(self):
        result = load_config(CLIENT_PATH_ENABLED="true")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("CLIENT_PATH_HOST", result.stderr)

    def test_enabled_with_empty_values_uses_the_defaults(self):
        result = load_config(
            CLIENT_PATH_ENABLED="True",
            CLIENT_PATH_HOST="hub.test",
            CLIENT_PATH_PORT="",
            CLIENT_PATH_VHOST="",
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("host='hub.test', port=5671", result.stdout)
        self.assertIn("vhost='healthcheck'", result.stdout)

    def test_durations_must_be_positive(self):
        for name in ("CLIENT_PATH_PERIOD", "CLIENT_PATH_HANDSHAKE_MAX"):
            with self.subTest(name=name):
                result = load_config(
                    CLIENT_PATH_ENABLED="true",
                    CLIENT_PATH_HOST="hub.test",
                    **{name: "0"},
                )
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(name, result.stderr)
