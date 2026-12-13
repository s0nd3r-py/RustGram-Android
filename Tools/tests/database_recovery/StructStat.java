package android.system;

// Only the public stat field consumed by the production recovery method.
public final class StructStat {
    public final int st_mode;

    public StructStat(int mode) { st_mode = mode; }
}
