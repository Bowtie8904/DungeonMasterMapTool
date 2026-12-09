import type { GameState, Measurement, Token } from '../../protocol';
import { DrawingStyle, DrawMode, drawingBounds, MapTool, measurementLabel, measurementPath, ownsDrawing, translateDrawing } from '../../tools';
import type { Viewport } from '../camera';
import type { MapInput } from '../input';
import type { OverlayLayer } from './overlays';
import { drawTokenSelection } from './tokens';

/** The view settings the tool annotations read. */
export interface AnnotationView {
  readonly playerId: string;
  readonly campaignId: string;
  readonly tool: MapTool;
  readonly drawMode: DrawMode;
  readonly style: DrawingStyle;
  readonly measurements: Measurement[];
  readonly paused: boolean;
  readonly showMoveLine: boolean;
  readonly measurementColor: string;
  isMine(t: Token): boolean;
}

export interface AnnotationParts {
  viewport: Viewport;
  input: MapInput;
  overlays: OverlayLayer;
  /** Draws the own-token resource HUD, in world space. */
  drawResources(ctx: CanvasRenderingContext2D): void;
}

/**
 * Everything the player's tools add on top of the map: the drawing in progress, selection outlines, the box
 * selection, a group move preview, the brush cursor, the move ruler and the measurements.
 */
export function drawToolAnnotations(ctx: CanvasRenderingContext2D, s: GameState, view: AnnotationView, parts: AnnotationParts): void {
  const { input, overlays } = parts;
  // The annotations keep a constant size on screen, growing with the UI zoom like the panels around the map.
  const scale = parts.viewport.screenScale;
  const ppc = s.grid.pixelsPerCell;
  ctx.save();
  parts.viewport.world(ctx);
  if (input.gesture?.shape) overlays.draw(ctx, input.gesture.shape, ppc);
  drawSelection(ctx, s, view, input, scale);
  parts.drawResources(ctx);
  if (input.marquee) {
    const { start, end } = input.marquee;
    ctx.fillStyle = '#80d8ff18'; ctx.fillRect(start.x, start.y, end.x - start.x, end.y - start.y);
    ctx.strokeRect(start.x, start.y, end.x - start.x, end.y - start.y);
  }
  if (input.group) {
    const g = input.group, dx = g.end.x - g.start.x, dy = g.end.y - g.start.y;
    for (const o of g.shapes) overlays.draw(ctx, translateDrawing(o, dx, dy), ppc);
    for (const t of g.tokens) {
      drawTokenSelection(ctx, { ...t, ...input.movementPosition(t, t.x + dx, t.y + dy) }, ppc, false, scale, input.rotation);
    }
    for (const m of g.measures) {
      measurementPath(ctx, { ...m, x1: m.x1 + dx, y1: m.y1 + dy, x2: m.x2 + dx, y2: m.y2 + dy }); ctx.stroke();
    }
  }
  const hover = input.hover;
  if (hover && view.tool === 'draw' && !view.paused && (view.drawMode === 'brush' || view.drawMode === 'pen')) {
    const radius = (view.drawMode === 'pen' ? s.penWidthCells ?? 0.06 : view.style.size) * ppc / 2;
    ctx.beginPath(); ctx.arc(hover.x, hover.y, radius, 0, Math.PI * 2);
    ctx.strokeStyle = '#000a'; ctx.lineWidth = 3 / scale; ctx.stroke();
    ctx.strokeStyle = '#fffd'; ctx.lineWidth = 1 / scale; ctx.stroke();
  }
  drawMoveLine(ctx, ppc, view, input, scale);
  drawMeasurements(ctx, ppc, view, input, scale);
  ctx.restore();
}

/** The selected drawing's dashed frame with its resize handle, and the outlines of the multi-selection. */
function drawSelection(ctx: CanvasRenderingContext2D, s: GameState, view: AnnotationView, input: MapInput, scale: number): void {
  const selected = input.gesture?.create ? null : input.gesture?.shape ?? s.overlays?.find(o => o.id === input.selectedDrawing);
  if (selected) {
    const [x, y, right, bottom] = drawingBounds(selected);
    ctx.strokeStyle = '#eeeeee'; ctx.lineWidth = 1.5 / scale;
    ctx.setLineDash([5 / scale, 4 / scale]);
    ctx.strokeRect(x, y, right - x, bottom - y); ctx.setLineDash([]);
    ctx.fillStyle = '#eeeeee'; ctx.fillRect(right - 4 / scale, bottom - 4 / scale, 8 / scale, 8 / scale);
  }
  ctx.strokeStyle = '#80d8ff'; ctx.lineWidth = 1 / scale;
  for (const o of s.overlays ?? []) {
    if (input.selectedDrawings.has(o.id) && ownsDrawing(o, view.playerId, view.campaignId)) {
      const [x, y, r, b] = drawingBounds(o); ctx.strokeRect(x, y, r - x, b - y);
    }
  }
  for (const t of s.tokens) {
    if (input.selectedTokens.has(t.id) && view.isMine(t)) {
      drawTokenSelection(ctx, t, s.grid.pixelsPerCell, !view.paused, scale, input.rotation);
    }
  }
}

/** Dashed ruler from where the dragged token started to its current position. */
function drawMoveLine(ctx: CanvasRenderingContext2D, ppc: number, view: AnnotationView, input: MapInput, scale: number): void {
  const d = input.drag, t = d?.token;
  if (!view.showMoveLine || d?.kind !== 'token' || !t || d.originX === undefined || d.originY === undefined) return;
  if (t.x === d.originX && t.y === d.originY) return;
  const m: Measurement = { id: '', ownerId: view.playerId, kind: 'distance', color: view.measurementColor, x1: d.originX, y1: d.originY, x2: t.x, y2: t.y };
  const k = 1 / scale;
  ctx.save();
  ctx.strokeStyle = m.color!; ctx.lineWidth = 2 * k; ctx.setLineDash([8 * k, 6 * k]);
  measurementPath(ctx, m); ctx.stroke();
  ctx.setLineDash([]);
  const label = measurementLabel(m, ppc);
  ctx.font = `${12 * k}px system-ui`;
  const width = ctx.measureText(label).width;
  ctx.fillStyle = '#151a20e8'; ctx.fillRect(m.x2 - 5 * k, m.y2 - 22 * k, width + 10 * k, 20 * k);
  ctx.fillStyle = '#fff'; ctx.fillText(label, m.x2, m.y2 - 8 * k);
  ctx.restore();
}

/** Measurements with their labels and, for the player's own, a delete box. */
function drawMeasurements(ctx: CanvasRenderingContext2D, ppc: number, view: AnnotationView, input: MapInput, scale: number): void {
  const active = input.gesture?.measurement;
  const measures = [...view.measurements.filter(m => m.id !== active?.id)];
  if (active) measures.push(active);
  for (const m of measures) {
    const color = m.color ?? '#80d8ff';
    ctx.strokeStyle = m.id === input.selectedMeasure || input.selectedMeasures.has(m.id) ? '#fff' : color;
    ctx.fillStyle = `${color}22`; ctx.lineWidth = 2 / scale;
    measurementPath(ctx, m);
    if (m.kind !== 'distance') ctx.fill();
    ctx.stroke();
    const label = measurementLabel(m, ppc);
    ctx.font = `${12 / scale}px system-ui`;
    const width = ctx.measureText(label).width;
    ctx.fillStyle = '#151a20e8'; ctx.fillRect(m.x2 - 5 / scale, m.y2 - 22 / scale, width + 10 / scale, 20 / scale);
    ctx.fillStyle = '#fff'; ctx.fillText(label, m.x2, m.y2 - 8 / scale);
    if (m.ownerId === view.playerId && m.id !== active?.id) {
      const x = m.x2 + 12 / scale, y = m.y2 + 12 / scale, r = 8 / scale;
      ctx.fillStyle = '#151a2099'; ctx.fillRect(x - r, y - r, r * 2, r * 2);
      ctx.strokeStyle = '#cbd5e1aa'; ctx.lineWidth = 1.2 / scale;
      ctx.beginPath(); ctx.moveTo(x - r / 3, y - r / 3); ctx.lineTo(x + r / 3, y + r / 3);
      ctx.moveTo(x + r / 3, y - r / 3); ctx.lineTo(x - r / 3, y + r / 3); ctx.stroke();
    }
  }
}
