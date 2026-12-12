#!/usr/bin/env python3
"""Run production reset SQL in SQLite: queued/failed sends and edits must survive."""
from pathlib import Path
import re
import sqlite3

ROOT = Path(__file__).resolve().parents[2]
source = (ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java").read_text()
body = source.split("public void resetDialogs(", 1)[1].split("public void emptyMessagesMedia(", 1)[0]

# Evaluate just the constant SQL plus its dialog-ID list, without duplicating predicates.
def statements(section):
    for expression in re.findall(r'database.executeFast\((.*?)\)\.stepThis\(\)\.dispose\(\);', section):
        parts = re.split(r'\s*\+\s*', expression)
        if not all(p == "ids" or (p.startswith('"') and p.endswith('"')) for p in parts):
            continue
        yield "".join("(10,20)" if p == "ids" else p[1:-1] for p in parts)

before, after = body.split("putDialogsInternal(dialogsRes, 0);", 1)
db = sqlite3.connect(":memory:")
db.executescript("""
CREATE TABLE messages_v2(mid INTEGER, uid INTEGER, send_state INTEGER, date INTEGER, data BLOB, PRIMARY KEY(mid,uid));
CREATE TABLE dialogs(did INTEGER PRIMARY KEY, last_mid INTEGER, date INTEGER);
CREATE TABLE media_v4(mid INTEGER, uid INTEGER, PRIMARY KEY(mid,uid));
CREATE TABLE randoms_v2(random_id INTEGER, mid INTEGER, uid INTEGER);
CREATE TABLE polls_v2(mid INTEGER, uid INTEGER);
""")
for table in ("chat_pinned_count", "chat_pinned_v2", "widget_state", "widget_heights", "bot_keyboard", "bot_keyboard_topics", "messages_holes", "media_holes_v2"):
    db.execute(f"CREATE TABLE {table}(uid INTEGER)")
rows = [(-1,10,1,100,b"queued"),(-2,10,2,101,b"failed"),(3,10,3,99,b"editing"),
        (4,10,0,98,b"cached"),(5,20,0,98,b"cached"),(-6,30,1,103,b"other-dialog"),
        (-7,20,1,104,b"new-dialog-send")]
db.executemany("INSERT INTO messages_v2 VALUES(?,?,?,?,?)", rows)
db.executemany("INSERT INTO dialogs VALUES(?,?,?)", [(10,-2,101),(20,-7,104),(30,-6,103)])
db.executemany("INSERT INTO media_v4 VALUES(?,?)", [(mid,uid) for mid,uid,*_ in rows])
db.executemany("INSERT INTO randoms_v2 VALUES(?,?,?)", [(999+abs(mid),mid,uid) for mid,uid,*_ in rows if mid < 0])
for sql in statements(before):
    db.execute(sql)
# Simulate a stale server snapshot, including collision with the edit in flight.
db.executemany("REPLACE INTO messages_v2 VALUES(?,?,?,?,?)", [(3,10,0,99,b"old-server-text"),(8,10,0,100,b"snapshot")])
db.execute("REPLACE INTO dialogs VALUES(10,8,100)")
db.execute("DELETE FROM media_v4 WHERE mid=3 AND uid=10")
for sql in statements(after):
    db.execute(sql)
for row in rows:
    if row[0] < 0 or row[2] != 0:
        assert db.execute("SELECT * FROM messages_v2 WHERE mid=? AND uid=?", row[:2]).fetchone() == row, row
assert db.execute("SELECT data FROM messages_v2 WHERE mid=4").fetchone() is None
assert db.execute("SELECT last_mid,date FROM dialogs WHERE did=10").fetchone() == (-2,101)
assert db.execute("SELECT last_mid,date FROM dialogs WHERE did=20").fetchone() == (-7,104)
assert db.execute("SELECT COUNT(*) FROM randoms_v2").fetchone()[0] == 4
assert db.execute("SELECT COUNT(*) FROM media_v4 WHERE mid IN(-1,-2,3,-6,-7)").fetchone()[0] == 5
print("Dialog reset SQLite recovery passed: queued/failed sends, edits, media, random IDs and dialog anchors")
