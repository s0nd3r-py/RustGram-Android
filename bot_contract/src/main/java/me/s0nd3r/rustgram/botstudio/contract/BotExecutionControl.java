package me.s0nd3r.rustgram.botstudio.contract;

public interface BotExecutionControl {
    boolean isStopRequested();
    boolean isPaused();
    void waitIfPaused() throws InterruptedException;
}
