package me.s0nd3r.rustgram.botstudio.contract;

public interface BotLogSink {
    void onStdout(String line);
    void onStderr(String line);
}
