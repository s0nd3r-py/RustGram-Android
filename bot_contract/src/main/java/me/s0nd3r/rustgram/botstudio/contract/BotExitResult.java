package me.s0nd3r.rustgram.botstudio.contract;

public final class BotExitResult {
    public final int exitCode;
    public final String missingPackage;
    public final String errorSummary;
    public final BotAutoFix autoFix;

    public BotExitResult(int exitCode, String missingPackage, String errorSummary, BotAutoFix autoFix) {
        this.exitCode = exitCode;
        this.missingPackage = missingPackage;
        this.errorSummary = errorSummary;
        this.autoFix = autoFix;
    }
}
