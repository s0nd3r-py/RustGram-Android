package org.telegram.messenger;

import android.system.Os;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;

public final class AndroidUtilities {
    public static boolean failCopy;
    public static boolean shortCopy;
    private static final ArrayList<Runnable> uiTasks = new ArrayList<>();

    public static void runOnUIThread(Runnable task) { uiTasks.add(task); }

    public static void drainUi() {
        while (!uiTasks.isEmpty()) uiTasks.remove(0).run();
    }

    public static boolean copyFile(File source, File target) throws IOException {
        Os.boundary("before-copy:" + source.getName() + "->" + target.getName());
        if (failCopy) return false;
        if (shortCopy) {
            byte[] bytes = Files.readAllBytes(source.toPath());
            Files.write(target.toPath(), java.util.Arrays.copyOf(bytes, bytes.length / 2));
        } else {
            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        Os.boundary("after-copy:" + source.getName() + "->" + target.getName());
        return true;
    }
}
