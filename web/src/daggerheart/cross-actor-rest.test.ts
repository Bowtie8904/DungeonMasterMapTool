// Rest rules that reach other characters or the rest report, on test catalog entries: an ally repair the rest request carries,
// an ally's effect chosen in the dialog (and its long-rest move in a short rest), a cast before the rest and its effect's extra
// move, refreshUses and a rest report reroll. Contract: "Cross-actor rest operations, casts and rerolls" in
// docs/AUTOMATION_V2_SCHEMA.md.
import { describe, expect, it, vi } from 'vitest';
import { restRerollButtons } from './sheet/sheet-actions';
import type { CommitRequest } from './automation/surfaces';
import type { Automation, Rule } from '../automation/schema';
import FIXTURES from '../test-support/fixtures/daggerheart/cross-actor-rest.json';
import { canTakeLongMovesInShortRest, resolveRest, restPassives, restSlots } from './rest';
import { restChoices, restTargetQuestion } from './rest-rules';
import { syncAutomationState } from './automation-state';
import { catalogFiles, dice, lookup, nameOf, optionsFor, picksFor, restAllyContext, ruleLabel, ruleLine, sheet, state, trackChange, uses } from '../test-support/rest';
import { linkedActorSnapshot, sheetContext, sheetSources } from './automation/dispatch';
import { runRule, dieByDie } from '../automation/runtime';
import type { ActorSnapshot } from '../automation/evaluate';
import type { LinkedActor } from '../protocol';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived } from './engine';
import { sharedPlural, sharedText } from './text-catalog';
import { trackCountText } from './texts';

const REPAIRER = { slot: 'card', category: 'domain-cards', id: 'test-ally-armor-repair-card' } as const;
const LONG_MOVE = { slot: 'card', category: 'domain-cards', id: 'test-ally-long-move-card' } as const;
const SHELTER = { slot: 'card', category: 'domain-cards', id: 'test-shelter-cast-card' } as const;
const TEA = { slot: 'consumable', category: 'consumables', id: 'test-refresh-tea' } as const;
const REROLL = { slot: 'heritage', category: 'communities', id: 'test-reroll-community', feature: 'Test Reroll' } as const;

/** The step of type `type` in rule `ruleId` of the picked entry (searched through forEach steps). */
function stepOf<T>(pick: typeof REPAIRER | typeof LONG_MOVE, ruleId: string, type: string): T {
  const rule = (lookup(catalogFiles, pick).automation as unknown as { rules: Rule[] }).rules.find(item => item.id === ruleId)!;
  const steps = rule.steps.flatMap(step => step.type === 'forEach' ? [step, ...step.steps] : [step]);
  return steps.find(step => step.type === type) as T;
}

const linked = (id: string, name: string, armor: number, effects: LinkedActor['effects'] = []): LinkedActor => ({ id, name, level: 3,
  hp: { on: 2, slots: 6 }, stress: { on: 1, slots: 6 }, hope: { on: 2, slots: 6 }, armorTrack: { on: armor, slots: 4 }, permanentHp: 0,
  lockedHp: 0, effects });
/** Saves automation counters of a source on the sheet, as a run would have spent them. */
function setCounters(c: CharacterSheet, key: string, counters: Record<string, { used: number; per: string }>) {
  const state = (c.automationState ??= { version: 1, sources: {} } as never) as unknown as { sources: Record<string, Record<string, unknown>> };
  const kind = sheetSources(c).sources.find(source => source.key === key)!;
  state.sources[key] = { ...state.sources[key] ?? { source: { kind: kind.kind, name: kind.name } }, counters };
}
const party = (...actors: LinkedActor[]): Record<string, ActorSnapshot> => Object.fromEntries(actors.map(actor => [actor.id, linkedActorSnapshot(actor)]));
/** The report part of a change of another character's core track. */
const otherClear = (actor: string, amount: number, track: string) => sharedText('report.otherActor', { actor, line: trackChange('clear', amount, track) });

/** The repair of the other characters: each clears min(marked, repair). */
const expectedRepair = (actors: LinkedActor[], repair: number) => actors.map(actor => ({ id: actor.id, before: actor.armorTrack.on,
  after: actor.armorTrack.on - Math.min(actor.armorTrack.on, repair) }));

describe('an automatic move benefit repairing every other character\'s armor, carried by the rest request', () => {
  const allies = [linked('bo', 'Bo', 2), linked('cy', 'Cy', 0)];
  const label = () => ruleLabel(REPAIRER, 'rest-modifier-0');
  for (const [kind, move, rule] of [['short', 'repair', 'rest-modifier-0'], ['long', 'repair-all', 'rest-modifier-1']] as const) {
    it(`repairs every other character's armor after ${move} in a ${kind} rest, and the rest itself`, () => {
      const c = sheet([REPAIRER], c => { c.armorTrack.on = 3; });
      const r = resolveRest(c, kind, picksFor(c, kind, [move], {}), {}, dice(2), { actors: party(...allies) });
      // The resting character's own repair, then the line of the allies' repair after the move.
      expect(r.lines).toHaveLength(2);
      expect(r.lines[1]).toBe(ruleLine(nameOf(REPAIRER), label(), otherClear('Bo', 1, 'armor'), otherClear('Cy', 0, 'armor')));
      const ops = r.allies!.flatMap(run => run.operations);
      expect(r.allies!.map(run => [run.name, run.rule, run.kind, run.label])).toEqual([[nameOf(REPAIRER), rule, 'card', label()]]);
      expect(ops.map(op => ({ id: (op.resource as { resource: { actor: string } }).resource.actor, before: op.before, after: op.after })))
        .toEqual(expectedRepair(allies, 1));
      expect(ops[0]).toEqual({ type: 'change', resource: { resource: { actor: 'bo', track: 'armor' } }, operation: 'clear', requested: 1,
        amount: 1, before: 2, after: 1 });
    });
  }

  it('does nothing for a repair aimed at an ally, for another move, or without host-linked characters (the host gate)', () => {
    const c = sheet([REPAIRER], c => { c.armorTrack.on = 3; });
    const ally = resolveRest(structuredClone(c), 'short', picksFor(c, 'short', ['repair'], {}, [true]), {}, dice(2), restAllyContext(party(...allies)));
    expect(ally.allies).toBeUndefined();
    const other = resolveRest(structuredClone(c), 'short', picksFor(c, 'short', ['stress'], {}), {}, dice(2), { actors: party(...allies) });
    expect(other.allies).toBeUndefined();
    const offline = resolveRest(structuredClone(c), 'short', picksFor(c, 'short', ['repair'], {}), {}, dice(2));
    expect(offline.allies).toBeUndefined();
    // Without host-linked characters the rest says the other characters were skipped.
    expect(offline.lines).toContain(ruleLine(nameOf(REPAIRER), label(), 'no other characters available'));
  });

  it('never offers a character known by identity only (no saved sheet)', () => {
    const c = sheet([REPAIRER]);
    const actors = { ...party(allies[0]), npc: { ...linkedActorSnapshot(linked('npc', 'Wolf', 0)), sheetless: true as const } };
    const r = resolveRest(c, 'short', picksFor(c, 'short', ['repair'], {}), {}, dice(2), { actors });
    expect(r.allies![0].operations.map(op => (op.resource as { resource: { actor: string } }).resource.actor)).toEqual(['bo']);
  });
});

describe('an ally\'s long-rest move, chosen in the dialog', () => {
  const allies = [linked('bo', 'Bo', 0), linked('cy', 'Cy', 1)];
  const SWITCH = () => `${nameOf(LONG_MOVE)}: ${ruleLabel(LONG_MOVE, 'rest-ally')}`;
  const prompt = () => stepOf<{ prompt: string }>(LONG_MOVE, 'rest-ally', 'selectTargets').prompt;

  it('offers the switch in a short rest only and the caster\'s own long move, and asks for one other character', () => {
    const c = sheet([LONG_MOVE], c => { c.hope.on = 3; });
    expect(restPassives(c, 'short').map(item => [item.label, item.defaultOn])).toEqual([[SWITCH(), false]]);
    expect(restPassives(c, 'long')).toEqual([]);
    expect(canTakeLongMovesInShortRest(c)).toBe(true);
    const choice = restChoices(c, 'short')[0];
    expect(restTargetQuestion(c, choice, party(...allies))).toEqual({ prompt: prompt(),
      candidates: [{ id: 'bo', name: 'Bo' }, { id: 'cy', name: 'Cy' }], min: 1, max: 1 });
  });

  it('pays the Hope and gives the chosen ally the effect in the rest request', () => {
    const c = sheet([LONG_MOVE], c => { c.hope.on = 3; });
    const o = optionsFor(c, 'short', { [SWITCH()]: true });
    const id = Object.keys(o.passives!)[0];
    o.targets = { [id]: ['cy'] };
    const r = resolveRest(c, 'short', picksFor(c, 'short', ['tend-all'], o), o, dice(2), { actors: party(...allies) });
    const effect = stepOf<{ effect: { name: string; duration: string } & Record<string, unknown> }>(LONG_MOVE, 'rest-ally', 'applyEffect').effect;
    expect(r.lines).toHaveLength(2);
    expect(r.lines[1]).toBe(ruleLine(nameOf(LONG_MOVE), ruleLabel(LONG_MOVE, 'rest-ally'), sharedText('report.spent', { cost: trackCountText('hope', 1) }),
      sharedText('report.otherActor', { actor: 'Cy', line: sharedText('report.effect.gained', { effect: effect.name }) })));
    // The rest pays the Hope on its own copy of the sheet.
    expect(state(c)).toMatchObject({ hp: 0, stress: 0, armor: 0, hope: 2, effects: [], shortRestsInRow: 1 });
    const [run] = r.allies!;
    expect(run.operations).toEqual([{ type: 'applyEffect', holder: 'cy', id: expect.any(String), source: run.source, effect, params: {} }]);
  });

  it('refuses the rest until an ally is chosen, and an ally that is not offered', () => {
    const c = sheet([LONG_MOVE], c => { c.hope.on = 3; });
    const o = optionsFor(c, 'short', { [SWITCH()]: true });
    expect(() => resolveRest(structuredClone(c), 'short', [], o, dice(2), { actors: party(...allies) }))
      .toThrow(`${nameOf(LONG_MOVE)}: ${sharedPlural('blocked.chooseTargets', 1, { prompt: prompt(), count: 1 })}`);
    const id = Object.keys(o.passives!)[0];
    expect(() => resolveRest(structuredClone(c), 'short', [], { ...o, targets: { [id]: ['zed'] } }, dice(2), { actors: party(...allies) }))
      .toThrow(/choose available characters/);
  });

  it('lets the ally take one long-rest move in a short rest, and the rest then ends it', () => {
    const { duration: _duration, ...definition } = stepOf<{ effect: Record<string, unknown> }>(LONG_MOVE, 'rest-ally', 'applyEffect').effect;
    const c = sheet([], c => { c.hp.on = 4; });
    c.effects.push({ ...structuredClone(definition), id: 'e1', until: 'rest', source: nameOf(LONG_MOVE), sourceKey: 'c-long', params: {} } as never);
    syncAutomationState(c);
    // Two slots, each offering the long-rest moves beside the short-rest ones.
    const moves = ['tend', 'stress', 'repair', 'prepare', 'prepare-group', 'tend-all', 'stress-all', 'repair-all', 'project'];
    expect(restSlots(c, 'short').map(slot => slot.moves.map(move => move.id))).toEqual([moves, moves]);
    const r = resolveRest(c, 'short', picksFor(c, 'short', ['tend-all'], {}), {}, dice(2));
    expect(r.lines).toHaveLength(1);
    expect(state(c)).toMatchObject({ hp: 0, hope: 2, effects: [], shortRestsInRow: 1 });
    expect(c.effects).toEqual([]);
  });
});

describe('a choice cast before the rest and its effect\'s extra move', () => {
  const SWITCH = () => `${nameOf(SHELTER)}: ${ruleLabel(SHELTER, 'rest-shelter')}`;
  const MOVE_SLOTS = () => [sharedText('rest.slot.move', { number: 1 }), sharedText('rest.slot.move', { number: 2 })];

  it('offers the switch and extra slot, and refuses to resolve the rest before the cast', () => {
    const c = sheet([SHELTER], c => { c.hope.on = 3; });
    expect(restPassives(c, 'long').map(item => [item.label, item.defaultOn])).toEqual([[SWITCH(), false]]);
    const o = optionsFor(c, 'long', { [SWITCH()]: true });
    expect(restSlots(c, 'long', o).map(slot => slot.label)).toEqual([...MOVE_SLOTS(), sharedText('rest.slot.extra', { source: nameOf(SHELTER) })]);
    expect(() => resolveRest(c, 'long', [], o, dice(2))).toThrow(sharedText('rest.error.uncast', { source: nameOf(SHELTER) }));
    expect(restChoices(c, 'long')[0].config.cast).toBe('action-use');
    // Without 2 Hope the switch is not offered (its cost blocks it).
    const poor = sheet([SHELTER], c => { c.hope.on = 1; });
    expect(restPassives(poor, 'long')).toEqual([]);
  });

  it('casts the action the choice names: its Hope and the effect whose extra move the rest then reads, hiding the switch', async () => {
    const c = sheet([SHELTER], c => { c.hope.on = 3; });
    // The cast: the action rule the choice names, run as the sheet runs it.
    const choice = restChoices(c, 'long')[0];
    const sources = sheetSources(c).sources;
    const source = sources.find(item => item.key === choice.source.key)!;
    const result = await runRule({ ...sheetContext(c, { sources }), createId: () => 'shelter' }, source, choice.config.cast!);
    expect(result.status).toBe('completed');
    const ops = (result as { operations: Array<Record<string, unknown>> }).operations;
    expect(ops.map(op => op.type)).toEqual(['spend', 'applyEffect']);
    // The host's batch stores the effect as it is applied (AutomationBatch.apply).
    const { duration, ...definition } = ops[1].effect as Record<string, unknown>;
    c.hope.on -= 2;
    c.effects.push({ ...definition, id: 'shelter', until: duration, source: nameOf(SHELTER), sourceKey: source.key, params: {} } as never);
    syncAutomationState(c);
    expect(restChoices(c, 'long')).toEqual([]);
    expect(restPassives(c, 'long')).toEqual([]);
    // The effect is a source of its own, named after the effect.
    expect(restSlots(c, 'long').map(slot => slot.label)).toEqual([...MOVE_SLOTS(), sharedText('rest.slot.extra', { source: definition.name as string })]);
    const r = resolveRest(c, 'long', picksFor(c, 'long', ['', '', 'tend-all'], {}), {}, dice(2));
    expect(r.lines).toHaveLength(1);
    expect(state(c)).toMatchObject({ hope: 1, effects: [], shortRestsInRow: 0, longRestRevision: 1 });
  });
});

describe('refreshUses on an action', () => {
  /** A sheet with spent uses of each period in its usage entries. */
  function spent(c: CharacterSheet) {
    c.usage = { 'feat:A': { used: 1, per: 'shortRest' }, 'feat:B': { used: 1, per: 'rest' }, 'feat:C': { used: 1, per: 'longRest' },
      'feat:D': { used: 1, per: 'session' } };
  }

  it('refreshes the other sources\' uses of a long rest\'s periods and consumes the item', async () => {
    const c = sheet([TEA], spent);
    const sources = sheetSources(c).sources;
    const source = sources.find(item => item.name === nameOf(TEA))!;
    const result = await runRule(sheetContext(c, { sources }), source, 'action-drink');
    expect(result.status).toBe('completed');
    const ops = (result as { operations: Array<Record<string, unknown>> }).operations;
    expect(ops).toEqual([{ type: 'refreshUses', source: source.key, through: 'long', refreshed: 0 },
      { type: 'consumeItem', source: source.key, amount: 1, before: 2, after: 1 }]);
  });

  it('counts and clears the counters of the periods the step names, keeping its own source\'s and other periods\'', async () => {
    const c = sheet([TEA, REPAIRER, REROLL]);
    const sources = sheetSources(c).sources;
    const reroll = sources.find(item => item.name === nameOf(REROLL))!;
    const tea = sources.find(item => item.name === nameOf(TEA))!;
    const repairer = sources.find(item => item.name === nameOf(REPAIRER))!;
    setCounters(c, reroll.key, { source: { used: 1, per: 'rest' } });
    setCounters(c, repairer.key, { other: { used: 1, per: 'scene' } });
    setCounters(c, tea.key, { own: { used: 1, per: 'longRest' } });
    const result = await runRule(sheetContext(c, { sources }), tea, 'action-drink');
    const completed = result as { operations: Array<Record<string, unknown>>; state: { sources: Record<string, { counters?: unknown }> } };
    expect(completed.operations[0]).toMatchObject({ type: 'refreshUses', through: 'long', refreshed: 1 });
    expect(completed.state.sources[reroll.key].counters).toBeUndefined();
    expect(completed.state.sources[repairer.key].counters).toEqual({ other: { used: 1, per: 'scene' } });
    expect(completed.state.sources[tea.key].counters).toEqual({ own: { used: 1, per: 'longRest' } });
  });
});

describe('refreshUses on a rest benefit, run by the rest dialog', () => {
  it('refreshes the other uses of a long rest\'s periods in a short rest', () => {
    // A once-per-long-rest benefit that refreshes the other uses as if after a long rest; Other's once-per-long-rest use is spent.
    const c = emptyCharacter('Refresher');
    c.mancer = { done: true };
    c.level = 5;
    c.features.push({ source: 'Test', name: 'Charm', text: '', automation: structuredClone(FIXTURES.refreshBenefit) as unknown as Automation });
    c.features.push({ source: 'Test', name: 'Other', text: '' });
    c.usage = { 'feat:Other': { used: 1, per: 'longRest' }, 'feat:Gone': { used: 1, per: 'session' } };
    syncAutomationState(c);
    syncDerived(c);
    const r = resolveRest(c, 'short', [], {}, dice(2));
    expect(r.lines[0]).toBe(ruleLine('Charm', 'Refresh', sharedPlural('report.refreshUses', 1, { count: 1, through: 'long' })));
    // The benefit spends its source's use, which the refresh keeps (it skips the acting source); the other source's is refreshed.
    expect(uses(c)).toEqual({ 'feat:Gone': 1, 'feat:Charm': 1 });
  });
});

describe('a rest report reroll', () => {
  it('is an optional rest.reported rule that spends the use and rerolls the die, keeping the higher result', async () => {
    const c = sheet([REROLL]);
    const sources = sheetSources(c).sources;
    const reroll = sources.find(item => item.name === nameOf(REROLL))!;
    const event = { rest: { kind: 'short', die: { index: 1, expression: '1d4+2', value: 4 } } };
    for (const [face, kept] of [[1, 4], [4, 6]]) {
      const ctx = { ...sheetContext(c, { sources }), rollDice: dieByDie(() => face) };
      const result = await runRule(ctx, reroll, 'rest-reroll', event);
      const ops = (result as { operations: Array<Record<string, unknown>> }).operations;
      expect(ops).toEqual([{ type: 'use', source: reroll.key, counter: 'source', used: 1, max: 1 },
        { type: 'rerollRestDie', source: reroll.key, die: 1, expression: '1d4+2', previous: 4, rolled: face + 2, kept }]);
    }
    // A spent use blocks it.
    setCounters(c, reroll.key, { source: { used: 1, per: 'rest' } });
    const spent = await runRule(sheetContext(c, { sources: sheetSources(c).sources }), reroll, 'rest-reroll', event);
    expect(spent.status).toBe('failed');
  });

  it('offers the reroll on a rest report die and commits it with the report it names', async () => {
    const c = sheet([REROLL]);
    const requests: CommitRequest[] = [];
    const commit = vi.fn(async (request: CommitRequest) => { requests.push(request); return true; });
    const logs: string[] = [];
    const die = { index: 1, expression: '1d4+2', value: 4 };
    const offers = await restRerollButtons(c, { commit, onLog: text => { logs.push(text); } }, { id: 'report-1', ts: 7 }, die);
    expect(offers.map(offer => [offer.name, offer.rule, offer.blocker])).toEqual([[nameOf(REROLL), 'rest-reroll', undefined]]);
    expect(await offers[0].run()).toBe('');
    expect(commit).toHaveBeenCalledTimes(1);
    const operations = requests[0].runs[0].result.operations as Array<Record<string, unknown>>;
    expect(operations.find(op => op.type === 'rerollRestDie')).toMatchObject({ die: 1, previous: 4, message: { id: 'report-1', ts: 7 } });
    expect(await restRerollButtons(c, { commit, readOnly: () => true }, { id: 'report-1', ts: 7 }, die))
      .toEqual([expect.objectContaining({ blocker: expect.any(String) })]);
  });
});
