import os
import subprocess
import sys
import unittest

CODE = (
    "import config;"
    "print(*[getattr(config, n) for n in sorted(dir(config))"
    " if n.startswith('CLIENT_PATH_')], sep='|')"
)


def load_config(**variables):
    env = {k: v for k, v in os.environ.items() if not k.startswith("CLIENT_PATH_")}
    return subprocess.run(
        [sys.executable, "-c", CODE],
        env={**env, **variables},
        capture_output=True,
        text=True,
    )


class ClientPathConfigTestCase(unittest.TestCase):
    def test_disabled_by_default(self):
        result = load_config()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(
            result.stdout.strip().split("|"),
            [
                "/etc/healthcheck/client/tls.crt",
                "False",
                "3.0",
                "None",
                "/etc/healthcheck/client/tls.key",
                "60.0",
                "5671",
                "/etc/ssl/certs/hubsante-rabbitmq-ca.crt",
                "healthcheck",
            ],
        )

    def test_enabled_without_host_refuses_to_start(self):
        result = load_config(CLIENT_PATH_ENABLED="true")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("CLIENT_PATH_HOST", result.stderr)

    def test_empty_values_give_the_defaults(self):
        names = ("PORT", "PERIOD", "HANDSHAKE_MAX", "VHOST", "CERT_PATH", "ENABLED")
        result = load_config(**{f"CLIENT_PATH_{name}": "" for name in names})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout, load_config().stdout)

    def test_durations_must_be_positive(self):
        for name in ("CLIENT_PATH_PERIOD", "CLIENT_PATH_HANDSHAKE_MAX"):
            for value in ("0", "-1"):
                with self.subTest(name=name, value=value):
                    result = load_config(
                        CLIENT_PATH_ENABLED="true",
                        CLIENT_PATH_HOST="hub.test",
                        **{name: value},
                    )
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(name, result.stderr)

    def test_enabled_with_host(self):
        result = load_config(CLIENT_PATH_ENABLED="True", CLIENT_PATH_HOST="hub.test")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("|True|", result.stdout)
        self.assertIn("|hub.test|", result.stdout)
