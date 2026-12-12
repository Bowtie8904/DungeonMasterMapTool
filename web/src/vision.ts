/** Port of dmmt.lighting.VisibilityService plus helpers for rasterising visibility into a cell grid. */

export const SHADOW_RAYS = 96;
const ANGLE_EPSILON = 0.0001;

export interface Polygon {
  xs: number[];
  ys: number[];
}

export interface Bounds {
  minX: number;
  minY: number;
  maxX: number;
  maxY: number;
}

function distanceToSegmentSq(px: number, py: number, x1: number, y1: number, x2: number, y2: number): number {
  const dx = x2 - x1;
  const dy = y2 - y1;
  const lenSq = dx * dx + dy * dy;
  let t = lenSq === 0 ? 0 : ((px - x1) * dx + (py - y1) * dy) / lenSq;
  t = Math.max(0, Math.min(1, t));
  const sx = x1 + t * dx - px;
  const sy = y1 + t * dy - py;
  return sx * sx + sy * sy;
}

function filterSegments(lx: number, ly: number, range: number, segments: ArrayLike<number>, stride = 4): number[] {
  const out: number[] = [];
  const rangeSq = range * range;
  for (let i = 0; i + stride <= segments.length; i += stride) {
    if (distanceToSegmentSq(lx, ly, segments[i], segments[i + 1], segments[i + 2], segments[i + 3]) <= rangeSq) {
      for (let k = 0; k < stride; k++) out.push(segments[i + k]);
    }
  }
  return out;
}

/** Distance along the ray to the segment, or -1 when the ray misses it. */
function crossing(ox: number, oy: number, dx: number, dy: number, x1: number, y1: number, x2: number, y2: number): number {
  const ex = x2 - x1;
  const ey = y2 - y1;
  const denom = dx * ey - dy * ex;
  if (Math.abs(denom) < 1e-12) {
    return -1;
  }
  const wx = x1 - ox;
  const wy = y1 - oy;
  const t = (wx * ey - wy * ex) / denom;
  const u = (wx * dy - wy * dx) / denom;
  return t >= 0 && u >= 0 && u <= 1 ? t : -1;
}

function castRay(ox: number, oy: number, dx: number, dy: number, maxDistance: number, segments: number[]): number {
  let best = maxDistance;
  for (let i = 0; i < segments.length; i += 4) {
    const t = crossing(ox, oy, dx, dy, segments[i], segments[i + 1], segments[i + 2], segments[i + 3]);
    if (t >= 0 && t < best) {
      best = t;
    }
  }
  return best;
}

/** Numbers per sight limiter: x1, y1, x2, y2, limit, sides. */
const LIMITER_STRIDE = 6;
/** Sight entering the side the normal (y1 - y2, x2 - x1) of a limiter points to is limited. */
export const LIMIT_LEFT = 1;
/** Sight entering the other side of a limiter is limited. */
export const LIMIT_RIGHT = 2;

/**
 * Shortens a ray of length {@code best} that crosses a limiter into a limited side: past it, the ray reaches at most
 * the limiter's distance from the origin, and not past the limiter at all when the origin is farther away than that.
 */
function limitRay(ox: number, oy: number, dx: number, dy: number, best: number, limiters: number[]): number {
  for (let i = 0; i + LIMITER_STRIDE <= limiters.length; i += LIMITER_STRIDE) {
    const x1 = limiters[i];
    const y1 = limiters[i + 1];
    const x2 = limiters[i + 2];
    const y2 = limiters[i + 3];
    const entered = dx * (y1 - y2) + dy * (x2 - x1) > 0 ? LIMIT_LEFT : LIMIT_RIGHT;
    if ((limiters[i + 5] & entered) === 0) continue;
    const t = crossing(ox, oy, dx, dy, x1, y1, x2, y2);
    if (t >= 0 && t < best) {
      best = Math.min(best, Math.max(t, limiters[i + 4]));
    }
  }
  return best;
}

/** Extra rays spread across each sight-limiting portal, so the cut-off arc behind a narrow window keeps its shape. */
const LIMITER_SAMPLES = 8;

function pushEndpointAngles(lightX: number, lightY: number, segments: number[], stride: number, angles: number[]): void {
  for (let s = 0; s + stride <= segments.length; s += stride) {
    for (let p = 0; p < 2; p++) {
      const angle = Math.atan2(segments[s + p * 2 + 1] - lightY, segments[s + p * 2] - lightX);
      angles.push(angle - ANGLE_EPSILON, angle, angle + ANGLE_EPSILON);
    }
  }
}

/**
 * Visibility polygon of a point against flat segments [x1,y1,x2,y2,...]. A ray that crosses one of the
 * {@code limiters} [x1,y1,x2,y2,limit,sides,...] into one of its {@code sides} ({@link LIMIT_LEFT}, {@link LIMIT_RIGHT})
 * reaches at most {@code limit} from the point, and stops at the limiter when it lies farther away; open doors and
 * windows into enclosed rooms limit sight this way.
 */
export function computeVisibility(
  lightX: number,
  lightY: number,
  range: number,
  segments: ArrayLike<number>,
  rays: number = SHADOW_RAYS,
  limiters: ArrayLike<number> = [],
): Polygon {
  if (!(range > 0)) {
    return { xs: [], ys: [] };
  }
  const nearby = filterSegments(lightX, lightY, range, segments);
  const nearbyLimiters = filterSegments(lightX, lightY, range, limiters, LIMITER_STRIDE);
  const angles: number[] = [];
  for (let i = 0; i < rays; i++) {
    angles.push(-Math.PI + (2 * Math.PI * i) / rays);
  }
  pushEndpointAngles(lightX, lightY, nearby, 4, angles);
  pushEndpointAngles(lightX, lightY, nearbyLimiters, LIMITER_STRIDE, angles);
  for (let s = 0; s + LIMITER_STRIDE <= nearbyLimiters.length; s += LIMITER_STRIDE) {
    for (let k = 1; k <= LIMITER_SAMPLES; k++) {
      const f = k / (LIMITER_SAMPLES + 1);
      const px = nearbyLimiters[s] + f * (nearbyLimiters[s + 2] - nearbyLimiters[s]);
      const py = nearbyLimiters[s + 1] + f * (nearbyLimiters[s + 3] - nearbyLimiters[s + 1]);
      angles.push(Math.atan2(py - lightY, px - lightX));
    }
  }
  const sorted = Float64Array.from(angles).sort();
  const xs: number[] = [];
  const ys: number[] = [];
  for (const a of sorted) {
    const dx = Math.cos(a);
    const dy = Math.sin(a);
    const t = limitRay(lightX, lightY, dx, dy, castRay(lightX, lightY, dx, dy, range, nearby), nearbyLimiters);
    xs.push(lightX + dx * t);
    ys.push(lightY + dy * t);
  }
  return { xs, ys };
}

export function circlePolygon(x: number, y: number, range: number, rays: number = SHADOW_RAYS): Polygon {
  const xs: number[] = [];
  const ys: number[] = [];
  for (let i = 0; i < rays; i++) {
    const a = (2 * Math.PI * i) / rays;
    xs.push(x + Math.cos(a) * range);
    ys.push(y + Math.sin(a) * range);
  }
  return { xs, ys };
}

/** Walls plus closed doors as one flat segment array. */
export function blockingSegments(walls: ArrayLike<number>, doors: Array<{ x1: number; y1: number; x2: number; y2: number; open: boolean }>): number[] {
  const out: number[] = [];
  for (let i = 0; i + 3 < walls.length; i += 4) {
    out.push(walls[i], walls[i + 1], walls[i + 2], walls[i + 3]);
  }
  for (const d of doors) {
    if (!d.open) {
      out.push(d.x1, d.y1, d.x2, d.y2);
    }
  }
  return out;
}

/**
 * Open doors and windows that limit sight through them into an enclosed room, as flat [x1,y1,x2,y2,limit,sides,...]
 * with the limit in pixels.
 */
export function sightLimiters(
  doors: Array<{ x1: number; y1: number; x2: number; y2: number; open: boolean; sightTiles?: number; sightSides?: number }>,
  pixelsPerCell: number,
): number[] {
  const out: number[] = [];
  for (const d of doors) {
    const sides = (d.sightSides ?? 0) & (LIMIT_LEFT | LIMIT_RIGHT);
    if (d.open && sides !== 0 && typeof d.sightTiles === 'number' && Number.isFinite(d.sightTiles)) {
      out.push(d.x1, d.y1, d.x2, d.y2, Math.max(0, d.sightTiles) * pixelsPerCell, sides);
    }
  }
  return out;
}

export function polygonBounds(p: Polygon): Bounds {
  let minX = Infinity;
  let minY = Infinity;
  let maxX = -Infinity;
  let maxY = -Infinity;
  for (let i = 0; i < p.xs.length; i++) {
    minX = Math.min(minX, p.xs[i]);
    maxX = Math.max(maxX, p.xs[i]);
    minY = Math.min(minY, p.ys[i]);
    maxY = Math.max(maxY, p.ys[i]);
  }
  return { minX, minY, maxX, maxY };
}

export function pointInPolygon(x: number, y: number, p: Polygon): boolean {
  let inside = false;
  const n = p.xs.length;
  for (let i = 0, j = n - 1; i < n; j = i++) {
    const xi = p.xs[i];
    const yi = p.ys[i];
    const xj = p.xs[j];
    const yj = p.ys[j];
    if (yi > y !== yj > y && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) {
      inside = !inside;
    }
  }
  return inside;
}

export interface Grid {
  originX: number;
  originY: number;
  cellSize: number;
  cols: number;
  rows: number;
}

export interface VisionSource {
  x: number;
  y: number;
  /** Line-of-sight polygon (range = how far the token can see at all). */
  sight: Polygon;
}

export interface VisionInput {
  grid: Grid;
  sources: VisionSource[];
  /** Radius within which the token sees without light; null = ambient light, everything in sight is visible. */
  darkVisionRadius: number | null;
  lightPolygons: Polygon[];
}

/** Marks cells (row*cols+col) whose centre is currently visible. */
/** Cells whose centre lies inside any of the polygons. */
export function cellsInPolygons(grid: Grid, polygons: Polygon[]): Uint8Array {
  const out = new Uint8Array(grid.cols * grid.rows);
  for (const p of polygons) fillPolygonCells(grid, p, out);
  return out;
}

/** Scanline fill: sets `out` for every cell whose centre lies inside the polygon (same result as pointInPolygon). */
export function fillPolygonCells(grid: Grid, p: Polygon, out: Uint8Array): void {
  const n = p.xs.length;
  if (n < 3) return;
  const b = polygonBounds(p);
  if (!Number.isFinite(b.minX)) return;
  const r0 = Math.max(0, Math.floor((b.minY - grid.originY) / grid.cellSize - 0.5));
  const r1 = Math.min(grid.rows - 1, Math.ceil((b.maxY - grid.originY) / grid.cellSize - 0.5));
  const crossings: number[] = [];
  for (let r = r0; r <= r1; r++) {
    const y = grid.originY + (r + 0.5) * grid.cellSize;
    crossings.length = 0;
    for (let i = 0, j = n - 1; i < n; j = i++) {
      const yi = p.ys[i];
      const yj = p.ys[j];
      if (yi > y !== yj > y) crossings.push(p.xs[i] + ((y - yi) * (p.xs[j] - p.xs[i])) / (yj - yi));
    }
    crossings.sort((a, c) => a - c);
    for (let k = 0; k + 1 < crossings.length; k += 2) {
      // Centres with crossings[k] <= x < crossings[k + 1].
      const left = Math.max(0, Math.ceil((crossings[k] - grid.originX) / grid.cellSize - 0.5));
      const right = Math.min(grid.cols - 1, Math.ceil((crossings[k + 1] - grid.originX) / grid.cellSize - 0.5) - 1);
      const base = r * grid.cols;
      if (left <= right) out.fill(1, base + left, base + right + 1);
    }
  }
}

export function computeVisibleCells(input: VisionInput): Uint8Array {
  const { grid } = input;
  const visible = new Uint8Array(grid.cols * grid.rows);
  const lightMask = input.darkVisionRadius === null ? null : cellsInPolygons(grid, input.lightPolygons);
  const sightMask = new Uint8Array(grid.cols * grid.rows);
  for (const src of input.sources) {
    sightMask.fill(0);
    fillPolygonCells(grid, src.sight, sightMask);
    const b = polygonBounds(src.sight);
    if (!Number.isFinite(b.minX)) {
      continue;
    }
    const c0 = Math.max(0, Math.floor((b.minX - grid.originX) / grid.cellSize));
    const c1 = Math.min(grid.cols - 1, Math.floor((b.maxX - grid.originX) / grid.cellSize));
    const r0 = Math.max(0, Math.floor((b.minY - grid.originY) / grid.cellSize));
    const r1 = Math.min(grid.rows - 1, Math.floor((b.maxY - grid.originY) / grid.cellSize));
    for (let r = r0; r <= r1; r++) {
      const cy = grid.originY + (r + 0.5) * grid.cellSize;
      for (let c = c0; c <= c1; c++) {
        const idx = r * grid.cols + c;
        if (visible[idx]) {
          continue;
        }
        const cx = grid.originX + (c + 0.5) * grid.cellSize;
        if (!sightMask[idx]) {
          continue;
        }
        if (input.darkVisionRadius === null) {
          visible[idx] = 1;
          continue;
        }
        const dx = cx - src.x;
        const dy = cy - src.y;
        if (dx * dx + dy * dy <= input.darkVisionRadius * input.darkVisionRadius) {
          visible[idx] = 1;
          continue;
        }
        if (lightMask![idx]) {
          visible[idx] = 1;
        }
      }
    }
  }
  return visible;
}

/** Adds visible cells to `explored`; returns the newly explored ones as a flag array or null if none. */
export function mergeExplored(explored: Uint8Array, visible: Uint8Array): Uint8Array | null {
  let fresh: Uint8Array | null = null;
  for (let i = 0; i < visible.length; i++) {
    if (visible[i] && !explored[i]) {
      explored[i] = 1;
      fresh ??= new Uint8Array(visible.length);
      fresh[i] = 1;
    }
  }
  return fresh;
}
