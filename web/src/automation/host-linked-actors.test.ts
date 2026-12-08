// Host-linked actor data. The sheet stages another character from its host-linked copy (`linkedActors`, the host's
// `LinkedActors.snapshot`), so a target action, a Hope transfer or distribution and a healing spell run as rules and commit one
// batch that changes the other character's live sheet. `hostClear` below restates the host's track clear. Every source is a
// test catalog entry (src/test/resources/test-catalogs): Test Ally Mend Card, Test Hope Share Card, Test Recovery Lock Card,
// Test Second Breath Card, Test Beam Card, Test Fear Turn Card, and Test Summoning Class's circles spent by Test Circle Commands.
// The batches are pinned in `host-linked-actor-batches.json` (rewrite with UPDATE_HOST_LINKED_ACTORS_FIXTURE=1); the host applies
// batches of the same shapes in `AutomationBatchLinkedActorsTest`.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { applyLinkedActors, hostSheetOptions, type LinkedActors } from '../daggerheart/online-sheet-options';
import type { LinkedActor } from '../protocol';
import { buildBatch } from '../daggerheart/automation/batch';
import { linkedActorSnapshot, sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { rollEventContext, rollEventData } from './roll-event';
import { runRule, type RuntimeSource, dieByDie } from './runtime';
import type { Automation, Rule } from './schema';
import type { ActorSnapshot } from './evaluate';
import { actionReport } from '../daggerheart/automation/surfaces';
import { sharedPlural, sharedText } from '../daggerheart/text-catalog';
import { testEntry } from '../test-support/test-catalogs';

type Card = { id: string; name: string; domain: string; level: number; cardType: string; recall: number; text: string; automation: Automation };
type Feature = { name: string; text?: string; automation?: Automation };

const MEND = 'test-ally-mend-card';
const SHARE = 'test-hope-share-card';
const LOCK = 'test-recovery-lock-card';
const BREATH = 'test-second-breath-card';
const BEAM = 'test-beam-card';
const COMMANDS = 'test-circle-commands-card';
const FEAR_TURN = 'test-fear-turn-card';

const card = (id: string): Card => testEntry<Card>('domain-cards', id);
const ruleOf = (id: string, rule: string): Rule => card(id).automation.rules.find(item => item.id === rule)!;

/** The first `unavailable` text of a step of `type` in the rule (the refusal the run reports). */
function unavailable(id: string, rule: string, type: string): string {
  const find = (steps: unknown[]): string | undefined => {
    for (const step of steps as Array<Record<string, unknown>>) {
      if (step.type === type && typeof step.unavailable === 'string') return step.unavailable;
      for (const key of ['steps', 'then', 'else']) if (Array.isArray(step[key])) { const found = find(step[key] as unknown[]); if (found) return found; }
    }
    return undefined;
  };
  return find(ruleOf(id, rule).steps)!;
}

/** The host's copy of a party member (`LinkedActors.snapshot`), as the sheet receives it. */
function linked(c: CharacterSheet, id: string): LinkedActor {
  return { id, name: c.name, level: c.level, hp: { ...c.hp }, stress: { ...c.stress }, hope: { on: c.hope.on, slots: c.hope.slots },
    armorTrack: { ...c.armorTrack }, permanentHp: c.permanentHp ?? 0,
    lockedHp: c.effects.reduce((sum, effect) => sum + Math.max(0, effect.lockedHp ?? 0), 0),
    effects: c.effects.map(effect => ({ id: effect.id, key: (effect as { key?: string }).key || effect.name,
      ...effect.sourceKey !== undefined && { source: effect.sourceKey } })) };
}

function bare(name: string): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.activeWeapons = [];
  c.resources = {}; c.name = name; c.level = 3;
  c.hp.on = 0; c.hp.slots = 6; c.stress.on = 0; c.stress.slots = 6; c.hope.on = 4; c.hope.slots = 6; c.armorTrack.on = 0; c.armorTrack.slots = 3;
  c.scars = 0; c.permanentHp = 0;
  return c;
}

/** A test card in a character's loadout. */
function addCard(c: CharacterSheet, id: string, automation?: Automation): void {
  const e = card(id);
  c.loadout.push({ name: e.name, domain: e.domain as never, level: e.level, type: e.cardType as 'Spell', recall: e.recall, text: e.text,
    automation: (automation ?? e.automation) as never });
}

/** The caster with the test card. */
function caster(id: string, name = 'Caster'): CharacterSheet {
  const c = bare(name);
  addCard(c, id);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const SOURCE = (c: CharacterSheet, name?: string): RuntimeSource => {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(item => !item.inactive && (name === undefined ? item.automation.rules.some(rule => rule.trigger.type !== 'passive') : item.name === name))!;
};

/** A summoner: Test Summoning Class's features (the circles' pools) and the test `cards`, holding `circles` entities by circle. */
function summoner(circles: Record<string, number>, cards: string[]): CharacterSheet {
  const c = bare('Caster');
  const e = testEntry<{ name: string; features: Feature[] }>('classes', 'test-summoning-class');
  c.className = e.name;
  for (const f of e.features) c.features.push({ name: f.name, text: f.text ?? '', source: e.name, ...f.automation && { automation: f.automation as never } });
  for (const id of cards) addCard(c, id);
  c.resources = { ...circles };
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

interface Answers { targets?: string[]; amounts?: number[]; choice?: string[]; faces?: number[] }

async function run(c: CharacterSheet, allies: Record<string, CharacterSheet>, rule: string, answers: Answers, event?: Record<string, unknown>, name?: string) {
  const amounts = [...answers.amounts ?? []], faces = [...answers.faces ?? []];
  const linkedCopies: LinkedActors = new Map();
  applyLinkedActors(linkedCopies, { type: 'linkedActors', full: true, removed: [],
    actors: Object.entries(allies).map(([id, ally]) => linked(ally, id)) });
  // The party and its snapshots as the Online Play sheet builds them (hostSheetOptions).
  const options = hostSheetOptions('self', () => undefined, () => Object.entries(allies).map(([id, ally]) => ({ id, name: ally.name, ownerId: `${id}-player` }) as never),
    () => true, linkedCopies);
  const sources = sheetSources(c).sources;
  let ids = 0;
  const ctx = { ...sheetContext(c, { sources, actors: options.partyActors!(), party: options.partyMembers!() }), rollDice: dieByDie(() => faces.shift() ?? 1),
    createId: () => `k7-effect-${ids++}`,
    interactions: {
      selectTargets: (request: { candidates: { id: string }[] }) => (answers.targets ?? []).filter(id => request.candidates.some(item => item.id === id)),
      requestAmount: () => amounts.shift() ?? 1,
      choose: () => answers.choice ?? [],
    } };
  const src = SOURCE(c, name);
  const before = structuredClone(ctx.state);
  const result = await runRule(ctx, src, rule, event);
  const found = src.automation.rules.find(item => item.id === rule)!;
  return { ctx, src, before, result, sources, rule: found };
}

const SPELLCAST = (id: string) => ['action', 'spellcast', `card:${card(id).name}`];
const posted = (tags: string[], total: number, hope: number, fear: number, kind = 'action') =>
  rollEventData(rollEventContext({ kind: kind as 'action', tags }), { total, duality: { hope, fear } });

/** The host's clear of a track: HP stops at the healing floor. */
function hostClear(c: CharacterSheet, track: 'hp' | 'stress', amount: number): number {
  const floor = track === 'hp' ? Math.min(c.hp.slots, (c.permanentHp ?? 0) + c.effects.reduce((sum, effect) => sum + Math.max(0, effect.lockedHp ?? 0), 0)) : 0;
  return Math.max(floor, c[track].on - Math.max(0, amount));
}

const track = (result: Awaited<ReturnType<typeof run>>['result'], actor: string, name: 'hp' | 'stress' | 'hope') => {
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  const tracks = result.state.actors[actor].tracks;
  return name === 'hope' ? tracks.hope.current : tracks[name].marked;
};

describe('Host-linked actor snapshots', () => {
  it('turns the host-linked copy into an actor snapshot with its tracks, HP floor and effect keys, and only for party members', () => {
    const ally = bare('Ally');
    ally.hp.on = 3; ally.permanentHp = 1; ally.effects = [{ id: 'e1', name: 'Shield', kind: 'buff', until: 'rest', lockedHp: 1 } as never];
    const copies: LinkedActors = new Map();
    applyLinkedActors(copies, { type: 'linkedActors', full: true, removed: [], actors: [linked(ally, 'ally'), linked(bare('Gone'), 'gone')] });
    applyLinkedActors(copies, { type: 'linkedActors', full: false, removed: ['gone'], actors: [] });
    expect([...copies.keys()]).toEqual(['ally']);
    const snapshot = linkedActorSnapshot(copies.get('ally')!);
    expect(snapshot).toMatchObject({ id: 'ally', name: 'Ally', level: 3, tier: 2, lockedHp: 1,
      tracks: { hp: { marked: 3, max: 6 }, permanentHp: { marked: 1, max: 6 }, hope: { current: 4, max: 6 } }, effects: [{ id: 'e1', key: 'Shield' }] });
    const options = hostSheetOptions('self', () => undefined,
      () => [{ id: 'ally', name: 'Ally', ownerId: 'p' }, { id: 'npc', name: 'Npc' }, { id: 'off', name: 'Off', ownerId: 'q', disabled: true }] as never,
      player => player === 'p', copies);
    // An active actor without a copy (an NPC token) is known by identity only, for selectTargets from anyActor.
    expect(Object.keys(options.partyActors!()).sort()).toEqual(['ally', 'npc']);
    expect(options.partyActors!().npc).toMatchObject({ id: 'npc', name: 'Npc', sheetless: true });
    expect(options.partyActors!().ally.sheetless).toBeUndefined();
    expect(options.partyActors!().ally).toMatchObject({ connected: true });
  });
});

describe('Target actions change the target\'s track', () => {
  // Test Ally Mend Card: a fixed amount with a Stress cost, a rolled amount with a Hope cost, and the caster as the target.
  const cases: Array<{ name: string; rule: string; allyHp?: number; answers: Answers; amount: number; cost: { stress?: number; hope?: number } }> = [
    { name: 'a fixed amount for a Stress', rule: 'action-hp', allyHp: 2, answers: { targets: ['ally'] }, amount: 1, cost: { stress: 1 } },
    { name: 'a rolled amount (1d4) for Hope', rule: 'action-roll', allyHp: 5, answers: { targets: ['ally'], faces: [3] }, amount: 3, cost: { hope: 3 } },
    { name: 'the acting character as the target', rule: 'action-hp', answers: { targets: ['self'] }, amount: 1, cost: { stress: 1 } },
  ];
  for (const item of cases) it(`clears HP: ${item.name}`, async () => {
    const c = caster(MEND);
    if (item.answers.targets?.[0] === 'self') c.hp.on = 2;
    const ally = bare('Ally');
    ally.hp.on = item.allyHp ?? 0;
    const { result, ctx, src, rule } = await run(c, { ally }, item.rule, item.answers);
    expect(result.status).toBe('completed');
    const target = item.answers.targets![0];
    const patient = target === 'self' ? c : ally;
    // The target's track cleared by the step's amount, the cost paid by the caster.
    const expected = hostClear(patient, 'hp', item.amount);
    expect(track(result, target, 'hp')).toBe(expected);
    if (target !== 'self') expect(track(result, 'self', 'hp')).toBe(c.hp.on);
    if (item.cost.stress) expect(track(result, 'self', 'stress')).toBe(c.stress.on + item.cost.stress);
    if (item.cost.hope) expect(track(result, 'self', 'hope')).toBe(c.hope.on - item.cost.hope);
    // A target's lines start with its name.
    if (target !== 'self' && result.status === 'completed')
      expect(actionReport(ctx, src, rule, result, { actor: c.name }).lines).toContain(sharedText('report.otherActor', { actor: 'Ally',
        line: sharedText('report.clear', { amount: patient.hp.on - expected, resource: sharedPlural('track.hp', patient.hp.on - expected) }) }));
  });

  it('offers only connected party members, and not the acting character when the step excludes it', async () => {
    const c = caster(MEND);
    const ally = bare('Ally'); ally.hp.on = 2;
    const offered: string[][] = [];
    const sources = sheetSources(c).sources;
    const copies: LinkedActors = new Map([['ally', linked(ally, 'ally')], ['away', linked(bare('Away'), 'away')]]);
    const options = hostSheetOptions('self', () => undefined,
      () => [{ id: 'ally', name: 'Ally', ownerId: 'p' }, { id: 'away', name: 'Away', ownerId: 'q' }] as never, player => player === 'p', copies);
    const ctx = { ...sheetContext(c, { sources, actors: options.partyActors!(), party: options.partyMembers!() }),
      interactions: { selectTargets: (request: { candidates: { id: string }[] }) => { offered.push(request.candidates.map(item => item.id)); return ['ally']; } } };
    const result = await runRule(ctx, SOURCE(c), 'trigger-damage', { roll: posted(['damage'], 7, 0, 0, 'damage') });
    expect(result.status).toBe('completed');
    // A disconnected player's character is not offered, nor (includeSelf false) the caster.
    expect(offered).toEqual([['ally']]);
    expect(track(result, 'ally', 'hp')).toBe(1);
    expect(track(result, 'self', 'hope')).toBe(c.hope.on - 2);
  });

  it('transfers the chosen Hope within the target\'s Hope room', async () => {
    const c = caster(SHARE);
    c.hope.on = 5;
    const ally = bare('Ally'); ally.hope.on = 3;
    let bounds: { min: number; max: number } | undefined;
    const sources = sheetSources(c).sources;
    const copies: LinkedActors = new Map([['ally', linked(ally, 'ally')]]);
    const options = hostSheetOptions('self', () => undefined, () => [{ id: 'ally', name: 'Ally', ownerId: 'p' }] as never, () => true, copies);
    const ctx = { ...sheetContext(c, { sources, actors: options.partyActors!(), party: options.partyMembers!() }),
      interactions: { selectTargets: () => ['ally'], requestAmount: (request: { min: number; max: number }) => { bounds = request; return 2; } } };
    const result = await runRule(ctx, SOURCE(c), 'action-give');
    // No more than the ally's Hope room (6 - 3); the caster pays the Hope.
    expect(bounds).toMatchObject({ min: 1, max: 3 });
    expect(track(result, 'ally', 'hope')).toBe(5);
    expect(track(result, 'self', 'hope')).toBe(3);
  });

  it('distributes 1 to 2 Hope among other characters and refuses a share a character cannot receive', async () => {
    const c = caster(SHARE);
    c.hope.on = 4;
    const a = bare('A'); a.hope.on = 1;
    const b = bare('B'); b.hope.on = 6;
    const one = await run(c, { a, b }, 'action-spread', { targets: ['a'], amounts: [2] });
    expect(track(one.result, 'a', 'hope')).toBe(3);
    expect(track(one.result, 'self', 'hope')).toBe(3);
    const full = await run(c, { a, b }, 'action-spread', { targets: ['b'], amounts: [1] });
    expect(full.result).toMatchObject({ status: 'failed',
      diagnostics: [{ message: expect.stringContaining(unavailable(SHARE, 'action-spread', 'require')) }] });
    // Two recipients get one each: a 1-to-N total.
    const two = await run(c, { a, b: bare('B2') }, 'action-spread', { targets: ['a', 'b'], amounts: [1, 1] });
    expect([track(two.result, 'a', 'hope'), track(two.result, 'b', 'hope')]).toEqual([2, 5]);
  });
});

describe('Healing kinds', () => {
  it('heals the patient by the roll, marks it until its long rest and refuses it again', async () => {
    const c = caster(LOCK);
    const lock = (ruleOf(LOCK, 'trigger-hp').steps.find(step => step.type === 'forEach') as unknown as { steps: Array<{ type: string; effect?: { key: string } }> })
      .steps.find(step => step.type === 'applyEffect')!.effect!.key;
    for (const [total, hope, fear, cleared] of [[14, 9, 5, 2], [9, 3, 3, 2], [10, 7, 3, 1]] as const) {
      const ally = bare('Ally'); ally.hp.on = 4;
      const { result } = await run(c, { ally }, 'trigger-hp', { targets: ['ally'] }, { roll: posted(SPELLCAST(LOCK), total, hope, fear) });
      // 2 on a critical or a total of 13 or more, else 1; 1 Stress; the patient's lock effect.
      expect(track(result, 'ally', 'hp')).toBe(hostClear(ally, 'hp', cleared));
      expect(track(result, 'self', 'stress')).toBe(c.stress.on + 1);
      expect(result.status === 'completed' && result.state.actors.ally.effects.map(effect => effect.key)).toEqual([lock]);
    }
    const locked = bare('Ally'); locked.hp.on = 4;
    locked.effects = [{ id: 'lock', name: lock, kind: 'debuff', until: 'longRest' } as never];
    const again = await run(c, { ally: locked }, 'trigger-hp', { targets: ['ally'] }, { roll: posted(SPELLCAST(LOCK), 15, 9, 4) });
    expect(again.result).toMatchObject({ status: 'failed', diagnostics: [{ message: expect.stringContaining(unavailable(LOCK, 'trigger-hp', 'require')) }] });
  });

  it('heals the caster by a choice, or after a roll with Hope a chosen character', async () => {
    const c = caster(BREATH);
    c.hp.on = 2; c.stress.on = 4;
    const ally = bare('Ally'); ally.stress.on = 5;
    const self = await run(c, { ally }, 'action-use', { choice: ['stress'] });
    expect(track(self.result, 'self', 'stress')).toBe(1);
    const hopeful = await run(c, { ally }, 'trigger-use', { choice: ['stress'], targets: ['ally'] }, { roll: posted(['action', 'attack'], 15, 8, 3) });
    expect(track(hopeful.result, 'ally', 'stress')).toBe(2);
    // With Fear it heals only the caster.
    const fearful = await run(c, { ally }, 'trigger-use', { choice: ['hp'], targets: ['ally'] }, { roll: posted(['action', 'attack'], 15, 3, 8) });
    expect([track(fearful.result, 'self', 'hp'), track(fearful.result, 'ally', 'stress')]).toEqual([1, 5]);
  });

  it('heals the chosen wounded allies by their amounts and marks a Stress per HP', async () => {
    const c = caster(BEAM);
    c.stress.on = 3;
    const a = bare('A'); a.hp.on = 3;
    const b = bare('B'); b.hp.on = 2; b.permanentHp = 1;
    const { result } = await run(c, { a, b }, 'trigger-heal', { targets: ['a', 'b'], amounts: [2, 1] }, { roll: posted(SPELLCAST(BEAM), 17, 9, 8) });
    expect([track(result, 'a', 'hp'), track(result, 'b', 'hp'), track(result, 'self', 'stress')]).toEqual([1, 1, 6]);
  });
});

describe('Shared uses and configured report texts', () => {
  /** Runs `rule` and keeps the run's saved source state on the sheet, as the committed batch does. */
  async function used(c: CharacterSheet, rule: string, answers: Answers) {
    const ally = bare('Ally'); ally.hp.on = 3; ally.stress.on = 3;
    const outcome = await run(c, { ally }, rule, answers);
    c.automationState ??= { version: 1, sources: {} };
    if (outcome.result.status === 'completed')
      for (const [key, state] of Object.entries(outcome.result.state.sources))
        if (state.counters) c.automationState!.sources[key] = { ...c.automationState!.sources[key], source: structuredClone(state.source),
          counters: structuredClone(state.counters) };
    return outcome.result;
  }

  it('two rules share one use, a third rule without the counter is not limited', async () => {
    const c = caster(MEND);
    c.hp.on = 3;
    expect((await used(c, 'action-hp', { targets: ['self'] })).status).toBe('completed');
    expect(await used(c, 'action-stress', { targets: ['ally'] })).toMatchObject({ status: 'failed', diagnostics: [{ code: 'exhausted' }] });
    const free = await used(c, 'action-roll', { targets: ['ally'] });
    expect(free.status).toBe('completed');
    // Each run here starts from the sheet's 4 Hope (only the counters are carried): the free action pays its 3 Hope.
    expect(track(free, 'self', 'hope')).toBe(1);
  });

  /** Test Hope Share Card's gift, with its plain texts (`action-give`) or configured report texts (`action-give-told`). */
  async function gift(rule: 'action-give' | 'action-give-told') {
    const c = caster(SHARE, 'Giver');
    const ally = bare('Ally'); ally.hope.on = 1;
    const { ctx, src, rule: found, result } = await run(c, { ally }, rule, { targets: ['ally'], amounts: [3] });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    return actionReport(ctx, src, found, result, { actor: 'Giver' });
  }

  /** The leading cost line of a 3 Hope payment. */
  const spentHope = () => sharedText('report.spent', { cost: sharedText('cost.part', { amount: 3, resource: sharedPlural('track.hope', 3) }) });

  it('keeps the default lines without configured texts', async () => {
    expect(await gift('action-give')).toEqual({ title: ruleOf(SHARE, 'action-give').texts!.reportTitle, lines: [spentHope(),
      sharedText('report.otherActor', { actor: 'Ally', line: sharedText('report.gain', { amount: 3, resource: sharedPlural('track.hope', 3) }) })] });
  });

  it('replaces the title and lines with configured texts', async () => {
    const report = await gift('action-give-told');
    // The configured title `{actor} shares test warmth` and line `{actor} gave {label}`, filled in.
    expect(report.title).toBe('Giver shares test warmth');
    // The report keeps its leading cost line before the configured lines.
    expect(report.lines.slice(0, 2)).toEqual([spentHope(), `Giver gave ${ruleOf(SHARE, 'action-give-told').label}`]);
    // The escaped braces are kept as literal braces.
    expect(report.lines.at(-1)).toBe('{kept}');
    expect(report.lines.length).toBeGreaterThan(2);
  });

  it('turns an attack with Hope into Fear and gives the GM a Fear', async () => {
    const c = caster(FEAR_TURN);
    const { result } = await run(c, {}, 'trigger-dread', {}, { roll: posted(['action', 'attack'], 15, 9, 4) });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.operations.map(op => op.type)).toEqual(['rollOutcome', 'changeFear']);
    expect(result.operations.find(op => op.type === 'rollOutcome')).toMatchObject({ outcome: 'fear' });
    // Not on a roll with Fear.
    const fearful = await run(c, {}, 'trigger-dread', {}, { roll: posted(['action', 'attack'], 15, 4, 9) });
    expect(fearful.result.status).not.toBe('completed');
  });
});

// The batches the runtime builds (as the sheet sends them), with the start sheets and the results.
describe('Host-linked batches', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/host-linked-actor-batches.json', import.meta.url));
  const tracks = (c: CharacterSheet) => structuredClone({ name: c.name, level: c.level, hp: c.hp, stress: c.stress, hope: c.hope,
    armorTrack: c.armorTrack, permanentHp: c.permanentHp, effects: c.effects });

  async function scenario(name: string, c: CharacterSheet, allies: Record<string, CharacterSheet>, rule: string, answers: Answers,
    roll?: { tags: string[]; total: number; hope: number; fear: number }, source?: string) {
    const run_ = await run(c, allies, rule, answers, roll && { roll: posted(roll.tags, roll.total, roll.hope, roll.fear) }, source);
    if (run_.result.status !== 'completed') throw new Error(JSON.stringify(run_.result));
    const ids = Object.fromEntries(Object.keys(allies).map(id => [id, id.toUpperCase()]));
    // Without the roll reference: the host test applies the batch on its own (the posted roll is checked elsewhere).
    const request = buildBatch(run_.before, run_.result, { actor: 'self', actors: { self: 'ACTOR', ...ids }, source: run_.src, sources: run_.sources, rule });
    const state = run_.result.state;
    const pairs: Array<[string, ActorSnapshot | undefined]> = [['ACTOR', state.actors.self], ...Object.keys(allies).map((id): [string, ActorSnapshot | undefined] => [ids[id], state.actors[id]])];
    const after = Object.fromEntries(pairs
      .map(([id, actor]) => [id, actor && { hp: actor.tracks.hp.marked, stress: actor.tracks.stress.marked, hope: actor.tracks.hope.current,
        effects: actor.effects.map(effect => effect.key), ...id === 'ACTOR' && Object.keys(c.resources ?? {}).length && run_.result.status === 'completed'
          && { resources: Object.fromEntries(Object.keys(c.resources ?? {}).map(key => [key, run_.result.status === 'completed' ? run_.result.state.pools?.[key] ?? c.resources![key] : 0])) } }]));
    return { name, start: { ACTOR: { ...tracks(c), level: c.level, proficiency: c.proficiency, traits: c.traits, features: c.features, loadout: c.loadout, inventory: c.inventory, heritage: c.heritage,
      ...Object.keys(c.resources ?? {}).length && { resources: c.resources },
      ...c.automationState && { automationState: c.automationState } },
    ...Object.fromEntries(Object.entries(allies).map(([id, ally]) => [ids[id], tracks(ally)])) }, request, expected: after };
  }

  it('pins the batches of the runtime, matching the host results', async () => {
    const ally = () => { const a = bare('Ally'); a.hp.on = 3; a.stress.on = 3; a.hope.on = 2; return a; };
    const commands = card(COMMANDS).name;
    const scenarios = [
      await scenario('a target action heals an ally', caster(MEND), { ally: ally() }, 'action-hp', { targets: ['ally'] }),
      await scenario('a rolled heal clears 1d4 HP of an ally', caster(MEND), { ally: ally() }, 'action-roll', { targets: ['ally'], faces: [2] }),
      await scenario('a Hope gift gives two Hope', caster(SHARE), { ally: ally() }, 'action-give', { targets: ['ally'], amounts: [2] }),
      await scenario('spread Hope gives one Hope to each of two allies', caster(SHARE), { ally: ally(), other: ally() }, 'action-spread',
        { targets: ['ally', 'other'], amounts: [1, 1] }),
      await scenario('a healing spell heals and marks the patient', caster(LOCK), { ally: ally() }, 'trigger-hp', { targets: ['ally'] },
        { tags: SPELLCAST(LOCK), total: 14, hope: 9, fear: 5 }),
      await scenario('its trigger after an attack with Hope clears an ally\'s Stress', caster(BREATH), { ally: ally() }, 'trigger-use',
        { choice: ['stress'], targets: ['ally'] }, { tags: ['action', 'attack'], total: 15, hope: 8, fear: 3 }),
      await scenario('a beam heals two allies for a Stress each', caster(BEAM), { ally: ally(), other: ally() }, 'trigger-heal',
        { targets: ['ally', 'other'], amounts: [1, 1] }, { tags: SPELLCAST(BEAM), total: 17, hope: 9, fear: 8 }),
      await scenario('a hit spends one entity of the second circle', summoner({ 'test-circle-2': 2 }, [COMMANDS]), { ally: ally() }, 'trigger-hit', {},
        { tags: ['action', 'spellcast', 'attack', `card:${commands}`], total: 15, hope: 8, fear: 3 }, commands),
      await scenario('a strike spends one entity for its 1d10', summoner({ 'test-circle-2': 1 }, [COMMANDS]), { ally: ally() }, 'trigger-strike', {},
        { tags: ['action', 'attack'], total: 15, hope: 8, fear: 3 }, commands),
    ];
    if (process.env.UPDATE_HOST_LINKED_ACTORS_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});
