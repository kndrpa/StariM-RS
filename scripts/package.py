"""Package verified local builds; never installs or publishes anything."""
from pathlib import Path
import hashlib, json, shutil, struct, zipfile

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / 'android'
RELEASES = ROOT / 'releases'
VERSION = '1.0.0'
VERSION_CODE = 33
APPLICATION_ID = 'io.stari.monitor.rs'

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

def verify_apk(apk):
    with zipfile.ZipFile(apk) as archive:
        names = set(archive.namelist())
        required = {'META-INF/xposed/java_init.list', 'META-INF/xposed/module.prop', 'META-INF/xposed/scope.list'}
        if not required <= names: raise ValueError('Missing modern Xposed metadata')
        if archive.read('assets/licenses/STARI-GPL-3.0.txt') != (ROOT/'LICENSE').read_bytes():
            raise ValueError('APK project license does not match LICENSE')
        notices = 'licenses/THIRD_PARTY_NOTICES.txt'
        if archive.read(f'assets/{notices}') != (ANDROID/'app/src/main/assets'/notices).read_bytes():
            raise ValueError('APK notices do not match the source tree')
        classes = set()
        for name in names:
            if name.startswith('classes') and name.endswith('.dex'): classes |= defined_classes(archive.read(name))
        if 'Landroid/window/TaskFpsCallback;' in classes or any(c.startswith('Lio/github/libxposed/api/') for c in classes):
            raise ValueError('Compile-only framework/Xposed APIs must not be packaged')
        if 'Lio/stari/monitor/next/systemui/TaskFpsProbe$Callback;' not in classes:
            raise ValueError('Task FPS implementation is absent')
        if 'Lio/stari/monitor/next/root/BackendRootService;' not in classes:
            raise ValueError('Root Binder service is absent')
        if {'Lio/stari/monitor/next/ui/InterfacePreviewActivity;',
            'Lio/stari/monitor/next/diagnostics/DiagnosticSmokeActivity;',
            'Lio/stari/monitor/next/diagnostics/IpcSmokeService;',
            'Lio/stari/monitor/next/root/NativeSmokeActivity;'} & classes:
            raise ValueError('Debug activities must not be shipped')
        libraries = {n for n in names if n.startswith('lib/') and n.endswith('.so')}
        if libraries != {'lib/arm64-v8a/libstari_backend.so', 'lib/arm64-v8a/libandroidx.graphics.path.so'}:
            raise ValueError(f'Unexpected native libraries: {libraries}')
        for library in libraries: verify_elf(archive.read(library))
        return len(classes)

def verify_elf(binary):
    elf = binary if isinstance(binary, bytes) else binary.read_bytes()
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

def package_source(archive_path):
    files = [ROOT / name for name in ('.gitattributes', '.gitignore', 'LICENSE', 'README.md',
                                      'Cargo.toml', 'Cargo.lock', 'rust-toolchain.toml',
                                      'releases/README.md', 'android/framework-stubs/README.md')]
    files += [ANDROID / name for name in ('build.gradle.kts', 'settings.gradle.kts', 'gradle.properties',
                                            'gradlew', 'gradlew.bat', 'app/build.gradle.kts', 'app/proguard-rules.pro')]
    folders = ['.github', 'android/app/src', 'android/framework-stubs/src', 'android/gradle/wrapper', 'crates', 'protocol', 'docs']
    for folder in folders:
        files.extend(path for path in (ROOT / folder).rglob('*') if path.is_file())
    files += list((ROOT/'scripts').glob('*.ps1')) + list((ROOT/'scripts').glob('*.py'))
    with zipfile.ZipFile(archive_path, 'w', zipfile.ZIP_DEFLATED) as archive:
        for path in sorted(files):
            archive.write(path, Path(archive_path.stem) / path.relative_to(ROOT))

def main():
    apk = ANDROID / 'app/build/outputs/apk/release/app-release.apk'
    metadata = json.loads(apk.with_name('output-metadata.json').read_text(encoding='utf-8'))
    elements = metadata['elements']
    if (metadata['applicationId'] != APPLICATION_ID or metadata['variantName'] != 'release'
            or len(elements) != 1 or elements[0]['outputFile'] != apk.name
            or elements[0]['versionName'] != VERSION or elements[0]['versionCode'] != VERSION_CODE):
        raise ValueError(f'Release metadata does not match StariM RS {VERSION} (versionCode {VERSION_CODE})')
    backend = ROOT / 'target/aarch64-linux-android/release/libstari_backend.so'
    android_inputs = list((ANDROID/'app/src/main').rglob('*')) + list((ANDROID/'framework-stubs/src').rglob('*'))
    android_inputs += [ANDROID/p for p in ['app/build.gradle.kts','app/proguard-rules.pro','build.gradle.kts','gradle.properties',
                                          'settings.gradle.kts','gradle/wrapper/gradle-wrapper.properties']]
    android_inputs += [ROOT/'protocol/monitor.proto']
    require_fresh(apk, android_inputs)
    require_fresh(backend, list((ROOT/'crates').rglob('*.rs')) + list((ROOT/'crates').rglob('Cargo.toml'))
                  + [ROOT/'Cargo.toml',ROOT/'Cargo.lock',ROOT/'protocol/monitor.proto'])
    count = verify_apk(apk)
    verify_elf(backend)
    release_dir = RELEASES / VERSION
    release_dir.mkdir(parents=True, exist_ok=True)
    apk_name = f'StariM-RS-{VERSION}.apk'
    shutil.copy2(apk, release_dir / apk_name)
    source_name = f'StariM-RS-{VERSION}-source.zip'
    package_source(release_dir / source_name)
    icon_name = 'StariM-RS-icon.png'
    shutil.copy2(ROOT / 'docs/app-icon.png', release_dir / icon_name)
    emulator_scripts = ['open-emulator.cmd', 'close-emulator.cmd']
    for name in emulator_scripts:
        source = ROOT / 'scripts' / name
        if not source.is_file():
            continue
        contents = source.read_text(encoding='ascii')
        if name == 'open-emulator.cmd':
            contents = contents.replace('@APK_NAME@', apk_name).replace('@VERSION_CODE@', str(VERSION_CODE))
        (release_dir / name).write_text(contents, encoding='ascii', newline='\r\n')
    manifest = {
        'version': VERSION, 'version_code': VERSION_CODE, 'application_id': APPLICATION_ID, 'protocol': 1,
        'variant': 'single APK, arm64, minified release, debug-signed beta',
        'verification': {'dex_defined_classes': count, 'compile_only_stubs_absent': True, 'backend_16k_alignment': True},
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
