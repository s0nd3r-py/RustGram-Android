#!/usr/bin/env node
/**
 * Deterministic generator for TMessagesProj/src/main/assets/pets/catalog.json.
 * Combines:
 *   1. RustGram's default Clawd frames from rustgram-core/src/pet_sprites.rs
 *   2. Original 12x12 (big) and 8x8 (mini) pixel-art species from uppinote20/claude-pets (MIT)
 *
 * Usage:
 *   node Tools/generate_pet_catalog.mjs <path-to-claude-pets-repo>
 */
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL, fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, '..');
const claudePetsDir = process.argv[2];
if (!claudePetsDir) {
  console.error('Usage: node Tools/generate_pet_catalog.mjs <path-to-claude-pets-repo>');
  process.exit(1);
}

const speciesUrl = pathToFileURL(path.resolve(claudePetsDir, 'hooks/species.ts')).href;
const { SPECIES } = await import(speciesUrl);

// Overlays directly from claude-pets/hooks/scene.ts (lines 66-68)
const HEART = ['hh.hh', 'hhhhh', '.hhh.', '..h..'];
const HEART_INK = { h: 0xff87af };
const SPARKLE = ['.s.', 'sws', '.s.'];
const SPARKLE_INK = { s: 0xffe98a, w: 0xfff3dc };

const PET_META = {
  cat:     { accent: '#FFD787', name: 'Cat',     desc: 'Warm golden kitty from claude-pets' },
  chick:   { accent: '#FFE98A', name: 'Chick',   desc: 'Cheerful sunny chick with tiny wings' },
  dog:     { accent: '#E8C39E', name: 'Dog',     desc: 'Friendly floppy-eared pup' },
  slime:   { accent: '#9FE0A8', name: 'Slime',   desc: 'Bouncy mint pixel slime' },
  bunny:   { accent: '#ECE4F4', name: 'Bunny',   desc: 'Soft long-eared bunny' },
  hamster: { accent: '#F5B971', name: 'Hamster', desc: 'Chubby golden hamster' },
  penguin: { accent: '#4F5B82', name: 'Penguin', desc: 'Cozy waddling penguin' },
  frog:    { accent: '#8FD18A', name: 'Frog',    desc: 'Calm green frog companion' },
};

const ORDER = ['cat', 'chick', 'dog', 'slime', 'bunny', 'hamster', 'penguin', 'frog'];

function rgbHex(num) {
  return '#' + (num & 0xffffff).toString(16).toUpperCase().padStart(6, '0');
}

function applyRowOverrides(baseRows, overrides) {
  const out = [...baseRows];
  if (overrides) {
    for (const [k, v] of Object.entries(overrides)) {
      const idx = Number(k);
      if (idx >= 0 && idx < out.length) out[idx] = v;
    }
  }
  return out;
}

/** Merge rows + optional overlay into exact RLE horizontal spans [x, y, w, "#RRGGBB"]. */
function compileGrid(rows, ink, overlay) {
  const baseH = rows.length;
  const baseW = rows[0].length;
  const padX = overlay ? Math.max(0, -overlay.x, (overlay.x + overlay.rows[0].length) - baseW) : 0;
  // Use symmetric left/right padding of 0 unless overlay extends outside sprite
  const leftPad = overlay && overlay.x < 0 ? -overlay.x : 0;
  const rightPad = overlay ? Math.max(0, (overlay.x + overlay.rows[0].length) - baseW) : 0;
  const topPad = overlay && overlay.y < 0 ? -overlay.y : 0;
  const bottomPad = overlay ? Math.max(0, (overlay.y + overlay.rows.length) - baseH) : 0;

  const w = baseW + leftPad + rightPad;
  const h = baseH + topPad + bottomPad;
  const grid = Array.from({ length: h }, () => Array(w).fill(null));

  for (let y = 0; y < baseH; y++) {
    const row = rows[y];
    for (let x = 0; x < row.length; x++) {
      const ch = row[x];
      if (ch === '.') continue;
      const color = ink[ch];
      if (color === undefined) {
        throw new Error(`Missing ink color for mark '${ch}' in row '${row}'`);
      }
      grid[y + topPad][x + leftPad] = rgbHex(color);
    }
  }

  if (overlay) {
    for (let y = 0; y < overlay.rows.length; y++) {
      const row = overlay.rows[y];
      for (let x = 0; x < row.length; x++) {
        const ch = row[x];
        if (ch === '.') continue;
        const color = overlay.ink[ch];
        if (color !== undefined) {
          grid[y + overlay.y + topPad][x + overlay.x + leftPad] = rgbHex(color);
        }
      }
    }
  }

  return gridToSpans(grid, w, h, leftPad, topPad, baseW, baseH);
}

function gridToSpans(grid, w, h, anchorX = 0, anchorY = 0, baseW = w, baseH = h) {
  const spans = [];
  for (let y = 0; y < h; y++) {
    let x = 0;
    while (x < w) {
      const col = grid[y][x];
      if (!col) {
        x++;
        continue;
      }
      let end = x + 1;
      while (end < w && grid[y][end] === col) end++;
      spans.push([x, y, end - x, col]);
      x = end;
    }
  }
  return { w, h, ax: anchorX, ay: anchorY, bw: baseW, bh: baseH, spans };
}

function buildClaudePetFrames(sprite, ink, isBig) {
  const baseW = sprite.rows[0].length;
  const baseH = sprite.rows.length;
  const idle = sprite.rows;
  const shut = applyRowOverrides(idle, sprite.eyesShut);
  const feet = applyRowOverrides(idle, sprite.feetApart);
  const tear = applyRowOverrides(idle, sprite.tear);

  const mkFrame = (rows, durationMs, offsetY = 0, overlay = null) => {
    const compiled = compileGrid(rows, ink, overlay);
    return {
      w: compiled.w,
      h: compiled.h,
      ax: compiled.ax,
      ay: compiled.ay,
      d: durationMs,
      oy: offsetY,
      s: compiled.spans,
    };
  };

  // Overlay placement directly mirrored from scene.ts lines 495 & 513 (clipped cleanly with padding)
  const sparkleL = { rows: SPARKLE, ink: SPARKLE_INK, x: -3, y: 1 };
  const sparkleR = { rows: SPARKLE, ink: SPARKLE_INK, x: baseW, y: isBig ? -1 : 0 };
  const heart0 = { rows: HEART, ink: HEART_INK, x: baseW + 1, y: isBig ? -1 : 0 };
  const heart1 = { rows: HEART, ink: HEART_INK, x: baseW + 1, y: isBig ? 0 : 1 };

  return {
    baseW,
    baseH,
    frames: {
      idle: [mkFrame(idle, 1200)],
      blink: [mkFrame(idle, 2400), mkFrame(shut, 150)],
      walk: [mkFrame(idle, 220, 0), mkFrame(feet, 220, -1)],
      sleep: [mkFrame(shut, 900), mkFrame(shut, 900, 0)],
      happy: [mkFrame(shut, 320, -1, sparkleL), mkFrame(shut, 320, 0, sparkleR)],
      love: [mkFrame(shut, 420, 0, heart0), mkFrame(shut, 420, 0, heart1)],
      tear: [mkFrame(tear, 800)],
    },
  };
}

/** Parse Clawd frames directly from rustgram-core/src/pet_sprites.rs */
function parseClawd() {
  const rsPath = path.resolve(repoRoot, 'rustgram-core/src/pet_sprites.rs');
  const src = fs.readFileSync(rsPath, 'utf8');

  const palMatch = src.match(/pub static BASE_PALETTE:\s*\[u32;\s*\d+\]\s*=\s*\[([\s\S]*?)\];/);
  if (!palMatch) throw new Error('BASE_PALETTE not found');
  const palette = [];
  for (const m of palMatch[1].matchAll(/0x([0-9A-Fa-f]{8})/g)) {
    const val = parseInt(m[1], 16) >>> 0;
    const a = (val >>> 24) & 0xff;
    const r = (val >>> 16) & 0xff;
    const g = (val >>> 8) & 0xff;
    const b = val & 0xff;
    palette.push(a === 0xff
      ? '#' + ((val & 0xffffff).toString(16).toUpperCase().padStart(6, '0'))
      : '#' + m[1].toUpperCase());
  }

  const spansMatch = src.match(/pub static SPANS:\s*\[PixelSpan;\s*\d+\]\s*=\s*\[([\s\S]*?)\];/);
  if (!spansMatch) throw new Error('SPANS not found');
  const allSpans = [];
  for (const m of spansMatch[1].matchAll(/PixelSpan\s*\{\s*x:\s*(\d+),\s*y:\s*(\d+),\s*w:\s*(\d+),\s*color_idx:\s*(\d+)\s*\}/g)) {
    allSpans.push({ x: +m[1], y: +m[2], w: +m[3], c: +m[4] });
  }

  const framesMatch = src.match(/pub static FRAMES:\s*\[SpriteFrame;\s*\d+\]\s*=\s*\[([\s\S]*?)\];/);
  if (!framesMatch) throw new Error('FRAMES not found');
  const allFrames = [];
  for (const m of framesMatch[1].matchAll(/SpriteFrame\s*\{\s*span_start:\s*(\d+),\s*span_len:\s*(\d+),\s*width:\s*(\d+),\s*height:\s*(\d+),\s*feet_y:\s*(\d+),\s*duration_ms:\s*(\d+)\s*\}/g)) {
    allFrames.push({
      start: +m[1], len: +m[2], w: +m[3], h: +m[4], feetY: +m[5], d: +m[6],
    });
  }

  const extractFrame = (idx, extraOverlayIdx = -1, ovX = 0, ovY = 0) => {
    const f = allFrames[idx];
    const spans = [];
    for (let i = f.start; i < f.start + f.len; i++) {
      const sp = allSpans[i];
      spans.push([sp.x, sp.y, sp.w, palette[sp.c]]);
    }
    let w = f.w;
    let h = f.h;
    if (extraOverlayIdx >= 0) {
      const ov = allFrames[extraOverlayIdx];
      for (let i = ov.start; i < ov.start + ov.len; i++) {
        const sp = allSpans[i];
        spans.push([sp.x + ovX, sp.y + ovY, sp.w, palette[sp.c]]);
        if (sp.x + ovX + sp.w > w) w = sp.x + ovX + sp.w;
        if (sp.y + ovY + 1 > h) h = sp.y + ovY + 1;
      }
    }
    return { w, h, ax: 0, ay: f.h - f.feetY, d: f.d, oy: 0, s: spans };
  };

  // Canonical frame indices from pet_sprites.rs lines 3337-3360
  const FRAME_IDLE = 0;
  const FRAME_BLINK = 1;
  const FRAME_SLEEP = 2;
  const WALK = [4, 5, 6, 7, 8, 9, 10, 11];
  const JUMP = [12, 13, 14, 15, 16, 17, 18, 19, 20];
  const DANCE = [21, 22, 24, 26, 28, 30, 32, 34]; // smooth subset of real dance sequence
  const HEART_IDX = 67;
  const SPARKLE_IDX = 73;

  const frames = {
    idle: [extractFrame(FRAME_IDLE)],
    blink: [
      { ...extractFrame(FRAME_IDLE), d: 2400 },
      extractFrame(FRAME_BLINK),
    ],
    walk: WALK.map((i) => extractFrame(i)),
    sleep: [
      extractFrame(FRAME_SLEEP),
      { ...extractFrame(FRAME_SLEEP), d: 700, oy: 0 },
    ],
    happy: DANCE.map((i, idx) =>
      extractFrame(i, SPARKLE_IDX, idx % 2 === 0 ? 19 : 0, idx % 2 === 0 ? 0 : 2)
    ),
    jump: JUMP.map((i) => extractFrame(i)),
    love: [
      extractFrame(FRAME_BLINK, HEART_IDX, 17, 0),
      { ...extractFrame(FRAME_IDLE, HEART_IDX, 17, 1), d: 420 },
    ],
  };

  return {
    id: 'clawd',
    nameKey: 'RG_Pet_Clawd_Name',
    descKey: 'RG_Pet_Clawd_Desc',
    defaultName: 'Clawd',
    defaultDesc: 'Classic RustGram pixel mascot',
    assetVersion: 1,
    available: true,
    isDefault: true,
    source: 'ItzSkyeYT/clawd-pet',
    accentColor: '#D87756',
    purr: 'click',
    supportedStates: ['idle', 'blink', 'walk', 'sleep', 'happy', 'jump', 'love'],
    big: { w: 24, h: 17, frames },
    mini: { w: 24, h: 17, frames },
  };
}

const pets = [parseClawd()];

for (const id of ORDER) {
  const sp = SPECIES[id];
  if (!sp) throw new Error(`Species '${id}' missing in claude-pets/hooks/species.ts`);
  const meta = PET_META[id];
  const big = buildClaudePetFrames(sp.big, sp.ink, true);
  const mini = buildClaudePetFrames(sp.mini, sp.ink, false);
  pets.push({
    id,
    nameKey: `RG_Pet_${id[0].toUpperCase()}${id.slice(1)}_Name`,
    descKey: `RG_Pet_${id[0].toUpperCase()}${id.slice(1)}_Desc`,
    defaultName: meta.name,
    defaultDesc: meta.desc,
    assetVersion: 1,
    available: true,
    isDefault: false,
    source: 'uppinote20/claude-pets',
    accentColor: meta.accent,
    purr: sp.purr,
    supportedStates: ['idle', 'blink', 'walk', 'sleep', 'happy', 'love', 'tear'],
    big: { w: big.baseW, h: big.baseH, frames: big.frames },
    mini: { w: mini.baseW, h: mini.baseH, frames: mini.frames },
  });
}

const outDir = path.resolve(repoRoot, 'TMessagesProj/src/main/assets/pets');
fs.mkdirSync(outDir, { recursive: true });
const outFile = path.join(outDir, 'catalog.json');
const catalog = {
  schemaVersion: 1,
  assetVersion: 1,
  defaultPetId: 'clawd',
  attribution: 'claude-pets sprites by uppinote (MIT License); Clawd mascot by ItzSkyeYT/clawd-pet',
  pets,
};
fs.writeFileSync(outFile, JSON.stringify(catalog) + '\n', 'utf8');
fs.copyFileSync(path.resolve(claudePetsDir, 'LICENSE'), path.join(outDir, 'LICENSE-claude-pets.txt'));

console.log(`Generated ${outFile}: ${pets.length} pets, ${fs.statSync(outFile).size} bytes`);
