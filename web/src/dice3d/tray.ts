/**
 * The physical dice tray of the player page: wires the socket, the host clock, the physics (`sim.ts`), the 3D view (`view/`)
 * and the chat's "is rolling" lines together.
 *
 * - Off (the DM turned physical dice off for the table): nothing is loaded and nothing runs.
 * - On: the physics loads once and the page reports `diceReady` (again on every reconnect; `ready: false` when loading
 *   failed or the table was turned off). Every `diceThrow` enters the shared world; when a throw's dice stop, the page reports
 *   `diceResult` (every page reports, the host decides whose report counts).
 * - The 3D view (three.js) loads only while the player shows 3D dice; without it the physics still runs headless.
 * - The world is stepped on host ticks while dice are in it: each animation frame while the page is visible, every 250 ms
 *   while it is hidden (so a background tab keeps up and reports its results). Nothing runs while the tray is empty.
 */
import { tickAt } from './constants';
import type { DiceSim, DiceThrow, DiceView, ThrowResult } from './types';

export type DiceQuality = 'low' | 'high';

/** Ticks one call may step; a page that fell further behind catches up over the next calls. */
export const MAX_STEPS_PER_CALL = 240;
/** How often a hidden page steps the world. */
export const HIDDEN_STEP_MS = 250;
/** Throws remembered (to ignore resent throws and tell settled from unsettled ones when their card arrives). */
const REMEMBERED_THROWS = 64;

/** What the tray needs from the page. */
export interface TrayHost {
  send(message: Record<string, unknown>): boolean;
  /** Host time in milliseconds (`ClockSync.serverNow`). */
  serverNow(): number;
  /** The element the view's canvas goes into: over the map, below the panels. */
  readonly layer: HTMLElement;
  /** The chat's "<name> is rolling" lines. */
  readonly rolling: { start(throwId: string, rollerName: string): void; finish(throwId: string): void; clear(): void };
  /** Whether the chat already has the roll card of this throw (resent after a reconnect, already finished). */
  hasRoll(throwId: string): boolean;
  /** The table's physical dice were turned on or off. */
  tableChanged?(enabled: boolean): void;
}

/** The page's timers and visibility; replaced in tests. */
export interface TrayScheduler {
  requestFrame(callback: () => void): number;
  cancelFrame(id: number): void;
  setInterval(callback: () => void, ms: number): number;
  clearInterval(id: number): void;
  hidden(): boolean;
  /** Calls `callback` when the page is hidden or shown; returns the unsubscribe. */
  onVisibilityChange(callback: () => void): () => void;
}

export interface TrayOptions {
  show3d: boolean;
  quality: DiceQuality;
  loadSim?: () => Promise<DiceSim>;
  loadView?: (quality: DiceQuality) => Promise<DiceView>;
  scheduler?: TrayScheduler;
}

type ThrowState = 'running' | 'settled' | 'removed';

const browserScheduler: TrayScheduler = {
  requestFrame: callback => requestAnimationFrame(callback),
  cancelFrame: id => cancelAnimationFrame(id),
  setInterval: (callback, ms) => window.setInterval(callback, ms),
  clearInterval: id => window.clearInterval(id),
  hidden: () => document.hidden,
  onVisibilityChange: callback => {
    document.addEventListener('visibilitychange', callback);
    return () => document.removeEventListener('visibilitychange', callback);
  },
};

export class TrayController {
  private enabled = false;
  private show3d: boolean;
  private quality: DiceQuality;
  private sim: DiceSim | null = null;
  private simState: 'none' | 'loading' | 'ready' | 'failed' = 'none';
  /** Throws that arrived while the physics loaded. */
  private queued: DiceThrow[] = [];
  private readonly throws = new Map<string, ThrowState>();
  private view: DiceView | null = null;
  private viewLoading = false;
  /** Bumped when the table is turned off or the page goes, so a load that finishes later is thrown away. */
  private simGeneration = 0;
  private viewGeneration = 0;
  private readySent: boolean | null = null;
  private frame: number | null = null;
  private interval: number | null = null;
  private readonly loadSim: () => Promise<DiceSim>;
  private readonly loadView: (quality: DiceQuality) => Promise<DiceView>;
  private readonly scheduler: TrayScheduler;
  private readonly stopVisibility: () => void;

  constructor(private readonly host: TrayHost, options: TrayOptions) {
    this.show3d = options.show3d;
    this.quality = options.quality;
    this.loadSim = options.loadSim ?? (() => import('./sim').then(module => module.createDiceSim()));
    this.loadView = options.loadView ?? (quality => import('./view/index').then(module => module.createDiceView(quality)));
    this.scheduler = options.scheduler ?? browserScheduler;
    this.stopVisibility = this.scheduler.onVisibilityChange(() => this.visibilityChanged());
  }

  get tableEnabled(): boolean { return this.enabled; }

  /**
   * A (re)connection (`hello`): the host resends the unfinished throws, and needs this page's readiness again. A page that
   * reconnects starts a fresh world: the sim skips a throw more than `REWIND_TICKS` old once it has stepped, so the resent
   * throws (queued while the fresh sim loads) must all be in it before its first step.
   */
  connected(physicalDice: boolean): void {
    this.host.rolling.clear();
    this.readySent = null;
    if (this.enabled && physicalDice) {
      this.restartSim();
    } else {
      this.setTable(physicalDice);
    }
    this.announce();
  }

  /** The DM turned physical dice for the table on or off. */
  setTable(enabled: boolean): void {
    if (enabled === this.enabled) return;
    this.enabled = enabled;
    if (enabled) {
      this.ensureSim();
      this.syncView();
    } else {
      this.shutDown();
      if (this.readySent !== false) this.sendReady(false);
      this.host.rolling.clear();
    }
    this.host.tableChanged?.(enabled);
  }

  /** A throw for the shared tray (`diceThrow`). */
  addThrow(t: DiceThrow): void {
    if (!this.host.hasRoll(t.throwId)) this.host.rolling.start(t.throwId, t.rollerName);
    if (!this.enabled || this.throws.has(t.throwId)) return;
    this.remember(t.throwId, 'running');
    if (this.sim) {
      this.sim.addThrow(t);
      this.wake();
    } else if (this.simState === 'loading') {
      this.queued.push(t);
    }
  }

  /**
   * The roll card of a throw arrived. Its dice normally stopped here already; a page that fell behind catches up first. A
   * throw still rolling then was resolved without its dice (the host's fallback), so its dice leave the tray.
   */
  rollArrived(throwId: string): void {
    this.host.rolling.finish(throwId);
    if (this.throws.get(throwId) !== 'running') return;
    this.queued = this.queued.filter(t => t.throwId !== throwId);
    if (this.sim) {
      this.sim.advanceTo(this.currentTick(), MAX_STEPS_PER_CALL * 10);
      if (this.throws.get(throwId) !== 'running') return;
      this.sim.removeThrow(throwId);
    }
    this.remember(throwId, 'removed');
  }

  /** The player's "Show 3D dice" setting. */
  setShow3d(on: boolean): void {
    this.show3d = on;
    this.syncView();
  }

  setQuality(quality: DiceQuality): void {
    this.quality = quality;
    this.view?.setQuality(quality);
  }

  dispose(): void {
    this.stopVisibility();
    this.shutDown();
  }

  /** Drops the world (keeping the view) and loads a fresh one. */
  private restartSim(): void {
    this.stopLoop();
    this.simGeneration++;
    this.sim?.dispose();
    this.sim = null;
    this.simState = 'none';
    this.queued = [];
    this.throws.clear();
    this.ensureSim();
  }

  private ensureSim(): void {
    if (this.simState === 'loading' || this.simState === 'ready') return;
    this.simState = 'loading';
    const generation = this.simGeneration;
    this.loadSim().then(sim => {
      if (generation !== this.simGeneration) {
        sim.dispose();
        return;
      }
      this.sim = sim;
      this.simState = 'ready';
      sim.onSettled = result => this.settled(result);
      const queued = this.queued.sort((a, b) => a.startTick - b.startTick || a.seq - b.seq);
      this.queued = [];
      for (const t of queued) sim.addThrow(t);
      this.announce();
      this.wake();
    }, (error: unknown) => {
      if (generation !== this.simGeneration) return;
      console.warn('The dice physics could not be loaded', error);
      this.simState = 'failed';
      this.queued = [];
      this.announce();
    });
  }

  private settled(result: ThrowResult): void {
    if (this.throws.get(result.throwId) === 'removed') return;
    this.remember(result.throwId, 'settled');
    this.host.send({ type: 'diceResult', throwId: result.throwId, values: result.values, settledTick: result.settledTick });
  }

  /** Tells the host whether this page simulates the table's throws (nothing while the physics still loads). */
  private announce(): void {
    if (!this.enabled) return;
    if (this.simState === 'ready') this.sendReady(true);
    else if (this.simState === 'failed') this.sendReady(false);
  }

  private sendReady(ready: boolean): void {
    this.readySent = ready;
    this.host.send({ type: 'diceReady', ready });
  }

  /** Loads the view while the table is on and 3D dice are shown; disposes it otherwise. */
  private syncView(): void {
    const wanted = this.enabled && this.show3d;
    if (wanted && !this.view && !this.viewLoading) {
      this.viewLoading = true;
      const generation = this.viewGeneration;
      this.loadView(this.quality).then(view => {
        if (generation !== this.viewGeneration) {
          view.dispose();
          return;
        }
        this.viewLoading = false;
        this.view = view;
        view.attach(this.host.layer);
        view.setQuality(this.quality);
        if (this.sim) view.render(this.sim.frame(), false);
      }, (error: unknown) => {
        if (generation !== this.viewGeneration) return;
        this.viewLoading = false;
        console.warn('The 3D dice could not be loaded', error);
      });
    } else if (!wanted) {
      this.disposeView();
    }
  }

  private disposeView(): void {
    this.viewGeneration++;
    this.viewLoading = false;
    this.view?.dispose();
    this.view = null;
  }

  private shutDown(): void {
    this.stopLoop();
    this.disposeView();
    this.simGeneration++;
    this.sim?.dispose();
    this.sim = null;
    this.simState = 'none';
    this.queued = [];
    this.throws.clear();
  }

  private remember(throwId: string, state: ThrowState): void {
    this.throws.delete(throwId);
    this.throws.set(throwId, state);
    while (this.throws.size > REMEMBERED_THROWS) this.throws.delete(this.throws.keys().next().value!);
  }

  private currentTick(): number {
    return tickAt(this.host.serverNow());
  }

  /**
   * Starts stepping (soon after a throw was added: the sim fits a late throw in at its next step). The loop runs while dice
   * are in the world or a throw has not ended yet (one that starts later is not in the world before its start tick).
   */
  private wake(): void {
    if (this.frame !== null || this.interval !== null || !this.sim) return;
    if (this.sim.busy || this.hasRunningThrow()) this.schedule();
  }

  private hasRunningThrow(): boolean {
    for (const state of this.throws.values()) if (state === 'running') return true;
    return false;
  }

  private schedule(): void {
    if (this.scheduler.hidden()) this.interval = this.scheduler.setInterval(() => this.step(), HIDDEN_STEP_MS);
    else this.frame = this.scheduler.requestFrame(() => {
      this.frame = null;
      this.step();
    });
  }

  private step(): void {
    const sim = this.sim;
    if (!sim) return this.stopLoop();
    sim.advanceTo(this.currentTick(), MAX_STEPS_PER_CALL);
    if (this.view && !this.scheduler.hidden()) this.view.render(sim.frame(), false);
    if (!sim.busy && !this.hasRunningThrow()) return this.stopLoop();
    // An animation frame runs once: the next one is requested here (the hidden page's interval keeps running by itself).
    if (this.frame === null && this.interval === null) this.schedule();
  }

  private stopLoop(): void {
    if (this.frame !== null) this.scheduler.cancelFrame(this.frame);
    if (this.interval !== null) this.scheduler.clearInterval(this.interval);
    this.frame = null;
    this.interval = null;
  }

  /** A page that is hidden or shown again switches between animation frames and the slow interval. */
  private visibilityChanged(): void {
    if (this.frame === null && this.interval === null) return;
    this.stopLoop();
    this.schedule();
  }
}
