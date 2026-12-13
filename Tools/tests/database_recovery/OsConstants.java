package android.system;

public final class OsConstants {
    public static final int O_RDONLY = 0;
    public static boolean S_ISDIR(int mode) { return (mode & 0170000) == 0040000; }
}
