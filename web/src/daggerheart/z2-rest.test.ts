// Task Z2: the last rest-coupled entries on live v2 sheets against their v1 originals: Armorer (an ally repair the rest request
// carries), Recovery (an ally's effect chosen in the dialog, its long-rest move in a short rest), Safe Haven (a cast before the rest,
// its effect's extra move), Cockerel Claw Tea (refreshUses) and Duneborne's Oasis (a rest report reroll). Contract: "Cross-actor rest
// operations, casts and rerolls (Z2)" in docs/AUTOMATION_V2_SCHEMA.md.
import { describe, expect, it } from 'vitest';
import { addEffect, runAction, type Automation as V1Automation } from './engine';
import { canTakeLongMovesInShortRest, resolveRest, restPassives, restSlots, type RestOptions } from './rest';
import { v2RestChoices, v2RestId, v2RestRule, v2RestTargetQuestion } from './rest-v2';
import { syncAutomationState } from './automation-state';
import { dice, liveFiles, lookup, optionsFor, picksFor, sheets, state, uses, v1Files } from './rest-parity-support';
import { linkedActorSnapshot, sheetContext, sheetSources } from '../automation-v2/dispatch';
import { runRule } from '../automation-v2/runtime';
import type { ActorSnapshot } from '../automation-v2/evaluate';
import type { LinkedActor } from '../protocol';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived } from './engine';
import { convertV1Automation } from '../automation-v2/convert-v1';

const ARMORER = { slot: 'card', category: 'domain-cards', id: 'armorer' } as const;
const RECOVERY = { slot: 'card', category: 'domain-cards', id: 'recovery' } as const;
const SAFE_HAVEN = { slot: 'card', category: 'domain-cards', id: 'safe-haven' } as const;
const TEA = { slot: 'consumable', category: 'consumables', id: 'cockerel-claw-tea' } as const;
const OASIS = { slot: 'heritage', category: 'communities', id: 'duneborne', feature: 'Oasis' } as const;
const REPAIR = 'Repair Armor (1d4+Tier Armor Slots)';
const REPAIR_ALL = 'Repair All Armor';
const TEND_ALL = 'Tend to All Wounds (clear all HP)';
const STRESS = 'Clear Stress (1d4+Tier)';

const linked = (id: string, name: string, armor: number, effects: LinkedActor['effects'] = []): LinkedActor => ({ id, name, level: 3,
  hp: { on: 2, slots: 6 }, stress: { on: 1, slots: 6 }, hope: { on: 2, slots: 6 }, armorTrack: { on: armor, slots: 4 }, permanentHp: 0,
  lockedHp: 0, effects });
/** Saves v2 counters of a source on the sheet, as a run would have spent them. */
function setCounters(c: CharacterSheet, key: string, counters: Record<string, { used: number; per: string }>) {
  const state = (c.automationState ??= { version: 1, sources: {} } as never) as unknown as { sources: Record<string, Record<string, unknown>> };
  const kind = sheetSources(c).sources.find(source => source.key === key)!;
  state.sources[key] = { ...state.sources[key] ?? { source: { kind: kind.kind, name: kind.name } }, counters };
}
const party = (...actors: LinkedActor[]): Record<string, ActorSnapshot> => Object.fromEntries(actors.map(actor => [actor.id, linkedActorSnapshot(actor)]));

/** v1's host repair of the other characters for Armorer (`resolveBoneValorRest`): each clears min(marked, repairAllies). */
const v1Repair = (actors: LinkedActor[], repair: number) => actors.map(actor => ({ id: actor.id, before: actor.armorTrack.on,
  after: actor.armorTrack.on - Math.min(actor.armorTrack.on, repair) }));

describe('Armorer: the allies\' armor repair the rest request carries (task Z2)', () => {
  const allies = [linked('bo', 'Bo', 2), linked('cy', 'Cy', 0)];
  for (const [kind, move] of [['short', REPAIR], ['long', REPAIR_ALL]] as const) {
    it(`repairs every other character's armor after ${move} in a ${kind} rest, as v1's host does, and the rest itself as v1`, () => {
      const { v1, v2 } = sheets([ARMORER], c => { c.armorTrack.on = 3; });
      const r1 = resolveRest(v1, kind, picksFor(v1, kind, [move], {}), {}, dice(2));
      const r2 = resolveRest(v2, kind, picksFor(v2, kind, [move], {}), {}, dice(2), { actors: party(...allies) });
      // The resting character's own repair and the rest's state are v1's; v2 adds the line of the allies' repair after the move.
      expect(r2.lines.slice(0, r1.lines.length)).toEqual(r1.lines);
      expect(r2.lines.slice(r1.lines.length)).toEqual(['Armorer: Rest move benefit: Bo: cleared 1 Armor Slots, Cy: cleared 0 Armor Slots']);
      expect(state(v2)).toEqual(state(v1));
      const ops = r2.allies!.flatMap(run => run.operations);
      expect(r2.allies!.map(run => [run.name, run.rule, run.kind])).toEqual([['Armorer', kind === 'short' ? 'rest-modifier-0' : 'rest-modifier-1', 'card']]);
      expect(ops.map(op => ({ id: (op.resource as { resource: { actor: string } }).resource.actor, before: op.before, after: op.after })))
        .toEqual(v1Repair(allies, 1));
      expect(ops[0]).toEqual({ type: 'change', resource: { resource: { actor: 'bo', track: 'armor' } }, operation: 'clear', requested: 1,
        amount: 1, before: 2, after: 1 });
    });
  }

  it('does nothing for a repair aimed at an ally, for another move, or without host-linked characters (v1\'s host gate)', () => {
    const { v2 } = sheets([ARMORER], c => { c.armorTrack.on = 3; });
    const ally = resolveRest(structuredClone(v2), 'short', picksFor(v2, 'short', [REPAIR], {}, [true]), {}, dice(2), { actors: party(...allies) });
    expect(ally.allies).toBeUndefined();
    const other = resolveRest(structuredClone(v2), 'short', picksFor(v2, 'short', [STRESS], {}), {}, dice(2), { actors: party(...allies) });
    expect(other.allies).toBeUndefined();
    const offline = resolveRest(structuredClone(v2), 'short', picksFor(v2, 'short', [REPAIR], {}), {}, dice(2));
    expect(offline.allies).toBeUndefined();
    // Without host-linked characters the rest says the other characters were skipped.
    expect(offline.lines).toContain('Armorer: Rest move benefit: no other characters available');
  });

  it('never offers a character known by identity only (no saved sheet)', () => {
    const { v2 } = sheets([ARMORER]);
    const actors = { ...party(allies[0]), npc: { ...linkedActorSnapshot(linked('npc', 'Wolf', 0)), sheetless: true as const } };
    const r2 = resolveRest(v2, 'short', picksFor(v2, 'short', [REPAIR], {}), {}, dice(2), { actors });
    expect(r2.allies![0].operations.map(op => (op.resource as { resource: { actor: string } }).resource.actor)).toEqual(['bo']);
  });
});

describe('Recovery: an ally\'s long-rest move, chosen in the dialog (task Z2)', () => {
  const allies = [linked('bo', 'Bo', 0), linked('cy', 'Cy', 1)];
  const SWITCH = 'Recovery: Spend 1 Hope: allow an ally one long-rest move';

  it('offers the same switch and the caster\'s own long move in a short rest, and asks for one other character', () => {
    const { v1, v2 } = sheets([RECOVERY], c => { c.hope.on = 3; });
    expect(restPassives(v2, 'short').map(item => [item.label, item.defaultOn])).toEqual(restPassives(v1, 'short').map(item => [item.label, item.defaultOn]));
    expect(restPassives(v2, 'long')).toEqual([]);
    expect(restPassives(v1, 'long')).toEqual([]);
    expect(canTakeLongMovesInShortRest(v2)).toBe(true);
    const choice = v2RestChoices(v2, 'short')[0];
    expect(v2RestTargetQuestion(v2, choice, party(...allies))).toEqual({ prompt: 'Choose an ally',
      candidates: [{ id: 'bo', name: 'Bo' }, { id: 'cy', name: 'Cy' }], min: 1, max: 1 });
  });

  it('pays the Hope and gives the chosen ally the effect, as v1\'s host does in the rest request', () => {
    const { v1, v2 } = sheets([RECOVERY], c => { c.hope.on = 3; });
    const o1: RestOptions = { ...optionsFor(v1, 'short', { [SWITCH]: true }), allies: { 'card:Recovery|ally': 'cy' } };
    const o2 = optionsFor(v2, 'short', { [SWITCH]: true });
    const id = Object.keys(o2.passives!)[0];
    o2.targets = { [id]: ['cy'] };
    const r1 = resolveRest(v1, 'short', picksFor(v1, 'short', [TEND_ALL], o1), o1, dice(2));
    const r2 = resolveRest(v2, 'short', picksFor(v2, 'short', [TEND_ALL], o2), o2, dice(2), { actors: party(...allies) });
    expect(r2.lines.slice(0, r1.lines.length - 1)).toEqual(r1.lines.slice(0, -1));
    expect(r2.lines).toContain('Recovery: Spend 1 Hope: allow an ally one long-rest move: spent 1 Hope, Cy: gained Recovery');
    // v1's host takes the Hope from the rest's sheet; the rest pays it on its own copy.
    expect({ ...state(v2), hope: v2.hope.on + 1 }).toEqual(state(v1));
    const [run] = r2.allies!;
    expect(run.operations).toEqual([{ type: 'applyEffect', holder: 'cy', id: expect.any(String), source: run.source,
      effect: { key: 'Recovery', name: 'Recovery', kind: 'buff', duration: 'rest', stacking: 'replaceSource',
        automation: { rules: [{ id: 'rest-config', trigger: { type: 'passive' }, steps: [{ type: 'restConfig', longMovesInShort: true }] }] } },
      params: {} }]);
  });

  it('refuses the rest until an ally is chosen, and an ally that is not offered', () => {
    const { v2 } = sheets([RECOVERY], c => { c.hope.on = 3; });
    const o2 = optionsFor(v2, 'short', { [SWITCH]: true });
    expect(() => resolveRest(structuredClone(v2), 'short', [], o2, dice(2), { actors: party(...allies) })).toThrow(/choose a character/);
    const id = Object.keys(o2.passives!)[0];
    expect(() => resolveRest(structuredClone(v2), 'short', [], { ...o2, targets: { [id]: ['zed'] } }, dice(2), { actors: party(...allies) }))
      .toThrow(/choose available characters/);
  });

  it('lets the ally take one long-rest move in a short rest, as v1\'s effect does, and the rest then ends it', () => {
    const v1Effect = structuredClone(lookup(v1Files, RECOVERY).automation as V1Automation).rest!.passives![0].steps![0].effect!;
    const v2Effect = { id: 'e1', until: 'rest', source: 'Recovery', sourceKey: 'c-recovery', params: {},
      key: 'Recovery', name: 'Recovery', kind: 'buff', stacking: 'replaceSource',
      automation: { rules: [{ id: 'rest-config', trigger: { type: 'passive' }, steps: [{ type: 'restConfig', longMovesInShort: true }] }] } };
    const { v1, v2 } = sheets([], c => { c.hp.on = 4; });
    addEffect(v1, structuredClone(v1Effect), 'Recovery');
    v2.effects.push(structuredClone(v2Effect) as unknown as CharacterSheet['effects'][number]);
    syncAutomationState(v2);
    expect(restSlots(v2, 'short').map(slot => slot.moves.map(move => move.label))).toEqual(restSlots(v1, 'short').map(slot => slot.moves.map(move => move.label)));
    expect(restSlots(v2, 'short')[0].moves.map(move => move.label)).toContain(TEND_ALL);
    const r1 = resolveRest(v1, 'short', picksFor(v1, 'short', [TEND_ALL], {}), {}, dice(2));
    const r2 = resolveRest(v2, 'short', picksFor(v2, 'short', [TEND_ALL], {}), {}, dice(2));
    expect(r2.lines).toEqual(r1.lines);
    expect(state(v2)).toEqual(state(v1));
    expect(v2.effects).toEqual([]);
  });
});

describe('Safe Haven: the spell cast before the rest and its extra move (task Z2)', () => {
  const SWITCH = 'Safe Haven: Cast Safe Haven (2 Hope, +1 move)';

  it('offers v1\'s switch and extra slot, and refuses to resolve the rest before the cast, as v1\'s dialog', () => {
    const { v1, v2 } = sheets([SAFE_HAVEN], c => { c.hope.on = 3; });
    expect(restPassives(v2, 'long').map(item => [item.label, item.defaultOn])).toEqual(restPassives(v1, 'long').map(item => [item.label, item.defaultOn]));
    const o1 = optionsFor(v1, 'long', { [SWITCH]: true });
    const o2 = optionsFor(v2, 'long', { [SWITCH]: true });
    expect(restSlots(v2, 'long', o2).map(slot => slot.label)).toEqual(restSlots(v1, 'long', o1).map(slot => slot.label));
    expect(() => resolveRest(v1, 'long', [], o1, dice(2))).toThrow('Cast the selected Safe Haven before resolving downtime.');
    expect(() => resolveRest(v2, 'long', [], o2, dice(2))).toThrow('Cast the selected Safe Haven before resolving downtime.');
    expect(v2RestChoices(v2, 'long')[0].config.cast).toBe('action-use');
    // Without 2 Hope the switch is not offered (v1: its cost blocks it).
    const poor = sheets([SAFE_HAVEN], c => { c.hope.on = 1; });
    expect(restPassives(poor.v2, 'long')).toEqual(restPassives(poor.v1, 'long'));
    expect(restPassives(poor.v2, 'long')).toEqual([]);
  });

  it('casts the action the choice names: 2 Hope and the effect whose extra move the rest then reads, hiding the switch', async () => {
    const { v1, v2 } = sheets([SAFE_HAVEN], c => { c.hope.on = 3; });
    // v1's host action (the cast): 2 Hope and the effect.
    const action = (lookup(v1Files, SAFE_HAVEN).automation as V1Automation).actions![0];
    v1.hope.on -= 2;
    addEffect(v1, structuredClone(action.steps![0].effect!), 'Safe Haven');
    // The v2 cast: the action rule the choice names, run as the sheet runs it.
    const choice = v2RestChoices(v2, 'long')[0];
    const sources = sheetSources(v2).sources;
    const source = sources.find(item => item.key === choice.source.key)!;
    const result = await runRule({ ...sheetContext(v2, { sources }), createId: () => 'haven' }, source, choice.config.cast!);
    expect(result.status).toBe('completed');
    const ops = (result as { operations: Array<Record<string, unknown>> }).operations;
    expect(ops.map(op => op.type)).toEqual(['spend', 'applyEffect', 'report']);
    // The host's batch stores the effect as it is applied (AutomationBatch.apply).
    const { duration, ...definition } = ops[1].effect as Record<string, unknown>;
    v2.hope.on -= 2;
    v2.effects.push({ ...definition, id: 'haven', until: duration, source: 'Safe Haven', sourceKey: source.key, params: {} } as never);
    syncAutomationState(v2);
    expect(v2RestChoices(v2, 'long')).toEqual([]);
    expect(restPassives(v2, 'long')).toEqual(restPassives(v1, 'long'));
    expect(restSlots(v2, 'long').map(slot => slot.label)).toEqual(restSlots(v1, 'long').map(slot => slot.label));
    expect(restSlots(v2, 'long').map(slot => slot.label)).toEqual(['Move 1', 'Move 2', 'Extra move (Safe Haven)']);
    const r1 = resolveRest(v1, 'long', picksFor(v1, 'long', ['', '', TEND_ALL], {}), {}, dice(2));
    const r2 = resolveRest(v2, 'long', picksFor(v2, 'long', ['', '', TEND_ALL], {}), {}, dice(2));
    expect(r2.lines).toEqual(r1.lines);
    expect(state(v2)).toEqual(state(v1));
  });
});

describe('Cockerel Claw Tea: refreshUses (task Z2)', () => {
  /** A sheet with spent uses of each period: v1 usage entries and v2 counters of the Armorer card's sources. */
  function spent(c: CharacterSheet) {
    c.usage = { 'feat:A': { used: 1, per: 'shortRest' }, 'feat:B': { used: 1, per: 'rest' }, 'feat:C': { used: 1, per: 'longRest' },
      'feat:D': { used: 1, per: 'session' } };
  }

  it('refreshes the other sources\' uses of a long rest\'s periods as v1 does, with v1\'s report line, and consumes the tea', async () => {
    const { v1, v2 } = sheets([TEA], spent);
    const tea = lookup(v1Files, TEA).automation as V1Automation;
    const line = runAction(v1, 'item:Cockerel Claw Tea', tea, tea.actions![0], 'Cockerel Claw Tea');
    expect(line).toContain('refreshed 3 limited feature uses as if after a long rest');
    const sources = sheetSources(v2).sources;
    const source = sources.find(item => item.name === 'Cockerel Claw Tea')!;
    const ctx = sheetContext(v2, { sources });
    const result = await runRule(ctx, source, 'action-drink');
    expect(result.status).toBe('completed');
    const ops = (result as { operations: Array<Record<string, unknown>> }).operations;
    expect(ops).toEqual([{ type: 'refreshUses', source: source.key, through: 'long', refreshed: 0 },
      { type: 'consumeItem', source: source.key, amount: 1, before: 2, after: 1 }]);
    expect(uses(v1)).toEqual({ 'feat:D': 1 });
  });

  it('counts and clears the v2 counters of the periods the step names, keeping its own source\'s and other periods\'', async () => {
    const { v2 } = sheets([TEA, ARMORER, OASIS], c => { c.armorTrack.on = 1; });
    const sources = sheetSources(v2).sources;
    const oasis = sources.find(item => item.name === 'Oasis')!;
    const tea = sources.find(item => item.name === 'Cockerel Claw Tea')!;
    const armorer = sources.find(item => item.name === 'Armorer')!;
    setCounters(v2, oasis.key, { source: { used: 1, per: 'rest' } });
    setCounters(v2, armorer.key, { other: { used: 1, per: 'scene' } });
    setCounters(v2, tea.key, { own: { used: 1, per: 'longRest' } });
    const ctx = sheetContext(v2, { sources });
    const result = await runRule(ctx, tea, 'action-drink');
    const completed = result as { operations: Array<Record<string, unknown>>; state: { sources: Record<string, { counters?: unknown }> } };
    expect(completed.operations[0]).toMatchObject({ type: 'refreshUses', through: 'long', refreshed: 1 });
    expect(completed.state.sources[oasis.key].counters).toBeUndefined();
    expect(completed.state.sources[armorer.key].counters).toEqual({ other: { used: 1, per: 'scene' } });
    expect(completed.state.sources[tea.key].counters).toEqual({ own: { used: 1, per: 'longRest' } });
  });
});

describe('refreshUses on a rest benefit, run by the rest dialog (task Z2)', () => {
  it('refreshes the other uses of a long rest\'s periods in a short rest, as v1\'s runAction in the rest', () => {
    const automation = { uses: { max: 1, per: 'longRest' }, rest: { passives: [{ id: 'r', label: 'Refresh', defaultOn: true, refreshUses: 'long' }] } } as V1Automation;
    const converted = convertV1Automation(automation, 'classes', '/automation', new Map());
    const make = (value: unknown) => {
      const c = emptyCharacter('Refresher');
      c.mancer = { done: true };
      c.level = 5;
      c.features.push({ source: 'Test', name: 'Charm', text: '', automation: structuredClone(value) as V1Automation });
      c.features.push({ source: 'Test', name: 'Other', text: '', automation: { uses: { max: 1, per: 'longRest' } } as V1Automation });
      c.usage = { 'feat:Other': { used: 1, per: 'longRest' }, 'feat:Gone': { used: 1, per: 'session' } };
      syncAutomationState(c);
      syncDerived(c);
      return c;
    };
    const v1 = make(automation);
    const v2 = make(converted);
    const r1 = resolveRest(v1, 'short', [], {}, dice(2));
    const r2 = resolveRest(v2, 'short', [], {}, dice(2));
    expect(r2.lines).toEqual(r1.lines);
    expect(r2.lines[0]).toBe('Charm: Refresh: refreshed 1 limited feature use as if after a long rest');
    expect(uses(v2)).toEqual(uses(v1));
    // The benefit spends its source's use, which the refresh keeps (v1 skips the acting key); the other source's is refreshed.
    expect(uses(v2)).toEqual({ 'feat:Gone': 1, 'feat:Charm': 1 });
  });
});

describe('Duneborne\'s Oasis: a rest report reroll (task Z2)', () => {
  it('converts to an optional rest.reported rule that spends the use and rerolls the die, keeping the higher result', async () => {
    const { v2 } = sheets([OASIS]);
    const sources = sheetSources(v2).sources;
    const oasis = sources.find(item => item.name === 'Oasis')!;
    expect(oasis.automation.rules.find(rule => rule.id === 'rest-reroll')).toEqual({ id: 'rest-reroll', label: 'Reroll downtime die',
      trigger: { type: 'event', event: 'rest.reported', activation: 'optional' },
      steps: [{ type: 'use', counter: 'source' }, { type: 'rerollRestDie', keep: 'higher' }] });
    const event = { rest: { kind: 'short', die: { index: 1, expression: '1d4+2', value: 4 } } };
    for (const [face, kept] of [[1, 4], [4, 6]]) {
      const ctx = { ...sheetContext(v2, { sources }), rollDie: () => face };
      const result = await runRule(ctx, oasis, 'rest-reroll', event);
      const ops = (result as { operations: Array<Record<string, unknown>> }).operations;
      expect(ops).toEqual([{ type: 'use', source: oasis.key, counter: 'source', used: 1, max: 1 },
        { type: 'rerollRestDie', source: oasis.key, die: 1, expression: '1d4+2', previous: 4, rolled: face + 2, kept }]);
    }
    // A spent use blocks it (v1 hides the button while no use is left).
    setCounters(v2, oasis.key, { source: { used: 1, per: 'rest' } });
    const spent = await runRule(sheetContext(v2, { sources: sheetSources(v2).sources }), oasis, 'rest-reroll', event);
    expect(spent.status).toBe('failed');
  });

  it('is the live entry, v2', () => {
    expect(Object.hasOwn(lookup(liveFiles, OASIS).automation as object, 'rules')).toBe(true);
    expect(v2RestRule).toBeTypeOf('function');
    expect(v2RestId).toBeTypeOf('function');
  });
});
