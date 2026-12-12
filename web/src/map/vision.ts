import type { FogState, FogVisibilityArea } from '../fogstate';
import type { GameState, Token } from '../protocol';
import {
  blockingSegments,
  cellsInPolygons,
  computeVisibility,
  computeVisibleCells,
  fillPolygonCells,
  Grid,
  Polygon,
  SHADOW_RAYS,
  sightLimiters,
} from '../vision';
import { HEAVY_MOVE_INTERVAL_MS } from './timing';

const AMBIENT_SIGHT_TILES = 40;

type Light = GameState['lights'][number];

/** The token a light is attached to (token light or equipped torch), or null for a free-standing light. */
export function attachedLightTokenId(lightId: string): string | null {
  if (lightId.startsWith('token-light-')) return lightId.slice('token-light-'.length);
  if (lightId.startsWith('equipment-torch-')) return lightId.slice('equipment-torch-'.length);
  return null;
}

/** The lights this player sees: an owner-only light only while its token is one of theirs. */
export function lightsSeenBy(s: GameState, isMine: (t: Token) => boolean): GameState['lights'] {
  if (!s.lights.some((l) => l.ownerOnly)) return s.lights;
  const tokens = new Map(s.tokens.map(t => [t.id, t]));
  return s.lights.filter((l) => {
    if (!l.ownerOnly) return true;
    const id = attachedLightTokenId(l.id);
    const token = id === null ? undefined : tokens.get(id);
    return !!token && isMine(token);
  });
}

/**
 * Token lights follow reconciled token positions even after release while published light positions still lag.
 * With {@code shown}, they also follow the token's interpolated draw position.
 */
export function liveLights(s: GameState, dragged: Token | null, shown?: Map<string, { x: number; y: number }>): GameState['lights'] {
  const tokens = new Map(s.tokens.map(t => [t.id, t]));
  return s.lights.map((l) => {
    const id = attachedLightTokenId(l.id);
    if (id === null) return l;
    const p = dragged?.id === id ? dragged : shown?.get(id) ?? tokens.get(id);
    return p && (p.x !== l.x || p.y !== l.y) ? { ...l, x: p.x, y: p.y } : l;
  });
}

function fogGridOf(s: GameState): Grid | null {
  const g = s.fogGrid ?? s.dmFog;
  return g ? { originX: g.originX, originY: g.originY, cellSize: g.cellSize, cols: g.cols, rows: g.rows } : null;
}

/** What a vision pass reads from the view. */
export interface VisionInput {
  readonly fog: FogState;
  isMine(t: Token): boolean;
  /** Lights at their reconciled (not interpolated) positions. */
  lights: GameState['lights'];
  /** True while moves are unacknowledged or a token is dragged: newly seen cells are not committed yet. */
  tentative: boolean;
  onExplored(): void;
}

/** Sight and light polygons of the player's view and the fog cells they reveal. */
export class MapVision {
  private readonly lightPolys = new Map<string, Polygon>();
  /** The last shadow polygon of each moving token light, reused for a few frames. */
  readonly movingPolys = new Map<string, { time: number; range: number; castsShadows?: boolean; poly: Polygon }>();
  sights: Array<{ token: Token; sight: Polygon }> = [];
  fogVisibilityAreas: FogVisibilityArea[] = [];
  private segments: number[] = [];
  /** Open doors and windows that limit how far tokens see past them; lights are not limited. */
  private limiters: number[] = [];

  /** Forgets cached light polygons (walls, doors or lights changed). */
  clearLights(): void {
    this.lightPolys.clear();
    this.movingPolys.clear();
  }

  /** The lit area of a light; a token light that moves recomputes its shadows only at a reduced rate. */
  lightPolygon(l: { id: string; x: number; y: number; range: number; castsShadows?: boolean }, motionActive: boolean): Polygon {
    const castsShadows = l.castsShadows !== false;
    const key = `${l.id}:${l.x},${l.y},${l.range},${castsShadows}`;
    let p = this.lightPolys.get(key);
    if (!p) {
      const recent = attachedLightTokenId(l.id) !== null && motionActive ? this.movingPolys.get(l.id) : undefined;
      const now = performance.now();
      if (recent && recent.range === l.range && (recent.castsShadows !== false) === castsShadows
          && now - recent.time < HEAVY_MOVE_INTERVAL_MS) return recent.poly;
      if (this.lightPolys.size > 400) this.lightPolys.clear();
      p = computeVisibility(l.x, l.y, l.range, castsShadows ? this.segments : []);
      this.lightPolys.set(key, p);
      this.movingPolys.set(l.id, { time: now, range: l.range, castsShadows, poly: p });
    }
    return p;
  }

  /** Recomputes sight polygons, visible cells and queues explored cells. */
  recompute(s: GameState, view: VisionInput, lightPolygon: (l: Light) => Polygon): void {
    this.fogVisibilityAreas = [];
    this.segments = blockingSegments(s.walls, s.doors);
    this.limiters = sightLimiters(s.doors, s.grid.pixelsPerCell);
    const mine = s.tokens.filter((t) => view.isMine(t));
    const actorSights = this.computeSights(s, mine);
    const grid = fogGridOf(s);
    const fog = view.fog;
    fog.configure(grid);
    if (fog.dmControlled !== !!s.dmFog) {
      fog.dmControlled = !!s.dmFog;
      fog.bitmapDirty = true;
    }
    if (!grid) return;
    const dmControlled = !!s.dmFog;
    const dark = s.lighting.ambient < 0.5;
    const mineIds = new Set(mine.map((t) => t.id));
    // Lights attached to another player's token must not clear fog for this player.
    const revealsForMe = (id: string): boolean => {
      const tokenId = attachedLightTokenId(id);
      return tokenId === null || mineIds.has(tokenId);
    };
    const polygons = view.lights
      .filter((l) => l.on && (dmControlled ? l.revealMode === 'WHILE_LIT' && revealsForMe(l.id) : dark))
      .map((l) => lightPolygon(l));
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
    if (fog.setVisible(visible, !dmControlled && !view.tentative, exploredVisible)) view.onExplored();
  }

  /** Sets the ambient sight of each own token; returns the configured actor sight of tokens with an actor. */
  private computeSights(s: GameState, mine: Token[]): Map<string, Polygon> {
    const ppc = s.grid.pixelsPerCell;
    const configuredSight = s.view?.actorSightTiles;
    const actorSightTiles = typeof configuredSight === 'number' && Number.isFinite(configuredSight)
      ? Math.max(1, Math.min(100, configuredSight)) : AMBIENT_SIGHT_TILES;
    const actorSights = new Map<string, Polygon>();
    this.sights = mine.map((token) => {
      const tiles = token.actorId ? Math.min(actorSightTiles, AMBIENT_SIGHT_TILES) : AMBIENT_SIGHT_TILES;
      const sight = computeVisibility(token.x, token.y, tiles * ppc, this.segments, SHADOW_RAYS, this.limiters);
      if (token.actorId) actorSights.set(token.id, tiles === actorSightTiles ? sight
        : computeVisibility(token.x, token.y, actorSightTiles * ppc, this.segments, SHADOW_RAYS, this.limiters));
      return { token, sight };
    });
    return actorSights;
  }
}
