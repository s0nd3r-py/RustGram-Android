export interface PresenceMemoEntry {
  hash: string;
  cleared: boolean;
  expiresAtSec: number;
}

/** A bounded LRU memo for coalescing duplicate presence writes per isolate. */
export class PresenceWriteMemo {
  private readonly entries = new Map<string, PresenceMemoEntry>();
  private readonly maxEntries: number;

  constructor(maxEntries: number) {
    if (!Number.isSafeInteger(maxEntries) || maxEntries < 1) {
      throw new RangeError("maxEntries must be a positive safe integer");
    }
    this.maxEntries = maxEntries;
  }

  get(userId: string, nowSec: number): PresenceMemoEntry | null {
    const entry = this.entries.get(userId);
    if (!entry) return null;
    if (entry.expiresAtSec <= nowSec) {
      this.entries.delete(userId);
      return null;
    }

    // Refresh insertion order so active users displace inactive entries first.
    this.entries.delete(userId);
    this.entries.set(userId, entry);
    return entry;
  }

  set(userId: string, entry: PresenceMemoEntry): void {
    this.entries.delete(userId);
    this.entries.set(userId, entry);
    while (this.entries.size > this.maxEntries) {
      const oldestUserId = this.entries.keys().next().value;
      if (oldestUserId === undefined) break;
      this.entries.delete(oldestUserId);
    }
  }

  get size(): number {
    return this.entries.size;
  }
}

/** Hash every field that affects the stored presence, including artwork bytes. */
export function hashPresenceContent(parts: readonly (string | number | undefined)[]): string {
  // FNV-1a over the complete canonical payload keeps this hot path synchronous
  // and inexpensive while distinguishing artwork with the same byte length.
  const input = JSON.stringify(parts);
  let hash = 0x811c9dc5;
  for (let i = 0; i < input.length; i++) {
    hash ^= input.charCodeAt(i);
    hash = Math.imul(hash, 0x01000193);
  }
  return (hash >>> 0).toString(16).padStart(8, "0");
}

/** Memoize only after the Durable Object has confirmed a successful write. */
export async function writePresenceAndMemo(
  memo: PresenceWriteMemo,
  userId: string,
  entry: PresenceMemoEntry,
  write: () => Promise<Response>,
): Promise<Response> {
  const response = await write();
  if (response.ok) memo.set(userId, entry);
  return response;
}
