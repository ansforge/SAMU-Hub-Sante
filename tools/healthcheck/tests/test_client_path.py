import logging
import socket
import ssl
import tempfile
import unittest
from unittest.mock import patch

import pika
from parameterized import parameterized

from checks.client_path import (
    ClientPathSettings,
    ClientPathState,
    CycleResult,
    run_cycle,
)
from tests.client_path_helpers import SERVER_NAME, Authority, TlsServer, closed_port

STEPS = ["dns", "tcp", "server_cert", "tls", "amqp"]
real_getaddrinfo = socket.getaddrinfo
real_amqp_connection = pika.Connection


def resolve_locally(host, port, *args, **kwargs):
    if host == SERVER_NAME:
        host = "127.0.0.1"
    return real_getaddrinfo(host, port, *args, **kwargs)


class RunCycleTestCase(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        directory = tempfile.TemporaryDirectory()
        cls.addClassCleanup(directory.cleanup)
        cls.directory = directory.name
        cls.ca = Authority(directory.name)
        cls.server_cert = cls.ca.issue(SERVER_NAME)
        cls.client_cert = cls.ca.issue("test-client")

    def setUp(self):
        logging.disable(logging.CRITICAL)
        self.addCleanup(logging.disable, logging.NOTSET)
        for target, name in (
            (patch("checks.client_path.pika.Connection"), "amqp"),
            (
                patch(
                    "checks.client_path.socket.getaddrinfo", side_effect=resolve_locally
                ),
                "getaddrinfo",
            ),
        ):
            setattr(self, name, target.start())
            self.addCleanup(target.stop)

    def settings(self, port, cert=None, **overrides):
        cert_path, key_path = cert or self.client_cert
        values = {
            "host": SERVER_NAME,
            "port": port,
            "vhost": "healthcheck",
            "handshake_max": 0.5,
            "cert_path": cert_path,
            "key_path": key_path,
            "server_ca_path": self.ca.path,
        }
        return ClientPathSettings(**{**values, **overrides})

    def server(self, cert=None, **options):
        return TlsServer(
            cert or self.server_cert, **{"client_ca": self.ca.path, **options}
        )

    def assert_failed_at(self, result, step, server_cert=None):
        self.assertEqual(result.failed_step, step)
        self.assertFalse(result.inconclusive)
        self.assertTrue(result.reason)
        index = STEPS.index(step)
        expected = {
            name: "OK" if i < index else "KO" if i == index else "SKIPPED"
            for i, name in enumerate(STEPS)
        }
        if server_cert:
            expected["server_cert"] = server_cert
        self.assertEqual(result.steps, expected)

    @parameterized.expand([(ssl.TLSVersion.TLSv1_2,), (ssl.TLSVersion.TLSv1_3,)])
    def test_all_steps_ok(self, version):
        with self.server(tls_version=version) as server:
            result = run_cycle(self.settings(server.port))
        self.assertEqual(result.steps, dict.fromkeys(STEPS, "OK"))
        self.assertIsNone(result.failed_step)
        self.assertIsNone(result.reason)
        self.assertEqual(server.connections, 1)

    def test_amqp_uses_the_resolved_address_and_the_client_certificate(self):
        with self.server() as server:
            run_cycle(self.settings(server.port))
        parameters = self.amqp.call_args.args[0]
        self.assertEqual(parameters.host, "127.0.0.1")
        self.assertEqual(parameters.port, server.port)
        self.assertEqual(parameters.virtual_host, "healthcheck")
        self.assertEqual(parameters.ssl_options.server_hostname, SERVER_NAME)
        self.assertIsInstance(
            parameters.credentials, pika.credentials.ExternalCredentials
        )
        self.amqp.return_value.close.assert_called_once()

    def test_amqp_error_while_closing_is_ignored(self):
        self.amqp.return_value.close.side_effect = pika.exceptions.AMQPError()
        with self.server() as server:
            result = run_cycle(self.settings(server.port))
        self.assertIsNone(result.failed_step)

    def test_dns_failure(self):
        self.getaddrinfo.side_effect = socket.gaierror("unknown")
        self.assert_failed_at(run_cycle(self.settings(5671)), "dns")

    def test_closed_port(self):
        self.assert_failed_at(run_cycle(self.settings(closed_port())), "tcp")

    def test_tcp_timeout(self):
        with patch(
            "checks.client_path.socket.create_connection", side_effect=TimeoutError()
        ) as connect:
            result = run_cycle(self.settings(5671))
        self.assert_failed_at(result, "tcp")
        self.assertEqual(connect.call_args.kwargs["timeout"], 3)

    @parameterized.expand(["authority", "hostname", "expired"])
    def test_invalid_server_certificate(self, problem):
        cert = {
            "authority": lambda: Authority(self.directory, "other").issue(SERVER_NAME),
            "hostname": lambda: self.ca.issue("other.test"),
            "expired": lambda: self.ca.issue(SERVER_NAME, -10, -1),
        }[problem]()
        with self.server(cert) as server:
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "server_cert")
        self.assertNotIn("Traefik", result.reason)

    def test_unreadable_server_certificate(self):
        cert = Authority(self.directory, "other").issue(SERVER_NAME)
        with (
            self.server(cert) as server,
            patch(
                "checks.client_path.x509.load_der_x509_certificate",
                side_effect=ValueError(),
            ),
        ):
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "server_cert")

    def test_traefik_default_certificate(self):
        cert = Authority(self.directory, "traefik").issue("TRAEFIK DEFAULT CERT")
        with self.server(cert, client_ca=None) as server:
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "server_cert")
        self.assertEqual(
            result.reason, "Route AMQPS absente (certificat par défaut de Traefik)"
        )

    def test_client_certificate_refused_in_tls_1_3(self):
        cert = Authority(self.directory, "unknown").issue("test-client")
        with self.server(tls_version=ssl.TLSVersion.TLSv1_3) as server:
            result = run_cycle(self.settings(server.port, cert))
        self.assert_failed_at(result, "tls")

    def test_client_certificate_refused_in_tls_1_2(self):
        # The handshake is not complete: the server certificate is not confirmed.
        cert = Authority(self.directory, "unknown").issue("test-client")
        with self.server(tls_version=ssl.TLSVersion.TLSv1_2) as server:
            result = run_cycle(self.settings(server.port, cert))
        self.assert_failed_at(result, "tls", server_cert="SKIPPED")

    @parameterized.expand([(ssl.TLSVersion.TLSv1_2,), (ssl.TLSVersion.TLSv1_3,)])
    def test_revoked_client_certificate_is_a_problem_of_the_test(self, version):
        cert = self.ca.issue("test-client")
        crl = self.ca.revoke(cert[0])
        with self.server(crl=crl, tls_version=version) as server:
            result = run_cycle(self.settings(server.port, cert))
        self.assertTrue(result.inconclusive)
        self.assertEqual(result.failed_step, "tls")
        self.assertIn("révoqué", result.reason)

    def test_slow_first_answer(self):
        with self.server(delay=0.8) as server:
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "tls")
        self.assertIn("trop lente", result.reason)

    def test_server_that_never_starts_tls(self):
        with self.server(silent=True) as server:
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "tls", server_cert="SKIPPED")
        self.assertIn("trop lente", result.reason)

    def test_connection_reset(self):
        with self.server(reset=True) as server:
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "tls", server_cert="SKIPPED")

    def test_connection_closed_without_answer(self):
        with self.server(answer=b"") as server:
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "tls")

    @parameterized.expand(
        [
            (pika.exceptions.ProbableAuthenticationError("refused"), "refusé"),
            (pika.exceptions.ProbableAccessDeniedError("vhost"), "refusé"),
            (pika.exceptions.AMQPConnectionError("secret-host"), "impossible"),
            (TimeoutError("secret-host"), "impossible"),
        ]
    )
    def test_amqp_failure(self, error, expected):
        self.amqp.side_effect = error
        with self.server() as server:
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "amqp")
        self.assertIn(expected, result.reason)
        self.assertNotIn("secret-host", result.reason)

    @parameterized.expand(["reset", "no_amqp_answer"])
    def test_amqp_failure_with_the_real_client(self, problem):
        # The TLS connection succeeds, then the AMQP one is cut.
        self.amqp.side_effect = real_amqp_connection
        options = {"reset_after": 1} if problem == "reset" else {}
        with self.server(**options) as server:
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "amqp")

    def test_next_address_is_used_when_the_first_one_does_not_answer(self):
        with self.server() as server:
            port = server.port
            self.getaddrinfo.side_effect = lambda *args, **kwargs: [
                (socket.AF_INET, socket.SOCK_STREAM, 6, "", (address, port))
                for address in ("127.0.0.2", "127.0.0.1")
            ]
            real_connect = socket.create_connection

            def connect(address, **kwargs):
                if address[0] == "127.0.0.2":
                    raise ConnectionRefusedError()
                return real_connect(address, **kwargs)

            with patch(
                "checks.client_path.socket.create_connection", side_effect=connect
            ):
                result = run_cycle(self.settings(port))
        self.assertIsNone(result.failed_step)
        self.assertEqual(self.amqp.call_args.args[0].host, "127.0.0.1")

    @parameterized.expand(["missing", "expired", "not_yet_valid", "bad_key", "no_ca"])
    def test_unusable_test_client(self, problem):
        cert, overrides = self.client_cert, {}
        if problem == "missing":
            cert = ("/missing.crt", "/missing.key")
        elif problem == "expired":
            cert = self.ca.issue("test-client", -10, -1)
        elif problem == "not_yet_valid":
            cert = self.ca.issue("test-client", 1, 10)
        elif problem == "bad_key":
            overrides["key_path"] = self.server_cert[1]
        else:
            overrides["server_ca_path"] = "/missing.crt"
        result = run_cycle(self.settings(5671, cert, **overrides))
        self.assertTrue(result.inconclusive)
        self.assertIsNone(result.failed_step)
        self.assertTrue(result.reason)
        self.assertEqual(result.steps, dict.fromkeys(STEPS, "SKIPPED"))
        self.getaddrinfo.assert_not_called()


OK = CycleResult(steps=dict.fromkeys(STEPS, "OK"))
KO = CycleResult(
    steps={**dict.fromkeys(STEPS, "SKIPPED"), "dns": "KO"},
    failed_step="dns",
    reason="Nom AMQPS non résolu",
)
UNUSABLE = CycleResult(
    steps=dict.fromkeys(STEPS, "SKIPPED"),
    reason="Certificat du client de test absent",
    inconclusive=True,
)


class ClientPathStateTestCase(unittest.TestCase):
    def setUp(self):
        self.now = 1000.0
        self.state = ClientPathState(max_age=180, clock=lambda: self.now)

    def record(self, *results):
        for result in results:
            self.state.record(result)
        return self.state.snapshot()

    def test_first_cycle_not_finished(self):
        snapshot = self.state.snapshot()
        self.assertEqual(snapshot["status"], "UNKNOWN")
        self.assertEqual(snapshot["steps"], dict.fromkeys(STEPS, "SKIPPED"))
        self.assertNotIn("checked_at", snapshot)

    @parameterized.expand(
        [
            ("up", [OK], "UP"),
            ("first_failure", [KO], "UNKNOWN"),
            ("two_first_failures", [KO, KO], "DOWN"),
            ("isolated_failure", [OK, KO], "UP"),
            ("isolated_failures", [OK, KO, OK, KO], "UP"),
            ("confirmed_failure", [OK, KO, KO], "DOWN"),
            ("still_failing", [OK, KO, KO, KO], "DOWN"),
            ("recovery", [KO, KO, OK], "UP"),
            ("unusable_client", [OK, UNUSABLE], "UNKNOWN"),
            ("unusable_client_resets_failures", [OK, KO, UNUSABLE, KO], "UNKNOWN"),
        ]
    )
    def test_status(self, _, results, expected):
        self.assertEqual(self.record(*results)["status"], expected)

    def test_up_content(self):
        snapshot = self.record(OK)
        self.assertEqual(list(snapshot), ["status", "checked_at", "steps"])
        self.assertRegex(snapshot["checked_at"], r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ$")

    def test_isolated_failure_is_visible_in_the_steps(self):
        self.assertEqual(self.record(OK, KO)["steps"]["dns"], "KO")

    def test_down_content(self):
        snapshot = self.record(KO, KO)
        self.assertEqual(
            list(snapshot),
            ["status", "failed_step", "reason", "checked_at", "steps"],
        )
        self.assertEqual(snapshot["failed_step"], "dns")
        self.assertEqual(snapshot["reason"], "Nom AMQPS non résolu")

    @parameterized.expand([(180, "UP"), (181, "UNKNOWN")])
    def test_result_age(self, age, expected):
        self.record(OK)
        self.now += age
        self.assertEqual(self.state.snapshot()["status"], expected)

    def test_outdated_failure(self):
        self.record(KO, KO)
        self.now += 181
        snapshot = self.state.snapshot()
        self.assertEqual(snapshot["status"], "UNKNOWN")
        self.assertNotIn("failed_step", snapshot)
        self.assertEqual(snapshot["steps"], dict.fromkeys(STEPS, "SKIPPED"))
