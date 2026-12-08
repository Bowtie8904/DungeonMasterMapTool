/**
 * The physical dice tray of the player page: wires the socket, the host clock, the physics (`sim.ts`), the 3D view (`view/`)
 * and the chat's "is rolling" lines together.
 *
 * - Off (the DM turned physical dice off for the table): nothing is loaded and nothing runs.
 * - On: the physics loads once and the page reports `diceReady` (again on every reconnect; `ready: false` when loading
 *   failed or the table was turned off). Every `diceThrow` enters the shared world; when a throw's dice stop, the page reports
 *   `diceResult` (every page reports, the host decides whose report counts).
 * - The 3D view (three.js) loads only while the player shows 3D dice; without it the physics still runs headless.
 * - The world is stepped on host ticks while dice are in it: by a 250 ms timer that keeps the physics caught up whatever the
 *   frame rate (a hidden tab, or a visible one the browser throttles, still reports its results on time), and on each
 *   animation frame while the page is visible, which also draws. Nothing runs while the tray is empty.
 * - A throw's "is rolling" line ends with its roll card, shortly after its dice stopped here (a card this page never gets,
 *   such as another player's whisper), or after `LINE_MAX_MS` at the latest.
 * - The one page the host picks (`diceStream`) also streams its world to the DM app (`frame-stream.ts`): it then steps to
 *   every fourth tick and samples the dice there, however many ticks one step catches up. Nothing is sampled otherwise.
 */
import { tickAt } from './constants';
import { FrameStream, STREAM_EVERY_TICKS } from './frame-stream';
import type { DiceImpact, DiceSim, DiceThrow, DiceView, ThrowResult } from './types';

export type DiceQuality = 'low' | 'high';

/** Ticks one call may step (10 s); a page that fell further behind catches up over the next calls. */
export const MAX_STEPS_PER_CALL = 1200;
/** `whenStill` waits at most this long. */
export const STILL_MAX_WAIT_MS = 10000;
/** How often the timer steps the world (also on a visible page, whose animation frames the browser may throttle). */
export const HIDDEN_STEP_MS = 250;
/** How long an "is rolling" line waits for its card after the dice stopped here, and at most in all. */
export const LINE_AFTER_SETTLE_MS = 3000;
export const LINE_MAX_MS = 20000;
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
  setTimeout(callback: () => void, ms: number): number;
  clearTimeout(id: number): void;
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
  /** Plays the dice hitting things (`dice3d/sound`); without it the tray is silent. */
  sounds?: { play(impacts: DiceImpact[], nowTick: number): void };
}

type ThrowState = 'running' | 'settled' | 'removed';

const browserScheduler: TrayScheduler = {
  requestFrame: callback => requestAnimationFrame(callback),
  cancelFrame: id => cancelAnimationFrame(id),
  setInterval: (callback, ms) => window.setInterval(callback, ms),
  clearInterval: id => window.clearInterval(id),
  setTimeout: (callback, ms) => window.setTimeout(callback, ms),
  clearTimeout: id => window.clearTimeout(id),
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
  /** The timers that end the "is rolling" lines whose card does not come. */
  private readonly lineTimers = new Map<string, number>();
  /** `whenStill` callers waiting for the running throws to stop. */
  private stillWaiters: Array<() => void> = [];
  private readonly loadSim: () => Promise<DiceSim>;
  private readonly loadView: (quality: DiceQuality) => Promise<DiceView>;
  private readonly scheduler: TrayScheduler;
  private readonly sounds: TrayOptions['sounds'];
  private readonly stopVisibility: () => void;
  /** Set while the host has this page stream its tray (`diceStream`). */
  private stream: FrameStream | null = null;
  /** The tick the sim stepped to, when known (null for a fresh world or one that fell behind). */
  private simTick: number | null = null;

  constructor(private readonly host: TrayHost, options: TrayOptions) {
    this.show3d = options.show3d;
    this.quality = options.quality;
    this.loadSim = options.loadSim ?? (() => import('./sim').then(module => module.createDiceSim()));
    this.loadView = options.loadView ?? (quality => import('./view/index').then(module => module.createDiceView(quality)));
    this.scheduler = options.scheduler ?? browserScheduler;
    this.sounds = options.sounds;
    this.stopVisibility = this.scheduler.onVisibilityChange(() => this.visibilityChanged());
  }

  get tableEnabled(): boolean { return this.enabled; }

  /**
   * A (re)connection (`hello`): the host resends the unfinished throws, and needs this page's readiness again. A page that
   * reconnects starts a fresh world: the sim skips a throw more than `REWIND_TICKS` old once it has stepped, so the resent
   * throws (queued while the fresh sim loads) must all be in it before its first step.
   */
  connected(physicalDice: boolean): void {
    this.clearLines();
    this.readySent = null;
    // The host picks a streamer among the pages that report ready again; it tells this one if it is picked.
    this.stream = null;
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
      this.clearLines();
    }
    this.host.tableChanged?.(enabled);
  }

  /** The host picked this page to stream its tray to the DM app, or stopped it (`diceStream`). */
  setStream(on: boolean): void {
    if (on && !this.stream) this.stream = new FrameStream(message => this.host.send(message));
    else if (!on) this.stream = null;
  }

  /** A throw for the shared tray (`diceThrow`). */
  addThrow(t: DiceThrow): void {
    if (!this.host.hasRoll(t.throwId) && !this.lineTimers.has(t.throwId)) {
      this.host.rolling.start(t.throwId, t.rollerName);
      this.endLineAfter(t.throwId, LINE_MAX_MS);
    }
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
   * The roll card of a throw arrived and ends its "is rolling" line. A throw whose dice still roll here (the host rolled it
   * without them after a timeout) keeps its dice: they stop and fade like any other, because taking them out at this page's
   * own moment would make its world differ from everyone else's. Its result is no longer reported.
   */
  rollArrived(throwId: string): void {
    this.finishLine(throwId);
    if (this.throws.get(throwId) === 'running') this.remember(throwId, 'removed');
  }

  /**
   * Resolves once no throw rolls on this page any more (at once when none does), or after `maxMs` at the latest (a throw
   * that never stops here, e.g. skipped as too late). Heavy page work (redrawing a sheet) waits for it, so it does not
   * stall dice that are in the air.
   */
  whenStill(maxMs = STILL_MAX_WAIT_MS): Promise<void> {
    if (!this.hasRunningThrow()) return Promise.resolve();
    return new Promise(resolve => {
      let done = false;
      const finish = () => {
        if (done) return;
        done = true;
        this.scheduler.clearTimeout(timer);
        resolve();
      };
      const timer = this.scheduler.setTimeout(finish, maxMs);
      this.stillWaiters.push(finish);
    });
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
    for (const timer of this.lineTimers.values()) this.scheduler.clearTimeout(timer);
    this.lineTimers.clear();
  }

  /** Drops the world (keeping the view) and loads a fresh one. */
  private restartSim(): void {
    this.stopLoop();
    this.simGeneration++;
    this.sim?.dispose();
    this.sim = null;
    this.simTick = null;
    this.simState = 'none';
    this.queued = [];
    this.throws.clear();
    this.wakeStillWaiters();
    this.view?.render({ dice: [] }, false);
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
    if (this.lineTimers.has(result.throwId)) this.endLineAfter(result.throwId, LINE_AFTER_SETTLE_MS);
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
    this.simTick = null;
    this.simState = 'none';
    this.queued = [];
    this.throws.clear();
    this.wakeStillWaiters();
  }

  /** Releases the `whenStill` callers once no throw rolls any more. */
  private wakeStillWaiters(): void {
    if (!this.stillWaiters.length || this.hasRunningThrow()) return;
    const waiters = this.stillWaiters;
    this.stillWaiters = [];
    for (const wake of waiters) wake();
  }

  /** Ends a throw's "is rolling" line after `ms` unless its card ends it first. */
  private endLineAfter(throwId: string, ms: number): void {
    const timer = this.lineTimers.get(throwId);
    if (timer !== undefined) this.scheduler.clearTimeout(timer);
    this.lineTimers.set(throwId, this.scheduler.setTimeout(() => this.finishLine(throwId), ms));
  }

  private finishLine(throwId: string): void {
    const timer = this.lineTimers.get(throwId);
    if (timer !== undefined) this.scheduler.clearTimeout(timer);
    this.lineTimers.delete(throwId);
    this.host.rolling.finish(throwId);
  }

  private clearLines(): void {
    for (const timer of this.lineTimers.values()) this.scheduler.clearTimeout(timer);
    this.lineTimers.clear();
    this.host.rolling.clear();
  }

  private remember(throwId: string, state: ThrowState): void {
    this.throws.delete(throwId);
    this.throws.set(throwId, state);
    while (this.throws.size > REMEMBERED_THROWS) this.throws.delete(this.throws.keys().next().value!);
    if (state !== 'running') this.wakeStillWaiters();
  }

  private currentTick(): number {
    return tickAt(this.host.serverNow());
  }

  /**
   * Starts stepping (soon after a throw was added: the sim fits a late throw in at its next step). The loop runs while dice
   * are in the world or a throw has not ended yet (one that starts later is not in the world before its start tick).
   */
  private wake(): void {
    if (!this.sim) return;
    if (this.sim.busy || this.hasRunningThrow()) this.schedule();
  }

  private hasRunningThrow(): boolean {
    for (const state of this.throws.values()) if (state === 'running') return true;
    return false;
  }

  /** Runs the stepping timer, and animation frames while the page is visible. */
  private schedule(): void {
    if (this.interval === null) this.interval = this.scheduler.setInterval(() => this.step(false), HIDDEN_STEP_MS);
    if (this.frame === null && !this.scheduler.hidden()) {
      this.frame = this.scheduler.requestFrame(() => {
        this.frame = null;
        this.step(true);
      });
    }
  }

  private step(drawn: boolean): void {
    const sim = this.sim;
    if (!sim) return this.stopLoop();
    const tick = this.currentTick();
    const impacts = this.stream ? this.advanceStreaming(sim, tick, this.stream) : this.advance(sim, tick);
    if (impacts.length) this.sounds?.play(impacts, tick);
    const visible = !this.scheduler.hidden();
    if (!sim.busy && !this.hasRunningThrow()) {
      if (this.view && visible) this.view.render(sim.frame(), false);
      this.stream?.end(tick);
      return this.stopLoop();
    }
    if (drawn && this.view && visible) this.view.render(sim.frame(), false);
    this.stream?.flushIfDue(tick, !visible);
    // An animation frame runs once: the next one is requested here (the timer keeps running by itself).
    if (drawn) this.schedule();
  }

  /** Steps the world to `tick`; returns the impacts heard. */
  private advance(sim: DiceSim, tick: number): DiceImpact[] {
    const caughtUp = sim.advanceTo(tick, MAX_STEPS_PER_CALL);
    this.simTick = caughtUp ? Math.max(this.simTick ?? tick, tick) : null;
    return sim.takeImpacts();
  }

  /**
   * Steps the world to `tick` through every tick divisible by `STREAM_EVERY_TICKS` and samples it there. A world whose
   * tick is not known, or that is more than `MAX_STEPS_PER_CALL` behind, first catches up without samples.
   */
  private advanceStreaming(sim: DiceSim, tick: number, stream: FrameStream): DiceImpact[] {
    const from = this.simTick;
    if (from === null || tick - from > MAX_STEPS_PER_CALL) return this.advance(sim, tick);
    const heard: DiceImpact[] = [];
    for (let t = (Math.floor(from / STREAM_EVERY_TICKS) + 1) * STREAM_EVERY_TICKS; t <= tick; t += STREAM_EVERY_TICKS) {
      const caughtUp = sim.advanceTo(t, MAX_STEPS_PER_CALL);
      const impacts = sim.takeImpacts();
      heard.push(...impacts);
      stream.hear(impacts);
      if (!caughtUp) {
        this.simTick = null;
        return heard;
      }
      this.simTick = t;
      stream.sample(t, sim.frame());
    }
    const rest = this.advance(sim, tick);
    stream.hear(rest);
    return heard.concat(rest);
  }

  private stopLoop(): void {
    if (this.frame !== null) this.scheduler.cancelFrame(this.frame);
    if (this.interval !== null) this.scheduler.clearInterval(this.interval);
    this.frame = null;
    this.interval = null;
  }

  /** A page that is hidden or shown again switches between animation frames and the slow interval. */
  private visibilityChanged(): void {
    // A page shown again draws the dice as they are now (they may have stopped or faded while it was hidden).
    if (!this.scheduler.hidden() && this.view && this.sim) this.view.render(this.sim.frame(), false);
    if (this.frame === null && this.interval === null) return;
    this.schedule();
  }
}
