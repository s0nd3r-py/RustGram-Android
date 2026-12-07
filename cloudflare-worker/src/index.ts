import { DurableObject } from "cloudflare:workers";

export interface Env {
  RUSTGRAM_KV: KVNamespace;
  PET_ROOM: DurableObjectNamespace<PetRoomDO>;
  JWT_SECRET: string;
}

interface BannerPayload {
  banner_type: "auto" | "custom" | "off";
  tg_doc_id?: string;
  access_hash?: string;
  file_ref_b64?: string;
  dc_id?: number;
  doc_size?: number;
  preview_b64?: string;
  gradient_hex_1: string;
  gradient_hex_2: string;
  updated_at: number;
}

interface PresencePayload {
  kind: "voice" | "game" | "music" | "manual" | "none";
  title: string;
  subtitle: string;
  extra_id?: string;
  username?: string;
  icon_key?: string;
  started_at: number;
  updated_at: number;
}

interface PresenceCacheEntry {
  hash: string;
  payload: PresencePayload | null;
  kvWrittenAtSec: number;
  kvExpiresAtSec: number;
}

// Per-isolate memory coalescing cache to avoid redundant KV writes/reads within the 1k writes/day free tier.
const presenceMemoryCache = new Map<string, PresenceCacheEntry>();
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

function isValidUserId(raw: unknown): raw is string {
  return typeof raw === "string" && /^\d{1,20}$/.test(raw);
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
      if (message.byteLength !== 16) {
        return;
      }
      for (const peer of this.ctx.getWebSockets()) {
        if (peer === ws) continue;
        try {
          peer.send(message);
        } catch {
          // runtime cleans up stale sockets
        }
      }
      return;
    }
    if (typeof message !== "string" || message.length > 2048) {
      return;
    }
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
        // Stale socket; runtime cleans up via close/error hook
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
      // ignore already closed sockets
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
          "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
          "Access-Control-Allow-Headers": "Content-Type, Authorization",
        },
      });
    }

    const url = new URL(request.url);
    const path = url.pathname;

    if (request.method === "GET" && path === "/v1/health") {
      return jsonResponse({ ok: true, service: "rustgram-sync", ts: Date.now() });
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

    // Authenticated DM Pet WebSocket Room (Hibernation API)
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

    if (request.method === "POST" && path === "/v1/banner/update") {
      const uid = await verifySessionToken(request, env.JWT_SECRET);
      if (!uid) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }
      let body: Partial<BannerPayload>;
      try {
        body = (await request.json()) as Partial<BannerPayload>;
      } catch {
        return jsonResponse({ ok: false, error: "Invalid JSON" }, 400);
      }
      const payload: BannerPayload = {
        banner_type: body.banner_type === "custom" || body.banner_type === "off" ? body.banner_type : "auto",
        tg_doc_id: body.tg_doc_id ? String(body.tg_doc_id).slice(0, 64) : undefined,
        access_hash: body.access_hash ? String(body.access_hash).slice(0, 64) : undefined,
        file_ref_b64: body.file_ref_b64 ? String(body.file_ref_b64).slice(0, 256) : undefined,
        dc_id: typeof body.dc_id === "number" ? body.dc_id : undefined,
        doc_size: typeof body.doc_size === "number" ? body.doc_size : undefined,
        preview_b64: body.preview_b64 ? String(body.preview_b64).slice(0, 16384) : undefined,
        gradient_hex_1: String(body.gradient_hex_1 ?? "#3390EC").slice(0, 16),
        gradient_hex_2: String(body.gradient_hex_2 ?? "#1C5A99").slice(0, 16),
        updated_at: Math.floor(Date.now() / 1000),
      };
      const serialized = JSON.stringify(payload);
      await env.RUSTGRAM_KV.put(`banner:${uid}`, serialized);
      return jsonResponse({ ok: true, user_id: uid, banner: payload });
    }

    if (request.method === "POST" && path === "/v1/presence/update") {
      const uid = await verifySessionToken(request, env.JWT_SECRET);
      if (!uid) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }
      let body: Partial<PresencePayload>;
      try {
        body = (await request.json()) as Partial<PresencePayload>;
      } catch {
        return jsonResponse({ ok: false, error: "Invalid JSON" }, 400);
      }

      const nowSec = Math.floor(Date.now() / 1000);
      const kind = body.kind ?? "none";

      if (kind === "none") {
        const cached = presenceMemoryCache.get(uid);
        if (!cached || cached.payload !== null) {
          await env.RUSTGRAM_KV.delete(`presence:${uid}`);
          presenceMemoryCache.set(uid, {
            hash: "none",
            payload: null,
            kvWrittenAtSec: nowSec,
            kvExpiresAtSec: nowSec + 90,
          });
        }
        return jsonResponse({ ok: true, cleared: true });
      }

      const payload: PresencePayload = {
        kind: kind === "voice" || kind === "game" || kind === "music" || kind === "manual" ? kind : "manual",
        title: String(body.title ?? "").slice(0, 96),
        subtitle: String(body.subtitle ?? "").slice(0, 128),
        extra_id: body.extra_id ? String(body.extra_id).slice(0, 64) : undefined,
        username: body.username ? String(body.username).slice(0, 64) : undefined,
        icon_key: body.icon_key ? String(body.icon_key).slice(0, 96) : undefined,
        started_at: typeof body.started_at === "number" && body.started_at > 0 ? Math.floor(body.started_at) : nowSec,
        updated_at: nowSec,
      };

      const contentHash = stableHash(
        `${payload.kind}|${payload.title}|${payload.subtitle}|${payload.extra_id ?? ""}|${payload.username ?? ""}`
      );
      const cached = presenceMemoryCache.get(uid);
      if (cached && cached.hash === contentHash && cached.kvExpiresAtSec - nowSec > 35) {
        cached.payload = payload;
        return jsonResponse({
          ok: true,
          skipped_kv: true,
          ttl_remaining: cached.kvExpiresAtSec - nowSec,
        });
      }

      await env.RUSTGRAM_KV.put(`presence:${uid}`, JSON.stringify(payload), { expirationTtl: 90 });
      presenceMemoryCache.set(uid, {
        hash: contentHash,
        payload,
        kvWrittenAtSec: nowSec,
        kvExpiresAtSec: nowSec + 90,
      });
      return jsonResponse({ ok: true, skipped_kv: false, ttl: 90 });
    }

    if (request.method === "GET" && path.startsWith("/v1/profile/")) {
      const targetId = path.slice("/v1/profile/".length).trim();
      if (!isValidUserId(targetId)) {
        return jsonResponse({ ok: false, error: "Invalid userId" }, 400);
      }
      const nowSec = Math.floor(Date.now() / 1000);
      const memPresence = presenceMemoryCache.get(targetId);
      const useMemPresence = memPresence && memPresence.kvExpiresAtSec > nowSec && nowSec - memPresence.kvWrittenAtSec < 15;

      const [banner, presence] = await Promise.all([
        env.RUSTGRAM_KV.get<BannerPayload>(`banner:${targetId}`, "json"),
        useMemPresence ? Promise.resolve(memPresence.payload) : env.RUSTGRAM_KV.get<PresencePayload>(`presence:${targetId}`, "json"),
      ]);

      return jsonResponse(
        { ok: true, user_id: targetId, banner: banner ?? null, presence: presence ?? null },
        200,
        { "Cache-Control": "public, max-age=15" }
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

      const nowSec = Math.floor(Date.now() / 1000);
      const results = await Promise.all(
        uniqueIds.map(async (id) => {
          const mem = presenceMemoryCache.get(id);
          if (mem && mem.kvExpiresAtSec > nowSec && nowSec - mem.kvWrittenAtSec < 15) {
            return [id, mem.payload] as const;
          }
          const kvVal = await env.RUSTGRAM_KV.get<PresencePayload>(`presence:${id}`, "json");
          return [id, kvVal ?? null] as const;
        })
      );

      const items: Record<string, PresencePayload | null> = {};
      for (const [id, val] of results) {
        items[id] = val;
      }
      return jsonResponse({ ok: true, items }, 200, { "Cache-Control": "public, max-age=10" });
    }

    return jsonResponse({ ok: false, error: "Not found" }, 404);
  },
};
