import { describe, expect, it } from 'vitest';
import { IMPACT_MIN, JUMP, RESTING, STRENGTH_OCTAVES, impactStrength, isHit } from './sim-impacts';

describe('dice impacts', () => {
  it('hears a new contact or a sudden jump in force, not a die resting or sliding', () => {
    expect(isHit(IMPACT_MIN, 0)).toBe(true);
    expect(isHit(IMPACT_MIN * 0.9, 0)).toBe(false);
    expect(isHit(IMPACT_MIN * 2, RESTING)).toBe(true);
    expect(isHit(IMPACT_MIN * 2, IMPACT_MIN * 2 / JUMP + 0.1)).toBe(false);
    expect(isHit(IMPACT_MIN * 4, IMPACT_MIN)).toBe(true);
  });

  it('grows louder with the force, from quiet to full strength', () => {
    expect(impactStrength(IMPACT_MIN * 0.5)).toBe(0);
    expect(impactStrength(IMPACT_MIN)).toBeGreaterThan(0);
    expect(impactStrength(IMPACT_MIN * 4)).toBeGreaterThan(impactStrength(IMPACT_MIN * 2));
    expect(impactStrength(IMPACT_MIN * 2 ** (STRENGTH_OCTAVES + 2))).toBe(1);
  });
});
