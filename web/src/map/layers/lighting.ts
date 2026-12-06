import { base64ToBytes, bitsToFlags } from '../../bitset';
import { flickerAmount } from '../../flicker';
import {
  LIGHT_FALLOFF_STOPS, lightActive, lightFalloff, lightMapScaleFor, rasterLightTint, rasterShapeGlow, TintEnvironment, TintScratch,
} from '../../lighting';
import type { GameState, IndoorData, Overlay } from '../../protocol';
import type { Grid, Polygon } from '../../vision';
import { flashStyle, lightningFlash, weatherKind } from '../../weather';
import type { Viewport } from '../camera';
import { parseCssColor, withAlpha } from '../colors';
import { MIN_FRAME_MS, HEAVY_MOVE_INTERVAL_MS } from '../timing';
import { paintShape } from './overlays';
import type { WeatherLayer } from './weather';

type Light = GameState['lights'][number];

/** The browser-local lighting switches of the view. */
export interface LightingSettings {
  readonly simpleLighting: boolean;
  readonly lowResourceMode: boolean;
  readonly flickerEnabled: boolean;
  readonly weatherEnabled: boolean;
  readonly lightningEnabled: boolean;
  serverNow(): number;
}

/** What one lighting pass needs from the view. */
export interface LightingFrame {
  /** Lights at their drawn (interpolated) positions. */
  lights: GameState['lights'];
  lightPolygon(l: Light): Polygon;
  /** True while a token moves, so the light tint may be reused for a few frames. */
  motionActive(): boolean;
  /** Draws what sits above the ambient darkness but below the light tint. */
  afterAmbient(): void;
}

interface IndoorMaps {
  key: string;
  src: IndoorData;
  ambient: HTMLCanvasElement;
  inside: HTMLCanvasElement;
  flags: Uint8Array;
}

/** Inputs shared by the steps of one lighting pass. */
interface LightingPass {
  s: GameState;
  frame: LightingFrame;
  darkness: number;
  ind: IndoorData | null;
  indoorMaps: IndoorMaps | null;
  environment: TintEnvironment;
  lights: GameState['lights'];
  emitters: Overlay[];
  /** Device pixels per light-map pixel, and the light-map size. */
  px: number;
  bw: number;
  bh: number;
}

/**
 * Blur of the light cutout and tint in light-map pixels, so shadow edges become gradients like the soft fog edge
 * instead of the staircase of the coarse light map. Browsers without canvas filters draw the hard edges.
 */
const LIGHT_EDGE_BLUR = 1;
/** Extra light-map pixels around the screen, so the blur reads real light at the screen border. */
const LIGHT_EDGE_PAD = Math.ceil(LIGHT_EDGE_BLUR * 3);

/** Ambient darkness with light punched out of it, bright light cores and the coloured light tint. */
export class LightingLayer {
  /** Low-resolution ambient light map, upscaled with smoothing like the desktop light map. */
  private readonly light: HTMLCanvasElement = document.createElement('canvas');
  /** Additive accumulation of light punches at light-map resolution, padded by LIGHT_EDGE_PAD on every side. */
  private readonly lightAccum: HTMLCanvasElement = document.createElement('canvas');
  /** Raw light tint, padded by LIGHT_EDGE_PAD on every side. */
  private readonly lightTintRaw: HTMLCanvasElement = document.createElement('canvas');
  /** Blurred light tint at light-map size. */
  private readonly lightTint: HTMLCanvasElement = document.createElement('canvas');
  private readonly tintScratch: TintScratch = { size: 0, total: new Float32Array(0), red: new Float32Array(0), green: new Float32Array(0), blue: new Float32Array(0) };
  private tintKey = '';
  private tintTime = 0;
  private indoorCache: IndoorMaps | null = null;
  /** Glow masks of emitting shapes by overlay id. */
  readonly glowCache = new Map<string, { key: string; canvas: HTMLCanvasElement; grid: Grid }>();

  constructor(private readonly viewport: Viewport, private readonly weather: WeatherLayer,
    private readonly settings: LightingSettings) {}

  /** Forgets the cached light tint, so the next pass rasterises it again. */
  resetTint(): void {
    this.tintKey = '';
  }

  /** How much a flickering light is dimmed right now (0 = steady). */
  flickerOf(s: GameState, l: { id: string; flicker?: { strength: number; speed: number } }): number {
    if (!l.flicker || s.lighting.flicker === false || !this.settings.flickerEnabled) return 0;
    const step = 1000 / 30;
    const now = Math.floor(this.settings.serverNow() / step) * step;
    return flickerAmount(l.id, l.flicker.strength, l.flicker.speed, now);
  }

  draw(ctx: CanvasRenderingContext2D, s: GameState, frame: LightingFrame): void {
    const darkness = 1 - Math.max(0, Math.min(1, s.lighting.ambient));
    const ind = s.indoor && s.indoor.lighting !== false ? s.indoor : null;
    const tint = s.lighting.tint ?? [0.1, 0.12, 0.2];
    const indoorMaps = ind ? this.indoorMaps(ind, darkness, tint) : null;
    const environment: TintEnvironment = {
      night: String(s.lighting.timeOfDay ?? 'NIGHT').toUpperCase() === 'NIGHT',
      darkness,
      indoor: ind && indoorMaps ? { grid: ind, inside: indoorMaps.flags, darkness: ind.nightDarkness } : undefined,
    };
    const lights = frame.lights.filter((l) => l.on && l.range > 0 && lightActive(environment, l.x, l.y));
    const emitters = (s.overlays ?? []).filter((o) => o.emits && (o.lightStrength ?? 0) > 0);
    const indoorDark = ind ? ind.nightDarkness : 0;
    if (darkness <= 0.01 && indoorDark <= 0.01 && lights.length === 0 && emitters.length === 0) {
      frame.afterAmbient();
      return;
    }
    // Like the desktop light map: a coarse buffer that is upscaled with smoothing, which softens shadow and
    // window edges into gradients and keeps the per-frame fill cost independent of the screen resolution.
    const { canvas, dpr } = this.viewport;
    const mapScale = lightMapScaleFor(this.viewport.width, this.viewport.height, this.settings.lowResourceMode,
      s.lighting.lightMapScale, s.lighting.lightMapMaxPixels);
    const px = mapScale * dpr;
    const bw = Math.max(1, Math.ceil(canvas.width / px));
    const bh = Math.max(1, Math.ceil(canvas.height / px));
    const pass: LightingPass = { s, frame, darkness, ind, indoorMaps, environment, lights, emitters, px, bw, bh };
    this.drawAmbientMap(pass, tint);
    this.subtractLight(pass);
    this.liftLightning(pass);
    const showLights = !((darkness < 0.01 && !ind) || lights.length === 0);
    // The desktop bright core is additive and sits under the ambient multiply and under every effect.
    if (showLights) this.drawBrightCores(ctx, pass);
    ctx.save();
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.globalCompositeOperation = 'multiply';
    ctx.imageSmoothingEnabled = true;
    ctx.drawImage(this.light, 0, 0, bw * px, bh * px);
    ctx.restore();
    // Like the desktop effects layer, non-emitting effects sit above the ambient darkness but below the glow.
    frame.afterAmbient();
    const tintStrength = Math.max(0, s.lighting.lightTint ?? 0.05);
    if (!showLights || tintStrength <= 0) return;
    this.drawTint(ctx, pass, tintStrength);
  }

  /** Fills the light map with the ambient tint, plus the per-cell indoor ambient of enclosed rooms. */
  private drawAmbientMap(pass: LightingPass, tint: number[]): void {
    const { darkness, ind, indoorMaps, bw, bh, px } = pass;
    resize(this.light, bw, bh);
    resize(this.lightAccum, bw + 2 * LIGHT_EDGE_PAD, bh + 2 * LIGHT_EDGE_PAD);
    const g = this.light.getContext('2d')!;
    g.setTransform(1, 0, 0, 1, 0, 0);
    g.globalCompositeOperation = 'source-over';
    g.clearRect(0, 0, bw, bh);
    // Multiply tint like the desktop ambient layer: 1 - dark + dark * presetTint per channel.
    const ch = (t: number): number => Math.round(255 * Math.max(0, Math.min(1, 1 - darkness + darkness * t)));
    g.fillStyle = `rgb(${ch(tint[0])},${ch(tint[1])},${ch(tint[2])})`;
    g.fillRect(0, 0, bw, bh);
    if (ind && indoorMaps) {
      this.viewport.world(g, px);
      g.imageSmoothingEnabled = true;
      g.drawImage(indoorMaps.ambient, ind.originX, ind.originY, ind.cols * ind.cellSize, ind.rows * ind.cellSize);
    }
  }

  /**
   * Accumulates light additively (alpha sums and clamps at 1) like the desktop lit buffer, so overlapping lights
   * blend smoothly instead of compounding multiplicatively, and removes it from the ambient map.
   */
  private subtractLight(pass: LightingPass): void {
    const { ind, indoorMaps, px } = pass;
    const t2 = this.lightAccum.getContext('2d')!;
    t2.setTransform(1, 0, 0, 1, 0, 0);
    t2.globalCompositeOperation = 'source-over';
    t2.clearRect(0, 0, this.lightAccum.width, this.lightAccum.height);
    t2.globalCompositeOperation = 'lighter';
    this.viewport.world(t2, px);
    const w = t2.getTransform();
    t2.setTransform(w.a, w.b, w.c, w.d, w.e + LIGHT_EDGE_PAD, w.f + LIGHT_EDGE_PAD);
    this.drawPunches(t2, pass);
    if (indoorMaps && ind) {
      // Lights only work inside rooms while the preset itself is not night.
      t2.globalCompositeOperation = 'destination-in';
      t2.imageSmoothingEnabled = false;
      t2.drawImage(indoorMaps.inside, ind.originX, ind.originY, ind.cols * ind.cellSize, ind.rows * ind.cellSize);
    }
    t2.globalCompositeOperation = 'source-over';
    const g = this.light.getContext('2d')!;
    g.setTransform(1, 0, 0, 1, 0, 0);
    g.globalCompositeOperation = 'destination-out';
    g.filter = `blur(${LIGHT_EDGE_BLUR}px)`;
    g.drawImage(this.lightAccum, -LIGHT_EDGE_PAD, -LIGHT_EDGE_PAD);
    g.filter = 'none';
    g.globalCompositeOperation = 'source-over';
  }

  private drawPunches(c: CanvasRenderingContext2D, pass: LightingPass): void {
    const { s, frame } = pass;
    for (const l of pass.lights) {
      const f = this.flickerOf(s, l);
      const strength = (0.35 + 0.65 * Math.min(1, Math.max(0, l.brightness))) * (1 - 0.6 * f);
      this.punchLight(c, l.x, l.y, l.range * (1 - 0.25 * f), strength, frame.lightPolygon(l));
    }
    const ppc = s.grid.pixelsPerCell;
    const seconds = Math.floor(this.settings.serverNow() / MIN_FRAME_MS) * MIN_FRAME_MS;
    for (const o of pass.emitters) {
      const f = this.settings.flickerEnabled && s.lighting.flicker !== false && (o.flicker ?? 0) > 0
        ? flickerAmount(o.id, o.flicker ?? 0, o.flickerSpeed ?? 1, seconds)
        : 0;
      const strength = Math.min(1, (o.lightStrength ?? 0) * (1 - 0.6 * f));
      const range = (o.lightRange ?? 0) * ppc * (1 - 0.25 * f);
      this.punchShapeLight(c, o, range, strength);
    }
  }

  /** Lightning lifts the ambient darkness where it is exposed (outdoors, and indoors through open apertures). */
  private liftLightning(pass: LightingPass): void {
    const { s, px } = pass;
    const settings = this.settings;
    if (!settings.weatherEnabled || !settings.lightningEnabled || weatherKind(s.weather.type) !== 'thunderstorm'
      || flashStyle.brightness <= 0) return;
    const lift = lightningFlash(settings.serverNow() / 1000 + (s.weather.seed || 0), s.weather.lightningIntervalSeconds)
      * flashStyle.brightness;
    if (lift <= 0) return;
    const g = this.light.getContext('2d')!;
    g.setTransform(1, 0, 0, 1, 0, 0);
    g.globalCompositeOperation = 'destination-out';
    this.weather.fillExposure(g, s, lift, '#000000', px);
    g.globalCompositeOperation = 'source-over';
  }

  private drawBrightCores(ctx: CanvasRenderingContext2D, pass: LightingPass): void {
    const { s, frame } = pass;
    const core = Math.max(0, Math.min(1, s.lighting.brightCore ?? 0.15));
    if (core <= 0.002) return;
    const fraction = s.lighting.brightCoreRadius ?? 0.3;
    ctx.save();
    ctx.globalCompositeOperation = 'lighter';
    for (const l of pass.lights) {
      if (!l.color) continue;
      const f = this.flickerOf(s, l);
      const strength = (0.35 + 0.65 * Math.min(1, Math.max(0, l.brightness))) * (1 - 0.6 * f);
      const peak = Math.min(1, core * strength);
      const radius = l.range * fraction * (1 - 0.25 * f);
      if (peak <= 0) continue;
      ctx.save();
      polyPath(ctx, frame.lightPolygon(l));
      ctx.clip();
      const grad = ctx.createRadialGradient(l.x, l.y, 0, l.x, l.y, radius);
      grad.addColorStop(0, withAlpha(l.color, peak));
      grad.addColorStop(1, withAlpha(l.color, 0));
      ctx.fillStyle = grad;
      ctx.beginPath();
      ctx.arc(l.x, l.y, radius, 0, Math.PI * 2);
      ctx.fill();
      ctx.restore();
    }
    ctx.restore();
  }

  /** The coloured light glow, which shares the light-map grid; reused for a few frames while tokens move. */
  private drawTint(ctx: CanvasRenderingContext2D, pass: LightingPass, tintStrength: number): void {
    const { s, frame, px: scale, bw: cols, bh: rows } = pass;
    const { cam, dpr } = this.viewport;
    const now = performance.now();
    const tintKey = `${cam.x},${cam.y},${cam.scale},${dpr},${scale},${cols},${rows}`;
    const reuse = frame.motionActive() && this.tintKey === tintKey && now - this.tintTime < HEAVY_MOVE_INTERVAL_MS;
    if (!reuse) {
      const cellSize = scale / (cam.scale * dpr);
      const pad = LIGHT_EDGE_PAD;
      const grid: Grid = {
        originX: -cam.x / cam.scale - pad * cellSize,
        originY: -cam.y / cam.scale - pad * cellSize,
        cellSize,
        cols: cols + 2 * pad,
        rows: rows + 2 * pad,
      };
      resize(this.lightTintRaw, grid.cols, grid.rows);
      const tg = this.lightTintRaw.getContext('2d')!;
      const image = tg.createImageData(grid.cols, grid.rows);
      image.data.set(rasterLightTint(grid, pass.lights.map((l) => {
        const f = this.flickerOf(s, l);
        return {
          x: l.x, y: l.y, range: l.range * (1 - 0.25 * f),
          strength: (0.35 + 0.65 * Math.min(1, Math.max(0, l.brightness))) * (1 - 0.6 * f),
          color: parseCssColor(l.color ?? '#FFD9A0'),
          polygon: frame.lightPolygon(l),
        };
      }), pass.environment, tintStrength, s.lighting.tintDarknessFactor ?? 1, this.tintScratch));
      tg.putImageData(image, 0, 0);
      resize(this.lightTint, cols, rows);
      const soft = this.lightTint.getContext('2d')!;
      soft.clearRect(0, 0, cols, rows);
      soft.filter = `blur(${LIGHT_EDGE_BLUR}px)`;
      soft.drawImage(this.lightTintRaw, -pad, -pad);
      soft.filter = 'none';
      this.tintKey = tintKey;
      this.tintTime = now;
    }
    ctx.save();
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.globalCompositeOperation = 'source-over';
    ctx.imageSmoothingEnabled = true;
    ctx.drawImage(this.lightTint, 0, 0, cols * scale, rows * scale);
    ctx.restore();
  }

  /** Light of an emitting shape: a flat fill in simplified lighting, otherwise its cached smooth glow. */
  punchShapeLight(c: CanvasRenderingContext2D, o: Overlay, range: number, strength: number): void {
    if (o.type !== 'circle' && o.type !== 'rect' && o.type !== 'brush') return;
    c.save();
    if (this.settings.simpleLighting || this.settings.lowResourceMode) {
      c.fillStyle = c.strokeStyle = `rgba(0,0,0,${strength * 0.4})`;
      paintShape(c, o, this.viewport.cam.scale);
    } else {
      const key = JSON.stringify([o.type, o.x, o.y, o.width, o.height, o.radius, o.strokeWidth, o.points, range]);
      let mask = this.glowCache.get(o.id);
      if (!mask || mask.key !== key) {
        const raster = rasterShapeGlow(o, range);
        if (raster) {
          const { grid, pixels } = raster;
          const canvas = mask?.canvas ?? document.createElement('canvas');
          canvas.width = grid.cols; canvas.height = grid.rows;
          const g = canvas.getContext('2d')!;
          const image = g.createImageData(grid.cols, grid.rows);
          image.data.set(pixels);
          g.putImageData(image, 0, 0);
          mask = { key, canvas, grid };
          this.glowCache.delete(o.id);
          if (this.glowCache.size >= 64) this.glowCache.delete(this.glowCache.keys().next().value!);
          this.glowCache.set(o.id, mask);
        }
      }
      if (mask && mask.key === key) {
        const grid = mask.grid;
        c.globalAlpha = strength;
        c.imageSmoothingEnabled = true;
        c.drawImage(mask.canvas, grid.originX, grid.originY, grid.cols * grid.cellSize, grid.rows * grid.cellSize);
      }
    }
    c.restore();
  }

  private punchLight(g: CanvasRenderingContext2D, x: number, y: number, range: number, strength: number, poly: Polygon | null): void {
    g.save();
    if (poly) {
      polyPath(g, poly);
      g.clip();
    }
    const grad = g.createRadialGradient(x, y, 0, x, y, range);
    for (const stop of LIGHT_FALLOFF_STOPS) {
      grad.addColorStop(stop, `rgba(0,0,0,${strength * lightFalloff(stop)})`);
    }
    g.fillStyle = grad;
    g.beginPath();
    g.arc(x, y, range, 0, Math.PI * 2);
    g.fill();
    g.restore();
  }

  /** Per-cell ambient colour and inside mask of enclosed rooms, cached per darkness and tint. */
  private indoorMaps(ind: IndoorData, darkness: number, tint: number[]): IndoorMaps {
    const key = `${darkness.toFixed(4)}|${tint.join(',')}`;
    const cached = this.indoorCache;
    if (cached && cached.key === key && cached.src === ind) return cached;
    const n = ind.cols * ind.rows;
    const inside = bitsToFlags(base64ToBytes(ind.inside), n);
    const day = ind.daylight ? base64ToBytes(ind.daylight) : null;
    const ambient = document.createElement('canvas');
    ambient.width = ind.cols;
    ambient.height = ind.rows;
    const mask = document.createElement('canvas');
    mask.width = ind.cols;
    mask.height = ind.rows;
    const ac = ambient.getContext('2d')!;
    const mc = mask.getContext('2d')!;
    const ai = ac.createImageData(ind.cols, ind.rows);
    const mi = mc.createImageData(ind.cols, ind.rows);
    for (let i = 0; i < n; i++) {
      const isIn = inside[i] !== 0;
      const sun = isIn && day ? (day[i] ?? 0) / 255 : 0;
      const base = isIn ? ind.nightDarkness : darkness;
      const dark = isIn ? base * (1 - sun) + darkness * sun : darkness;
      for (let c = 0; c < 3; c++) {
        const amb = tint[c];
        const t = isIn ? ind.night[c] * (1 - sun) + amb * sun : amb;
        ai.data[i * 4 + c] = Math.round(255 * Math.max(0, Math.min(1, 1 - dark + dark * t)));
      }
      ai.data[i * 4 + 3] = 255;
      mi.data[i * 4 + 3] = isIn ? 255 : 0;
    }
    ac.putImageData(ai, 0, 0);
    mc.putImageData(mi, 0, 0);
    this.indoorCache = { key, src: ind, ambient, inside: mask, flags: inside };
    return this.indoorCache;
  }
}

function resize(c: HTMLCanvasElement, width: number, height: number): void {
  if (c.width !== width) c.width = width;
  if (c.height !== height) c.height = height;
}

export function polyPath(ctx: CanvasRenderingContext2D, p: Polygon): void {
  ctx.beginPath();
  for (let i = 0; i < p.xs.length; i++) {
    if (i === 0) ctx.moveTo(p.xs[i], p.ys[i]);
    else ctx.lineTo(p.xs[i], p.ys[i]);
  }
  ctx.closePath();
}
