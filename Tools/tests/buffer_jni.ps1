<#
Host JVM regression tests for the actual spoiler and pet direct-buffer exports.
Extracts the JNI exports and includes their real compute modules in a temporary
cdylib. Checks sliced memory aliasing, read-only views and output bounds before
mutation. This does not replace APK/ART rendering tests.
#>
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
function Read-RustSource([string] $name) {
    [IO.File]::ReadAllText((Join-Path $repoRoot "rustgram-core/src/$name.rs"))
}
function Get-SourceSection([string] $source, [string] $first, [string] $last) {
    $start = $source.IndexOf($first)
    if ($start -lt 0) { throw "Missing source boundary $first" }
    $end = $source.IndexOf($last, $start + $first.Length)
    if ($end -lt 0) { throw "Missing source boundary $last" }
    $source.Substring($start, $end - $start)
}
$ndk = Read-RustSource 'media/ndk_media'
$pet = Read-RustSource 'jni/jni_pet'
$spoilerExport = Get-SourceSection $ndk 'pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativeStepSpoilerParticles(' '#[no_mangle]'
$petExport = Get-SourceSection $pet 'pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetStep(' 'fn read_jstring('
$petState = Get-SourceSection $pet 'static NEXT_PET_ID:' '#[no_mangle]'
$petCreate = Get-SourceSection $pet 'pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetCreate(' '#[no_mangle]'
$petDestroy = Get-SourceSection $pet 'pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustNativeBridge_nativePetDestroy(' '#[no_mangle]'
$workPath = Join-Path ([IO.Path]::GetTempPath()) ('rustgram-buffer-jni-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path (Join-Path $workPath 'src'), (Join-Path $workPath 'android/graphics'), (Join-Path $workPath 'classes') | Out-Null
[IO.File]::WriteAllText((Join-Path $workPath 'Cargo.toml'), @'
[package]
name = "rustgram-buffer-jni-test"
version = "0.1.0"
edition = "2021"
[lib]
crate-type = ["cdylib"]
[dependencies]
jni = { version = "0.21", default-features = false }
dashmap = "6.0"
'@)
$modulePaths = @{
    jni_buffers = 'jni/jni_buffers'
    ui_math = 'features/ui_math'
    pet_engine = 'features/pet_engine'
    pet_sprites = 'features/pet_sprites'
}
foreach ($module in $modulePaths.Keys) {
    [IO.File]::WriteAllText((Join-Path $workPath "src/$module.rs"), (Read-RustSource $modulePaths[$module]))
}
[IO.File]::WriteAllText((Join-Path $workPath 'src/lib.rs'), @"
#![allow(dead_code)]
mod jni_buffers;
mod ui_math;
mod pet_engine;
mod pet_sprites;
use jni_buffers::{disjoint_regions, writable_direct_buffer};
use ui_math::{step_spoiler_particles, SPOILER_BUCKETS};
use pet_engine::{PetPaletteMode, PetWorldState, PlatformBubble};
use dashmap::DashMap;
use std::sync::{Mutex, OnceLock, atomic::{AtomicI64, Ordering}};
use jni::{JNIEnv, objects::{JClass, JByteBuffer, JFloatArray, JIntArray}, sys::{jint, jlong, jfloat, jboolean, JNI_TRUE, JNI_FALSE}};
$petState
#[no_mangle]
$petCreate
#[no_mangle]
$petDestroy
#[no_mangle]
$spoilerExport
#[no_mangle]
$petExport
"@)
[IO.File]::WriteAllText((Join-Path $workPath 'android/graphics/Bitmap.java'), 'package android.graphics; public class Bitmap {}')
& cargo build --offline --manifest-path (Join-Path $workPath 'Cargo.toml')
if ($LASTEXITCODE -ne 0) { throw "JNI test cdylib compilation failed: $workPath" }
$isWin = $IsWindows -or ($env:OS -eq 'Windows_NT')
$libraryName = if ($isWin) { 'rustgram_buffer_jni_test.dll' } elseif ($IsMacOS) { 'librustgram_buffer_jni_test.dylib' } else { 'librustgram_buffer_jni_test.so' }
$targetPath = if ($env:CARGO_TARGET_DIR) { [IO.Path]::GetFullPath($env:CARGO_TARGET_DIR) } else { Join-Path $workPath 'target' }
$classes = Join-Path $workPath 'classes'
& javac -d $classes (Join-Path $workPath 'android/graphics/Bitmap.java') (Join-Path $repoRoot 'TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustNativeBridge.java') (Join-Path $PSScriptRoot 'RustBufferDirectTest.java')
if ($LASTEXITCODE -ne 0) { throw 'JNI Java harness compilation failed' }
& java -cp $classes RustBufferDirectTest (Join-Path $targetPath "debug/$libraryName")
if ($LASTEXITCODE -ne 0) { throw 'Direct buffer JNI integration checks failed' }
