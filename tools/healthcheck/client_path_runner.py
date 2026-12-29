import logging
import threading
import time
from collections.abc import Callable

from checks.client_path import ClientPathState, CycleResult, skipped_steps
from client_path_metrics import ClientPathMetrics

MAX_AGE_PERIODS = 3


class ClientPathRunner:
    """Run the client path test in the background and keep the last result.

    A cycle may last several seconds, longer than what the callers of /health wait
    for: the requests only read the last result.
    """

    def __init__(
        self,
        cycle: Callable[[], CycleResult],
        period: float,
        metrics: ClientPathMetrics | None = None,
    ):
        self._cycle = cycle
        self._period = period
        self._metrics = metrics
        self._stop = threading.Event()
        self.state = ClientPathState(max_age=MAX_AGE_PERIODS * period)
        self.thread = threading.Thread(
            target=self._run, name="client-path", daemon=True
        )

    def start(self) -> None:
        self.thread.start()

    def stop(self) -> None:
        self._stop.set()

    def snapshot(self) -> dict:
        return self.state.snapshot()

    def _run(self) -> None:
        while not self._stop.is_set():
            start = time.monotonic()
            result = self._run_cycle()
            self.state.record(result)
            if self._metrics:
                self._metrics.record(self.state.status, result)
            self._stop.wait(max(self._period - (time.monotonic() - start), 0))

    def _run_cycle(self) -> CycleResult:
        try:
            return self._cycle()
        except Exception:
            logging.exception("Client path: unexpected error")
            return CycleResult(
                skipped_steps(), reason="Erreur interne du test", inconclusive=True
            )
