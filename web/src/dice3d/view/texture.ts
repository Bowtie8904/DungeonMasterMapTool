/**
 * Generated die body textures as plain math (no DOM, no three.js). A texture is a solid 3D pattern in die space: every
 * pixel of a face texture is mapped back to its point on the die and coloured from there, so the pattern runs across the
 * face edges without seams, as if the die were cut from one block. The same design gives the same pixels everywhere.
 */
import type { DieShape, Vec3 } from '../geometry';
import type { DieDesign, DieTexture } from '../types';

export type Rgb = [number, number, number];

/** `#rrggbb` as 0..255 channels (black for anything else). */
export function hexRgb(hex: string): Rgb {
  const m = /^#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(hex);
  return m ? [parseInt(m[1], 16), parseInt(m[2], 16), parseInt(m[3], 16)] : [0, 0, 0];
}

export function rgbHex(rgb: readonly number[]): string {
  return '#' + rgb.map(c => Math.round(Math.max(0, Math.min(255, c))).toString(16).padStart(2, '0')).join('');
}

const clamp01 = (t: number) => (t < 0 ? 0 : t > 1 ? 1 : t);
function mix(a: Rgb, b: Rgb, t: number): Rgb {
  const k = clamp01(t);
  return [a[0] + (b[0] - a[0]) * k, a[1] + (b[1] - a[1]) * k, a[2] + (b[2] - a[2]) * k];
}

/** A fixed permutation of 0..255 (doubled) and a random value per entry, so noise is table lookups. */
const PERM = new Uint8Array(512);
const VALUES = new Float32Array(256);
{
  let state = 0x9e3779b9;
  const next = () => { state = Math.imul(state ^ (state >>> 15), 0x2c1b3c6d); state ^= state >>> 12; return (state >>> 0) / 4294967296; };
  const order = Array.from({ length: 256 }, (_, i) => i);
  for (let i = 255; i > 0; i--) { const j = Math.floor(next() * (i + 1)); [order[i], order[j]] = [order[j], order[i]]; }
  for (let i = 0; i < 512; i++) PERM[i] = order[i & 255];
  for (let i = 0; i < 256; i++) VALUES[i] = next();
}

/** A repeatable pseudo-random number in 0..1 for an integer lattice point (repeats every 256 units). */
export function hash3(x: number, y: number, z: number): number {
  return VALUES[PERM[PERM[PERM[x & 255] + (y & 255)] + (z & 255)]];
}

/** Smooth 3D value noise in 0..1. */
export function noise3(x: number, y: number, z: number): number {
  const xf0 = Math.floor(x), yf0 = Math.floor(y), zf0 = Math.floor(z);
  const xf = x - xf0, yf = y - yf0, zf = z - zf0;
  const xi = xf0 & 255, yi = yf0 & 255, zi = zf0 & 255;
  const u = xf * xf * (3 - 2 * xf), v = yf * yf * (3 - 2 * yf), w = zf * zf * (3 - 2 * zf);
  const a = PERM[xi] + yi, b = PERM[xi + 1] + yi;
  const aa = PERM[a] + zi, ab = PERM[a + 1] + zi, ba = PERM[b] + zi, bb = PERM[b + 1] + zi;
  const x00 = VALUES[PERM[aa]] + (VALUES[PERM[ba]] - VALUES[PERM[aa]]) * u;
  const x10 = VALUES[PERM[ab]] + (VALUES[PERM[bb]] - VALUES[PERM[ab]]) * u;
  const x01 = VALUES[PERM[aa + 1]] + (VALUES[PERM[ba + 1]] - VALUES[PERM[aa + 1]]) * u;
  const x11 = VALUES[PERM[ab + 1]] + (VALUES[PERM[bb + 1]] - VALUES[PERM[ab + 1]]) * u;
  const y0 = x00 + (x10 - x00) * v, y1 = x01 + (x11 - x01) * v;
  return y0 + (y1 - y0) * w;
}

/** Fractal noise: `octaves` layers of value noise, each twice as fine and half as strong (0..1, mostly around 0.5). */
export function fbm(x: number, y: number, z: number, octaves = 4): number {
  let sum = 0, amp = 0.5, f = 1, norm = 0;
  for (let i = 0; i < octaves; i++) {
    sum += amp * noise3(x * f + i * 31.7, y * f - i * 17.3, z * f + i * 11.1);
    norm += amp;
    f *= 2;
    amp *= 0.5;
  }
  return sum / norm;
}

/** Distances to the nearest and second nearest of one random point per unit cell (cellular noise). */
function cells(x: number, y: number, z: number): [number, number] {
  const xi = Math.floor(x), yi = Math.floor(y), zi = Math.floor(z);
  let d1 = 9, d2 = 9;
  for (let i = -1; i <= 1; i++) for (let j = -1; j <= 1; j++) for (let k = -1; k <= 1; k++) {
    const cx = xi + i, cy = yi + j, cz = zi + k;
    const dx = cx + hash3(cx, cy, cz) - x, dy = cy + hash3(cx + 101, cy, cz) - y, dz = cz + hash3(cx, cy + 57, cz) - z;
    const d = Math.sqrt(dx * dx + dy * dy + dz * dz);
    if (d < d1) { d2 = d1; d1 = d; } else if (d < d2) d2 = d;
  }
  return [d1, d2];
}

const WHITE: Rgb = [255, 255, 255];
const SPACE: Rgb = [6, 6, 16];

/**
 * The colour of a texture at a die-space point `p` (about -1..1 on every axis), from the body and pattern colours.
 * `seed` picks the variation (it shifts the noise).
 */
export function textureColour(texture: DieTexture, p: Vec3, body: Rgb, pattern: Rgb, seed: number): Rgb {
  // The seed moves the die to another place in the noise (and turns the gradient).
  const o = (seed % 1000) * 7.31 + Math.floor(seed / 1000) * 0.37;
  const x = p[0] + o, y = p[1] - o * 0.6, z = p[2] + o * 0.3;
  switch (texture) {
    case 'gradient': {
      const t = (p[1] * Math.cos(seed) + p[0] * Math.sin(seed) + 1.1) / 2.2;
      return mix(body, pattern, t * t * (3 - 2 * t));
    }
    case 'marble': {
      const t = Math.abs(Math.sin((x * 2 + y * 1.3 + z * 0.7) * 2.2 + fbm(x * 1.6, y * 1.6, z * 1.6) * 8));
      const veins = Math.pow(1 - t, 8) * 1.1;
      return mix(mix(body, WHITE, (fbm(x * 3 + 5.5, y * 3, z * 3, 2) - 0.5) * 0.25), pattern, veins);
    }
    case 'wood': {
      const r = Math.hypot(x * 1.2, z * 1.2 + 0.5) * 7 + fbm(x * 1.4, y * 0.35, z * 1.4, 3) * 3.2;
      const ring = r - Math.floor(r);
      return mix(body, pattern, Math.pow(ring, 2.6) * 0.85 + (noise3(x * 10 + 3.3, y * 1.2, z * 10) - 0.5) * 0.35);
    }
    case 'stone': {
      const n = fbm(x * 2.6, y * 2.6, z * 2.6);
      const grain = hash3(Math.floor(x * 44), Math.floor(y * 44), Math.floor(z * 44));
      const base = mix(body, pattern, (n - 0.35) * 1.6);
      return grain > 0.9 ? mix(base, WHITE, 0.35) : grain < 0.08 ? mix(base, pattern, 0.6) : base;
    }
    case 'nebula': {
      const cloud = fbm(x * 1.3 + 3, y * 1.3, z * 1.3);
      const glow = fbm(x * 2.1 + 9.1, y * 2.1, z * 2.1, 3);
      const sky = mix(mix(SPACE, body, cloud * 1.7 - 0.2), pattern, Math.pow(glow, 2) * 2.4 - 0.25);
      const star = hash3(Math.floor(x * 60) + 21, Math.floor(y * 60), Math.floor(z * 60));
      return star > 0.988 ? mix(sky, WHITE, (star - 0.988) * 83) : sky;
    }
    case 'flakes': {
      const h = hash3(Math.floor(x * 50), Math.floor(y * 50), Math.floor(z * 50));
      const base = mix(body, [0, 0, 0], (fbm(x * 5, y * 5, z * 5, 2) - 0.5) * 0.3);
      return h > 0.74 ? mix(base, mix(pattern, WHITE, (h - 0.74) * 1.6), 0.5 + (h - 0.74) * 2) : base;
    }
    case 'swirl': {
      const angle = Math.atan2(z, x);
      const r = Math.hypot(x - o, z - o * 0.3);
      return mix(body, pattern, ((Math.sin(angle * 3 + r * 6 + y * 4 + fbm(x, y, z, 3) * 4) + 1) / 2) * 0.9);
    }
    case 'scales': {
      const [d1, d2] = cells(x * 3.2, y * 3.2, z * 3.2);
      const edge = clamp01((d2 - d1) * 6);
      return mix(mix(pattern, body, edge), WHITE, (1 - d1) * 0.12);
    }
  }
}

/** The pattern colour of a design: its own, or one derived from the body (darker on light bodies, lighter on dark ones). */
export function patternColour(design: DieDesign): string {
  if (design.pattern) return design.pattern;
  const body = hexRgb(design.body);
  return rgbHex(luminance(body) > 0.4 ? body.map(c => c * 0.45) : mix(body, WHITE, 0.55));
}

/** Relative luminance (WCAG) of an sRGB colour. */
export function luminance(rgb: readonly number[]): number {
  const lin = (c: number) => { const s = c / 255; return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4); };
  return 0.2126 * lin(rgb[0]) + 0.7152 * lin(rgb[1]) + 0.0722 * lin(rgb[2]);
}

/** The WCAG contrast ratio (1..21) of two colours. */
export function contrast(a: readonly number[], b: readonly number[]): number {
  const la = luminance(a), lb = luminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

/** The die scale the textures are made for: points are divided by it, so every die size shows the pattern alike. */
const DIE_RADIUS = 1.3;

/**
 * The RGBA pixels (`n` × `n`, rows top down) of a face's textured body: each pixel coloured from its point on the die,
 * mixed into the body colour by the design's strength. Pixels well outside the face are left in the body colour.
 */
export function paintTexture(design: DieDesign, face: DieShape['faces'][number], outline: ReadonlyArray<[number, number]>, n: number): Uint8ClampedArray {
  const pixels = new Uint8ClampedArray(n * n * 4);
  const body = hexRgb(design.body);
  for (let i = 0; i < n * n; i++) { pixels[i * 4] = body[0]; pixels[i * 4 + 1] = body[1]; pixels[i * 4 + 2] = body[2]; pixels[i * 4 + 3] = 255; }
  if (!design.texture) return pixels;
  const pattern = hexRgb(patternColour(design));
  const strength = design.strength ?? 1;
  const seed = design.seed ?? 0;
  const margin = 0.08;
  const us = outline.map(([u]) => u), vs = outline.map(([, v]) => v);
  const i0 = Math.max(0, Math.floor((Math.min(...us) - margin) * n)), i1 = Math.min(n - 1, Math.ceil((Math.max(...us) + margin) * n));
  const j0 = Math.max(0, Math.floor((1 - Math.max(...vs) - margin) * n)), j1 = Math.min(n - 1, Math.ceil((1 - Math.min(...vs) + margin) * n));
  const s = 2 * face.halfSize;
  // Large textures are sampled on every second pixel in both directions (each sample fills a 2 × 2 block): a quarter of
  // the work, and finer than the screen shows the dice.
  const step = n >= 256 ? 2 : 1;
  for (let j = j0 - (j0 % step); j <= j1; j += step) {
    const dv = (1 - (j + step / 2) / n - 0.5) * s;
    for (let i = i0 - (i0 % step); i <= i1; i += step) {
      const du = ((i + step / 2) / n - 0.5) * s;
      const p: Vec3 = [
        (face.centroid[0] + face.x[0] * du + face.y[0] * dv) / DIE_RADIUS,
        (face.centroid[1] + face.x[1] * du + face.y[1] * dv) / DIE_RADIUS,
        (face.centroid[2] + face.x[2] * du + face.y[2] * dv) / DIE_RADIUS];
      const c = mix(body, textureColour(design.texture, p, body, pattern, seed), strength);
      for (let jj = j; jj < Math.min(n, j + step); jj++) for (let ii = i; ii < Math.min(n, i + step); ii++) {
        const k = (jj * n + ii) * 4;
        pixels[k] = c[0]; pixels[k + 1] = c[1]; pixels[k + 2] = c[2];
      }
    }
  }
  return pixels;
}
