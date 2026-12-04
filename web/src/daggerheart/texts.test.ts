import { describe, expect, it } from 'vitest';
import cases from '../../../src/test/resources/dmmt/text-template-cases.json';
import { applyReportLines, countText, damageRollLabel, formatText, noUsesLeftText, notEnoughTrackText, plural, pluralName, templatePlaceholders,
  trackCountText, trackNoun, validateCatalogTexts, validateTexts } from './texts';
import { actionButtonText, blockedTitle, optionRowParts } from './engine';
import type { ActionDef } from '../automation-v2/v1-types';
import { catalogFiles, liveCatalog } from '../catalog-fixtures';

describe('formatText', () => {
  it('matches the shared conformance cases', () => {
    for (const c of cases as { template: string; vars: Record<string, string | number>; expected: string }[]) {
      expect(formatText(c.template, c.vars), c.template).toBe(c.expected);
    }
  });
  it('lists placeholders', () => {
    expect(templatePlaceholders('{a} {{b}} {c}')).toEqual(['a', 'c']);
  });
});

describe('damageRollLabel', () => {
  it.each([
    ['Successful Power Push', 'Successful Power Push damage'],
    ['Successful Ice Spike', 'Successful Ice Spike damage'],
    ['Successful Fireball: damage', 'Successful Fireball: damage'],
    ['Blood Spike: mark a Stress, roll d10 damage', 'Blood Spike: mark a Stress, roll d10 damage'],
    ['Siphon Essence: roll d12+4 damage (once per long rest)', 'Siphon Essence: roll d12+4 damage (once per long rest)'],
    ['Damage', 'Damage'],
    ['Sword', 'Sword damage'],
  ])('labels %s without redundant damage', (label, expected) => {
    expect(damageRollLabel(label)).toBe(expected);
  });
});

describe('catalog button labels', () => {
  it('does not repeat the enclosing feature name on an action button', () => {
    const checked: string[] = [];
    function check(value: unknown, path: string, owner = ''): void {
      if (Array.isArray(value)) { value.forEach((item, i) => check(item, `${path}[${i}]`, owner)); return; }
      if (!value || typeof value !== 'object') return;
      const record = value as Record<string, unknown>;
      const name = typeof record.name === 'string' ? record.name : owner;
      // v2 action rules (converted maintained entries, task R3 onwards) are checked as their v1 actions were.
      const v2Action = /\.rules\[\d+\]$/.test(path) && typeof record.trigger === 'object' && record.trigger !== null
        && (record.trigger as { type?: unknown }).type === 'action';
      if (name && (/\.(?:actions|conditionalActions)\[\d+\]$/.test(path) || v2Action) && typeof record.label === 'string') {
        const template = record.texts && typeof record.texts === 'object'
          && 'button' in record.texts && typeof record.texts.button === 'string' ? record.texts.button : undefined;
        const button = actionButtonText(template ?? record.label, { source: name }, '');
        const escaped = name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
        if (button.toLowerCase() !== name.toLowerCase()) {
          expect(button, path).not.toMatch(new RegExp(`\\b${escaped}\\b`, 'i'));
        }
        checked.push(path);
      }
      for (const [key, child] of Object.entries(record)) check(child, `${path}.${key}`, name);
    }
    for (const file of catalogFiles()) {
      check(liveCatalog(file), file);
    }
    // The walk reads v1 actions; every v2 rewrite of the maintained catalogs (task K8: 92 left) leaves fewer of them.
    expect(checked.length).toBeGreaterThan(50);
  });
});

describe('validateCatalogTexts', () => {
  it('names the file and path of bad texts', () => {
    const doc = { entries: [{ automation: { actions: [{ id: 'a', texts: { button: '{nope}' } }] } }] };
    expect(validateCatalogTexts('f.json', doc)).toEqual(['f.json entries[0].automation.actions[0].texts: texts.button uses unknown placeholder {nope}'.replace('texts: texts', 'texts: texts')]);
  });
});

describe('validateTexts', () => {
  it('accepts valid texts and reports problems', () => {
    expect(validateTexts({ button: 'Use {source}', report: ['{effects}'] }, 'x')).toEqual([]);
    expect(validateTexts({ button: '{nope}' }, 'x')).toHaveLength(1);
    expect(validateTexts({ button: '{effects}' }, 'x')).toHaveLength(1);
    expect(validateTexts({ bogus: 'a' }, 'x')).toHaveLength(1);
    expect(validateTexts({ report: 'a' }, 'x')).toHaveLength(1);
  });
});

describe('applied texts', () => {
  it('keeps the cost suffix automatic', () => {
    expect(actionButtonText('Drink it', {}, '1 Hope')).toBe('Drink it (1 Hope)');
    expect(actionButtonText('Use', {}, '')).toBe('Use');
  });
  it('keeps "spent" first in reports', () => {
    expect(applyReportLines({ report: ['{actor} feels better', '{effects}'] }, ['spent 1 Hope', 'Cleared 2 HP'], { actor: 'Ayla' }, true))
      .toEqual(['spent 1 Hope', 'Ayla feels better', 'Cleared 2 HP']);
    expect(applyReportLines(undefined, ['a'], {})).toEqual(['a']);
  });
  it('keeps the cost line by structure, not by its text (task TX2a)', () => {
    // A cost line with any wording stays first when the caller says it leads; a line that only reads like one does not.
    expect(applyReportLines({ report: ['{effects}', 'done'] }, ['paid: 1 Hope', 'Cleared 2 HP'], {}, true)).toEqual(['paid: 1 Hope', 'Cleared 2 HP', 'done']);
    expect(applyReportLines({ report: ['first', '{effects}'] }, ['spent 1 Hope', 'Cleared 2 HP'], {}, false)).toEqual(['first', 'spent 1 Hope', 'Cleared 2 HP']);
  });
});

describe('per-field overrides', () => {
  // The v1 roll option texts (rollOptionText, rollOptionAppliedLabel) were retired (task M2).
  it('formats option and blocked texts', () => {
    const option = { label: 'Boost', texts: { name: '{source}', option: 'Big {label}', applied: 'Used {source}' } };
    const s = { source: 'Card', origin: undefined, option } as Parameters<typeof optionRowParts>[0];
    expect(optionRowParts(s)).toEqual({ name: 'Card', text: 'Big Boost' });
    // Task TX2b: both texts are required, never defaulted.
    expect(() => optionRowParts({ ...s, option: { id: 'boost', label: 'Boost', texts: { option: 'Big' } } })).toThrow('Mitigation option "boost" has no texts.name');
    expect(optionRowParts({ ...s, option: { label: 'Boost', texts: { name: 'Nm', option: 'Does it' } } } as typeof s)).toEqual({ name: 'Nm', text: 'Does it' });
    expect(blockedTitle({ label: 'X', texts: { blocked: 'Nope.' } } as ActionDef, 'No Hope', {})).toBe('Nope. No Hope');
    expect(blockedTitle({ label: 'X' } as ActionDef, 'No Hope', {})).toBe('No Hope');
  });
});

// Task TX0: count-dependent wording; TextTemplatesTest.countWording pins the same outputs on the host.
describe('count wording', () => {
  it('uses the singular for exactly 1 and the plural otherwise', () => {
    expect([plural(1, 'die', 'dice'), plural(0, 'die', 'dice'), plural(2, 'die', 'dice')]).toEqual(['die', 'dice', 'dice']);
    expect([countText(1, 'result', 'results'), countText(3, 'result', 'results')]).toEqual(['1 result', '3 results']);
    expect(['Fate Spirit', 'Entity', 'Lynx', 'Day'].map(pluralName)).toEqual(['Fate Spirits', 'Entities', 'Lynxes', 'Days']);
  });

  it('names the core tracks by count', () => {
    expect([trackCountText('armor', 1), trackCountText('armor', 2), trackCountText('armor', 0)]).toEqual(['1 Armor Slot', '2 Armor Slots', '0 Armor Slots']);
    expect([trackCountText('gold', 1), trackCountText('gold', 5), trackCountText('scars', 1), trackCountText('scars', 2)])
      .toEqual(['1 gold coin', '5 gold coins', '1 Scar', '2 Scars']);
    expect([trackCountText('hope', 1), trackCountText('stress', 2), trackCountText('hp', 3)]).toEqual(['1 Hope', '2 Stress', '3 HP']);
    expect(trackNoun('favor', 2)).toBe('favor');
  });

  it('blocks unpayable tracks and spent uses in one wording, without upper-case resource names', () => {
    expect(['hope', 'stress', 'hp', 'armor', 'companionStress'].map(track => notEnoughTrackText(track))).toEqual(['Not enough Hope',
      'Not enough free Stress', 'Not enough free HP', 'Not enough free Armor Slots', 'Not enough free companion Stress']);
    expect([notEnoughTrackText('gold'), notEnoughTrackText('gold', 1), notEnoughTrackText('gold', 5)])
      .toEqual(['Not enough gold', 'Not enough gold (1 coin needed)', 'Not enough gold (5 coins needed)']);
    expect(['session', 'scene', 'rest', 'shortRest', 'longRest', undefined].map(noUsesLeftText)).toEqual(['No uses left this session',
      'No uses left this scene', 'No uses left until a rest', 'No uses left until a rest', 'No uses left until a long rest', 'No uses left until a rest']);
  });
});
