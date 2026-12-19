package me.s0nd3r.rustgram.core;

import java.nio.ByteBuffer;

/** Single-call JNI entry point for primitive dialog/filter snapshots. */
public final class RustDialogRules {
    private RustDialogRules() {}

    /**
     * Evaluates all supplied dialogs against every supplied filter.
     * Input/output format is documented by dialog_rules_stage.rs; output is
     * filter-major, one byte per dialog. False means Java must use its fallback.
     */
    public static native boolean nativeEvaluate(
            ByteBuffer input,
            ByteBuffer output,
            int dialogCount,
            int filterCount
    );
}
