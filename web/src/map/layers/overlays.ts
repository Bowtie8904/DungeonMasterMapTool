import type { GameState, Overlay } from '../../protocol';
import type { Viewport } from '../camera';
import { withAlpha } from '../colors';
import { drawable, ImageCache } from '../image-cache';

interface SoftMask {
  key: string;
  canvas: HTMLCanvasElement;
  ox: number;
  oy: number;
  cell: number;
}

export interface OverlaySettings {
  /** Whether textured effects scroll and pulse. */
  animatedTextures(): boolean;
  serverNow(): number;
}

/** Traces the outline of a drawing; returns false for a shape without points. */
export function shapePath(c: CanvasRenderingContext2D, o: Overlay, scale: number): boolean {
  c.beginPath();
  if (o.type === 'circle') {
    c.arc(o.x, o.y, o.radius, 0, Math.PI * 2);
    return true;
  }
  if (o.type === 'rect') {
    c.rect(o.x, o.y, o.width, o.height);
    return true;
  }
  if (o.points.length < 2) return false;
  if (o.points.length === 2) {
    c.arc(o.points[0], o.points[1], Math.max(0.5 / scale, o.strokeWidth / 2), 0, Math.PI * 2);
    return true;
  }
  c.moveTo(o.points[0], o.points[1]);
  for (let i = 2; i + 1 < o.points.length; i += 2) c.lineTo(o.points[i], o.points[i + 1]);
  return true;
}

/** Fills closed shapes and strokes brush/line shapes with the current fill/stroke style. */
export function paintShape(c: CanvasRenderingContext2D, o: Overlay, scale: number): void {
  if (!shapePath(c, o, scale)) return;
  if (o.type === 'circle' || o.type === 'rect' || o.points.length === 2) {
    c.fill();
  } else {
    c.lineJoin = 'round';
    c.lineCap = 'round';
    c.lineWidth = Math.max(1 / scale, o.strokeWidth);
    c.stroke();
  }
}

/** Drawings and effects: flat shapes, textured layers, soft-edged textures and brush borders. */
export class OverlayLayer {
  private readonly fx: HTMLCanvasElement = document.createElement('canvas');
  private readonly brushMask = document.createElement('canvas');
  private readonly brushBorder = document.createElement('canvas');
  private brushBorderKey = '';
  private readonly maskCache = new Map<string, SoftMask>();

  constructor(private readonly viewport: Viewport, private readonly images: ImageCache,
    private readonly settings: OverlaySettings) {}

  resize(width: number, height: number): void {
    this.fx.width = width;
    this.fx.height = height;
  }

  clear(): void {
    this.maskCache.clear();
  }

  /** Effects on the floor: under the tokens and the ambient multiply, so lights and darkness act on them. */
  drawFloor(ctx: CanvasRenderingContext2D, s: GameState): void {
    for (const o of s.overlays ?? []) {
      if (o.above === false && !o.emits) this.draw(ctx, o, s.grid.pixelsPerCell);
    }
    for (const o of s.overlays ?? []) {
      if (o.above === false && o.emits) this.draw(ctx, o, s.grid.pixelsPerCell);
    }
  }

  /** Effects above the tokens, either the emitting or the non-emitting ones. */
  drawAbove(ctx: CanvasRenderingContext2D, s: GameState, emitting: boolean): void {
    for (const o of s.overlays ?? []) {
      if (o.above !== false && !!o.emits === emitting) this.draw(ctx, o, s.grid.pixelsPerCell);
    }
  }

  draw(ctx: CanvasRenderingContext2D, o: Overlay, ppc: number): void {
    if (o.tile && o.layers && o.layers.length > 0) this.drawTextured(ctx, o, ppc);
    else this.drawFlat(ctx, o);
  }

  private drawTextured(ctx: CanvasRenderingContext2D, o: Overlay, ppc: number): void {
    const scale = this.viewport.cam.scale;
    const alpha = Math.max(0.05, Math.min(1, o.alpha));
    if (o.soft) {
      this.paintSoft(ctx, o, ppc);
    } else {
      ctx.save();
      this.paintLayers(ctx, o, ppc);
      ctx.restore();
    }
    if (o.border && (o.type === 'circle' || o.type === 'rect')) {
      ctx.save();
      ctx.strokeStyle = withAlpha(o.color, Math.min(1, alpha + 0.35));
      ctx.lineWidth = 2 / scale;
      shapePath(ctx, o, scale);
      ctx.stroke();
      ctx.restore();
    }
    if (o.border && o.type === 'brush') this.drawBrushBorder(ctx, o);
  }

  private drawFlat(ctx: CanvasRenderingContext2D, o: Overlay): void {
    const scale = this.viewport.cam.scale;
    const alpha = Math.max(0.05, Math.min(1, o.alpha));
    const textured = o.texture && o.texture !== 'none';
    ctx.save();
    ctx.fillStyle = withAlpha(o.color, alpha);
    ctx.strokeStyle = withAlpha(o.color, Math.min(1, alpha + 0.35));
    ctx.lineJoin = 'round';
    ctx.lineCap = 'round';
    if (o.type === 'circle') {
      ctx.beginPath();
      ctx.arc(o.x, o.y, o.radius, 0, Math.PI * 2);
      ctx.fill();
      if (!textured || o.border) {
        ctx.lineWidth = 2 / scale;
        ctx.stroke();
      }
    } else if (o.type === 'rect') {
      ctx.fillRect(o.x, o.y, o.width, o.height);
      if (!textured || o.border) {
        ctx.lineWidth = 2 / scale;
        ctx.strokeRect(o.x, o.y, o.width, o.height);
      }
    } else if (o.points.length === 2) {
      ctx.beginPath();
      ctx.arc(o.points[0], o.points[1], Math.max(0.5 / scale, o.strokeWidth / 2), 0, Math.PI * 2);
      ctx.fillStyle = withAlpha(o.color, alpha);
      ctx.fill();
    } else if (o.points.length >= 2) {
      ctx.beginPath();
      ctx.moveTo(o.points[0], o.points[1]);
      for (let i = 2; i + 1 < o.points.length; i += 2) ctx.lineTo(o.points[i], o.points[i + 1]);
      ctx.lineWidth = Math.max(1 / scale, o.strokeWidth);
      ctx.strokeStyle = withAlpha(o.color, alpha);
      ctx.stroke();
    }
    ctx.restore();
    if (o.border && o.type === 'brush') this.drawBrushBorder(ctx, o);
  }

  /** The scrolling, pulsing texture layers of a shape (the real generated tile from the host). */
  private paintLayers(c: CanvasRenderingContext2D, o: Overlay, ppc: number): void {
    const img = this.images.image(o.tile!);
    if (!drawable(img)) return;
    const seconds = this.settings.animatedTextures() ? this.settings.serverNow() / 1000 : 0;
    const base = Math.max(0.05, Math.min(1, o.alpha));
    const tileWorld = ppc * (o.tileCells || 4);
    for (const [vx, vy, scale, layerAlpha, pulse, pulseHz] of o.layers!) {
      const size = tileWorld * scale;
      const pattern = c.createPattern(img, 'repeat');
      if (!pattern) continue;
      const fract = (v: number): number => v - Math.floor(v);
      pattern.setTransform(
        new DOMMatrix().translate(fract(seconds * vx) * size, fract(seconds * vy) * size).scale(size / img.naturalWidth),
      );
      const wave = pulse > 0 ? 1 - pulse * (0.5 - 0.5 * Math.cos(2 * Math.PI * pulseHz * seconds)) : 1;
      c.globalAlpha = base * layerAlpha * wave;
      c.fillStyle = pattern;
      c.strokeStyle = pattern;
      paintShape(c, o, this.viewport.cam.scale);
    }
    c.globalAlpha = 1;
  }

  /** Same soft-edge alpha mask as the desktop SoftEffectRenderer: smoothstep of the depth inside the shape. */
  private softMask(o: Overlay, featherWorld: number, passes: number): SoftMask | null {
    const key = [o.type, o.x, o.y, o.width, o.height, o.radius, o.strokeWidth, featherWorld, passes, o.points.join(',')].join('|');
    const hit = this.maskCache.get(o.id);
    if (hit && hit.key === key) return hit;
    this.maskCache.delete(o.id);
    const raster = shapeDepth(o, featherWorld);
    if (!raster) return null;
    const { depth, w, h, ox, oy, cell } = raster;
    const canvas = document.createElement('canvas');
    canvas.width = w;
    canvas.height = h;
    const cctx = canvas.getContext('2d')!;
    const img = cctx.createImageData(w, h);
    const first = 1 / Math.max(1, passes);
    for (let i = 0; i < w * h; i++) {
      const d = depth[i];
      if (!(d >= 0)) continue;
      const t = featherWorld > 0 ? Math.min(1, d / featherWorld + first) : 1;
      img.data[i * 4 + 3] = Math.round(255 * t * t * (3 - 2 * t));
    }
    cctx.putImageData(img, 0, 0);
    const entry = { key, canvas, ox, oy, cell };
    this.maskCache.set(o.id, entry);
    return entry;
  }

  /** Soft textures (fire, smoke...) fade out towards the shape edge instead of ending in a hard cut. */
  private paintSoft(ctx: CanvasRenderingContext2D, o: Overlay, ppc: number): void {
    const dim = o.type === 'circle' ? o.radius : o.type === 'rect' ? Math.min(o.width, o.height) : o.strokeWidth;
    const featherWorld = Math.min((o.featherCells ?? 1) * ppc, 0.4 * dim);
    const mask = this.softMask(o, featherWorld, o.featherPasses ?? 8);
    if (!mask) return;
    const fx = this.fx.getContext('2d')!;
    fx.setTransform(1, 0, 0, 1, 0, 0);
    fx.globalCompositeOperation = 'source-over';
    fx.globalAlpha = 1;
    fx.filter = 'none';
    fx.clearRect(0, 0, this.fx.width, this.fx.height);
    this.viewport.world(fx);
    this.paintLayers(fx, o, ppc);
    fx.globalCompositeOperation = 'destination-in';
    fx.imageSmoothingEnabled = true;
    fx.drawImage(mask.canvas, mask.ox, mask.oy, mask.canvas.width * mask.cell, mask.canvas.height * mask.cell);
    fx.globalCompositeOperation = 'source-over';
    ctx.save();
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.drawImage(this.fx, 0, 0);
    ctx.restore();
  }

  /** The outer edge of a brush stroke's union, so crossing strokes show no inner edges. */
  private drawBrushBorder(ctx: CanvasRenderingContext2D, o: Overlay): void {
    if (o.points.length < 2) return;
    const { canvas, cam, dpr } = this.viewport;
    const pad = Math.ceil(4 * dpr);
    const key = JSON.stringify([o.points, o.strokeWidth, o.color, o.alpha, cam, dpr, canvas.width, canvas.height]);
    if (key !== this.brushBorderKey) {
      for (const c of [this.brushMask, this.brushBorder]) {
        c.width = canvas.width + pad * 2; c.height = canvas.height + pad * 2;
      }
      const mask = this.brushMask.getContext('2d')!;
      this.viewport.world(mask);
      mask.translate(pad / (dpr * cam.scale), pad / (dpr * cam.scale));
      mask.fillStyle = mask.strokeStyle = '#fff';
      paintShape(mask, o, cam.scale);
      const edge = this.brushBorder.getContext('2d')!;
      edge.drawImage(this.brushMask, 0, 0);
      // Erode the union, then subtract it from the original mask: crossings have no internal edges.
      edge.globalCompositeOperation = 'destination-in';
      const inset = 3 * dpr;
      for (const [dx, dy] of [[1, 0], [-1, 0], [0, 1], [0, -1], [Math.SQRT1_2, Math.SQRT1_2],
        [-Math.SQRT1_2, Math.SQRT1_2], [Math.SQRT1_2, -Math.SQRT1_2], [-Math.SQRT1_2, -Math.SQRT1_2]]) {
        edge.drawImage(this.brushMask, dx * inset, dy * inset);
      }
      edge.globalCompositeOperation = 'source-out';
      edge.drawImage(this.brushMask, 0, 0);
      edge.globalCompositeOperation = 'source-in';
      edge.fillStyle = withAlpha(o.color, Math.min(1, Math.max(0.05, o.alpha) + 0.35));
      edge.fillRect(0, 0, this.brushBorder.width, this.brushBorder.height);
      edge.globalCompositeOperation = 'source-over';
      this.brushBorderKey = key;
    }
    ctx.save();
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.drawImage(this.brushBorder, -pad, -pad);
    ctx.restore();
  }
}

interface DepthRaster {
  depth: Float32Array;
  w: number;
  h: number;
  ox: number;
  oy: number;
  cell: number;
}

/** World bounds of a shape plus half its stroke width (0 for circles and rectangles), or null without points. */
function shapeBounds(o: Overlay): { minX: number; minY: number; maxX: number; maxY: number; half: number } | null {
  if (o.type === 'circle') {
    return { minX: o.x - o.radius, maxX: o.x + o.radius, minY: o.y - o.radius, maxY: o.y + o.radius, half: 0 };
  }
  if (o.type === 'rect') return { minX: o.x, minY: o.y, maxX: o.x + o.width, maxY: o.y + o.height, half: 0 };
  const pts = o.points;
  if (pts.length < 2) return null;
  const half = o.strokeWidth / 2;
  let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
  for (let i = 0; i + 1 < pts.length; i += 2) {
    minX = Math.min(minX, pts[i]); maxX = Math.max(maxX, pts[i]);
    minY = Math.min(minY, pts[i + 1]); maxY = Math.max(maxY, pts[i + 1]);
  }
  return { minX: minX - half, minY: minY - half, maxX: maxX + half, maxY: maxY + half, half };
}

/** Signed depth inside the shape on a coarse grid around it (negative or -Infinity outside). */
function shapeDepth(o: Overlay, featherWorld: number): DepthRaster | null {
  const bounds = shapeBounds(o);
  if (!bounds) return null;
  const { minX, minY, maxX, maxY, half } = bounds;
  const spanX = maxX - minX;
  const spanY = maxY - minY;
  if (!(spanX > 0) || !(spanY > 0)) return null;
  let cell = featherWorld > 0 ? featherWorld / 4 : Math.max(spanX, spanY) / 256;
  cell = Math.max(cell, Math.sqrt((spanX * spanY) / 250_000));
  const ox = minX - cell;
  const oy = minY - cell;
  const w = Math.ceil(spanX / cell) + 2;
  const h = Math.ceil(spanY / cell) + 2;
  const depth = new Float32Array(w * h).fill(-Infinity);
  const raster = { depth, w, h, ox, oy, cell };
  if (o.type === 'circle') {
    for (let y = 0; y < h; y++) {
      const dy = oy + (y + 0.5) * cell - o.y;
      for (let x = 0; x < w; x++) {
        const dx = ox + (x + 0.5) * cell - o.x;
        depth[y * w + x] = o.radius - Math.hypot(dx, dy);
      }
    }
  } else if (o.type === 'rect') {
    for (let y = 0; y < h; y++) {
      const wy = oy + (y + 0.5) * cell;
      const dy = Math.min(wy - minY, maxY - wy);
      for (let x = 0; x < w; x++) {
        const wx = ox + (x + 0.5) * cell;
        depth[y * w + x] = Math.min(dy, wx - minX, maxX - wx);
      }
    }
  } else {
    strokeDepth(o.points, half, raster);
  }
  return raster;
}

/** Depth inside a polyline of the given half width: the deepest value over all of its segments. */
function strokeDepth(pts: number[], half: number, raster: DepthRaster): void {
  const { depth, w, h, ox, oy, cell } = raster;
  const n = pts.length / 2;
  for (let s = 0; s < Math.max(1, n - 1); s++) {
    const ax = pts[2 * s], ay = pts[2 * s + 1];
    const bx = n > 1 ? pts[2 * s + 2] : ax;
    const by = n > 1 ? pts[2 * s + 3] : ay;
    const cx0 = Math.max(0, Math.floor((Math.min(ax, bx) - half - ox) / cell));
    const cx1 = Math.min(w - 1, Math.ceil((Math.max(ax, bx) + half - ox) / cell));
    const cy0 = Math.max(0, Math.floor((Math.min(ay, by) - half - oy) / cell));
    const cy1 = Math.min(h - 1, Math.ceil((Math.max(ay, by) + half - oy) / cell));
    const dx = bx - ax, dy = by - ay;
    const len2 = dx * dx + dy * dy;
    for (let y = cy0; y <= cy1; y++) {
      const py = oy + (y + 0.5) * cell;
      for (let x = cx0; x <= cx1; x++) {
        const px = ox + (x + 0.5) * cell;
        const t = len2 === 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / len2));
        const d = half - Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
        if (d > depth[y * w + x]) depth[y * w + x] = d;
      }
    }
  }
}
