import { describe, expect, it, vi } from 'vitest';
import { settle } from '../test-support/fake-dom';
import { TICK_MS } from './constants';
import { HIDDEN_STEP_MS, MAX_STEPS_PER_CALL, STILL_MAX_WAIT_MS, TrayController, type TrayHost, type TrayScheduler } from './tray';
import { STREAM_MAX_FRAMES } from './frame-stream';
import type { DiceImpact, DiceSim, DiceThrow, DiceView, FrameDie, ThrowResult, TrayFrame } from './types';

const design = { body: '#000000', ink: '#ffffff', finish: 'matte' } as const;

function aThrow(throwId: string, startTick = 10, seq = 0): DiceThrow {
  return { throwId, seq, startTick, rollerId: 'p1', rollerName: 'Kael', dice: [{ sides: 6, role: 'other', design,
    start: { p: [0, 4, 0], q: [0, 0, 0, 1], v: [0, 0, 0], w: [0, 0, 0] } }] };
}

/** A sim whose throws settle when the test says so. */
class FakeSim implements DiceSim {
  onSettled: ((result: ThrowResult) => void) | null = null;
  added: DiceThrow[] = [];
  removed: string[] = [];
  advanced: Array<[number, number | undefined]> = [];
  disposed = false;
  /** Impacts handed out at the next `takeImpacts`. */
  impacts: DiceImpact[] = [];
  takeImpacts(): DiceImpact[] { return this.impacts.splice(0); }
  /** Throws that settle at the next `advanceTo`. */
  settleNext: ThrowResult[] = [];
  private live = new Set<string>();
  get busy(): boolean { return this.live.size > 0; }
  addThrow(t: DiceThrow): void { this.added.push(t); this.live.add(t.throwId); }
  removeThrow(throwId: string): void { this.removed.push(throwId); this.live.delete(throwId); }
  /** The dice `frame` reports. */
  dice: FrameDie[] = [];
  /** Runs on every `advanceTo` (to hear impacts or change the dice on the way). */
  onAdvance: ((tick: number) => void) | null = null;
  advanceTo(tick: number, maxSteps?: number): boolean {
    this.advanced.push([tick, maxSteps]);
    this.onAdvance?.(tick);
    for (const result of this.settleNext.splice(0)) this.onSettled?.(result);
    return true;
  }
  /** Ends the dice's fade: the world is empty. */
  clear(): void { this.live.clear(); }
  frame(): TrayFrame { return { dice: this.dice.map(die => ({ ...die })) }; }
  dispose(): void { this.disposed = true; }
}

function fakeView() {
  return { attach: vi.fn(), setQuality: vi.fn(), render: vi.fn(), dispose: vi.fn() } satisfies DiceView;
}

function fakeScheduler() {
  let frames = new Map<number, () => void>();
  const intervals = new Map<number, () => void>();
  const timeouts = new Map<number, { callback: () => void; ms: number }>();
  let next = 1;
  let visibility: () => void = () => {};
  const scheduler = {
    hiddenPage: false,
    requestFrame: (callback: () => void) => { frames.set(next, callback); return next++; },
    cancelFrame: (id: number) => { frames.delete(id); },
    setInterval: (callback: () => void, ms: number) => { expect(ms).toBe(HIDDEN_STEP_MS); intervals.set(next, callback); return next++; },
    clearInterval: (id: number) => { intervals.delete(id); },
    setTimeout: (callback: () => void, ms: number) => { timeouts.set(next, { callback, ms }); return next++; },
    clearTimeout: (id: number) => { timeouts.delete(id); },
    /** Runs the timeouts set for `ms`. */
    runTimeouts: (ms: number) => {
      for (const [id, t] of [...timeouts]) if (t.ms === ms) { timeouts.delete(id); t.callback(); }
    },
    hidden: () => scheduler.hiddenPage,
    onVisibilityChange: (callback: () => void) => { visibility = callback; return () => { visibility = () => {}; }; },
    /** Runs the frames requested so far. */
    runFrames: () => {
      const due = frames;
      frames = new Map();
      for (const callback of due.values()) callback();
    },
    runIntervals: () => { for (const callback of [...intervals.values()]) callback(); },
    setHidden: (hidden: boolean) => { scheduler.hiddenPage = hidden; visibility(); },
    get pending() { return { frames: frames.size, intervals: intervals.size }; },
  };
  return scheduler satisfies TrayScheduler;
}

function fixture(options: { show3d?: boolean; simFails?: boolean } = {}) {
  const sims: FakeSim[] = [];
  const view = fakeView();
  const scheduler = fakeScheduler();
  const sent: Array<Record<string, unknown>> = [];
  let now = 1000;
  const host = {
    send: (message: Record<string, unknown>) => { sent.push(message); return true; },
    serverNow: () => now,
    layer: { tag: 'layer' } as unknown as HTMLElement,
    tableChanged: vi.fn(),
  } satisfies TrayHost;
  const loadSim = vi.fn(() => {
    if (options.simFails) return Promise.reject(new Error('no wasm'));
    sims.push(new FakeSim());
    return Promise.resolve(sims.at(-1)!);
  });
  const loadView = vi.fn(() => Promise.resolve(view));
  const sounds = { play: vi.fn() };
  const tray = new TrayController(host, { show3d: options.show3d ?? true, quality: 'high', loadSim, loadView, scheduler, sounds });
  return { tray, sounds, get sim() { return sims.at(-1)!; }, sims, view, scheduler, sent, host, loadSim, loadView, setNow: (ms: number) => { now = ms; } };
}

const ready = (sent: Array<Record<string, unknown>>) => sent.filter(m => m.type === 'diceReady').map(m => m.ready);

describe('TrayController', () => {
  it('loads nothing while the table has physical dice off', async () => {
    const f = fixture();
    f.tray.connected(false);
    f.tray.addThrow(aThrow('t1'));
    await settle();
    expect(f.loadSim).not.toHaveBeenCalled();
    expect(f.loadView).not.toHaveBeenCalled();
    expect(f.sent).toEqual([]);
    expect(f.scheduler.pending).toEqual({ frames: 0, intervals: 0 });
  });

  it('reports ready once the physics loaded, again on every reconnect, and not ready when the table is turned off', async () => {
    const f = fixture();
    f.tray.connected(true);
    expect(ready(f.sent)).toEqual([]);
    await settle();
    expect(ready(f.sent)).toEqual([true]);
    f.tray.connected(true);
    await settle();
    expect(ready(f.sent)).toEqual([true, true]);
    expect(f.sims[0].disposed).toBe(true);
    f.tray.setTable(false);
    expect(ready(f.sent)).toEqual([true, true, false]);
    expect(f.sim.disposed).toBe(true);
    expect(f.view.dispose).toHaveBeenCalled();
    expect(f.host.tableChanged.mock.calls).toEqual([[true], [false]]);
  });

  it('says whether the ready page is visible, again whenever it is hidden or shown', async () => {
    const f = fixture();
    f.scheduler.setHidden(true);
    f.tray.connected(true);
    await settle();
    f.scheduler.setHidden(false);
    f.scheduler.setHidden(true);
    const reports = f.sent.filter(m => m.type === 'diceReady');
    expect(reports).toEqual([
      { type: 'diceReady', ready: true, visible: false },
      { type: 'diceReady', ready: true, visible: true },
      { type: 'diceReady', ready: true, visible: false },
    ]);
    f.tray.setTable(false);
    f.scheduler.setHidden(false);
    expect(f.sent.filter(m => m.type === 'diceReady').slice(3)).toEqual([{ type: 'diceReady', ready: false }]);
  });

  it('reports not ready when the physics cannot be loaded', async () => {
    const f = fixture({ simFails: true });
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    f.tray.connected(true);
    await settle();
    expect(ready(f.sent)).toEqual([false]);
  });

  it('forwards throws to the sim (queued while it loads, resent throws once) and reports every settled throw', async () => {
    const f = fixture();
    f.tray.connected(true);
    f.tray.addThrow(aThrow('late', 12, 0));
    f.tray.addThrow(aThrow('early', 11, 0));
    await settle();
    expect(f.sim.added.map(t => t.throwId)).toEqual(['early', 'late']);
    f.tray.addThrow(aThrow('early', 11, 0));
    expect(f.sim.added).toHaveLength(2);
    f.sim.settleNext.push({ throwId: 'early', values: [5], settledTick: 400 });
    f.scheduler.runFrames();
    expect(f.sent.filter(m => m.type === 'diceResult')).toEqual([{ type: 'diceResult', throwId: 'early', values: [5], settledTick: 400 }]);
  });

  it('steps on host ticks each animation frame while dice roll, and nothing runs when the tray is empty', async () => {
    const f = fixture();
    f.tray.connected(true);
    await settle();
    expect(f.scheduler.pending.frames).toBe(0);
    f.tray.addThrow(aThrow('t1'));
    f.setNow(100 * TICK_MS + 1);
    f.scheduler.runFrames();
    expect(f.sim.advanced.at(-1)).toEqual([100, MAX_STEPS_PER_CALL]);
    expect(f.view.render).toHaveBeenLastCalledWith({ dice: [] }, false);
    expect(f.scheduler.pending.frames).toBe(1);
    f.sim.clear();
    f.scheduler.runFrames();
    expect(f.scheduler.pending.frames).toBe(1);
    f.sim.settleNext.push({ throwId: 't1', values: [1], settledTick: 120 });
    f.scheduler.runFrames();
    expect(f.scheduler.pending).toEqual({ frames: 0, intervals: 0 });
  });

  it('keeps stepping on a slow interval while the page is hidden, without drawing', async () => {
    const f = fixture();
    f.tray.connected(true);
    await settle();
    f.tray.addThrow(aThrow('t1'));
    f.scheduler.setHidden(true);
    expect(f.scheduler.pending.intervals).toBe(1);
    const renders = f.view.render.mock.calls.length;
    f.setNow(500 * TICK_MS);
    f.sim.settleNext.push({ throwId: 't1', values: [3], settledTick: 450 });
    f.scheduler.runIntervals();
    expect(f.sim.advanced.at(-1)).toEqual([500, MAX_STEPS_PER_CALL]);
    expect(f.view.render.mock.calls.length).toBe(renders);
    expect(f.sent.some(m => m.type === 'diceResult' && m.throwId === 't1')).toBe(true);
    f.scheduler.setHidden(false);
    expect(f.view.render.mock.calls.length).toBe(renders + 1);
  });

  it('keeps the timer stepping on a visible page whose animation frames do not come', async () => {
    const f = fixture();
    f.tray.connected(true);
    await settle();
    f.tray.addThrow(aThrow('t1'));
    expect(f.scheduler.pending).toEqual({ frames: 1, intervals: 1 });
    f.setNow(300 * TICK_MS);
    f.sim.settleNext.push({ throwId: 't1', values: [6], settledTick: 290 });
    f.scheduler.runIntervals();
    expect(f.sim.advanced.at(-1)).toEqual([300, MAX_STEPS_PER_CALL]);
    expect(f.sent.some(m => m.type === 'diceResult' && m.throwId === 't1')).toBe(true);
  });

  it('keeps the dice of a throw whose card came before they stopped (same world as everyone), and no longer reports it', async () => {
    const f = fixture();
    f.tray.connected(true);
    await settle();
    f.tray.addThrow(aThrow('fallback'));
    f.tray.addThrow(aThrow('stopped'));
    f.sim.settleNext.push({ throwId: 'stopped', values: [2], settledTick: 30 });
    f.scheduler.runFrames();
    f.tray.rollArrived('stopped');
    f.tray.rollArrived('fallback');
    expect(f.sim.removed).toEqual([]);
    f.sim.settleNext.push({ throwId: 'fallback', values: [5], settledTick: 60 });
    f.scheduler.runFrames();
    expect(f.sent.filter(m => m.type === 'diceResult').map(m => m.throwId)).toEqual(['stopped']);
  });

  it('tells when no dice roll any more: at once on an empty tray, when the running throws stopped, at the latest after a while', async () => {
    const f = fixture();
    f.tray.connected(true);
    await settle();
    let still = false;
    await f.tray.whenStill();
    f.tray.addThrow(aThrow('a'));
    f.tray.addThrow(aThrow('b'));
    void f.tray.whenStill().then(() => { still = true; });
    f.sim.settleNext.push({ throwId: 'a', values: [3], settledTick: 30 });
    f.scheduler.runFrames();
    await settle();
    expect(still).toBe(false);
    f.sim.settleNext.push({ throwId: 'b', values: [4], settledTick: 40 });
    f.scheduler.runFrames();
    await settle();
    expect(still).toBe(true);
    let late = false;
    f.tray.addThrow(aThrow('lost'));
    void f.tray.whenStill().then(() => { late = true; });
    f.scheduler.runTimeouts(STILL_MAX_WAIT_MS);
    await settle();
    expect(late).toBe(true);
  });

  it('waits only for the dice of the asked roller', async () => {
    const f = fixture();
    f.tray.connected(true);
    await settle();
    f.tray.addThrow({ ...aThrow('other'), rollerId: 'p2' });
    let mine = false;
    void f.tray.whenStill(undefined, 'p1').then(() => { mine = true; });
    await settle();
    expect(mine).toBe(true);
    f.tray.addThrow(aThrow('own'));
    let own = false;
    let everyone = false;
    void f.tray.whenStill(undefined, 'p1').then(() => { own = true; });
    void f.tray.whenStill().then(() => { everyone = true; });
    f.sim.settleNext.push({ throwId: 'own', values: [2], settledTick: 30 });
    f.scheduler.runFrames();
    await settle();
    expect(own).toBe(true);
    expect(everyone).toBe(false);
  });

  it('loads the view only while 3D dice are shown, and disposes it when they are turned off', async () => {
    const f = fixture({ show3d: false });
    f.tray.connected(true);
    await settle();
    expect(f.loadView).not.toHaveBeenCalled();
    f.tray.setShow3d(true);
    await settle();
    expect(f.loadView).toHaveBeenCalledWith('high');
    expect(f.view.attach).toHaveBeenCalledWith(f.host.layer);
    f.tray.setQuality('low');
    expect(f.view.setQuality).toHaveBeenLastCalledWith('low');
    f.tray.setShow3d(false);
    expect(f.view.dispose).toHaveBeenCalledOnce();
    f.tray.addThrow(aThrow('t1'));
    f.scheduler.runFrames();
    expect(f.sim.advanced).toHaveLength(1);
  });

  it('throws away a view that finished loading after 3D dice were turned off', async () => {
    const f = fixture();
    f.tray.connected(true);
    f.tray.setShow3d(false);
    await settle();
    expect(f.view.attach).not.toHaveBeenCalled();
    expect(f.view.dispose).toHaveBeenCalledOnce();
  });

  it('hands the impacts of each step to the dice sounds with the tick it stepped to', async () => {
    const f = fixture({ show3d: false });
    f.tray.connected(true);
    await settle();
    f.tray.addThrow(aThrow('t1'));
    const hit: DiceImpact = { tick: 199, kind: 'floor', sides: 6, finish: 'matte', strength: 0.5, x: 0 };
    f.sim.impacts.push(hit);
    f.setNow(200 * TICK_MS + 1);
    f.scheduler.runIntervals();
    expect(f.sounds.play).toHaveBeenCalledWith([hit], 200);
    f.scheduler.runIntervals();
    expect(f.sounds.play).toHaveBeenCalledOnce();
  });

  it('plays no dice sounds while the page is hidden', async () => {
    const f = fixture({ show3d: false });
    f.tray.connected(true);
    await settle();
    f.tray.addThrow(aThrow('t1'));
    f.scheduler.setHidden(true);
    f.sim.impacts.push({ tick: 199, kind: 'floor', sides: 6, finish: 'matte', strength: 0.5, x: 0 });
    f.setNow(200 * TICK_MS + 1);
    f.scheduler.runIntervals();
    expect(f.sounds.play).not.toHaveBeenCalled();
    f.scheduler.setHidden(false);
    const hit: DiceImpact = { tick: 209, kind: 'wall', sides: 6, finish: 'matte', strength: 0.5, x: 0 };
    f.sim.impacts.push(hit);
    f.setNow(210 * TICK_MS + 1);
    f.scheduler.runIntervals();
    expect(f.sounds.play).toHaveBeenCalledWith([hit], 210);
  });
});

describe('TrayController after a reconnect', () => {
  it('starts a fresh world and adds every resent throw before its first step', async () => {
    const f = fixture();
    f.tray.connected(true);
    await settle();
    f.tray.addThrow(aThrow('old'));
    f.scheduler.runFrames();
    f.tray.connected(true);
    f.tray.addThrow(aThrow('old'));
    f.tray.addThrow(aThrow('missed', 5));
    await settle();
    const fresh = f.sims[1];
    expect(fresh.added.map(t => t.throwId)).toEqual(['missed', 'old']);
    expect(fresh.advanced).toEqual([]);
    f.scheduler.runFrames();
    expect(fresh.advanced).toHaveLength(1);
  });

  it('keeps stepping for a throw that starts later while the world is still empty', async () => {
    const f = fixture();
    f.tray.connected(true);
    await settle();
    f.tray.addThrow(aThrow('soon'));
    f.sim.clear();
    f.scheduler.runFrames();
    f.scheduler.runFrames();
    expect(f.sim.advanced).toHaveLength(2);
    f.tray.rollArrived('soon');
    f.scheduler.runFrames();
    expect(f.scheduler.pending).toEqual({ frames: 0, intervals: 0 });
  });
});

const die = (key: string, x = 1.23456): FrameDie => ({ key, sides: 6, design, hidden: false, position: [x, 2, -3.00049],
  rotation: [0.123456, 0, 0, 0.99], opacity: 1 });
const streamed = (sent: Array<Record<string, unknown>>) => sent.filter(m => m.type === 'diceFrames')
  .map(m => m.frames as Array<{ t: number; d: unknown[][]; i: unknown[][] }>);

/** A streaming tray with one die in the air whose sim stepped to tick 100. */
async function streaming() {
  const f = fixture({ show3d: false });
  f.tray.connected(true);
  await settle();
  f.tray.setStream(true);
  f.tray.addThrow(aThrow('t1'));
  f.sim.dice = [die('t1:0')];
  f.setNow(100 * TICK_MS + 1);
  f.scheduler.runIntervals();
  return f;
}

describe('TrayController streaming to the DM app', () => {
  it('samples nothing while streaming is off', async () => {
    const f = fixture({ show3d: false });
    f.tray.connected(true);
    await settle();
    f.tray.addThrow(aThrow('t1'));
    f.sim.dice = [die('t1:0')];
    const frame = vi.spyOn(f.sim, 'frame');
    f.setNow(100 * TICK_MS + 1);
    f.scheduler.runIntervals();
    f.setNow(140 * TICK_MS + 1);
    f.scheduler.runIntervals();
    expect(f.sim.advanced.map(a => a[0])).toEqual([100, 140]);
    expect(frame).not.toHaveBeenCalled();
    expect(streamed(f.sent)).toEqual([]);
  });

  it('samples every fourth tick when one step catches up many ticks, and the sounds still get every impact', async () => {
    const f = await streaming();
    f.sim.onAdvance = tick => f.sim.impacts.push({ tick: tick - 1, kind: 'wall', sides: 6, finish: 'gloss', strength: 0.51234, x: -0.25 });
    // The timer's step catches up 30 ticks (a page whose animation frames do not come).
    f.setNow(130 * TICK_MS + 1);
    f.scheduler.runIntervals();
    expect(f.sim.advanced.map(a => a[0])).toEqual([100, 104, 108, 112, 116, 120, 124, 128, 130]);
    const batches = streamed(f.sent);
    expect(batches).toHaveLength(1);
    expect(batches[0].map(frame => frame.t)).toEqual([104, 108, 112, 116, 120, 124, 128]);
    expect(batches[0][0]).toEqual({ t: 104, d: [['t1:0', 1.235, 2, -3, 0.1235, 0, 0, 0.99, 1]], i: [['wall', 0.512, 6, 'gloss', -0.25]] });
    expect(f.sounds.play).toHaveBeenLastCalledWith(expect.any(Array), 130);
    expect(f.sounds.play.mock.lastCall![0]).toHaveLength(8);
    // The impact heard on the way to tick 130 goes with the next frame (sent at once: the page is hidden now).
    f.scheduler.setHidden(true);
    f.setNow(132 * TICK_MS + 1);
    f.scheduler.runIntervals();
    expect(streamed(f.sent)[1]).toEqual([expect.objectContaining({ t: 132, i: [expect.anything(), expect.anything()] })]);
  });

  it('sends batches of about 100 ms on a visible page, and at most 15 frames per message', async () => {
    const f = await streaming();
    f.setNow(108 * TICK_MS + 1);
    f.scheduler.runIntervals();
    expect(streamed(f.sent)).toEqual([]);
    f.setNow(116 * TICK_MS + 1);
    f.scheduler.runIntervals();
    expect(streamed(f.sent).map(batch => batch.map(frame => frame.t))).toEqual([[104, 108, 112, 116]]);
    f.setNow(200 * TICK_MS + 1);
    f.scheduler.runIntervals();
    const sizes = streamed(f.sent).map(batch => batch.length);
    expect(sizes).toEqual([4, STREAM_MAX_FRAMES, 6]);
  });

  it('sends one empty frame once the tray emptied, then stops', async () => {
    const f = await streaming();
    f.setNow(110 * TICK_MS + 1);
    f.scheduler.runIntervals();
    f.sim.dice = [];
    f.sim.clear();
    f.tray.rollArrived('t1');
    f.setNow(114 * TICK_MS + 1);
    f.scheduler.runIntervals();
    const frames = streamed(f.sent).flat();
    expect(frames.map(frame => [frame.t, frame.d.length])).toEqual([[104, 1], [108, 1], [112, 0]]);
    expect(f.scheduler.pending).toEqual({ frames: 0, intervals: 0 });
    f.tray.addThrow(aThrow('t2'));
    f.setNow(120 * TICK_MS + 1);
    f.scheduler.runIntervals();
    expect(streamed(f.sent).flat()).toHaveLength(3);
  });

  it('stops when the host says so, and after a reconnect until the host picks this page again', async () => {
    const f = await streaming();
    f.tray.setStream(false);
    f.setNow(140 * TICK_MS + 1);
    f.scheduler.runIntervals();
    expect(streamed(f.sent)).toEqual([]);
    f.tray.setStream(true);
    f.tray.connected(true);
    await settle();
    f.tray.addThrow(aThrow('t2'));
    f.sim.dice = [die('t2:0')];
    f.setNow(150 * TICK_MS + 1);
    f.scheduler.runIntervals();
    f.setNow(200 * TICK_MS + 1);
    f.scheduler.runIntervals();
    expect(streamed(f.sent)).toEqual([]);
  });
});
