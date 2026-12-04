import { describe, expect, it } from 'vitest';
import { formatActionReport, parseActionReport } from './action-summary';
import { featureRollOrigin } from './engine';
import { sourceActionLabel } from '../automation-v2/required-texts';
import { emptyCharacter } from './data';
import { legacyFeatureOrigin } from './feature-origin';

describe('action report', () => {
  it.each([
    ['Community - Hearthborne', 'Close-Knit', 'Close-Knit', 'Hearthborne - Close-Knit'],
    ['Community - Freeborne', 'Unbound', 'Unbound', 'Freeborne - Unbound'],
    ['Ancestry - Elf', 'Quick Reactions', 'Quick Reactions (reaction roll)', 'Elf - Quick Reactions (reaction roll)'],
    ['Community - Orderborne', 'Dedicated', 'Dedicated (Hope d20)', 'Orderborne - Dedicated (Hope d20)'],
    ['Community - Duneborne', 'Oasis', 'Reroll downtime die', 'Duneborne - Oasis - Reroll downtime die'],
    ['Ancestry - Human (first)', 'High Stamina', 'Use', 'Human - High Stamina - Use'],
    ['Class feature - Ranger', 'Focus', 'Focus', 'Ranger - Focus'],
    ['Hope feature', 'No Mercy', 'Activate', 'Warrior - No Mercy - Activate'],
    ['Multiclass Bard - Wordsmith foundation', 'Rousing Speech', 'Use', 'Wordsmith - Rousing Speech - Use'],
    ['', 'Custom', 'Custom', 'Custom'],
  ])('titles reports with the feature provenance (the filled default of task TX3a) for %s / %s', (source, name, action, expected) => {
    const c = emptyCharacter('Hero');
    c.className = 'Warrior';
    // Task TX4: the provenance is the row's origin (a stored row's is read from its source text when it loads); a reworded source
    // text with the same origin titles the report the same.
    const origin = legacyFeatureOrigin(source);
    for (const field of ['features', 'heritage'] as const) for (const shown of [source, `${source} (reworded)`]) {
      c.features = [];
      c.heritage = [];
      c[field] = [{ source: shown, ...origin && { origin }, name, text: '' }];
      if (shown === source || origin) expect(sourceActionLabel(source ? featureRollOrigin(c, c[field][0]) : undefined, name, action)).toBe(expected);
    }
  });

  it('preserves equipment sources and deduplicates identical action names', () => {
    expect(sourceActionLabel(undefined, 'Potion', 'Drink')).toBe('Potion - Drink');
    expect(sourceActionLabel(undefined, 'Boost', 'Boost')).toBe('Boost');
  });

  it('round-trips the chat action report', () => {
    const report = { title: 'Minor Health Potion - Drink', character: 'Jitta', lines: ['cleared 2 HP (1d4)'] };
    expect(parseActionReport(formatActionReport(report))).toEqual(report);
    expect(parseActionReport('Jitta: Potion - Drink: cleared 2 HP')).toBeNull();
  });
});
