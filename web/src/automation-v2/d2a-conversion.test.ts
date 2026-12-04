// D2-a: converter shapes and runtime semantics of the trait selectors, the leading `require` blockers and the
// `rollTrait` step.
import { describe, expect, it } from 'vitest';
import { CatalogValidationError } from './diagnostics';
import { convertV1Catalog } from './convert-v1';
import { sheetContext } from '../automation-v2/dispatch';
import { emptyCharacter } from '../daggerheart/data';
import { runRule, type RuntimeSource } from './runtime';
import { emptyBeforeRollFold, foldBeforeRoll, ruleBlocker } from './surfaces';
import type { Automation, Category, Rule, Step } from './schema';
import { loadCatalogSources } from './catalog';

function convert(automation: Record<string, unknown>, category: Category = 'classes'): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, label: category,
    entries: [{ id: 'host', name: 'Host', automation }] }).entries[0].automation as unknown as Automation;
}
const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;
const source = (automation: Automation): RuntimeSource => ({ key: 'd2a:host', kind: 'feature', id: 'host', name: 'Host', category: 'classes', automation });
const damage = { kind: 'damage', tags: ['damage'], weapon: true, magic: false, weaponName: 'Sword', weaponRange: 'Melee', ownWeapon: true,
  damageSource: '', spellCard: '', spellDomain: '' };
const attack = { ...damage, kind: 'action', tags: ['trait:Strength', 'attack', 'action'] };

function sheet(setup: (c: ReturnType<typeof emptyCharacter>) => void = () => undefined) {
  const c = emptyCharacter('Hero');
  c.hope.on = 3; c.stress.slots = 6; c.stress.on = 2;
  setup(c);
  return c;
}

describe('D2-a trait selector conversion', () => {
  it('converts traitChoices to an inline choose step, a highest-total default and the chosen total as the option value', () => {
    const option = rule(convert({ rollOptions: [{ id: 'pick', label: 'Pick', roll: 'damage', traitChoices: ['Finesse', 'Agility', 'Knowledge'] }] }), 'option-pick');
    const choose = option.steps[0] as Extract<Step, { type: 'choose' }>;
    expect(choose).toMatchObject({ type: 'choose', prompt: 'Damage bonus trait', as: 'trait', min: 1, max: 1,
      inline: { ariaLabel: 'Damage bonus trait' } });
    expect(choose.options).toEqual(['Finesse', 'Agility', 'Knowledge'].map(name => ({ id: name, label: name, detail: { expr: `actor.stats.traits.${name}` } })));
    expect(option.steps[1]).toEqual({ type: 'rollModifier', value: { expr: expect.stringContaining('coalesce(first(results.trait), "Finesse")') } });
    expect(option.presentation).toMatchObject({ optionValue: 0 });
    expect(option.steps.some(step => step.type === 'rollTrait')).toBe(false);
  });

  it('converts chooseTrait to a weapon-attack selector of all six traits that replaces the roll trait', () => {
    const converted = convert({ rollOptions: [{ id: 'swap', label: 'Swap', roll: 'attack', chooseTrait: true }] });
    const option = rule(converted, 'option-swap');
    expect((option.steps[0] as Extract<Step, { type: 'choose' }>).options!.map(item => item.id))
      .toEqual(['Agility', 'Strength', 'Finesse', 'Instinct', 'Presence', 'Knowledge']);
    expect(option.steps.slice(1)).toEqual([{ type: 'rollTrait', trait: { expr: 'coalesce(first(results.trait), "Agility")' } }, { type: 'rollModifier', value: 0 }]);
    expect(option.condition).toEqual({ expr: expect.stringContaining('event.roll.weapon && contains(event.roll.tags, "attack")') });
  });

  it.each([
    ['an empty list', { traitChoices: [] }, /traitChoices$/],
    ['a repeated trait', { traitChoices: ['Finesse', 'Finesse'] }, /traitChoices$/],
    ['an unknown trait', { traitChoices: ['Finesse', 'Luck'] }, /traitChoices\/1$/],
    ['both selectors', { traitChoices: ['Finesse'], chooseTrait: true }, /chooseTrait$/],
    ['a resource multiplier that v1 reads instead', { traitChoices: ['Finesse'], resourceMultiplier: { resource: 'hope', value: 2 } }, /resourceMultiplier$/],
  ])('rejects %s at the original path', (_name, fields, path) => {
    try { convert({ rollOptions: [{ id: 'bad', label: 'Bad', roll: 'damage', ...fields }] }); expect.unreachable(); }
    catch (error) {
      expect(error).toBeInstanceOf(CatalogValidationError);
      expect((error as CatalogValidationError).diagnostics[0].path).toMatch(path);
    }
  });

  it('chooseTrait false offers no selector', () => {
    const option = rule(convert({ rollOptions: [{ id: 'plain', label: 'Plain', roll: 'attack', chooseTrait: false, value: 1 }] }), 'option-plain');
    expect(option.steps.map(step => step.type)).toEqual(['rollModifier']);
  });

  it('runs rollTrait with the chosen trait, and fails visibly on a value that is no trait', async () => {
    const automation = convert({ rollOptions: [{ id: 'swap', label: 'Swap', roll: 'attack', chooseTrait: true }] });
    const c = sheet();
    const ctx = (choice: string) => ({ ...sheetContext(c), interactions: { choose: () => [choice] } });
    const ok = await runRule(ctx('Finesse'), source(automation), 'option-swap', { roll: attack });
    expect(ok.status).toBe('completed');
    if (ok.status === 'completed') {
      const fold = emptyBeforeRollFold();
      expect(foldBeforeRoll(fold, ok.operations, 'Swap', true)).toBeUndefined();
      expect(fold.trait).toBe('Finesse');
    }
    const bad = convert({ rollOptions: [{ id: 'swap', label: 'Swap', roll: 'attack', chooseTrait: true }] });
    (rule(bad, 'option-swap').steps[1] as Extract<Step, { type: 'rollTrait' }>).trait = 'Luck';
    const failed = await runRule(ctx('Finesse'), source(bad), 'option-swap', { roll: attack });
    expect(failed.status).toBe('failed');
    if (failed.status === 'failed') expect(failed.diagnostics[0].message).toBe('rollTrait must evaluate to a trait name');
  });

  it('keeps the first selected rollTrait', () => {
    const fold = emptyBeforeRollFold();
    foldBeforeRoll(fold, [{ type: 'rollTrait', source: 'a', trait: 'Presence' }, { type: 'rollTrait', source: 'b', trait: 'Agility' }], 'Swap', true);
    expect(fold.trait).toBe('Presence');
  });

  it('rejects rollTrait outside a before-roll rule with a validation diagnostic', () => {
    const catalog = { format: 'dmmap-daggerheart', version: 2, category: 'classes', label: 'x', entries: [{ id: 'host', name: 'Host',
      automation: { rules: [{ id: 'use', label: 'Use', trigger: { type: 'action' }, steps: [{ type: 'rollTrait', trait: 'Agility' }] }] } }] };
    expect(() => loadCatalogSources(catalog)).toThrow(/rollTrait requires a before-roll trigger/);
  });
});

describe('D2-a row blockers (leading require steps)', () => {
  it('leads the rule with the blockers in v1 order: amount, Spellcast actionRoll, Spellcast sendRoll, timing', () => {
    const option = rule(convert({ rollOptions: [{ id: 'all', label: 'All', roll: 'action', value: 1, timing: 'rest',
      selectAmount: { resource: 'hope', label: 'Hope', min: 2 }, actionRoll: { trait: 'spellcast' },
      sendRoll: { dice: '@spellcastd6', label: 'Zap' } }] }), 'option-all');
    expect(option.steps.map(step => step.type)).toEqual(['require', 'require', 'require', 'require', 'rollModifier']);
    expect(option.steps.slice(0, 4).map(step => (step as Extract<Step, { type: 'require' }>).unavailable)).toEqual([
      'Not enough Hope', 'No Spellcast trait is available', 'Requires a positive Spellcast trait to roll dice', 'Choose this move in the rest dialog']);
    expect((option.steps[0] as Extract<Step, { type: 'require' }>).when).toEqual({ expr: '(actor.tracks.hope.current) >= 2' });
    expect((option.steps[1] as Extract<Step, { type: 'require' }>).when).toEqual({ expr: 'actor.hasSpellcast' });
  });

  it('reports a leading blocker before an unpayable cost, as v1 does, and the first failing one', async () => {
    const automation = convert({ rollOptions: [{ id: 'blocked', label: 'Blocked', roll: 'action', value: 1, cost: { stress: 9 },
      selectAmount: { resource: 'hope', label: 'Hope' }, timing: 'rest' }] });
    const test = async (hope: number) => ruleBlocker(sheetContext(sheet(c => { c.hope.on = hope; })), source(automation), rule(automation, 'option-blocked'), { roll: damage });
    expect(await test(0)).toBe('Not enough Hope');
    expect(await test(2)).toBe('Choose this move in the rest dialog');
  });

  it('reads actor.hasSpellcast from the sheet: a Spellcast trait of 0 still counts', async () => {
    const automation = convert({ rollOptions: [{ id: 'cast', label: 'Cast', roll: 'action', actionRoll: { trait: 'spellcast' } }] });
    const check = async (setup: (c: ReturnType<typeof emptyCharacter>) => void) =>
      ruleBlocker(sheetContext(sheet(setup)), source(automation), rule(automation, 'option-cast'), { roll: attack });
    expect(await check(() => undefined)).toBe('No Spellcast trait is available');
    expect(await check(c => { c.traits.find(trait => trait.name === 'Knowledge')!.spellcast = true; })).toBeUndefined();
  });

  it('keeps the allResourceDice pool guard behind the uses and cost blockers', async () => {
    const automation = convert({ resources: [{ id: 'pool', label: 'Pool', initial: 0 }], rollOptions: [{ id: 'all', label: 'All', roll: 'damage',
      allResourceDice: { resource: 'pool', sides: 8 }, cost: { stress: 9 } }] });
    const blocker = await ruleBlocker(sheetContext(sheet(), { sources: [source(automation)] }), source(automation), rule(automation, 'option-all'), { roll: damage });
    expect(blocker).toBe('Not enough free Stress');
  });
});
