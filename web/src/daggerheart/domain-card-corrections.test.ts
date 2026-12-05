import { describe, expect, it } from 'vitest';
import { maximizeDamageDie, maximizableDamageDice } from './engine';

describe('domain-card damage corrections', () => {
  it('maximizes exactly one die while preserving mixed dice and keep-highest pools', () => {
    expect(maximizableDamageDice('2d8kh1+1d6+3')).toEqual([{ index: 0, sides: 8 }, { index: 1, sides: 8 }, { index: 2, sides: 6 }]);
    expect(maximizeDamageDie('2d8kh1+1d6+3', 1)).toBe('1d8kh0+8+1d6+3');
    expect(maximizeDamageDie('2d8kh1+1d6+3', 2)).toBe('2d8kh1+6+3');
    expect(() => maximizeDamageDie('1d8-1d6', 1)).toThrow();
  });
});
