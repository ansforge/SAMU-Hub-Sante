import math
import time
from collections.abc import Callable

from prometheus_client import REGISTRY, CollectorRegistry, Gauge

from checks.client_path import KO, SKIPPED, CycleResult
from checks.status import Status

STATUS_VALUES = {Status.UP: 1, Status.DOWN: 0, Status.UNKNOWN: -1}


class ClientPathMetrics:
    """Metrics of the client path test, created only when it is enabled.

    A value that was not measured is NaN or absent, never 0, which the alerts would
    take for a failure.
    """

    def __init__(
        self,
        registry: CollectorRegistry = REGISTRY,
        clock: Callable[[], float] = time.time,
    ):
        self._clock = clock
        self._status = Gauge(
            "client_path_status",
            "Statut du chemin client (1=UP, 0=DOWN, -1=UNKNOWN)",
            registry=registry,
        )
        self._step_ok = Gauge(
            "client_path_step_ok",
            "Étape réussie (1) ou en échec (0), absente si non exécutée",
            ["step"],
            registry=registry,
        )
        self._handshake_duration = Gauge(
            "client_path_handshake_duration_seconds",
            "Durée de la dernière connexion TLS",
            registry=registry,
        )
        self._cert_not_after = Gauge(
            "client_path_cert_not_after_timestamp_seconds",
            "Date d'expiration du certificat",
            ["cert"],
            registry=registry,
        )
        self._crl_duration = Gauge(
            "client_path_crl_duration_seconds",
            "Durée du dernier téléchargement de la CRL",
            registry=registry,
        )
        self._crl_next_update = Gauge(
            "client_path_crl_next_update_timestamp_seconds",
            "Fin de validité de la CRL",
            registry=registry,
        )
        # Stays at 0 until the first cycle ends: a test that never ends is outdated.
        self._last_run = Gauge(
            "client_path_last_run_timestamp_seconds",
            "Fin du dernier test",
            registry=registry,
        )
        self._status.set(STATUS_VALUES[Status.UNKNOWN])
        for gauge in (
            self._handshake_duration,
            self._crl_duration,
            self._crl_next_update,
        ):
            gauge.set(math.nan)

    def record(self, status: Status, result: CycleResult) -> None:
        measures = result.measures
        self._status.set(STATUS_VALUES[status])
        for step, value in result.steps.items():
            if value == SKIPPED:
                self._step_ok.remove(step)
            else:
                self._step_ok.labels(step).set(0 if value == KO else 1)
        self._handshake_duration.set(_or_nan(measures.handshake_duration))
        self._crl_duration.set(_or_nan(measures.crl_duration))
        # The dates stay true when a cycle cannot read them again.
        for cert, not_after in measures.cert_not_after.items():
            self._cert_not_after.labels(cert).set(not_after)
        if measures.crl_next_update is not None:
            self._crl_next_update.set(measures.crl_next_update)
        self._last_run.set(self._clock())


def _or_nan(value: float | None) -> float:
    return math.nan if value is None else value
