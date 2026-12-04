import { testEntry, testRulesData } from '../test-support/test-catalogs';
import { sheetContext, sheetSources } from './automation/dispatch';
import { rollEventContext, rollEventData } from '../automation/roll-event';
import { rollTriggerViews } from './automation/surfaces';
import { syncAutomationState } from './automation-state';
import { describe, expect, it } from 'vitest';
import { emptyCharacter } from './data';
import type { CompendiumEntry } from './compendium';
import { syncResources } from './engine';
import { creationGrant } from './creation-declarations';
import { ancestryFeatureChoices, buildCharacter, creationAllowances, emptyChoices, replaceAncestry, setTransformation } from './rules';

// The test catalogs: "Test Ancestry Swap" keeps one feature of the ancestry (a `replaceAncestry` transformation), "Test Ancestry"
// grants a Hit Point at creation through its first feature, "Test Guarded Ancestry" has a thresholds and an Evasion feature, and
// "Test Form Roll Trigger" holds a form (an effect) that enables its after-roll trigger.
const data = testRulesData();
const SWAP = testEntry<CompendiumEntry>('transformations', 'test-ancestry-swap-transformation').name;
const HP_ANCESTRY = testEntry<CompendiumEntry>('ancestries', 'test-ancestry').name;
const GUARDED = testEntry<CompendiumEntry>('ancestries', 'test-guarded-ancestry');
const ROLL_FORM = testEntry<CompendiumEntry>('transformations', 'test-form-roll-trigger-transformation');
const FORM = ROLL_FORM.features![0].name;

function character(transformation: string) {
  const c = emptyCharacter('Shifter');
  c.ancestry = GUARDED.name;
  c.hp.slots = c.stress.slots = 6;
  c.activeArmor = { name: 'Test armor', tier: 1, score: 3, major: 6, severe: 12 };
  setTransformation(data, c, transformation);
  syncResources(c);
  return c;
}

describe('transformation automation', () => {
  it('requires the feature a swapping transformation keeps and restores the ancestry grants when removed', () => {
    const c = character('');
    replaceAncestry(data.ancestries, c, HP_ANCESTRY);
    const features = ancestryFeatureChoices(data.ancestries, HP_ANCESTRY);
    const hp = c.hp.slots;
    expect(() => setTransformation(data, c, SWAP)).toThrow();
    expect(c.transformation).toBeUndefined();
    const nonHp = features.find((f) => !creationGrant(f.automation)?.hp)!;
    setTransformation(data, c, SWAP, nonHp.name);
    expect(c.heritage.filter((f) => f.source.startsWith('Ancestry - ')).map((f) => f.name)).toEqual([nonHp.name]);
    expect(c.hp.slots).toBe(hp - 1);
    setTransformation(data, c, '');
    expect(c.heritage.filter((f) => f.source.startsWith('Ancestry - '))).toHaveLength(features.length);
    expect(c.hp.slots).toBe(hp);
  });

  it('applies only the retained ancestry creation grant in the Mancer, including mixed ancestry', () => {
    const ch = { ...emptyChoices(), className: 'Test Class', subclass: 'Test Class: Test Path', ancestry: HP_ANCESTRY, transformation: SWAP,
      experiences: ['One', 'Two'] };
    const features = ancestryFeatureChoices(data.ancestries, HP_ANCESTRY);
    expect(() => buildCharacter(data, ch)).toThrow();
    const withHp = { ...ch, ancestryFeature: features.find((f) => creationGrant(f.automation)?.hp)!.name };
    expect(creationAllowances(data, withHp).hp).toBe(1);
    const withoutHp = { ...ch, ancestryFeature: features.find((f) => !creationGrant(f.automation)?.hp)!.name };
    expect(creationAllowances(data, withoutHp).hp).toBe(0);
    expect(ancestryFeatureChoices(data.ancestries, `${HP_ANCESTRY} / ${GUARDED.name}`)).toHaveLength(2);
  });

  it('drops transformation-owned effects when the transformation is removed', () => {
    const c = character(ROLL_FORM.name);
    c.effects.push({ id: 'form', key: FORM, name: FORM, kind: 'buff', until: 'rest', source: FORM } as never);
    setTransformation(data, c, '');
    expect(c.effects).toHaveLength(0);
  });

  it('ends effects from an ancestry feature that is no longer retained', () => {
    const c = character('');
    replaceAncestry(data.ancestries, c, GUARDED.name);
    const [kept, dropped] = GUARDED.features!.map(feature => feature.name);
    expect(c.heritage.some((f) => f.name === dropped)).toBe(true);
    c.effects.push({ id: 'dropped', key: dropped, name: dropped, kind: 'buff', until: 'manual', source: dropped } as never);
    setTransformation(data, c, SWAP, kept);
    expect(c.effects).toHaveLength(0);
  });
});

// A transformation's after-roll trigger (`trigger-hope-stress`) whose condition reads the form effect it applies: offered while the
// form is held, on a Hope result or a critical.
describe('a form\'s roll trigger', () => {
  const sheetFor = (form: boolean) => {
    const c = emptyCharacter('Shifter');
    c.ancestry = GUARDED.name;
    c.hp.slots = c.stress.slots = 6;
    setTransformation(data, c, ROLL_FORM.name);
    if (form) c.effects.push({ id: 'form', name: FORM, kind: 'buff', until: 'rest', modifiers: [] } as never);
    syncAutomationState(c);
    syncResources(c);
    return c;
  };
  it.each([
    ['without the form', false, 9, 4], ['on Hope', true, 9, 4], ['on Fear', true, 4, 9], ['on a critical', true, 9, 9],
  ] as const)('is offered %s exactly when the form is held and the roll is a Hope result or a critical', async (_name, form, hope, fear) => {
    const offers = form && hope >= fear ? 1 : 0;
    const c = sheetFor(form);
    expect(c.heritage.find((f) => f.name === FORM)!.automation).toHaveProperty('rules');
    const { sources } = sheetSources(c);
    const posted = rollEventData(rollEventContext({ kind: 'action', tags: ['action'] }), { total: hope + fear, duality: { hope, fear } });
    const views = (await rollTriggerViews(sheetContext(c, { sources }), sources, posted, { actor: 'self' }, () => ({ actor: c.name })))
      .filter((view) => view.rule.id === 'trigger-hope-stress');
    expect(views.length).toBe(offers);
  });
});
