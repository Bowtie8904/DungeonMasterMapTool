import { liveCatalogText } from '../test-support/catalog-fixtures';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { rollEventContext, rollEventData } from '../automation-v2/roll-event';
import { rollTriggerViews } from '../automation-v2/surfaces';
import { syncAutomationState } from './automation-state';
import { describe, expect, it } from 'vitest';
import { emptyCharacter } from './data';
import type { CompendiumFile } from './compendium';
import { syncResources } from './engine';
import { creationGrant } from './creation-declarations';
import { ancestryFeatureChoices, buildCharacter, creationAllowances, emptyChoices, replaceAncestry, setTransformation, type RulesData } from './rules';

// Task M2c: every category as served (v2: the Shapeshifter's replaceAncestry, the ancestries' creation declarations).
const catalog = (name: string): CompendiumFile => JSON.parse(liveCatalogText(name));
const files = ['classes', 'ancestries', 'communities', 'weapons', 'armor', 'consumables', 'domain-cards', 'transformations', 'items'].map(catalog);
const entries = (name: string) => files.find((f) => f.category === name)!.entries;
const data: RulesData = { classes: entries('classes'), ancestries: entries('ancestries'), communities: entries('communities'), weapons: entries('weapons'), armor: entries('armor'), consumables: entries('consumables'), cards: entries('domain-cards'), transformations: entries('transformations'), items: entries('items') };
function character(name: string) {
  const c = emptyCharacter(name);
  c.ancestry = 'Human';
  c.hp.slots = c.stress.slots = 6;
  c.activeArmor = { name: 'Test armor', tier: 1, score: 3, major: 6, severe: 12 };
  setTransformation(data, c, name);
  syncResources(c);
  return c;
}

// The v1 transformation bonuses, mitigations, actions and triggers were retired (task M2).
describe('transformation automation', () => {
  it('requires an explicit Shapeshifter feature and restores ancestry bonuses when removed', () => {
    const c = character('');
    replaceAncestry(data.ancestries, c, 'Giant');
    const giant = ancestryFeatureChoices(data.ancestries, 'Giant');
    const hp = c.hp.slots;
    expect(() => setTransformation(data, c, 'Shapeshifter')).toThrow('Choose');
    expect(c.transformation).toBeUndefined();
    const nonHp = giant.find((f) => !creationGrant(f.automation)?.hp)!;
    setTransformation(data, c, 'Shapeshifter', nonHp.name);
    expect(c.heritage.filter((f) => f.source.startsWith('Ancestry - ')).map((f) => f.name)).toEqual([nonHp.name]);
    expect(c.hp.slots).toBe(hp - 1);
    setTransformation(data, c, '');
    expect(c.heritage.filter((f) => f.source.startsWith('Ancestry - '))).toHaveLength(2);
    expect(c.hp.slots).toBe(hp);
  });

  it('applies only the retained ancestry creation grant in the Mancer, including mixed ancestry', () => {
    const ch = { ...emptyChoices(), className: 'Warrior', subclass: 'Warrior: Call of the Brave', ancestry: 'Giant', transformation: 'Shapeshifter', experiences: ['One', 'Two'] };
    const features = ancestryFeatureChoices(data.ancestries, 'Giant');
    expect(() => buildCharacter(data, ch)).toThrow('Choose');
    const withHp = { ...ch, ancestryFeature: features.find((f) => creationGrant(f.automation)?.hp)!.name };
    expect(creationAllowances(data, withHp).hp).toBe(1);
    const withoutHp = { ...ch, ancestryFeature: features.find((f) => !creationGrant(f.automation)?.hp)!.name };
    expect(creationAllowances(data, withoutHp).hp).toBe(0);
    expect(ancestryFeatureChoices(data.ancestries, 'Giant / Human')).toHaveLength(2);
  });

  it('drops transformation-owned effects when the transformation is removed', () => {
    const c = character('Werewolf');
    c.effects.push({ id: 'wolf', key: 'Wolf Form', name: 'Wolf Form', kind: 'buff', until: 'rest', source: 'Wolf Form' } as never);
    setTransformation(data, c, '');
    expect(c.effects).toHaveLength(0);
  });

  it('ends effects from an ancestry feature that is no longer retained', () => {
    const c = character('');
    replaceAncestry(data.ancestries, c, 'Galapa');
    expect(c.heritage.some((f) => f.name === 'Retract')).toBe(true);
    c.effects.push({ id: 'retract', key: 'Retract', name: 'Retract', kind: 'buff', until: 'manual', source: 'Retract' } as never);
    setTransformation(data, c, 'Shapeshifter', c.heritage.find((f) => f.name !== 'Retract')!.name);
    expect(c.effects).toHaveLength(0);
  });
});

// Task L2a: the live Werewolf ships as v2; Wolf Form's "mark Stress" roll trigger is the after-roll rule trigger-hope-stress,
// offered exactly where v1's trigger is (Wolf Form held, a Hope result or a critical).
describe('live v2 Wolf Form roll trigger', () => {
  const live = ['classes', 'ancestries', 'communities', 'weapons', 'armor', 'consumables', 'domain-cards', 'transformations', 'items']
    .map((name): CompendiumFile => JSON.parse(liveCatalogText(name)));
  const of = (name: string) => live.find((f) => f.category === name)!.entries;
  const liveData: RulesData = { classes: of('classes'), ancestries: of('ancestries'), communities: of('communities'), weapons: of('weapons'),
    armor: of('armor'), consumables: of('consumables'), cards: of('domain-cards'), transformations: of('transformations'), items: of('items') };
  const sheetFor = (rules: RulesData, form: boolean) => {
    const c = emptyCharacter('Werewolf');
    c.ancestry = 'Human';
    c.hp.slots = c.stress.slots = 6;
    setTransformation(rules, c, 'Werewolf');
    if (form) c.effects.push({ id: 'form', name: 'Wolf Form', kind: 'buff', until: 'rest', modifiers: [] } as never);
    syncAutomationState(c);
    syncResources(c);
    return c;
  };
  it.each([
    ['without Wolf Form', false, 9, 4], ['on Hope', true, 9, 4], ['on Fear', true, 4, 9], ['on a critical', true, 9, 9],
  ] as const)('is offered %s exactly when v1 offers it', async (_name, form, hope, fear) => {
    const v1 = form && hope >= fear ? 1 : 0; // what v1's retired trigger (task M2) offered
    const c2 = sheetFor(liveData, form);
    expect(c2.heritage.find((f) => f.name === 'Wolf Form')!.automation).toHaveProperty('rules');
    const { sources } = sheetSources(c2);
    const posted = rollEventData(rollEventContext({ kind: 'action', tags: ['action'] }), { total: hope + fear, duality: { hope, fear } });
    const views = (await rollTriggerViews(sheetContext(c2, { sources }), sources, posted, { actor: 'self' }, () => ({ actor: c2.name })))
      .filter((view) => view.rule.id === 'trigger-hope-stress');
    expect(views.length).toBe(v1);
  });
});
