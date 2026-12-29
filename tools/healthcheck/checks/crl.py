"""Availability of the CRL (list of revoked certificates) of a certificate."""

import logging
import queue
import threading
import time
from dataclasses import dataclass
from datetime import datetime, timezone

import requests
from cryptography import x509

CRL_TIMEOUT = 1.5
# The CRL of IGC-Santé is about 350 kB
CRL_MAX_SIZE = 10_000_000
CHUNK_SIZE = 65536


@dataclass(frozen=True)
class CrlCheck:
    ok: bool
    duration: float
    next_update: float | None = None


def crl_url(cert: x509.Certificate) -> str | None:
    """Return the HTTP address of the CRL. A certificate may also give an LDAP one."""
    try:
        points = cert.extensions.get_extension_for_class(
            x509.CRLDistributionPoints
        ).value
    except x509.ExtensionNotFound:
        return None
    for point in points:
        for name in point.full_name or []:
            if isinstance(
                name, x509.UniformResourceIdentifier
            ) and name.value.lower().startswith(("http://", "https://")):
                return name.value
    return None


def check_crl(url: str) -> CrlCheck:
    start = time.monotonic()
    try:
        body = _download_in_time(url)
    except Exception:  # whatever the server answers, the CRL is not available
        duration = time.monotonic() - start
        logging.warning("CRL not downloaded in %.2f s", duration, exc_info=True)
        return CrlCheck(False, duration)
    duration = time.monotonic() - start

    try:
        load = (
            x509.load_pem_x509_crl
            if body.startswith(b"-----BEGIN")
            else x509.load_der_x509_crl
        )
        next_update = load(body).next_update_utc
    except ValueError:
        logging.warning("CRL not readable", exc_info=True)
        return CrlCheck(False, duration)
    if next_update is None:
        return CrlCheck(True, duration)
    if next_update < datetime.now(timezone.utc):
        logging.warning("CRL outdated since %s", next_update)
        return CrlCheck(False, duration, next_update.timestamp())
    return CrlCheck(True, duration, next_update.timestamp())


def _download_in_time(url: str) -> bytes:
    """Wait for the download CRL_TIMEOUT seconds at most.

    The timeout of requests only applies to each read. A thread is the only way to
    also limit the DNS, the redirections and a server that sends slowly.
    """
    outcome = queue.SimpleQueue()

    def run():
        try:
            outcome.put((_download(url), None))
        except Exception as error:
            outcome.put((None, error))

    threading.Thread(target=run, name="crl-download", daemon=True).start()
    try:
        body, error = outcome.get(timeout=CRL_TIMEOUT)
    except queue.Empty:
        raise TimeoutError("CRL download too slow") from None
    if error:
        raise error
    return body


def _download(url: str) -> bytes:
    deadline = time.monotonic() + CRL_TIMEOUT
    body = bytearray()
    with requests.get(url, stream=True, timeout=CRL_TIMEOUT) as response:
        response.raise_for_status()
        while chunk := response.raw.read1(CHUNK_SIZE, decode_content=True):
            body += chunk
            if len(body) > CRL_MAX_SIZE:
                raise ValueError("CRL too large")
            if time.monotonic() > deadline:
                raise TimeoutError("CRL download too slow")  # nobody waits any more
    return bytes(body)
