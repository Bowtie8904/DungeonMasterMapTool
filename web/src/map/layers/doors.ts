import type { FogState } from '../../fogstate';
import type { Door, GameState } from '../../protocol';

/** Whether a door's badge shows: always without fog, otherwise once its footprint is uncovered. */
export function doorVisible(d: Door, s: GameState, fog: FogState, scale: number): boolean {
  if (s.view?.fogEnabled === false || !fog.grid) return true;
  return fog.hasUncoveredCircle((d.x1 + d.x2) / 2, (d.y1 + d.y2) / 2, 12 / scale);
}

/**
 * Screen-sized door/window badge: closed shows a shut panel, open shows an ajar one. Hovered, it grows and its
 * background turns opaque, like a light button.
 */
export function drawDoorBadge(ctx: CanvasRenderingContext2D, scale: number, cx: number, cy: number, color: string,
  window: boolean, open: boolean, hovered = false): void {
  const k = (hovered ? 1.2 : 1) / scale;
  ctx.save();
  ctx.translate(cx, cy);
  ctx.scale(k, k);
  ctx.beginPath();
  ctx.arc(0, 0, 11, 0, Math.PI * 2);
  ctx.fillStyle = hovered ? 'rgb(26,26,31)' : 'rgba(26,26,31,0.88)';
  ctx.fill();
  ctx.lineWidth = 2;
  ctx.strokeStyle = color;
  ctx.stroke();
  ctx.strokeStyle = color;
  ctx.fillStyle = color;
  ctx.lineWidth = 1.6;
  ctx.lineJoin = 'round';
  if (window) {
    ctx.strokeRect(-5, -5, 10, 10);
    ctx.beginPath();
    if (open) {
      ctx.moveTo(-5, -5);
      ctx.lineTo(-8, -2);
      ctx.lineTo(-8, 8);
      ctx.lineTo(-5, 5);
    } else {
      ctx.moveTo(0, -5);
      ctx.lineTo(0, 5);
      ctx.moveTo(-5, 0);
      ctx.lineTo(5, 0);
    }
    ctx.stroke();
  } else if (open) {
    ctx.strokeRect(-5, -6, 10, 12);
    ctx.beginPath();
    ctx.moveTo(-5, -6);
    ctx.lineTo(3, -4);
    ctx.lineTo(3, 8);
    ctx.lineTo(-5, 6);
    ctx.closePath();
    ctx.fill();
  } else {
    ctx.strokeRect(-5, -6, 10, 12);
    ctx.beginPath();
    ctx.arc(2, 1, 1.2, 0, Math.PI * 2);
    ctx.fill();
  }
  ctx.restore();
}
