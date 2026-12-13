package org.telegram.messenger;

/**
 * Optional batch bridge for FileLoadOperation's missing-byte range planner.
 * The Java implementation remains the fallback and the authority if JNI is
 * unavailable or returns anything outside the checked response contract.
 */
final class FileRangesStage1 {

    static final int REMOVE_PART = 0;
    static final int ADD_PART = 1;
    static final int AVAILABLE_LENGTH = 2;
    static final int VALIDATE_RANGES = 3;

    private static final int MAX_RANGE_COUNT = 32768;
    private static volatile boolean nativeUnavailable;

    private FileRangesStage1() {
    }

    static boolean canCompute(int count) {
        return !nativeUnavailable && count >= 64 && count <= MAX_RANGE_COUNT;
    }

    private static native long[] nativeComputeMissingRanges(
            long[] ranges, int operation, long start, long end, long totalBytes, long downloadedBytes);

    /**
     * Returns [1, modified, count, start, end, ...] for updates, or
     * [1, availableLength, 0] for a query. A null result asks the caller to
     * execute its existing Java algorithm without applying native state.
     */
    static long[] compute(long[] ranges, int operation, long start, long end,
            long totalBytes, long downloadedBytes) {
        if (nativeUnavailable || !validInput(ranges, operation, start, end, totalBytes, downloadedBytes)) {
            return null;
        }
        try {
            long[] result = nativeComputeMissingRanges(
                    ranges, operation, start, end, totalBytes, downloadedBytes);
            if (!validResult(result, operation, end, totalBytes)) {
                nativeUnavailable = true;
                return null;
            }
            return result;
        } catch (LinkageError | RuntimeException error) {
            // The stage may be used before its native module has been linked.
            nativeUnavailable = true;
            return null;
        }
    }

    static Boolean validatePersistedMissingRanges(long[] ranges, long totalBytes, long tempLength) {
        if (ranges == null || !canCompute(ranges.length / 2)) {
            return null;
        }
        long[] result = compute(ranges, VALIDATE_RANGES, 0, 0, totalBytes, tempLength);
        return result == null ? null : result[1] == 1;
    }

    private static boolean validInput(long[] ranges, int operation, long start, long end,
            long totalBytes, long downloadedBytes) {
        if (ranges == null || ranges.length % 2 != 0 || ranges.length / 2 > MAX_RANGE_COUNT
                || totalBytes < 0 || downloadedBytes < 0) {
            return false;
        }
        if (operation != REMOVE_PART && operation != ADD_PART && operation != AVAILABLE_LENGTH
                && operation != VALIDATE_RANGES) {
            return false;
        }
        if (operation == AVAILABLE_LENGTH) {
            if (start < 0 || end < 0) {
                return false;
            }
        } else if (operation == VALIDATE_RANGES) {
            if (start != 0 || end != 0) {
                return false;
            }
        } else if (start < 0 || end < start || end > totalBytes) {
            return false;
        }
        for (int i = 0; i < ranges.length; i += 2) {
            if (ranges[i] < 0 || ranges[i + 1] < ranges[i] || ranges[i + 1] > totalBytes) {
                return false;
            }
        }
        return true;
    }

    private static boolean validResult(long[] result, int operation, long queryLength, long totalBytes) {
        if (result == null || result.length < 3 || result[0] != 1) {
            return false;
        }
        if (operation == AVAILABLE_LENGTH) {
            return result.length == 3 && result[2] == 0 && result[1] >= 0 && result[1] <= queryLength;
        }
        if (operation == VALIDATE_RANGES) {
            return result.length == 3 && result[2] == 0 && (result[1] == 0 || result[1] == 1);
        }
        if ((result[1] != 0 && result[1] != 1) || result[2] < 0 || result[2] > MAX_RANGE_COUNT + 1
                || result.length != 3 + result[2] * 2) {
            return false;
        }
        for (int i = 3; i < result.length; i += 2) {
            if (result[i] < 0 || result[i + 1] < result[i] || result[i + 1] > totalBytes) {
                return false;
            }
        }
        return true;
    }
}
