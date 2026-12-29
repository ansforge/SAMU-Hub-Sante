import math
import unittest

from parameterized import parameterized
from prometheus_client import CollectorRegistry

from checks.client_path import CycleResult, Measures
from checks.status import Status
from client_path_metrics import ClientPathMetrics

MEASURES = Measures(
    handshake_duration=0.02,
    cert_not_after={"client": 1000.0, "server": 2000.0},
    crl_duration=0.2,
    crl_next_update=3000.0,
)


class ClientPathMetricsTestCase(unittest.TestCase):
    def setUp(self):
        self.registry = CollectorRegistry()
        self.metrics = ClientPathMetrics(self.registry, clock=lambda: 500.0)

    def value(self, name, **labels):
        return self.registry.get_sample_value(f"client_path_{name}", labels)

    def test_before_the_first_cycle(self):
        self.assertEqual(self.value("status"), -1)
        self.assertIsNone(self.value("step_ok", step="crl"))
        for name in (
            "handshake_duration_seconds",
            "crl_duration_seconds",
            "crl_next_update_timestamp_seconds",
        ):
            self.assertTrue(math.isnan(self.value(name)), name)

    @parameterized.expand([(Status.UP, 1), (Status.DOWN, 0), (Status.UNKNOWN, -1)])
    def test_status(self, status, expected):
        self.metrics.record(status, CycleResult(steps={}))
        self.assertEqual(self.value("status"), expected)

    def test_measures(self):
        self.metrics.record(Status.UP, CycleResult(steps={}, measures=MEASURES))
        self.assertEqual(self.value("handshake_duration_seconds"), 0.02)
        name = "cert_not_after_timestamp_seconds"
        self.assertEqual(self.value(name, cert="client"), 1000)
        self.assertEqual(self.value(name, cert="server"), 2000)
        self.assertEqual(self.value("crl_duration_seconds"), 0.2)
        self.assertEqual(self.value("crl_next_update_timestamp_seconds"), 3000)
        self.assertEqual(self.value("last_run_timestamp_seconds"), 500)

    def test_steps(self):
        steps = {"dns": "OK", "cert_expiry": "WARN", "crl": "KO"}
        self.metrics.record(Status.UP, CycleResult(steps=steps))
        self.assertEqual(self.value("step_ok", step="dns"), 1)
        self.assertEqual(self.value("step_ok", step="cert_expiry"), 1)
        self.assertEqual(self.value("step_ok", step="crl"), 0)
        self.metrics.record(Status.UP, CycleResult(steps={**steps, "crl": "SKIPPED"}))
        self.assertIsNone(self.value("step_ok", step="crl"))

    def test_missing_measures(self):
        """Durations are only valid for one cycle, dates stay true."""
        self.metrics.record(Status.UP, CycleResult(steps={}, measures=MEASURES))
        self.metrics.record(Status.DOWN, CycleResult(steps={}))
        self.assertTrue(math.isnan(self.value("handshake_duration_seconds")))
        self.assertTrue(math.isnan(self.value("crl_duration_seconds")))
        self.assertEqual(self.value("crl_next_update_timestamp_seconds"), 3000)
        self.assertEqual(
            self.value("cert_not_after_timestamp_seconds", cert="server"), 2000
        )
