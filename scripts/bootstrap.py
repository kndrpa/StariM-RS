"""Fetch project-local protoc; Gradle Wrapper and the shared NDK are used separately."""
from pathlib import Path
import hashlib, time, urllib.request

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / '.tools'

def download(url, target, digest=None, algorithm='sha256'):
    def checksum(path):
        with path.open('rb') as stream: return hashlib.file_digest(stream, algorithm).hexdigest()
    if target.exists() and (not digest or checksum(target)==digest): return target
    target.parent.mkdir(parents=True,exist_ok=True)
    temporary=target.with_suffix(target.suffix+'.part')
    for attempt in range(12):
        offset=temporary.stat().st_size if temporary.exists() else 0
        request=urllib.request.Request(url,headers={'Range':f'bytes={offset}-'} if offset else {})
        try:
            with urllib.request.urlopen(request,timeout=60) as response:
                append=offset>0 and response.status==206
                expected=int(response.headers.get('Content-Length','0'))+(offset if append else 0)
                with temporary.open('ab' if append else 'wb') as out:
                    while block:=response.read(1024*1024):out.write(block)
            if expected and temporary.stat().st_size!=expected:
                print(f'Resuming {target.name}: {temporary.stat().st_size}/{expected}',flush=True)
                continue
            if digest and checksum(temporary)!=digest:
                temporary.unlink()
                raise RuntimeError('Checksum failed: '+target.name)
            break
        except Exception:
            if attempt==11:raise
            time.sleep(min(attempt+1,5))
    else:raise RuntimeError('Incomplete download: '+target.name)
    temporary.replace(target)
    return target

def protoc():
    version='4.36.2'
    url=f'https://repo.maven.apache.org/maven2/com/google/protobuf/protoc/{version}/protoc-{version}-windows-x86_64.exe'
    digest=urllib.request.urlopen(url+'.sha1',timeout=30).read().decode().strip()
    download(url,TOOLS/'protoc.exe',digest,'sha1')
    print('Protoc ready',flush=True)

if __name__=='__main__':
    protoc()
