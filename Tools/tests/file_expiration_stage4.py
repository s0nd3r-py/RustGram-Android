#!/usr/bin/env python3
"""Host regression for expiration planning and the Java native-error fallback."""
from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
GATEWAY = ROOT / 'TMessagesProj/src/main/java/org/telegram/messenger/FileExpirationPolicyGateway.java'
AUTO_DELETE = ROOT / 'TMessagesProj/src/main/java/org/telegram/messenger/AutoDeleteMediaTask.java'

rust_dispatcher_stub = r'''
package me.s0nd3r.rustgram.core;
public final class RustEventDispatcher {
    public static boolean ensureInitialized() { return true; }
}
'''

java_harness = r'''
package org.telegram.messenger;
import java.util.Arrays;
public final class FileExpirationStage4Harness {
    private static void expect(int[] actual, int... wanted) {
        if (!Arrays.equals(actual, wanted)) {
            throw new AssertionError("actual=" + Arrays.toString(actual) + " expected=" + Arrays.toString(wanted));
        }
    }
    public static void main(String[] args) {
        long[] lastUsage = {316000000L, 316000001L, 319999999L, 320000000L,
                319000000L, 319000000L, 319000000L, 319000000L, 0L};
        // Per-chat keep rules produce different cutoffs; excluded rows model
        // forever/unknown cache entries and files in use at snapshot time.
        long[] expiresBefore = {400000000L, 400000000L, 320000000L, 320000000L,
                318000000L, 320000000L, 320000000L, 320000000L, 320000000L};
        int[] eligible = {1, 1, 1, 1, 1, 1, 0, 0, 1};
        // The unresolved native symbol forces the production fallback path.
        expect(FileExpirationPolicyGateway.selectExpiredCandidates(lastUsage, expiresBefore, eligible), 1, 2, 5);
        expect(FileExpirationPolicyGateway.selectExpiredCandidates(new long[0], new long[0], new int[0]));
        expect(FileExpirationPolicyGateway.selectExpiredCandidates(new long[] {400000000L}, new long[0], new int[] {1}));
        System.out.println("file expiration Stage 4 fallback: OK");
    }
}
'''

with tempfile.TemporaryDirectory() as temp:
    temp_path = Path(temp)
    stub_path = temp_path / 'RustEventDispatcher.java'
    harness_path = temp_path / 'FileExpirationStage4Harness.java'
    stub_path.write_text(rust_dispatcher_stub, encoding='utf-8')
    harness_path.write_text(java_harness, encoding='utf-8')
    subprocess.run([
        'javac', '-encoding', 'UTF-8', '-d', temp,
        str(stub_path), str(GATEWAY), str(harness_path),
    ], check=True)
    subprocess.run([
        'java', '-cp', temp, 'org.telegram.messenger.FileExpirationStage4Harness',
    ], check=True, timeout=30)

source = AUTO_DELETE.read_text(encoding='utf-8')
assert 'FileExpirationPolicyGateway.selectExpiredCandidates(lastUsageTimes, expiresBefore, eligible)' in source
assert source.index('usingFilePaths.contains(file.file.getPath())', source.index('int[] candidateIndices')) < source.index('file.file.delete()', source.index('int[] candidateIndices'))
print('AutoDeleteMediaTask snapshot, gateway and pre-delete in-use check: OK')
