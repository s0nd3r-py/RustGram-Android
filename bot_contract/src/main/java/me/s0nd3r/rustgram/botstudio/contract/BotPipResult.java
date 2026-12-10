package me.s0nd3r.rustgram.botstudio.contract;

import java.util.List;

public final class BotPipResult {
    public final boolean success;
    public final List<String> installedPackages;
    public final String message;

    public BotPipResult(boolean success, List<String> installedPackages, String message) {
        this.success = success;
        this.installedPackages = installedPackages;
        this.message = message;
    }
}
