import json
import logging
import threading
import time
import unittest
from unittest.mock import Mock, mock_open, patch

import requests
from prometheus_client import CollectorRegistry, generate_latest

from checks.client_path import ClientPathState, CycleResult
from client_path_runner import ClientPathRunner

with (
    patch("checks.hubex_partners_shovels.open", mock_open(read_data="vhost1;queue1")),
    patch("checks.hubex_consumers.open", mock_open(read_data="vhost1;queue1")),
):
    import healthcheck

OK = CycleResult(steps={"dns": "OK"})
KO = CycleResult(steps={"dns": "KO"}, failed_step="dns", reason="Nom non résolu")


def wait_until(condition):
    deadline = time.monotonic() + 10
    while not condition():
        if time.monotonic() > deadline:
            raise AssertionError("condition not reached in 10 s")
        time.sleep(0.005)


class ClientPathRunnerTestCase(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.CRITICAL)
        self.addCleanup(logging.disable, logging.NOTSET)

    def start(self, cycle, period=0.01):
        runner = ClientPathRunner(cycle, period)
        # The age limit follows the period, too short here for a slow CI
        runner.state = ClientPathState(max_age=60)
        self.addCleanup(runner.stop)
        runner.start()
        return runner

    def test_runs_periodically_in_a_daemon_thread(self):
        results = iter([OK])
        runner = self.start(lambda: next(results, KO))
        wait_until(lambda: runner.snapshot()["status"] == "DOWN")
        self.assertTrue(runner.thread.daemon)

    def test_unexpected_error_gives_unknown_and_does_not_stop_the_thread(self):
        calls = []

        def cycle():
            calls.append(1)
            if len(calls) == 1:
                raise RuntimeError("secret-host")
            blocked.wait(30)
            return OK

        blocked = threading.Event()
        self.addCleanup(blocked.set)
        runner = self.start(cycle)
        wait_until(lambda: len(calls) == 2)
        snapshot = runner.snapshot()
        self.assertEqual(snapshot["status"], "UNKNOWN")
        self.assertEqual(snapshot["reason"], "Erreur interne du test")
        self.assertNotIn("secret-host", json.dumps(snapshot))
        blocked.set()
        wait_until(lambda: runner.snapshot()["status"] == "UP")


class HealthEndpointTestCase(unittest.TestCase):
    ENDPOINTS = ("/health", "/internal/health")

    def setUp(self):
        logging.disable(logging.CRITICAL)
        self.addCleanup(logging.disable, logging.NOTSET)
        for patcher in (
            patch("checks.mongo.MongoClient"),
            patch(
                "http_client.http_session.get",
                side_effect=requests.exceptions.RequestException(),
            ),
        ):
            patcher.start()
            self.addCleanup(patcher.stop)
        self.client = healthcheck.app.test_client()

    def body(self, endpoint, runner):
        with patch("healthcheck.client_path_runner", runner):
            return json.loads(self.client.get(endpoint).data)

    def test_disabled(self):
        threads = threading.active_count()
        registry = CollectorRegistry()
        self.assertIsNone(healthcheck.create_client_path_runner(None, registry))
        self.assertEqual(generate_latest(registry), b"")
        self.assertEqual(threading.active_count(), threads)
        for endpoint in self.ENDPOINTS:
            self.assertNotIn("client_path", self.body(endpoint, None)["components"])

    def test_result_is_added_without_changing_the_rest(self):
        runner = ClientPathRunner(lambda: KO, 60)
        runner.state.record(KO)
        runner.state.record(KO)
        for endpoint in self.ENDPOINTS:
            before, after = self.body(endpoint, None), self.body(endpoint, runner)
            client_path = after["components"].pop("client_path")
            self.assertEqual(client_path["status"], "DOWN")
            self.assertEqual(client_path["failed_step"], "dns")
            self.assertEqual(after, before)

    def test_blocked_cycle_does_not_block_the_endpoint(self):
        blocked = threading.Event()
        self.addCleanup(blocked.set)
        runner = ClientPathRunner(lambda: blocked.wait(30) and OK, 60)
        self.addCleanup(runner.stop)
        runner.start()
        start = time.monotonic()
        body = self.body("/health", runner)
        self.assertLess(time.monotonic() - start, 10)
        self.assertEqual(body["components"]["client_path"]["status"], "UNKNOWN")

    def test_create_runner(self):
        settings = Mock(period=0.01)
        registry = CollectorRegistry()
        with patch("healthcheck.run_cycle", return_value=KO) as cycle:
            runner = healthcheck.create_client_path_runner(settings, registry)
            self.addCleanup(runner.stop)
            wait_until(lambda: registry.get_sample_value("client_path_status") == 0)
            cycle.assert_called_with(settings)
