/**
 * The approved look of the 3D dice as plain data and math (no three.js, no DOM): finishes, number sizes, presets,
 * the camera fit, face texture layout and the cache keys. Everything here is unit tested.
 */
import { TABLE, TICK_HZ, type TraySides } from '../constants';
import type { DieShape, Vec3 } from '../geometry';
import type { DiceDesigns, DieDesign, DieFinish, DieRole } from '../types';

export type Quality = 'low' | 'high';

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
export const FONT: Record<TraySides, number> = { 4: 0.18, 6: 0.48, 8: 0.34, 10: 0.32, 12: 0.4, 20: 0.3 };
/** How far from the face centre towards its corner a d4 number sits (fraction of the centre-to-corner distance). */
export const D4_REACH = 0.5;

/** Face texture size in pixels. */
export function textureSize(quality: Quality): number {
  return quality === 'high' ? 256 : 128;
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
];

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

/** A copy of `designs` with a preset's colours and finish on one slot. */
export function applyPreset(designs: DiceDesigns, slot: DieRole, preset: DieDesign): DiceDesigns {
  return { ...designs, [slot]: { body: preset.body, ink: preset.ink, finish: preset.finish, ...preset.edge && { edge: preset.edge } } };
}

/** Whether a design is exactly a preset (colours compared without case). */
export function isPreset(design: DieDesign, preset: DieDesign): boolean {
  return design.body.toLowerCase() === preset.body.toLowerCase() && design.ink.toLowerCase() === preset.ink.toLowerCase()
    && design.finish === preset.finish && (design.edge ?? '').toLowerCase() === (preset.edge ?? '').toLowerCase();
}

/** The cache key of a die's face materials: everything that changes a face texture. */
export function designKey(design: DieDesign, sides: TraySides, hidden: boolean, quality: Quality): string {
  return [design.body.toLowerCase(), design.ink.toLowerCase(), design.edge?.toLowerCase() ?? '', design.finish, sides, hidden ? 'hidden' : 'shown', quality].join('|');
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
export interface FaceLabel { text: string; u: number; v: number; angle: number; size: number; underline: boolean }

/**
 * The numbers of a face. Most dice print the face value upright in the centre; the d4 prints the value of each of the
 * face's corners next to that corner, its top pointing at the corner, so it reads upright while that corner points up.
 * Hidden dice print `?` instead.
 */
export function faceLabels(shape: DieShape, faceIndex: number, hidden: boolean): FaceLabel[] {
  const face = shape.faces[faceIndex];
  const size = FONT[shape.sides];
  if (shape.read === 'vertex') {
    return face.idx.map(m => {
      const [u, v] = faceUv(face, shape.vertices[m]);
      const du = u - 0.5, dv = v - 0.5;
      const text = hidden ? '?' : String(shape.vertexValues![m]);
      return { text, u: 0.5 + du * D4_REACH, v: 0.5 + dv * D4_REACH, angle: Math.atan2(du, dv), size, underline: false };
    });
  }
  const underline = !hidden && shape.sides >= 8 && (face.value === 6 || face.value === 9);
  return [{ text: hidden ? '?' : String(face.value), u: 0.5, v: 0.5, angle: 0, size, underline }];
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
