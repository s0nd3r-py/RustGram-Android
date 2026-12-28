package org.telegram.messenger;

/** Single-writer cursor. Only the encoder's finalized length includes a stable MP4 header. */
final class UploadPartPlan {
    static final class Part {
        final int index;
        final long offset;
        final int length;
        final boolean last;

        Part(int index, int chunk, int length, boolean last) {
            this.index = index;
            this.offset = (long) index * chunk;
            this.length = length;
            this.last = last;
        }
    }

    final boolean streaming;
    private final int chunk;
    private int next;
    private boolean headerPending;
    private boolean done;
    private long streamedEnd;

    UploadPartPlan(int chunk, boolean streaming, long acknowledged) {
        if (chunk <= 0 || acknowledged < 0 || acknowledged % chunk != 0
                || acknowledged / chunk >= Integer.MAX_VALUE || streaming && acknowledged != 0) {
            throw new IllegalArgumentException("Invalid upload checkpoint");
        }
        this.chunk = chunk;
        this.streaming = headerPending = streaming;
        next = streaming ? 1 : (int) (acknowledged / chunk);
    }

    static int count(long size, int chunk) {
        if (size <= 0 || chunk <= 0 || (size - 1) / chunk >= Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid upload size");
        }
        return 1 + (int) ((size - 1) / chunk);
    }

    // finalSize == 0 while recording. Keep the last possible part until we know the
    // total count, including when the file ends exactly on a chunk boundary.
    Part poll(long available, long finalSize) {
        if (done) return null;
        if (finalSize == 0) {
            if (!streaming || available <= (next + 1L) * chunk) return null;
            streamedEnd = (next + 1L) * chunk;
            return new Part(next++, chunk, chunk, false);
        }
        int count = count(finalSize, chunk);
        if (next > count || next == count && !headerPending
                || streamedEnd >= finalSize) {
            throw new IllegalStateException("File shrank during upload");
        }
        if (next < count) {
            int index = next++;
            done = next == count && !headerPending;
            return new Part(index, chunk, (int) Math.min(chunk, finalSize - (long) index * chunk), done);
        }
        headerPending = false;
        done = true;
        return new Part(0, chunk, (int) Math.min(chunk, finalSize), true);
    }
}
