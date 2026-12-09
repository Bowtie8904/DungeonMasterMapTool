import type { GameState } from '../protocol';
import { uiScale } from '../ui-scale';

/** Screen offset (CSS pixels) and zoom of the map: screen = world * scale + offset. */
export interface Camera {
  x: number;
  y: number;
  scale: number;
}

export function canvasBackingScale(devicePixelRatio: number, lowResource = false): number {
  if (lowResource) return 1;
  return Math.max(1, Math.min(2, Number.isFinite(devicePixelRatio) ? devicePixelRatio : 1));
}

/** The map canvas with its camera, its size in CSS pixels and its backing scale. */
export class Viewport {
  cam: Camera = { x: 0, y: 0, scale: 1 };
  /** Device pixels per CSS pixel of the canvas backing store. */
  dpr = 1;
  width = 0;
  height = 0;

  constructor(readonly canvas: HTMLCanvasElement) {}

  /** The page's UI zoom; the map canvas cancels it, so the camera and pointer math stay in the canvas' own pixels. */
  get uiScale(): number {
    return uiScale();
  }

  /**
   * World units per UI pixel, inverted: the divisor for overlays drawn at a constant screen size (labels, handles,
   * selection outlines, badges). It is the camera scale divided by the UI zoom, so those overlays grow with the zoomed
   * UI around the map on a large screen; at a UI zoom of 1 it equals the camera scale.
   */
  get screenScale(): number {
    return this.cam.scale / this.uiScale;
  }

  /** Reads the canvas' CSS size and sizes its backing store to match. */
  resize(lowResource: boolean): void {
    this.dpr = canvasBackingScale(window.devicePixelRatio || 1, lowResource);
    this.width = this.canvas.clientWidth;
    this.height = this.canvas.clientHeight;
    this.canvas.width = Math.max(1, Math.round(this.width * this.dpr));
    this.canvas.height = Math.max(1, Math.round(this.height * this.dpr));
  }

  toWorld(e: { clientX: number; clientY: number }): { x: number; y: number } {
    const r = this.canvas.getBoundingClientRect();
    return { x: (e.clientX - r.left - this.cam.x) / this.cam.scale, y: (e.clientY - r.top - this.cam.y) / this.cam.scale };
  }

  /** World transform; {@code pixelSize} is the size of one target pixel in device pixels (light maps use > 1). */
  world(ctx: CanvasRenderingContext2D, pixelSize = 1): void {
    const k = this.dpr * this.cam.scale / pixelSize;
    ctx.setTransform(k, 0, 0, k, this.dpr * this.cam.x / pixelSize, this.dpr * this.cam.y / pixelSize);
  }

  /** Screen transform in CSS pixels. */
  screen(ctx: CanvasRenderingContext2D): void {
    ctx.setTransform(this.dpr, 0, 0, this.dpr, 0, 0);
  }

  /** Fits all map images into the view, or a 1000-unit square when the map has none. */
  fit(images: GameState['images']): void {
    let minX = Infinity;
    let minY = Infinity;
    let maxX = -Infinity;
    let maxY = -Infinity;
    for (const im of images) {
      minX = Math.min(minX, im.x);
      minY = Math.min(minY, im.y);
      maxX = Math.max(maxX, im.x + im.width);
      maxY = Math.max(maxY, im.y + im.height);
    }
    if (!Number.isFinite(minX)) {
      minX = 0;
      minY = 0;
      maxX = 1000;
      maxY = 1000;
    }
    const w = Math.max(1, maxX - minX);
    const h = Math.max(1, maxY - minY);
    this.cam.scale = Math.min(this.width / w, this.height / h) * 0.95 || 1;
    this.cam.x = (this.width - w * this.cam.scale) / 2 - minX * this.cam.scale;
    this.cam.y = (this.height - h * this.cam.scale) / 2 - minY * this.cam.scale;
  }

  /** Centres the view on a world point, keeping the zoom. */
  centerOn(x: number, y: number): void {
    this.cam.x = this.width / 2 - x * this.cam.scale;
    this.cam.y = this.height / 2 - y * this.cam.scale;
  }

  /** Zooms by a wheel delta around the pointer, keeping the world point under it in place. */
  zoomAt(clientX: number, clientY: number, deltaY: number): void {
    const r = this.canvas.getBoundingClientRect();
    const px = clientX - r.left;
    const py = clientY - r.top;
    const factor = Math.exp(-deltaY * 0.0015);
    const next = Math.max(0.02, Math.min(8, this.cam.scale * factor));
    const k = next / this.cam.scale;
    this.cam.x = px - (px - this.cam.x) * k;
    this.cam.y = py - (py - this.cam.y) * k;
    this.cam.scale = next;
  }

  /** World rectangle currently on screen: [left, top, right, bottom]. */
  visibleWorld(): [number, number, number, number] {
    const x0 = -this.cam.x / this.cam.scale;
    const y0 = -this.cam.y / this.cam.scale;
    return [x0, y0, x0 + this.width / this.cam.scale, y0 + this.height / this.cam.scale];
  }
}
