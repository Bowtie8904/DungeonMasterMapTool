import { describe, expect, it } from 'vitest';
import { appliedText, damageResult, isPlayerDamageRoll, targetMarks, minionSize, modifiedDamage, parseThresholds, rollDamageType, statblockDefense, type DamageTarget } from './dm-apply-damage';
import type { RollMessage } from './protocol';

const passive = (name: string, description: string) => ({ name, classification: 'Passive', description });
const target = (extra: Partial<DamageTarget> = {}): DamageTarget => ({
  tokenId: 't1', name: 'Skeleton Warrior', markedHp: 2, maxHp: 6, dead: false, hidden: false, thresholds: '7/13', features: [], ...extra,
});
const roll = (extra: Partial<RollMessage> = {}): RollMessage =>
  ({ id: 1, ts: 1000, fromId: 'p1', from: 'Kael', expression: '2d8+3', rolls: [6, 5], total: 14, source: 'damage', ...extra } as RollMessage);

describe('Apply damage', () => {
  it('is offered on open player damage rolls only', () => {
    expect(isPlayerDamageRoll(roll())).toBe(true);
    expect(isPlayerDamageRoll(roll({ source: 'damage,magicdamage,spelldamage' }))).toBe(true);
    expect(isPlayerDamageRoll(roll({ fromId: 'dm' })), 'the DM\'s own rolls').toBe(false);
    expect(isPlayerDamageRoll(roll({ source: 'damage,takedamage' })), 'damage players take').toBe(false);
    expect(isPlayerDamageRoll(roll({ kind: 'duality', source: 'attack' }))).toBe(false);
    expect(isPlayerDamageRoll(roll({ source: 'heal' }))).toBe(false);
    expect(rollDamageType(roll())).toBe('physical');
    expect(rollDamageType(roll({ source: 'damage,magicdamage' }))).toBe('magic');
    expect(rollDamageType(roll({ source: 'damage,spelldamage' }))).toBe('magic');
  });

  it('reads thresholds and Minion (X) from the statblock', () => {
    expect(parseThresholds(' 8 / 15 ')).toEqual([8, 15]);
    expect(parseThresholds('None')).toBeNull();
    expect(minionSize(target({ features: [passive('Minion (4)', 'The Zombie is defeated when they take any damage.')] }))).toBe(4);
    expect(minionSize(target())).toBeNull();
  });

  it('finds unconditional resistance, immunity and double damage in Passive features', () => {
    const golem = target({ features: [passive('Only Bones', 'The Warrior is resistant to physical damage.')] });
    expect(statblockDefense(golem, 'physical')).toMatchObject({ modifier: 'resistant', feature: 'Only Bones' });
    expect(statblockDefense(golem, 'magic')).toBeNull();
    expect(statblockDefense(target({ features: [passive('Specter', 'The Banshee has resistance to physical damage. Mark a Stress to move.')] }), 'physical')?.modifier).toBe('resistant');
    const titan = target({ features: [passive('Merely a Projection', 'The Titan appears as a projection. They have immunity to physical damage and resistance to magic damage.')] });
    expect(statblockDefense(titan, 'physical')?.modifier).toBe('immune');
    expect(statblockDefense(titan, 'magic')?.modifier).toBe('resistant');
    const legion = target({ features: [passive('Necroplasmic', 'The Legion is immune to physical damage and takes double magic damage.')] });
    expect(statblockDefense(legion, 'physical')?.modifier).toBe('immune');
    expect(statblockDefense(legion, 'magic')?.modifier).toBe('double');
    expect(statblockDefense(target({ features: [passive('Aura', 'It has resistance to all damage.')] }), 'magic')?.modifier).toBe('resistant');
    // Conditional sentences and Action or Reaction features are left to the DM.
    expect(statblockDefense(target({ features: [passive('Stonestrider', 'While within stone, they are immune to all damage.')] }), 'physical')).toBeNull();
    expect(statblockDefense(target({ features: [{ name: 'Shroud', classification: 'Action', description: 'The target has resistance to all damage.' }] }), 'physical')).toBeNull();
    expect(statblockDefense(target({ features: [passive('Made of Straw', 'The Scarecrow takes double damage from fire.')] }), 'physical')).toBeNull();
  });

  it('marks the DM HP and Stress, and Stress past the free Stress as exactly 1 HP', () => {
    const skeleton = { markedHp: 2, maxHp: 6, markedStress: 1, maxStress: 3 };
    expect(targetMarks(skeleton, 3, 2)).toMatchObject({ hp: 3, stress: 2, stressHp: false, hpTotal: 3, defeated: false });
    expect(targetMarks(skeleton, 3, 5)).toMatchObject({ hp: 3, stress: 2, stressHp: true, hpTotal: 4, defeated: true, freeStress: 2 });
    expect(targetMarks(skeleton, 9, 0)).toMatchObject({ hp: 4, hpTotal: 4, defeated: true });
    expect(targetMarks({ markedHp: 0, maxHp: 6, markedStress: 3, maxStress: 3 }, 0, 1)).toMatchObject({ stress: 0, stressHp: true, hpTotal: 1, freeStress: 0 });
    expect(targetMarks({ markedHp: 0, maxHp: 6 }, 0, 1), 'no Stress track').toMatchObject({ stressHp: true, hpTotal: 1 });
    expect(appliedText({ hp: 4, adjust: 1, stress: 1, stressHp: false, defeated: true })).toBe('4 HP (3 +1), 1 Stress, defeated');
    expect(appliedText({ hp: 5, adjust: 1, stress: 2, stressHp: true, defeated: false })).toBe('5 HP (3 +1), 2 Stress, 1 HP from Stress');
    expect(appliedText({ hp: 2, adjust: -1, defeated: false })).toBe('2 HP (3 −1)');
    expect(appliedText({ hp: 0, stress: 1, defeated: false })).toBe('0 HP, 1 Stress');
    expect(appliedText({ hp: 0, defeated: false })).toBe('no damage');
  });

  it('works out HP from the thresholds after the modifier, Massive Damage included', () => {
    expect(modifiedDamage(13, 'resistant')).toBe(7);
    expect(modifiedDamage(13, 'immune')).toBe(0);
    expect(modifiedDamage(13, 'double')).toBe(26);
    expect(damageResult(6, 'normal', target())).toMatchObject({ hp: 1, defeated: false });
    expect(damageResult(14, 'normal', target())).toMatchObject({ hp: 3, defeated: false });
    expect(damageResult(14, 'resistant', target())).toMatchObject({ effective: 7, hp: 2 });
    expect(damageResult(14, 'immune', target())).toMatchObject({ effective: 0, hp: 0, defeated: false, label: 'No damage' });
    // 26 is twice Severe (13): 4 HP, capped at the 4 HP left, which defeats it.
    expect(damageResult(26, 'normal', target())).toMatchObject({ hp: 4, defeated: true });
    expect(damageResult(14, 'double', target({ markedHp: 0 }))).toMatchObject({ effective: 28, hp: 4, defeated: false });
    expect(damageResult(14, 'normal', target({ markedHp: 4 }))).toMatchObject({ hp: 2, defeated: true });
    expect(damageResult(1, 'normal', target({ thresholds: 'None', markedHp: 0, maxHp: 1 }))).toMatchObject({ hp: 1, defeated: true, label: 'Defeated' });
  });
});
