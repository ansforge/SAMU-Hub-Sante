"""Real TLS servers and throwaway certificates for the client path tests."""

import datetime
import socket
import ssl
import struct
import threading
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

SERVER_NAME = "messaging.test"
AMQP_ANSWER = b"\x01\x00\x00"


def _now():
    return datetime.datetime.now(datetime.timezone.utc)


def _name(common_name):
    return x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, common_name)])


class Authority:
    """A test CA. Like the one of local-dev, it has no keyUsage extension, which
    the strict mode of Python rejects."""

    def __init__(self, directory, name="test-ca"):
        self.directory = Path(directory)
        self.name = name
        self.key = ec.generate_private_key(ec.SECP256R1())
        self.cert = (
            self._builder(name, self.key, -1, 30)
            .add_extension(x509.BasicConstraints(ca=True, path_length=None), True)
            .sign(self.key, hashes.SHA256())
        )
        self.path = self._write(f"{name}.crt", self.cert)

    def _builder(self, common_name, key, start_days, end_days):
        return (
            x509.CertificateBuilder()
            .subject_name(_name(common_name))
            .issuer_name(_name(self.name))
            .public_key(key.public_key())
            .serial_number(x509.random_serial_number())
            .not_valid_before(_now() + datetime.timedelta(days=start_days))
            .not_valid_after(_now() + datetime.timedelta(days=end_days))
        )

    def _write(self, filename, item):
        path = self.directory / filename
        path.write_bytes(item.public_bytes(serialization.Encoding.PEM))
        return str(path)

    def issue(self, common_name, start_days=-1, end_days=30):
        """Return the paths of a certificate and of its key."""
        key = ec.generate_private_key(ec.SECP256R1())
        cert = (
            self._builder(common_name, key, start_days, end_days)
            .add_extension(
                x509.SubjectAlternativeName([x509.DNSName(common_name)]), False
            )
            .sign(self.key, hashes.SHA256())
        )
        stem = f"{self.name}-{cert.serial_number}"
        key_path = self.directory / f"{stem}.key"
        key_path.write_bytes(
            key.private_bytes(
                serialization.Encoding.PEM,
                serialization.PrivateFormat.PKCS8,
                serialization.NoEncryption(),
            )
        )
        return self._write(f"{stem}.crt", cert), str(key_path)

    def revoke(self, cert_path):
        """Return the path of a CRL that contains the certificate."""
        cert = x509.load_pem_x509_certificate(Path(cert_path).read_bytes())
        revoked = (
            x509.RevokedCertificateBuilder()
            .serial_number(cert.serial_number)
            .revocation_date(_now())
            .build()
        )
        crl = (
            x509.CertificateRevocationListBuilder()
            .issuer_name(_name(self.name))
            .last_update(_now() - datetime.timedelta(days=1))
            .next_update(_now() + datetime.timedelta(days=1))
            .add_revoked_certificate(revoked)
            .sign(self.key, hashes.SHA256())
        )
        return self._write("revoked.crl", crl)


class TlsServer:
    """Accept connections and answer like a broker, or fail like one."""

    def __init__(
        self,
        cert,
        client_ca=None,
        crl=None,
        delay=0,
        answer=AMQP_ANSWER,
        tls_version=None,
        silent=False,
        reset=False,
        reset_after=None,
    ):
        self.context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        self.context.load_cert_chain(*cert)
        if tls_version:
            self.context.minimum_version = tls_version
            self.context.maximum_version = tls_version
        if client_ca:
            self.context.verify_mode = ssl.CERT_REQUIRED
            self.context.load_verify_locations(client_ca)
        if crl:
            self.context.load_verify_locations(crl)
            self.context.verify_flags |= ssl.VERIFY_CRL_CHECK_LEAF
        self.delay = delay
        self.answer = answer
        self.silent = silent
        self.reset = reset
        # Number of connections answered before the next ones are reset
        self.reset_after = reset_after
        self.connections = 0
        self._stop = threading.Event()

    def __enter__(self):
        self._listener = socket.create_server(("127.0.0.1", 0))
        self._listener.settimeout(0.05)
        self.port = self._listener.getsockname()[1]
        self._thread = threading.Thread(target=self._serve, daemon=True)
        self._thread.start()
        return self

    def __exit__(self, *_):
        self._stop.set()
        self._thread.join()
        self._listener.close()

    def _serve(self):
        while not self._stop.is_set():
            try:
                connection, _ = self._listener.accept()
            except TimeoutError:
                continue
            self.connections += 1
            connection.settimeout(10)
            with connection:
                try:
                    self._answer(connection)
                except OSError:
                    pass  # the client left, or its certificate is refused

    def _answer(self, connection):
        if self.reset or (self.reset_after and self.connections > self.reset_after):
            # Wait for the start of TLS: an earlier reset would fail the connection
            connection.recv(1)
            # Closing with a zero linger sends a TCP reset
            connection.setsockopt(
                socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0)
            )
            return
        if self.silent:
            self._stop.wait(10)
            return
        with self.context.wrap_socket(connection, server_side=True) as tls:
            if tls.recv(8):
                self._stop.wait(self.delay)
                tls.sendall(self.answer)


def closed_port():
    with socket.create_server(("127.0.0.1", 0)) as listener:
        return listener.getsockname()[1]
