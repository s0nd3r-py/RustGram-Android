<#
Host JVM regression tests for the actual SQLite JNI exports and bundled SQLite.
Includes the complete production module and real buffer pool in a temporary cdylib,
without the full library's Android-only JNI_OnLoad. Run in CI after the locked core
checks populate Cargo's cache. This does not replace APK/ART device verification.
#>
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$workPath = Join-Path ([IO.Path]::GetTempPath()) ('rustgram-sqlite-jni-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path (Join-Path $workPath 'src/tgnet'), (Join-Path $workPath 'classes') | Out-Null
[IO.File]::WriteAllText((Join-Path $workPath 'Cargo.toml'), @'
[package]
name = "rustgram-sqlite-jni-test"
version = "0.1.0"
edition = "2021"
[lib]
crate-type = ["cdylib"]
[dependencies]
jni = { version = "0.21", default-features = false }
rusqlite = { version = "0.44", features = ["bundled", "blob", "backup"] }
'@)
Copy-Item (Join-Path $repoRoot 'rustgram-core/src/jni_sqlite.rs') (Join-Path $workPath 'src/jni_sqlite.rs')
Copy-Item (Join-Path $repoRoot 'rustgram-core/src/tgnet/buffers.rs') (Join-Path $workPath 'src/tgnet/buffers.rs')
# Keep the real pool's error type without importing Android/network modules or tests.
$tgnet = [IO.File]::ReadAllText((Join-Path $repoRoot 'rustgram-core/src/tgnet/mod.rs'))
$start = $tgnet.IndexOf('#[derive(Debug, Clone, PartialEq, Eq)]')
if ($start -lt 0) { throw 'TgNetError source start not found' }
$end = $tgnet.IndexOf('#[cfg(test)]', $start)
if ($end -lt 0) { throw 'TgNetError source end not found' }
[IO.File]::WriteAllText((Join-Path $workPath 'src/tgnet/mod.rs'), "pub mod buffers;`n" + $tgnet.Substring($start, $end - $start))
[IO.File]::WriteAllText((Join-Path $workPath 'src/lib.rs'), @'
#![allow(dead_code)]
mod tgnet;
mod jni_sqlite;
'@)
& cargo build --offline --manifest-path (Join-Path $workPath 'Cargo.toml')
if ($LASTEXITCODE -ne 0) { throw "SQLite JNI test cdylib compilation failed: $workPath" }
$libraryName = if ($IsWindows) { 'rustgram_sqlite_jni_test.dll' } elseif ($IsMacOS) { 'librustgram_sqlite_jni_test.dylib' } else { 'librustgram_sqlite_jni_test.so' }
$targetPath = if ($env:CARGO_TARGET_DIR) { [IO.Path]::GetFullPath($env:CARGO_TARGET_DIR) } else { Join-Path $workPath 'target' }
$classes = Join-Path $workPath 'classes'
$stubs = @(Get-ChildItem (Join-Path $PSScriptRoot 'sqlite_jni/org/telegram/SQLite/*.java') | ForEach-Object { $_.FullName })
& javac -d $classes @stubs (Join-Path $repoRoot 'TMessagesProj/src/main/java/org/telegram/SQLite/SQLiteException.java') (Join-Path $PSScriptRoot 'RustSqliteDirectTest.java')
if ($LASTEXITCODE -ne 0) { throw 'SQLite JNI Java harness compilation failed' }
& java -Xcheck:jni -cp $classes RustSqliteDirectTest (Join-Path $targetPath "debug/$libraryName")
if ($LASTEXITCODE -ne 0) { throw 'SQLite JNI integration checks failed' }
