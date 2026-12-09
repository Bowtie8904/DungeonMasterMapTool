import { conditionIconId, conditionIconUrl } from '../../conditions';
import type { FogState } from '../../fogstate';
import type { GameState, Token } from '../../protocol';
import { drawTokenResources, type TokenResources } from '../../token-resources';
import { shade } from '../colors';
import { drawable, ImageCache } from '../image-cache';

/** A token rotation in progress: the angle it is drawn at until the drag ends. */
export interface RotationPreview {
  tokenId: string;
  angle: number;
}

export interface TokenLayerInput {
  images: ImageCache;
  fog: FogState;
  /** Whether fog hides tokens of other players outside the revealed area. */
  fogOn: boolean;
  /** Interpolated draw positions by token id. */
  shown: Map<string, { x: number; y: number }>;
  rotation: RotationPreview | null;
  /** The viewport's screen scale (camera scale over UI zoom), for the badges and the HUD drawn at screen size. */
  scale: number;
  isMine(t: Token): boolean;
}

/** How opaque a Hidden token the player controls is drawn. */
const HIDDEN_ALPHA = 0.45;

/** Whether the token has the Hidden condition (from an effect or set by the DM). */
export function isHidden(t: Token): boolean {
  return !!t.conditions?.some(condition => condition.type === 'hidden');
}

/**
 * Tokens with their image or placeholder figure, border, defeated cross and condition badges. A Hidden token is left out unless
 * the player controls it, and then drawn faded; the DM's own views always show it.
 */
export function drawTokens(ctx: CanvasRenderingContext2D, s: GameState, ppc: number, view: TokenLayerInput): void {
  for (const t of s.tokens) {
    const mine = view.isMine(t);
    const hidden = isHidden(t);
    if (!mine && hidden) continue;
    if (!mine && view.fogOn && !view.fog.isVisibleOrRevealed(t.x, t.y)) continue;
    const pos = view.shown.get(t.id) ?? t;
    const diameter = t.sizeTiles * ppc;
    const rotation = view.rotation?.tokenId === t.id ? view.rotation.angle : t.rotationDeg ?? 0;
    ctx.save();
    if (hidden) ctx.globalAlpha = HIDDEN_ALPHA;
    drawTokenBody(ctx, t, pos, diameter, rotation, view.images);
    if (t.defeated) drawDefeated(ctx, pos, diameter);
    drawConditionBadges(ctx, t, pos, diameter / 2, 18 / view.scale, view.images);
    ctx.restore();
  }
}

function drawTokenBody(ctx: CanvasRenderingContext2D, t: Token, pos: { x: number; y: number }, diameter: number,
  rotation: number, images: ImageCache): void {
  const r = diameter / 2;
  const color = t.color ?? '#5599CC';
  const square = t.shape === 'square';
  const border = t.border !== false;
  ctx.save();
  ctx.translate(pos.x, pos.y);
  ctx.rotate(rotation * Math.PI / 180);
  ctx.beginPath();
  if (square) ctx.rect(-r, -r, diameter, diameter);
  else ctx.arc(0, 0, r, 0, Math.PI * 2);
  ctx.save();
  ctx.clip();
  if (border) {
    ctx.fillStyle = shade(color, 0.49);
    ctx.fillRect(-r, -r, diameter, diameter);
  }
  const img = t.image ? images.image(t.image) : null;
  if (drawable(img)) {
    // The token image is already the stored crop; the desktop draws it whole into the token box.
    ctx.drawImage(img, -r, -r, diameter, diameter);
  } else if (!t.image) {
    ctx.fillStyle = shade(color, 1 / 0.7);
    ctx.beginPath();
    ctx.ellipse(0, -diameter * 0.16, diameter * 0.14, diameter * 0.14, 0, 0, Math.PI * 2);
    ctx.fill();
    ctx.beginPath();
    ctx.ellipse(0, diameter * 0.305, diameter * 0.31, diameter * 0.275, 0, 0, Math.PI * 2);
    ctx.fill();
  }
  ctx.restore();
  if (border) {
    ctx.lineWidth = Math.max(2, diameter * 0.055);
    ctx.strokeStyle = color;
    if (square) ctx.strokeRect(-r + 1, -r + 1, diameter - 2, diameter - 2);
    else {
      ctx.beginPath();
      ctx.arc(0, 0, r - 1, 0, Math.PI * 2);
      ctx.stroke();
    }
  }
  ctx.restore();
}

function drawDefeated(ctx: CanvasRenderingContext2D, pos: { x: number; y: number }, diameter: number): void {
  const half = diameter * 0.4;
  ctx.save();
  ctx.translate(pos.x, pos.y);
  ctx.lineCap = 'round';
  for (const [width, style] of [[Math.max(3, diameter * 0.12), 'rgba(0,0,0,0.75)'], [Math.max(2, diameter * 0.07), '#e53935']] as const) {
    ctx.lineWidth = width;
    ctx.strokeStyle = style;
    ctx.beginPath();
    ctx.moveTo(-half, -half);
    ctx.lineTo(half, half);
    ctx.moveTo(-half, half);
    ctx.lineTo(half, -half);
    ctx.stroke();
  }
  ctx.restore();
}

function drawConditionBadges(ctx: CanvasRenderingContext2D, t: Token, pos: { x: number; y: number }, r: number,
  badge: number, images: ImageCache): void {
  const conditions = t.conditions ?? [];
  conditions.slice(0, 5).forEach((condition, index) => {
    const x = pos.x + r - badge / 2;
    const y = pos.y - r + badge / 2 + index * badge * 0.9;
    const image = images.image(conditionIconUrl(conditionIconId(condition.type, condition.iconId)));
    if (drawable(image)) {
      ctx.drawImage(image, x - badge / 2, y - badge / 2, badge, badge);
    }
  });
}

/** Dashed outline of a selected token, with the rotation handle above it when {@code handle} is set. */
export function drawTokenSelection(ctx: CanvasRenderingContext2D, t: Token, ppc: number, handle: boolean,
  scale: number, rotation: RotationPreview | null): void {
  const r = t.sizeTiles * ppc / 2;
  const angle = rotation?.tokenId === t.id ? rotation.angle : t.rotationDeg ?? 0;
  ctx.save();
  ctx.translate(t.x, t.y); ctx.rotate(angle * Math.PI / 180);
  ctx.strokeStyle = '#eeeeee'; ctx.lineWidth = 1.5 / scale;
  ctx.setLineDash([5 / scale, 4 / scale]);
  ctx.strokeRect(-r, -r, r * 2, r * 2); ctx.setLineDash([]);
  if (handle) {
    const y = -r - 24 / scale;
    ctx.beginPath(); ctx.moveTo(0, -r); ctx.lineTo(0, y); ctx.stroke();
    ctx.beginPath(); ctx.arc(0, y, 5 / scale, 0, Math.PI * 2);
    ctx.fillStyle = '#eeeeee'; ctx.fill(); ctx.stroke();
  }
  ctx.restore();
}

/** The resource HUD (HP, Stress, Armor, Hope) under the player's own tokens, drawn at screen size. */
export function drawOwnTokenResources(ctx: CanvasRenderingContext2D, s: GameState, resources: Map<string, TokenResources>,
  view: Pick<TokenLayerInput, 'shown' | 'scale' | 'isMine'>): void {
  for (const t of s.tokens) {
    const values = t.actorId ? resources.get(t.actorId) : undefined;
    if (!values || !view.isMine(t)) continue;
    const pos = view.shown.get(t.id) ?? t;
    ctx.save();
    ctx.translate(pos.x, pos.y);
    ctx.scale(1 / view.scale, 1 / view.scale);
    drawTokenResources(ctx, values, t.sizeTiles * s.grid.pixelsPerCell * view.scale);
    ctx.restore();
  }
}
