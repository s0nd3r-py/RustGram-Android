package me.s0nd3r.rustgram.plugins;

import me.s0nd3r.rustgram.plugins.IPluginResult;
import android.os.ParcelFileDescriptor;

oneway interface IPluginRuntime {
    void prepare(IPluginResult result);
    void execute(in byte[] request, in ParcelFileDescriptor source, IPluginResult result);
}
