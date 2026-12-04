import type { GameState } from '../../protocol';
import { chooseLevel, PyramidInfo, tileUrl, visibleTiles } from '../../pyramid';
import type { Viewport } from '../camera';
import { drawable, ImageCache } from '../image-cache';

/** The map's background images, cached at screen resolution while the camera and the images stay the same. */
export class MapImageLayer {
  private cache: HTMLCanvasElement | null = null;
  private cacheImages: GameState['images'] | null = null;
  private cacheKey = '';

  constructor(private readonly viewport: Viewport, private readonly images: ImageCache) {}

  /** Forces the next draw to render the images again (an image finished loading). */
  invalidate(): void {
    this.cacheImages = null;
  }

  resize(width: number, height: number): void {
    if (this.cache) {
      this.cache.width = width;
      this.cache.height = height;
    }
    this.cacheImages = null;
    this.cacheKey = '';
  }

  destroy(): void {
    if (this.cache) this.cache.width = this.cache.height = 1;
    this.cache = null;
    this.cacheImages = null;
  }

  /** Draws the images and leaves {@code ctx} in the world transform. */
  draw(ctx: CanvasRenderingContext2D, s: GameState): void {
    const viewport = this.viewport;
    if (s.images.length === 0) {
      viewport.world(ctx);
      return;
    }
    const width = viewport.canvas.width;
    const height = viewport.canvas.height;
    if (width > 3840 || height > 2160) {
      this.render(ctx, s);
      return;
    }
    const cam = viewport.cam;
    const key = `${width}|${height}|${cam.x}|${cam.y}|${cam.scale}|${viewport.dpr}`;
    if (!this.cache) this.cache = document.createElement('canvas');
    const cache = this.cache;
    if (cache.width !== width) cache.width = width;
    if (cache.height !== height) cache.height = height;
    if (this.cacheImages !== s.images || this.cacheKey !== key) {
      const cacheCtx = cache.getContext('2d');
      if (!cacheCtx) {
        this.render(ctx, s);
        return;
      }
      cacheCtx.setTransform(1, 0, 0, 1, 0, 0);
      cacheCtx.clearRect(0, 0, width, height);
      this.render(cacheCtx, s);
      this.cacheImages = s.images;
      this.cacheKey = key;
    }
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.drawImage(cache, 0, 0);
    viewport.world(ctx);
  }

  private render(ctx: CanvasRenderingContext2D, s: GameState): void {
    this.viewport.world(ctx);
    const layers = [...s.images].sort((a, b) => a.zIndex - b.zIndex);
    for (const im of layers) {
      ctx.save();
      ctx.translate(im.x + im.width / 2, im.y + im.height / 2);
      ctx.rotate(((im.rotationDeg || 0) * Math.PI) / 180);
      const sideways = Math.round((im.rotationDeg || 0) / 90) % 2 !== 0;
      const dw = sideways ? im.height : im.width;
      const dh = sideways ? im.width : im.height;
      ctx.imageSmoothingEnabled = true;
      ctx.imageSmoothingQuality = 'high';
      if (im.pyramid) {
        this.drawPyramid(ctx, im.pyramid, im.url, dw, dh);
      } else {
        const img = this.images.image(im.url);
        if (drawable(img)) ctx.drawImage(img, -dw / 2, -dh / 2, dw, dh);
      }
      ctx.restore();
    }
  }

  /** Draws the overview, then the full-detail tiles of the level matching the current zoom over it. */
  private drawPyramid(ctx: CanvasRenderingContext2D, p: PyramidInfo, fallbackUrl: string, dw: number, dh: number): void {
    const base = this.images.image(tileUrl(p, p.levels, 0, 0));
    if (drawable(base)) {
      ctx.drawImage(base, -dw / 2, -dh / 2, dw, dh);
    } else {
      const fallback = this.images.cached(fallbackUrl);
      if (drawable(fallback)) ctx.drawImage(fallback, -dw / 2, -dh / 2, dw, dh);
    }
    const m = ctx.getTransform();
    const sx = dw / p.width;
    const sy = dh / p.height;
    const level = chooseLevel(p, Math.hypot(m.a, m.b) * sx);
    if (level >= p.levels) return;
    const inv = m.inverse();
    const { width, height } = this.viewport.canvas;
    let x0 = Infinity;
    let y0 = Infinity;
    let x1 = -Infinity;
    let y1 = -Infinity;
    for (const [cx, cy] of [[0, 0], [width, 0], [0, height], [width, height]]) {
      const pt = inv.transformPoint(new DOMPoint(cx, cy));
      const ix = (pt.x + dw / 2) / sx;
      const iy = (pt.y + dh / 2) / sy;
      x0 = Math.min(x0, ix);
      y0 = Math.min(y0, iy);
      x1 = Math.max(x1, ix);
      y1 = Math.max(y1, iy);
    }
    for (const t of visibleTiles(p, level, x0, y0, x1, y1)) {
      const img = this.images.tile(tileUrl(p, level, t.tx, t.ty));
      if (drawable(img)) {
        ctx.drawImage(img, -dw / 2 + t.x * sx, -dh / 2 + t.y * sy, t.w * sx, t.h * sy);
      }
    }
  }
}
