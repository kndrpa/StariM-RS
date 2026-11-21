param(
    [string]$AndroidSdk = $env:ANDROID_HOME,
    [string]$AndroidNdk = $env:ANDROID_NDK_HOME
)
$ErrorActionPreference = 'Stop'
$projectPath = Split-Path $PSScriptRoot -Parent
$androidPath = Join-Path $projectPath 'android'
Push-Location $projectPath
try {
    if (-not $AndroidSdk) { $AndroidSdk = $env:ANDROID_SDK_ROOT }
    if ($AndroidSdk) { $env:ANDROID_HOME = $AndroidSdk }
    if (-not $AndroidNdk -and $AndroidSdk) {
        $AndroidNdk = Join-Path $AndroidSdk 'ndk/30.0.16248370'
    }
    if (-not $AndroidNdk -or -not (Test-Path -LiteralPath $AndroidNdk -PathType Container)) {
        throw 'Set ANDROID_NDK_HOME to NDK r30, or install it with: android sdk install "ndk;30.0.16248370"'
    }
    $ndkProperties = Join-Path $AndroidNdk 'source.properties'
    if (-not (Test-Path -LiteralPath $ndkProperties) -or
        -not (Select-String -LiteralPath $ndkProperties -Pattern '^Pkg\.Revision\s*=\s*30\.0\.16248370\s*$' -Quiet)) {
        throw "Expected NDK 30.0.16248370 at $AndroidNdk. Set ANDROID_NDK_HOME or pass -AndroidNdk."
    }
    $linkerPath = Join-Path $AndroidNdk 'toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android29-clang.cmd'
    $env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = (Resolve-Path -LiteralPath $linkerPath).Path
    Write-Host "Using shared NDK: $AndroidNdk"
    python scripts/bootstrap.py
    if ($LASTEXITCODE) { throw 'Tool bootstrap failed' }
    cargo fmt --all --check
    if ($LASTEXITCODE) { throw 'Rust formatting failed' }
    cargo test --workspace --locked
    if ($LASTEXITCODE) { throw 'Rust tests failed' }
    cargo clippy --workspace --all-targets --locked -- -D warnings
    if ($LASTEXITCODE) { throw 'Rust checks failed' }
    rustup target add aarch64-linux-android
    if ($LASTEXITCODE) { throw 'Rust Android target unavailable' }
    cargo clippy --target aarch64-linux-android --locked -p stari-daemon --lib -- -D warnings
    if ($LASTEXITCODE) { throw 'Android Rust checks failed' }
    cargo build --release --target aarch64-linux-android --locked -p stari-daemon --lib
    if ($LASTEXITCODE) { throw 'Android backend build failed' }
    $jniDirectory = Join-Path $androidPath 'app/build/rustJni/arm64-v8a'
    New-Item -ItemType Directory -Force -Path $jniDirectory | Out-Null
    Copy-Item -LiteralPath 'target/aarch64-linux-android/release/libstari_backend.so' -Destination $jniDirectory
    Push-Location $androidPath
    try {
        & ./gradlew.bat :app:assembleRelease :app:lintRelease :app:testDebugUnitTest --console=plain
        if ($LASTEXITCODE) { throw 'Android checks failed' }
    } finally { Pop-Location }
    python scripts/package.py
    if ($LASTEXITCODE) { throw 'Packaging verification failed' }
} finally { Pop-Location }
