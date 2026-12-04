import { decodeBitset, encodeBitset } from '../bitset';
import type { GameState } from '../protocol';
import type { MapView } from '../map/map-view';
import type { Store } from '../store';

const EXPLORED_MIN_INTERVAL_MS = 2000;

/** What fog synchronisation needs from the App shell. */
export interface FogSyncHost {
  readonly store: Store;
  readonly view: MapView;
  readonly conn: { send(message: Record<string, unknown>): boolean };
}

/**
 * The fog of war between host and map: loads the DM's revealed cells and the remembered cells of a state into the map, and
 * reports the cells this player explored, at most every two seconds.
 */
export class FogSync {
  private exploredTimer: number | null = null;
  private lastExploredSent = 0;
  private fogLoad = 0;

  constructor(private readonly host: FogSyncHost) {}

  async load(s: GameState): Promise<void> {
    const view = this.host.view;
    const ticket = ++this.fogLoad;
    const g = s.fogGrid ?? s.dmFog;
    if (!g) {
      view.fog.configure(null);
      view.invalidateVision();
      return;
    }
    const grid = { originX: g.originX, originY: g.originY, cellSize: g.cellSize, cols: g.cols, rows: g.rows };
    view.fog.configure(grid);
    const n = grid.cols * grid.rows;
    const [revealed, memory] = await Promise.all([decodeBitset(s.dmFog?.revealed, n), decodeBitset(s.fogMemory?.cells, n)]);
    if (ticket !== this.fogLoad) return;
    view.fog.setDmRevealed(revealed);
    view.fog.setMemory(memory);
    view.invalidateVision();
  }

  scheduleExplored(): void {
    if (this.exploredTimer !== null) return;
    const wait = Math.max(0, EXPLORED_MIN_INTERVAL_MS - (performance.now() - this.lastExploredSent));
    this.exploredTimer = window.setTimeout(() => {
      this.exploredTimer = null;
      void this.sendExplored();
    }, wait);
  }

  dispose(): void {
    if (this.exploredTimer !== null) clearTimeout(this.exploredTimer);
  }

  private async sendExplored(): Promise<void> {
    const { store, view, conn } = this.host;
    const s = store.state;
    const grid = view.fog.grid;
    const cells = view.fog.takePending();
    if (!s || !grid || !cells) return;
    const encoded = await encodeBitset(cells);
    const ok = conn.send({
      type: 'fogExplored',
      mapId: s.mapId,
      levelId: s.levelId,
      gridKey: `${grid.originX},${grid.originY},${grid.cellSize},${grid.cols},${grid.rows}`,
      cells: encoded,
    });
    this.lastExploredSent = performance.now();
    if (!ok) view.fog.restorePending(cells);
    if (view.fog.hasNewExplored) this.scheduleExplored();
  }
}
