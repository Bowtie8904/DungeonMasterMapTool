import { base64ToBytes, bitsToFlags } from '../../bitset';
import type { GameState, IndoorData } from '../../protocol';
import { drawWeather, weatherIndoors, weatherKind } from '../../weather';
import type { Viewport } from '../camera';
import { parseCssColor } from '../colors';

interface IndoorZones {
  src: IndoorData;
  /** Everything except the enclosed rooms (even-odd). */
  outside: Path2D;
  /** Lightning exposure images by colour. */
  exposure: Map<string, HTMLCanvasElement>;
}

/** Weather particles and the lightning exposure, both kept out of enclosed rooms unless the storm renders indoors. */
export class WeatherLayer {
  private zoneCache: IndoorZones | null = null;

  constructor(private readonly viewport: Viewport) {}

  /** Draws the particles; leaves {@code ctx} in the screen transform. */
  draw(ctx: CanvasRenderingContext2D, s: GameState, seconds: number, enabled: boolean, maxParticles: number): void {
    const viewport = this.viewport;
    viewport.screen(ctx);
    const kind = weatherKind(s.weather.type);
    ctx.save();
    if (enabled && kind !== 'none' && !weatherIndoors(s.weather)) {
      const zones = s.indoor ? this.indoorZones(s.indoor) : null;
      if (zones) {
        viewport.world(ctx);
        ctx.clip(zones.outside, 'evenodd');
        viewport.screen(ctx);
      }
    }
    if (enabled) drawWeather(ctx, s.weather.type, s.weather.intensity, viewport.width, viewport.height, seconds, maxParticles);
    ctx.restore();
  }

  /**
   * Paints a lightning layer with the given alpha: fully outside and in every room when the storm also renders
   * indoors, otherwise only outdoors and through open exterior doors/windows (the cached daylight footprint).
   */
  fillExposure(c: CanvasRenderingContext2D, s: GameState, alpha: number, color: string, pixelSize = 1): void {
    const ind = s.indoor;
    c.save();
    c.globalAlpha = Math.max(0, Math.min(1, alpha));
    c.fillStyle = color;
    if (!ind || weatherIndoors(s.weather)) {
      c.setTransform(1, 0, 0, 1, 0, 0);
      c.fillRect(0, 0, c.canvas.width, c.canvas.height);
      c.restore();
      return;
    }
    const zones = this.indoorZones(ind);
    c.save();
    this.viewport.world(c, pixelSize);
    c.clip(zones.outside, 'evenodd');
    c.setTransform(1, 0, 0, 1, 0, 0);
    c.fillRect(0, 0, c.canvas.width, c.canvas.height);
    c.restore();
    this.viewport.world(c, pixelSize);
    c.imageSmoothingEnabled = true;
    c.drawImage(this.exposureImage(ind, color), ind.originX, ind.originY, ind.cols * ind.cellSize, ind.rows * ind.cellSize);
    c.restore();
  }

  /** Cached outdoor clip path (everything except enclosed rooms) and per-colour lightning exposure images. */
  private indoorZones(ind: IndoorData): IndoorZones {
    if (this.zoneCache && this.zoneCache.src === ind) return this.zoneCache;
    const inside = bitsToFlags(base64ToBytes(ind.inside), ind.cols * ind.rows);
    const outside = new Path2D();
    outside.rect(-1e7, -1e7, 2e7, 2e7);
    for (let r = 0; r < ind.rows; r++) {
      for (let c = 0; c < ind.cols; ) {
        if (!inside[r * ind.cols + c]) {
          c++;
          continue;
        }
        let end = c;
        while (end < ind.cols && inside[r * ind.cols + end]) end++;
        outside.rect(ind.originX + c * ind.cellSize, ind.originY + r * ind.cellSize, (end - c) * ind.cellSize, ind.cellSize);
        c = end;
      }
    }
    this.zoneCache = { src: ind, outside, exposure: new Map() };
    return this.zoneCache;
  }

  /** Per-cell lightning exposure image: daylight through openings inside rooms, nothing elsewhere. */
  private exposureImage(ind: IndoorData, color: string): HTMLCanvasElement {
    const zones = this.indoorZones(ind);
    const cached = zones.exposure.get(color);
    if (cached) return cached;
    const n = ind.cols * ind.rows;
    const inside = bitsToFlags(base64ToBytes(ind.inside), n);
    const day = ind.daylight ? base64ToBytes(ind.daylight) : null;
    const canvas = document.createElement('canvas');
    canvas.width = ind.cols;
    canvas.height = ind.rows;
    const g = canvas.getContext('2d')!;
    const data = g.createImageData(ind.cols, ind.rows);
    const rgb = parseCssColor(color);
    for (let i = 0; i < n; i++) {
      data.data[i * 4] = rgb[0];
      data.data[i * 4 + 1] = rgb[1];
      data.data[i * 4 + 2] = rgb[2];
      data.data[i * 4 + 3] = inside[i] !== 0 && day ? day[i] ?? 0 : 0;
    }
    g.putImageData(data, 0, 0);
    zones.exposure.set(color, canvas);
    return canvas;
  }
}
