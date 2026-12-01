"""Fetch project-local protoc; Gradle Wrapper and the shared NDK are used separately."""
import hashlib
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / '.tools'
PROTOC_VERSION = '4.36.2'
PROTOC_SHA256 = '5a1b5350308309c9729ce4484a798981f281c10909144c4bdefd6a37688e4b1f'

def checksum(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()

def download(url, target, digest):
    if target.is_file() and checksum(target) == digest:
        return
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = target.with_suffix(target.suffix + '.part')
    for attempt in range(12):
        offset = temporary.stat().st_size if temporary.exists() else 0
        request = urllib.request.Request(url, headers={'Range': f'bytes={offset}-'} if offset else {})
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                append = offset > 0 and response.status == 206
                expected = int(response.headers.get('Content-Length', '0')) + (offset if append else 0)
                with temporary.open('ab' if append else 'wb') as out:
                    while block := response.read(1024 * 1024):
                        out.write(block)
            if expected and temporary.stat().st_size != expected:
                print(f'Resuming {target.name}: {temporary.stat().st_size}/{expected}', flush=True)
                continue
            if checksum(temporary) != digest:
                temporary.unlink()
                raise RuntimeError(f'Checksum failed: {target.name}')
            temporary.replace(target)
            return
        except (OSError, RuntimeError) as error:
            # A completed part returns HTTP 416 on a resumed request.
            if getattr(error, 'code', None) == 416:
                if checksum(temporary) == digest:
                    temporary.replace(target)
                    return
                temporary.unlink()
            if attempt == 11:
                raise
            time.sleep(min(attempt + 1, 5))
    raise RuntimeError(f'Incomplete download: {target.name}')

def protoc():
    artifact = f'{PROTOC_VERSION}/protoc-{PROTOC_VERSION}-windows-x86_64.exe'
    url = f'https://repo.maven.apache.org/maven2/com/google/protobuf/protoc/{artifact}'
    download(url, TOOLS / 'protoc.exe', PROTOC_SHA256)
    print('Protoc ready', flush=True)

if __name__ == '__main__':
    protoc()
