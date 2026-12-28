package me.s0nd3r.rustgram.plugins;

oneway interface IPluginResult {
    void complete(in byte[] response);
}
