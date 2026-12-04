/// DM-managed effect instances (`dm-custom-effect`) are typed v2 instances on existing primitives, built by the host. The shared
// fixture (src/test/resources/daggerheart/automation-v2/dm-custom-effects.json) holds the v2 instance the host builds for each case
// (DmCustomEffectsV2Test checks the Java side); here the browser behaviour of those instances. test-support/fixtures/automation/dm-effect-uses.json holds
// the Shaken instance for each roll kind a matching roll spends its uses on.
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { DM_USE_ON_ROLL_RULE, DM_USES_STATE, dmEffectUses } from '../daggerheart/dm-effects';
import { derivedStats, rollBonus, syncDerived, traitTotal, type ActiveEffect } from '../daggerheart/engine';
import { sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { settleEffects } from '../daggerheart/automation/lifecycle';
import { rollEventData } from './roll-event';
import { runRule, type Operation, type RuntimeSource } from './runtime';
import type { Effect } from './schema';
import FIXTURES from '../test-support/fixtures/automation/dm-effect-uses.json';

type DmEffectInstance = Omit<Effect, 'duration'> & { id: string; until: Effect['duration']; dmManaged: true };
interface FixtureCase { name: string; definition: { name: string }; v2: DmEffectInstance | null }
interface MatchingRow { consumeOn: string; tags: string[]; duality: boolean; spends: boolean }
const FIXTURE = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/dm-custom-effects.json', import.meta.url), 'utf8')) as
  { cases: FixtureCase[]; rollMatching: MatchingRow[] };
const fixture = (name: string): FixtureCase => structuredClone(FIXTURE.cases.find(entry => entry.definition.name === name)!);
/** The Shaken instance whose uses a matching roll of that kind spends. */
const shakenOn = (consumeOn: string): DmEffectInstance =>
  structuredClone((FIXTURES.shakenByConsumeOn as Record<string, unknown>)[consumeOn]) as DmEffectInstance;

function sheet(): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeWeapons = []; c.hp.on = 0; c.stress.on = 3; c.hope.on = 4; c.armorTrack.on = 0;
  return c;
}

function holding(name: string): CharacterSheet {
  const c = sheet();
  c.effects.push(fixture(name).v2 as unknown as ActiveEffect);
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

describe('DM effects on the sheet and in the browser runtime', () => {
  it('keeps the protection marker, stacks (the DM replaces by name) and lasts while uses remain', () => {
    const v2 = fixture('Blessing').v2!;
    expect(v2).toMatchObject({ dmManaged: true, stacking: 'stack', id: 'dm-fixture', until: 'scene', while: { expr: 'state.dmUses > 0' } });
    expect(v2.automation!.rules[0]).toEqual({ id: 'dm-uses', trigger: { type: 'passive' },
      steps: [{ type: 'state', id: DM_USES_STATE, valueType: 'number', initial: 2, max: 2 }] });
  });

  it('folds stat and slot modifiers', () => {
    const base = { evasion: 12, armorSlots: 3, major: 8, severe: 14, proficiency: 2, loadoutMax: 5 };
    for (const [name, evasion, agility, slots] of [['Blessing', 13, 2, [7, 6, { hp: 1, stress: 0 }]], ['Hex', 12, 1, [6, 6, undefined]],
      ['Fortified', 12, 2, [6, 7, { hp: 0, stress: 1 }]]] as const) {
      const c2 = holding(name);
      expect(derivedStats(c2), name).toEqual({ ...base, evasion });
      expect(traitTotal(c2, 'Agility'), name).toBe(agility);
      expect([c2.hp.slots, c2.stress.slots, c2.capacityApplied], name).toEqual(slots);
    }
    expect(holding('Blessing').hp.slots).toBe(sheet().hp.slots + 1);
  });

  it('adds the automatic roll modifiers to matching rolls', () => {
    for (const [name, tags, expected] of [['Blessing', ['attack', 'action'], { value: 1, dice: ['1d4'] }], ['Blessing', ['action'], { value: 0, dice: [] }],
      ['Hex', ['damage', 'magicdamage', 'spelldamage'], { value: -1, dice: [] }], ['Hex', ['damage', 'physicaldamage'], { value: 0, dice: [] }],
      ['Fortified', ['reaction'], { value: 0, dice: ['1d8'] }]] as const) {
      const out = rollBonus(holding(name), [...tags], undefined, true, { tags: [...tags] });
      expect({ value: out.value, dice: out.dice }, `${name} ${tags.join(',')}`).toEqual(expected);
    }
  });

  // The rendered effects page is checked in daggerheart/dm-effect-view.test.ts.
  it('reads the uses of each instance', () => {
    const expected: Record<string, unknown> = {
      Blessing: { remaining: 2, max: 2 },
      'Fleeting Blessing': { remaining: 2, max: 2, expires: 'Expires after action rolls' },
      Hex: { remaining: 1, max: 1, expires: 'Expires after magicdamage rolls' },
      Shaken: { remaining: 3, max: 3, expires: 'Expires after Presence rolls' },
      Fortified: undefined,
    };
    for (const name of ['Blessing', 'Fleeting Blessing', 'Hex', 'Shaken', 'Fortified']) {
      const c2 = holding(name);
      expect(dmEffectUses(c2, c2.effects[0]), name).toEqual(expected[name]);
    }
    expect(dmEffectUses(holding('Hex'), holding('Hex').effects[0])).toEqual({ remaining: 1, max: 1, expires: 'Expires after magicdamage rolls' });
    const c = holding('Blessing');
    setUses(c, 1);
    expect(dmEffectUses(c, c.effects[0])).toEqual({ remaining: 1, max: 2 });
  });

  it('spends one use with the selected option or the action, as the host consumes it', async () => {
    const c = holding('Blessing');
    const option = await run(c, 'option-part-3', before(c, ['action']));
    expect(option.status).toBe('completed');
    expect(spent(option.operations)).toEqual([1]);
    expect(option.operations.map(op => op.type)).toEqual(expect.arrayContaining(['rollModifier', 'dualityDice', 'spend', 'setState']));
    const action = await run(c, 'action-part-4');
    expect(action.status).toBe('completed');
    expect(spent(action.operations)).toEqual([1]);
    // The options of a limited effect share one group: one per roll.
    const v2 = fixture('Fleeting Blessing').v2!;
    expect(new Set(v2.automation!.rules.filter(rule => rule.id.startsWith('option-')).map(rule => rule.presentation?.selectionGroup))).toEqual(new Set(['dm-effect:dm-fixture']));
  });

  it('refuses a use when none is left ("This effect has no uses remaining.")', async () => {
    const c = holding('Blessing');
    setUses(c, 0);
    const result = await run(c, 'action-part-4');
    expect(result.status).toBe('failed');
    expect(result.diagnostics[0].message).toBe('This effect has no uses remaining.');
  });

  it('spends no use from options when matching rolls spend them, and spends one on each matching roll only', async () => {
    const c = holding('Fleeting Blessing');
    const option = await run(c, 'option-part-0', before(c, ['action']));
    expect(option.status).toBe('completed');
    expect(spent(option.operations)).toEqual([]);
    // The shared table that DmCustomEffectsV2Test checks against the host rule (DmCustomEffects.matchingRolls).
    expect(FIXTURE.rollMatching.length).toBeGreaterThan(10);
    for (const row of FIXTURE.rollMatching) {
      const holder = sheet();
      holder.effects.push(shakenOn(row.consumeOn) as unknown as ActiveEffect);
      expect(syncAutomationState(holder)).toBeUndefined();
      const result = await run(holder, DM_USE_ON_ROLL_RULE, after(holder, row.tags, row.duality));
      expect(result.status === 'completed' ? spent(result.operations) : [], JSON.stringify(row)).toEqual(row.spends ? [2] : []);
    }
    const rule = fixture('Fleeting Blessing').v2!.automation!.rules.find(item => item.id === DM_USE_ON_ROLL_RULE)!;
    expect(rule.presentation).toEqual({ noReport: true });
  });

  it('is protected from player rules and left to the host by the browser lifecycle', async () => {
    const c = holding('Blessing');
    const ctx = sheetContext(c, { sources: sheetSources(c).sources });
    // Read by hasEffect(key, false), the stacking rules and removeEffect as a protected effect.
    expect(ctx.state.actors[ctx.actor].effects).toEqual([{ id: 'dm-fixture', key: 'Blessing', protected: true }]);
    setUses(c, 0);
    // The player's save could not remove it; the host's lifecycle ends it once the spend is committed (DmCustomEffectsV2Test).
    expect(settleEffects(c).ended).toEqual([]);
    expect(c.effects).toHaveLength(1);
  });
});
