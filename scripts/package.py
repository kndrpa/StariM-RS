"""Package verified local builds; never installs or publishes anything."""
from pathlib import Path
import argparse, hashlib, json, os, re, shutil, struct, subprocess, tomllib, zipfile

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / 'android'
RELEASES = ROOT / 'releases'
RELEASE_INFO = dict(line.split('=', 1) for line in (ROOT / 'release.properties').read_text().splitlines())
VERSION = RELEASE_INFO['versionName']
VERSION_CODE = int(RELEASE_INFO['versionCode'])
APPLICATION_ID = RELEASE_INFO['applicationId']
MIN_SDK = int(RELEASE_INFO['minSdk'])

def defined_classes(dex):
    if not dex.startswith(b'dex\n'): raise ValueError('Invalid DEX')
    string_count, string_offset = struct.unpack_from('<II', dex, 56)
    type_count, type_offset = struct.unpack_from('<II', dex, 64)
    class_count, class_offset = struct.unpack_from('<II', dex, 96)
    def descriptor(type_id):
        if type_id >= type_count: raise ValueError('Invalid DEX type index')
        string_id = struct.unpack_from('<I', dex, type_offset + 4*type_id)[0]
        if string_id >= string_count: raise ValueError('Invalid DEX string index')
        offset = struct.unpack_from('<I', dex, string_offset + 4*string_id)[0]
        while dex[offset] & 128: offset += 1
        offset += 1
        return dex[offset:dex.index(b'\0', offset)].decode('utf-8', errors='replace')
    return {descriptor(struct.unpack_from('<I', dex, class_offset + 32*i)[0]) for i in range(class_count)}

def verify_no_local_paths(data):
    roots = {ROOT, Path.home()}
    for name in ('CARGO_HOME', 'RUSTUP_HOME'):
        value = os.environ.get(name)
        if value:
            roots.add(Path(os.path.abspath(ROOT / value)))
    for root in roots:
        for path in {str(root), root.as_posix()}:
            if path.encode('utf-8') in data or path.encode('utf-16-le') in data:
                raise ValueError('APK contains a local build path; rebuild with scripts/build.ps1')


def verify_apk(apk, backend):
    with zipfile.ZipFile(apk) as archive:
        names = set(archive.namelist())
        required = {'META-INF/xposed/java_init.list', 'META-INF/xposed/module.prop', 'META-INF/xposed/scope.list'}
        if not required <= names: raise ValueError('Missing modern Xposed metadata')
        entrypoint = 'io.stari.monitor.next.systemui.ModuleMain'
        if archive.read('META-INF/xposed/java_init.list').decode('utf-8').split() != [entrypoint]:
            raise ValueError('Unexpected Xposed entry point')
        if archive.read('META-INF/xposed/scope.list').decode('utf-8').split() != ['com.android.systemui']:
            raise ValueError('Unexpected Xposed scope')
        properties = dict(line.split('=', 1) for line in archive.read('META-INF/xposed/module.prop').decode('utf-8').splitlines())
        if properties.get('minApiVersion') != '102' or properties.get('targetApiVersion') != '102':
            raise ValueError('Expected libxposed API 102 module metadata')
        if archive.read('assets/licenses/STARI-GPL-3.0.txt') != (ROOT/'LICENSE').read_bytes():
            raise ValueError('APK project license does not match LICENSE')
        notices = 'licenses/THIRD_PARTY_NOTICES.txt'
        if archive.read(f'assets/{notices}') != (ANDROID/'app/src/main/assets'/notices).read_bytes():
            raise ValueError('APK notices do not match the source tree')
        classes = set()
        for name in names:
            if name.startswith('classes') and name.endswith('.dex'):
                dex = archive.read(name)
                verify_no_local_paths(dex)
                classes |= defined_classes(dex)
        if f'L{entrypoint.replace(".", "/")};' not in classes:
            raise ValueError('Xposed entry point is absent from DEX')
        if 'Landroid/window/TaskFpsCallback;' in classes or any(c.startswith('Lio/github/libxposed/api/') for c in classes):
            raise ValueError('Compile-only framework/Xposed APIs must not be packaged')
        if 'Lio/stari/monitor/next/root/RootTaskFps$Framework$Callback;' not in classes:
            raise ValueError('Task FPS implementation is absent')
        if 'Lio/stari/monitor/next/root/BackendRootService;' not in classes:
            raise ValueError('Root Binder service is absent')
        if {'Lio/stari/monitor/next/diagnostics/DiagnosticSmokeActivity;',
            'Lio/stari/monitor/next/diagnostics/FrameTestActivity;',
            'Lio/stari/monitor/next/diagnostics/IpcSmokeService;',
            'Lio/stari/monitor/next/root/NativeSmokeActivity;'} & classes:
            raise ValueError('Debug activities must not be shipped')
        libraries = {n for n in names if n.startswith('lib/') and n.endswith('.so')}
        if libraries != {'lib/arm64-v8a/libstari_backend.so', 'lib/arm64-v8a/libandroidx.graphics.path.so'}:
            raise ValueError(f'Unexpected native libraries: {libraries}')
        packaged_backend = archive.read('lib/arm64-v8a/libstari_backend.so')
        for name in libraries:
            verify_no_local_paths(archive.read(name))
        if packaged_backend != backend.read_bytes():
            raise ValueError('APK contains a different Rust backend from the current build')
        verify_elf(packaged_backend)
        verify_elf(archive.read('lib/arm64-v8a/libandroidx.graphics.path.so'))
        return len(classes)

def verify_elf(elf):
    if elf[:5] != b'\x7fELF\x02' or struct.unpack_from('<HH', elf, 16) != (3, 183):
        raise ValueError('Expected arm64 ELF64 backend')
    offset = struct.unpack_from('<Q', elf, 32)[0]
    size, count = struct.unpack_from('<HH', elf, 54)
    for i in range(count):
        pos = offset + i*size
        kind = struct.unpack_from('<I', elf, pos)[0]
        alignment = struct.unpack_from('<Q', elf, pos+48)[0]
        if kind == 1 and alignment < 16384: raise ValueError('Backend LOAD segment needs 16KiB alignment')

def require_fresh(artifact, inputs):
    if not artifact.is_file(): raise ValueError(f'Missing build artifact: {artifact}')
    modified = [path for path in inputs if path.is_file() and path.stat().st_mtime_ns > artifact.stat().st_mtime_ns]
    if modified: raise ValueError(f'Build artifact is older than its sources: {modified[0]}')

def local_source_files():
    files = [ROOT / name for name in ('.gitattributes', '.gitignore', 'LICENSE', 'README.md',
                                      'Cargo.toml', 'Cargo.lock', 'rust-toolchain.toml', 'release.properties',
                                      'releases/README.md', 'android/framework-stubs/README.md')]
    files += [ANDROID / name for name in ('build.gradle.kts', 'settings.gradle.kts', 'gradle.properties',
                                            'gradlew', 'gradlew.bat', 'app/build.gradle.kts', 'app/proguard-rules.pro')]
    folders = ['.github', 'android/app/src', 'android/framework-stubs/src', 'android/gradle/wrapper', 'crates', 'protocol', 'docs']
    for folder in folders:
        files.extend(path for path in (ROOT / folder).rglob('*') if path.is_file())
    files += [path for path in (ROOT/'scripts').iterdir() if path.is_file() and path.suffix in {'.ps1', '.py', '.sql'}]
    return sorted(files)

def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT)

def package_source(archive_path, release_tag):
    prefix = f'{archive_path.stem}/'
    if release_tag:
        data = git('archive', '--format=zip', f'--prefix={prefix}', release_tag)
        archive_path.write_bytes(data)
        return
    with zipfile.ZipFile(archive_path, 'w', zipfile.ZIP_DEFLATED) as archive:
        for path in local_source_files():
            entry = zipfile.ZipInfo(prefix + path.relative_to(ROOT).as_posix())
            entry.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(entry, path.read_bytes())

def verify_android_package(apk):
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    if not sdk:
        raise ValueError('Set ANDROID_HOME or ANDROID_SDK_ROOT for APK signature verification')
    build_tools = Path(sdk) / 'build-tools' / '37.0.0'
    apksigner = build_tools / 'apksigner.bat'
    output = subprocess.check_output([str(apksigner), 'verify', '--print-certs', str(apk)], text=True)
    digests = set(re.findall(r'^(?:Signer #\d+ certificate|V[1-4] Signer: certificate) SHA-256 digest: ([0-9a-f]{64})$',
                             output, re.MULTILINE | re.IGNORECASE))
    if len(digests) != 1:
        raise ValueError('Expected one APK signing certificate in apksigner output')
    subprocess.run([str(build_tools / 'zipalign.exe'), '-c', '-P', '16', '4', str(apk)], check=True)
    return digests.pop().lower()

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--tag', help='Create the source ZIP from this version’s existing Git tag')
    args = parser.parse_args()
    with (ROOT / 'Cargo.toml').open('rb') as source:
        backend_version = tomllib.load(source)['workspace']['package']['version']
    if backend_version != VERSION:
        raise ValueError(f'Cargo workspace version {backend_version} differs from APK version {VERSION}')
    commit = git('rev-parse', 'HEAD').strip().decode() if (ROOT / '.git').exists() else None
    dirty = bool(git('status', '--porcelain')) if commit else None
    if args.tag:
        if args.tag != f'v{VERSION}' or not commit or dirty or git('rev-parse', f'{args.tag}^{{commit}}').strip().decode() != commit:
            raise ValueError('Tagged packaging requires a clean tree at the matching version tag')
    apk = ANDROID / 'app/build/outputs/apk/release/app-release.apk'
    metadata = json.loads(apk.with_name('output-metadata.json').read_text(encoding='utf-8'))
    elements = metadata['elements']
    if (metadata['applicationId'] != APPLICATION_ID or metadata['variantName'] != 'release'
            or len(elements) != 1 or elements[0]['outputFile'] != apk.name
            or elements[0]['versionName'] != VERSION or elements[0]['versionCode'] != VERSION_CODE
            or metadata.get('minSdkVersionForDexing') != MIN_SDK):
        raise ValueError(f'Release metadata does not match StariM RS {VERSION} (versionCode {VERSION_CODE})')
    backend = ROOT / 'target/aarch64-linux-android/release/libstari_backend.so'
    android_inputs = list((ANDROID/'app/src/main').rglob('*')) + list((ANDROID/'framework-stubs/src').rglob('*'))
    android_inputs += [ANDROID/p for p in ['app/build.gradle.kts','app/proguard-rules.pro','build.gradle.kts','gradle.properties',
                                          'settings.gradle.kts','gradle/wrapper/gradle-wrapper.properties']]
    android_inputs += [ROOT/'protocol/monitor.proto', ROOT/'release.properties']
    require_fresh(apk, android_inputs)
    require_fresh(backend, list((ROOT/'crates').rglob('*.rs')) + list((ROOT/'crates').rglob('Cargo.toml'))
                  + [ROOT/'Cargo.toml',ROOT/'Cargo.lock',ROOT/'protocol/monitor.proto'])
    count = verify_apk(apk, backend)
    signer = verify_android_package(apk)
    release_dir = RELEASES / VERSION
    release_dir.mkdir(parents=True, exist_ok=True)
    apk_name = f'StariM-RS-{VERSION}.apk'
    shutil.copy2(apk, release_dir / apk_name)
    source_name = f'StariM-RS-{VERSION}-source.zip'
    package_source(release_dir / source_name, args.tag)
    icon_name = 'StariM-RS-icon.png'
    shutil.copy2(ROOT / 'docs/app-icon.png', release_dir / icon_name)
    emulator_scripts = ['open-emulator.cmd', 'close-emulator.cmd']
    for name in emulator_scripts:
        source = ROOT / 'scripts' / name
        if not source.is_file():
            continue
        contents = source.read_text(encoding='ascii')
        if name == 'open-emulator.cmd':
            contents = (contents.replace('@APK_NAME@', apk_name)
                        .replace('@APPLICATION_ID@', APPLICATION_ID)
                        .replace('@VERSION_CODE@', str(VERSION_CODE)))
        (release_dir / name).write_text(contents, encoding='ascii', newline='\r\n')
    manifest = {
        'version': VERSION, 'version_code': VERSION_CODE, 'application_id': APPLICATION_ID, 'min_sdk': MIN_SDK, 'protocol': 3,
        'variant': 'single APK, arm64, minified release, debug-signed beta',
        'git_commit': commit, 'working_tree_modified': dirty, 'source_tag': args.tag, 'signer_sha256': signer,
        'verification': {'dex_defined_classes': count, 'compile_only_stubs_absent': True,
                         'backend_16k_alignment': True, 'apk_16k_alignment': True},
        'artifacts': []
    }
    lines = []
    for name in [apk_name, source_name, icon_name]:
        path = release_dir/name
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        manifest['artifacts'].append({'file': name, 'bytes': path.stat().st_size, 'sha256': digest})
        lines.append(f'{digest}  {name}')
    (release_dir/'SHA256SUMS.txt').write_text('\n'.join(lines)+'\n', encoding='utf8')
    (release_dir/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n',encoding='utf8')
    print(json.dumps(manifest,ensure_ascii=False,indent=2))

if __name__ == '__main__': main()
