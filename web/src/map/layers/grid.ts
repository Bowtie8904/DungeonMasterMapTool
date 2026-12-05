import type { Viewport } from '../camera';

/** Grid lines over the visible part of the map; hidden when cells are smaller than 8 screen pixels. */
export function drawGrid(ctx: CanvasRenderingContext2D, viewport: Viewport, ppc: number, opacity: number): void {
  const scale = viewport.cam.scale;
  if (ppc * scale < 8) return;
  const [x0, y0, x1, y1] = viewport.visibleWorld();
  ctx.strokeStyle = `rgba(255,255,255,${opacity})`;
  ctx.lineWidth = 1 / scale;
  ctx.beginPath();
  for (let x = Math.floor(x0 / ppc) * ppc; x <= x1; x += ppc) {
    ctx.moveTo(x, y0);
    ctx.lineTo(x, y1);
  }
  for (let y = Math.floor(y0 / ppc) * ppc; y <= y1; y += ppc) {
    ctx.moveTo(x0, y);
    ctx.lineTo(x1, y);
  }
  ctx.stroke();
}
