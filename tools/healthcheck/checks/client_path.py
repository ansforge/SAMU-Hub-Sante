"""Test of the AMQPS path of the clients: connect to the Hub as a client does."""

import gc
import logging
import socket
import ssl
import time
from collections.abc import Callable
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path

import pika
from cryptography import x509
from cryptography.x509.oid import NameOID
from pika.adapters.utils.connection_workflow import AMQPConnectorException

from checks.crl import check_crl, crl_url
from checks.status import Status

# The last two always run and never make the path DOWN
STEPS = ("dns", "tcp", "server_cert", "tls", "amqp", "cert_expiry", "crl")
OK = "OK"
WARN = "WARN"
KO = "KO"
SKIPPED = "SKIPPED"

FAILURES_BEFORE_DOWN = 2
CRL_REASON = "CRL IGC-Santé aussi en échec"
DAY = 86400
EXPIRY_WARNING = 30 * DAY
EXPIRY_FAILURE = 7 * DAY
TCP_TIMEOUT = 3
AMQP_TIMEOUT = 5
# AMQPConnectorException (TLS cut or blocked) does not inherit from AMQPError
AMQP_ERRORS = (pika.exceptions.AMQPError, AMQPConnectorException, OSError)
AMQP_HEADER = b"AMQP\x00\x00\x09\x01"
TRAEFIK_DEFAULT_CERT = "TRAEFIK DEFAULT CERT"
# TLS alerts sent by RabbitMQ when the certificate of the test client is no longer
# valid: the other clients are not affected.
UNUSABLE_CLIENT_CERT_ALERTS = ("CERTIFICATE_REVOKED", "CERTIFICATE_EXPIRED")


@dataclass(frozen=True)
class ClientPathSettings:
    host: str
    port: int
    vhost: str
    period: float
    handshake_max: float
    cert_path: str
    key_path: str
    server_ca_path: str


@dataclass
class Measures:
    """Values of a cycle for the metrics. None or absent: not measured."""

    handshake_duration: float | None = None
    cert_not_after: dict[str, float] = field(default_factory=dict)
    crl_duration: float | None = None
    crl_next_update: float | None = None


@dataclass(frozen=True)
class CycleResult:
    steps: dict[str, str]
    failed_step: str | None = None
    reason: str | None = None
    # The test itself does not work: nothing can be said about the Hub.
    inconclusive: bool = False
    measures: Measures = field(default_factory=Measures)


class StepError(Exception):
    def __init__(self, step: str | None, reason: str, inconclusive: bool = False):
        super().__init__(reason)
        self.step = step
        self.reason = reason
        self.inconclusive = inconclusive


class UnusableClientError(StepError):
    """The test client cannot be used (certificate, key or CA)."""

    def __init__(self, reason: str):
        super().__init__(None, reason, inconclusive=True)


def skipped_steps() -> dict[str, str]:
    return dict.fromkeys(STEPS, SKIPPED)


def run_cycle(settings: ClientPathSettings) -> CycleResult:
    """Test the path, then the certificates and the CRL, even after a failure.

    The reasons are exposed by /health: they never contain the text of an exception,
    which may give internal names. The details are only logged.
    """
    steps = skipped_steps()
    measures = Measures()
    failure = None
    try:
        cert = _load_client_cert(settings)
        measures.cert_not_after["client"] = cert.not_valid_after_utc.timestamp()
    except UnusableClientError as error:
        logging.warning("Client path: no certificate", exc_info=True)
        return CycleResult(steps, reason=error.reason, inconclusive=True)

    try:
        _check_path(cert, settings, steps, measures)
    except StepError as error:
        logging.warning("Client path: step %s failed", error.step, exc_info=True)
        failure = error
        if error.step:
            steps[error.step] = KO

    steps["cert_expiry"] = _expiry_step(measures)
    steps["crl"] = _crl_step(cert, measures)

    if failure is None:
        return CycleResult(steps, measures=measures)
    reason = failure.reason
    if steps["tls"] == steps["crl"] == KO and not failure.inconclusive:
        reason = f"{reason}. {CRL_REASON}"
    return CycleResult(steps, failure.step, reason, failure.inconclusive, measures)


def _load_client_cert(settings: ClientPathSettings) -> x509.Certificate:
    try:
        return x509.load_pem_x509_certificate(Path(settings.cert_path).read_bytes())
    except (OSError, ValueError) as error:
        raise UnusableClientError(
            "Certificat du client de test absent ou illisible"
        ) from error


def _expiry_step(measures: Measures) -> str:
    remaining = min(measures.cert_not_after.values()) - time.time()
    if remaining < EXPIRY_FAILURE:
        return KO
    return WARN if remaining < EXPIRY_WARNING else OK


def _crl_step(cert: x509.Certificate, measures: Measures) -> str:
    try:
        url = crl_url(cert)
        if url is None:
            return SKIPPED
        crl = check_crl(url)
    except Exception:
        # Must never replace the result of the path, which may be an outage
        logging.exception("Client path: unexpected error in step crl")
        return KO
    measures.crl_duration = crl.duration
    measures.crl_next_update = crl.next_update
    return OK if crl.ok else KO


def _check_path(
    cert: x509.Certificate,
    settings: ClientPathSettings,
    steps: dict[str, str],
    measures: Measures,
) -> None:
    """Run the steps of the connection in order and stop at the first failure."""
    context = _client_context(cert, settings)
    addresses = _resolve(settings)
    steps["dns"] = OK
    connection, address = _connect(addresses, settings.port)
    with connection:
        steps["tcp"] = OK
        _check_tls(connection, context, address, settings, steps, measures)
    try:
        _check_amqp(address, context, settings)
    finally:
        # A closed pika connection keeps its sockets until the garbage collector
        # runs, as its objects reference each other.
        gc.collect()
    steps["amqp"] = OK


def _client_context(
    cert: x509.Certificate, settings: ClientPathSettings
) -> ssl.SSLContext:
    now = datetime.now(timezone.utc)
    if now > cert.not_valid_after_utc:
        raise UnusableClientError("Certificat du client de test expiré")
    if now < cert.not_valid_before_utc:
        raise UnusableClientError("Certificat du client de test pas encore valide")

    try:
        context = ssl.create_default_context(cafile=settings.server_ca_path)
        context.load_cert_chain(settings.cert_path, settings.key_path)
    except OSError as error:  # includes ssl.SSLError
        raise UnusableClientError(
            "Clé du client de test ou autorité du serveur inutilisable"
        ) from error
    # The strict mode, default since Python 3.13, rejects a CA without keyUsage. The
    # clients accept it: this would be reported as an outage that does not exist.
    context.verify_flags &= ~ssl.VERIFY_X509_STRICT
    return context


def _resolve(settings: ClientPathSettings) -> list[str]:
    try:
        addresses = socket.getaddrinfo(
            settings.host, settings.port, type=socket.SOCK_STREAM
        )
    except OSError as error:
        raise StepError("dns", "Nom AMQPS non résolu") from error
    return list(dict.fromkeys(address[4][0] for address in addresses))


def _connect(addresses: list[str], port: int) -> tuple[socket.socket, str]:
    """Connect to the first address that answers, as a client does. The next steps use
    this address, so that they all test the same server."""
    last_error = None
    for address in addresses:
        try:
            connection = socket.create_connection((address, port), timeout=TCP_TIMEOUT)
            return connection, address
        except OSError as error:
            last_error = error
    raise StepError("tcp", "Port AMQPS injoignable") from last_error


def _check_tls(
    connection: socket.socket,
    context: ssl.SSLContext,
    address: str,
    settings: ClientPathSettings,
    steps: dict[str, str],
    measures: Measures,
) -> None:
    """Check the server certificate, then that the client certificate is accepted.

    In TLS 1.3 the client completes its handshake before the server checks its
    certificate and the CRL. The result is only known with the first AMQP answer,
    which is therefore part of the measured duration.
    """
    start = time.monotonic()
    deadline = start + settings.handshake_max
    try:
        connection.settimeout(settings.handshake_max)
        with context.wrap_socket(connection, server_hostname=settings.host) as tls:
            steps["server_cert"] = OK
            measures.cert_not_after["server"] = ssl.cert_time_to_seconds(
                tls.getpeercert()["notAfter"]
            )
            tls.settimeout(max(deadline - time.monotonic(), 0.001))
            tls.sendall(AMQP_HEADER)
            if not tls.recv(1):
                raise StepError("tls", "Connexion fermée par le serveur")
            measures.handshake_duration = time.monotonic() - start
    except ssl.SSLCertVerificationError as error:
        raise StepError(
            "server_cert", _rejected_cert_reason(address, settings, measures)
        ) from error
    except TimeoutError as error:
        # The duration reached is published: it is the one the alerts look for.
        measures.handshake_duration = time.monotonic() - start
        raise StepError(
            "tls",
            f"Connexion TLS trop lente (plus de {settings.handshake_max:g} s)",
        ) from error
    except ssl.SSLError as error:
        if any(alert in (error.reason or "") for alert in UNUSABLE_CLIENT_CERT_ALERTS):
            raise StepError(
                "tls",
                "Certificat du client de test révoqué ou expiré",
                inconclusive=True,
            ) from error
        raise StepError("tls", "Connexion TLS refusée par le serveur") from error
    except OSError as error:
        raise StepError("tls", "Connexion interrompue par le serveur") from error
    steps["tls"] = OK


def _rejected_cert_reason(
    address: str, settings: ClientPathSettings, measures: Measures
) -> str:
    """Read the rejected certificate, and its expiry when it is the one of the Hub.

    Python does not give it after a failed verification: a second connection, without
    verification and without any data sent, is needed."""
    context = ssl.create_default_context()
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    try:
        with (
            socket.create_connection(
                (address, settings.port), timeout=TCP_TIMEOUT
            ) as connection,
            context.wrap_socket(connection, server_hostname=settings.host) as tls,
        ):
            cert = x509.load_der_x509_certificate(tls.getpeercert(binary_form=True))
        names = cert.subject.get_attributes_for_oid(NameOID.COMMON_NAME)
        if names and names[0].value == TRAEFIK_DEFAULT_CERT:
            return "Route AMQPS absente (certificat par défaut de Traefik)"
        measures.cert_not_after["server"] = cert.not_valid_after_utc.timestamp()
    except (OSError, ValueError):
        logging.warning("Client path: server certificate not readable", exc_info=True)
    return "Certificat du serveur invalide"


def _check_amqp(
    address: str, context: ssl.SSLContext, settings: ClientPathSettings
) -> None:
    parameters = pika.ConnectionParameters(
        host=address,
        port=settings.port,
        virtual_host=settings.vhost,
        credentials=pika.credentials.ExternalCredentials(),
        ssl_options=pika.SSLOptions(context, settings.host),
        connection_attempts=1,
        socket_timeout=TCP_TIMEOUT,
        stack_timeout=AMQP_TIMEOUT,
    )
    try:
        connection = pika.Connection(parameters, timeout=AMQP_TIMEOUT)
    except (
        pika.exceptions.ProbableAuthenticationError,
        pika.exceptions.ProbableAccessDeniedError,
    ) as error:
        raise StepError("amqp", "Accès refusé par RabbitMQ") from error
    except AMQP_ERRORS as error:
        raise StepError("amqp", "Connexion AMQP impossible") from error
    try:
        connection.close(timeout=AMQP_TIMEOUT)
    except AMQP_ERRORS:
        logging.warning("Client path: error while closing", exc_info=True)


class ClientPathState:
    """Status computed from the successive cycles.

    Written by the test thread and read by the requests: `record` replaces the whole
    state in one assignment, so that a reader never sees a partial update.
    """

    def __init__(self, max_age: float, clock: Callable[[], float] = time.monotonic):
        self._max_age = max_age
        self._clock = clock
        self._failures = 0
        self._status = Status.UNKNOWN
        self._last: tuple[float, dict] | None = None

    def record(self, result: CycleResult) -> None:
        if result.inconclusive:
            self._failures = 0
            self._status = Status.UNKNOWN
        elif result.failed_step:
            self._failures += 1
            if self._failures >= FAILURES_BEFORE_DOWN:
                self._status = Status.DOWN
        else:
            self._failures = 0
            self._status = Status.UP
        self._last = (self._clock(), self._describe(result))

    def _describe(self, result: CycleResult) -> dict:
        description = {"status": self._status.value}
        if self._status != Status.UP:
            if result.failed_step:
                description["failed_step"] = result.failed_step
            description["reason"] = result.reason
        return {**description, "steps": dict(result.steps)}

    def snapshot(self) -> dict:
        last = self._last
        if last is None:
            return self._unknown("Premier test non terminé")
        recorded_at, description = last
        if self._clock() - recorded_at > self._max_age:
            return self._unknown("Dernier résultat trop ancien")
        return {**description, "steps": dict(description["steps"])}

    @property
    def status(self) -> Status:
        """Status after the last recorded cycle."""
        return self._status

    @staticmethod
    def _unknown(reason: str) -> dict:
        return {
            "status": Status.UNKNOWN.value,
            "reason": reason,
            "steps": skipped_steps(),
        }
