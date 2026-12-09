// Coins that come to lie on each other keep rocking in Rapier (never under the still speeds); they still settle.
import { describe, expect, it } from 'vitest';
import { REST_TICKS, SETTLE_TICKS, TABLE, THROW_TIMEOUT_TICKS } from './constants';
import { dieShape, readDie } from './geometry';
import { createDiceSim } from './sim';
import type { DiceThrow, DieStart, ThrowDie, ThrowResult } from './types';

function random(seed: number): () => number {
  let a = seed | 0;
  return () => {
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** `count` coins flicked side by side from the bottom edge, as the host flicks them (`DiceTable.spawn`). */
function coinRow(count: number, seed: number): DiceThrow {
  const rand = random(seed * 104729 + 3);
  const r = (lo: number, hi: number) => lo + (hi - lo) * rand();
  const f = Math.fround;
  const centre = r(-3, 3);
  const dice: ThrowDie[] = Array.from({ length: count }, (_, i) => {
    const side = r(-2, 2), up = r(15, 19), speed = r(8, 13);
    const v = [side, up, -speed], length = Math.hypot(side, speed), flip = r(42, 58);
    const w = [-speed / length * flip + r(-2.5, 2.5), r(-2.5, 2.5), -side / length * flip + r(-2.5, 2.5)];
    const half = rand() * Math.PI, c = Math.cos(half), s = Math.sin(half);
    const q = rand() < 0.5 ? [0, s, 0, c] : [c, 0, -s, 0];
    const start: DieStart = {
      p: [f(centre + (i - (count - 1) / 2) * 1.7), 4, f(TABLE.halfDepth - 1.6)],
      q: q.map(f) as DieStart['q'], v: v.map(f) as DieStart['v'], w: w.map(f) as DieStart['w'],
    };
    return { sides: 2, role: 'other', design: { body: '#d9a93a', ink: '#3a2606', finish: 'metal' }, start };
  });
  return { throwId: 'coins', seq: 1, startTick: 100, rollerId: 'p1', rollerName: 'Tester', dice };
}

describe('dice sim rest tolerance', () => {
  it('settles a coin rocking on another coin long before the timeout, lying on a cap', async () => {
    const sim = await createDiceSim();
    const results: ThrowResult[] = [];
    sim.onSettled = r => results.push(r);
    // Six coins of which one ends up on top of another and keeps rocking there (it timed out after 9 s before).
    sim.addThrow(coinRow(6, 24));
    for (let t = 101; t <= 100 + THROW_TIMEOUT_TICKS && results.length === 0; t++) sim.advanceTo(t, Infinity);
    expect(results).toHaveLength(1);
    const ticks = results[0].settledTick - 100;
    expect(ticks).toBeGreaterThanOrEqual(REST_TICKS + SETTLE_TICKS);
    expect(ticks).toBeLessThan(5 * 120);
    const dice = sim.frame().dice;
    // One coin lies on another (higher than a coin on the table), and every coin lies on a cap.
    expect(dice.some(d => d.position[1] > 0.2)).toBe(true);
    for (const d of dice) expect(readDie(dieShape(2), d.rotation).up).toBeGreaterThan(0.93);
    sim.dispose();
  });
});
