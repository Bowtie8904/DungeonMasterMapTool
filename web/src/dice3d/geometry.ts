/**
 * The shape and numbering of each tray die, shared by the physics (collider points, reading the result) and the
 * renderer (faces, number placement). Vertices are 32-bit literals and everything derived from them uses only
 * + - * / and sqrt, so every browser builds the same dice to the last bit.
 *
 * Numbers are printed on the die from the start: a die's result is the value of its face pointing up (or, on a d4,
 * of its vertex pointing up). Opposite faces add up to sides + 1, like real dice. The d2 is a coin: a 24-sided prism
 * whose two caps are 1 (heads) and 2 (tails); its rim faces carry no value and are never read.
 */
import type { TraySides } from './constants';

export type Vec3 = readonly [number, number, number];

export interface DieFace {
  /** Vertex indices, counter-clockwise seen from outside. */
  idx: number[];
  /** Outward unit normal in die space. */
  normal: Vec3;
  centroid: Vec3;
  /** The printed value (d4: unused, see `DieShape.vertexValues`; 0 on a coin's rim, which is never read). */
  value: number;
  /** Unit vectors in the face plane: `x` to the right and `y` up as the number is printed (x cross y = normal). */
  x: Vec3;
  y: Vec3;
  /** Half the size of the square around the face that a face texture covers, in die units. */
  halfSize: number;
}

export interface DieShape {
  sides: TraySides;
  vertices: Vec3[];
  faces: DieFace[];
  /** `face`: the result is the value of the face pointing up; `vertex`: the d4 result is the value of the vertex pointing up. */
  read: 'face' | 'vertex';
  /** d4 only: the value printed at each vertex (on every face touching it, next to that corner). */
  vertexValues?: number[];
}

const V0 = 0.800000011920929;
const V6 = 0.7200000286102295;
const V8 = 1.25;
const V10 = { r: 1.1200000047683716, a: 0.9060990214347839, b: 0.6583194732666016, c: 0.34609901905059814, d: 1.0651832818984985, e: 0.13597777485847473, h: 1.2879999876022339 };
const V12 = { c: 0.7400000095367432, q: 0.4573451578617096, p: 1.1973451375961304 };
const V20 = { a: 0.6800000071525574, p: 1.1002631187438965 };
/** The coin: `r * cos(k * 15 degrees)` for k = 0..6 (radius 0.95) and the half thickness. */
const COIN = [0.949999988079071, 0.9176295399665833, 0.8227241039276123, 0.6717514395713806, 0.4749999940395355, 0.24587808549404144, 0];
const COIN_HALF = 0.10999999940395355;

/** The coin's rim points: 24 around the y axis, from +x towards +z, the quarter turns built from `COIN` by swapping signs. */
function coinRing(): Array<[number, number]> {
  const ring: Array<[number, number]> = [];
  for (let k = 0; k < 24; k++) {
    const j = k % 6, a = COIN[j], b = COIN[6 - j];
    const quarter = Math.floor(k / 6);
    ring.push(quarter === 0 ? [a, b] : quarter === 1 ? [-b, a] : quarter === 2 ? [-a, -b] : [b, -a]);
  }
  return ring;
}

function rawVertices(sides: TraySides): Vec3[] {
  const signs = [-1, 1];
  switch (sides) {
    case 2: {
      const ring = coinRing();
      return [...ring.map(([x, z]) => [x, COIN_HALF, z] as Vec3), ...ring.map(([x, z]) => [x, -COIN_HALF, z] as Vec3)];
    }
    case 4: return [[V0, V0, V0], [V0, -V0, -V0], [-V0, V0, -V0], [-V0, -V0, V0]];
    case 6: return signs.flatMap(x => signs.flatMap(y => signs.map(z => [x * V6, y * V6, z * V6] as Vec3)));
    case 8: return [[V8, 0, 0], [-V8, 0, 0], [0, V8, 0], [0, -V8, 0], [0, 0, V8], [0, 0, -V8]];
    case 10: {
      const { r, a, b, c, d, e, h } = V10;
      return [[r, 0, e], [a, b, -e], [c, d, e], [-c, d, -e], [-a, b, e], [-r, 0, -e], [-a, -b, e], [-c, -d, -e], [c, -d, e], [a, -b, -e], [0, 0, h], [0, 0, -h]];
    }
    case 12: {
      const { c, q, p } = V12;
      const cube = signs.flatMap(x => signs.flatMap(y => signs.map(z => [x * c, y * c, z * c] as Vec3)));
      const rest = signs.flatMap(s => signs.flatMap(t => [[0, s * q, t * p], [s * q, t * p, 0], [s * p, 0, t * q]] as Vec3[]));
      return [...cube, ...rest];
    }
    case 20: {
      const { a, p } = V20;
      return signs.flatMap(s => signs.flatMap(t => [[0, s * a, t * p], [s * a, t * p, 0], [t * p, 0, s * a]] as Vec3[]));
    }
  }
}

const sub = (a: Vec3, b: Vec3): Vec3 => [a[0] - b[0], a[1] - b[1], a[2] - b[2]];
const add = (a: Vec3, b: Vec3): Vec3 => [a[0] + b[0], a[1] + b[1], a[2] + b[2]];
const scale = (a: Vec3, k: number): Vec3 => [a[0] * k, a[1] * k, a[2] * k];
const dot = (a: Vec3, b: Vec3): number => a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
const cross = (a: Vec3, b: Vec3): Vec3 => [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]];
const length = (a: Vec3): number => Math.sqrt(dot(a, a));
const unit = (a: Vec3): Vec3 => scale(a, 1 / length(a));
const dist = (a: Vec3, b: Vec3): number => length(sub(a, b));

/** The faces of the convex hull: each supporting plane through three vertices (faces of 3 to 5 vertices). */
function hullFaces(vertices: Vec3[]): Array<{ idx: number[]; normal: Vec3; centroid: Vec3 }> {
  const eps = 1e-3;
  const faces: Array<{ idx: number[]; normal: Vec3; centroid: Vec3 }> = [];
  const n = vertices.length;
  for (let i = 0; i < n; i++) for (let j = i + 1; j < n; j++) for (let k = j + 1; k < n; k++) {
    const c = cross(sub(vertices[j], vertices[i]), sub(vertices[k], vertices[i]));
    if (length(c) < 1e-6) continue;
    let normal = unit(c);
    let d = dot(normal, vertices[i]);
    if (d < 0) { normal = scale(normal, -1); d = -d; }
    if (faces.some(f => dot(f.normal, normal) > 0.9999)) continue;
    if (!vertices.every(v => dot(normal, v) <= d + eps)) continue;
    const idx = vertices.map((_, m) => m).filter(m => Math.abs(dot(normal, vertices[m]) - d) < eps);
    const centroid = scale(idx.reduce<Vec3>((s, m) => add(s, vertices[m]), [0, 0, 0]), 1 / idx.length);
    faces.push({ idx: sortAround(idx, vertices, centroid, normal), normal, centroid });
  }
  return faces;
}

/** Sorts a face's vertices counter-clockwise around its normal, by half-plane and cross-product sign (no trigonometry). */
function sortAround(idx: number[], vertices: Vec3[], centroid: Vec3, normal: Vec3): number[] {
  const u = unit(sub(vertices[idx[0]], centroid));
  const w = cross(normal, u);
  const coords = new Map(idx.map(m => { const p = sub(vertices[m], centroid); return [m, [dot(p, u), dot(p, w)] as const]; }));
  const half = (m: number) => { const [a, b] = coords.get(m)!; return b > 1e-9 || (Math.abs(b) <= 1e-9 && a > 0) ? 0 : 1; };
  return [...idx].sort((m1, m2) => {
    const h = half(m1) - half(m2);
    if (h !== 0) return h;
    const [a1, b1] = coords.get(m1)!, [a2, b2] = coords.get(m2)!;
    return -(a1 * b2 - b1 * a2);
  });
}

function buildShape(sides: TraySides): DieShape {
  const vertices = rawVertices(sides);
  const hull = hullFaces(vertices);
  const values = new Map<number, number>();
  if (sides === 2) {
    // The coin's caps: 1 (heads) facing +y, 2 (tails) facing -y; the rim faces stay 0.
    hull.forEach((f, fi) => { if (Math.abs(f.normal[1]) > 0.5) values.set(fi, f.normal[1] > 0 ? 1 : 2); });
  } else if (sides !== 4) {
    let next = 1;
    hull.forEach((f, fi) => {
      if (values.has(fi)) return;
      values.set(fi, next);
      let opposite = -1, best = 2;
      hull.forEach((g, gi) => { if (!values.has(gi) && dot(g.normal, f.normal) < best) { best = dot(g.normal, f.normal); opposite = gi; } });
      if (opposite >= 0) values.set(opposite, sides + 1 - next);
      next++;
    });
  }
  const faces = hull.map((f, fi): DieFace => {
    const pts = f.idx.map(m => vertices[m]);
    // Numbers point at a corner (on the d6 at an edge, on the d10 at the far tip of the kite), as printed dice do.
    const target = sides === 6 ? scale(add(pts[0], pts[1]), 0.5)
      : pts.reduce((a, b) => (dist(b, f.centroid) > dist(a, f.centroid) + 1e-6 ? b : a));
    const y = unit(sub(target, f.centroid));
    const x = cross(y, f.normal);
    const halfSize = Math.max(...pts.map(p => dist(p, f.centroid))) * 1.06;
    return { idx: f.idx, normal: f.normal, centroid: f.centroid, value: values.get(fi) ?? 0, x, y, halfSize };
  });
  return sides === 4 ? { sides, vertices, faces, read: 'vertex', vertexValues: [1, 2, 3, 4] } : { sides, vertices, faces, read: 'face' };
}

const cache = new Map<TraySides, DieShape>();

/** The shape of a tray die (built once per die size). */
export function dieShape(sides: TraySides): DieShape {
  let shape = cache.get(sides);
  if (!shape) { shape = buildShape(sides); cache.set(sides, shape); }
  return shape;
}

/** Rotates a die-space vector by a unit quaternion `[x, y, z, w]`. */
export function rotate(v: Vec3, q: readonly [number, number, number, number]): Vec3 {
  const [qx, qy, qz, qw] = q;
  const t = scale(cross([qx, qy, qz], v), 2);
  return add(add(v, scale(t, qw)), cross([qx, qy, qz], t));
}

/**
 * The result of a die lying with rotation `q`, and how straight up the reading points (1 = flat; below `COCKED_UP`
 * the die is leaning on something).
 */
export function readDie(shape: DieShape, q: readonly [number, number, number, number]): { value: number; up: number } {
  if (shape.read === 'vertex') {
    let best = 0, by = -Infinity;
    shape.vertices.forEach((v, i) => { const y = rotate(v, q)[1]; if (y > by) { by = y; best = i; } });
    // A d4 rests on the face opposite its top vertex; that face's normal points straight down when it lies flat.
    const bottom = shape.faces.find(f => !f.idx.includes(best))!;
    return { value: shape.vertexValues![best], up: -rotate(bottom.normal, q)[1] };
  }
  let best = shape.faces[0], by = -Infinity;
  // A coin's rim is never read: a coin on its edge reads the higher cap, leaning (cocked), so it gets a nudge.
  for (const f of shape.faces) { if (f.value === 0) continue; const y = rotate(f.normal, q)[1]; if (y > by) { by = y; best = f; } }
  return { value: best.value, up: by };
}
