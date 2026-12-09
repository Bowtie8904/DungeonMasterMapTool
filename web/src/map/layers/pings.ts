import type { GameState } from '../../protocol';
import type { Viewport } from '../camera';
import { withAlpha } from '../colors';

/** Expanding ping rings at screen size (grown by the UI zoom); returns whether any ping is still running. */
export function drawPings(ctx: CanvasRenderingContext2D, s: GameState, viewport: Viewport, now: number): boolean {
  const cfg = s.view?.ping;
  let active = false;
  if (!cfg) return active;
  const cam = viewport.cam;
  const ui = viewport.uiScale;
  for (const p of s.pings ?? []) {
    const progress = (now - p.startMs) / p.durationMs;
    if (progress < 0 || progress >= 1) continue;
    active = true;
    const x = cam.x + p.x * cam.scale;
    const y = cam.y + p.y * cam.scale;
    const radius = (cfg.startRadius + cfg.grow * progress) * ui;
    ctx.save();
    viewport.screen(ctx);
    ctx.strokeStyle = withAlpha(cfg.color, 1 - progress);
    ctx.lineWidth = 3 * ui;
    ctx.beginPath();
    ctx.arc(x, y, radius, 0, Math.PI * 2);
    ctx.stroke();
    ctx.fillStyle = withAlpha(cfg.color, (1 - progress) * 0.7);
    ctx.beginPath();
    ctx.arc(x, y, 6 * ui, 0, Math.PI * 2);
    ctx.fill();
    ctx.restore();
  }
  return active;
}
