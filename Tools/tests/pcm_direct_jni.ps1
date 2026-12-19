<#
Host JVM integration test for the actual PCM JNI export and DSP implementation.
Builds only that boundary in a temporary cdylib, avoiding Android-only tgnet
registration in the full library's JNI_OnLoad. Requires cargo, rustc and JDK.
This verifies JNI contracts on a JVM; APK/ART device verification is separate.
#>
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$dsp = [IO.File]::ReadAllText((Join-Path $repoRoot 'rustgram-core/src/media/dsp.rs')).Replace('uniffi::Record', '')
$ndk = [IO.File]::ReadAllText((Join-Path $repoRoot 'rustgram-core/src/media/ndk_media.rs'))
$symbol = 'pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeMixStereoPcm16Direct('
$start = $ndk.IndexOf($symbol)
$end = $ndk.IndexOf('#[no_mangle]', $start)
if ($start -lt 0 -or $end -lt 0) { throw 'PCM JNI export source boundary not found' }
$native = $ndk.Substring($start, $end - $start)
$workPath = Join-Path ([IO.Path]::GetTempPath()) ('rustgram-pcm-jni-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path (Join-Path $workPath 'src'), (Join-Path $workPath 'android/graphics'), (Join-Path $workPath 'classes') | Out-Null
[IO.File]::WriteAllText((Join-Path $workPath 'Cargo.toml'), @'
[package]
name = "rustgram-pcm-jni-test"
version = "0.1.0"
edition = "2021"
[lib]
crate-type = ["cdylib"]
[dependencies]
jni = { version = "0.21", default-features = false }
'@)
[IO.File]::WriteAllText((Join-Path $workPath 'src/lib.rs'), @"
#![allow(dead_code)]
mod dsp { $dsp }
use dsp::mix_and_enhance_stereo_pcm16_into;
use jni::{JNIEnv, objects::{JClass, JByteBuffer, JFloatArray}, sys::{jint, jfloat}};
#[no_mangle]
$native
"@)
[IO.File]::WriteAllText((Join-Path $workPath 'android/graphics/Bitmap.java'), 'package android.graphics; public class Bitmap {}')
& cargo build --offline --manifest-path (Join-Path $workPath 'Cargo.toml')
if ($LASTEXITCODE -ne 0) { throw "JNI test cdylib compilation failed: $workPath" }
$isWin = $IsWindows -or ($env:OS -eq 'Windows_NT')
$libraryName = if ($isWin) { 'rustgram_pcm_jni_test.dll' } elseif ($IsMacOS) { 'librustgram_pcm_jni_test.dylib' } else { 'librustgram_pcm_jni_test.so' }
$targetRoot = if ($env:CARGO_TARGET_DIR) { $env:CARGO_TARGET_DIR } else { Join-Path $workPath 'target' }
$libraryPath = Join-Path $targetRoot "debug/$libraryName"
$classes = Join-Path $workPath 'classes'
& javac -d $classes (Join-Path $workPath 'android/graphics/Bitmap.java') (Join-Path $repoRoot 'TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustNativeBridge.java') (Join-Path $PSScriptRoot 'RustPcmDirectTest.java')
if ($LASTEXITCODE -ne 0) { throw 'JNI Java harness compilation failed' }
& java -cp $classes RustPcmDirectTest $libraryPath
if ($LASTEXITCODE -ne 0) { throw 'PCM JNI integration checks failed' }
