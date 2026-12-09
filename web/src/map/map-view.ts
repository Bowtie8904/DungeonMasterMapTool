import { FogState } from '../fogstate';
import { TokenMotion } from '../motion';
import type { Door, GameState, Measurement, Overlay, Token } from '../protocol';
import type { TokenResources } from '../token-resources';
import type { DrawingStyle, DrawMode, MapTool } from '../tools';
import { UI_SCALE_EVENT } from '../ui-scale';
import type { Polygon } from '../vision';
import { applyWeatherConfig, flashStyle, lightningFlash, weatherKind } from '../weather';
import { Camera, Viewport } from './camera';
import { ImageCache } from './image-cache';
import type { LoadProgress } from './load-progress';
import { MapInput, MoveCommit } from './input';
import { drawToolAnnotations } from './layers/annotations';
import { doorVisible, drawDoorBadge } from './layers/doors';
import { drawLightButton, lightButtonVisible, switchableLights } from './layers/light-buttons';
import { drawFog } from './layers/fog';
import { drawGrid } from './layers/grid';
import { LightingLayer } from './layers/lighting';
import { MapImageLayer } from './layers/map-images';
import { OverlayLayer } from './layers/overlays';
import { drawPings } from './layers/pings';
import { drawTexts } from './layers/texts';
import { drawOwnTokenResources, drawTokens } from './layers/tokens';
import { WeatherLayer } from './layers/weather';
import { HEAVY_MOVE_INTERVAL_MS, MIN_FRAME_MS } from './timing';
import { lightsSeenBy, liveLights, MapVision } from './vision';

/**
 * The player's map canvas. It owns the state and settings, schedules frames and draws the layers in order; pointer
 * and keyboard handling live in {@link MapInput}, sight and fog in {@link MapVision} and each drawn layer in layers/.
 */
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
  onUndo: () => void = () => {};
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
  serverNow: () => number = () => Date.now();
  onMove: (m: MoveCommit) => void = () => {};
  onPortal: (id: string) => void = () => {};
  onLight: (id: string) => void = () => {};
  /** Which map buttons this player shows (Settings; L toggles the light buttons). */
  showDoors = true;
  showWindows = true;
  showLights = true;
  onRotate: (tokenId: string, rotationDeg: number) => void = () => {};
  onOpenActor: (actorId: string) => void = () => {};
  onTokenContext: (token: Token, screenX: number, screenY: number) => boolean = () => false;
  /** Fired (throttled by the caller) when new explored cells exist. */
  onExplored: () => void = () => {};

  /** Own-token HUD (HP, Stress, Armor, Hope) keyed by actor id; empty or hidden when the player turned it off. */
  private resources = new Map<string, TokenResources>();
  private showResources = false;
  private readonly motion = new TokenMotion();
  /** Positions tokens are drawn at this frame (interpolated); hit-testing and vision use the real positions. */
  private shown = new Map<string, { x: number; y: number }>();
  private moving = false;
  private destroyed = false;
  private resizeObserver: ResizeObserver;
  private ctx: CanvasRenderingContext2D;
  private sceneCache: HTMLCanvasElement | null = null;
  private sceneCacheValid = false;
  private textureActive = false;
  private pingActive = false;
  private dirty = true;
  private visionDirty = true;
  private inFlight = 0;
  private lastFrame = 0;
  private lastVision = 0;
  private fitted = '';
  private readonly viewport: Viewport;
  private readonly input: MapInput;
  private readonly images = new ImageCache(() => {
    this.mapImages.invalidate();
    this.dirty = true;
  });
  private readonly mapImages: MapImageLayer;
  private readonly overlays: OverlayLayer;
  private readonly weather: WeatherLayer;
  private readonly lighting: LightingLayer;
  private readonly vision = new MapVision();

  constructor(private canvas: HTMLCanvasElement) {
    this.viewport = new Viewport(canvas);
    this.input = new MapInput(this, this.viewport, () => this.destroyed, () => { this.dirty = true; });
    this.mapImages = new MapImageLayer(this.viewport, this.images);
    this.overlays = new OverlayLayer(this.viewport, this.images,
      { animatedTextures: () => this.animatedTextures, serverNow: () => this.serverNow() });
    this.weather = new WeatherLayer(this.viewport);
    this.lighting = new LightingLayer(this.viewport, this.weather, this);
    this.ctx = canvas.getContext('2d')!;
    canvas.style.touchAction = 'none';
    canvas.tabIndex = 0;
    this.input.attach();
    this.resizeObserver = new ResizeObserver(() => this.resize());
    this.resizeObserver.observe(canvas);
    // Labels, handles and badges are drawn at the UI's size, so a new UI zoom redraws them.
    this.win.addEventListener(UI_SCALE_EVENT, this.uiScaleChanged);
    this.resize();
    requestAnimationFrame((t) => this.frame(t));
  }

  // Internal state the interaction tests read by name.
  private get cam(): Camera { return this.viewport.cam; }
  private set cam(cam: Camera) { this.viewport.cam = cam; }
  protected get dpr(): number { return this.viewport.dpr; }
  private get drag(): MapInput['drag'] { return this.input.drag; }
  private get rotation(): MapInput['rotation'] { return this.input.rotation; }
  protected get group(): MapInput['group'] { return this.input.group; }
  private get selectedTokens(): Set<string> { return this.input.selectedTokens; }
  protected get selectedDrawings(): Set<string> { return this.input.selectedDrawings; }
  protected get selectedMeasures(): Set<string> { return this.input.selectedMeasures; }
  protected get selectedDrawing(): string | null { return this.input.selectedDrawing; }
  private get glowCache(): LightingLayer['glowCache'] { return this.lighting.glowCache; }
  protected get sights(): MapVision['sights'] { return this.vision.sights; }
  protected get movingPolys(): MapVision['movingPolys'] { return this.vision.movingPolys; }

  /** Counts the bytes of the map's image downloads in {@code progress} (the player page's map loading screen). */
  trackImageLoads(progress: LoadProgress): void {
    this.images.progress = progress;
  }

  setTokenResources(show: boolean, values: Map<string, TokenResources>): void {
    this.showResources = show;
    this.resources = values;
    this.invalidate();
  }

  /** The window whose UI zoom the map follows (kept, so `destroy` removes the listener from the same one). */
  private readonly win = window;
  private readonly uiScaleChanged = (): void => this.invalidate();

  invalidate(): void {
    if (this.paused) this.input.cancelPingHold();
    this.dirty = true;
    this.sceneCacheValid = false;
    this.input.updateCursor();
  }

  setLowResourceMode(enabled: boolean): void {
    if (this.lowResourceMode === enabled) return;
    this.lowResourceMode = enabled;
    this.resize();
  }

  destroy(): void {
    this.input.cancelPingHold();
    this.destroyed = true;
    this.resizeObserver.disconnect();
    this.win.removeEventListener(UI_SCALE_EVENT, this.uiScaleChanged);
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
    if (!state || state.paused || state.mapId !== this.state?.mapId || state.levelId !== this.state?.levelId) this.input.cancelPingHold();
    if (state && this.state && (state.mapId !== this.state.mapId || state.levelId !== this.state.levelId)) {
      this.input.reset();
      this.measurements = [];
      this.onSelection(null, false);
      this.motion.retain();
    }
    if (state) this.motion.retain(new Set(state.tokens.map((t) => t.id)));
    this.input.syncState(state);
    this.state = state;
    if (state) {
      const key = `${state.mapId}/${state.levelId}`;
      if (key !== this.fitted) {
        this.fitted = key;
        this.viewport.fit(state.images);
      }
    }
    this.vision.clearLights();
    this.lighting.resetTint();
    this.invalidateVision();
  }

  setTool(tool: MapTool): void {
    this.input.toolChanging(tool);
    this.tool = tool;
    this.invalidate();
  }

  editStyle(): void {
    this.input.editStyle();
  }

  refreshSelection(): void {
    this.input.refreshSelection();
  }

  deleteSelection(): void {
    this.input.deleteSelection();
  }

  setMeasurements(items: Measurement[]): void {
    this.measurements = items;
    this.input.measurementsChanged(items);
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

  private tentative(): boolean {
    return this.inFlight > 0 || this.drag?.kind === 'token';
  }

  /** True while a token is being dragged, gliding or awaiting its move acknowledgement. */
  private motionActive(): boolean {
    return this.moving || this.tentative();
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

  protected movementPosition(token: Token, x: number, y: number): { x: number; y: number } {
    return this.input.movementPosition(token, x, y);
  }

  protected portalAt(x: number, y: number): Door | undefined {
    return this.input.portalAt(x, y);
  }

  /**
   * The lights this player sees, with token lights at their tokens' current (or, with {@code shown}, drawn) positions.
   * Owner-only lights of other players' tokens are left out.
   */
  private liveLights(s: GameState, shown = false): GameState['lights'] {
    const d = this.drag;
    const seen = { ...s, lights: lightsSeenBy(s, (t) => this.isMine(t)) };
    return liveLights(seen, d?.kind === 'token' && d.token ? d.token : null, shown ? this.shown : undefined);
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
    return this.vision.lightPolygon(l, this.motionActive());
  }

  private recomputeVision(s: GameState): void {
    this.vision.recompute(s, { fog: this.fog, isMine: (t) => this.isMine(t), lights: this.liveLights(s),
      tentative: this.tentative(), onExplored: () => this.onExplored() }, (l) => this.lightPolygon(l));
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
    const flickering = this.flickerEnabled && s.lighting.flicker !== false && (this.liveLights(s).some((l) => l.on && l.flicker)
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

  /**
   * Draws the layers bottom to top. While only weather animates, the scene below the weather is cached and redrawn
   * from that cache.
   */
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
    if (cacheScene && flash <= 0 && this.canvas.width <= 3840 && this.canvas.height <= 2160) this.cacheScene();
    else this.sceneCacheValid = false;
    this.drawWeather(ctx, s, seconds);
    this.drawWeatherForeground(ctx, s);
  }

  private cacheScene(): void {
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
  }

  private drawWeatherForeground(ctx: CanvasRenderingContext2D, s: GameState): void {
    // Weather leaves the context in screen space; door badges draw in world space.
    this.viewport.world(ctx);
    this.drawFog(ctx, s);
    if (s.view?.fogEnabled !== false && this.fog.grid) this.drawDoors(ctx, s);
    // Light buttons stay out of the cached scene so hovering one redraws it.
    this.drawLightButtons(ctx, s);
    this.drawPings(ctx, s);
    this.drawToolAnnotations(ctx, s);
  }

  private drawWeather(ctx: CanvasRenderingContext2D, s: GameState, seconds = this.serverNow() / 1000 + (s.weather.seed || 0)): void {
    this.weather.draw(ctx, s, seconds, this.weatherEnabled, this.maxParticles);
  }

  private drawToolAnnotations(ctx: CanvasRenderingContext2D, s: GameState): void {
    drawToolAnnotations(ctx, s, this, { viewport: this.viewport, input: this.input, overlays: this.overlays,
      drawResources: (c) => {
        if (!this.showResources || this.resources.size === 0) return;
        drawOwnTokenResources(c, s, this.resources, { shown: this.shown, scale: this.viewport.screenScale, isMine: (t) => this.isMine(t) });
      } });
  }

  private drawDoors(ctx: CanvasRenderingContext2D, s: GameState): void {
    const hovered = this.input.hoveredPortalId();
    for (const d of s.doors) {
      if (!this.input.portalShown(d) || !doorVisible(d, s, this.fog, this.viewport.screenScale)) continue;
      const window = (d.kind ?? '').toLowerCase() === 'window';
      this.drawBadge(ctx, (d.x1 + d.x2) / 2, (d.y1 + d.y2) / 2, '#dddddd', window, d.open, d.id === hovered);
    }
  }

  /** The switchable map lights' buttons, the hovered one emphasized. */
  private drawLightButtons(ctx: CanvasRenderingContext2D, s: GameState): void {
    if (!this.showLights) return;
    const hovered = this.input.hoveredLightId();
    for (const l of switchableLights(s)) {
      if (lightButtonVisible(l, s, this.fog, this.viewport.screenScale)) drawLightButton(ctx, this.viewport.screenScale, l, l.id === hovered);
    }
  }

  private drawBadge(ctx: CanvasRenderingContext2D, cx: number, cy: number, color: string, window: boolean, open: boolean,
    hovered = false): void {
    drawDoorBadge(ctx, this.viewport.screenScale, cx, cy, color, window, open, hovered);
  }

  private drawTokens(ctx: CanvasRenderingContext2D, s: GameState, ppc: number): void {
    drawTokens(ctx, s, ppc, { images: this.images, fog: this.fog, shown: this.shown, rotation: this.rotation,
      fogOn: this.fog.grid !== null && this.state?.view?.fogEnabled !== false, scale: this.viewport.screenScale,
      isMine: (t) => this.isMine(t) });
  }

  private drawFloorOverlays(ctx: CanvasRenderingContext2D, s: GameState): void {
    this.overlays.drawFloor(ctx, s);
  }

  private drawOverlays(ctx: CanvasRenderingContext2D, s: GameState, emitting: boolean): void {
    this.overlays.drawAbove(ctx, s, emitting);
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
    drawFog(ctx, s, this.viewport, this.fog, this.vision.fogVisibilityAreas);
  }
}
