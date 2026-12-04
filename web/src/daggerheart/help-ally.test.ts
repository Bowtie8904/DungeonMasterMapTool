// Help an Ally: the v1 help actions, v1 helpAllyDie overrides and v1 help roll options this file covered are retired (task M2);
// v2 help is in help-ally-effect.test.ts. What remains is the core die arithmetic.
import { describe, expect, it } from 'vitest';
import { emptyCharacter, dualityExpression } from './data';
import { helpAllyDie } from './help-ally';

describe('Help an Ally dice', () => {
  it('helps with a d6 unless a v2 help die is larger', () => {
    const c = emptyCharacter('Helper');
    expect(helpAllyDie(c)).toBe(6);
    expect(helpAllyDie(c, undefined, 8)).toBe(8);
  });

  it('keeps fixed help dice separate from own advantage and summed bonuses', () => {
    expect(dualityExpression(2, 1, 12, 12, 10)).toBe('2d12+1d10+2');
    expect(dualityExpression(2, -1, 12, 12, 6, 8)).toBe('2d12-1d8+2');
  });
});
