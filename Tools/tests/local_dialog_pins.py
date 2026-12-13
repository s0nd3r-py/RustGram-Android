#!/usr/bin/env python3
"""Host regression for device-only pin ordering and persistence."""
from pathlib import Path
import sqlite3
import subprocess
import tempfile

root = Path(__file__).resolve().parents[2]
source = root / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/features/LocalDialogPins.java"
controller = (root / "TMessagesProj/src/main/java/org/telegram/messenger/MessagesController.java").read_text()
storage = (root / "TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java").read_text()
dialogs = (root / "TMessagesProj/src/main/java/org/telegram/ui/DialogsActivity.java").read_text()
adapter = (root / "TMessagesProj/src/main/java/org/telegram/ui/Adapters/DialogsAdapter.java").read_text()
assert "if (fid == 0 && me.s0nd3r.rustgram.features.RustChatEffectsConfig.localPremium())" in storage
assert "new me.s0nd3r.rustgram.features.LocalDialogPins(saved).page(off, cnt)" in storage
assert "localPins.apply(main, header, dialog -> dialog.id)" in controller
assert "useLocalPins(null) && getMessagesController().setLocalPin(selectedDialog, pin)" in dialogs
assert "isLocalPin(fromDialog)" in adapter
harness = r'''
package me.s0nd3r.rustgram.features;
import java.util.*;
public final class LocalDialogPinsTest {
  static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
  public static void main(String[] args) {
    LocalDialogPins pins = new LocalDialogPins("12,13,12,garbage,14");
    check(pins.contains(12) && pins.contains(14), "deduplicated pins are present");
    check("12,13,14".equals(pins.encode()), "malformed entries do not corrupt storage");
    check(pins.set(20, true) && pins.contains(20), "new pin is added");
    check(pins.set(20, false) && !pins.contains(20), "local pin can be removed");
    check(pins.set(20, true) && pins.set(20, false) && !pins.contains(20), "unpin is not swallowed by a no-op check");
    pins.swap(12, 14);
    check("14,13,12".equals(pins.encode()), "order survives a drag");
    ArrayList<Long> rows = new ArrayList<>(Arrays.asList(99L, 12L, 13L, 14L, 88L));
    pins.apply(rows, 0, value -> value);
    check(rows.equals(Arrays.asList(14L, 13L, 12L, 99L, 88L)), "pinned rows move ahead of ordinary rows");
    LocalDialogPins restored = new LocalDialogPins(pins.encode());
    check(restored.contains(14) && "14,13,12".equals(restored.encode()), "order survives restart");
    for (long id = 15; id <= 30; id++) restored.set(id, true);
    restored = new LocalDialogPins(restored.encode());
    rows = new ArrayList<>(Arrays.asList(-1L, -2L, 101L, 102L, 11L));
    for (long id = 12; id <= 30; id++) rows.add(id);
    restored.apply(rows, 2, value -> value);
    check(rows.size() == 24 && rows.get(0) == -1 && rows.get(1) == -2, "headers preserved");
    check(rows.get(2) == 30 && rows.get(12) == 20 && rows.get(20) == 12, "19 local pins");
    check(rows.subList(21, 24).equals(List.of(101L, 102L, 11L)), "preserve cloud order");
    restored.set(20, false);
    restored.apply(rows, 2, value -> value);
    check(rows.get(12) == 19 && rows.size() == 24, "unpin retains chat");
    check(restored.page(10, 10).contains("LIMIT 10,10"), "local pins keep later cache pages stable");
    System.out.println(new LocalDialogPins("1,2,21,-4,0,broken,2").page(0, 10));
  }
}
'''
with tempfile.TemporaryDirectory(prefix="rustgram-local-pins-") as directory:
    tmp = Path(directory)
    java = tmp / "LocalDialogPinsTest.java"
    java.write_text(harness)
    subprocess.run(["javac", "-d", str(tmp), str(source), str(java)], check=True)
    query = subprocess.check_output(["java", "-ea", "-cp", str(tmp), "me.s0nd3r.rustgram.features.LocalDialogPinsTest"], text=True)

db = sqlite3.connect(":memory:")
db.execute("CREATE TABLE dialogs (did INTEGER PRIMARY KEY, folder_id INTEGER, pinned INTEGER, date INTEGER)")
db.executemany("INSERT INTO dialogs VALUES (?, 0, 0, ?)", [(i, i) for i in range(1, 26)])
db.execute("INSERT INTO dialogs VALUES (-4, 1, 1, 99)")
db.execute("UPDATE dialogs SET pinned = 1 WHERE did = 8")
page = [row[0] for row in db.execute("SELECT d.did FROM dialogs d WHERE " + query)]
assert page == [1, 2, 21, 8, 25, 24, 23, 22, 20, 19], page
later = [row[0] for row in db.execute("SELECT d.did FROM dialogs d WHERE " + query.replace("LIMIT 0,10", "LIMIT 10,10"))]
assert later == [18, 17, 16, 15, 14, 13, 12, 11, 10, 9], later
db.close()
print("Local pins passed: 19 pins, restart, reorder, unpin, folder exclusion and stable cache pages")
