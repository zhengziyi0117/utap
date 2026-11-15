#!/usr/bin/env python3
"""Fetch the pinned upstream Android arm64 binary and validate the release archive."""
import hashlib
import io
from pathlib import Path
import tarfile
from urllib.request import urlopen

VERSION = '2.11.0'
ARCHIVE_SHA256 = 'f962faafc0f715ffb016b86ddb841c6844c27bdb4f177b43c3e72d89c260234a'
BINARY_SHA256 = '13cd26a36295e22613be84ca774cae7d3be7e12f4b91d1b22a3dd58e19a26a4e'
root = Path(__file__).resolve().parent.parent
url = f'https://github.com/gojue/ecapture/releases/download/v{VERSION}/ecapture-v{VERSION}-android-arm64.tar.gz'
with urlopen(url, timeout=60) as response:
    data = response.read()
if hashlib.sha256(data).hexdigest() != ARCHIVE_SHA256:
    raise SystemExit('Archive checksum mismatch')
with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as archive:
    for name, dest, expected in [
        ('ecapture', root / 'app/src/main/jniLibs/arm64-v8a/libecapture.so', BINARY_SHA256),
        ('LICENSE', root / 'app/src/main/assets/licenses/ecapture-APACHE-2.0.txt', None),
    ]:
        member = next(m for m in archive.getmembers() if m.isfile() and Path(m.name).name == name)
        payload = archive.extractfile(member).read()
        if expected and hashlib.sha256(payload).hexdigest() != expected:
            raise SystemExit('Binary checksum mismatch')
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(payload)
        if name == 'ecapture':
            dest.chmod(0o755)
        print(dest.relative_to(root))
