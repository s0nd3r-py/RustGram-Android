import { DurableObject } from "cloudflare:workers";
import {
  ALLOWED_PET_IDS,
  BoundedRateLimiter,
  UserPetRecord,
  applyPetUpdate,
  defaultPetRecord,
  parsePetUpdateRequest,
  petEtag,
} from "./pets";

const petWriteLimiter = new BoundedRateLimiter(20, 60_000, 4096);
const petReadLimiter = new BoundedRateLimiter(120, 60_000, 4096);

export interface Env {
  PET_ROOM: DurableObjectNamespace<PetRoomDO>;
  USER_STATE: DurableObjectNamespace<UserStateDO>;
  JWT_SECRET: string;
  ADMIN_SECRET?: string;
}

interface SupporterBadgePayload {
  tier: "supporter" | "stars" | "gift" | "nft";
  method: "stars_reaction" | "gift" | "nft" | "manual";
  note: string;
  ref: string;
  granted_at: number;
}

interface BannerPayload {
  banner_type: "auto" | "custom" | "off";
  image_version?: string;
  preview_b64?: string;
  gradient_hex_1: string;
  gradient_hex_2: string;
  scale?: number;
  offset_x?: number;
  offset_y?: number;
  updated_at: number;
}

interface CosmeticsPayload {
  uid: string;
  font: string;
  color: string;
  color2: string;
  avatar_shape: string;
  banner_effect: string;
  updated_at: number;
}

interface PresencePayload {
  kind: "voice" | "game" | "music";
  title: string;
  subtitle: string;
  extra_id?: string;
  username?: string;
  icon_key?: string;
  art_b64?: string;
  started_at: number;
  updated_at: number;
}

interface CachedPresenceRecord {
  hash: string;
  payload: PresencePayload | null;
  expiresAtSec: number;
}

const DO_SHARDS = 16n;
const PRESENCE_TTL_SEC = 120;
const MAX_BANNER_BYTES = 3 * 1024 * 1024;
const BANNER_CHUNK_BYTES = 512 * 1024;
const COSMETICS_FONTS = new Set([
  "default", "geologica", "comfortaa", "console", "google_sans",
  "unbounded", "minecraft", "lora", "handwriting", "gg_sans", "syne",
]);
const COSMETICS_SHAPES = new Set([
  "circle", "rounded", "squircle", "hexagon", "diamond", "cookie",
  "clover", "flower", "burst", "wave", "heart", "arch",
]);
const COSMETICS_EFFECTS = new Set(["none", "snow", "sparks", "stars", "ash", "petals"]);
const COSMETICS_HEX_RE = /^#[0-9A-Fa-f]{6}$/;

function normalizeCosmeticsColor(raw: unknown): string {
  if (typeof raw !== "string") return "";
  const trimmed = raw.trim();
  if (!trimmed) return "";
  const candidate = trimmed.length === 6 && /^[0-9A-Fa-f]{6}$/.test(trimmed) ? `#${trimmed}` : trimmed;
  return COSMETICS_HEX_RE.test(candidate) ? candidate.toUpperCase() : "";
}

function sanitizeCosmetics(uid: string, raw: Record<string, unknown>, nowSec: number): CosmeticsPayload {
  const font = typeof raw.font === "string" && COSMETICS_FONTS.has(raw.font) ? raw.font : "default";
  const color = normalizeCosmeticsColor(raw.color);
  const color2 = color ? normalizeCosmeticsColor(raw.color2) : "";
  const avatar_shape = typeof raw.avatar_shape === "string" && COSMETICS_SHAPES.has(raw.avatar_shape) ? raw.avatar_shape : "circle";
  const banner_effect = typeof raw.banner_effect === "string" && COSMETICS_EFFECTS.has(raw.banner_effect) ? raw.banner_effect : "none";
  return { uid, font, color, color2, avatar_shape, banner_effect, updated_at: nowSec };
}
const presenceWriteMemo = new Map<string, CachedPresenceRecord>();
const encoder = new TextEncoder();

function jsonResponse(body: unknown, status = 200, extraHeaders?: Record<string, string>): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Access-Control-Allow-Origin": "*",
      ...extraHeaders,
    },
  });
}

function toBase64Url(bytes: Uint8Array): string {
  let bin = "";
  for (let i = 0; i < bytes.length; i++) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function fromBase64Url(b64u: string): Uint8Array | null {
  try {
    const padLen = (4 - (b64u.length % 4)) % 4;
    const b64 = b64u.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat(padLen);
    const bin = atob(b64);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) {
      out[i] = bin.charCodeAt(i);
    }
    return out;
  } catch {
    return null;
  }
}

async function importHmacKey(secret: string): Promise<CryptoKey> {
  return crypto.subtle.importKey(
    "raw",
    encoder.encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign", "verify"]
  );
}

async function signSessionToken(userId: string, secret: string): Promise<{ token: string; expSec: number }> {
  const expSec = Math.floor(Date.now() / 1000) + 30 * 24 * 3600;
  const payload = `v1.${userId}.${expSec}`;
  const key = await importHmacKey(secret);
  const sig = new Uint8Array(await crypto.subtle.sign("HMAC", key, encoder.encode(payload)));
  return { token: `${payload}.${toBase64Url(sig)}`, expSec };
}

async function verifySessionToken(request: Request, secret: string): Promise<string | null> {
  if (!secret) return null;
  const url = new URL(request.url);
  let token = url.searchParams.get("token") ?? "";
  if (!token) {
    const auth = request.headers.get("Authorization") ?? "";
    if (auth.startsWith("Bearer ")) {
      token = auth.slice(7).trim();
    }
  }
  const parts = token.split(".");
  if (parts.length !== 4 || parts[0] !== "v1") return null;
  const [, userId, expStr, sigStr] = parts;
  if (!/^\d{1,20}$/.test(userId)) return null;
  const expSec = Number(expStr);
  if (!Number.isFinite(expSec) || expSec < Math.floor(Date.now() / 1000)) return null;

  const sigBytes = fromBase64Url(sigStr);
  if (!sigBytes) return null;

  const key = await importHmacKey(secret);
  const valid = await crypto.subtle.verify("HMAC", key, sigBytes, encoder.encode(`v1.${userId}.${expStr}`));
  return valid ? userId : null;
}

function stableHash(input: string): string {
  let h = 0x811c9dc5;
  for (let i = 0; i < input.length; i++) {
    h ^= input.charCodeAt(i);
    h = Math.imul(h, 0x01000193);
  }
  return (h >>> 0).toString(16);
}

function hashBytes(bytes: Uint8Array): string {
  let h = 0x811c9dc5;
  const step = Math.max(1, Math.floor(bytes.length / 512));
  for (let i = 0; i < bytes.length; i += step) {
    h ^= bytes[i];
    h = Math.imul(h, 0x01000193);
  }
  h ^= bytes.length;
  return (h >>> 0).toString(16).padStart(8, "0");
}

function isValidUserId(raw: unknown): raw is string {
  return typeof raw === "string" && /^\d{1,20}$/.test(raw);
}

function sanitizeHexColor(raw: unknown, fallback: string): string {
  const s = typeof raw === "string" ? raw.trim() : "";
  return /^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$/.test(s) ? s.toUpperCase() : fallback;
}

function sanitizeBannerScale(raw: unknown, fallback = 1): number {
  const n = typeof raw === "string" ? Number(raw) : typeof raw === "number" ? raw : NaN;
  if (!Number.isFinite(n)) return fallback;
  return Math.max(0.5, Math.min(2.5, Math.round(n * 1000) / 1000));
}

function sanitizeBannerOffset(raw: unknown, fallback = 0): number {
  const n = typeof raw === "string" ? Number(raw) : typeof raw === "number" ? raw : NaN;
  if (!Number.isFinite(n)) return fallback;
  return Math.max(-1, Math.min(1, Math.round(n * 1000) / 1000));
}

function shardStubForUser(env: Env, userId: string): DurableObjectStub<UserStateDO> {
  let shard = 0;
  try {
    shard = Number(BigInt(userId) % DO_SHARDS);
  } catch {
    shard = 0;
  }
  const id = env.USER_STATE.idFromName(`dir-${shard}`);
  return env.USER_STATE.get(id, { locationHint: "eeur" });
}

export class UserStateDO extends DurableObject<Env> {
  private initialized = false;

  private ensureSchema(): void {
    if (this.initialized) return;
    this.ctx.storage.sql.exec(`
      CREATE TABLE IF NOT EXISTS user_profiles (
        user_id TEXT PRIMARY KEY,
        banner_json TEXT,
        presence_json TEXT,
        presence_expires_at INTEGER NOT NULL DEFAULT 0
      );
      CREATE TABLE IF NOT EXISTS banner_images (
        user_id TEXT PRIMARY KEY,
        version TEXT NOT NULL,
        content_type TEXT NOT NULL,
        data BLOB NOT NULL,
        updated_at INTEGER NOT NULL
      );
      CREATE TABLE IF NOT EXISTS banner_image_chunks (
        user_id TEXT NOT NULL,
        version TEXT NOT NULL,
        chunk_idx INTEGER NOT NULL,
        data BLOB NOT NULL,
        PRIMARY KEY (user_id, version, chunk_idx)
      );
      CREATE TABLE IF NOT EXISTS user_badges (
        user_id TEXT PRIMARY KEY,
        tier TEXT NOT NULL,
        method TEXT NOT NULL,
        note TEXT NOT NULL DEFAULT '',
        ref TEXT NOT NULL DEFAULT '',
        granted_at INTEGER NOT NULL
      );
      CREATE TABLE IF NOT EXISTS user_cosmetics (
        user_id TEXT PRIMARY KEY,
        cosmetics_json TEXT NOT NULL,
        updated_at INTEGER NOT NULL
      );
      CREATE TABLE IF NOT EXISTS user_pets (
        user_id TEXT PRIMARY KEY,
        pet_id TEXT NOT NULL DEFAULT 'clawd',
        pet_enabled INTEGER NOT NULL DEFAULT 1,
        updated_at INTEGER NOT NULL,
        version INTEGER NOT NULL DEFAULT 1
      );
    `);
    this.initialized = true;
  }

  private readBadge(userId: string): SupporterBadgePayload | null {
    this.ensureSchema();
    const rows = this.ctx.storage.sql
      .exec<{ tier: string; method: string; note: string; ref: string; granted_at: number }>(
        "SELECT tier, method, note, ref, granted_at FROM user_badges WHERE user_id = ? LIMIT 1",
        userId
      )
      .toArray();
    if (rows.length === 0) return null;
    const r = rows[0];
    return {
      tier: (r.tier === "stars" || r.tier === "gift" || r.tier === "nft") ? r.tier : "supporter",
      method: (r.method === "stars_reaction" || r.method === "gift" || r.method === "nft") ? r.method : "manual",
      note: String(r.note ?? ""),
      ref: String(r.ref ?? ""),
      granted_at: Number(r.granted_at ?? 0),
    };
  }

  private readCosmetics(userId: string): CosmeticsPayload | null {
    this.ensureSchema();
    const rows = this.ctx.storage.sql
      .exec<{ cosmetics_json: string; updated_at: number }>(
        "SELECT cosmetics_json, updated_at FROM user_cosmetics WHERE user_id = ? LIMIT 1",
        userId
      )
      .toArray();
    if (rows.length === 0) return null;
    try {
      const parsed = JSON.parse(rows[0].cosmetics_json) as Record<string, unknown>;
      return sanitizeCosmetics(userId, parsed, Number(rows[0].updated_at ?? parsed.updated_at ?? 0));
    } catch {
      return null;
    }
  }

  private readPet(userId: string): UserPetRecord | null {
    this.ensureSchema();
    const rows = this.ctx.storage.sql
      .exec<{ pet_id: string; pet_enabled: number; updated_at: number; version: number }>(
        "SELECT pet_id, pet_enabled, updated_at, version FROM user_pets WHERE user_id = ? LIMIT 1",
        userId
      )
      .toArray();
    if (rows.length === 0) return null;
    const r = rows[0];
    const petId = typeof r.pet_id === "string" && ALLOWED_PET_IDS.has(r.pet_id) ? r.pet_id : "clawd";
    return {
      user_id: userId,
      pet_id: petId,
      pet_enabled: Number(r.pet_enabled) !== 0,
      updated_at: Number(r.updated_at ?? 0),
      version: Math.max(1, Number(r.version ?? 1)),
    };
  }

  private readProfile(userId: string, nowSec: number): {
    banner: BannerPayload | null;
    presence: PresencePayload | null;
    badge: SupporterBadgePayload | null;
    cosmetics: CosmeticsPayload | null;
    pet: UserPetRecord | null;
  } {
    this.ensureSchema();
    const badge = this.readBadge(userId);
    const cosmetics = this.readCosmetics(userId);
    const pet = this.readPet(userId);
    const rows = this.ctx.storage.sql
      .exec<{ banner_json: string | null; presence_json: string | null; presence_expires_at: number }>(
        "SELECT banner_json, presence_json, presence_expires_at FROM user_profiles WHERE user_id = ? LIMIT 1",
        userId
      )
      .toArray();
    if (rows.length === 0) {
      return { banner: null, presence: null, badge, cosmetics, pet };
    }
    const row = rows[0];
    let banner: BannerPayload | null = null;
    let presence: PresencePayload | null = null;
    if (row.banner_json) {
      try {
        banner = JSON.parse(row.banner_json) as BannerPayload;
      } catch {
        banner = null;
      }
    }
    if (row.presence_json && row.presence_expires_at > nowSec) {
      try {
        const parsed = JSON.parse(row.presence_json) as PresencePayload & { kind: string };
        if (parsed.kind === "voice" || parsed.kind === "game" || parsed.kind === "music") {
          presence = parsed;
        }
      } catch {
        presence = null;
      }
    }
    return { banner, presence, badge, cosmetics, pet };
  }

  async fetch(request: Request): Promise<Response> {
    this.ensureSchema();
    const url = new URL(request.url);
    const nowSec = Math.floor(Date.now() / 1000);

    if (request.method === "GET" && url.pathname.startsWith("/profile/")) {
      const uid = url.pathname.slice("/profile/".length);
      const data = this.readProfile(uid, nowSec);
      return jsonResponse({
        ok: true,
        user_id: uid,
        banner: data.banner,
        presence: data.presence,
        badge: data.badge,
        cosmetics: data.cosmetics,
        pet: data.pet ?? defaultPetRecord(uid),
      });
    }

    if (request.method === "GET" && url.pathname.startsWith("/pets/")) {
      const uid = url.pathname.slice("/pets/".length);
      const record = this.readPet(uid) ?? defaultPetRecord(uid);
      return jsonResponse({ ok: true, pet: record }, 200, { ETag: petEtag(record) });
    }

    if (request.method === "PUT" && url.pathname.startsWith("/pets/")) {
      const uid = url.pathname.slice("/pets/".length);
      let raw: unknown;
      try {
        raw = await request.json();
      } catch {
        return jsonResponse({ ok: false, error: "Invalid JSON" }, 400);
      }
      const existing = this.readPet(uid);
      const parsed = parsePetUpdateRequest(raw, uid, existing);
      if (!parsed.ok) {
        return jsonResponse({ ok: false, error: parsed.error }, parsed.status);
      }
      const updated = applyPetUpdate(uid, existing, parsed.value, nowSec);
      if (!updated.ok) {
        return jsonResponse(
          { ok: false, error: updated.error, pet: updated.current },
          updated.status,
          { ETag: petEtag(updated.current) }
        );
      }
      if (updated.changed) {
        this.ctx.storage.sql.exec(
          `INSERT INTO user_pets (user_id, pet_id, pet_enabled, updated_at, version)
           VALUES (?, ?, ?, ?, ?)
           ON CONFLICT(user_id) DO UPDATE SET
             pet_id = excluded.pet_id,
             pet_enabled = excluded.pet_enabled,
             updated_at = excluded.updated_at,
             version = excluded.version`,
          uid,
          updated.record.pet_id,
          updated.record.pet_enabled ? 1 : 0,
          updated.record.updated_at,
          updated.record.version
        );
      }
      return jsonResponse({ ok: true, pet: updated.record }, 200, { ETag: petEtag(updated.record) });
    }

    if (request.method === "POST" && url.pathname === "/pets-batch") {
      const body = (await request.json()) as { user_ids?: string[] };
      const ids = Array.isArray(body.user_ids) ? body.user_ids : [];
      const items: Record<string, UserPetRecord> = {};
      if (ids.length > 0) {
        const placeholders = ids.map(() => "?").join(",");
        const rows = this.ctx.storage.sql
          .exec<{ user_id: string; pet_id: string; pet_enabled: number; updated_at: number; version: number }>(
            `SELECT user_id, pet_id, pet_enabled, updated_at, version FROM user_pets WHERE user_id IN (${placeholders})`,
            ...ids
          )
          .toArray();
        const found = new Map<string, UserPetRecord>();
        for (const r of rows) {
          const petId = typeof r.pet_id === "string" && ALLOWED_PET_IDS.has(r.pet_id) ? r.pet_id : "clawd";
          found.set(r.user_id, {
            user_id: r.user_id,
            pet_id: petId,
            pet_enabled: Number(r.pet_enabled) !== 0,
            updated_at: Number(r.updated_at ?? 0),
            version: Math.max(1, Number(r.version ?? 1)),
          });
        }
        for (const id of ids) {
          items[id] = found.get(id) ?? defaultPetRecord(id);
        }
      }
      return jsonResponse({ ok: true, items });
    }

    if (request.method === "GET" && url.pathname.startsWith("/cosmetics/")) {
      const uid = url.pathname.slice("/cosmetics/".length);
      return jsonResponse({ ok: true, uid, cosmetics: this.readCosmetics(uid) });
    }

    if ((request.method === "POST" || request.method === "PUT") && url.pathname.startsWith("/cosmetics/")) {
      const uid = url.pathname.slice("/cosmetics/".length);
      let raw: Record<string, unknown>;
      try {
        raw = (await request.json()) as Record<string, unknown>;
      } catch {
        return jsonResponse({ ok: false, error: "Invalid JSON" }, 400);
      }
      const cosmetics = sanitizeCosmetics(uid, raw, nowSec);
      this.ctx.storage.sql.exec(
        `INSERT INTO user_cosmetics (user_id, cosmetics_json, updated_at)
         VALUES (?, ?, ?)
         ON CONFLICT(user_id) DO UPDATE SET
           cosmetics_json = excluded.cosmetics_json,
           updated_at = excluded.updated_at`,
        uid,
        JSON.stringify(cosmetics),
        nowSec
      );
      return jsonResponse({ ok: true, uid, cosmetics });
    }

    if (request.method === "POST" && url.pathname === "/cosmetics-batch") {
      const body = (await request.json()) as { user_ids?: string[] };
      const ids = Array.isArray(body.user_ids) ? body.user_ids : [];
      const items: Record<string, CosmeticsPayload> = {};
      if (ids.length > 0) {
        const placeholders = ids.map(() => "?").join(",");
        const rows = this.ctx.storage.sql
          .exec<{ user_id: string; cosmetics_json: string; updated_at: number }>(
            `SELECT user_id, cosmetics_json, updated_at FROM user_cosmetics WHERE user_id IN (${placeholders})`,
            ...ids
          )
          .toArray();
        for (const row of rows) {
          try {
            const parsed = JSON.parse(row.cosmetics_json) as Record<string, unknown>;
            items[row.user_id] = sanitizeCosmetics(row.user_id, parsed, Number(row.updated_at ?? parsed.updated_at ?? 0));
          } catch {
            // ignore corrupted entry
          }
        }
      }
      return jsonResponse({ ok: true, items });
    }

    if (request.method === "POST" && url.pathname.startsWith("/badge/")) {
      const uid = url.pathname.slice("/badge/".length);
      const body = (await request.json()) as Partial<SupporterBadgePayload>;
      const tier: SupporterBadgePayload["tier"] =
        body.tier === "stars" || body.tier === "gift" || body.tier === "nft" ? body.tier : "supporter";
      const method: SupporterBadgePayload["method"] =
        body.method === "stars_reaction" || body.method === "gift" || body.method === "nft" ? body.method : "manual";
      const note = String(body.note ?? "").trim().slice(0, 140);
      const ref = String(body.ref ?? "").trim().slice(0, 200);
      this.ctx.storage.sql.exec(
        `INSERT INTO user_badges (user_id, tier, method, note, ref, granted_at)
         VALUES (?, ?, ?, ?, ?, ?)
         ON CONFLICT(user_id) DO UPDATE SET
           tier = excluded.tier,
           method = excluded.method,
           note = excluded.note,
           ref = excluded.ref,
           granted_at = excluded.granted_at`,
        uid,
        tier,
        method,
        note,
        ref,
        nowSec
      );
      const badge: SupporterBadgePayload = { tier, method, note, ref, granted_at: nowSec };
      return jsonResponse({ ok: true, user_id: uid, badge });
    }

    if (request.method === "DELETE" && url.pathname.startsWith("/badge/")) {
      const uid = url.pathname.slice("/badge/".length);
      this.ctx.storage.sql.exec("DELETE FROM user_badges WHERE user_id = ?", uid);
      return jsonResponse({ ok: true, user_id: uid, removed: true });
    }

    if (request.method === "POST" && url.pathname === "/batch") {
      const body = (await request.json()) as { user_ids?: string[] };
      const ids = Array.isArray(body.user_ids) ? body.user_ids : [];
      const items: Record<string, PresencePayload | null> = {};
      const badges: Record<string, SupporterBadgePayload | null> = {};
      if (ids.length > 0) {
        const placeholders = ids.map(() => "?").join(",");
        const rows = this.ctx.storage.sql
          .exec<{ user_id: string; presence_json: string | null; presence_expires_at: number }>(
            `SELECT user_id, presence_json, presence_expires_at FROM user_profiles WHERE user_id IN (${placeholders})`,
            ...ids
          )
          .toArray();
        const badgeRows = this.ctx.storage.sql
          .exec<{ user_id: string; tier: string; method: string; note: string; ref: string; granted_at: number }>(
            `SELECT user_id, tier, method, note, ref, granted_at FROM user_badges WHERE user_id IN (${placeholders})`,
            ...ids
          )
          .toArray();
        const found = new Map<string, PresencePayload | null>();
        for (const r of rows) {
          let p: PresencePayload | null = null;
          if (r.presence_json && r.presence_expires_at > nowSec) {
            try {
              const parsed = JSON.parse(r.presence_json) as PresencePayload & { kind: string };
              if (parsed.kind === "voice" || parsed.kind === "game" || parsed.kind === "music") {
                p = parsed;
              }
            } catch {
              p = null;
            }
          }
          found.set(r.user_id, p);
        }
        const foundBadges = new Map<string, SupporterBadgePayload>();
        for (const b of badgeRows) {
          foundBadges.set(b.user_id, {
            tier: (b.tier === "stars" || b.tier === "gift" || b.tier === "nft") ? b.tier : "supporter",
            method: (b.method === "stars_reaction" || b.method === "gift" || b.method === "nft") ? b.method : "manual",
            note: String(b.note ?? ""),
            ref: String(b.ref ?? ""),
            granted_at: Number(b.granted_at ?? 0),
          });
        }
        for (const id of ids) {
          items[id] = found.get(id) ?? null;
          badges[id] = foundBadges.get(id) ?? null;
        }
      }
      return jsonResponse({ ok: true, items, badges });
    }

    if (request.method === "POST" && url.pathname.startsWith("/presence/")) {
      const uid = url.pathname.slice("/presence/".length);
      const body = (await request.json()) as { payload: PresencePayload | null; expires_at: number };
      const pJson = body.payload ? JSON.stringify(body.payload) : null;
      const exp = body.payload ? body.expires_at : 0;
      this.ctx.storage.sql.exec(
        `INSERT INTO user_profiles (user_id, banner_json, presence_json, presence_expires_at)
         VALUES (?, NULL, ?, ?)
         ON CONFLICT(user_id) DO UPDATE SET
           presence_json = excluded.presence_json,
           presence_expires_at = excluded.presence_expires_at`,
        uid,
        pJson,
        exp
      );
      return jsonResponse({ ok: true });
    }

    if (request.method === "POST" && url.pathname.startsWith("/banner-meta/")) {
      const uid = url.pathname.slice("/banner-meta/".length);
      const body = (await request.json()) as Partial<BannerPayload>;
      const existing = this.readProfile(uid, nowSec).banner;
      const payload: BannerPayload = {
        banner_type: body.banner_type === "custom" || body.banner_type === "off" ? body.banner_type : "auto",
        image_version: body.image_version ?? (body.banner_type === "custom" ? existing?.image_version : undefined),
        preview_b64: body.preview_b64 ? String(body.preview_b64).slice(0, 8192) : existing?.preview_b64,
        gradient_hex_1: sanitizeHexColor(body.gradient_hex_1, existing?.gradient_hex_1 ?? "#3390EC"),
        gradient_hex_2: sanitizeHexColor(body.gradient_hex_2, existing?.gradient_hex_2 ?? "#1C5A99"),
        scale: sanitizeBannerScale(body.scale, existing?.scale ?? 1),
        offset_x: sanitizeBannerOffset(body.offset_x, existing?.offset_x ?? 0),
        offset_y: sanitizeBannerOffset(body.offset_y, existing?.offset_y ?? 0),
        updated_at: nowSec,
      };
      this.ctx.storage.sql.exec(
        `INSERT INTO user_profiles (user_id, banner_json, presence_json, presence_expires_at)
         VALUES (?, ?, NULL, 0)
         ON CONFLICT(user_id) DO UPDATE SET banner_json = excluded.banner_json`,
        uid,
        JSON.stringify(payload)
      );
      return jsonResponse({ ok: true, user_id: uid, banner: payload });
    }

    if (request.method === "POST" && url.pathname.startsWith("/banner-image/")) {
      const uid = url.pathname.slice("/banner-image/".length);
      const bytes = new Uint8Array(await request.arrayBuffer());
      if (bytes.byteLength === 0 || bytes.byteLength > MAX_BANNER_BYTES) {
        return jsonResponse({ ok: false, error: "Invalid banner image size" }, 400);
      }
      const ctype = request.headers.get("Content-Type") || "image/jpeg";
      const existing = this.readProfile(uid, nowSec).banner;
      const g1 = sanitizeHexColor(request.headers.get("X-Gradient-1"), existing?.gradient_hex_1 ?? "#3390EC");
      const g2 = sanitizeHexColor(request.headers.get("X-Gradient-2"), existing?.gradient_hex_2 ?? "#1C5A99");
      const scale = sanitizeBannerScale(request.headers.get("X-Scale"), existing?.scale ?? 1);
      const offset_x = sanitizeBannerOffset(request.headers.get("X-Offset-X"), existing?.offset_x ?? 0);
      const offset_y = sanitizeBannerOffset(request.headers.get("X-Offset-Y"), existing?.offset_y ?? 0);
      const version = `${nowSec.toString(36)}_${hashBytes(bytes)}`;

      this.ctx.storage.sql.exec("DELETE FROM banner_image_chunks WHERE user_id = ?", uid);
      if (bytes.byteLength <= BANNER_CHUNK_BYTES) {
        this.ctx.storage.sql.exec(
          `INSERT INTO banner_images (user_id, version, content_type, data, updated_at)
           VALUES (?, ?, ?, ?, ?)
           ON CONFLICT(user_id) DO UPDATE SET
             version = excluded.version,
             content_type = excluded.content_type,
             data = excluded.data,
             updated_at = excluded.updated_at`,
          uid,
          version,
          ctype,
          bytes,
          nowSec
        );
      } else {
        this.ctx.storage.sql.exec(
          `INSERT INTO banner_images (user_id, version, content_type, data, updated_at)
           VALUES (?, ?, ?, ?, ?)
           ON CONFLICT(user_id) DO UPDATE SET
             version = excluded.version,
             content_type = excluded.content_type,
             data = excluded.data,
             updated_at = excluded.updated_at`,
          uid,
          version,
          ctype,
          new Uint8Array(0),
          nowSec
        );
        let idx = 0;
        for (let off = 0; off < bytes.byteLength; off += BANNER_CHUNK_BYTES) {
          const slice = bytes.subarray(off, Math.min(bytes.byteLength, off + BANNER_CHUNK_BYTES));
          this.ctx.storage.sql.exec(
            `INSERT INTO banner_image_chunks (user_id, version, chunk_idx, data) VALUES (?, ?, ?, ?)`,
            uid,
            version,
            idx++,
            slice
          );
        }
      }

      const banner: BannerPayload = {
        banner_type: "custom",
        image_version: version,
        gradient_hex_1: g1,
        gradient_hex_2: g2,
        scale,
        offset_x,
        offset_y,
        updated_at: nowSec,
      };
      this.ctx.storage.sql.exec(
        `INSERT INTO user_profiles (user_id, banner_json, presence_json, presence_expires_at)
         VALUES (?, ?, NULL, 0)
         ON CONFLICT(user_id) DO UPDATE SET banner_json = excluded.banner_json`,
        uid,
        JSON.stringify(banner)
      );
      return jsonResponse({ ok: true, user_id: uid, banner });
    }

    if (request.method === "GET" && url.pathname.startsWith("/banner-image/")) {
      const uid = url.pathname.slice("/banner-image/".length);
      const rows = this.ctx.storage.sql
        .exec<{ version: string; content_type: string; data: ArrayBuffer }>(
          "SELECT version, content_type, data FROM banner_images WHERE user_id = ? LIMIT 1",
          uid
        )
        .toArray();
      if (rows.length === 0) {
        return jsonResponse({ ok: false, error: "Banner image not found" }, 404);
      }
      const row = rows[0];
      let bodyData: ArrayBuffer | Uint8Array = row.data;
      if (!row.data || row.data.byteLength === 0) {
        const chunks = this.ctx.storage.sql
          .exec<{ data: ArrayBuffer }>(
            "SELECT data FROM banner_image_chunks WHERE user_id = ? AND version = ? ORDER BY chunk_idx ASC",
            uid,
            row.version
          )
          .toArray();
        if (chunks.length === 0) {
          return jsonResponse({ ok: false, error: "Banner image chunks missing" }, 404);
        }
        let total = 0;
        for (const ch of chunks) total += ch.data.byteLength;
        const merged = new Uint8Array(total);
        let pos = 0;
        for (const ch of chunks) {
          const view = new Uint8Array(ch.data);
          merged.set(view, pos);
          pos += view.byteLength;
        }
        bodyData = merged;
      }
      return new Response(bodyData, {
        status: 200,
        headers: {
          "Content-Type": row.content_type || "image/jpeg",
          "ETag": `"${row.version}"`,
          "Access-Control-Allow-Origin": "*",
          "Cache-Control": "public, max-age=3600",
        },
      });
    }

    return jsonResponse({ ok: false, error: "Not found" }, 404);
  }
}

export class PetRoomDO extends DurableObject<Env> {
  async fetch(request: Request): Promise<Response> {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return new Response("Expected WebSocket upgrade", { status: 426 });
    }
    const uid = request.headers.get("X-RustGram-User-Id") ?? "";
    if (!uid) {
      return new Response("Missing user identity", { status: 401 });
    }

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);

    const existing = this.ctx.getWebSockets();
    this.ctx.acceptWebSocket(server, [uid]);

    const joinedNotice = JSON.stringify({ type: "peer_joined", user_id: uid, ts: Date.now() });
    for (const peer of existing) {
      const peerUid = this.ctx.getTags(peer)[0] ?? "";
      if (peerUid && peerUid !== uid) {
        try {
          peer.send(joinedNotice);
          server.send(JSON.stringify({ type: "peer_joined", user_id: peerUid, ts: Date.now() }));
        } catch {
          // ignore stale peer
        }
      }
    }

    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    if (message instanceof ArrayBuffer) {
      if (message.byteLength !== 16) return;
      for (const peer of this.ctx.getWebSockets()) {
        if (peer === ws) continue;
        try {
          peer.send(message);
        } catch {
          // stale socket
        }
      }
      return;
    }
    if (typeof message !== "string" || message.length > 2048) return;
    if (message === "ping") {
      try {
        ws.send("pong");
      } catch {
        // ignore
      }
      return;
    }
    const tags = this.ctx.getTags(ws);
    const senderId = tags[0] ?? "";
    let parsed: Record<string, unknown>;
    try {
      parsed = JSON.parse(message) as Record<string, unknown>;
    } catch {
      return;
    }
    if (parsed.type === "ping") {
      try {
        ws.send(JSON.stringify({ type: "pong", client_ts: parsed.ts ?? 0, server_ts: Date.now() }));
      } catch {
        // ignore
      }
      return;
    }
    parsed.sender_id = senderId;
    const out = JSON.stringify(parsed);

    for (const peer of this.ctx.getWebSockets()) {
      if (peer === ws) continue;
      try {
        peer.send(out);
      } catch {
        // ignore stale socket
      }
    }
  }

  private broadcastPeerLeft(ws: WebSocket): void {
    const senderId = this.ctx.getTags(ws)[0] ?? "";
    if (!senderId) return;
    let stillPresent = false;
    for (const peer of this.ctx.getWebSockets()) {
      if (peer !== ws && (this.ctx.getTags(peer)[0] ?? "") === senderId) {
        stillPresent = true;
        break;
      }
    }
    if (stillPresent) return;
    const msg = JSON.stringify({ type: "peer_left", user_id: senderId, ts: Date.now() });
    for (const peer of this.ctx.getWebSockets()) {
      if (peer === ws) continue;
      try {
        peer.send(msg);
      } catch {
        // ignore
      }
    }
  }

  async webSocketClose(ws: WebSocket, code: number, reason: string): Promise<void> {
    this.broadcastPeerLeft(ws);
    try {
      ws.close(code, reason);
    } catch {
      // ignore
    }
  }

  async webSocketError(ws: WebSocket): Promise<void> {
    this.broadcastPeerLeft(ws);
    try {
      ws.close(1011, "WebSocket error");
    } catch {
      // ignore
    }
  }
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: {
          "Access-Control-Allow-Origin": "*",
          "Access-Control-Allow-Methods": "GET, POST, PUT, DELETE, OPTIONS",
          "Access-Control-Allow-Headers": "Content-Type, Authorization, If-None-Match, If-Match, X-Gradient-1, X-Gradient-2, X-Scale, X-Offset-X, X-Offset-Y",
          "Access-Control-Expose-Headers": "ETag",
        },
      });
    }

    const url = new URL(request.url);
    const path = url.pathname;

    if (request.method === "GET" && path === "/v1/health") {
      return jsonResponse({ ok: true, service: "rustgram-sync", storage: "workers-do-sqlite", ts: Date.now() });
    }

    if (request.method === "POST" && path === "/v1/auth/register") {
      if (!env.JWT_SECRET) {
        return jsonResponse({ ok: false, error: "Server JWT_SECRET not configured" }, 500);
      }
      let body: { user_id?: string | number };
      try {
        body = (await request.json()) as { user_id?: string | number };
      } catch {
        return jsonResponse({ ok: false, error: "Invalid JSON" }, 400);
      }
      const userId = String(body.user_id ?? "").trim();
      if (!isValidUserId(userId) || userId === "0") {
        return jsonResponse({ ok: false, error: "Invalid user_id" }, 400);
      }
      const { token, expSec } = await signSessionToken(userId, env.JWT_SECRET);
      return jsonResponse({ ok: true, user_id: userId, session_token: token, expires_at: expSec });
    }

    if (request.method === "GET" && path.startsWith("/v1/pet-room/")) {
      const roomId = path.slice("/v1/pet-room/".length).trim();
      const match = /^(\d{1,20})_(\d{1,20})$/.exec(roomId);
      if (!match) {
        return jsonResponse({ ok: false, error: "Invalid roomId" }, 400);
      }
      const uid = await verifySessionToken(request, env.JWT_SECRET);
      if (!uid) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }
      if (uid !== match[1] && uid !== match[2]) {
        return jsonResponse({ ok: false, error: "Forbidden room access" }, 403);
      }
      const stub = env.PET_ROOM.get(env.PET_ROOM.idFromName(roomId), { locationHint: "eeur" });
      const fwdHeaders = new Headers(request.headers);
      fwdHeaders.set("X-RustGram-User-Id", uid);
      return stub.fetch(new Request(request.url, { headers: fwdHeaders, method: request.method }));
    }

    if (request.method === "POST" && path === "/v1/banner/image") {
      const uid = await verifySessionToken(request, env.JWT_SECRET);
      if (!uid) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }
      const stub = shardStubForUser(env, uid);
      const fwdHeaders = new Headers();
      fwdHeaders.set("Content-Type", request.headers.get("Content-Type") || "image/jpeg");
      const g1 = request.headers.get("X-Gradient-1");
      const g2 = request.headers.get("X-Gradient-2");
      const xs = request.headers.get("X-Scale");
      const ox = request.headers.get("X-Offset-X");
      const oy = request.headers.get("X-Offset-Y");
      if (g1) fwdHeaders.set("X-Gradient-1", g1);
      if (g2) fwdHeaders.set("X-Gradient-2", g2);
      if (xs) fwdHeaders.set("X-Scale", xs);
      if (ox) fwdHeaders.set("X-Offset-X", ox);
      if (oy) fwdHeaders.set("X-Offset-Y", oy);
      const res = await stub.fetch(
        new Request(`https://user-state.internal/banner-image/${uid}`, {
          method: "POST",
          headers: fwdHeaders,
          body: request.body,
        })
      );
      return res;
    }

    if (request.method === "GET" && path.startsWith("/v1/banner/image/")) {
      const targetId = path.slice("/v1/banner/image/".length).trim();
      if (!isValidUserId(targetId)) {
        return jsonResponse({ ok: false, error: "Invalid userId" }, 400);
      }
      const stub = shardStubForUser(env, targetId);
      const res = await stub.fetch(new Request(`https://user-state.internal/banner-image/${targetId}`, { method: "GET" }));
      if (!res.ok) return res;
      const versioned = Boolean(url.searchParams.get("v"));
      const headers = new Headers(res.headers);
      headers.set("Cache-Control", versioned ? "public, max-age=86400" : "public, max-age=600");
      return new Response(res.body, { status: 200, headers });
    }

    if (request.method === "POST" && path === "/v1/banner/update") {
      const uid = await verifySessionToken(request, env.JWT_SECRET);
      if (!uid) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }
      const body = await request.text();
      const stub = shardStubForUser(env, uid);
      return stub.fetch(
        new Request(`https://user-state.internal/banner-meta/${uid}`, {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body,
        })
      );
    }

    if (request.method === "POST" && path === "/v1/presence/update") {
      const uid = await verifySessionToken(request, env.JWT_SECRET);
      if (!uid) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }
      let body: Partial<PresencePayload> & { kind?: string };
      try {
        body = (await request.json()) as Partial<PresencePayload> & { kind?: string };
      } catch {
        return jsonResponse({ ok: false, error: "Invalid JSON" }, 400);
      }

      const nowSec = Math.floor(Date.now() / 1000);
      const kind = body.kind ?? "none";

      // Custom/manual user statuses removed: only voice, game, music, or none.
      if (kind !== "voice" && kind !== "game" && kind !== "music") {
        const cached = presenceWriteMemo.get(uid);
        if (!cached || cached.payload !== null || cached.expiresAtSec <= nowSec) {
          const stub = shardStubForUser(env, uid);
          await stub.fetch(
            new Request(`https://user-state.internal/presence/${uid}`, {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ payload: null, expires_at: 0 }),
            })
          );
          presenceWriteMemo.set(uid, { hash: "none", payload: null, expiresAtSec: nowSec + PRESENCE_TTL_SEC });
        }
        return jsonResponse({ ok: true, cleared: true });
      }

      const artB64 = typeof body.art_b64 === "string" && body.art_b64.length <= 12288 ? body.art_b64 : undefined;
      const payload: PresencePayload = {
        kind,
        title: String(body.title ?? "").slice(0, 96),
        subtitle: String(body.subtitle ?? "").slice(0, 128),
        extra_id: body.extra_id ? String(body.extra_id).slice(0, 64) : undefined,
        username: body.username ? String(body.username).slice(0, 64) : undefined,
        icon_key: body.icon_key ? String(body.icon_key).slice(0, 96) : undefined,
        art_b64: artB64,
        started_at: typeof body.started_at === "number" && body.started_at > 0 ? Math.floor(body.started_at) : nowSec,
        updated_at: nowSec,
      };

      const contentHash = stableHash(
        `${payload.kind}|${payload.title}|${payload.subtitle}|${payload.extra_id ?? ""}|${payload.username ?? ""}|${artB64 ? artB64.length : 0}`
      );
      const cached = presenceWriteMemo.get(uid);
      const expiresAtSec = nowSec + PRESENCE_TTL_SEC;
      if (cached && cached.hash === contentHash && cached.expiresAtSec - nowSec > 50) {
        return jsonResponse({ ok: true, coalesced: true, ttl_remaining: cached.expiresAtSec - nowSec });
      }

      const stub = shardStubForUser(env, uid);
      await stub.fetch(
        new Request(`https://user-state.internal/presence/${uid}`, {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ payload, expires_at: expiresAtSec }),
        })
      );
      presenceWriteMemo.set(uid, { hash: contentHash, payload, expiresAtSec });
      return jsonResponse({ ok: true, coalesced: false, ttl: PRESENCE_TTL_SEC });
    }

    if (request.method === "GET" && path === "/v1/cosmetics/me") {
      const uid = await verifySessionToken(request, env.JWT_SECRET);
      if (!uid) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }
      const stub = shardStubForUser(env, uid);
      const res = await stub.fetch(new Request(`https://user-state.internal/cosmetics/${uid}`, { method: "GET" }));
      const headers = new Headers(res.headers);
      headers.set("Cache-Control", "no-store");
      return new Response(res.body, { status: res.status, headers });
    }

    if ((request.method === "PUT" || request.method === "POST") && path === "/v1/cosmetics/me") {
      const uid = await verifySessionToken(request, env.JWT_SECRET);
      if (!uid) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }
      const body = await request.text();
      if (body.length > 4096) {
        return jsonResponse({ ok: false, error: "Payload too large" }, 413);
      }
      const stub = shardStubForUser(env, uid);
      return stub.fetch(
        new Request(`https://user-state.internal/cosmetics/${uid}`, {
          method: "PUT",
          headers: { "Content-Type": "application/json" },
          body,
        })
      );
    }

    if (request.method === "POST" && path === "/v1/cosmetics/batch") {
      let body: { user_ids?: Array<string | number> };
      try {
        body = (await request.json()) as { user_ids?: Array<string | number> };
      } catch {
        return jsonResponse({ ok: false, error: "Invalid JSON" }, 400);
      }
      const rawIds = Array.isArray(body.user_ids) ? body.user_ids : [];
      const uniqueIds: string[] = [];
      const seen = new Set<string>();
      for (const raw of rawIds) {
        const s = String(raw).trim();
        if (isValidUserId(s) && !seen.has(s)) {
          seen.add(s);
          uniqueIds.push(s);
          if (uniqueIds.length >= 100) break;
        }
      }
      const byShard = new Map<bigint, string[]>();
      for (const id of uniqueIds) {
        let shard = 0n;
        try {
          shard = BigInt(id) % DO_SHARDS;
        } catch {
          shard = 0n;
        }
        const list = byShard.get(shard);
        if (list) list.push(id);
        else byShard.set(shard, [id]);
      }
      const items: Record<string, CosmeticsPayload> = {};
      await Promise.all(
        Array.from(byShard.entries()).map(async ([shard, ids]) => {
          const stub = env.USER_STATE.get(env.USER_STATE.idFromName(`dir-${shard.toString()}`), { locationHint: "eeur" });
          const res = await stub.fetch(
            new Request("https://user-state.internal/cosmetics-batch", {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ user_ids: ids }),
            })
          );
          if (res.ok) {
            const parsed = (await res.json()) as { items?: Record<string, CosmeticsPayload> };
            if (parsed.items) {
              Object.assign(items, parsed.items);
            }
          }
        })
      );
      return jsonResponse({ ok: true, items }, 200, { "Cache-Control": "no-store" });
    }

    if (request.method === "GET" && (path === "/pets/me" || path === "/v1/pets/me")) {
      const uid = await verifySessionToken(request, env.JWT_SECRET);
      if (!uid) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }
      const rl = petReadLimiter.check(`u:${uid}`);
      if (!rl.allowed) {
        return jsonResponse({ ok: false, error: "Too many requests" }, 429, {
          "Retry-After": String(rl.retryAfterSec),
        });
      }
      const stub = shardStubForUser(env, uid);
      const res = await stub.fetch(new Request(`https://user-state.internal/pets/${uid}`, { method: "GET" }));
      const headers = new Headers(res.headers);
      headers.set("Cache-Control", "no-store");
      headers.set("Access-Control-Expose-Headers", "ETag");
      return new Response(res.body, { status: res.status, headers });
    }

    if (request.method === "PUT" && (path === "/pets/me" || path === "/v1/pets/me")) {
      const uid = await verifySessionToken(request, env.JWT_SECRET);
      if (!uid) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }
      const rl = petWriteLimiter.check(`w:${uid}`);
      if (!rl.allowed) {
        return jsonResponse({ ok: false, error: "Too many requests" }, 429, {
          "Retry-After": String(rl.retryAfterSec),
        });
      }
      const body = await request.text();
      if (body.length > 2048) {
        return jsonResponse({ ok: false, error: "Payload too large" }, 413);
      }
      const stub = shardStubForUser(env, uid);
      const res = await stub.fetch(
        new Request(`https://user-state.internal/pets/${uid}`, {
          method: "PUT",
          headers: { "Content-Type": "application/json" },
          body,
        })
      );
      const headers = new Headers(res.headers);
      headers.set("Cache-Control", "no-store");
      headers.set("Access-Control-Expose-Headers", "ETag");
      return new Response(res.body, { status: res.status, headers });
    }

    if (request.method === "GET" && (path.startsWith("/pets/users/") || path.startsWith("/v1/pets/users/"))) {
      const prefix = path.startsWith("/v1/pets/users/") ? "/v1/pets/users/" : "/pets/users/";
      const targetId = path.slice(prefix.length).trim();
      if (!isValidUserId(targetId) || targetId === "0") {
        return jsonResponse({ ok: false, error: "Invalid user_id" }, 400);
      }
      const clientKey = request.headers.get("CF-Connecting-IP") ?? "anon";
      const rl = petReadLimiter.check(`ip:${clientKey}`);
      if (!rl.allowed) {
        return jsonResponse({ ok: false, error: "Too many requests" }, 429, {
          "Retry-After": String(rl.retryAfterSec),
        });
      }
      const stub = shardStubForUser(env, targetId);
      const res = await stub.fetch(new Request(`https://user-state.internal/pets/${targetId}`, { method: "GET" }));
      const etag = res.headers.get("ETag");
      const ifNoneMatch = request.headers.get("If-None-Match");
      if (etag && ifNoneMatch && ifNoneMatch.trim() === etag) {
        return new Response(null, {
          status: 304,
          headers: {
            ETag: etag,
            "Cache-Control": "public, max-age=60",
            "Access-Control-Allow-Origin": "*",
            "Access-Control-Expose-Headers": "ETag",
          },
        });
      }
      const headers = new Headers(res.headers);
      headers.set("Cache-Control", "public, max-age=60");
      headers.set("Access-Control-Expose-Headers", "ETag");
      return new Response(res.body, { status: res.status, headers });
    }

    if (request.method === "POST" && (path === "/pets/batch" || path === "/v1/pets/batch")) {
      const clientKey = request.headers.get("CF-Connecting-IP") ?? "anon";
      const rl = petReadLimiter.check(`ip:${clientKey}`);
      if (!rl.allowed) {
        return jsonResponse({ ok: false, error: "Too many requests" }, 429, {
          "Retry-After": String(rl.retryAfterSec),
        });
      }
      let body: { user_ids?: Array<string | number> };
      try {
        body = (await request.json()) as { user_ids?: Array<string | number> };
      } catch {
        return jsonResponse({ ok: false, error: "Invalid JSON" }, 400);
      }
      const rawIds = Array.isArray(body.user_ids) ? body.user_ids : [];
      const uniqueIds: string[] = [];
      const seen = new Set<string>();
      for (const raw of rawIds) {
        const s = String(raw).trim();
        if (isValidUserId(s) && s !== "0" && !seen.has(s)) {
          seen.add(s);
          uniqueIds.push(s);
          if (uniqueIds.length >= 100) break;
        }
      }
      const byShard = new Map<bigint, string[]>();
      for (const id of uniqueIds) {
        let shard = 0n;
        try {
          shard = BigInt(id) % DO_SHARDS;
        } catch {
          shard = 0n;
        }
        const list = byShard.get(shard);
        if (list) list.push(id);
        else byShard.set(shard, [id]);
      }
      const items: Record<string, UserPetRecord> = {};
      await Promise.all(
        Array.from(byShard.entries()).map(async ([shard, ids]) => {
          const stub = env.USER_STATE.get(env.USER_STATE.idFromName(`dir-${shard.toString()}`), { locationHint: "eeur" });
          const res = await stub.fetch(
            new Request("https://user-state.internal/pets-batch", {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ user_ids: ids }),
            })
          );
          if (res.ok) {
            const parsed = (await res.json()) as { items?: Record<string, UserPetRecord> };
            if (parsed.items) {
              Object.assign(items, parsed.items);
            }
          }
        })
      );
      return jsonResponse({ ok: true, items }, 200, { "Cache-Control": "no-store" });
    }

    if (request.method === "GET" && path.startsWith("/v1/profile/")) {
      const targetId = path.slice("/v1/profile/".length).trim();
      if (!isValidUserId(targetId)) {
        return jsonResponse({ ok: false, error: "Invalid userId" }, 400);
      }
      const stub = shardStubForUser(env, targetId);
      const res = await stub.fetch(new Request(`https://user-state.internal/profile/${targetId}`, { method: "GET" }));
      const headers = new Headers(res.headers);
      headers.set("Cache-Control", "no-store");
      return new Response(res.body, { status: res.status, headers });
    }

      if (request.method === "POST" && path === "/v1/badge/claim") {
        const uid = await verifySessionToken(request, env.JWT_SECRET);
        if (!uid) {
          return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
        }
        let body: Partial<SupporterBadgePayload>;
        try {
          body = (await request.json()) as Partial<SupporterBadgePayload>;
        } catch {
          return jsonResponse({ ok: false, error: "Invalid JSON" }, 400);
        }
        const stub = shardStubForUser(env, uid);
        return stub.fetch(
          new Request(`https://user-state.internal/badge/${uid}`, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(body),
          })
        );
      }

      if (request.method === "DELETE" && path === "/v1/badge/claim") {
        const uid = await verifySessionToken(request, env.JWT_SECRET);
        if (!uid) {
          return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
        }
        const stub = shardStubForUser(env, uid);
        return stub.fetch(new Request(`https://user-state.internal/badge/${uid}`, { method: "DELETE" }));
      }

      if (request.method === "POST" && path === "/v1/badge/grant") {
        const adminSecret = env.ADMIN_SECRET || env.JWT_SECRET;
        const auth = request.headers.get("Authorization") ?? "";
        if (!adminSecret || auth !== `Bearer ${adminSecret}`) {
          return jsonResponse({ ok: false, error: "Forbidden" }, 403);
        }
        let body: { user_id?: string | number } & Partial<SupporterBadgePayload>;
        try {
          body = (await request.json()) as { user_id?: string | number } & Partial<SupporterBadgePayload>;
        } catch {
          return jsonResponse({ ok: false, error: "Invalid JSON" }, 400);
        }
        const targetId = String(body.user_id ?? "").trim();
        if (!isValidUserId(targetId) || targetId === "0") {
          return jsonResponse({ ok: false, error: "Invalid user_id" }, 400);
        }
        const stub = shardStubForUser(env, targetId);
        return stub.fetch(
          new Request(`https://user-state.internal/badge/${targetId}`, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(body),
          })
        );
      }

      if (request.method === "POST" && path === "/v1/presence/batch") {
      let body: { user_ids?: Array<string | number> };
      try {
        body = (await request.json()) as { user_ids?: Array<string | number> };
      } catch {
        return jsonResponse({ ok: false, error: "Invalid JSON" }, 400);
      }
      const rawIds = Array.isArray(body.user_ids) ? body.user_ids : [];
      const uniqueIds: string[] = [];
      const seen = new Set<string>();
      for (const raw of rawIds) {
        const s = String(raw).trim();
        if (isValidUserId(s) && !seen.has(s)) {
          seen.add(s);
          uniqueIds.push(s);
          if (uniqueIds.length >= 50) break;
        }
      }

      const byShard = new Map<bigint, string[]>();
      for (const id of uniqueIds) {
        let shard = 0n;
        try {
          shard = BigInt(id) % DO_SHARDS;
        } catch {
          shard = 0n;
        }
        const list = byShard.get(shard);
        if (list) list.push(id);
        else byShard.set(shard, [id]);
      }

      const items: Record<string, PresencePayload | null> = {};
      const badges: Record<string, SupporterBadgePayload | null> = {};
      await Promise.all(
        Array.from(byShard.entries()).map(async ([shard, ids]) => {
          const stub = env.USER_STATE.get(env.USER_STATE.idFromName(`dir-${shard.toString()}`), { locationHint: "eeur" });
          const res = await stub.fetch(
            new Request("https://user-state.internal/batch", {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ user_ids: ids }),
            })
          );
          if (res.ok) {
            const parsed = (await res.json()) as {
              items?: Record<string, PresencePayload | null>;
              badges?: Record<string, SupporterBadgePayload | null>;
            };
            if (parsed.items) {
              Object.assign(items, parsed.items);
            }
            if (parsed.badges) {
              Object.assign(badges, parsed.badges);
            }
          }
        })
      );

      return jsonResponse({ ok: true, items, badges }, 200, { "Cache-Control": "no-store" });
    }

    return jsonResponse({ ok: false, error: "Not found" }, 404);
  },
};
