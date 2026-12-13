<#
CI-only host regressions for JNI-03/04/05/06. Uses the complete production image
modules and actual JNI exports, removing only Android cfg gates/UniFFI Record
derive for the host fixture. The three NDK bitmap functions are mocked; this
does not verify Android pixel locking, production JNI_OnLoad, or UniFFI wiring.
Run after the locked core checks have populated Cargo's registry cache.
#>
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$fixtureRoot = Join-Path $PSScriptRoot 'jni_boundary'
$workPath = Join-Path ([IO.Path]::GetTempPath()) ('rustgram-jni-boundary-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path (Join-Path $workPath 'src'), (Join-Path $workPath 'classes') | Out-Null
function Read-CoreSource([string] $name) {
    [IO.File]::ReadAllText((Join-Path $repoRoot "rustgram-core/src/$name.rs"))
}
[IO.File]::WriteAllText((Join-Path $workPath 'Cargo.toml'), @'
[package]
name = "rustgram-jni-boundary-test"
version = "0.1.0"
edition = "2021"
[lib]
crate-type = ["cdylib"]
[dependencies]
jni = { version = "0.21", default-features = false }
rayon = "1.10"
[profile.release]
opt-level = "z"
lto = "thin"
codegen-units = 4
panic = "abort"
'@)
foreach ($name in @('jni_buffers', 'bitmap_blur')) {
    [IO.File]::WriteAllText((Join-Path $workPath "src/$name.rs"), (Read-CoreSource $name))
}
$image = (Read-CoreSource 'jni_image').Replace('#[cfg(target_os = "android")]', '')
[IO.File]::WriteAllText((Join-Path $workPath 'src/jni_image.rs'), $image)
$fx = (Read-CoreSource 'image_fx').Replace('uniffi::Record, ', '')
if ($fx.Contains('uniffi::')) { throw 'Unexpected UniFFI annotation in image fixture' }
[IO.File]::WriteAllText((Join-Path $workPath 'src/image_fx.rs'), $fx)
Copy-Item (Join-Path $fixtureRoot 'lib.rs') (Join-Path $workPath 'src/lib.rs')
$manifest = Join-Path $workPath 'Cargo.toml'
$targetPath = Join-Path $workPath 'target'
& cargo build --release --offline --manifest-path $manifest --target-dir $targetPath
if ($LASTEXITCODE -ne 0) { throw "JNI boundary cdylib compilation failed: $workPath" }
& cargo test --release --offline --lib --manifest-path $manifest --target-dir $targetPath
if ($LASTEXITCODE -ne 0) { throw "Image boundary Rust unit checks failed: $workPath" }
$libraryName = if ($IsWindows) { 'rustgram_jni_boundary_test.dll' } elseif ($IsMacOS) { 'librustgram_jni_boundary_test.dylib' } else { 'librustgram_jni_boundary_test.so' }
$libraryPath = Join-Path $targetPath "release/$libraryName"
$classes = Join-Path $workPath 'classes'
$javaSources = @(Get-ChildItem -Path $fixtureRoot -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
& javac -d $classes @javaSources
if ($LASTEXITCODE -ne 0) { throw "JNI boundary Java compilation failed: $workPath" }
foreach ($case in @('cdt-valid', 'cdt-reject', 'bitmap-scaler', 'bitmap-qr', 'downscale')) {
    # Separate JVMs keep any native abort out of the other fixture groups.
    & java -Xcheck:jni -cp $classes JniBoundaryTest $libraryPath $case
    if ($LASTEXITCODE -ne 0) { throw "JNI boundary group '$case' failed: $workPath" }
}
Write-Host "JNI boundary checks passed; fixture build retained at $workPath"
