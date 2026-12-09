import type { FogState } from '../fogstate';
import { isAnyKey, isKey, keyOf } from '../keys';
import { stopAtObstacle } from '../movement';
import type { Door, GameState, Light, Measurement, Overlay, Token } from '../protocol';
import {
  DrawingStyle, DrawMode, drawingBounds, drawingHit, drawingId, MapTool, measurementBounds, measurementHit, ownsDrawing,
  resizeDrawing, translateDrawing,
} from '../tools';
import { blockingSegments } from '../vision';
import type { Viewport } from './camera';
import { doorVisible } from './layers/doors';
import { LIGHT_BUTTON_HIT_RADIUS, lightButtonVisible, switchableLights } from './layers/light-buttons';

const MOVE_TICK_MS = 50;
const PING_HOLD_MS = 600;

export interface MoveCommit {
  tokenId: string;
  x: number;
  y: number;
  prevX: number;
  prevY: number;
}

interface Point {
  x: number;
  y: number;
}

/** A right-button pan or a left-button token drag. */
export interface Drag {
  kind: 'pan' | 'token';
  moved?: boolean;
  token?: Token;
  originX?: number;
  originY?: number;
  startX: number;
  startY: number;
  prevX: number;
  prevY: number;
  camX: number;
  camY: number;
}

/** Drawing or measuring in progress, or a selected drawing or measurement being moved or resized. */
export interface Gesture {
  start: Point;
  shape?: Overlay;
  measurement?: Measurement;
  before?: Overlay;
  move?: Measurement;
  resize?: boolean;
  /** Whether a live preview of the measurement was sent. */
  published?: boolean;
  create: boolean;
}

/** A multi-selection being dragged; the selected items keep their start positions until release. */
export interface GroupMove {
  start: Point;
  end: Point;
  shapes: Overlay[];
  tokens: Token[];
  measures: Measurement[];
}

export interface Rotation {
  tokenId: string;
  startAngle: number;
  before: number;
  angle: number;
}

type Hit =
  | { kind: 'rotation'; token: Token }
  | { kind: 'group' }
  | { kind: 'measure'; measure: Measurement }
  | { kind: 'shape'; shape: Overlay; resize: boolean }
  | { kind: 'token'; token: Token };

/** The view settings and callbacks the input handlers read and call. */
export interface MapInputHost {
  readonly state: GameState | null;
  readonly playerId: string;
  readonly campaignId: string;
  readonly tool: MapTool;
  readonly drawMode: DrawMode;
  readonly measureMode: Measurement['kind'];
  readonly measurementColor: string;
  readonly style: DrawingStyle;
  readonly measurements: Measurement[];
  readonly paused: boolean;
  readonly fog: FogState;
  onDrawing(action: 'create' | 'update' | 'delete', id: string, shape?: Overlay): void;
  onMeasurement(value: Measurement, remove: boolean): void;
  onSelection(shape: Overlay | null, measurement: boolean, count?: number): void;
  onSelectTool(): void;
  onPing(x: number, y: number): void;
  onUndo(): void;
  onMove(m: MoveCommit): void;
  onPortal(id: string): void;
  onLight(id: string): void;
  /** Which map buttons the player shows (Settings); hidden ones cannot be clicked either. */
  readonly showDoors: boolean;
  readonly showWindows: boolean;
  readonly showLights: boolean;
  onRotate(tokenId: string, rotationDeg: number): void;
  onOpenActor(actorId: string): void;
  onTokenContext(token: Token, screenX: number, screenY: number): boolean;
  isMine(t: Token): boolean;
  setTool(tool: MapTool): void;
  invalidate(): void;
  invalidateVision(): void;
}

/** Pointer and keyboard handling of the map, with the selection and the gesture in progress. */
export class MapInput {
  selectedDrawings = new Set<string>();
  selectedTokens = new Set<string>();
  selectedMeasures = new Set<string>();
  selectedDrawing: string | null = null;
  selectedMeasure: string | null = null;
  marquee: { start: Point; end: Point } | null = null;
  group: GroupMove | null = null;
  hover: Point | null = null;
  /** The door, window or light button last drawn hovered, so hover changes redraw. */
  private buttonHover: string | null = null;
  gesture: Gesture | null = null;
  drag: Drag | null = null;
  rotation: Rotation | null = null;
  private pingHold: { timer: ReturnType<typeof setTimeout>; pointerId: number; x: number; y: number } | null = null;
  private lastMeasureTick = 0;
  private lastTick = 0;
  private movementSegments: number[] = [];

  constructor(private readonly host: MapInputHost, private readonly viewport: Viewport,
    private readonly isDestroyed: () => boolean, private readonly markDirty: () => void) {}

  private get canvas(): HTMLCanvasElement { return this.viewport.canvas; }
  /** The divisor for hit areas around screen-sized handles and badges: they grow with the UI zoom like the drawing. */
  private get scale(): number { return this.viewport.screenScale; }

  attach(): void {
    const canvas = this.canvas;
    canvas.addEventListener('pointerdown', (e) => { this.pointerDown(e); this.updateCursor(); });
    canvas.addEventListener('pointermove', (e) => this.pointerMove(e));
    canvas.addEventListener('pointerup', (e) => { this.pointerUp(e); this.updateCursor(); });
    canvas.addEventListener('dblclick', e => this.doubleClick(e));
    canvas.addEventListener('pointercancel', e => {
      this.cancelPingHold();
      if (this.drag?.kind === 'pan') {
        this.drag = null;
        if (canvas.hasPointerCapture(e.pointerId)) canvas.releasePointerCapture(e.pointerId);
        this.host.invalidate();
        return;
      }
      if (this.rotation || this.gesture || this.marquee || this.group) this.cancelGesture(e);
      else this.pointerUp(e);
    });
    canvas.addEventListener('contextmenu', e => {
      e.preventDefault();
      const world = this.viewport.toWorld(e);
      const token = this.host.state ? this.tokenAt(world.x, world.y) : null;
      if (token) this.host.onTokenContext(token, e.clientX, e.clientY);
    });
    canvas.addEventListener('pointerleave', () => { this.hover = null; this.host.invalidate(); });
    canvas.addEventListener('blur', () => { this.cancelPingHold(); if (this.rotation) this.cancelGesture(); });
    canvas.addEventListener('lostpointercapture', () => this.cancelPingHold());
    canvas.addEventListener('keydown', (e) => this.keyDown(e));
    canvas.addEventListener('wheel', (e) => this.wheel(e), { passive: false });
  }

  /** Drops the selection and every gesture in progress (another map or level is shown). */
  reset(): void {
    this.gesture = null;
    this.rotation = null;
    this.drag = null;
    this.marquee = this.group = null;
    this.clearSelection();
  }

  /** Brings the selection and the gesture in line with a new state. */
  syncState(state: GameState | null): void {
    const host = this.host;
    if (this.selectedDrawing && !state?.overlays?.some(o => o.id === this.selectedDrawing && ownsDrawing(o, host.playerId, host.campaignId))) {
      this.selectedDrawing = null; host.onSelection(null, false);
    }
    this.movementSegments = state ? blockingSegments(state.walls, state.doors) : [];
    for (const id of this.selectedTokens) {
      if (!state?.tokens.some(t => t.id === id && host.isMine(t))) this.selectedTokens.delete(id);
    }
    if (this.rotation && !state?.tokens.some(t => t.id === this.rotation?.tokenId && host.isMine(t))) this.rotation = null;
    const d = this.drag;
    if (state && d?.kind === 'token' && d.token) {
      // Host updates lag behind the live drag; keep the dragged token under the pointer.
      const fresh = state.tokens.find((t) => t.id === d.token!.id);
      if (fresh) {
        fresh.x = d.token.x;
        fresh.y = d.token.y;
        d.token = fresh;
      }
    }
  }

  /** Called before the tool changes: ends the gesture and, unless drawing, the selection. */
  toolChanging(tool: MapTool): void {
    this.cancelGesture();
    this.marquee = this.group = null;
    if (tool !== 'draw') {
      this.clearSelection();
      this.host.onSelection(null, false);
    }
  }

  /** Applies the current drawing style to the selected drawing. */
  editStyle(): void {
    const { state, style, playerId, campaignId } = this.host;
    const shape = state?.overlays?.find(o => o.id === this.selectedDrawing);
    if (!shape || this.host.paused || !ownsDrawing(shape, playerId, campaignId)) return;
    const ink = shape.type === 'pen' || shape.type === 'line';
    this.host.onDrawing('update', shape.id, { ...shape, color: style.color, alpha: style.alpha,
      texture: ink ? 'none' : style.texture, border: !ink && style.border,
      emits: !ink && style.emits, above: ink || style.above,
      strokeWidth: ink ? shape.strokeWidth : style.size * state!.grid.pixelsPerCell });
  }

  refreshSelection(): void {
    if (this.gesture) return;
    const host = this.host;
    const shape = host.state?.overlays?.find(o => o.id === this.selectedDrawing && ownsDrawing(o, host.playerId, host.campaignId));
    if (shape) host.onSelection(shape, false);
  }

  deleteSelection(): void {
    const host = this.host;
    if (host.paused) return;
    if (this.selectedDrawings.size || this.selectedMeasures.size) {
      for (const shape of host.state?.overlays ?? []) {
        if (this.selectedDrawings.has(shape.id) && ownsDrawing(shape, host.playerId, host.campaignId)) host.onDrawing('delete', shape.id);
      }
      for (const m of host.measurements) {
        if (this.selectedMeasures.has(m.id) && m.ownerId === host.playerId) host.onMeasurement(m, true);
      }
      this.clearSelection();
    }
    const shape = host.state?.overlays?.find(o => o.id === this.selectedDrawing);
    if (shape && ownsDrawing(shape, host.playerId, host.campaignId)) host.onDrawing('delete', shape.id);
    const measure = host.measurements.find(m => m.id === this.selectedMeasure && m.ownerId === host.playerId);
    if (measure) host.onMeasurement(measure, true);
    this.selectedDrawing = this.selectedMeasure = null;
    host.onSelection(null, false);
    host.invalidate();
  }

  /** Drops a selected or moved measurement that no longer exists. */
  measurementsChanged(items: Measurement[]): void {
    if (this.selectedMeasure && !items.some(m => m.id === this.selectedMeasure)) {
      this.selectedMeasure = null;
      this.host.onSelection(null, false);
    }
    if (this.gesture?.move && !items.some(m => m.id === this.gesture?.move?.id)) this.gesture = null;
  }

  clearSelection(): void {
    this.selectedDrawings.clear(); this.selectedTokens.clear(); this.selectedMeasures.clear();
    this.selectedDrawing = this.selectedMeasure = null;
  }

  cancelPingHold(): void {
    if (this.pingHold) clearTimeout(this.pingHold.timer);
    this.pingHold = null;
  }

  cancelGesture(e?: PointerEvent): void {
    this.cancelPingHold();
    this.rotation = null;
    this.marquee = this.group = null;
    const g = this.gesture;
    if (g?.published && g.measurement && !this.host.paused) {
      if (g.create) this.host.onMeasurement(g.measurement, true);
      else if (g.move) this.host.onMeasurement(g.move, false);
    }
    this.gesture = null;
    if (e && this.canvas.hasPointerCapture(e.pointerId)) this.canvas.releasePointerCapture(e.pointerId);
    this.host.invalidate();
  }

  /** Where a token may move towards (x, y): blocked tokens stay, others stop at walls unless they pass through. */
  movementPosition(token: Token, x: number, y: number): Point {
    const policy = this.host.state?.tokens.find(t => t.id === token.id) ?? token;
    if (policy.movementBlocked || policy.conditions?.some(c => c.type === 'restrained')) return { x: token.x, y: token.y };
    // Without a phase-movement policy from the host, ordinary movement cannot be told from spectral passage.
    if (policy.phaseMovement === undefined || policy.phaseMovement) return { x, y };
    return stopAtObstacle(token, x, y, this.movementSegments);
  }

  tokenAt(x: number, y: number): Token | null {
    const s = this.host.state;
    if (!s) return null;
    for (let i = s.tokens.length - 1; i >= 0; i--) {
      const t = s.tokens[i];
      if (!this.host.isMine(t)) continue;
      if (this.tokenHit(t, x, y)) return t;
    }
    return null;
  }

  portalAt(x: number, y: number): Door | undefined {
    const s = this.host.state;
    if (!s) return undefined;
    return [...s.doors].reverse().find(d => this.portalShown(d) && doorVisible(d, s, this.host.fog, this.scale) &&
      Math.hypot(x - (d.x1 + d.x2) / 2, y - (d.y1 + d.y2) / 2) <= 12 / this.scale);
  }

  /** Whether the player shows this door's or window's badge (Settings). */
  portalShown(d: Door): boolean {
    return (d.kind ?? '').toLowerCase() === 'window' ? this.host.showWindows : this.host.showDoors;
  }

  /** The map light whose button is at the point, when the player shows light buttons. */
  lightAt(x: number, y: number): Light | undefined {
    const s = this.host.state;
    if (!s || !this.host.showLights) return undefined;
    return switchableLights(s).reverse().find(l => lightButtonVisible(l, s, this.host.fog, this.scale) &&
      Math.hypot(x - l.x, y - l.y) <= LIGHT_BUTTON_HIT_RADIUS / this.scale);
  }

  /** The unlocked door or window badge under the pointer, drawn hovered. */
  hoveredPortalId(): string | null {
    if (!this.hover || this.drag || this.marquee || this.gesture || this.rotation || this.group) return null;
    const portal = this.portalAt(this.hover.x, this.hover.y);
    return portal && !portal.locked ? portal.id : null;
  }

  /** The light button under the pointer, drawn hovered. */
  hoveredLightId(): string | null {
    if (!this.hover || this.drag || this.marquee || this.gesture || this.rotation || this.group) return null;
    return this.lightAt(this.hover.x, this.hover.y)?.id ?? null;
  }

  updateCursor(): void {
    this.canvas.style.cursor = this.cursor();
  }

  private cursor(): string {
    if (this.drag?.kind === 'pan') return 'grabbing';
    if (this.host.paused || !this.host.state) return 'default';
    if (this.host.tool === 'ping') return 'crosshair';
    if (this.rotation) return 'grabbing';
    if (this.gesture?.resize) return 'nwse-resize';
    if (this.group || this.drag?.kind === 'token' || this.gesture && !this.gesture.create) return 'grabbing';
    if (this.gesture?.create) return 'crosshair';
    if (this.hover && this.measurementDeleteAt(this.hover.x, this.hover.y)) return 'pointer';
    if (this.host.tool !== 'navigate') return 'crosshair';
    if (this.hover && !this.marquee) {
      const hit = this.selectionAt(this.hover.x, this.hover.y);
      if (hit) return hit.kind === 'shape' && hit.resize ? 'nwse-resize' : 'grab';
      if (this.portalAt(this.hover.x, this.hover.y) || this.lightAt(this.hover.x, this.hover.y)) return 'pointer';
    }
    return 'default';
  }

  private tokenHit(t: Token, x: number, y: number): boolean {
    const r = t.sizeTiles * this.host.state!.grid.pixelsPerCell / 2;
    const dx = x - t.x, dy = y - t.y;
    if (t.shape !== 'square') return Math.hypot(dx, dy) <= r;
    const angle = (t.rotationDeg ?? 0) * Math.PI / 180;
    return Math.abs(dx * Math.cos(angle) + dy * Math.sin(angle)) <= r
      && Math.abs(-dx * Math.sin(angle) + dy * Math.cos(angle)) <= r;
  }

  private measurementDeleteAt(x: number, y: number): Measurement | undefined {
    const scale = this.scale;
    return [...this.host.measurements].reverse().find(m => m.ownerId === this.host.playerId
      && Math.abs(x - m.x2 - 12 / scale) <= 9 / scale
      && Math.abs(y - m.y2 - 12 / scale) <= 9 / scale);
  }

  private rotationHandle(t: Token): Point {
    const radius = t.sizeTiles * this.host.state!.grid.pixelsPerCell / 2 + 24 / this.scale;
    const angle = (this.rotation?.tokenId === t.id ? this.rotation.angle : t.rotationDeg ?? 0) * Math.PI / 180;
    return { x: t.x + Math.sin(angle) * radius, y: t.y - Math.cos(angle) * radius };
  }

  private ownsShape(o: Overlay): boolean {
    return ownsDrawing(o, this.host.playerId, this.host.campaignId);
  }

  private selectionAt(x: number, y: number): Hit | null {
    const s = this.host.state;
    if (!s) return null;
    const host = this.host;
    const scale = this.scale;
    const rotating = [...s.tokens].reverse().find(t => {
      if (!this.selectedTokens.has(t.id) || !host.isMine(t)) return false;
      const handle = this.rotationHandle(t);
      return Math.hypot(x - handle.x, y - handle.y) <= 10 / scale;
    });
    if (rotating) return { kind: 'rotation', token: rotating };
    const hitGroup = (s.overlays ?? []).some(o => this.selectedDrawings.has(o.id) && this.ownsShape(o)
      && drawingHit(o, x, y, 6 / scale))
      || s.tokens.some(t => this.selectedTokens.has(t.id) && host.isMine(t)
        && this.tokenHit(t, x, y))
      || host.measurements.some(m => this.selectedMeasures.has(m.id) && m.ownerId === host.playerId
        && measurementHit(m, x, y, 10 / scale));
    if (hitGroup && !(this.selectedTokens.size === 1 && !this.selectedDrawings.size && !this.selectedMeasures.size))
      return { kind: 'group' };
    const measure = [...host.measurements].reverse().find(m => m.ownerId === host.playerId && measurementHit(m, x, y, 10 / scale));
    if (measure) return { kind: 'measure', measure };
    const selected = s.overlays?.find(o => o.id === this.selectedDrawing && this.ownsShape(o));
    const bounds = selected ? drawingBounds(selected) : null;
    const resize = !!bounds && Math.hypot(x - bounds[2], y - bounds[3]) < 12 / scale;
    const shape = resize ? selected : [...s.overlays ?? []].reverse().find(o =>
      this.ownsShape(o) && drawingHit(o, x, y, 6 / scale));
    const token = this.tokenAt(x, y);
    if (shape && (resize || !token)) return { kind: 'shape', shape, resize };
    return token ? { kind: 'token', token } : null;
  }

  private doubleClick(e: MouseEvent): void {
    const host = this.host;
    if (host.paused || host.tool !== 'navigate') return;
    const world = this.viewport.toWorld(e);
    const token = this.tokenAt(world.x, world.y);
    if (!token?.actorId) return;
    const actor = host.state?.actors.find(a => a.id === token.actorId && a.ownerId === host.playerId);
    if (!actor) return;
    e.preventDefault();
    host.onOpenActor(actor.id);
  }

  private keyDown(e: KeyboardEvent): void {
    if (this.nudgeTokens(e)) return;
    if ((e.ctrlKey || e.metaKey) && !e.shiftKey && isKey(e, 'z')) {
      e.preventDefault();
      if (this.gesture?.shape) this.cancelGesture();
      else this.host.onUndo();
    }
    if (isAnyKey(e, 'Delete', 'Backspace')) { e.preventDefault(); this.deleteSelection(); }
  }

  /** Arrow keys move the selected own tokens by half a cell. */
  private nudgeTokens(e: KeyboardEvent): boolean {
    const directions: Record<string, [number, number]> = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] };
    const direction = directions[keyOf(e)];
    const host = this.host;
    if (!direction || e.ctrlKey || e.metaKey || e.altKey || host.paused || host.tool !== 'navigate'
      || this.drag || this.rotation || this.gesture || this.group || this.marquee || !host.state) return false;
    const tokens = host.state.tokens.filter(t => this.selectedTokens.has(t.id) && host.isMine(t));
    if (!tokens.length) return false;
    e.preventDefault();
    const step = host.state.grid.pixelsPerCell / 2;
    for (const t of tokens) {
      const prevX = t.x, prevY = t.y;
      const next = this.movementPosition(t, t.x + direction[0] * step, t.y + direction[1] * step);
      if (next.x === prevX && next.y === prevY) continue;
      t.x = next.x; t.y = next.y;
      host.onMove({ tokenId: t.id, x: t.x, y: t.y, prevX, prevY });
    }
    host.invalidateVision();
    return true;
  }

  private pointerDown(e: PointerEvent): void {
    this.cancelPingHold();
    this.canvas.focus();
    this.canvas.setPointerCapture(e.pointerId);
    const w = this.viewport.toWorld(e);
    this.hover = w;
    const host = this.host;
    const s = host.state;
    if (e.button === 2) {
      const token = s ? this.tokenAt(w.x, w.y) : undefined;
      if (token) {
        e.preventDefault();
        return;
      }
      this.cancelGesture();
      const cam = this.viewport.cam;
      this.drag = { kind: 'pan', startX: e.clientX, startY: e.clientY, prevX: 0, prevY: 0, camX: cam.x, camY: cam.y };
      return;
    }
    if (e.button !== 0) return;
    if (s && !host.paused && this.startToolGesture(e, w, s)) return;
    const t = host.paused ? null : this.tokenAt(w.x, w.y);
    if (t) { this.selectedTokens.add(t.id); host.onSelection(null, false, 1); host.invalidate(); }
    this.drag = t
      ? { kind: 'token', token: t, originX: t.x, originY: t.y, startX: e.clientX, startY: e.clientY, prevX: t.x, prevY: t.y, camX: 0, camY: 0 }
      : null;
    if (!t && s && !host.paused) this.marquee = { start: w, end: w };
  }

  /** Starts what the current tool does on a left press; returns true when the press is fully handled. */
  private startToolGesture(e: PointerEvent, w: Point, s: GameState): boolean {
    const host = this.host;
    if (host.tool === 'ping') {
      host.onPing(w.x, w.y);
      host.setTool('navigate');
      host.onSelectTool();
      return true;
    }
    const remove = this.measurementDeleteAt(w.x, w.y);
    if (remove) { host.onMeasurement(remove, true); host.invalidate(); return true; }
    if (host.tool !== 'navigate') {
      this.clearSelection();
      host.onSelection(null, false);
    }
    if (host.tool === 'draw') {
      this.gesture = { start: w, shape: this.newDrawing(w, s), create: true };
      host.invalidate(); return true;
    }
    if (host.tool === 'measure') {
      this.gesture = { start: w, create: true, measurement: { id: drawingId(), ownerId: host.playerId,
        kind: host.measureMode, color: host.measurementColor, x1: w.x, y1: w.y, x2: w.x, y2: w.y } };
      host.invalidate(); return true;
    }
    return this.startSelectGesture(e, w, s);
  }

  private newDrawing(w: Point, s: GameState): Overlay {
    const { drawMode, style } = this.host;
    const ink = drawMode === 'pen' || drawMode === 'line';
    const shape: Overlay = { id: drawingId(), ownerId: this.host.playerId, ownerCampaignId: this.host.campaignId,
      type: drawMode, x: w.x, y: w.y, width: 0, height: 0, radius: 0,
      points: ['pen', 'brush', 'line'].includes(drawMode) ? [w.x, w.y] : [],
      strokeWidth: (ink ? s.penWidthCells ?? 0.06 : style.size) * s.grid.pixelsPerCell,
      color: style.color, alpha: style.alpha, texture: ink ? 'none' : style.texture,
      border: !ink && style.border, emits: !ink && style.emits, above: ink || style.above };
    if (drawMode === 'line') shape.points.push(w.x, w.y);
    return shape;
  }

  /**
   * A press with the select tool: a door badge, a rotation handle, the selection group, a measurement or a drawing.
   * Returns false when the press goes on to a token drag or a box selection.
   */
  private startSelectGesture(e: PointerEvent, w: Point, s: GameState): boolean {
    const host = this.host;
    const hit = this.selectionAt(w.x, w.y);
    const portal = !hit ? this.portalAt(w.x, w.y) : undefined;
    if (portal) {
      if (!portal.locked) host.onPortal(portal.id);
      return true;
    }
    const light = !hit ? this.lightAt(w.x, w.y) : undefined;
    if (light) {
      host.onLight(light.id);
      return true;
    }
    if (hit?.kind === 'rotation') {
      const t = hit.token;
      this.rotation = { tokenId: t.id, startAngle: Math.atan2(w.y - t.y, w.x - t.x),
        before: t.rotationDeg ?? 0, angle: t.rotationDeg ?? 0 };
      host.invalidate(); return true;
    }
    if (host.tool === 'navigate' && !e.shiftKey && !e.ctrlKey && !e.metaKey) this.startPingHold(e, w, s);
    if (hit?.kind === 'group') {
      this.group = { start: w, end: w,
        shapes: (s.overlays ?? []).filter(o => this.selectedDrawings.has(o.id) && this.ownsShape(o)),
        tokens: s.tokens.filter(t => this.selectedTokens.has(t.id) && host.isMine(t)).map(t => ({ ...t })),
        measures: host.measurements.filter(m => this.selectedMeasures.has(m.id) && m.ownerId === host.playerId) };
      return true;
    }
    this.selectedDrawings.clear(); this.selectedTokens.clear(); this.selectedMeasures.clear();
    if (hit?.kind === 'measure') {
      const measure = hit.measure;
      this.selectedMeasure = measure.id; this.selectedDrawing = null;
      this.gesture = { start: w, measurement: { ...measure }, move: { ...measure }, create: false };
      host.onSelection(null, true); host.invalidate(); return true;
    }
    if (hit?.kind === 'shape') {
      const shape = hit.shape;
      this.selectedDrawing = shape.id; this.selectedMeasure = null;
      this.gesture = { start: w, shape: { ...shape, points: [...shape.points] }, before: shape, resize: hit.resize, create: false };
      host.onSelection(shape, false); host.invalidate(); return true;
    }
    this.selectedDrawing = this.selectedMeasure = null;
    host.onSelection(null, false);
    return false;
  }

  /** Holding the pointer still pings the spot, unless the press turns into a drag first. */
  private startPingHold(e: PointerEvent, w: Point, s: GameState): void {
    this.pingHold = { pointerId: e.pointerId, x: e.clientX, y: e.clientY,
      timer: setTimeout(() => {
        this.pingHold = null;
        const host = this.host;
        if (this.isDestroyed() || host.paused || host.tool !== 'navigate'
          || host.state?.mapId !== s.mapId || host.state?.levelId !== s.levelId) return;
        this.cancelGesture();
        this.drag = null;
        host.onPing(w.x, w.y);
      }, PING_HOLD_MS) };
  }

  private pointerMove(e: PointerEvent): void {
    if (this.pingHold) {
      if (e.pointerId !== this.pingHold.pointerId || Math.hypot(e.clientX - this.pingHold.x, e.clientY - this.pingHold.y) > 4) {
        this.cancelPingHold();
      } else return;
    }
    this.hover = this.viewport.toWorld(e);
    const host = this.host;
    if (this.drag?.kind === 'pan') {
      const d = this.drag;
      d.moved ||= Math.hypot(e.clientX - d.startX, e.clientY - d.startY) > 4;
      if (d.moved) {
        this.viewport.cam.x = d.camX + e.clientX - d.startX;
        this.viewport.cam.y = d.camY + e.clientY - d.startY;
      }
      this.hover = this.viewport.toWorld(e);
      host.invalidate();
      return;
    }
    this.updateCursor();
    const buttonHover = this.hoveredPortalId() ?? this.hoveredLightId();
    if (buttonHover !== this.buttonHover) { this.buttonHover = buttonHover; host.invalidate(); }
    if (this.rotation) {
      const token = host.state?.tokens.find(t => t.id === this.rotation?.tokenId && host.isMine(t));
      if (token && !host.paused && Math.hypot(this.hover.x - token.x, this.hover.y - token.y) > 0.001) {
        const angle = Math.atan2(this.hover.y - token.y, this.hover.x - token.x);
        this.rotation.angle = (this.rotation.before + (angle - this.rotation.startAngle) * 180 / Math.PI + 360) % 360;
      }
      host.invalidate(); return;
    }
    if (this.marquee || this.group) {
      if (this.marquee) this.marquee.end = this.hover;
      if (this.group) this.group.end = this.hover;
      host.invalidate(); return;
    }
    if (host.tool === 'draw') host.invalidate();
    const g = this.gesture;
    if (g && host.state && !host.paused) {
      this.updateGesture(g, this.viewport.toWorld(e));
      host.invalidate(); return;
    }
    const d = this.drag;
    if (!d || !host.state) return;
    if (d.token && !host.paused) this.dragToken(d, d.token, e, host.state);
    this.markDirty();
  }

  private updateGesture(g: Gesture, w: Point): void {
    if (g.shape) {
      if (g.before) g.shape = g.resize ? resizeDrawing(g.before, w.x, w.y) : translateDrawing(g.before, w.x - g.start.x, w.y - g.start.y);
      else if (g.shape.type === 'circle') g.shape.radius = Math.hypot(w.x - g.start.x, w.y - g.start.y);
      else if (g.shape.type === 'rect') { g.shape.x = Math.min(w.x, g.start.x); g.shape.y = Math.min(w.y, g.start.y); g.shape.width = Math.abs(w.x - g.start.x); g.shape.height = Math.abs(w.y - g.start.y); }
      else if (g.shape.type === 'line') g.shape.points = [g.start.x, g.start.y, w.x, w.y];
      else {
        const p = g.shape.points;
        if (Math.hypot(w.x - p[p.length - 2], w.y - p[p.length - 1]) * this.viewport.cam.scale > 2) {
          if (p.length >= 2048) g.shape.points = p.filter((_, i) => Math.floor(i / 2) % 2 === 0);
          g.shape.points.push(Math.round(w.x * 100) / 100, Math.round(w.y * 100) / 100);
        }
      }
    }
    if (g.measurement) {
      g.measurement = g.move ? { ...g.move, x1: g.move.x1 + w.x - g.start.x, y1: g.move.y1 + w.y - g.start.y,
        x2: g.move.x2 + w.x - g.start.x, y2: g.move.y2 + w.y - g.start.y } : { ...g.measurement, x2: w.x, y2: w.y };
      if (performance.now() - this.lastMeasureTick > 100) {
        this.lastMeasureTick = performance.now(); this.host.onMeasurement(g.measurement, false);
        g.published = true;
      }
    }
  }

  /** Moves the dragged token to the pointer, snapped to half cells unless Shift is held. */
  private dragToken(d: Drag, token: Token, e: PointerEvent, s: GameState): void {
    const w = this.viewport.toWorld(e);
    const step = s.grid.pixelsPerCell / 2;
    const next = this.movementPosition(token,
      e.shiftKey ? w.x : Math.round(w.x / step) * step,
      e.shiftKey ? w.y : Math.round(w.y / step) * step);
    if (next.x !== token.x || next.y !== token.y) {
      token.x = next.x;
      token.y = next.y;
      this.host.invalidateVision();
      this.sendTick(d, false);
    }
  }

  private pointerUp(e: PointerEvent): void {
    this.cancelPingHold();
    const host = this.host;
    if (this.canvas.hasPointerCapture(e.pointerId)) this.canvas.releasePointerCapture(e.pointerId);
    if (this.rotation) {
      const rotation = this.rotation; this.rotation = null;
      if (!host.paused && host.state?.tokens.some(t => t.id === rotation.tokenId && host.isMine(t))
        && rotation.angle !== rotation.before) host.onRotate(rotation.tokenId, rotation.angle);
      host.invalidate(); return;
    }
    if (this.drag?.kind === 'pan') { this.finishPan(this.drag, e); return; }
    if (this.marquee) { this.finishMarquee(this.marquee); return; }
    if (this.group) { this.finishGroup(this.group); return; }
    if (this.gesture) {
      const g = this.gesture; this.gesture = null;
      if (this.canvas.hasPointerCapture(e.pointerId)) this.canvas.releasePointerCapture(e.pointerId);
      if (!host.paused) {
        if (g.shape && (g.create || JSON.stringify(g.shape) !== JSON.stringify(g.before)))
          host.onDrawing(g.create ? 'create' : 'update', g.shape.id, g.shape);
        if (g.measurement) host.onMeasurement(g.measurement, false);
      }
      host.invalidate(); return;
    }
    const d = this.drag;
    this.drag = null;
    if (this.canvas.hasPointerCapture(e.pointerId)) this.canvas.releasePointerCapture(e.pointerId);
    if (d?.kind === 'token' && d.token) this.sendTick(d, true);
    if (d?.kind === 'token') host.invalidateVision();
  }

  /** Ends a pan; a right click without movement returns to the select tool. */
  private finishPan(d: Drag, e: PointerEvent): void {
    this.drag = null;
    const moved = d.moved || Math.hypot(e.clientX - d.startX, e.clientY - d.startY) > 4;
    if (moved) {
      this.viewport.cam.x = d.camX + e.clientX - d.startX;
      this.viewport.cam.y = d.camY + e.clientY - d.startY;
    } else {
      this.host.setTool('navigate');
      this.host.onSelectTool();
    }
    this.hover = this.viewport.toWorld(e);
    this.host.invalidate();
  }

  /** Selects the own drawings, tokens and measurements inside the box. */
  private finishMarquee(marquee: { start: Point; end: Point }): void {
    const host = this.host;
    const { start, end } = marquee; this.marquee = null;
    this.clearSelection();
    const left = Math.min(start.x, end.x), right = Math.max(start.x, end.x);
    const top = Math.min(start.y, end.y), bottom = Math.max(start.y, end.y);
    const inside = (x1: number, y1: number, x2: number, y2: number) => x1 >= left && y1 >= top && x2 <= right && y2 <= bottom;
    if (!host.paused && Math.hypot(end.x - start.x, end.y - start.y) * this.viewport.cam.scale > 3) {
      for (const o of host.state?.overlays ?? []) {
        if (this.ownsShape(o) && inside(...drawingBounds(o))) this.selectedDrawings.add(o.id);
      }
      for (const t of host.state?.tokens ?? []) {
        const r = t.sizeTiles * (host.state?.grid.pixelsPerCell ?? 70) / 2;
        if (host.isMine(t) && inside(t.x - r, t.y - r, t.x + r, t.y + r)) this.selectedTokens.add(t.id);
      }
      for (const m of host.measurements) {
        if (m.ownerId === host.playerId && inside(...measurementBounds(m))) this.selectedMeasures.add(m.id);
      }
    }
    host.onSelection(null, this.selectedDrawings.size + this.selectedMeasures.size > 0,
      this.selectedDrawings.size + this.selectedMeasures.size + this.selectedTokens.size);
    host.invalidate();
  }

  /** Commits a group move for every item that still exists and is still owned. */
  private finishGroup(g: GroupMove): void {
    const host = this.host;
    this.group = null;
    const dx = g.end.x - g.start.x, dy = g.end.y - g.start.y;
    if (!host.paused && (dx || dy)) {
      for (const o of g.shapes) {
        if (host.state?.overlays?.some(current => current.id === o.id && this.ownsShape(current)))
          host.onDrawing('update', o.id, translateDrawing(o, dx, dy));
      }
      for (const t of g.tokens) {
        if (host.state?.tokens.some(current => current.id === t.id && host.isMine(current))) {
          const next = this.movementPosition(t, t.x + dx, t.y + dy);
          if (next.x !== t.x || next.y !== t.y)
            host.onMove({ tokenId: t.id, ...next, prevX: t.x, prevY: t.y });
        }
      }
      for (const m of g.measures) {
        if (host.measurements.some(current => current.id === m.id && current.ownerId === host.playerId))
          host.onMeasurement({ ...m, x1: m.x1 + dx, y1: m.y1 + dy, x2: m.x2 + dx, y2: m.y2 + dy }, false);
      }
    }
    host.invalidate();
  }

  /** Sends the current drag position, throttled during the drag and always flushed on release. */
  private sendTick(d: Drag, final: boolean): void {
    const t = d.token;
    if (!t) return;
    const now = performance.now();
    if (!final && now - this.lastTick < MOVE_TICK_MS) return;
    if (t.x === d.prevX && t.y === d.prevY) return;
    this.lastTick = now;
    this.host.onMove({ tokenId: t.id, x: t.x, y: t.y, prevX: d.prevX, prevY: d.prevY });
    d.prevX = t.x;
    d.prevY = t.y;
  }

  private wheel(e: WheelEvent): void {
    this.cancelPingHold();
    e.preventDefault();
    this.viewport.zoomAt(e.clientX, e.clientY, e.deltaY);
    this.hover = this.viewport.toWorld(e);
    this.host.invalidate();
  }
}
