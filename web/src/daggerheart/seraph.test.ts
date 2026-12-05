import { afterEach, describe, expect, it, vi } from 'vitest';
import { rollLocal } from './engine';

// The core die sampling of the Seraph's automation; prayer-dice-pool.test.ts covers the Prayer Dice.
afterEach(() => vi.restoreAllMocks());

describe('Seraph catalog automation', () => {
  it('takes an independent uniform sample per die and retains legitimate repeated faces', () => {
    const random = vi.spyOn(Math, 'random');
    for (const sample of [0, 0.24999, 0.25, 0.49999, 0.5, 0.74999, 0.75, 0.99999]) random.mockReturnValueOnce(sample);
    expect(Array.from({ length: 8 }, () => rollLocal('1d4'))).toEqual([1, 1, 2, 2, 3, 3, 4, 4]);
    expect(random).toHaveBeenCalledTimes(8);
  });
});
