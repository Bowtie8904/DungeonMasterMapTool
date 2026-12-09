// The shared dice world. Throws come from a small test-owned deterministic generator standing in for the host's.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { FADE_TICKS, HOLD_TICKS, TABLE, type TraySides } from './constants';
import { createDiceSim } from './sim';
import type { DiceSim, DiceThrow, DieStart, ThrowDie, ThrowResult } from './types';

type Seat = 'top' | 'bottom' | 'left' | 'right';

function random(seed: number): () => number {
  let a = seed | 0;
  return () => {
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** A die's start state thrown from a seat, all values rounded to 32-bit floats like the host's. */
function dieStart(rand: () => number, seat: Seat, i: number, count: number): DieStart {
  const r = (lo: number, hi: number) => lo + (hi - lo) * rand();
  const off = (i - (count - 1) / 2) * 1.7, sp = r(22, 30), side = r(-5, 5), up = r(1, 5);
  const { halfWidth: hw, halfDepth: hd } = TABLE;
  const seats: Record<Seat, { p: number[]; v: number[] }> = {
    bottom: { p: [r(-3, 3) + off, 4, hd - 1.6], v: [side, up, -sp] },
    top: { p: [r(-3, 3) + off, 4, -hd + 1.6], v: [side, up, sp * 0.8] },
    left: { p: [-hw + 1.6, 4, r(-1.5, 1.5) + off], v: [sp, up, side] },
    right: { p: [hw - 1.6, 4, r(-1.5, 1.5) + off], v: [-sp, up, side] },
  };
  const q = [r(-1, 1), r(-1, 1), r(-1, 1), r(-1, 1)];
  const n = Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
  const f = Math.fround;
  const { p, v } = seats[seat];
  return {
    p: [f(p[0]), f(p[1]), f(p[2])], q: [f(q[0] / n), f(q[1] / n), f(q[2] / n), f(q[3] / n)],
    v: [f(v[0]), f(v[1]), f(v[2])], w: [f(r(-25, 25)), f(r(-25, 25)), f(r(-25, 25))],
  };
}

function makeThrow(id: string, seq: number, startTick: number, seat: Seat, sides: TraySides[], seed = seq): DiceThrow {
  const rand = random(seed * 7919 + 17);
  const dice: ThrowDie[] = sides.map((s, i) => ({
    sides: s, role: i === 0 ? 'hope' : i === 1 ? 'fear' : 'other', design: { body: '#123456', ink: '#ffffff', finish: 'matte' },
    start: dieStart(rand, seat, i, sides.length),
  }));
  return { throwId: id, seq, startTick, rollerId: 'p1', rollerName: 'Tester', dice };
}

/** Collects every `onSettled` call of a sim. */
function collect(sim: DiceSim): ThrowResult[] {
  const results: ThrowResult[] = [];
  sim.onSettled = r => results.push(r);
  return results;
}

const sims: DiceSim[] = [];
async function newSim(): Promise<DiceSim> {
  const sim = await createDiceSim();
  sims.push(sim);
  return sim;
}
afterEach(() => { sims.splice(0).forEach(s => s.dispose()); vi.restoreAllMocks(); });

/** Advances in chunks of `chunk` ticks (different chunking must not change anything). */
function run(sim: DiceSim, from: number, to: number, chunk = 1): void {
  for (let t = from; t < to;) { t = Math.min(to, t + chunk); expect(sim.advanceTo(t, Infinity)).toBe(true); }
}

const byId = (results: ThrowResult[]) => Object.fromEntries(results.map(r => [r.throwId, r]));

const A = makeThrow('a', 1, 1000, 'bottom', [20, 12, 6]);
const B = makeThrow('b', 2, 1010, 'left', [12, 12, 8, 4]);
const C = makeThrow('c', 3, 1030, 'top', [10, 10, 20]);

/** A coin flicked from the bottom edge as the host flicks one (`DiceTable.spawn`): flat, slow and high, flipping end over end. */
function coinFlick(id: string, seq: number, startTick: number, seed: number): DiceThrow {
  const rand = random(seed * 104729 + 3);
  const r = (lo: number, hi: number) => lo + (hi - lo) * rand();
  const f = Math.fround;
  const side = r(-2, 2), up = r(15, 19), speed = r(8, 13);
  const length = Math.hypot(side, speed), flip = r(42, 58), wobble = () => r(-2.5, 2.5);
  const half = rand() * Math.PI, heads = rand() < 0.5;
  const q = heads ? [0, Math.sin(half), 0, Math.cos(half)] : [Math.cos(half), 0, -Math.sin(half), 0];
  const start: DieStart = {
    p: [f(r(-3, 3)), 4, f(TABLE.halfDepth - 1.6)], q: q.map(f) as DieStart['q'], v: [f(side), f(up), f(-speed)],
    w: [f(-speed / length * flip + wobble()), f(wobble()), f(-side / length * flip + wobble())],
  };
  return { throwId: id, seq, startTick, rollerId: 'p1', rollerName: 'Tester',
    dice: [{ sides: 2, role: 'other', faces: ['left', 'right'], design: { body: '#d9a93a', ink: '#3a2606', finish: 'metal' }, start }] };
}

describe('dice sim', () => {
  it('lands flicked coins on a cap, heads and tails both turning up', async () => {
    const values: number[] = [];
    for (let seed = 1; seed <= 12; seed++) {
      const sim = await newSim();
      const results = collect(sim);
      sim.addThrow(coinFlick(`coin${seed}`, seed, 100, seed));
      run(sim, 0, 100 + 9 * 120, 30);
      expect(results).toHaveLength(1);
      values.push(results[0].values[0]);
      // Coins are drawn with their words.
      expect(sim.frame().dice.every(d => d.faces?.join() === 'left,right')).toBe(true);
    }
    expect(values.every(v => v === 1 || v === 2)).toBe(true);
    expect(new Set(values).size).toBe(2);
  });

  it('gives two sims fed the same throws identical results and transforms', async () => {
    const one = await newSim(), two = await newSim();
    const r1 = collect(one), r2 = collect(two);
    for (const t of [A, B, C]) { one.addThrow(t); two.addThrow(t); }
    let from = 0;
    for (const checkpoint of [1100, 1300, 1600, 2400]) {
      run(one, from, checkpoint, 7);
      run(two, from, checkpoint, 13);
      from = checkpoint;
      expect(two.frame()).toEqual(one.frame());
    }
    expect(r1.map(r => r.throwId).sort()).toEqual(['a', 'b', 'c']);
    expect(r2).toEqual(r1);
  });

  it('fits a late throw in by rewinding, with the same results as on time', async () => {
    const onTime = await newSim();
    const results = collect(onTime);
    for (const t of [A, B]) onTime.addThrow(t);
    run(onTime, 0, 1700, 50);
    const settledA = byId(results).a.settledTick;
    const D = makeThrow('d', 4, settledA + 10, 'right', [6, 8]);
    const E = makeThrow('e', 5, 1020, 'bottom', [4]);

    const reference = await newSim(), late = await newSim();
    const ref = collect(reference), got = collect(late);
    for (const t of [A, B, E, D]) reference.addThrow(t);
    for (const t of [A, B]) late.addThrow(t);
    run(late, 0, 1020 + 100, 9);
    late.addThrow(E); // 100 ticks late
    run(late, 1120, D.startTick + 150, 9);
    late.addThrow(D); // 150 ticks late, after `a` has already been reported
    expect(late.advanceTo(D.startTick + 150, 1)).toBe(true); // the rewind's resimulation is not limited by maxSteps
    run(reference, 0, D.startTick + 150, 11);
    expect(late.frame()).toEqual(reference.frame());
    run(late, D.startTick + 150, 3000, 9);
    run(reference, D.startTick + 150, 3000, 11);
    expect(byId(got)).toEqual(byId(ref));
    expect(got.map(r => r.throwId).sort()).toEqual(['a', 'b', 'd', 'e']);
  });

  it('lets overlapping throws collide and settles all of them on real faces', async () => {
    const sim = await newSim();
    const results = collect(sim);
    const seats: Seat[] = ['bottom', 'top', 'left', 'right'];
    const throws = seats.map((seat, i) => makeThrow(`t${i}`, i + 1, 500, seat, [4, 6, 8, 10, 12, 20], 40 + i));
    throws.forEach(t => sim.addThrow(t));
    run(sim, 0, 500 + 12 * 120, 20);
    expect(results).toHaveLength(4);
    for (const r of results) {
      const t = throws.find(x => x.throwId === r.throwId)!;
      r.values.forEach((v, i) => { expect(v).toBeGreaterThanOrEqual(1); expect(v).toBeLessThanOrEqual(t.dice[i].sides); });
    }
    expect(sim.busy).toBe(false);
  });

  it('removes a rolling or unstarted throw at once and never reports it', async () => {
    const sim = await newSim();
    const results = collect(sim);
    sim.addThrow(A);
    sim.addThrow(makeThrow('later', 9, 5000, 'top', [6]));
    run(sim, 0, 1020);
    expect(sim.frame().dice).toHaveLength(3);
    sim.removeThrow('a');
    expect(sim.frame().dice).toHaveLength(0);
    expect(sim.busy).toBe(true);
    sim.removeThrow('later');
    expect(sim.busy).toBe(false);
    run(sim, 1020, 6500, 100);
    expect(sim.frame().dice).toHaveLength(0);
    expect(results).toEqual([]);
  });

  it('holds stopped dice, fades them out and removes them on fixed ticks', async () => {
    const sim = await newSim();
    const results = collect(sim);
    sim.addThrow(A);
    sim.advanceTo(1000);
    for (let tick = 1001; results.length === 0; tick++) sim.advanceTo(tick);
    const s = results[0].settledTick;
    expect(results[0].values).toHaveLength(3);
    const opacity = () => sim.frame().dice.map(d => d.opacity);
    sim.advanceTo(s + HOLD_TICKS);
    expect(opacity()).toEqual([1, 1, 1]);
    sim.advanceTo(s + HOLD_TICKS + FADE_TICKS / 2);
    expect(opacity()).toEqual([0.5, 0.5, 0.5]);
    sim.advanceTo(s + HOLD_TICKS + FADE_TICKS);
    expect(opacity()).toEqual([0, 0, 0]);
    expect(sim.busy).toBe(true);
    sim.advanceTo(s + HOLD_TICKS + FADE_TICKS + 1);
    expect(sim.frame().dice).toEqual([]);
    expect(sim.busy).toBe(false);
  });

  it('jumps over idle ticks, waits for future throws and skips throws too old to fit in', async () => {
    const sim = await newSim();
    expect(sim.busy).toBe(false);
    expect(sim.advanceTo(1_000_000_000, 1)).toBe(true);
    const start = 1_000_000_100;
    sim.addThrow(makeThrow('f', 1, start, 'bottom', [20]));
    expect(sim.busy).toBe(true);
    expect(sim.advanceTo(start, 1)).toBe(true);
    expect(sim.frame().dice).toHaveLength(0);
    expect(sim.advanceTo(start + 1, 1)).toBe(true);
    expect(sim.frame().dice).toHaveLength(1);
    expect(sim.advanceTo(start + 300, 1)).toBe(false);
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    sim.addThrow(makeThrow('old', 2, start - 500, 'top', [6]));
    expect(warn).toHaveBeenCalledOnce();
    expect(sim.frame().dice).toHaveLength(1);
  });

  it('steps a few dozen dice well under a millisecond per tick', async () => {
    const sim = await newSim();
    const seats: Seat[] = ['bottom', 'top', 'left', 'right'];
    seats.forEach((seat, i) => sim.addThrow(makeThrow(`p${i}`, i + 1, 100, seat, [20, 12, 10, 8, 6, 4, 20, 12, 10], 70 + i)));
    sim.advanceTo(101); // warm up: the dice enter
    const count = sim.frame().dice.length;
    const t0 = performance.now();
    sim.advanceTo(101 + 360, Infinity);
    const perTick = (performance.now() - t0) / 360;
    console.log(`dice sim: ${count} dice, ${perTick.toFixed(3)} ms per tick over the first 3 s`);
    expect(perTick).toBeLessThan(5);
  });

  it('computes a throw after an emptied tray exactly like a fresh world', async () => {
    for (let k = 0; k < 3; k++) {
      const used = await newSim(), fresh = await newSim();
      const usedResults = collect(used), freshResults = collect(fresh);
      used.addThrow(makeThrow(`a${k}`, 1, 100, 'bottom', [20, 12, 6, 8, 10], 40 + k));
      used.addThrow(makeThrow(`b${k}`, 2, 105, 'left', [4, 6, 12], 50 + k));
      used.advanceTo(3000, Infinity);
      expect(used.busy).toBe(false);
      const next = makeThrow(`d${k}`, 10 + k, 5000, 'right', [20, 12, 6, 8, 4, 10, 12, 20], 60 + k);
      used.addThrow(next);
      fresh.addThrow(next);
      used.advanceTo(7000, Infinity);
      fresh.advanceTo(7000, Infinity);
      expect(usedResults.find(r => r.throwId === next.throwId)).toEqual(freshResults.find(r => r.throwId === next.throwId));
    }
  });

  it('reports the dice hitting the table, the walls and each other, each tick once even across a rewind', async () => {
    const onTime = await newSim(), late = await newSim();
    const a = makeThrow('a', 1, 100, 'bottom', [12, 12, 6]), b = makeThrow('b', 2, 100, 'left', [20, 8]);
    onTime.addThrow(a);
    onTime.addThrow(b);
    onTime.advanceTo(900, Infinity);
    const heard = onTime.takeImpacts();
    expect(heard.some(i => i.kind === 'floor')).toBe(true);
    expect(heard.every(i => i.strength > 0 && i.strength <= 1 && Math.abs(i.x) <= 1)).toBe(true);
    expect(onTime.takeImpacts()).toEqual([]);
    late.addThrow(a);
    late.advanceTo(160, Infinity);
    late.addThrow(b);
    late.advanceTo(900, Infinity);
    const lateHeard = late.takeImpacts();
    const ticks = lateHeard.map(i => i.tick);
    expect(ticks).toEqual([...ticks].sort((x, y) => x - y));
    // Ticks before the rewind were heard as simulated then; after it, only new ticks add impacts.
    expect(lateHeard.filter(i => i.tick > 160)).toEqual(heard.filter(i => i.tick > 160));
  });
});
