import { FogState, FogVisibilityArea } from '../fogstate';
import { TokenMotion } from '../motion';
import { stopAtObstacle } from '../movement';
import { Door, GameState, Measurement, Overlay, Token } from '../protocol';
import { DrawMode, DrawingStyle, MapTool, drawingBounds, drawingHit, drawingId, measurementBounds, measurementHit, measurementLabel, measurementPath, ownsDrawing, resizeDrawing, translateDrawing } from '../tools';
import {
  blockingSegments,
  cellsInPolygons,
  computeVisibility,
  computeVisibleCells,
  fillPolygonCells,
  Grid,
  Polygon,
} from '../vision';
import { applyWeatherConfig, flashStyle, lightningFlash, weatherKind } from '../weather';
import type { TokenResources } from '../token-resources';
import { isAnyKey, isKey, keyOf } from '../keys';
import { Camera, Viewport } from './camera';
import { ImageCache } from './image-cache';
import { drawDoorBadge } from './layers/doors';
import { drawFog } from './layers/fog';
import { drawGrid } from './layers/grid';
import { MapImageLayer } from './layers/map-images';
import { LightingLayer } from './layers/lighting';
import { OverlayLayer } from './layers/overlays';
import { drawPings } from './layers/pings';
import { drawTexts } from './layers/texts';
import { drawOwnTokenResources, drawTokens, drawTokenSelection } from './layers/tokens';
import { WeatherLayer } from './layers/weather';
import { HEAVY_MOVE_INTERVAL_MS, MIN_FRAME_MS } from './timing';

const AMBIENT_SIGHT_TILES = 40;
const MOVE_TICK_MS = 50;

function attachedLightTokenId(lightId: string): string | null {
  if (lightId.startsWith('token-light-')) return lightId.slice('token-light-'.length);
  if (lightId.startsWith('equipment-torch-')) return lightId.slice('equipment-torch-'.length);
  return null;
}

export interface MoveCommit {
  tokenId: string;
  x: number;
  y: number;
  prevX: number;
  prevY: number;
}

export class MapView {
  state: GameState | null = null;
  playerId = '';
  campaignId = '';
  tool: MapTool = 'navigate';
  drawMode: DrawMode = 'pen';
  measureMode: Measurement['kind'] = 'distance';
  measurementColor = '#80d8ff';
  showMoveLine = true;
  style: DrawingStyle = { color: '#55aa33', alpha: 1, texture: 'none', size: 2, border: false, emits: false, above: true };
  measurements: Measurement[] = [];
  onDrawing: (action: 'create' | 'update' | 'delete', id: string, shape?: Overlay) => void = () => {};
  onMeasurement: (value: Measurement, remove: boolean) => void = () => {};
  onSelection: (shape: Overlay | null, measurement: boolean, count?: number) => void = () => {};
  onSelectTool: () => void = () => {};
  onPing: (x: number, y: number) => void = () => {};
  private pingHold: { timer: ReturnType<typeof setTimeout>; pointerId: number; x: number; y: number } | null = null;
  onUndo: () => void = () => {};
  private selectedDrawings = new Set<string>();
  private selectedTokens = new Set<string>();
  private selectedMeasures = new Set<string>();
  private marquee: { start: { x: number; y: number }; end: { x: number; y: number } } | null = null;
  private group: { start: { x: number; y: number }; end: { x: number; y: number }; shapes: Overlay[]; tokens: Token[]; measures: Measurement[] } | null = null;
  private hover: { x: number; y: number } | null = null;
  private selectedDrawing: string | null = null;
  private selectedMeasure: string | null = null;
  private gesture: { start: { x: number; y: number }; shape?: Overlay; measurement?: Measurement; before?: Overlay; move?: Measurement; resize?: boolean; published?: boolean; create: boolean } | null = null;
  private lastMeasureTick = 0;
  private destroyed = false;
  private resizeObserver: ResizeObserver;
  paused = false;
  readonly fog = new FogState();
  maxParticles = 1500;
  /** Browser-local effect switches (Settings); the DM's own settings still decide what exists. */
  weatherEnabled = true;
  lightningEnabled = true;
  simpleLighting = false;
  flickerEnabled = true;
  animatedTextures = true;
  lowResourceMode = false;
  /** Glide other tokens between position updates instead of jumping; off saves redraws on slow devices. */
  smoothMovement = true;
  /** Own-token HUD (HP, Stress, Armor, Hope) keyed by actor id; empty or hidden when the player turned it off. */
  private resources = new Map<string, TokenResources>();
  private showResources = false;
  setTokenResources(show: boolean, values: Map<string, TokenResources>): void {
    this.showResources = show;
    this.resources = values;
    this.invalidate();
  }
  private readonly motion = new TokenMotion();
  /** Positions tokens are drawn at this frame (interpolated); hit-testing and vision use the real positions. */
  private shown = new Map<string, { x: number; y: number }>();
  private moving = false;
  serverNow: () => number = () => Date.now();
  onMove: (m: MoveCommit) => void = () => {};
  onPortal: (id: string) => void = () => {};
  onRotate: (tokenId: string, rotationDeg: number) => void = () => {};
  onOpenActor: (actorId: string) => void = () => {};
  onTokenContext: (token: Token, screenX: number, screenY: number) => boolean = () => false;
  private rotation: { tokenId: string; startAngle: number; before: number; angle: number } | null = null;
  /** Fired (throttled by the caller) when new explored cells exist. */
  onExplored: () => void = () => {};

  private ctx: CanvasRenderingContext2D;
  private sceneCache: HTMLCanvasElement | null = null;
  private sceneCacheValid = false;
  private textureActive = false;
  private pingActive = false;
  private readonly viewport: Viewport;
  private get cam(): Camera { return this.viewport.cam; }
  private set cam(cam: Camera) { this.viewport.cam = cam; }
  protected get dpr(): number { return this.viewport.dpr; }
  private dirty = true;
  private visionDirty = true;
  private lastTick = 0;
  private inFlight = 0;
  private lastFrame = 0;
  private lastVision = 0;
  private movingPolys = new Map<string, { time: number; range: number; castsShadows?: boolean; poly: Polygon }>();
  private readonly images = new ImageCache(() => {
    this.mapImages.invalidate();
    this.dirty = true;
  });
  private readonly mapImages: MapImageLayer;
  private readonly overlays: OverlayLayer;
  private readonly weather: WeatherLayer;
  private readonly lighting: LightingLayer;
  private get glowCache(): LightingLayer['glowCache'] { return this.lighting.glowCache; }
  private lightPolys = new Map<string, Polygon>();
  private sights: Array<{ token: Token; sight: Polygon }> = [];
  private fogVisibilityAreas: FogVisibilityArea[] = [];
  private segmentsCache: number[] = [];
  private movementSegments: number[] = [];
  private fitted = '';
  private drag: { kind: 'pan' | 'token'; moved?: boolean; token?: Token; originX?: number; originY?: number; startX: number; startY: number; prevX: number; prevY: number; camX: number; camY: number } | null = null;

  constructor(private canvas: HTMLCanvasElement) {
    this.viewport = new Viewport(canvas);
    this.mapImages = new MapImageLayer(this.viewport, this.images);
    this.overlays = new OverlayLayer(this.viewport, this.images,
      { animatedTextures: () => this.animatedTextures, serverNow: () => this.serverNow() });
    this.weather = new WeatherLayer(this.viewport);
    this.lighting = new LightingLayer(this.viewport, this.weather, this);
    this.ctx = canvas.getContext('2d')!;
    canvas.style.touchAction = 'none';
    canvas.tabIndex = 0;
    canvas.addEventListener('pointerdown', (e) => { this.pointerDown(e); this.updateCursor(); });
    canvas.addEventListener('pointermove', (e) => this.pointerMove(e));
    canvas.addEventListener('pointerup', (e) => { this.pointerUp(e); this.updateCursor(); });
    canvas.addEventListener('dblclick', e => {
      if (this.paused || this.tool !== 'navigate') return;
      const world = this.viewport.toWorld(e);
      const token = this.tokenAt(world.x, world.y);
      if (!token?.actorId) return;
      const actor = this.state?.actors.find(a => a.id === token.actorId && a.ownerId === this.playerId);
      if (!actor) return;
      e.preventDefault();
      this.onOpenActor(actor.id);
    });
    canvas.addEventListener('pointercancel', e => {
      this.cancelPingHold();
      if (this.drag?.kind === 'pan') {
        this.drag = null;
        if (canvas.hasPointerCapture(e.pointerId)) canvas.releasePointerCapture(e.pointerId);
        this.invalidate();
        return;
      }
      if (this.rotation || this.gesture || this.marquee || this.group) this.cancelGesture(e);
      else this.pointerUp(e);
    });
    canvas.addEventListener('contextmenu', e => {
      e.preventDefault();
      const world = this.viewport.toWorld(e);
      const token = this.state ? this.tokenAt(world.x, world.y) : null;
      if (token) this.onTokenContext(token, e.clientX, e.clientY);
    });
    canvas.addEventListener('pointerleave', () => { this.hover = null; this.invalidate(); });
    canvas.addEventListener('blur', () => { this.cancelPingHold(); if (this.rotation) this.cancelGesture(); });
    canvas.addEventListener('lostpointercapture', () => this.cancelPingHold());
    canvas.addEventListener('keydown', (e) => {
      if (this.nudgeTokens(e)) return;
      if ((e.ctrlKey || e.metaKey) && !e.shiftKey && isKey(e, 'z')) {
        e.preventDefault();
        if (this.gesture?.shape) this.cancelGesture();
        else this.onUndo();
      }
      if (isAnyKey(e, 'Delete', 'Backspace')) { e.preventDefault(); this.deleteSelection(); }
      if (isKey(e, 'Escape')) { this.cancelGesture(); this.setTool('navigate'); this.onSelectTool(); }
    });
    canvas.addEventListener('wheel', (e) => this.wheel(e), { passive: false });
    this.resizeObserver = new ResizeObserver(() => this.resize());
    this.resizeObserver.observe(canvas);
    this.resize();
    requestAnimationFrame((t) => this.frame(t));
  }

  invalidate(): void {
    if (this.paused) this.cancelPingHold();
    this.dirty = true;
    this.sceneCacheValid = false;
    this.updateCursor();
  }

  setLowResourceMode(enabled: boolean): void {
    if (this.lowResourceMode === enabled) return;
    this.lowResourceMode = enabled;
    this.resize();
  }

  destroy(): void {
    this.cancelPingHold();
    this.destroyed = true;
    this.resizeObserver.disconnect();
    this.images.clear(); this.overlays.clear(); this.glowCache.clear();
    if (this.sceneCache) this.sceneCache.width = this.sceneCache.height = 1;
    this.sceneCache = null;
    this.sceneCacheValid = false;
    this.mapImages.destroy();
  }

  /** Call after walls/doors/lights/tokens/lighting/fog changes. */
  invalidateVision(): void {
    this.visionDirty = true;
    this.invalidate();
  }

  setState(state: GameState | null): void {
    if (!state || state.paused || state.mapId !== this.state?.mapId || state.levelId !== this.state?.levelId) this.cancelPingHold();
    if (state && this.state && (state.mapId !== this.state.mapId || state.levelId !== this.state.levelId)) {
      this.gesture = null;
      this.rotation = null;
      this.drag = null;
      this.marquee = this.group = null;
      this.clearSelection();
      this.selectedDrawing = this.selectedMeasure = null;
      this.measurements = [];
      this.onSelection(null, false);
      this.motion.retain();
    }
    if (state) this.motion.retain(new Set(state.tokens.map((t) => t.id)));
    if (this.selectedDrawing && !state?.overlays?.some(o => o.id === this.selectedDrawing && ownsDrawing(o, this.playerId, this.campaignId))) {
      this.selectedDrawing = null; this.onSelection(null, false);
    }
    this.state = state;
    this.movementSegments = state ? blockingSegments(state.walls, state.doors) : [];
    for (const id of this.selectedTokens) {
      if (!state?.tokens.some(t => t.id === id && this.isMine(t))) this.selectedTokens.delete(id);
    }
    if (this.rotation && !state?.tokens.some(t => t.id === this.rotation?.tokenId && this.isMine(t))) this.rotation = null;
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
    if (state) {
      const key = `${state.mapId}/${state.levelId}`;
      if (key !== this.fitted) {
        this.fitted = key;
        this.viewport.fit(state.images);
      }
    }
    this.lightPolys.clear();
    this.movingPolys.clear();
    this.lighting.resetTint();
    this.invalidateVision();
  }

  setTool(tool: MapTool): void {
    this.cancelGesture();
    this.tool = tool;
    this.marquee = this.group = null;
    if (tool !== 'draw') {
      this.clearSelection();
      this.onSelection(null, false);
    }
    this.invalidate();
  }

  editStyle(): void {
    const shape = this.state?.overlays?.find(o => o.id === this.selectedDrawing);
    if (!shape || this.paused || !ownsDrawing(shape, this.playerId, this.campaignId)) return;
    const ink = shape.type === 'pen' || shape.type === 'line';
    this.onDrawing('update', shape.id, { ...shape, color: this.style.color, alpha: this.style.alpha,
      texture: ink ? 'none' : this.style.texture, border: !ink && this.style.border,
      emits: !ink && this.style.emits, above: ink || this.style.above,
      strokeWidth: ink ? shape.strokeWidth : this.style.size * this.state!.grid.pixelsPerCell });
  }

  refreshSelection(): void {
    if (this.gesture) return;
    const shape = this.state?.overlays?.find(o => o.id === this.selectedDrawing && ownsDrawing(o, this.playerId, this.campaignId));
    if (shape) this.onSelection(shape, false);
  }

  deleteSelection(): void {
    if (this.paused) return;
    if (this.selectedDrawings.size || this.selectedMeasures.size) {
      for (const shape of this.state?.overlays ?? []) {
        if (this.selectedDrawings.has(shape.id) && ownsDrawing(shape, this.playerId, this.campaignId)) this.onDrawing('delete', shape.id);
      }
      for (const m of this.measurements) {
        if (this.selectedMeasures.has(m.id) && m.ownerId === this.playerId) this.onMeasurement(m, true);
      }
      this.clearSelection();
    }
    const shape = this.state?.overlays?.find(o => o.id === this.selectedDrawing);
    if (shape && ownsDrawing(shape, this.playerId, this.campaignId)) this.onDrawing('delete', shape.id);
    const measure = this.measurements.find(m => m.id === this.selectedMeasure && m.ownerId === this.playerId);
    if (measure) this.onMeasurement(measure, true);
    this.selectedDrawing = this.selectedMeasure = null;
    this.onSelection(null, false);
    this.invalidate();
  }

  private clearSelection(): void {
    this.selectedDrawings.clear(); this.selectedTokens.clear(); this.selectedMeasures.clear();
    this.selectedDrawing = this.selectedMeasure = null;
  }

  private measurementDeleteAt(x: number, y: number): Measurement | undefined {
    return [...this.measurements].reverse().find(m => m.ownerId === this.playerId
      && Math.abs(x - m.x2 - 12 / this.cam.scale) <= 9 / this.cam.scale
      && Math.abs(y - m.y2 - 12 / this.cam.scale) <= 9 / this.cam.scale);
  }

  setMeasurements(items: Measurement[]): void {
    this.measurements = items;
    if (this.selectedMeasure && !items.some(m => m.id === this.selectedMeasure)) {
      this.selectedMeasure = null;
      this.onSelection(null, false);
    }
    if (this.gesture?.move && !items.some(m => m.id === this.gesture?.move?.id)) this.gesture = null;
    this.invalidate();
  }

  private cancelPingHold(): void {
    if (this.pingHold) clearTimeout(this.pingHold.timer);
    this.pingHold = null;
  }

  private cancelGesture(e?: PointerEvent): void {
    this.cancelPingHold();
    this.rotation = null;
    this.marquee = this.group = null;
    const g = this.gesture;
    if (g?.published && g.measurement && !this.paused) {
      if (g.create) this.onMeasurement(g.measurement, true);
      else if (g.move) this.onMeasurement(g.move, false);
    }
    this.gesture = null;
    if (e && this.canvas.hasPointerCapture(e.pointerId)) this.canvas.releasePointerCapture(e.pointerId);
    this.invalidate();
  }

  /** Applies a relayed move of another connection's token ahead of the next state update. */
  tokenMoved(t: Token, x: number, y: number): void {
    const d = this.drag;
    if (d?.kind === 'token' && d.token?.id === t.id) return;
    if (t.x === x && t.y === y) return;
    t.x = x;
    t.y = y;
    if (this.isMine(t)) this.invalidateVision();
    else this.invalidate();
  }

  /** Called when the host corrects a token position; keeps an active drag consistent with it. */
  corrected(tokenId: string, x: number, y: number): void {
    const d = this.drag;
    if (d?.kind === 'token' && d.token?.id === tokenId) {
      d.prevX = x;
      d.prevY = y;
    }
  }

  /** Number of unacknowledged move commands; while non-zero (or dragging) newly seen cells are not committed. */
  setMovesInFlight(n: number): void {
    const wasTentative = this.tentative();
    this.inFlight = n;
    if (wasTentative && !this.tentative()) this.invalidateVision();
  }

  private tentative(): boolean {
    return this.inFlight > 0 || this.drag?.kind === 'token';
  }

  isMine(t: Token): boolean {
    return !!t.controlledBy && t.controlledBy.includes(this.playerId);
  }

  /** Centre the camera on a token. */
  focus(t: Token): void {
    this.viewport.centerOn(t.x, t.y);
    this.dirty = true;
  }

  /** Select and center the current map's controlled token for an actor, preserving zoom. */
  focusActor(actorId: string): boolean {
    const token = this.state?.tokens.find(t => t.actorId === actorId && this.isMine(t));
    if (!token) return false;
    this.setTool('navigate');
    this.selectedTokens.add(token.id);
    this.focus(token);
    this.onSelection(null, false, 1);
    this.onSelectTool();
    this.canvas.focus();
    return true;
  }

  private resize(): void {
    this.viewport.resize(this.lowResourceMode);
    this.overlays.resize(this.canvas.width, this.canvas.height);
    if (this.sceneCache) {
      this.sceneCache.width = this.canvas.width;
      this.sceneCache.height = this.canvas.height;
    }
    this.mapImages.resize(this.canvas.width, this.canvas.height);
    this.sceneCacheValid = false;
    if (this.fitted && this.state && this.cam.scale === 1) this.viewport.fit(this.state.images);
    this.dirty = true;
  }

  private tokenAt(x: number, y: number): Token | null {
    const s = this.state;
    if (!s) return null;
    for (let i = s.tokens.length - 1; i >= 0; i--) {
      const t = s.tokens[i];
      if (!this.isMine(t)) continue;
      if (this.tokenHit(t, x, y)) return t;
    }
    return null;
  }

  private portalAt(x: number, y: number): Door | undefined {
    const s = this.state;
    if (!s) return undefined;
    return [...s.doors].reverse().find(d => this.portalVisible(d, s) &&
      Math.hypot(x - (d.x1 + d.x2) / 2, y - (d.y1 + d.y2) / 2) <= 12 / this.cam.scale);
  }

  private tokenHit(t: Token, x: number, y: number): boolean {
    const r = t.sizeTiles * this.state!.grid.pixelsPerCell / 2;
    const dx = x - t.x, dy = y - t.y;
    if (t.shape !== 'square') return Math.hypot(dx, dy) <= r;
    const angle = (t.rotationDeg ?? 0) * Math.PI / 180;
    return Math.abs(dx * Math.cos(angle) + dy * Math.sin(angle)) <= r
      && Math.abs(-dx * Math.sin(angle) + dy * Math.cos(angle)) <= r;
  }

  private nudgeTokens(e: KeyboardEvent): boolean {
    const directions: Record<string, [number, number]> = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] };
    const direction = directions[keyOf(e)];
    if (!direction || e.ctrlKey || e.metaKey || e.altKey || this.paused || this.tool !== 'navigate'
      || this.drag || this.rotation || this.gesture || this.group || this.marquee || !this.state) return false;
    const tokens = this.state.tokens.filter(t => this.selectedTokens.has(t.id) && this.isMine(t));
    if (!tokens.length) return false;
    e.preventDefault();
    const step = this.state.grid.pixelsPerCell / 2;
    for (const t of tokens) {
      const prevX = t.x, prevY = t.y;
      const next = this.movementPosition(t, t.x + direction[0] * step, t.y + direction[1] * step);
      if (next.x === prevX && next.y === prevY) continue;
      t.x = next.x; t.y = next.y;
      this.onMove({ tokenId: t.id, x: t.x, y: t.y, prevX, prevY });
    }
    this.invalidateVision();
    return true;
  }

  private movementPosition(token: Token, x: number, y: number): { x: number; y: number } {
    const policy = this.state?.tokens.find(t => t.id === token.id) ?? token;
    if (policy.movementBlocked || policy.conditions?.some(c => c.type === 'restrained')) return { x: token.x, y: token.y };
    // Older hosts lack the policy needed to distinguish ordinary movement from spectral passage.
    if (policy.phaseMovement === undefined || policy.phaseMovement) return { x, y };
    return stopAtObstacle(token, x, y, this.movementSegments);
  }

  private rotationHandle(t: Token): { x: number; y: number } {
    const radius = t.sizeTiles * this.state!.grid.pixelsPerCell / 2 + 24 / this.cam.scale;
    const angle = (this.rotation?.tokenId === t.id ? this.rotation.angle : t.rotationDeg ?? 0) * Math.PI / 180;
    return { x: t.x + Math.sin(angle) * radius, y: t.y - Math.cos(angle) * radius };
  }

  private selectionAt(x: number, y: number) {
    const s = this.state;
    if (!s) return null;
    const rotating = [...s.tokens].reverse().find(t => {
      if (!this.selectedTokens.has(t.id) || !this.isMine(t)) return false;
      const handle = this.rotationHandle(t);
      return Math.hypot(x - handle.x, y - handle.y) <= 10 / this.cam.scale;
    });
    if (rotating) return { kind: 'rotation', token: rotating } as const;
    const hitGroup = (s.overlays ?? []).some(o => this.selectedDrawings.has(o.id) && ownsDrawing(o, this.playerId, this.campaignId)
      && drawingHit(o, x, y, 6 / this.cam.scale))
      || s.tokens.some(t => this.selectedTokens.has(t.id) && this.isMine(t)
        && this.tokenHit(t, x, y))
      || this.measurements.some(m => this.selectedMeasures.has(m.id) && m.ownerId === this.playerId
        && measurementHit(m, x, y, 10 / this.cam.scale));
    if (hitGroup && !(this.selectedTokens.size === 1 && !this.selectedDrawings.size && !this.selectedMeasures.size))
      return { kind: 'group' } as const;
    const measure = [...this.measurements].reverse().find(m => m.ownerId === this.playerId && measurementHit(m, x, y, 10 / this.cam.scale));
    if (measure) return { kind: 'measure', measure } as const;
    const selected = s.overlays?.find(o => o.id === this.selectedDrawing && ownsDrawing(o, this.playerId, this.campaignId));
    const bounds = selected ? drawingBounds(selected) : null;
    const resize = !!bounds && Math.hypot(x - bounds[2], y - bounds[3]) < 12 / this.cam.scale;
    const shape = resize ? selected : [...s.overlays ?? []].reverse().find(o =>
      ownsDrawing(o, this.playerId, this.campaignId) && drawingHit(o, x, y, 6 / this.cam.scale));
    const token = this.tokenAt(x, y);
    if (shape && (resize || !token)) return { kind: 'shape', shape, resize } as const;
    return token ? { kind: 'token', token } as const : null;
  }

  private updateCursor(): void {
    let cursor = 'default';
    if (this.drag?.kind === 'pan') cursor = 'grabbing';
    else if (!this.paused && this.state) {
      if (this.tool === 'ping') cursor = 'crosshair';
      else if (this.rotation) cursor = 'grabbing';
      else if (this.gesture?.resize) cursor = 'nwse-resize';
      else if (this.group || this.drag?.kind === 'token' || this.gesture && !this.gesture.create) cursor = 'grabbing';
      else if (this.gesture?.create) cursor = 'crosshair';
      else if (this.hover && this.measurementDeleteAt(this.hover.x, this.hover.y)) cursor = 'pointer';
      else if (this.tool !== 'navigate') cursor = 'crosshair';
      else if (this.hover && !this.marquee) {
        const hit = this.selectionAt(this.hover.x, this.hover.y);
        if (hit) cursor = hit.kind === 'shape' && hit.resize ? 'nwse-resize' : 'grab';
        else if (this.portalAt(this.hover.x, this.hover.y)) cursor = 'pointer';
      }
    }
    this.canvas.style.cursor = cursor;
  }

  private pointerDown(e: PointerEvent): void {
    this.cancelPingHold();
    this.canvas.focus();
    this.canvas.setPointerCapture(e.pointerId);
    const w = this.viewport.toWorld(e);
    this.hover = w;
    const s = this.state;
    if (e.button === 2) {
      const token = s ? this.tokenAt(w.x, w.y) : undefined;
      if (token) {
        e.preventDefault();
        return;
      }
      this.cancelGesture();
      this.drag = { kind: 'pan', startX: e.clientX, startY: e.clientY, prevX: 0, prevY: 0, camX: this.cam.x, camY: this.cam.y };
      return;
    }
    if (e.button !== 0) return;
    if (s && !this.paused && e.button === 0) {
      if (this.tool === 'ping') {
        this.onPing(w.x, w.y);
        this.setTool('navigate');
        this.onSelectTool();
        return;
      }
      const remove = this.measurementDeleteAt(w.x, w.y);
      if (remove) { this.onMeasurement(remove, true); this.invalidate(); return; }
      if (this.tool !== 'navigate') {
        this.clearSelection();
        this.onSelection(null, false);
      }
      if (this.tool === 'draw') {
        const ink = this.drawMode === 'pen' || this.drawMode === 'line';
        const shape: Overlay = { id: drawingId(), ownerId: this.playerId, ownerCampaignId: this.campaignId,
          type: this.drawMode, x: w.x, y: w.y, width: 0, height: 0, radius: 0,
          points: ['pen', 'brush', 'line'].includes(this.drawMode) ? [w.x, w.y] : [],
          strokeWidth: (ink ? s.penWidthCells ?? 0.06 : this.style.size) * s.grid.pixelsPerCell,
          color: this.style.color, alpha: this.style.alpha, texture: ink ? 'none' : this.style.texture,
          border: !ink && this.style.border, emits: !ink && this.style.emits, above: ink || this.style.above };
        if (this.drawMode === 'line') shape.points.push(w.x, w.y);
        this.gesture = { start: w, shape, create: true };
        this.invalidate(); return;
      }
      if (this.tool === 'measure') {
        this.gesture = { start: w, create: true, measurement: { id: drawingId(), ownerId: this.playerId,
          kind: this.measureMode, color: this.measurementColor, x1: w.x, y1: w.y, x2: w.x, y2: w.y } };
        this.invalidate(); return;
      }
      const hit = this.selectionAt(w.x, w.y);
      const portal = !hit ? this.portalAt(w.x, w.y) : undefined;
      if (portal) {
        if (!portal.locked) this.onPortal(portal.id);
        return;
      }
      if (hit?.kind === 'rotation') {
        const t = hit.token;
        this.rotation = { tokenId: t.id, startAngle: Math.atan2(w.y - t.y, w.x - t.x),
          before: t.rotationDeg ?? 0, angle: t.rotationDeg ?? 0 };
        this.invalidate(); return;
      }
      if (this.tool === 'navigate' && !e.shiftKey && !e.ctrlKey && !e.metaKey) {
        this.pingHold = { pointerId: e.pointerId, x: e.clientX, y: e.clientY,
          timer: setTimeout(() => {
            this.pingHold = null;
            if (this.destroyed || this.paused || this.tool !== 'navigate'
              || this.state?.mapId !== s.mapId || this.state?.levelId !== s.levelId) return;
            this.cancelGesture();
            this.drag = null;
            this.onPing(w.x, w.y);
          }, 600) };
      }
      if (hit?.kind === 'group') {
        this.group = { start: w, end: w,
          shapes: (s.overlays ?? []).filter(o => this.selectedDrawings.has(o.id) && ownsDrawing(o, this.playerId, this.campaignId)),
          tokens: s.tokens.filter(t => this.selectedTokens.has(t.id) && this.isMine(t)).map(t => ({ ...t })),
          measures: this.measurements.filter(m => this.selectedMeasures.has(m.id) && m.ownerId === this.playerId) };
        return;
      }
      this.selectedDrawings.clear(); this.selectedTokens.clear(); this.selectedMeasures.clear();
      const measure = hit?.kind === 'measure' ? hit.measure : null;
      if (measure) {
        this.selectedMeasure = measure.id; this.selectedDrawing = null;
        this.gesture = { start: w, measurement: { ...measure }, move: { ...measure }, create: false };
        this.onSelection(null, true); this.invalidate(); return;
      }
      const shape = hit?.kind === 'shape' ? hit.shape : null;
      const resize = hit?.kind === 'shape' && hit.resize;
      if (shape) {
        this.selectedDrawing = shape.id; this.selectedMeasure = null;
        this.gesture = { start: w, shape: { ...shape, points: [...shape.points] }, before: shape, resize, create: false };
        this.onSelection(shape, false); this.invalidate(); return;
      }
      this.selectedDrawing = this.selectedMeasure = null;
      this.onSelection(null, false);
    }
    const t = this.paused ? null : this.tokenAt(w.x, w.y);
    if (t) { this.selectedTokens.add(t.id); this.onSelection(null, false, 1); this.invalidate(); }
    this.drag = t
      ? { kind: 'token', token: t, originX: t.x, originY: t.y, startX: e.clientX, startY: e.clientY, prevX: t.x, prevY: t.y, camX: 0, camY: 0 }
      : null;
    if (!t && s && !this.paused) this.marquee = { start: w, end: w };
  }

  private pointerMove(e: PointerEvent): void {
    if (this.pingHold) {
      if (e.pointerId !== this.pingHold.pointerId || Math.hypot(e.clientX - this.pingHold.x, e.clientY - this.pingHold.y) > 4) {
        this.cancelPingHold();
      } else return;
    }
    this.hover = this.viewport.toWorld(e);
    if (this.drag?.kind === 'pan') {
      const d = this.drag;
      d.moved ||= Math.hypot(e.clientX - d.startX, e.clientY - d.startY) > 4;
      if (d.moved) {
        this.cam.x = d.camX + e.clientX - d.startX;
        this.cam.y = d.camY + e.clientY - d.startY;
      }
      this.hover = this.viewport.toWorld(e);
      this.invalidate();
      return;
    }
    this.updateCursor();
    if (this.rotation) {
      const token = this.state?.tokens.find(t => t.id === this.rotation?.tokenId && this.isMine(t));
      if (token && !this.paused && Math.hypot(this.hover.x - token.x, this.hover.y - token.y) > 0.001) {
        const angle = Math.atan2(this.hover.y - token.y, this.hover.x - token.x);
        this.rotation.angle = (this.rotation.before + (angle - this.rotation.startAngle) * 180 / Math.PI + 360) % 360;
      }
      this.invalidate(); return;
    }
    if (this.marquee || this.group) {
      if (this.marquee) this.marquee.end = this.hover;
      if (this.group) this.group.end = this.hover;
      this.invalidate(); return;
    }
    if (this.tool === 'draw') this.invalidate();
    const g = this.gesture;
    if (g && this.state && !this.paused) {
      const w = this.viewport.toWorld(e);
      if (g.shape) {
        if (g.before) g.shape = g.resize ? resizeDrawing(g.before, w.x, w.y) : translateDrawing(g.before, w.x - g.start.x, w.y - g.start.y);
        else if (g.shape.type === 'circle') g.shape.radius = Math.hypot(w.x - g.start.x, w.y - g.start.y);
        else if (g.shape.type === 'rect') { g.shape.x = Math.min(w.x, g.start.x); g.shape.y = Math.min(w.y, g.start.y); g.shape.width = Math.abs(w.x - g.start.x); g.shape.height = Math.abs(w.y - g.start.y); }
        else if (g.shape.type === 'line') g.shape.points = [g.start.x, g.start.y, w.x, w.y];
        else {
          const p = g.shape.points;
          if (Math.hypot(w.x - p[p.length - 2], w.y - p[p.length - 1]) * this.cam.scale > 2) {
            if (p.length >= 2048) g.shape.points = p.filter((_, i) => Math.floor(i / 2) % 2 === 0);
            g.shape.points.push(Math.round(w.x * 100) / 100, Math.round(w.y * 100) / 100);
          }
        }
      }
      if (g.measurement) {
        g.measurement = g.move ? { ...g.move, x1: g.move.x1 + w.x - g.start.x, y1: g.move.y1 + w.y - g.start.y,
          x2: g.move.x2 + w.x - g.start.x, y2: g.move.y2 + w.y - g.start.y } : { ...g.measurement, x2: w.x, y2: w.y };
        if (performance.now() - this.lastMeasureTick > 100) {
          this.lastMeasureTick = performance.now(); this.onMeasurement(g.measurement, false);
          g.published = true;
        }
      }
      this.invalidate(); return;
    }
    const d = this.drag;
    if (!d || !this.state) return;
    if (d.token && !this.paused) {
      const w = this.viewport.toWorld(e);
      const step = this.state.grid.pixelsPerCell / 2;
      const next = this.movementPosition(d.token,
        e.shiftKey ? w.x : Math.round(w.x / step) * step,
        e.shiftKey ? w.y : Math.round(w.y / step) * step);
      const nx = next.x, ny = next.y;
      if (nx !== d.token.x || ny !== d.token.y) {
        d.token.x = nx;
        d.token.y = ny;
        this.invalidateVision();
        this.sendTick(d, false);
      }
    }
    this.dirty = true;
  }

  private pointerUp(e: PointerEvent): void {
    this.cancelPingHold();
    if (this.canvas.hasPointerCapture(e.pointerId)) this.canvas.releasePointerCapture(e.pointerId);
    if (this.rotation) {
      const rotation = this.rotation; this.rotation = null;
      if (!this.paused && this.state?.tokens.some(t => t.id === rotation.tokenId && this.isMine(t))
        && rotation.angle !== rotation.before) this.onRotate(rotation.tokenId, rotation.angle);
      this.invalidate(); return;
    }
    if (this.drag?.kind === 'pan') {
      const d = this.drag;
      this.drag = null;
      const moved = d.moved || Math.hypot(e.clientX - d.startX, e.clientY - d.startY) > 4;
      if (moved) {
        this.cam.x = d.camX + e.clientX - d.startX;
        this.cam.y = d.camY + e.clientY - d.startY;
      } else {
        this.setTool('navigate');
        this.onSelectTool();
      }
      this.hover = this.viewport.toWorld(e);
      this.invalidate();
      return;
    }
    if (this.marquee) {
      const { start, end } = this.marquee; this.marquee = null;
      this.clearSelection();
      const left = Math.min(start.x, end.x), right = Math.max(start.x, end.x);
      const top = Math.min(start.y, end.y), bottom = Math.max(start.y, end.y);
      const inside = (x1: number, y1: number, x2: number, y2: number) => x1 >= left && y1 >= top && x2 <= right && y2 <= bottom;
      if (!this.paused && Math.hypot(end.x - start.x, end.y - start.y) * this.cam.scale > 3) {
        for (const o of this.state?.overlays ?? []) {
          if (ownsDrawing(o, this.playerId, this.campaignId) && inside(...drawingBounds(o))) this.selectedDrawings.add(o.id);
        }
        for (const t of this.state?.tokens ?? []) {
          const r = t.sizeTiles * (this.state?.grid.pixelsPerCell ?? 70) / 2;
          if (this.isMine(t) && inside(t.x - r, t.y - r, t.x + r, t.y + r)) this.selectedTokens.add(t.id);
        }
        for (const m of this.measurements) {
          if (m.ownerId === this.playerId && inside(...measurementBounds(m))) this.selectedMeasures.add(m.id);
        }
      }
      this.onSelection(null, this.selectedDrawings.size + this.selectedMeasures.size > 0,
        this.selectedDrawings.size + this.selectedMeasures.size + this.selectedTokens.size);
      this.invalidate(); return;
    }
    if (this.group) {
      const g = this.group; this.group = null;
      const dx = g.end.x - g.start.x, dy = g.end.y - g.start.y;
      if (!this.paused && (dx || dy)) {
        for (const o of g.shapes) {
          if (this.state?.overlays?.some(current => current.id === o.id && ownsDrawing(current, this.playerId, this.campaignId)))
            this.onDrawing('update', o.id, translateDrawing(o, dx, dy));
        }
        for (const t of g.tokens) {
          if (this.state?.tokens.some(current => current.id === t.id && this.isMine(current))) {
            const next = this.movementPosition(t, t.x + dx, t.y + dy);
            if (next.x !== t.x || next.y !== t.y)
              this.onMove({ tokenId: t.id, ...next, prevX: t.x, prevY: t.y });
          }
        }
        for (const m of g.measures) {
          if (this.measurements.some(current => current.id === m.id && current.ownerId === this.playerId))
            this.onMeasurement({ ...m, x1: m.x1 + dx, y1: m.y1 + dy, x2: m.x2 + dx, y2: m.y2 + dy }, false);
        }
      }
      this.invalidate(); return;
    }
    if (this.gesture) {
      const g = this.gesture; this.gesture = null;
      if (this.canvas.hasPointerCapture(e.pointerId)) this.canvas.releasePointerCapture(e.pointerId);
      if (!this.paused) {
        if (g.shape && (g.create || JSON.stringify(g.shape) !== JSON.stringify(g.before)))
          this.onDrawing(g.create ? 'create' : 'update', g.shape.id, g.shape);
        if (g.measurement) this.onMeasurement(g.measurement, false);
      }
      this.invalidate(); return;
    }
    const d = this.drag;
    this.drag = null;
    if (this.canvas.hasPointerCapture(e.pointerId)) this.canvas.releasePointerCapture(e.pointerId);
    if (d?.kind === 'token' && d.token) this.sendTick(d, true);
    if (d?.kind === 'token') this.invalidateVision();
  }

  /** Sends the current drag position, throttled during the drag and always flushed on release. */
  private sendTick(d: NonNullable<MapView['drag']>, final: boolean): void {
    const t = d.token;
    if (!t) return;
    const now = performance.now();
    if (!final && now - this.lastTick < MOVE_TICK_MS) return;
    if (t.x === d.prevX && t.y === d.prevY) return;
    this.lastTick = now;
    this.onMove({ tokenId: t.id, x: t.x, y: t.y, prevX: d.prevX, prevY: d.prevY });
    d.prevX = t.x;
    d.prevY = t.y;
  }

  private wheel(e: WheelEvent): void {
    this.cancelPingHold();
    e.preventDefault();
    const r = this.canvas.getBoundingClientRect();
    const px = e.clientX - r.left;
    const py = e.clientY - r.top;
    const factor = Math.exp(-e.deltaY * 0.0015);
    const next = Math.max(0.02, Math.min(8, this.cam.scale * factor));
    const k = next / this.cam.scale;
    this.cam.x = px - (px - this.cam.x) * k;
    this.cam.y = py - (py - this.cam.y) * k;
    this.cam.scale = next;
    this.hover = this.viewport.toWorld(e);
    this.invalidate();
  }

  private fogGridOf(s: GameState): Grid | null {
    const g = s.fogGrid ?? s.dmFog;
    return g ? { originX: g.originX, originY: g.originY, cellSize: g.cellSize, cols: g.cols, rows: g.rows } : null;
  }

  /**
   * Token lights follow reconciled token positions even after release while published light positions still lag.
   * When drawing (`shown`), they also follow the token's interpolated position.
   */
  private liveLights(s: GameState, shown = false): GameState['lights'] {
    const d = this.drag;
    const dragged = d?.kind === 'token' && d.token ? d.token : null;
    const tokens = new Map(s.tokens.map(t => [t.id, t]));
    return s.lights.map((l) => {
      const id = attachedLightTokenId(l.id);
      if (id === null) return l;
      const p = dragged?.id === id ? dragged : (shown ? this.shown.get(id) : undefined) ?? tokens.get(id);
      return p && (p.x !== l.x || p.y !== l.y) ? { ...l, x: p.x, y: p.y } : l;
    });
  }

  /** Interpolated draw positions for this frame; sets {@link moving} while any token is still gliding. */
  private updateShown(s: GameState): void {
    this.shown.clear();
    this.motion.animating = false;
    const now = performance.now();
    const d = this.drag;
    for (const t of s.tokens) {
      if (!this.smoothMovement || (d?.kind === 'token' && d.token?.id === t.id)) {
        this.motion.settle(t.id, t.x, t.y, now);
        this.shown.set(t.id, { x: t.x, y: t.y });
      } else {
        this.shown.set(t.id, this.motion.position(t.id, t.x, t.y, s.grid.pixelsPerCell, now));
      }
    }
    this.moving = this.motion.animating;
  }

  private lightPolygon(l: { id: string; x: number; y: number; range: number; castsShadows?: boolean }): Polygon {
    const castsShadows = l.castsShadows !== false;
    const key = `${l.id}:${l.x},${l.y},${l.range},${castsShadows}`;
    let p = this.lightPolys.get(key);
    if (!p) {
      // A token light changes position every frame while it moves; recompute its shadows only at a reduced rate.
      const recent = attachedLightTokenId(l.id) !== null && this.motionActive() ? this.movingPolys.get(l.id) : undefined;
      const now = performance.now();
      if (recent && recent.range === l.range && (recent.castsShadows !== false) === castsShadows
          && now - recent.time < HEAVY_MOVE_INTERVAL_MS) return recent.poly;
      if (this.lightPolys.size > 400) this.lightPolys.clear();
      p = computeVisibility(l.x, l.y, l.range, castsShadows ? this.segmentsCache : []);
      this.lightPolys.set(key, p);
      this.movingPolys.set(l.id, { time: now, range: l.range, castsShadows, poly: p });
    }
    return p;
  }

  /** True while a token is being dragged, gliding or awaiting its move acknowledgement. */
  private motionActive(): boolean {
    return this.moving || this.tentative();
  }

  /** Recomputes sight polygons, visible cells and queues explored cells. */
  private recomputeVision(s: GameState): void {
    this.fogVisibilityAreas = [];
    this.segmentsCache = blockingSegments(s.walls, s.doors);
    const ppc = s.grid.pixelsPerCell;
    const mine = s.tokens.filter((t) => this.isMine(t));
    const configuredSight = s.view?.actorSightTiles;
    const actorSightTiles = typeof configuredSight === 'number' && Number.isFinite(configuredSight)
      ? Math.max(1, Math.min(100, configuredSight)) : AMBIENT_SIGHT_TILES;
    const actorSights = new Map<string, Polygon>();
    this.sights = mine.map((token) => {
      const tiles = token.actorId ? Math.min(actorSightTiles, AMBIENT_SIGHT_TILES) : AMBIENT_SIGHT_TILES;
      const sight = computeVisibility(token.x, token.y, tiles * ppc, this.segmentsCache);
      if (token.actorId) actorSights.set(token.id, tiles === actorSightTiles ? sight
        : computeVisibility(token.x, token.y, actorSightTiles * ppc, this.segmentsCache));
      return { token, sight };
    });
    const grid = this.fogGridOf(s);
    this.fog.configure(grid);
    if (this.fog.dmControlled !== !!s.dmFog) {
      this.fog.dmControlled = !!s.dmFog;
      this.fog.bitmapDirty = true;
    }
    if (grid) {
      const dmControlled = !!s.dmFog;
      const dark = s.lighting.ambient < 0.5;
      const mineIds = new Set(mine.map((t) => t.id));
      // Lights attached to another player's token must not clear fog for this player.
      const revealsForMe = (id: string): boolean => {
        const tokenId = attachedLightTokenId(id);
        return tokenId === null || mineIds.has(tokenId);
      };
      const polygons = this.liveLights(s)
        .filter((l) => l.on && (dmControlled ? l.revealMode === 'WHILE_LIT' && revealsForMe(l.id) : dark))
        .map((l) => this.lightPolygon(l));
      if (dmControlled) {
        this.fogVisibilityAreas.push(...polygons.map((polygon) => ({ polygons: [polygon] })));
      } else if (dark) {
        this.fogVisibilityAreas.push(...this.sights.map(({ sight }) => ({ clip: sight, polygons })));
      } else {
        this.fogVisibilityAreas.push(...this.sights.map(({ sight }) => ({ polygons: [sight] })));
      }
      const exploredVisible = dmControlled
        ? cellsInPolygons(grid, polygons)
        : computeVisibleCells({
          grid,
          sources: this.sights.map((x) => ({ x: x.token.x, y: x.token.y, sight: x.sight })),
          // In the dark only lights show anything; the token itself emits no light.
          darkVisionRadius: dark ? 0 : null,
          lightPolygons: polygons,
        });
      const visible = dmControlled ? exploredVisible : exploredVisible.slice();
      for (const sight of actorSights.values()) {
        fillPolygonCells(grid, sight, visible);
        if (dark || dmControlled || !this.sights.some((source) => source.sight === sight)) {
          this.fogVisibilityAreas.push({ polygons: [sight] });
        }
      }
      if (this.fog.setVisible(visible, !dmControlled && !this.tentative(), exploredVisible)) this.onExplored();
    }
  }

  private frame(time: number): void {
    if (this.destroyed) return;
    requestAnimationFrame((t) => this.frame(t));
    if (document.hidden) {
      this.dirty = true;
      return;
    }
    const s = this.state;
    if (!s) return;
    const weatherActive = this.weatherEnabled && weatherKind(s.weather.type) !== 'none';
    const flickering = this.flickerEnabled && s.lighting.flicker !== false && (s.lights.some((l) => l.on && l.flicker)
      || (s.overlays ?? []).some((o) => o.emits && (o.flicker ?? 0) > 0));
    const sceneChanged = this.dirty;
    const otherAnimation = flickering || this.textureActive || this.pingActive || this.fog.animating || this.moving;
    const lightningActive = weatherActive && this.lightningEnabled && weatherKind(s.weather.type) === 'thunderstorm'
      && lightningFlash(this.serverNow() / 1000 + (s.weather.seed || 0), s.weather.lightningIntervalSeconds) > 0
      && flashStyle.opacity > 0;
    if (!sceneChanged && !weatherActive && !otherAnimation) return;
    const effectOnly = !sceneChanged && !this.moving && !this.pingActive && !this.fog.animating
      && (weatherActive || flickering || this.textureActive);
    const minFrameMs = this.lowResourceMode && effectOnly ? 1000 / 15 : MIN_FRAME_MS;
    if (time - this.lastFrame < minFrameMs) return;
    this.lastFrame = time;
    if (sceneChanged || otherAnimation || lightningActive) this.sceneCacheValid = false;
    const deferVision = this.visionDirty && this.motionActive() && time - this.lastVision < HEAVY_MOVE_INTERVAL_MS;
    if (this.visionDirty && !deferVision) {
      this.visionDirty = false;
      this.lastVision = time;
      this.recomputeVision(s);
    }
    // A deferred vision update needs another frame even if nothing else changes.
    this.dirty = deferVision;
    const useSceneCache = !sceneChanged && weatherActive && !otherAnimation && !lightningActive && this.sceneCacheValid;
    const cacheScene = weatherActive && !otherAnimation && !lightningActive;
    this.draw(s, useSceneCache, cacheScene);
  }

  private draw(s: GameState, useSceneCache = false, cacheScene = false): void {
    applyWeatherConfig(s.weather);
    this.updateShown(s);
    const ctx = this.ctx;
    const ppc = s.grid.pixelsPerCell;
    if (useSceneCache && this.sceneCache && this.sceneCacheValid) {
      ctx.setTransform(1, 0, 0, 1, 0, 0);
      ctx.drawImage(this.sceneCache, 0, 0);
      this.drawWeather(ctx, s);
      this.drawWeatherForeground(ctx, s);
      return;
    }
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.fillStyle = '#0b0d10';
    ctx.fillRect(0, 0, this.canvas.width, this.canvas.height);
    this.mapImages.draw(ctx, s);

    this.textureActive = this.animatedTextures && (s.overlays ?? []).some((o) => o.tile && (o.layers ?? []).some((l) => l[0] !== 0 || l[1] !== 0 || l[4] > 0));
    if (s.view?.showGrid === true) drawGrid(ctx, this.viewport, ppc, s.view?.gridOpacity ?? 0.08);
    if (s.view?.fogEnabled === false || !this.fog.grid) this.drawDoors(ctx, s);
    this.drawFloorOverlays(ctx, s);
    this.drawTokens(ctx, s, ppc);
    this.drawLighting(ctx, s, () => this.drawOverlays(ctx, s, false));
    this.drawOverlays(ctx, s, true);
    // Lightning is drawn below fog so it cannot reveal unexplored walls and windows.
    if (this.weatherEnabled && this.lightningEnabled && weatherKind(s.weather.type) === 'thunderstorm') {
      const flash = lightningFlash(this.serverNow() / 1000 + (s.weather.seed || 0), s.weather.lightningIntervalSeconds);
      if (flash > 0 && flashStyle.opacity > 0) {
        this.weather.fillExposure(ctx, s, flash * flashStyle.opacity, flashStyle.color);
      }
    }
    this.drawTexts(ctx, s);

    const seconds = this.serverNow() / 1000 + (s.weather.seed || 0);
    const kind = weatherKind(s.weather.type);
    const flash = this.weatherEnabled && this.lightningEnabled && kind === 'thunderstorm'
      ? lightningFlash(seconds, s.weather.lightningIntervalSeconds) : 0;
    if (cacheScene && flash <= 0 && this.canvas.width <= 3840 && this.canvas.height <= 2160) {
      if (!this.sceneCache) this.sceneCache = document.createElement('canvas');
      if (this.sceneCache.width !== this.canvas.width) this.sceneCache.width = this.canvas.width;
      if (this.sceneCache.height !== this.canvas.height) this.sceneCache.height = this.canvas.height;
      const cacheCtx = this.sceneCache.getContext('2d');
      if (cacheCtx) {
        cacheCtx.setTransform(1, 0, 0, 1, 0, 0);
        cacheCtx.clearRect(0, 0, this.canvas.width, this.canvas.height);
        cacheCtx.drawImage(this.canvas, 0, 0);
        this.sceneCacheValid = true;
      }
    } else {
      this.sceneCacheValid = false;
    }
    this.drawWeather(ctx, s, seconds);
    this.drawWeatherForeground(ctx, s);
  }

  private drawWeatherForeground(ctx: CanvasRenderingContext2D, s: GameState): void {
    // Weather leaves the context in screen space; door badges draw in world space.
    this.viewport.world(ctx);
    this.drawFog(ctx, s);
    if (s.view?.fogEnabled !== false && this.fog.grid) this.drawDoors(ctx, s);
    this.drawPings(ctx, s);
    this.drawToolAnnotations(ctx, s);
  }

  private drawWeather(ctx: CanvasRenderingContext2D, s: GameState, seconds = this.serverNow() / 1000 + (s.weather.seed || 0)): void {
    this.weather.draw(ctx, s, seconds, this.weatherEnabled, this.maxParticles);
  }

  private drawToolAnnotations(ctx: CanvasRenderingContext2D, s: GameState): void {
    ctx.save();
    this.viewport.world(ctx);
    if (this.gesture?.shape) this.drawOverlay(ctx, this.gesture.shape, s.grid.pixelsPerCell);
    const selected = this.gesture?.create ? null : this.gesture?.shape ?? s.overlays?.find(o => o.id === this.selectedDrawing);
    if (selected) {
      const [x, y, right, bottom] = drawingBounds(selected);
      ctx.strokeStyle = '#eeeeee'; ctx.lineWidth = 1.5 / this.cam.scale;
      ctx.setLineDash([5 / this.cam.scale, 4 / this.cam.scale]);
      ctx.strokeRect(x, y, right - x, bottom - y); ctx.setLineDash([]);
      ctx.fillStyle = '#eeeeee'; ctx.fillRect(right - 4 / this.cam.scale, bottom - 4 / this.cam.scale, 8 / this.cam.scale, 8 / this.cam.scale);
    }
    ctx.strokeStyle = '#80d8ff'; ctx.lineWidth = 1 / this.cam.scale;
    for (const o of s.overlays ?? []) {
      if (this.selectedDrawings.has(o.id) && ownsDrawing(o, this.playerId, this.campaignId)) {
        const [x, y, r, b] = drawingBounds(o); ctx.strokeRect(x, y, r - x, b - y);
      }
    }
    for (const t of s.tokens) {
      if (this.selectedTokens.has(t.id) && this.isMine(t)) {
        drawTokenSelection(ctx, t, s.grid.pixelsPerCell, !this.paused, this.cam.scale, this.rotation);
      }
    }
    if (this.showResources && this.resources.size > 0) {
      drawOwnTokenResources(ctx, s, this.resources, { shown: this.shown, scale: this.cam.scale, isMine: (t) => this.isMine(t) });
    }
    if (this.marquee) {
      const { start, end } = this.marquee;
      ctx.fillStyle = '#80d8ff18'; ctx.fillRect(start.x, start.y, end.x - start.x, end.y - start.y);
      ctx.strokeRect(start.x, start.y, end.x - start.x, end.y - start.y);
    }
    if (this.group) {
      const g = this.group, dx = g.end.x - g.start.x, dy = g.end.y - g.start.y;
      for (const o of g.shapes) this.drawOverlay(ctx, translateDrawing(o, dx, dy), s.grid.pixelsPerCell);
      for (const t of g.tokens) {
        drawTokenSelection(ctx, { ...t, ...this.movementPosition(t, t.x + dx, t.y + dy) }, s.grid.pixelsPerCell, false, this.cam.scale, this.rotation);
      }
      for (const m of g.measures) {
        measurementPath(ctx, { ...m, x1: m.x1 + dx, y1: m.y1 + dy, x2: m.x2 + dx, y2: m.y2 + dy }); ctx.stroke();
      }
    }
    if (this.hover && this.tool === 'draw' && !this.paused && (this.drawMode === 'brush' || this.drawMode === 'pen')) {
      const radius = (this.drawMode === 'pen' ? s.penWidthCells ?? 0.06 : this.style.size) * s.grid.pixelsPerCell / 2;
      ctx.beginPath(); ctx.arc(this.hover.x, this.hover.y, radius, 0, Math.PI * 2);
      ctx.strokeStyle = '#000a'; ctx.lineWidth = 3 / this.cam.scale; ctx.stroke();
      ctx.strokeStyle = '#fffd'; ctx.lineWidth = 1 / this.cam.scale; ctx.stroke();
    }
    this.drawMoveLine(ctx, s.grid.pixelsPerCell);
    const measures = [...this.measurements.filter(m => m.id !== this.gesture?.measurement?.id)];
    if (this.gesture?.measurement) measures.push(this.gesture.measurement);
    for (const m of measures) {
      const color = m.color ?? '#80d8ff';
      ctx.strokeStyle = m.id === this.selectedMeasure || this.selectedMeasures.has(m.id) ? '#fff' : color;
      ctx.fillStyle = `${color}22`; ctx.lineWidth = 2 / this.cam.scale;
      measurementPath(ctx, m);
      if (m.kind !== 'distance') ctx.fill();
      ctx.stroke();
      const label = measurementLabel(m, s.grid.pixelsPerCell);
      ctx.font = `${12 / this.cam.scale}px system-ui`;
      const width = ctx.measureText(label).width;
      ctx.fillStyle = '#151a20e8'; ctx.fillRect(m.x2 - 5 / this.cam.scale, m.y2 - 22 / this.cam.scale, width + 10 / this.cam.scale, 20 / this.cam.scale);
      ctx.fillStyle = '#fff'; ctx.fillText(label, m.x2, m.y2 - 8 / this.cam.scale);
      if (m.ownerId === this.playerId && m.id !== this.gesture?.measurement?.id) {
        const x = m.x2 + 12 / this.cam.scale, y = m.y2 + 12 / this.cam.scale, r = 8 / this.cam.scale;
        ctx.fillStyle = '#151a2099'; ctx.fillRect(x - r, y - r, r * 2, r * 2);
        ctx.strokeStyle = '#cbd5e1aa'; ctx.lineWidth = 1.2 / this.cam.scale;
        ctx.beginPath(); ctx.moveTo(x - r / 3, y - r / 3); ctx.lineTo(x + r / 3, y + r / 3);
        ctx.moveTo(x + r / 3, y - r / 3); ctx.lineTo(x - r / 3, y + r / 3); ctx.stroke();
      }
    }
    ctx.restore();
  }

  /** Dashed ruler from where the dragged token started to its current position. */
  private drawMoveLine(ctx: CanvasRenderingContext2D, ppc: number): void {
    const d = this.drag, t = d?.token;
    if (!this.showMoveLine || d?.kind !== 'token' || !t || d.originX === undefined || d.originY === undefined) return;
    if (t.x === d.originX && t.y === d.originY) return;
    const m: Measurement = { id: '', ownerId: this.playerId, kind: 'distance', color: this.measurementColor, x1: d.originX, y1: d.originY, x2: t.x, y2: t.y };
    const k = 1 / this.cam.scale;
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

  private drawDoors(ctx: CanvasRenderingContext2D, s: GameState): void {
    for (const d of s.doors) {
      if (!this.portalVisible(d, s)) continue;
      const window = (d.kind ?? '').toLowerCase() === 'window';
      this.drawBadge(ctx, (d.x1 + d.x2) / 2, (d.y1 + d.y2) / 2, '#dddddd', window, d.open);
    }
  }

  private portalVisible(d: Door, s: GameState): boolean {
    if (s.view?.fogEnabled === false || !this.fog.grid) return true;
    return this.fog.hasUncoveredCircle((d.x1 + d.x2) / 2, (d.y1 + d.y2) / 2, 12 / this.cam.scale);
  }

  private drawBadge(ctx: CanvasRenderingContext2D, cx: number, cy: number, color: string, window: boolean, open: boolean): void {
    drawDoorBadge(ctx, this.cam.scale, cx, cy, color, window, open);
  }

  private drawTokens(ctx: CanvasRenderingContext2D, s: GameState, ppc: number): void {
    drawTokens(ctx, s, ppc, { images: this.images, fog: this.fog, shown: this.shown, rotation: this.rotation,
      fogOn: this.fog.grid !== null && this.state?.view?.fogEnabled !== false, scale: this.cam.scale,
      isMine: (t) => this.isMine(t) });
  }
  private drawFloorOverlays(ctx: CanvasRenderingContext2D, s: GameState): void {
    this.overlays.drawFloor(ctx, s);
  }

  private drawOverlays(ctx: CanvasRenderingContext2D, s: GameState, emitting: boolean): void {
    this.overlays.drawAbove(ctx, s, emitting);
  }

  private drawOverlay(ctx: CanvasRenderingContext2D, o: Overlay, ppc: number): void {
    this.overlays.draw(ctx, o, ppc);
  }

  private drawTexts(ctx: CanvasRenderingContext2D, s: GameState): void {
    drawTexts(ctx, s);
  }

  private drawLighting(ctx: CanvasRenderingContext2D, s: GameState, afterAmbient: () => void): void {
    this.lighting.draw(ctx, s, { lights: this.liveLights(s, true), lightPolygon: (l) => this.lightPolygon(l),
      motionActive: () => this.motionActive(), afterAmbient });
  }

  protected punchShapeLight(c: CanvasRenderingContext2D, o: Overlay, range: number, strength: number): void {
    this.lighting.punchShapeLight(c, o, range, strength);
  }

  private drawPings(ctx: CanvasRenderingContext2D, s: GameState): void {
    this.pingActive = drawPings(ctx, s, this.viewport, this.serverNow());
  }

  private drawFog(ctx: CanvasRenderingContext2D, s: GameState): void {
    drawFog(ctx, s, this.viewport, this.fog, this.fogVisibilityAreas);
  }
}
