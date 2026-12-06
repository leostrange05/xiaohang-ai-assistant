"""Computer identity confirmed out-of-band by the QR certificate fingerprint."""

import ipaddress
import os
import ssl
from datetime import UTC, datetime, timedelta
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID


class LocalIdentity:
    def __init__(self, directory: Path):
        self.directory = directory
        self.cert = directory / "server.pem"
        self.key = directory / "server.key"

    def ensure(self):
        if self.cert.exists() and self.key.exists():
            cert = x509.load_pem_x509_certificate(self.cert.read_bytes())
            key = serialization.load_pem_private_key(self.key.read_bytes(), password=None)
            if cert.public_key().public_numbers() != key.public_key().public_numbers():
                raise ValueError("本机证书与密钥不匹配。")
            if cert.not_valid_after_utc <= datetime.now(UTC):
                raise ValueError("本机证书已过期，需要更新证书并让手机重新配对。")
            return
        if self.cert.exists() or self.key.exists():
            raise ValueError("本机证书文件不完整，请恢复配套证书与密钥。")
        self.directory.mkdir(parents=True, exist_ok=True)
        key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Xiaohang Desktop")])
        now = datetime.now(UTC)
        cert = (
            x509.CertificateBuilder()
            .subject_name(subject)
            .issuer_name(subject)
            .public_key(key.public_key())
            .serial_number(x509.random_serial_number())
            .not_valid_before(now - timedelta(days=1))
            .not_valid_after(now + timedelta(days=1825))
            .add_extension(
                x509.SubjectAlternativeName(
                    [x509.DNSName("localhost"), x509.IPAddress(ipaddress.ip_address("127.0.0.1"))]
                ),
                critical=False,
            )
            .sign(key, hashes.SHA256())
        )
        for path, data in (
            (
                self.key,
                key.private_bytes(
                    serialization.Encoding.PEM,
                    serialization.PrivateFormat.PKCS8,
                    serialization.NoEncryption(),
                ),
            ),
            (self.cert, cert.public_bytes(serialization.Encoding.PEM)),
        ):
            temporary = path.with_suffix(path.suffix + ".tmp")
            with os.fdopen(
                os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb"
            ) as out:
                out.write(data)
            os.replace(temporary, path)

    def fingerprint(self):
        return (
            x509.load_pem_x509_certificate(self.cert.read_bytes())
            .fingerprint(hashes.SHA256())
            .hex()
        )

    def context(self):
        # Trust this identity only; normal hostname validation remains on for loopback.
        return ssl.create_default_context(cafile=str(self.cert))
