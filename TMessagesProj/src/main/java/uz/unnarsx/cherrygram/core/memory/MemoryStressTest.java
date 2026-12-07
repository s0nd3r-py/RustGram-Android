/**
 * This file is part of RustGram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 *
 * Repository: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.core.memory;

import java.util.ArrayList;
import java.util.List;

public class MemoryStressTest {

    private static final List<byte[]> memoryLeakList = new ArrayList<>();

    public static void fillHeapToTriggerMonitor() {
        new Thread(() -> {
            try {
                while (true) {
                    byte[] chunk = new byte[20 * 1024 * 1024];
                    memoryLeakList.add(chunk);

                    Thread.sleep(500);
                }
            } catch (OutOfMemoryError e) {
                e.printStackTrace();
            } catch (InterruptedException e) {
                e.printStackTrace();
            }
        }).start();
    }
}
