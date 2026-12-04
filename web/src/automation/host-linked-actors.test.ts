/// Host-linked actor data. The sheet stages another character from its host-linked copy (`linkedActors`, the host's
// `LinkedActors.snapshot`), so a target action, a Hope transfer or distribution and the Splendor healing kinds run as rules and
// commit one batch that changes the other character's live sheet. `hostClear` below restates the host's track clear. The batches
// are pinned in `k7-host-linked-batches.json`, which `AutomationBatchLinkedActorsTest` replays against the host (it names some of
// the pinned scenarios and effects). So the sources stay those the batches carry, frozen with the fixtures: the entries (names,
// texts, card data, features) in test-support/fixtures/automation/host-linked-actors-entries.json, and the automation the batches carry
// where it differs from those, in test-support/fixtures/automation/host-linked-actors.json (keyed `<category>:<entry id>[:<feature>]`).
// Nothing here reads the production catalogs.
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
import { runRule, type RuntimeSource } from './runtime';
import type { Automation } from './schema';
import type { ActorSnapshot } from './evaluate';
import { actionReport } from '../daggerheart/automation/surfaces';
import { sharedPlural, sharedText } from '../daggerheart/text-catalog';
import FIXTURES from '../test-support/fixtures/automation/host-linked-actors.json';
import ENTRIES from '../test-support/fixtures/automation/host-linked-actors-entries.json';

type Entry = { id: string; name: string; features?: Array<{ name: string; text?: string; automation?: Automation }>; automation?: Automation;
  domain?: string; level?: number; cardType?: string; recall?: number; text?: string };
const frozen = (file: string): Entry[] => structuredClone((ENTRIES as unknown as Record<string, Entry[]>)[file]);
const entry = (file: string, id: string): Entry => frozen(file).find(item => item.id === id)!;
/** The automation of an entry (or of its feature): the batches' frozen copy when there is one, else the frozen entry's. */
const automationOf = (file: string, id: string, feature?: string): Automation | undefined => {
  const frozen = (FIXTURES as Record<string, unknown>)[feature === undefined ? `${file}:${id}` : `${file}:${id}:${feature}`];
  if (frozen !== undefined) return structuredClone(frozen) as Automation;
  const e = entry(file, id);
  return feature === undefined ? e.automation : e.features!.find(item => item.name === feature)!.automation;
};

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

/** The caster with the entry's source. */
function caster(file: string, id: string, feature?: string): CharacterSheet {
  const c = bare('Caster');
  const e = entry(file, id);
  if (feature !== undefined) {
    const f = e.features!.find(item => item.name === feature)!;
    c.features.push({ name: f.name, text: f.text ?? '', source: e.name, automation: automationOf(file, id, feature) as never });
  } else if (file === 'domain-cards') {
    c.loadout.push({ name: e.name, domain: e.domain!, level: e.level!, type: e.cardType as 'Spell', recall: e.recall!, text: e.text ?? '',
      automation: automationOf(file, id) as never });
  } else {
    c.inventory.push({ name: e.name, type: file === 'consumables' ? 'consumable' : 'gear', qty: 2, capped: file === 'consumables',
      automation: automationOf(file, id) as never });
  }
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const SOURCE = (c: CharacterSheet, name?: string): RuntimeSource => {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(item => !item.inactive && (name === undefined ? item.automation.rules.some(rule => rule.trigger.type !== 'passive') : item.name === name))!;
};

/** A Summoner of the subclass with the class and subclass entries, holding `circles` Entities by circle. */
function summoner(subclass: 'necromancy' | 'theurgy', circles: Record<string, number>, stages = subclass === 'necromancy' ? ['foundation'] : ['foundation', 'specialization']): CharacterSheet {
  const c = bare('Caster');
  c.level = 8; c.className = 'Summoner'; c.subclass = subclass === 'necromancy' ? 'Necromancy' : 'Theurgy';
  for (const e of frozen('classes').filter(item => item.id === 'summoner' || stages.some(stage => item.id === `summoner-${subclass}-${stage}`)))
    for (const f of e.features ?? []) {
      const automation = f.automation && automationOf('classes', e.id, f.name);
      c.features.push({ name: f.name, text: f.text ?? '', source: e.name, ...automation && { automation: automation as never } });
    }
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
  const ctx = { ...sheetContext(c, { sources, actors: options.partyActors!(), party: options.partyMembers!() }), rollDie: () => faces.shift() ?? 1,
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

const SPELLCAST = (card: string) => ['action', 'spellcast', `card:${card}`];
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
  const cases: Array<{ name: string; file: string; id: string; feature?: string; rule: string; allyHp?: number; allyStress?: number;
    answers: Answers; track: 'hp' | 'stress'; amount: number; cost?: { stress?: number; hope?: number } }> = [
    { name: 'Lifespring (Tidekin)', file: 'ancestries', id: 'tidekin', feature: 'Lifespring', rule: 'action-use', allyHp: 2, answers: { targets: ['ally'] },
      track: 'hp', amount: 1, cost: { stress: 1 } },
    { name: 'Sparing Touch (HP)', file: 'classes', id: 'seraph-divine-wielder-foundation', feature: 'Sparing Touch', rule: 'action-hp', allyHp: 3,
      answers: { targets: ['ally'] }, track: 'hp', amount: 2 },
    { name: 'Sparing Touch (Stress)', file: 'classes', id: 'seraph-divine-wielder-foundation', feature: 'Sparing Touch', rule: 'action-stress', allyStress: 1,
      answers: { targets: ['ally'] }, track: 'stress', amount: 2 },
    { name: 'Regeneration (1d4)', file: 'classes', id: 'druid-warden-of-renewal-foundation', feature: 'Regeneration', rule: 'action-use', allyHp: 5,
      answers: { targets: ['ally'], faces: [3] }, track: 'hp', amount: 3, cost: { hope: 3 } },
    { name: 'Mending Touch', file: 'domain-cards', id: 'mending-touch', rule: 'action-stress', allyStress: 4, answers: { targets: ['ally'] },
      track: 'stress', amount: 1, cost: { hope: 2 } },
    { name: 'Pure Crystal', file: 'items', id: 'pure-crystal', rule: 'action-use', allyHp: 1, answers: { targets: ['ally'] }, track: 'hp', amount: 1 },
    { name: 'Nursewood Sap (1d4 Stress)', file: 'consumables', id: 'nursewood-sap', rule: 'action-stress', allyStress: 2,
      answers: { targets: ['ally'], faces: [4] }, track: 'stress', amount: 4 },
    { name: 'Lifespring on oneself', file: 'ancestries', id: 'tidekin', feature: 'Lifespring', rule: 'action-use', answers: { targets: ['self'] },
      track: 'hp', amount: 1, cost: { stress: 1 } },
  ];
  for (const item of cases) it(item.name, async () => {
    const c = caster(item.file, item.id, item.feature);
    if (item.answers.targets?.[0] === 'self') c.hp.on = 2;
    const ally = bare('Ally');
    ally.hp.on = item.allyHp ?? 0; ally.stress.on = item.allyStress ?? 0;
    const { result, ctx, src, rule } = await run(c, { ally }, item.rule, item.answers);
    expect(result.status).toBe('completed');
    const target = item.answers.targets![0];
    const patient = target === 'self' ? c : ally;
    // The target's track cleared by the step's amount, the cost paid by the caster.
    const expected = hostClear(patient, item.track, item.amount);
    expect(track(result, target, item.track)).toBe(expected);
    if (target !== 'self') expect(result.status === 'completed' && result.state.actors.self.tracks.hp.marked).toBe(c.hp.on);
    if (item.cost?.stress) expect(track(result, 'self', 'stress')).toBe(c.stress.on + item.cost.stress + (target === 'self' && item.track === 'stress' ? 0 : 0));
    if (item.cost?.hope) expect(track(result, 'self', 'hope')).toBe(c.hope.on - item.cost.hope);
    // A target's lines start with its name.
    if (target !== 'self' && result.status === 'completed')
      expect(actionReport(ctx, src, rule, result, { actor: c.name }).lines).toContain(sharedText('report.otherActor', { actor: 'Ally',
        line: sharedText('report.clear', { amount: patient[item.track].on - expected, resource: sharedPlural(`track.${item.track}`, patient[item.track].on - expected) }) }));
  });

  it('offers only connected party members, and the acting character unless excluded (Healing Strike)', async () => {
    const c = caster('domain-cards', 'healing-strike');
    const ally = bare('Ally'); ally.hp.on = 2;
    const offered: string[][] = [];
    const sources = sheetSources(c).sources;
    const copies: LinkedActors = new Map([['ally', linked(ally, 'ally')], ['away', linked(bare('Away'), 'away')]]);
    const options = hostSheetOptions('self', () => undefined,
      () => [{ id: 'ally', name: 'Ally', ownerId: 'p' }, { id: 'away', name: 'Away', ownerId: 'q' }] as never, player => player === 'p', copies);
    const ctx = { ...sheetContext(c, { sources, actors: options.partyActors!(), party: options.partyMembers!() }),
      interactions: { selectTargets: (request: { candidates: { id: string }[] }) => { offered.push(request.candidates.map(item => item.id)); return ['ally']; } } };
    const src = SOURCE(c);
    const result = await runRule(ctx, src, 'trigger-use', { roll: posted(['damage'], 7, 0, 0, 'damage') });
    expect(result.status).toBe('completed');
    // A disconnected player's character is not offered, nor (with excludeSourceActor) the caster.
    expect(offered).toEqual([['ally']]);
    expect(track(result, 'ally', 'hp')).toBe(1);
    expect(track(result, 'self', 'hope')).toBe(c.hope.on - 2);
  });

  it('Close-Knit transfers the chosen Hope within the target\'s Hope room', async () => {
    const c = caster('communities', 'hearthborne', 'Close-Knit');
    c.hope.on = 5;
    const ally = bare('Ally'); ally.hope.on = 3;
    let bounds: { min: number; max: number } | undefined;
    const sources = sheetSources(c).sources;
    const copies: LinkedActors = new Map([['ally', linked(ally, 'ally')]]);
    const options = hostSheetOptions('self', () => undefined, () => [{ id: 'ally', name: 'Ally', ownerId: 'p' }] as never, () => true, copies);
    const ctx = { ...sheetContext(c, { sources, actors: options.partyActors!(), party: options.partyMembers!() }),
      interactions: { selectTargets: () => ['ally'], requestAmount: (request: { min: number; max: number }) => { bounds = request; return 2; } } };
    const result = await runRule(ctx, SOURCE(c), 'action-use');
    // No more than the ally's Hope room (6 - 3); the caster pays the Hope.
    expect(bounds).toMatchObject({ min: 1, max: 3 });
    expect(track(result, 'ally', 'hope')).toBe(5);
    expect(track(result, 'self', 'hope')).toBe(3);
  });

  it('Aid of the Spirits distributes 1 to 2 Hope among other characters', async () => {
    const c = caster('classes', 'summoner', 'Aid of the Spirits');
    c.stress.on = 2; c.hope.on = 4;
    const a = bare('A'); a.hope.on = 1;
    const b = bare('B'); b.hope.on = 6;
    const one = await run(c, { a, b }, 'action-use', { targets: ['a'], amounts: [2] });
    expect(track(one.result, 'a', 'hope')).toBe(3);
    expect(track(one.result, 'self', 'hope')).toBe(1);
    expect(track(one.result, 'self', 'stress')).toBe(1);
    // A share a character cannot receive is refused ("X cannot receive that much Hope.").
    const full = await run(c, { a, b }, 'action-use', { targets: ['b'], amounts: [1] });
    expect(full.result).toMatchObject({ status: 'failed', diagnostics: [{ message: expect.stringContaining('cannot receive that much Hope') }] });
    // Two recipients get one each: a 1-to-N total.
    const two = await run(c, { a, b: bare('B2') }, 'action-use', { targets: ['a', 'b'], amounts: [1, 1] });
    expect([track(two.result, 'a', 'hope'), track(two.result, 'b', 'hope')]).toEqual([2, 5]);
  });
});

describe('Splendor healing kinds', () => {
  it('Healing Hands heals the patient by the roll, marks it until its long rest and refuses it again', async () => {
    const c = caster('domain-cards', 'healing-hands');
    for (const [total, hope, fear, cleared] of [[14, 9, 5, 2], [9, 3, 3, 2], [10, 7, 3, 1]] as const) {
      const ally = bare('Ally'); ally.hp.on = 4;
      const rule = total >= 13 || hope === fear ? 'trigger-hp' : 'trigger-failed-hp';
      const { result } = await run(c, { ally }, rule, { targets: ['ally'] }, { roll: posted(SPELLCAST('Healing Hands'), total, hope, fear) });
      // 2 on a critical or a total of 13 or more, else 1; 1 Stress; the patient's lock effect.
      expect(track(result, 'ally', 'hp')).toBe(hostClear(ally, 'hp', cleared));
      expect(track(result, 'self', 'stress')).toBe(c.stress.on + 1);
      expect(result.status === 'completed' && result.state.actors.ally.effects.map(effect => effect.key)).toEqual(['Healing Hands recovery']);
    }
    const locked = bare('Ally'); locked.hp.on = 4;
    locked.effects = [{ id: 'lock', name: 'Healing Hands recovery', kind: 'debuff', until: 'longRest' } as never];
    const again = await run(c, { ally: locked }, 'trigger-hp', { targets: ['ally'] }, { roll: posted(SPELLCAST('Healing Hands'), 15, 9, 4) });
    expect(again.result).toMatchObject({ status: 'failed', diagnostics: [{ message: expect.stringContaining('cannot heal this target again until their long rest') }] });
  });

  it('Second Wind heals the caster, or after a roll with Hope a chosen character (1 HP or 3 Stress)', async () => {
    const c = caster('domain-cards', 'second-wind');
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

  it('Salvation Beam heals the chosen wounded allies and marks a Stress per HP', async () => {
    const c = caster('domain-cards', 'salvation-beam');
    c.stress.on = 3;
    const a = bare('A'); a.hp.on = 3;
    const b = bare('B'); b.hp.on = 2; b.permanentHp = 1;
    const { result } = await run(c, { a, b }, 'trigger-heal', { targets: ['a', 'b'], amounts: [2, 1] },
      { roll: posted(SPELLCAST('Salvation Beam'), 17, 9, 8) });
    expect([track(result, 'a', 'hp'), track(result, 'b', 'hp'), track(result, 'self', 'stress')]).toEqual([1, 1, 6]);
  });
});

// Shared uses and configured report texts.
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

  it('Sparing Touch\'s two actions share one use per long rest', async () => {
    const c = caster('classes', 'seraph-divine-wielder-foundation', 'Sparing Touch');
    c.hp.on = 3;
    expect((await used(c, 'action-hp', { targets: ['self'] })).status).toBe('completed');
    expect(await used(c, 'action-stress', { targets: ['ally'] })).toMatchObject({ status: 'failed', diagnostics: [{ code: 'exhausted' }] });
  });

  it('Mending Touch shares the upgrade\'s use but not the base healing', async () => {
    const c = caster('domain-cards', 'mending-touch');
    c.hope.on = 6;
    expect((await used(c, 'action-greater-hp', { targets: ['ally'] })).status).toBe('completed');
    expect(await used(c, 'action-greater-stress', { targets: ['ally'] })).toMatchObject({ status: 'failed', diagnostics: [{ code: 'exhausted' }] });
    const base = await used(c, 'action-stress', { targets: ['ally'] });
    expect(base.status).toBe('completed');
    // Each run here starts from the sheet's 6 Hope (only the counters are carried): the base action pays its 2 Hope.
    expect(track(base, 'self', 'hope')).toBe(4);
  });

  /** Close-Knit, with or without configured report texts (title `{actor} shares warmth`, lines `{actor} gave {label}`, `{effects}`, `{{kept}}`). */
  async function closeKnit(configured = false) {
    const c = bare('Giver');
    const f = entry('communities', 'hearthborne').features!.find(item => item.name === 'Close-Knit')!;
    const automation = configured ? structuredClone(FIXTURES['communities:hearthborne:Close-Knit (configured texts)']) : automationOf('communities', 'hearthborne', 'Close-Knit');
    c.heritage.push({ name: f.name, text: f.text ?? '', source: 'Hearthborne', automation: automation as never });
    expect(syncAutomationState(c)).toBeUndefined();
    c.hope.on = 4;
    const ally = bare('Ally'); ally.hope.on = 1;
    const { ctx, src, rule, result } = await run(c, { ally }, 'action-use', { targets: ['ally'], amounts: [3] });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    return actionReport(ctx, src, rule, result, { actor: 'Giver', origin: 'Hearthborne' });
  }

  /** The leading cost line of a 3 Hope payment. */
  const spentHope = () => sharedText('report.spent', { cost: sharedText('cost.part', { amount: 3, resource: sharedPlural('track.hope', 3) }) });

  it('keeps the default title and lines without configured texts', async () => {
    expect(await closeKnit()).toEqual({ title: 'Hearthborne - Close-Knit', lines: [spentHope(),
      sharedText('report.otherActor', { actor: 'Ally', line: sharedText('report.gain', { amount: 3, resource: sharedPlural('track.hope', 3) }) })] });
  });

  it('replaces the title and lines with configured texts', async () => {
    const report = await closeKnit(true);
    expect(report.title).toBe('Giver shares warmth');
    // The report keeps its leading cost line before the configured lines.
    expect(report.lines.slice(0, 2)).toEqual([spentHope(), 'Giver gave Close-Knit']);
    // The escaped braces are kept as literal braces.
    expect(report.lines.at(-1)).toBe('{kept}');
    expect(report.lines.length).toBeGreaterThan(2);
  });

  it('Deathly Warrior turns an attack with Hope into Fear, gives Fear and adds the Death Knight 2d12', async () => {
    const c = summoner('necromancy', { 'summoner-circle-4': 1 }, ['foundation', 'specialization', 'mastery']);
    const { result } = await run(c, {}, 'trigger-charge', {}, { roll: posted(['action', 'attack'], 15, 9, 4) }, 'Deathly Warrior');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.operations.map(op => op.type)).toEqual(expect.arrayContaining(['rollOutcome', 'changeFear', 'applyEffect']));
    expect(result.operations.find(op => op.type === 'rollOutcome')).toMatchObject({ outcome: 'fear' });
    expect(result.state.actors.self.effects.map(effect => effect.key)).toContain('Deathly Warrior damage');
    // It requires a Death Knight (the Fourth Circle).
    const none = await run(summoner('necromancy', { 'summoner-circle-4': 0 }, ['foundation', 'specialization', 'mastery']), {}, 'trigger-charge', {},
      { roll: posted(['action', 'attack'], 15, 9, 4) }, 'Deathly Warrior');
    expect(none.result.status).not.toBe('completed');
  });
});

// The batches the runtime builds (as the sheet sends them), replayed by `AutomationBatchK7Test` against the host on the start sheets.
describe('Host-linked batches for the host (read by AutomationBatchK7Test)', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/k7-host-linked-batches.json', import.meta.url));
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
    const wounded = (c: CharacterSheet) => { c.hp.on = 3; c.stress.on = 4; return c; };
    const ally = () => { const a = bare('Ally'); a.hp.on = 3; a.stress.on = 3; a.hope.on = 2; return a; };
    const closeKnit = caster('communities', 'hearthborne', 'Close-Knit');
    const aid = caster('classes', 'summoner', 'Aid of the Spirits');
    aid.stress.on = 2;
    const hands = caster('domain-cards', 'healing-hands');
    const scenarios = [
      await scenario('Lifespring heals an ally', caster('ancestries', 'tidekin', 'Lifespring'), { ally: ally() }, 'action-use', { targets: ['ally'] }),
      await scenario('Close-Knit gives two Hope', closeKnit, { ally: ally() }, 'action-use', { targets: ['ally'], amounts: [2] }),
      await scenario('Aid of the Spirits gives one Hope to each of two allies', aid, { ally: ally(), other: ally() }, 'action-use',
        { targets: ['ally', 'other'], amounts: [1, 1] }),
      await scenario('Healing Hands heals and marks the patient', hands, { ally: ally() }, 'trigger-hp', { targets: ['ally'] },
        { tags: SPELLCAST('Healing Hands'), total: 14, hope: 9, fear: 5 }),
      // More host-linked entries.
      await scenario('Sparing Touch clears two of the caster\'s own HP', wounded(caster('classes', 'seraph-divine-wielder-foundation', 'Sparing Touch')),
        { ally: ally() }, 'action-hp', { targets: ['self'] }),
      await scenario('Mending Touch clears one Stress of an ally', caster('domain-cards', 'mending-touch'), { ally: ally() }, 'action-stress', { targets: ['ally'] }),
      await scenario('Regeneration clears 1d4 HP of an ally', caster('classes', 'druid-warden-of-renewal-foundation', 'Regeneration'), { ally: ally() },
        'action-use', { targets: ['ally'], faces: [2] }),
      await scenario('Second Wind clears the caster\'s Stress', wounded(caster('domain-cards', 'second-wind')), { ally: ally() }, 'action-use', { choice: ['stress'] }),
      await scenario('Second Wind after an attack with Hope clears an ally\'s Stress', caster('domain-cards', 'second-wind'), { ally: ally() }, 'trigger-use',
        { choice: ['stress'], targets: ['ally'] }, { tags: ['action', 'attack'], total: 15, hope: 8, fear: 3 }),
      await scenario('Salvation Beam heals two allies for a Stress each', caster('domain-cards', 'salvation-beam'), { ally: ally(), other: ally() }, 'trigger-heal',
        { targets: ['ally', 'other'], amounts: [1, 1] }, { tags: SPELLCAST('Salvation Beam'), total: 17, hope: 9, fear: 8 }),
      await scenario('Hunger of the Grave spends one Shambling Corpse on a hit', summoner('necromancy', { 'summoner-circle-2': 2 }), { ally: ally() },
        'trigger-hit', {}, { tags: ['action', 'spellcast', 'attack', 'feat:Hunger of the Grave'], total: 15, hope: 8, fear: 3 }, 'Hunger of the Grave'),
      await scenario('Hopeful Strike spends one Angel for its 1d10', summoner('theurgy', { 'summoner-circle-2': 1 }), { ally: ally() }, 'trigger-strike', {},
        { tags: ['action', 'attack'], total: 15, hope: 8, fear: 3 }, 'Hopeful Strike'),
      await scenario('Heavenly Aid flies with an Archangel', summoner('theurgy', { 'summoner-circle-3': 1 }), { ally: ally() }, 'action-fly', {}, undefined, 'Heavenly Aid'),
    ];
    if (process.env.UPDATE_HOST_LINKED_ACTORS_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});
