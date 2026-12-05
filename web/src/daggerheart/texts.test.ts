import { formatText, templatePlaceholders } from '../core/util/text-template';
import { describe, expect, it } from 'vitest';
import cases from '../../../src/test/resources/dmmt/text-template-cases.json';
import { applyReportLines, countText, damageRollLabel, noUsesLeftText, notEnoughTrackText, plural, trackCountText,
  validateCatalogTexts } from './texts';
import { actionButtonText, blockedTitle, optionRowParts } from './engine';
import { testCatalogFiles } from '../test-support/test-catalogs';
import { sharedPlural, sharedText } from './text-catalog';
import { pluralName, trackNoun } from '../automation/text-source';
import { validateTexts } from '../automation/validate/texts';

type ActionDef = Parameters<typeof blockedTitle>[0];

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
    ['Successful Test Push', sharedText('damage.rollLabel', { label: 'Successful Test Push' })],
    ['Successful Test Bolt: damage', 'Successful Test Bolt: damage'],
    ['Test Spike: mark a Stress, roll d10 damage', 'Test Spike: mark a Stress, roll d10 damage'],
    ['Test Drain: roll d12+4 damage (once per long rest)', 'Test Drain: roll d12+4 damage (once per long rest)'],
    ['Damage', 'Damage'],
    ['Test Blade', sharedText('damage.rollLabel', { label: 'Test Blade' })],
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
      // Action rules (`trigger.type: 'action'`) and any `actions`/`conditionalActions` entry with a label are checked.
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
    for (const file of testCatalogFiles()) check(file.entry, `${file.category}/${file.stem}`);
    expect(checked.length).toBeGreaterThan(0);
    // A placeholder button is formatted before the check: `{source}` alone names the feature and is allowed.
    expect(checked).toContain('items/test-source-placeholder-button.automation.rules[0]');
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
    expect(actionButtonText('Drink it', {}, '1 Hope')).toBe(sharedText('cost.withCost', { text: 'Drink it', cost: '1 Hope' }));
    expect(actionButtonText('Use', {}, '')).toBe('Use');
    // The template is formatted with the source's values.
    expect(actionButtonText('{source}: cast', { source: 'Card' }, '')).toBe('Card: cast');
  });
  it('keeps "spent" first in reports', () => {
    expect(applyReportLines({ report: ['{actor} feels better', '{effects}'] }, ['spent 1 Hope', 'Cleared 2 HP'], { actor: 'Ayla' }, true))
      .toEqual(['spent 1 Hope', 'Ayla feels better', 'Cleared 2 HP']);
    expect(applyReportLines(undefined, ['a'], {})).toEqual(['a']);
  });
  it('keeps the cost line by structure, not by its text', () => {
    // A cost line with any wording stays first when the caller says it leads; a line that only reads like one does not.
    expect(applyReportLines({ report: ['{effects}', 'done'] }, ['paid: 1 Hope', 'Cleared 2 HP'], {}, true)).toEqual(['paid: 1 Hope', 'Cleared 2 HP', 'done']);
    expect(applyReportLines({ report: ['first', '{effects}'] }, ['spent 1 Hope', 'Cleared 2 HP'], {}, false)).toEqual(['first', 'spent 1 Hope', 'Cleared 2 HP']);
  });
});

describe('per-field overrides', () => {
  it('formats option and blocked texts', () => {
    const option = { label: 'Boost', texts: { name: '{source}', option: 'Big {label}', applied: 'Used {source}' } };
    const s = { source: 'Card', origin: undefined, option } as Parameters<typeof optionRowParts>[0];
    expect(optionRowParts(s)).toEqual({ name: 'Card', text: 'Big Boost' });
    // Both texts are required, never defaulted.
    expect(() => optionRowParts({ ...s, option: { id: 'boost', label: 'Boost', texts: { option: 'Big' } } })).toThrow('Mitigation option "boost" has no texts.name');
    expect(optionRowParts({ ...s, option: { label: 'Boost', texts: { name: 'Nm', option: 'Does it' } } } as typeof s)).toEqual({ name: 'Nm', text: 'Does it' });
    expect(blockedTitle({ label: 'X', texts: { blocked: 'Nope {source}.' } } as ActionDef, 'No Hope', { source: 'Card' }))
      .toBe(sharedText('blocked.withPrefix', { prefix: 'Nope Card.', reason: 'No Hope' }).trim());
    expect(blockedTitle({ label: 'X' } as ActionDef, 'No Hope', {})).toBe('No Hope');
  });
});

// Count-dependent wording; TextTemplatesTest.countWording pins the same outputs on the host.
describe('count wording', () => {
  it('uses the singular for exactly 1 and the plural otherwise', () => {
    expect([plural(1, 'die', 'dice'), plural(0, 'die', 'dice'), plural(2, 'die', 'dice')]).toEqual(['die', 'dice', 'dice']);
    expect([countText(1, 'result', 'results'), countText(3, 'result', 'results')]).toEqual(['1 result', '3 results']);
    expect(['Fate Spirit', 'Entity', 'Lynx', 'Day'].map(pluralName)).toEqual(['Fate Spirits', 'Entities', 'Lynxes', 'Days']);
  });

  it('names the core tracks by count', () => {
    // The count and the track's singular or plural noun (`track.<id>`), in the cost wording.
    const counted = (track: string, n: number) => sharedText('cost.part', { amount: n, resource: sharedPlural(`track.${track}`, n) });
    for (const track of ['armor', 'gold', 'scars', 'hope', 'stress', 'hp', 'companionStress']) {
      for (const n of [0, 1, 2, 5]) expect(trackCountText(track, n), `${track} ${n}`).toBe(counted(track, n));
      expect(trackNoun(track, 1)).not.toBe(trackNoun(track, 2));
    }
    // A resource that is not a core track keeps its own name.
    expect(trackNoun('favor', 2)).toBe('favor');
    expect(trackCountText('favor', 2)).toBe(sharedText('cost.part', { amount: 2, resource: 'favor' }));
  });

  it('blocks unpayable tracks and spent uses in one wording, without upper-case resource names', () => {
    // Hope has its own wording; the other tracks name their plural noun as free slots; gold counts the coins needed.
    expect(['hope', 'stress', 'hp', 'armor', 'companionStress'].map(track => notEnoughTrackText(track))).toEqual([sharedText('blocked.notEnoughHope'),
      ...['stress', 'hp', 'armor', 'companionStress'].map(track => sharedText('blocked.notEnoughFree', { resource: sharedPlural(`track.${track}`, 2) }))]);
    expect([notEnoughTrackText('gold'), notEnoughTrackText('gold', 1), notEnoughTrackText('gold', 5)]).toEqual([sharedText('blocked.notEnoughGold'),
      sharedPlural('blocked.notEnoughGoldNeeded', 1, { needed: 1 }), sharedPlural('blocked.notEnoughGoldNeeded', 5, { needed: 5 })]);
    // One wording per refresh period; a short rest and an unknown period read as a rest.
    expect(['session', 'scene', 'rest', 'shortRest', 'longRest', undefined].map(noUsesLeftText)).toEqual(['session', 'scene', 'rest', 'rest', 'longRest', 'rest']
      .map(per => sharedText(`blocked.noUses.${per}`)));
  });
});
