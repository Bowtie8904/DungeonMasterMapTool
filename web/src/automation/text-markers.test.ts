// Task TX2a: machine markers are separate from shown text, and display data never changes a rule's classification.
import { describe, expect, it } from 'vitest';
import { isPassiveRollModifier } from './runtime';
import type { Rule } from './schema';
import { isRollRewardRule } from './validate';
import { ACTION_REPORT_MARKER, formatActionReport, isDeathMoveReport, parseActionReport } from '../daggerheart/action-summary';
import { formatRestReport, parseRestReport, REST_REPORT_MARKERS } from '../daggerheart/rest-summary';
import { DAMAGE_REPORT_MARKER } from '../daggerheart/damage-summary';

const DISPLAY = { label: 'Rally', description: 'Adds the die.', texts: { applied: 'Rally', name: 'Rally', option: 'Add the die' } } as const;

describe('classification without display data (task TX2a)', () => {
  const modifier: Rule = { id: 'bonus', trigger: { type: 'roll', phase: 'before', on: 'action', activation: 'automatic' },
    steps: [{ type: 'rollModifier', value: 1 }] };
  const reward: Rule = { id: 'reward', trigger: { type: 'roll', phase: 'after', on: 'attack', activation: 'automatic' },
    steps: [{ type: 'rollReward', hope: 1 }] };

  it('a passive roll modifier stays one when it gets a label, description or texts', () => {
    expect(isPassiveRollModifier(modifier)).toBe(true);
    expect(isPassiveRollModifier({ ...modifier, ...DISPLAY })).toBe(true);
    expect(isPassiveRollModifier({ ...modifier, presentation: { hidden: true } })).toBe(false);
    expect(isPassiveRollModifier({ ...modifier, trigger: { ...modifier.trigger, activation: 'optional' } as Rule['trigger'] })).toBe(false);
  });

  it('a roll reward bonus stays one when it gets a label, description or texts', () => {
    expect(isRollRewardRule(reward)).toBe(true);
    expect(isRollRewardRule({ ...reward, ...DISPLAY })).toBe(true);
    expect(isRollRewardRule({ ...reward, presentation: { hidden: true } })).toBe(false);
  });
});

describe('chat report markers (task TX2a)', () => {
  it('report messages start with their protocol markers', () => {
    expect(formatActionReport({ title: 'Rally', character: 'Mira', lines: ['used'] }).split('\n')[0]).toBe(ACTION_REPORT_MARKER);
    expect(formatRestReport({ kind: 'long', subtitle: 'Mira', lines: [] }).split('\n')[0]).toBe(REST_REPORT_MARKERS.long);
    expect(parseRestReport(`${REST_REPORT_MARKERS.short}\nMira\n• a`)).toEqual({ kind: 'short', subtitle: 'Mira', lines: ['a'] });
    expect(parseRestReport('\u{1F3D5}️ LONG REST\nMira')?.kind).toBe('long');
    expect([ACTION_REPORT_MARKER, REST_REPORT_MARKERS.short, REST_REPORT_MARKERS.long, DAMAGE_REPORT_MARKER])
      .toEqual(['ACTION USED', 'SHORT REST', 'LONG REST', 'DAMAGE TAKEN']);
  });

  it('a death-move report is known by the host flag, or by the title form of older hosts', () => {
    const report = parseActionReport('ACTION USED\nAny wording\nMira')!;
    expect(isDeathMoveReport({ deathMoveReport: true }, report.title)).toBe(true);
    expect(isDeathMoveReport({}, report.title)).toBe(false);
    expect(isDeathMoveReport({}, 'Death move - Blaze of Glory')).toBe(true);
  });
});
