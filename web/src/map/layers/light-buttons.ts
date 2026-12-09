import type { FogState } from '../../fogstate';
import type { GameState, Light } from '../../protocol';
import { attachedLightTokenId } from '../vision';

/** Screen radius (px) of a light button, and of its hit area. */
export const LIGHT_BUTTON_RADIUS = 5;
export const LIGHT_BUTTON_HIT_RADIUS = 9;

/** The lights a player may switch: map lights only, never one carried by a token or its equipment. */
export function switchableLights(s: GameState): Light[] {
  return s.lights.filter(l => attachedLightTokenId(l.id) === null);
}

/** Whether a light's button shows: always without fog, otherwise once its spot is uncovered (like door badges). */
export function lightButtonVisible(l: Light, s: GameState, fog: FogState, scale: number): boolean {
  if (s.view?.fogEnabled === false || !fog.grid) return true;
  return fog.hasUncoveredCircle(l.x, l.y, LIGHT_BUTTON_RADIUS / scale);
}

/** Every light button uses this warm color, whatever the light's own color, so players read them alike. */
export const LIGHT_BUTTON_COLOR = '#FFD9A0';

/**
 * Screen-sized light button, a smaller and see-through version of the DM's light marker: on is a warm dot with a dark
 * rim, off is a dark dot with a warm rim. Hovered, it grows and turns opaque.
 */
export function drawLightButton(ctx: CanvasRenderingContext2D, scale: number, l: Light, hovered: boolean): void {
  const k = 1 / scale;
  const color = LIGHT_BUTTON_COLOR;
  const r = hovered ? 7 : LIGHT_BUTTON_RADIUS;
  ctx.save();
  ctx.translate(l.x, l.y);
  ctx.scale(k, k);
  ctx.beginPath();
  ctx.arc(0, 0, r, 0, Math.PI * 2);
  ctx.globalAlpha = hovered ? 1 : 0.75;
  ctx.fillStyle = l.on ? color : '#26262b';
  ctx.fill();
  ctx.globalAlpha = hovered ? 0.9 : l.on ? 0.7 : 0.6;
  ctx.lineWidth = hovered ? 1.5 : 1.2;
  ctx.strokeStyle = l.on ? '#000000' : color;
  ctx.stroke();
  ctx.restore();
}
