/**
 * Pure Pixel Pets validation, catalog, version control, and bounded rate limiting
 * shared by the Cloudflare Worker entry point and Durable Object SQLite handlers.
 */

export const DEFAULT_PET_ID = "clawd";

export const ALLOWED_PET_IDS: ReadonlySet<string> = new Set([
  "clawd",
  "cat",
  "chick",
  "dog",
  "slime",
  "bunny",
  "hamster",
  "penguin",
  "frog",
]);

export interface UserPetRecord {
  user_id: string;
  pet_id: string;
  pet_enabled: boolean;
  updated_at: number;
  version: number;
}

export interface PetUpdateRequest {
  pet_id: string;
  pet_enabled: boolean;
  base_version: number | null;
}

export type PetValidationResult =
  | { ok: true; value: PetUpdateRequest }
  | { ok: false; status: 400 | 403; error: string };

export function defaultPetRecord(userId: string): UserPetRecord {
  return {
    user_id: userId,
    pet_id: DEFAULT_PET_ID,
    pet_enabled: true,
    updated_at: 0,
    version: 0,
  };
}

export function isAllowedPetId(raw: unknown): raw is string {
  return typeof raw === "string" && ALLOWED_PET_IDS.has(raw);
}

export function parsePetUpdateRequest(
  raw: unknown,
  authenticatedUserId: string,
  current?: UserPetRecord | null
): PetValidationResult {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    return { ok: false, status: 400, error: "Invalid JSON object" };
  }
  const obj = raw as Record<string, unknown>;

  // Reject explicit attempts to modify another user's pet record.
  if (obj.user_id !== undefined && obj.user_id !== null) {
    const claimed = String(obj.user_id).trim();
    if (claimed !== authenticatedUserId) {
      return { ok: false, status: 403, error: "Cannot modify another user's pet" };
    }
  }

  let petId: string;
  if (obj.pet_id !== undefined) {
    if (typeof obj.pet_id !== "string") {
      return { ok: false, status: 400, error: "pet_id must be a string" };
    }
    const normalized = obj.pet_id.trim().toLowerCase();
    if (!ALLOWED_PET_IDS.has(normalized)) {
      return { ok: false, status: 400, error: `Unknown pet_id: ${normalized.slice(0, 32)}` };
    }
    petId = normalized;
  } else {
    petId = current?.pet_id ?? DEFAULT_PET_ID;
  }

  let petEnabled: boolean;
  if (obj.pet_enabled !== undefined) {
    if (typeof obj.pet_enabled !== "boolean") {
      return { ok: false, status: 400, error: "pet_enabled must be a boolean" };
    }
    petEnabled = obj.pet_enabled;
  } else {
    petEnabled = current?.pet_enabled ?? true;
  }

  let baseVersion: number | null = null;
  const rawBase = obj.base_version ?? obj.version;
  if (rawBase !== undefined && rawBase !== null) {
    const n = typeof rawBase === "number" ? rawBase : Number.NaN;
    if (!Number.isInteger(n) || n < 0 || n > 1_000_000_000) {
      return { ok: false, status: 400, error: "Invalid base_version" };
    }
    baseVersion = n;
  }

  return {
    ok: true,
    value: {
      pet_id: petId,
      pet_enabled: petEnabled,
      base_version: baseVersion,
    },
  };
}

export function petEtag(record: UserPetRecord): string {
  return `"pet-${record.user_id}-${record.version}-${record.pet_id}-${record.pet_enabled ? 1 : 0}"`;
}

export function applyPetUpdate(
  authenticatedUserId: string,
  current: UserPetRecord | null,
  req: PetUpdateRequest,
  nowSec: number
):
  | { ok: true; record: UserPetRecord; changed: boolean }
  | { ok: false; status: 409; error: string; current: UserPetRecord } {
  const existing = current ?? defaultPetRecord(authenticatedUserId);
  if (req.base_version !== null && req.base_version !== existing.version) {
    return {
      ok: false,
      status: 409,
      error: "Version conflict",
      current: existing,
    };
  }
  const unchanged =
    current !== null &&
    existing.pet_id === req.pet_id &&
    existing.pet_enabled === req.pet_enabled;
  if (unchanged) {
    return { ok: true, record: existing, changed: false };
  }
  return {
    ok: true,
    changed: true,
    record: {
      user_id: authenticatedUserId,
      pet_id: req.pet_id,
      pet_enabled: req.pet_enabled,
      updated_at: nowSec,
      version: existing.version + 1,
    },
  };
}

interface Bucket {
  count: number;
  resetAtMs: number;
}

/**
 * Bounded fixed-window rate limiter per isolate.
 * Strictly caps memory at maxKeys entries.
 */
export class BoundedRateLimiter {
  private readonly buckets = new Map<string, Bucket>();
  private readonly maxRequests: number;
  private readonly windowMs: number;
  private readonly maxKeys: number;

  constructor(maxRequests: number, windowMs: number, maxKeys: number = 4096) {
    this.maxRequests = maxRequests;
    this.windowMs = windowMs;
    this.maxKeys = maxKeys;
  }

  check(key: string, nowMs: number = Date.now()): { allowed: boolean; retryAfterSec: number } {
    const existing = this.buckets.get(key);
    if (!existing || existing.resetAtMs <= nowMs) {
      if (this.buckets.size >= this.maxKeys && !this.buckets.has(key)) {
        this.prune(nowMs);
        if (this.buckets.size >= this.maxKeys) {
          const oldest = this.buckets.keys().next().value;
          if (oldest !== undefined) this.buckets.delete(oldest);
        }
      }
      this.buckets.set(key, { count: 1, resetAtMs: nowMs + this.windowMs });
      return { allowed: true, retryAfterSec: 0 };
    }
    if (existing.count >= this.maxRequests) {
      const retryAfterSec = Math.max(1, Math.ceil((existing.resetAtMs - nowMs) / 1000));
      return { allowed: false, retryAfterSec };
    }
    existing.count += 1;
    return { allowed: true, retryAfterSec: 0 };
  }

  private prune(nowMs: number): void {
    for (const [k, b] of this.buckets) {
      if (b.resetAtMs <= nowMs) this.buckets.delete(k);
    }
  }
}
