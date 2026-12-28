package org.telegram.messenger;

import java.util.BitSet;
import java.util.Random;

public final class UploadPartPlanTest {
    private static void test(long size, int chunk, boolean stream, int resume, Random random) {
        long prefix = (long) resume * chunk;
        UploadPartPlan cursor = new UploadPartPlan(chunk, stream, prefix);
        int count = UploadPartPlan.count(size, chunk);
        BitSet seen = new BitSet(count);
        seen.set(0, resume);
        long bytes = prefix;
        long available = stream ? 0 : size;
        boolean finished = false;
        boolean recording = stream;
        while (!finished) {
            if (recording && available < size) available = Math.min(size, available + 1 + random.nextInt(3 * chunk));
            UploadPartPlan.Part part = cursor.poll(available, recording ? 0 : size);
            if (part == null) {
                assert recording;
                if (available == size || random.nextInt(20) == 0) recording = false;
                continue;
            }
            assert part.index >= 0 && part.index < count && !seen.get(part.index);
            assert part.offset == (long) part.index * chunk;
            assert part.length == Math.min(chunk, size - part.offset);
            if (recording) {
                assert part.index != 0 && part.length == chunk && part.offset + chunk < available && !part.last;
            }
            if (stream && part.index == 0) assert part.last && !recording;
            bytes += part.length;
            seen.set(part.index);
            finished = part.last;
        }
        assert seen.cardinality() == count && bytes == size;
        assert cursor.poll(size, size) == null;
    }

    public static void main(String[] args) {
        Random random = new Random(30257);
        for (int c : new int[] {32768, 131072, 524288}) {
            for (long n : new long[] {1, 1000, 1024, 1025, c - 1, c, c + 1, 2 * c, 2 * c + 1,
                    3 * c, 3 * c + 1024, 10 << 20, (1L << 31) + 1, 4L << 30}) {
                test(n, c, true, 0, random);
                test(n, c, false, 0, random);
                test(n, c, false, UploadPartPlan.count(n, c) - 1, random);
            }
            for (int i = 0; i < 2000; i++) {
                long n = 1 + random.nextInt(128 * c);
                test(n, c, true, 0, random);
                test(n, c, false, random.nextInt(UploadPartPlan.count(n, c)), random);
            }
            UploadPartPlan exact = new UploadPartPlan(c, true, 0);
            assert exact.poll(2L * c, 0) == null;
            assert exact.poll(2L * c + 1, 0).index == 1;
            try { exact.poll(2L * c, 2L * c); throw new AssertionError("truncation"); }
            catch (IllegalStateException expected) { }
            try { new UploadPartPlan(c, false, c + 1); throw new AssertionError("alignment"); }
            catch (IllegalArgumentException expected) { }
        }
        System.out.println("Streaming, finalization and resume checks passed");
    }
}
