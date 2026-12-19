import assert from "node:assert/strict";
import test from "node:test";
import { hashPresenceContent, PresenceWriteMemo, writePresenceAndMemo } from "../src/presence_memo.ts";

test("presence fingerprint includes artwork bytes, not only artwork length", async () => {
  const first = hashPresenceContent(["music", "Track", "Artist", "AAAA"]);
  const same = hashPresenceContent(["music", "Track", "Artist", "AAAA"]);
  const changedArt = hashPresenceContent(["music", "Track", "Artist", "BBBB"]);

  assert.equal(first, same);
  assert.notEqual(first, changedArt);
});

test("presence memo expires entries and stays within its configured LRU bound", () => {
  const memo = new PresenceWriteMemo(2);
  memo.set("1", { hash: "a", cleared: false, expiresAtSec: 20 });
  memo.set("2", { hash: "b", cleared: false, expiresAtSec: 30 });
  assert.equal(memo.get("1", 10)?.hash, "a");

  memo.set("3", { hash: "c", cleared: false, expiresAtSec: 40 });
  assert.equal(memo.size, 2);
  assert.equal(memo.get("2", 10), null);
  assert.equal(memo.get("1", 10)?.hash, "a");
  assert.equal(memo.get("1", 20), null);
});

test("failed presence writes are retried instead of being memoized", async () => {
  const memo = new PresenceWriteMemo(4);
  const entry = { hash: "music-track", cleared: false, expiresAtSec: 120 };
  let attempts = 0;

  const failed = await writePresenceAndMemo(memo, "42", entry, async () => {
    attempts++;
    return new Response(null, { status: 503 });
  });
  assert.equal(failed.ok, false);
  assert.equal(memo.get("42", 1), null);

  const succeeded = await writePresenceAndMemo(memo, "42", entry, async () => {
    attempts++;
    return new Response(null, { status: 200 });
  });
  assert.equal(succeeded.ok, true);
  assert.equal(attempts, 2);
  assert.equal(memo.get("42", 1)?.hash, entry.hash);
});

test("thrown presence writes are never memoized", async () => {
  const memo = new PresenceWriteMemo(4);
  await assert.rejects(
    writePresenceAndMemo(memo, "7", { hash: "voice", cleared: false, expiresAtSec: 120 }, async () => {
      throw new Error("network failure");
    }),
    /network failure/,
  );
  assert.equal(memo.get("7", 1), null);
});
