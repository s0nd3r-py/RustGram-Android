package org.telegram.messenger;

import java.util.Arrays;

/**
 * Calls the Rust batch expiration planner when available. Java retains the
 * authoritative fallback and validates every returned index before use.
 */
public final class FileExpirationPolicyGateway {

    private static final long MIN_VALID_LAST_USAGE = 316_000_000L;

    private FileExpirationPolicyGateway() {
    }

    public static int[] selectExpiredCandidates(long[] lastUsageTimes, long[] expiresBefore, int[] eligible) {
        if (!hasMatchingLengths(lastUsageTimes, expiresBefore, eligible)) {
            return new int[0];
        }
        int[] fallback = selectExpiredCandidatesJava(lastUsageTimes, expiresBefore, eligible);
        try {
            if (me.s0nd3r.rustgram.core.RustEventDispatcher.ensureInitialized()) {
                int[] planned = nativeSelectExpiredCandidates(lastUsageTimes, expiresBefore, eligible);
                if (isValidPlan(planned, lastUsageTimes, expiresBefore, eligible)
                        && Arrays.equals(planned, fallback)) {
                    return planned;
                }
                return fallback;
            }
        } catch (Throwable ignored) {
            // The Java plan is computed below, before the caller can delete anything.
        }
        return fallback;
    }

    static int[] selectExpiredCandidatesJava(long[] lastUsageTimes, long[] expiresBefore, int[] eligible) {
        if (!hasMatchingLengths(lastUsageTimes, expiresBefore, eligible)) {
            return new int[0];
        }
        int count = 0;
        for (int i = 0; i < lastUsageTimes.length; i++) {
            if (eligible[i] != 0 && lastUsageTimes[i] > MIN_VALID_LAST_USAGE && lastUsageTimes[i] < expiresBefore[i]) {
                count++;
            }
        }
        int[] result = new int[count];
        int out = 0;
        for (int i = 0; i < lastUsageTimes.length; i++) {
            if (eligible[i] != 0 && lastUsageTimes[i] > MIN_VALID_LAST_USAGE && lastUsageTimes[i] < expiresBefore[i]) {
                result[out++] = i;
            }
        }
        return result;
    }

    private static boolean hasMatchingLengths(long[] lastUsageTimes, long[] expiresBefore, int[] eligible) {
        return lastUsageTimes != null && expiresBefore != null && eligible != null
                && lastUsageTimes.length == expiresBefore.length
                && lastUsageTimes.length == eligible.length;
    }

    private static boolean isValidPlan(int[] planned, long[] lastUsageTimes, long[] expiresBefore, int[] eligible) {
        if (planned == null) {
            return false;
        }
        int previous = -1;
        for (int index : planned) {
            if (index <= previous || index < 0 || index >= lastUsageTimes.length
                    || eligible[index] == 0
                    || lastUsageTimes[index] <= MIN_VALID_LAST_USAGE
                    || lastUsageTimes[index] >= expiresBefore[index]) {
                return false;
            }
            previous = index;
        }
        return true;
    }

    private static native int[] nativeSelectExpiredCandidates(long[] lastUsageTimes, long[] expiresBefore, int[] eligible);
}
