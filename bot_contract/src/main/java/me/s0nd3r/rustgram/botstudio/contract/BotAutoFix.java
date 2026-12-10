package me.s0nd3r.rustgram.botstudio.contract;

public final class BotAutoFix {
    public final String title;
    public final String description;
    public final String fileName;
    public final int lineNumber;
    public final String fixedLineContent;

    public BotAutoFix(String title, String description, String fileName, int lineNumber, String fixedLineContent) {
        this.title = title;
        this.description = description;
        this.fileName = fileName;
        this.lineNumber = lineNumber;
        this.fixedLineContent = fixedLineContent;
    }
}
