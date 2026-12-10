/**
 * The approved look of the 3D dice as plain data and math (no three.js, no DOM): finishes, number sizes, presets,
 * the camera fit, face texture layout and the cache keys. Everything here is unit tested.
 */
import { TABLE, TICK_HZ, type TraySides } from '../constants';
import type { DieShape, Vec3 } from '../geometry';
import { DIE_TEXTURES, MAX_TEXTURE_SEED, type DiceDesigns, type DieDesign, type DieFinish, type DieRole, type DieTexture } from '../types';
import { contrast, hexRgb, patternColour, rgbHex } from './texture';

/** Texture quality: the tray's Low and High settings, and `draft` for the editor's preview while a control is dragged. */
export type Quality = 'draft' | 'low' | 'high';

/**
 * Surface of each finish. `opacity` is the material's (faded dice multiply it); `body` and `edge` are how opaque the body and
 * the face edges are (alpha map), so glass dice show the map through them while their numbers stay fully opaque. The numbers
 * are always painted matte (see `NUMBER_ROUGHNESS`).
 */
export const FINISH: Record<DieFinish, { roughness: number; metalness: number; opacity: number; body: number; edge: number }> = {
  matte: { roughness: 0.8, metalness: 0, opacity: 1, body: 1, edge: 1 },
  gloss: { roughness: 0.34, metalness: 0, opacity: 1, body: 1, edge: 1 },
  metal: { roughness: 0.38, metalness: 0.85, opacity: 1, body: 1, edge: 1 },
  glass: { roughness: 0.06, metalness: 0, opacity: 1, body: 0.3, edge: 0.85 },
};

/** True for a finish the map shows through. */
export function seeThrough(finish: DieFinish): boolean {
  return FINISH[finish].body < 1;
}
/** Roughness of the painted numbers (0..255 in the roughness map): matte and non-metallic on every finish. */
export const NUMBER_ROUGHNESS = 235;

/** Number height as a fraction of the face texture, per die (the d4 prints three small numbers per face). */
export const FONT: Record<TraySides, number> = { 2: 0.5, 4: 0.18, 6: 0.48, 8: 0.34, 10: 0.32, 12: 0.4, 20: 0.3 };
/** How far from the face centre towards its corner a d4 number sits (fraction of the centre-to-corner distance). */
export const D4_REACH = 0.5;

/** Face texture size in pixels. */
export function textureSize(quality: Quality): number {
  return quality === 'high' ? 256 : quality === 'low' ? 128 : 64;
}

export interface Preset extends DieDesign { name: string }

export const PRESETS: readonly Preset[] = [
  { name: 'Gilded', body: '#d9a93a', ink: '#3a2606', finish: 'metal' },
  { name: 'Ember', body: '#b3412e', ink: '#ffe0c2', finish: 'gloss' },
  { name: 'Amethyst', body: '#4b3279', ink: '#eadcff', finish: 'gloss' },
  { name: 'Moonstone', body: '#cfd8e3', ink: '#2a3442', finish: 'glass' },
  { name: 'Verdant', body: '#2f6b4f', ink: '#e6f5d0', finish: 'matte' },
  { name: 'Obsidian', body: '#16181d', ink: '#e0b04a', finish: 'gloss' },
  { name: 'Bone', body: '#e8e0cc', ink: '#3a2a1a', finish: 'matte' },
  { name: 'Frost', body: '#8fd3f0', ink: '#0e2f40', finish: 'glass' },
  { name: 'Marble Dawn', body: '#efe8e2', ink: '#3b2f2a', finish: 'gloss', texture: 'marble', pattern: '#8f7f78' },
  { name: 'Oak', body: '#9b6a3c', ink: '#f4e4c8', finish: 'matte', texture: 'wood', pattern: '#5b3a1d' },
  { name: 'Granite', body: '#7d7a78', ink: '#fafafa', finish: 'matte', texture: 'stone', pattern: '#2a2826' },
  { name: 'Starfall', body: '#3a2a7a', ink: '#f3eaff', finish: 'gloss', texture: 'nebula', pattern: '#e870c0' },
  { name: 'Dragonscale', body: '#1f5a3a', ink: '#f2e6a0', finish: 'gloss', texture: 'scales', pattern: '#0b2416' },
  { name: 'Sunset', body: '#ff9a3c', ink: '#2a0f2e', finish: 'gloss', texture: 'gradient', pattern: '#8a2a6a' },
  { name: 'Stardust', body: '#1b1f3a', ink: '#ffe9a8', finish: 'metal', texture: 'flakes', pattern: '#e6c35a' },
];

/** The body textures in the editor's order: the stored value (`undefined` = solid) and the name shown. */
export const TEXTURES: ReadonlyArray<{ texture: DieTexture | undefined; label: string }> = [
  { texture: undefined, label: 'Solid' }, ...DIE_TEXTURES.map(texture => ({ texture, label: texture[0].toUpperCase() + texture.slice(1) }))];

export const SLOTS: ReadonlyArray<{ slot: DieRole; label: string }> = [
  { slot: 'hope', label: 'Hope die' }, { slot: 'fear', label: 'Fear die' }, { slot: 'other', label: 'Other dice' }];

export const FINISHES: ReadonlyArray<{ finish: DieFinish; label: string }> = [
  { finish: 'matte', label: 'Matte' }, { finish: 'gloss', label: 'Glossy' }, { finish: 'metal', label: 'Metal' }, { finish: 'glass', label: 'Glass' }];

/** The colour the edges of a design without an edge colour look like (its body under the dark edge line), for the editor. */
export function defaultEdge(design: DieDesign): string {
  const body = /^#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(design.body);
  if (!body) return '#000000';
  return '#' + body.slice(1).map(hex => Math.round(parseInt(hex, 16) * 0.62).toString(16).padStart(2, '0')).join('');
}

/** A copy of `designs` with `patch` applied to one slot (the other slots are kept as they are). */
export function withDesign(designs: DiceDesigns, slot: DieRole, patch: Partial<DieDesign>): DiceDesigns {
  return { ...designs, [slot]: { ...designs[slot], ...patch } };
}

/** A copy of `design` with the given fields set; `undefined` values remove a field (so JSON and comparisons stay clean). */
export function patchDesign(design: DieDesign, patch: Partial<DieDesign>): DieDesign {
  const next: Record<string, unknown> = { ...design, ...patch };
  for (const key of Object.keys(next)) if (next[key] === undefined) delete next[key];
  return next as unknown as DieDesign;
}

/** A copy of `designs` with a preset's colours, finish and texture on one slot (its strength, variation and font kept). */
export function applyPreset(designs: DiceDesigns, slot: DieRole, preset: Preset): DiceDesigns {
  const { name: _name, ...look } = preset;
  return { ...designs, [slot]: patchDesign(designs[slot],
    { edge: undefined, texture: undefined, pattern: undefined, ...look }) };
}

/** Whether a design shows a preset (colours compared without case; strength, variation and font are not compared). */
export function isPreset(design: DieDesign, preset: DieDesign): boolean {
  const same = (a?: string, b?: string) => (a ?? '').toLowerCase() === (b ?? '').toLowerCase();
  return same(design.body, preset.body) && same(design.ink, preset.ink) && design.finish === preset.finish
    && same(design.edge, preset.edge) && design.texture === preset.texture && (!design.texture || same(design.pattern, preset.pattern));
}

/** The cache key of a die's face materials: everything that changes a face texture. */
export function designKey(design: DieDesign, sides: TraySides, hidden: boolean, quality: Quality, faces?: readonly string[]): string {
  const texture = design.texture ? [design.texture, patternColour(design).toLowerCase(), design.strength ?? 1, design.seed ?? 0].join(':') : '';
  return [design.body.toLowerCase(), design.ink.toLowerCase(), design.edge?.toLowerCase() ?? '', design.finish, texture,
    design.font ?? '', sides, hidden ? 'hidden' : 'shown', quality, ...faces ? [JSON.stringify(faces)] : []].join('|');
}

/** Below this contrast between the numbers and the body (or the texture's pattern) the editor warns that they are hard to read. */
export const MIN_NUMBER_CONTRAST = 2.6;

/**
 * The contrast of the numbers against the die: against the body, and against the pattern colour where a texture shows
 * it strongly enough to matter (the lower of both).
 */
export function numberContrast(design: DieDesign): number {
  const ink = hexRgb(design.ink);
  const body = contrast(ink, hexRgb(design.body));
  if (!design.texture) return body;
  const strength = design.strength ?? 1;
  const pattern = hexRgb(patternColour(design));
  const mixed = hexRgb(design.body).map((c, i) => c + (pattern[i] - c) * strength * 0.6);
  return Math.min(body, contrast(ink, mixed));
}

/** HSL (h 0..360, s and l 0..1) as `#rrggbb`. */
function hsl(h: number, s: number, l: number): string {
  const a = s * Math.min(l, 1 - l);
  const f = (n: number) => { const k = (n + h / 30) % 12; return 255 * (l - a * Math.max(-1, Math.min(k - 3, 9 - k, 1))); };
  return rgbHex([f(0), f(8), f(4)]);
}

/**
 * A random design that reads well: a body colour, numbers in strong contrast (light on dark bodies, dark on light ones),
 * a texture (or none) with a pattern in a related hue, and a finish. The font is kept. `random` returns 0..1.
 */
export function randomDesign(current: DieDesign, random: () => number = Math.random): DieDesign {
  const hue = random() * 360;
  const dark = random() < 0.6;
  const body = hsl(hue, 0.35 + random() * 0.5, dark ? 0.16 + random() * 0.2 : 0.62 + random() * 0.2);
  const inkHue = random() < 0.5 ? hue : (hue + 150 + random() * 60) % 360;
  const ink = hsl(inkHue, 0.2 + random() * 0.6, dark ? 0.86 + random() * 0.1 : 0.08 + random() * 0.12);
  const textures = TEXTURES.map(t => t.texture);
  const texture = textures[Math.floor(random() * textures.length)];
  const finish = FINISHES[Math.floor(random() * FINISHES.length)].finish;
  const pattern = hsl((hue + (random() - 0.5) * 120 + 360) % 360, 0.4 + random() * 0.5, dark ? 0.45 + random() * 0.3 : 0.2 + random() * 0.25);
  const design = patchDesign(current, {
    body, ink, finish, edge: undefined, texture, pattern: texture && pattern, strength: undefined,
    seed: texture && Math.floor(random() * (MAX_TEXTURE_SEED + 1)) });
  if (numberContrast(design) >= MIN_NUMBER_CONTRAST) return design;
  // Too little contrast (a saturated hue, or a pattern close to the numbers): plain light or dark numbers, whichever reads
  // better, and a softer pattern if that is still not enough.
  let best = design;
  for (const strength of design.texture ? [undefined, 0.5, 0.25] : [undefined]) {
    best = [ink, '#f4f4f4', '#101010'].map(c => patchDesign(design, { ink: c, strength }))
      .reduce((a, b) => (numberContrast(b) > numberContrast(a) ? b : a));
    if (numberContrast(best) >= MIN_NUMBER_CONTRAST) break;
  }
  return best;
}

/**
 * Drawing-buffer pixels per CSS pixel of a 3D view measured inside the zoomed UI: the device's ratio (capped at 2 for
 * speed; 1 when `sharp` is off, the tray's low quality) times the UI zoom, because a zoomed element's CSS pixel covers
 * `uiScale` viewport pixels. The tray canvas cancels the zoom but is sized from its zoomed host, so the same holds there.
 */
export function viewPixelRatio(devicePixelRatio: number, uiScale: number, sharp = true): number {
  const device = sharp ? Math.min(Number.isFinite(devicePixelRatio) && devicePixelRatio > 0 ? devicePixelRatio : 1, 2) : 1;
  return device * (Number.isFinite(uiScale) && uiScale > 0 ? uiScale : 1);
}

/** The orthographic frustum that shows the whole table in a `width` × `height` area (contain; empty margin outside it). */
export function fitTable(width: number, height: number): { left: number; right: number; top: number; bottom: number } {
  const aspect = Math.max(width, 1) / Math.max(height, 1);
  const halfW = Math.max(TABLE.halfWidth, TABLE.halfDepth * aspect);
  const halfH = halfW / aspect;
  return { left: -halfW, right: halfW, top: halfH, bottom: -halfH };
}

/** Texture coordinates of a die-space point on a face: the face's `x` to the right, `y` up, centred on its centroid. */
export function faceUv(face: DieShape['faces'][number], p: Vec3): [number, number] {
  const d = [p[0] - face.centroid[0], p[1] - face.centroid[1], p[2] - face.centroid[2]];
  const dot = (a: Vec3) => d[0] * a[0] + d[1] * a[1] + d[2] * a[2];
  const s = 2 * face.halfSize;
  return [0.5 + dot(face.x) / s, 0.5 + dot(face.y) / s];
}

/** The outline of a face in texture coordinates, in the face's vertex order. */
export function faceUvPolygon(shape: DieShape, faceIndex: number): Array<[number, number]> {
  const face = shape.faces[faceIndex];
  return face.idx.map(m => faceUv(face, shape.vertices[m]));
}

/**
 * One number printed on a face texture: its text, centre in texture coordinates (v up), rotation in radians (clockwise
 * on the canvas; 0 = upright), height as a fraction of the texture, and whether it is underlined (6 and 9).
 */
export interface FaceLabel {
  text: string; u: number; v: number; angle: number; size: number; underline: boolean;
  /** The widest the text may be, as a fraction of the texture; wider text is drawn smaller (a coin's words). */
  maxWidth?: number;
}

/** How wide a coin's text may be, as a fraction of its cap's texture: inside the inner rim. */
export const COIN_TEXT_WIDTH = 0.62;
/**
 * How wide a dice preset's side text may be, as a fraction of the face texture (a d4's three corner texts share its face);
 * wider text is drawn smaller. Mirrors `WORD_WIDTH` in the DM app's DiceProjection.java.
 */
export const WORD_WIDTH: Readonly<Record<number, number>> = { 4: 0.3, 6: 0.8, 8: 0.55, 10: 0.5, 12: 0.6, 20: 0.5 };

/**
 * The numbers of a face. Most dice print the face value upright in the centre; the d4 prints the value of each of the
 * face's corners next to that corner, its top pointing at the corner, so it reads upright while that corner points up.
 * Hidden dice print `?` instead. A coin's rim prints nothing; its caps print 1 and 2. A dice preset's die prints its side
 * texts (`faces`, one per value) instead of the numbers, each shrunk to fit (`maxWidth`, inside a coin's inner rim).
 */
export function faceLabels(shape: DieShape, faceIndex: number, hidden: boolean, faces?: readonly string[]): FaceLabel[] {
  const face = shape.faces[faceIndex];
  if (shape.sides === 2) {
    if (!face.value) return [];
    const text = hidden ? '?' : faces ? faces[face.value - 1] : String(face.value);
    return [{ text, u: 0.5, v: 0.5, angle: 0, size: FONT[2], underline: false, maxWidth: COIN_TEXT_WIDTH }];
  }
  const size = FONT[shape.sides];
  if (shape.read === 'vertex') {
    return face.idx.map(m => {
      const [u, v] = faceUv(face, shape.vertices[m]);
      const du = u - 0.5, dv = v - 0.5;
      const value = shape.vertexValues![m];
      const text = hidden ? '?' : faces ? faces[value - 1] : String(value);
      return { text, u: 0.5 + du * D4_REACH, v: 0.5 + dv * D4_REACH, angle: Math.atan2(du, dv), size, underline: false,
        ...faces && { maxWidth: WORD_WIDTH[4] } };
    });
  }
  const text = hidden ? '?' : faces ? faces[face.value - 1] : String(face.value);
  // A lone 6 or 9 (also a d100's units die, which prints 0 to 9 as side texts) gets a bar so they can be told apart.
  const underline = shape.sides >= 8 && (text === '6' || text === '9');
  return [{ text, u: 0.5, v: 0.5, angle: 0, size, underline,
    ...faces && { maxWidth: WORD_WIDTH[shape.sides] } }];
}

/** The glow colours (sRGB): gold for Hope and criticals, purple for Fear. */
export const GLOW_COLOR = { gold: '#ffc446', purple: '#a868ff' } as const;

/**
 * How a die's glow looks `age` ticks after its throw stopped: a soft halo under the die (`radius` in table units, `alpha` at
 * its centre) that fades in and then slowly breathes, and on a critical a burst of rays (`burst`) during the first second.
 * Multiplied by the die's own fade (`opacity`). The DM app draws the same (`dmmt.app.dice.DiceProjection`).
 */
export function glowLook(age: number, crit: boolean, opacity: number):
  { radius: number; alpha: number; burst?: { inner: number; outer: number; alpha: number } } {
  const seconds = Math.max(0, age) / TICK_HZ;
  const fadeIn = Math.min(1, seconds / 0.35);
  const radius = 2.2 * (1 + 0.08 * Math.sin(seconds * 3.2));
  const alpha = 0.55 * fadeIn * opacity * (crit ? 1.15 : 1);
  if (!crit || seconds >= 1) return { radius, alpha };
  return { radius, alpha, burst: { inner: 1.2 + seconds * 1.2, outer: 1.6 + seconds * 2.6, alpha: (1 - seconds) * 0.9 * opacity } };
}
