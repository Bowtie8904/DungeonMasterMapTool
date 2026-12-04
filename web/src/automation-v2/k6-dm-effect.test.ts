// Task K6 (`dm-custom-effect`): DM-managed effect instances convert to typed v2 instances on existing primitives. The shared fixture
// (src/test/resources/daggerheart/automation-v2/dm-custom-effects.json) holds the v1 instance the host built before K6 and the v2
// instance it builds now (DmCustomEffectsV2Test checks the Java side); here the converter, and the browser behaviour of both.
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { dmEffectModifierTags, dmEffectUses } from '../daggerheart/dm-effects';
import { derivedStats, rollBonus, syncDerived, traitTotal, type ActiveEffect } from '../daggerheart/engine';
import { sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { convertV1DmEffect, convertV1Effect, DM_USE_ON_ROLL_RULE, DM_USES_STATE, type DmEffectInstance } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { settleEffects } from './lifecycle';
import { rollEventData } from './roll-event';
import { runRule, type Operation, type RuntimeSource } from './runtime';
import type { Effect } from './schema';

interface FixtureCase { name: string; definition: unknown; v1: Record<string, unknown>; v2: DmEffectInstance | null; v2Blocker?: string }
interface MatchingRow { consumeOn: string; tags: string[]; duality: boolean; spends: boolean }
const FIXTURE = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/dm-custom-effects.json', import.meta.url), 'utf8')) as
  { cases: FixtureCase[]; rollMatching: MatchingRow[] };
const fixture = (name: string): FixtureCase => structuredClone(FIXTURE.cases.find(entry => entry.v1.name === name)!);

function sheet(): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeWeapons = []; c.hp.on = 0; c.stress.on = 3; c.hope.on = 4; c.armorTrack.on = 0;
  return c;
}

function holding(version: 'v1' | 'v2', name: string): CharacterSheet {
  const c = sheet();
  c.effects.push(fixture(name)[version] as unknown as ActiveEffect);
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** The effect's saved use state, as a committed spend leaves it (AutomationBatch writes the source's state record). */
function setUses(c: CharacterSheet, uses: number): void {
  c.automationState = { version: 1, sources: { ...c.automationState?.sources,
    'effect:dm-fixture': { source: { kind: 'effect', name: c.effects[0].name }, state: { [DM_USES_STATE]: uses } } } };
  expect(syncAutomationState(c)).toBeUndefined();
}

function problem(fn: () => unknown): { path: string; code: string; message: string } {
  try { fn(); } catch (error) {
    expect(error).toBeInstanceOf(CatalogValidationError);
    return (error as CatalogValidationError).diagnostics[0];
  }
  throw new Error('converted');
}

const effectSource = (c: CharacterSheet): RuntimeSource => {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(source => source.kind === 'effect')!;
};

async function run(c: CharacterSheet, rule: string, event?: Record<string, unknown>) {
  const ctx = sheetContext(c, { sources: sheetSources(c).sources });
  // Read loosely: `operations` only on a completed run, `diagnostics` only on a failed one.
  return await runRule(ctx, effectSource(c), rule, event) as unknown as
    { status: string; operations: Operation[]; diagnostics: { message: string }[] };
}

const before = (c: CharacterSheet, tags: string[]) => ({ roll: sheetRollEvent(c, { tags }).roll });
const after = (c: CharacterSheet, tags: string[], duality: boolean) =>
  ({ roll: rollEventData(sheetRollEvent(c, { tags }).roll, { total: 9, ...duality && { duality: { hope: 6, fear: 3 } } }) });
const spent = (operations: readonly Operation[]) => operations.filter(op => op.type === 'setState' && op.state === DM_USES_STATE).map(op => op.value);

describe('K6 conversion of DM-managed effect instances', () => {
  it.each(FIXTURE.cases.map(entry => [entry.name, entry] as const))('%s: converts the stored v1 instance to the v2 instance the host builds', (_, entry) => {
    if (entry.v2 === null) {
      expect(entry.v2Blocker).toBeTruthy();
      expect(() => convertV1DmEffect(structuredClone(entry.v1))).toThrow(CatalogValidationError);
    } else expect(convertV1DmEffect(structuredClone(entry.v1))).toEqual(entry.v2);
  });

  it('keeps the protection marker, stacks like v1 (the DM replaces by name) and lasts while uses remain', () => {
    const v2 = fixture('Blessing').v2!;
    expect(v2).toMatchObject({ dmManaged: true, stacking: 'stack', id: 'dm-fixture', until: 'scene', while: { expr: 'state.dmUses > 0' } });
    expect(v2.automation!.rules[0]).toEqual({ id: 'dm-uses', trigger: { type: 'passive' },
      steps: [{ type: 'state', id: DM_USES_STATE, valueType: 'number', initial: 2, max: 2 }] });
  });

  it('converts a partly spent instance with its remaining uses as the initial state', () => {
    const v1 = { ...fixture('Blessing').v1, dmUsesRemaining: 1 };
    const state = convertV1DmEffect(v1).automation!.rules[0].steps[0];
    expect(state).toMatchObject({ initial: 1, max: 2 });
  });

  it('rejects the DM fields on an effect a source applies, and DM fields v1 never reads', () => {
    expect(problem(() => convertV1Effect({ name: 'X', kind: 'buff', dmManaged: true }, false))).toMatchObject({ path: '/effect/dmManaged', code: 'v1-unsupported' });
    expect(problem(() => convertV1DmEffect({ ...fixture('Fortified').v1, dmUsesMax: 2 }))).toMatchObject({ path: '/effect/dmUsesMax', code: 'v1-ambiguous' });
    expect(problem(() => convertV1DmEffect({ ...fixture('Fortified').v1, dmManaged: undefined }))).toMatchObject({ path: '/effect/dmManaged' });
    expect(problem(() => convertV1DmEffect({ ...fixture('Shaken').v1, dmConsumeOnRoll: 'downtime' }))).toMatchObject({ path: '/effect/dmConsumeOnRoll' });
    expect(problem(() => convertV1DmEffect({ ...fixture('Blessing').v1, dmUsesMax: 1 }))).toMatchObject({ path: '/effect/dmUsesMax', code: 'v1-bounds' });
  });

  it('rejects options that v1 would charge once but v2 would charge per option', () => {
    const v1 = fixture('Fleeting Blessing').v1 as { rollOptions: Record<string, unknown>[] };
    const selected = { ...v1, dmConsumeOnRoll: undefined, rollOptions: v1.rollOptions.map(({ exclusive: _, ...option }) => option) };
    expect(problem(() => convertV1DmEffect(selected))).toMatchObject({ path: '/effect/rollOptions', code: 'v1-ambiguous' });
  });

  it('converts penalty dice to subtracted rollModifier dice, a bonus keeping its sign, and refuses them beside scaled dice (M3b)', () => {
    const steps = (effect: Effect) => effect.automation!.rules.flatMap(rule => rule.steps);
    expect(steps(convertV1Effect({ name: 'X', kind: 'debuff', modifiers: [{ roll: 'attack', value: -1, dice: '-d6' }] }, false)))
      .toEqual([{ type: 'rollModifier', value: -1, dice: { count: 1, sides: 6, subtract: true } }]);
    expect(steps(convertV1Effect({ name: 'X', kind: 'debuff', rollOptions: [{ id: 'o', label: 'O', roll: 'damage', dice: '-2d8+2' }] }, false))
      .find(step => step.type === 'rollModifier')).toEqual({ type: 'rollModifier', dice: { count: 2, sides: 8, bonus: 2, subtract: true } });
    expect(problem(() => convertV1Effect({ name: 'X', kind: 'debuff', modifiers: [{ roll: 'attack', value: 0, dice: '-1d6', diceByLevel: { 5: '-2d6' } }] }, false)))
      .toMatchObject({ path: '/effect/modifiers/0/diceByLevel', code: 'v1-unsupported' });
  });

  it('rejects two damage modifiers that v1 would apply once', () => {
    expect(problem(() => convertV1Effect({ name: 'X', kind: 'buff', modifiers: [{ roll: 'damage', value: 1 }, { roll: 'magicdamage', value: 1 }] }, false)))
      .toMatchObject({ path: '/effect/modifiers/1/roll', code: 'v1-ambiguous' });
  });
});

describe('K6 browser parity of DM effects (v1 instance against v2 instance)', () => {
  // v1's fold of the instance's modifiers is retired (task M2): the v2 instance gives the values v1 gave, as literals.
  it('folds stat and slot modifiers alike', () => {
    const base = { evasion: 12, armorSlots: 3, major: 8, severe: 14, proficiency: 2, loadoutMax: 5 };
    for (const [name, evasion, agility, slots] of [['Blessing', 13, 2, [7, 6, { hp: 1, stress: 0 }]], ['Hex', 12, 1, [6, 6, undefined]],
      ['Fortified', 12, 2, [6, 7, { hp: 0, stress: 1 }]]] as const) {
      const c2 = holding('v2', name);
      expect(derivedStats(c2), name).toEqual({ ...base, evasion });
      expect(traitTotal(c2, 'Agility'), name).toBe(agility);
      expect([c2.hp.slots, c2.stress.slots, c2.capacityApplied], name).toEqual(slots);
    }
    expect(holding('v2', 'Blessing').hp.slots).toBe(sheet().hp.slots + 1);
  });

  it('adds the same automatic roll modifiers to matching rolls', () => {
    for (const [name, tags, expected] of [['Blessing', ['attack', 'action'], { value: 1, dice: ['1d4'] }], ['Blessing', ['action'], { value: 0, dice: [] }],
      ['Hex', ['damage', 'magicdamage', 'spelldamage'], { value: -1, dice: [] }], ['Hex', ['damage', 'physicaldamage'], { value: 0, dice: [] }],
      ['Fortified', ['reaction'], { value: 0, dice: ['1d8'] }]] as const) {
      const out = rollBonus(holding('v2', name), [...tags], undefined, true, { tags: [...tags] });
      expect({ value: out.value, dice: out.dice }, `${name} ${tags.join(',')}`).toEqual(expected);
    }
  });

  // The rendered effects page is compared in daggerheart/k6-dm-effect-view.test.ts.
  it('reads the same uses from both instances', () => {
    for (const name of ['Blessing', 'Fleeting Blessing', 'Hex', 'Shaken', 'Fortified']) {
      const c1 = holding('v1', name);
      const c2 = holding('v2', name);
      expect(dmEffectUses(c2, c2.effects[0]), name).toEqual(dmEffectUses(c1, c1.effects[0]));
      expect(dmEffectModifierTags(c1.effects[0]), name).toEqual([]);
    }
    expect(dmEffectUses(holding('v2', 'Hex'), holding('v2', 'Hex').effects[0])).toEqual({ remaining: 1, max: 1, expires: 'Expires after magicdamage rolls' });
    const c = holding('v2', 'Blessing');
    setUses(c, 1);
    expect(dmEffectUses(c, c.effects[0])).toEqual({ remaining: 1, max: 2 });
  });

  it('spends one use with the selected option or the action, as v1\'s host consumed it', async () => {
    const c = holding('v2', 'Blessing');
    const option = await run(c, 'option-part-3', before(c, ['action']));
    expect(option.status).toBe('completed');
    expect(spent(option.operations)).toEqual([1]);
    expect(option.operations.map(op => op.type)).toEqual(expect.arrayContaining(['rollModifier', 'dualityDice', 'spend', 'setState']));
    const action = await run(c, 'action-part-4');
    expect(action.status).toBe('completed');
    expect(spent(action.operations)).toEqual([1]);
    // The options of a limited effect share one group: one per roll, as v1's exclusive group.
    const v2 = fixture('Fleeting Blessing').v2!;
    expect(new Set(v2.automation!.rules.filter(rule => rule.id.startsWith('option-')).map(rule => rule.presentation?.selectionGroup))).toEqual(new Set(['dm-effect:dm-fixture']));
  });

  it('refuses a use when none is left (v1: "This effect has no uses remaining.")', async () => {
    const c = holding('v2', 'Blessing');
    setUses(c, 0);
    const result = await run(c, 'action-part-4');
    expect(result.status).toBe('failed');
    expect(result.diagnostics[0].message).toBe('This effect has no uses remaining.');
  });

  it('spends no use from options when matching rolls spend them, and spends one on each matching roll only', async () => {
    const c = holding('v2', 'Fleeting Blessing');
    const option = await run(c, 'option-part-0', before(c, ['action']));
    expect(option.status).toBe('completed');
    expect(spent(option.operations)).toEqual([]);
    // The shared table that DmCustomEffectsV2Test checks against v1's host rule (DmCustomEffects.matchingRolls).
    expect(FIXTURE.rollMatching.length).toBeGreaterThan(10);
    for (const row of FIXTURE.rollMatching) {
      const holder = sheet();
      holder.effects.push(convertV1DmEffect({ ...fixture('Shaken').v1, dmConsumeOnRoll: row.consumeOn }) as unknown as ActiveEffect);
      expect(syncAutomationState(holder)).toBeUndefined();
      const result = await run(holder, DM_USE_ON_ROLL_RULE, after(holder, row.tags, row.duality));
      expect(result.status === 'completed' ? spent(result.operations) : [], JSON.stringify(row)).toEqual(row.spends ? [2] : []);
    }
    const rule = fixture('Fleeting Blessing').v2!.automation!.rules.find(item => item.id === DM_USE_ON_ROLL_RULE)!;
    expect(rule.presentation).toEqual({ noReport: true });
  });

  it('is protected from player rules and left to the host by the browser lifecycle', async () => {
    const c = holding('v2', 'Blessing');
    const ctx = sheetContext(c, { sources: sheetSources(c).sources });
    // Read by hasEffect(key, false), the stacking rules and removeEffect (G3e) as a protected effect.
    expect(ctx.state.actors[ctx.actor].effects).toEqual([{ id: 'dm-fixture', key: 'Blessing', protected: true }]);
    setUses(c, 0);
    // The player's save could not remove it; the host's lifecycle ends it once the spend is committed (DmCustomEffectsV2Test).
    expect(settleEffects(c).ended).toEqual([]);
    expect(c.effects).toHaveLength(1);
  });
});
