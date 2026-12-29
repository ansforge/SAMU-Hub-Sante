import logging
import socket
import ssl
import tempfile
import time
import unittest
from unittest.mock import patch

import pika
from cryptography.hazmat.primitives import serialization
from parameterized import parameterized

from checks.client_path import (
    ClientPathSettings,
    ClientPathState,
    CycleResult,
    run_cycle,
)
from tests.client_path_helpers import (
    SERVER_NAME,
    Authority,
    CrlServer,
    TlsServer,
    closed_port,
)

PATH_STEPS = ["dns", "tcp", "server_cert", "tls", "amqp"]
STEPS = [*PATH_STEPS, "cert_expiry", "crl"]
CRL_REASON = "CRL IGC-Santé aussi en échec"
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
        self.crl_timeout(10)

    def crl_timeout(self, seconds):
        # Large by default, so that a slow CI does not change the result
        target = patch("checks.crl.CRL_TIMEOUT", seconds)
        target.start()
        self.addCleanup(target.stop)

    def settings(self, port, cert=None, **overrides):
        cert_path, key_path = cert or self.client_cert
        values = {
            "host": SERVER_NAME,
            "port": port,
            "vhost": "healthcheck",
            "period": 60,
            # Large, so that a slow CI does not change the result
            "handshake_max": 10,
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
        index = PATH_STEPS.index(step)
        expected = {
            name: "OK" if i < index else "KO" if i == index else "SKIPPED"
            for i, name in enumerate(PATH_STEPS)
        }
        # The certificate used in most tests is valid and has no CRL address
        expected.update(cert_expiry="OK", crl="SKIPPED")
        if server_cert:
            expected["server_cert"] = server_cert
        self.assertEqual(result.steps, expected)

    @parameterized.expand([(ssl.TLSVersion.TLSv1_2,), (ssl.TLSVersion.TLSv1_3,)])
    def test_all_steps_ok(self, version):
        with self.server(tls_version=version) as server:
            result = run_cycle(self.settings(server.port))
        self.assertEqual(result.steps, {**dict.fromkeys(STEPS, "OK"), "crl": "SKIPPED"})
        self.assertIsNone(result.failed_step)
        self.assertIsNone(result.reason)
        self.assertGreater(result.measures.handshake_duration, 0)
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

    @parameterized.expand(["authority", "hostname"])
    def test_invalid_server_certificate(self, problem):
        cert = {
            "authority": lambda: Authority(self.directory, "other").issue(SERVER_NAME),
            "hostname": lambda: self.ca.issue("other.test"),
        }[problem]()
        with self.server(cert) as server:
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "server_cert")
        self.assertNotIn("Traefik", result.reason)

    def test_expired_server_certificate(self):
        cert = self.ca.issue(SERVER_NAME, -10, -1)
        with self.server(cert) as server:
            result = run_cycle(self.settings(server.port))
        self.assertEqual(result.failed_step, "server_cert")
        self.assertEqual(result.steps["cert_expiry"], "KO")
        self.assertAlmostEqual(
            result.measures.cert_not_after["server"], time.time() - 86400, delta=300
        )

    def test_traefik_default_certificate(self):
        cert = Authority(self.directory, "traefik").issue("TRAEFIK DEFAULT CERT")
        with self.server(cert, client_ca=None) as server:
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "server_cert")
        self.assertEqual(
            result.reason, "Route AMQPS absente (certificat par défaut de Traefik)"
        )
        # Not the certificate of the Hub: its expiry means nothing
        self.assertEqual(list(result.measures.cert_not_after), ["client"])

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

    @parameterized.expand(
        [
            ("first_answer", {"delay": 10}, "OK"),
            ("handshake", {"silent": True}, "SKIPPED"),
        ]
    )
    def test_slow_server(self, _, options, server_cert):
        with self.server(**options) as server:
            result = run_cycle(self.settings(server.port, handshake_max=1))
        self.assert_failed_at(result, "tls", server_cert=server_cert)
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
            (pika.exceptions.ProbableAccessDeniedError("vhost"), "refusé"),
            (pika.exceptions.AMQPConnectionError("secret-host"), "impossible"),
        ]
    )
    def test_amqp_failure(self, error, expected):
        self.amqp.side_effect = error
        with self.server() as server:
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "amqp")
        self.assertIn(expected, result.reason)
        self.assertNotIn("secret-host", result.reason)

    def test_amqp_failure_with_the_real_client(self):
        # The TLS connection succeeds, then the AMQP one is cut.
        self.amqp.side_effect = real_amqp_connection
        with self.server(reset_after=1) as server:
            result = run_cycle(self.settings(server.port))
        self.assert_failed_at(result, "amqp")

    def test_next_address_is_used_when_the_first_one_does_not_answer(self):
        with self.server() as server:
            port = server.port

            def resolve(host, *args, **kwargs):
                addresses = (
                    ("127.0.0.2", "127.0.0.1") if host == SERVER_NAME else (host,)
                )
                return [
                    (socket.AF_INET, socket.SOCK_STREAM, 6, "", (address, port))
                    for address in addresses
                ]

            self.getaddrinfo.side_effect = resolve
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
            cert = self.ca.issue("test-client", 1, 90)
        elif problem == "bad_key":
            overrides["key_path"] = self.server_cert[1]
        else:
            overrides["server_ca_path"] = "/missing.crt"
        result = run_cycle(self.settings(5671, cert, **overrides))
        self.assertTrue(result.inconclusive)
        self.assertIsNone(result.failed_step)
        self.assertTrue(result.reason)
        cert_expiry = {"missing": "SKIPPED", "expired": "KO"}.get(problem, "OK")
        self.assertEqual(
            result.steps,
            {**dict.fromkeys(STEPS, "SKIPPED"), "cert_expiry": cert_expiry},
        )
        self.getaddrinfo.assert_not_called()

    @parameterized.expand(
        [
            ("client_31_days", 31, 90, "OK"),
            ("client_29_days", 29, 90, "WARN"),
            ("client_6_days", 6, 90, "KO"),
            ("server_29_days", 90, 29, "WARN"),
            ("server_6_days", 90, 6, "KO"),
        ]
    )
    def test_cert_expiry(self, _, client_days, server_days, expected):
        # One more minute: the certificates are issued just before the test
        client = self.ca.issue("test-client", end_days=client_days + 0.001)
        server_cert = self.ca.issue(SERVER_NAME, end_days=server_days + 0.001)
        with self.server(server_cert) as server:
            result = run_cycle(self.settings(server.port, client))
        self.assertEqual(result.steps["cert_expiry"], expected)
        self.assertIsNone(result.failed_step)
        now = time.time()
        for name, days in (("client", client_days), ("server", server_days)):
            self.assertAlmostEqual(
                result.measures.cert_not_after[name], now + days * 86400, delta=300
            )

    def test_client_expiry_is_checked_when_the_path_fails(self):
        cert = self.ca.issue("test-client", end_days=6)
        result = run_cycle(self.settings(closed_port(), cert))
        self.assertEqual(result.failed_step, "tcp")
        self.assertEqual(result.steps["cert_expiry"], "KO")
        self.assertEqual(list(result.measures.cert_not_after), ["client"])

    def crl_body(self, end_days=1, encoding=serialization.Encoding.DER):
        return self.ca.crl(self.client_cert[0], end_days).public_bytes(encoding)

    def run_with_crl(self, crl_server, port=None, **server_options):
        cert = self.ca.issue("test-client", crl_url=crl_server.url)
        with self.server(**server_options) as server:
            return run_cycle(self.settings(port or server.port, cert, handshake_max=1))

    @parameterized.expand([serialization.Encoding.DER, serialization.Encoding.PEM])
    def test_valid_crl(self, encoding):
        with CrlServer(self.crl_body(encoding=encoding)) as crl_server:
            result = self.run_with_crl(crl_server)
        self.assertEqual(result.steps["crl"], "OK")
        self.assertGreater(result.measures.crl_duration, 0)
        self.assertAlmostEqual(
            result.measures.crl_next_update, time.time() + 86400, delta=300
        )

    @parameterized.expand(
        [
            "error",
            "unreadable",
            "outdated",
            "bad_redirect",
            "too_large",
            "slow",
            "slow_headers",
            "slow_body",
        ]
    )
    def test_crl_failure_does_not_change_the_status(self, problem):
        options = {
            "error": {"body": self.crl_body(), "status": 500},
            "unreadable": {"body": b"<html>"},
            "outdated": {"body": self.crl_body(end_days=-1)},
            "bad_redirect": {"status": 302, "location": "http://[::1"},
            "too_large": {"endless": True},
            "slow": {"body": self.crl_body(), "delay": 10},
            "slow_headers": {"body": self.crl_body(), "drip": "headers"},
            "slow_body": {"body": self.crl_body(), "drip": "body"},
        }[problem]
        slow = problem.startswith("slow")
        if slow:
            self.crl_timeout(0.5)
        with CrlServer(**options) as crl_server:
            result = self.run_with_crl(crl_server)
        self.assertEqual(result.steps["crl"], "KO")
        self.assertIsNone(result.failed_step)
        self.assertIsNone(result.reason)
        if slow:
            self.assertGreaterEqual(result.measures.crl_duration, 0.5)
        # Under the 10 s of the server and of the default limit of the tests
        self.assertLess(result.measures.crl_duration, 5)

    def test_crl_failure_is_added_to_the_reason_of_a_tls_failure(self):
        with CrlServer(status=500) as crl_server:
            result = self.run_with_crl(crl_server, delay=10)
        self.assertEqual(result.failed_step, "tls")
        self.assertIn("trop lente", result.reason)
        self.assertIn(CRL_REASON, result.reason)
        self.assertGreaterEqual(result.measures.handshake_duration, 1)

    def test_crl_failure_is_not_added_to_another_failure(self):
        with CrlServer(status=500) as crl_server:
            result = self.run_with_crl(crl_server, port=closed_port())
        self.assertEqual(result.failed_step, "tcp")
        self.assertEqual(result.steps["crl"], "KO")
        self.assertNotIn(CRL_REASON, result.reason)
        self.assertIsNone(result.measures.handshake_duration)

    def test_unexpected_crl_error_does_not_hide_an_outage(self):
        with (
            CrlServer() as crl_server,
            patch("checks.client_path.crl_url", side_effect=RuntimeError()),
        ):
            result = self.run_with_crl(crl_server, port=closed_port())
        self.assertEqual(result.failed_step, "tcp")
        self.assertFalse(result.inconclusive)
        self.assertEqual(result.steps["crl"], "KO")

    def test_crl_failure_does_not_hide_a_revoked_certificate(self):
        with CrlServer(status=500) as crl_server:
            cert = self.ca.issue("test-client", crl_url=crl_server.url)
            with self.server(crl=self.ca.revoke(cert[0])) as server:
                result = run_cycle(self.settings(server.port, cert))
        self.assertTrue(result.inconclusive)
        self.assertEqual(result.steps["crl"], "KO")
        self.assertIn("révoqué", result.reason)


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

    @parameterized.expand(
        [
            ("first_failure", [KO], "UNKNOWN"),
            ("two_first_failures", [KO, KO], "DOWN"),
            ("isolated_failure", [OK, KO], "UP"),
            ("isolated_failures", [OK, KO, OK, KO], "UP"),
            ("confirmed_failure", [OK, KO, KO], "DOWN"),
            ("recovery", [KO, KO, OK], "UP"),
            ("unusable_client", [OK, UNUSABLE], "UNKNOWN"),
            ("unusable_client_resets_failures", [OK, KO, UNUSABLE, KO], "UNKNOWN"),
        ]
    )
    def test_status(self, _, results, expected):
        self.assertEqual(self.record(*results)["status"], expected)

    def test_up_content(self):
        snapshot = self.record(OK)
        self.assertEqual(snapshot, {"status": "UP", "steps": OK.steps})

    def test_isolated_failure_is_visible_in_the_steps(self):
        self.assertEqual(self.record(OK, KO)["steps"]["dns"], "KO")

    def test_down_content(self):
        self.assertEqual(
            self.record(KO, KO),
            {
                "status": "DOWN",
                "failed_step": "dns",
                "reason": "Nom AMQPS non résolu",
                "steps": KO.steps,
            },
        )

    def test_result_age(self):
        self.record(KO, KO)
        self.now += 180
        self.assertEqual(self.state.snapshot()["status"], "DOWN")
        self.now += 1
        snapshot = self.state.snapshot()
        self.assertEqual(snapshot["status"], "UNKNOWN")
        self.assertNotIn("failed_step", snapshot)
        self.assertEqual(snapshot["steps"], dict.fromkeys(STEPS, "SKIPPED"))
