// A throw whose dice never count as settled is read as it lies after THROW_TIMEOUT_TICKS.
import { describe, expect, it, vi } from 'vitest';
import { THROW_TIMEOUT_TICKS } from './constants';
import { createDiceSim } from './sim';
import type { ThrowResult } from './types';

vi.mock('./constants', async importOriginal => ({ ...await importOriginal<typeof import('./constants')>(), SETTLE_TICKS: 1e9 }));

describe('dice sim timeout', () => {
  it('reads the dice as they lie when the throw times out', async () => {
    const sim = await createDiceSim();
    const results: ThrowResult[] = [];
    sim.onSettled = r => results.push(r);
    const f = Math.fround;
    sim.addThrow({
      throwId: 'slow', seq: 1, startTick: 50, rollerId: 'p1', rollerName: 'Tester',
      dice: [20, 6].map((sides, i) => ({
        sides: sides as 20 | 6, role: 'other' as const, design: { body: '#000000', ink: '#ffffff', finish: 'matte' as const },
        start: { p: [f(i * 3 - 1.5), 3, 0], q: [0, 0, 0, 1], v: [f(4 - i * 8), 2, f(1.5)], w: [5, f(-3.5), 2] },
      })),
    });
    expect(sim.advanceTo(50 + THROW_TIMEOUT_TICKS, Infinity)).toBe(true);
    expect(results).toEqual([]);
    sim.advanceTo(50 + THROW_TIMEOUT_TICKS + 1);
    expect(results).toHaveLength(1);
    expect(results[0].settledTick).toBe(50 + THROW_TIMEOUT_TICKS);
    expect(results[0].values[0]).toBeGreaterThanOrEqual(1);
    expect(results[0].values[0]).toBeLessThanOrEqual(20);
    expect(results[0].values[1]).toBeGreaterThanOrEqual(1);
    expect(results[0].values[1]).toBeLessThanOrEqual(6);
    sim.dispose();
  });
});
