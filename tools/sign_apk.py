"""APK auf dem Laptop signieren (APK Signature Scheme v2), ohne Android-Werkzeuge.

    python tools/sign_apk.py app-release-unsigned.apk boox/Pomodoro.apk

Android nimmt Updates nur mit demselben Schlüssel an. Er entsteht beim ersten Aufruf und
bleibt auf diesem Laptop in %APPDATA%/MinimalPomodoro/signing, also nie im Repo. Geht er
verloren, muss die App auf dem Gerät einmal deinstalliert und neu installiert werden.
Braucht openssl (kommt mit Git für Windows).

Format: https://source.android.com/docs/security/features/apksigning/v2
"""

import hashlib
import os
import shutil
import struct
import subprocess
import sys
from pathlib import Path

KEY_DIR = Path(os.environ.get("APPDATA", Path.home())) / "MinimalPomodoro" / "signing"
RSA_SHA256 = 0x0103
V2_BLOCK_ID = 0x7109871A
CHUNK = 1 << 20


def openssl(*args, data: bytes | None = None) -> bytes:
    exe = shutil.which("openssl") or next(
        (p for p in (r"C:\Program Files\Git\usr\bin\openssl.exe",
                     r"C:\Program Files\Git\mingw64\bin\openssl.exe") if Path(p).exists()), None)
    if not exe:
        sys.exit("openssl nicht gefunden (kommt mit Git für Windows).")
    r = subprocess.run([exe, *args], input=data, capture_output=True)
    if r.returncode:
        sys.exit(f"openssl {args[0]}: {r.stderr.decode(errors='replace')}")
    return r.stdout


def signing_key() -> tuple[Path, Path]:
    key, cert = KEY_DIR / "key.pem", KEY_DIR / "cert.pem"
    if not (key.exists() and cert.exists()):
        KEY_DIR.mkdir(parents=True, exist_ok=True)
        openssl("req", "-x509", "-newkey", "rsa:2048", "-nodes", "-sha256", "-days", "10950",
                "-subj", "/CN=Pomodoro",
                "-keyout", str(key), "-out", str(cert))
        print(f"Neuer Schlüssel angelegt: {KEY_DIR}")
    return key, cert


def lp(data: bytes) -> bytes:
    """Mit 32-Bit-Längenangabe davor."""
    return struct.pack("<I", len(data)) + data


def content_digest(sections: list[bytes]) -> bytes:
    digests = [hashlib.sha256(b"\xa5" + lp(s[i:i + CHUNK])).digest()
               for s in sections for i in range(0, len(s), CHUNK)]
    return hashlib.sha256(b"\x5a" + struct.pack("<I", len(digests)) + b"".join(digests)).digest()


def sign(apk: bytes) -> bytes:
    eocd = apk.rfind(b"PK\x05\x06")
    if eocd < 0 or struct.unpack_from("<H", apk, eocd + 20)[0] != len(apk) - eocd - 22:
        sys.exit("Keine gültige APK.")
    cd_size, cd_start = struct.unpack_from("<II", apk, eocd + 12)
    if cd_start + cd_size != eocd or apk[cd_start - 16:cd_start] == b"APK Sig Block 42":
        sys.exit("Die APK ist schon signiert oder beschädigt.")
    body, directory, end = apk[:cd_start], apk[cd_start:eocd], apk[eocd:]

    key, cert = signing_key()
    cert_der = openssl("x509", "-in", str(cert), "-outform", "DER")
    public = openssl("pkey", "-in", str(key), "-pubout", "-outform", "DER")
    digest = content_digest([body, directory, end])
    signed_data = (lp(lp(struct.pack("<I", RSA_SHA256) + lp(digest)))   # Prüfsummen
                   + lp(lp(cert_der))                                    # Zertifikate
                   + lp(b""))                                            # Zusatzangaben
    signature = openssl("dgst", "-sha256", "-sign", str(key), data=signed_data)
    signer = (lp(signed_data) + lp(lp(struct.pack("<I", RSA_SHA256) + lp(signature)))
              + lp(public))
    value = struct.pack("<I", V2_BLOCK_ID) + lp(lp(signer))
    pairs = struct.pack("<Q", len(value)) + value
    size = struct.pack("<Q", len(pairs) + 24)
    block = size + pairs + size + b"APK Sig Block 42"
    end = end[:16] + struct.pack("<I", cd_start + len(block)) + end[20:]
    return body + block + directory + end


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    out = Path(sys.argv[2])
    out.write_bytes(sign(Path(sys.argv[1]).read_bytes()))
    print(f"Signiert: {out} ({out.stat().st_size // 1024} KB)")
