// Host-linked workflows on primitives, no handler, on test catalog entries: a card vaulted for good after a rolled d6
// (`moveCard {permanent}`), an ally-roll reroll (`audience: "otherPlayer"`), `selectTargets {all: true}` over the connected party or
// all actors, `selectTargets from: "anyActor"` (NPC tokens known by identity only) and stacking `replaceSourceEverywhere`.
// `hostTargets` and the other restated expectations below describe the host and chat card behaviour. The batches are pinned in
// `host-linked-workflow-batches.json` (rewritten with UPDATE_HOST_LINKED_WORKFLOWS_FIXTURE=1); the host applies batches of the same shapes,
// built from the same test entries, in `AutomationBatchPartyTargetsTest`.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { applyLinkedActors, hostSheetOptions, type LinkedActors } from '../daggerheart/online-sheet-options';
import { postedRoll } from '../daggerheart/sheet/posted-roll';
import type { LinkedActor, RollMessage } from '../protocol';
import { buildBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { actorRecord, sheetlessActor, type ActorSnapshot } from './evaluate';
import { rollEventContext, rollEventData } from './roll-event';
import { runRule, type RuntimeSource, dieByDie } from './runtime';
import type { Automation } from './schema';
import { actionReport, rollTriggerViews } from '../daggerheart/automation/surfaces';
import { sharedText } from '../daggerheart/text-catalog';
import { testEntry } from '../test-support/test-catalogs';

type Feature = { name: string; text?: string; automation?: Automation };
type Entry = { id: string; name: string; features?: Feature[]; automation?: Automation; domain?: string; level?: number; cardType?: string;
  recall?: number; text?: string };
/** A test entry's source: a domain card, or a feature of an ancestry or class. */
type Source = { category: 'domain-cards'; id: string } | { category: 'ancestries' | 'classes'; id: string; feature: string };
const entry = (source: Source): Entry => structuredClone(testEntry<Entry>(source.category, source.id));
const automationOf = (source: Source): Automation => {
  const e = entry(source);
  return 'feature' in source ? e.features!.find(item => item.name === source.feature)!.automation! : e.automation!;
};

/** The card vaulted for good after its own Spellcast roll (a d6 of 5 or lower). */
const VAULTING: Source = { category: 'domain-cards', id: 'test-vaulting-card' };
/** The reroll of another player's action roll (`audience: "otherPlayer"`). */
const REROLL: Source = { category: 'domain-cards', id: 'test-other-player-reroll-card' };
/** One Hope for every connected party member (`selectTargets {all, from: connectedParty}`). */
const LUCK: Source = { category: 'ancestries', id: 'test-party-luck-ancestry', feature: 'Test Party Luck' };
/** A die for every character with a sheet (`selectTargets {all, from: allActors}`), by the caster's level and upgrade feature. */
const RALLY: Source = { category: 'classes', id: 'test-session-class', feature: 'Test Rally' };
const RALLY_UPGRADE = 'Test Epic Verse';
/** An exclusive effect of the caster (`replaceSourceEverywhere`) on a picked party member. */
const STORM: Source = { category: 'ancestries', id: 'test-party-ancestry', feature: 'Test Storm Eye' };
/** An effect on any active actor, an NPC token included (`from: anyActor`). */
const ANY_ACTOR: Source = { category: 'domain-cards', id: 'test-any-actor-effect-card' };
/** A unique effect: it removes any caster's copy on the target first. */
const AURA: Source = { category: 'domain-cards', id: 'test-party-armor-aura-card' };

/** The key of the effect the first `applyEffect` step of a source applies. */
function effectKey(source: Source): string {
  let found: string | undefined;
  const walk = (value: unknown): void => {
    if (found !== undefined || !value || typeof value !== 'object') return;
    const record = value as Record<string, unknown>;
    if (record.type === 'applyEffect') { found = (record.effect as { key: string }).key; return; }
    Object.values(record).forEach(walk);
  };
  walk(automationOf(source).rules);
  return found!;
}
const VAULTING_NAME = entry(VAULTING).name;
const RALLY_EFFECT = effectKey(RALLY);
const STORM_EFFECT = effectKey(STORM);
const ANY_ACTOR_EFFECT = effectKey(ANY_ACTOR);
const AURA_EFFECT = effectKey(AURA);

/** The host's copy of a party member (`LinkedActors.snapshot`), as the sheet receives it. */
function linked(c: CharacterSheet, id: string): LinkedActor {
  return { id, name: c.name, level: c.level, hp: { ...c.hp }, stress: { ...c.stress }, hope: { on: c.hope.on, slots: c.hope.slots },
    armorTrack: { ...c.armorTrack }, permanentHp: c.permanentHp ?? 0, lockedHp: 0,
    effects: c.effects.map(effect => ({ id: effect.id, key: (effect as { key?: string }).key || effect.name,
      ...effect.sourceKey !== undefined && { source: effect.sourceKey } })) };
}

function bare(name: string, level = 3): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.activeWeapons = [];
  c.resources = {}; c.name = name; c.level = level;
  c.hp.on = 0; c.hp.slots = 6; c.stress.on = 0; c.stress.slots = 6; c.hope.on = 2; c.hope.slots = 6; c.armorTrack.on = 0; c.armorTrack.slots = 3;
  c.scars = 0; c.permanentHp = 0;
  return c;
}

/** The caster with the source: a domain card in its loadout, or a feature. */
function caster(source: Source, level = 3): CharacterSheet {
  const c = bare('Caster', level);
  const e = entry(source);
  if ('feature' in source) {
    const f = e.features!.find(item => item.name === source.feature)!;
    c.features.push({ name: f.name, text: f.text ?? '', source: e.name, automation: f.automation as never });
  } else {
    c.loadout.push({ name: e.name, domain: e.domain!, level: e.level!, type: e.cardType as 'Spell', recall: e.recall!, text: e.text ?? '',
      automation: e.automation as never } as never);
  }
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const SOURCE = (c: CharacterSheet, rule?: string): RuntimeSource => {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(item => (rule !== undefined || !item.inactive)
    && item.automation.rules.some(found => rule === undefined ? found.trigger.type !== 'passive' : found.id === rule))!;
};

/** Another campaign actor: a character with a saved sheet (`sheet`), or an NPC token (no owner, no sheet). */
interface Other { name: string; sheet?: CharacterSheet; owner?: string; connected?: boolean }
interface Answers { targets?: string[]; faces?: number[]; offered?: string[][] }

async function run(c: CharacterSheet, others: Record<string, Other>, rule: string, answers: Answers = {}, event?: Record<string, unknown>) {
  const faces = [...answers.faces ?? []];
  const copies: LinkedActors = new Map();
  applyLinkedActors(copies, { type: 'linkedActors', full: true, removed: [],
    actors: Object.entries(others).flatMap(([id, other]) => other.sheet ? [linked(other.sheet, id)] : []) });
  // The campaign's actors and snapshots as the Online Play sheet builds them (hostSheetOptions).
  const actors = Object.entries(others).map(([id, other]) => ({ id, name: other.name, ownerId: other.owner ?? '' }));
  const online = new Set(Object.values(others).filter(other => other.connected).map(other => other.owner));
  const options = hostSheetOptions('self', () => undefined, () => actors as never, player => online.has(player), copies);
  const sources = sheetSources(c).sources;
  let ids = 0;
  const ctx = { ...sheetContext(c, { sources, actors: options.partyActors!(), party: options.partyMembers!() }), rollDice: dieByDie(() => faces.shift() ?? 1),
    createId: () => `k8-effect-${ids++}`,
    interactions: {
      selectTargets: (request: { candidates: { id: string }[] }) => {
        answers.offered?.push(request.candidates.map(item => item.id));
        return (answers.targets ?? []).filter(id => request.candidates.some(item => item.id === id));
      },
    } };
  const src = SOURCE(c, rule);
  const before = structuredClone(ctx.state);
  const result = await runRule(ctx, src, rule, event);
  return { ctx, src, before, result, sources, rule: src.automation.rules.find(item => item.id === rule)! };
}

const completed = (result: Awaited<ReturnType<typeof run>>['result']) => {
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  return result;
};
const hope = (result: Awaited<ReturnType<typeof run>>['result'], actor: string) => completed(result).state.actors[actor].tracks.hope.current;
const effectKeys = (result: Awaited<ReturnType<typeof run>>['result'], actor: string) => completed(result).state.actors[actor].effects.map(effect => effect.key);
const SPELLCAST = (card: string) => ['action', 'spellcast', `card:${card}`];
const posted = (tags: string[], total: number, hopeDie: number, fearDie: number) =>
  rollEventData(rollEventContext({ kind: 'action', tags }), { total, duality: { hope: hopeDie, fear: fearDie } });

/** The host's targets for `party` (connected players' characters) and `allActors` (characters with a saved sheet). */
function hostTargets(others: Record<string, Other>, mode: 'party' | 'allActors'): string[] {
  return ['self', ...Object.entries(others).filter(([, other]) => mode === 'party' ? !!other.owner && other.connected : !!other.owner && !!other.sheet)
    .map(([id]) => id)];
}

describe('a card vaulted for good after its roll', () => {
  /** The entry's report lines: the die, then (on 6) the line that the card stays. */
  const steps = automationOf(VAULTING).rules.find(item => item.id === 'trigger-resurrect')!.steps as unknown as
    Array<{ type: string; text?: string; else?: Array<{ text: string }> }>;
  const dieLine = (die: number) => steps.find(step => step.type === 'report')!.text!.replace('{die}', String(die));
  const keptLine = steps.find(step => step.type === 'branch')!.else![0].text;

  it.each([1, 3, 5, 6])('rolls a d6 of %i and vaults the card permanently on 5 or lower', async die => {
    const c = caster(VAULTING);
    const { result, ctx, src, rule } = await run(c, {}, 'trigger-resurrect', { faces: [die] }, { roll: posted(SPELLCAST(VAULTING_NAME), 22, 9, 5) });
    const moves = completed(result).operations.filter(op => op.type === 'moveCard');
    const vaulted = die <= 5;
    expect(moves.length > 0).toBe(vaulted);
    if (vaulted) expect(moves[0]).toMatchObject({ operation: 'vault', permanent: true });
    const lines = actionReport(ctx, src, rule, completed(result), { actor: c.name }).lines;
    expect(lines[0]).toBe(dieLine(die));
    // The move's own line reports the permanent vault.
    expect(lines.at(-1)).toBe(vaulted ? sharedText('report.card.vaultPermanent', { card: VAULTING_NAME }) : keptLine);
  });

  it('is offered only after the card\'s own Spellcast roll that meets difficulty 20 and is no reaction', async () => {
    const c = caster(VAULTING);
    const sources = sheetSources(c).sources;
    const offered = async (tags: string[], total: number, hopeDie = 9, fearDie = 5) => (await rollTriggerViews(sheetContext(c, { sources }),
      sources, posted(tags, total, hopeDie, fearDie), { actor: 'self' }, () => ({ actor: c.name }))).some(view => view.source.name === VAULTING_NAME);
    expect(await offered(SPELLCAST(VAULTING_NAME), 20)).toBe(true);
    expect(await offered(SPELLCAST(VAULTING_NAME), 14, 7, 7)).toBe(true);
    expect(await offered(SPELLCAST(VAULTING_NAME), 19)).toBe(false);
    expect(await offered([...SPELLCAST(VAULTING_NAME), 'reaction'], 22)).toBe(false);
    expect(await offered(['action', `card:${VAULTING_NAME}`], 22)).toBe(false);
  });
});

describe('a reroll of another player\'s roll (audience otherPlayer)', () => {
  const name = entry(REROLL).name;
  const message = (actorId: string, fromId: string): RollMessage => ({ id: 21, ts: 1000, kind: 'duality', label: 'Agility action',
    expression: '2d12+2', rolls: [3, 9], total: 14, source: 'action', actorId, fromId, from: 'Someone',
    breakdown: [{ label: 'Hope', expression: '1d12', rolls: [3], total: 3 }, { label: 'Fear', expression: '1d12', rolls: [9], total: 9 },
      { label: 'Modifier', expression: '+2', rolls: [], total: 2 }] }) as unknown as RollMessage;
  /** An ally rule: not on the character's own roll, not on a roll its own player posted. */
  const expectedOffered = (rolledActor: string, fromId: string) => rolledActor !== 'self' && fromId !== 'player-a';

  it.each([
    ['another player\'s character', 'ally', 'player-b'],
    ['a character of the same player', 'twin', 'player-a'],
    ['the character itself', 'self', 'player-a'],
  ])('on a roll of %s is offered as expected', async (_name, rolledActor, fromId) => {
    const c = caster(REROLL);
    const sources = sheetSources(c).sources;
    const roll = postedRoll(c, message(rolledActor, fromId), undefined, 'self', 'player-a')!;
    const views = await rollTriggerViews(sheetContext(c, { sources }), sources, roll.roll, roll.meta, () => ({ actor: c.name }));
    expect(views.some(view => view.source.name === name)).toBe(expectedOffered(rolledActor, fromId));
  });

  it('rerolls both Duality dice on the host and spends its use per rest', async () => {
    const c = caster(REROLL);
    const roll = postedRoll(c, message('ally', 'player-b'), undefined, 'self', 'player-a')!;
    const { result } = await run(c, {}, 'trigger-use', {}, { roll: roll.roll });
    expect(completed(result).operations).toEqual(expect.arrayContaining([
      expect.objectContaining({ type: 'dualityDice', operation: 'reroll', die: 'duality' })]));
    expect(completed(result).operations).toEqual(expect.arrayContaining([expect.objectContaining({ type: 'use' })]));
  });
});

describe('party and allActors targets (without a prompt)', () => {
  const party = (): Record<string, Other> => {
    const full = bare('Full'); full.hope.on = 6;
    return {
      near: { name: 'Near', sheet: bare('Near'), owner: 'p1', connected: true },
      away: { name: 'Away', sheet: bare('Away'), owner: 'p2', connected: false },
      full: { name: 'Full', sheet: full, owner: 'p3', connected: true },
      npc: { name: 'Goblin' },
    };
  };

  it('a party gift gives every connected party member, the caster included, a Hope without asking', async () => {
    const others = party();
    const offered: string[][] = [];
    const { result } = await run(caster(LUCK), others, 'action-use', { offered });
    expect(offered).toEqual([]);
    // 1 Hope on each target, capped at its slots.
    for (const id of ['self', ...Object.keys(others).filter(id => others[id].sheet)]) {
      const before = id === 'self' ? 2 : others[id].sheet!.hope.on;
      expect(hope(result, id), id).toBe(hostTargets(others, 'party').includes(id) ? Math.min(6, before + 1) : before);
    }
  });

  it.each([[3, false, 6], [5, false, 8], [3, true, 10]])('a rally gives every character with a sheet a die of the caster (level %i, upgrade %s: d%i)',
    async (level, upgraded, sides) => {
      const bard = caster(RALLY, level);
      if (upgraded) bard.features.push({ name: RALLY_UPGRADE, text: '', source: entry(RALLY).name });
      const others = party();
      const { result } = await run(bard, others, 'action-use');
      // The die by the caster's level, upgraded by the caster's feature, on every allActors target.
      const applied = completed(result).operations.filter(op => op.type === 'applyEffect');
      expect(applied.map(op => op.holder).sort()).toEqual(hostTargets(others, 'allActors').sort());
      for (const op of applied) expect(op.params).toMatchObject({ dieCount: 1, dieSides: sides, dieBonus: 0 });
    });
});

describe('anyActor targets and replaceSourceEverywhere', () => {
  it('offers any active actor, NPC tokens and absent players included, and applies the effect to the NPC by identity', async () => {
    const offered: string[][] = [];
    const others: Record<string, Other> = { ally: { name: 'Ally', sheet: bare('Ally'), owner: 'p1', connected: false }, npc: { name: 'Goblin' } };
    const { result } = await run(caster(ANY_ACTOR), others, 'action-use', { targets: ['npc'], offered });
    // The picker lists every active actor of the campaign (anyActor), the caster included.
    expect(offered).toEqual([['ally', 'npc', 'self']].map(list => expect.arrayContaining(list)));
    expect(offered[0]).toHaveLength(3);
    const op = completed(result).operations.find(item => item.type === 'applyEffect')!;
    expect(op).toMatchObject({ holder: 'npc', effect: { key: ANY_ACTOR_EFFECT, stacking: 'replaceSourceEverywhere', duration: 'scene' } });
  });

  it('an actor known by identity only has no tracks to read or change', () => {
    const npc = sheetlessActor('npc', 'Goblin');
    const record = actorRecord(npc) as Record<string, unknown>;
    expect(record.name).toBe('Goblin');
    expect(() => record.tracks).toThrow(/Goblin has no character sheet/);
  });

  it('an exclusive effect replaces the caster\'s own earlier one on the target, and leaves another caster\'s', async () => {
    const c = caster(STORM);
    const key = SOURCE(c).key;
    const ally = bare('Ally');
    ally.effects = [{ id: 'mine', name: STORM_EFFECT, key: STORM_EFFECT, kind: 'buff', until: 'manual', sourceKey: key } as never,
      { id: 'theirs', name: STORM_EFFECT, key: STORM_EFFECT, kind: 'buff', until: 'manual', sourceKey: 'feat-other' } as never];
    const { result } = await run(c, { ally: { name: 'Ally', sheet: ally, owner: 'p1', connected: true } }, 'action-use', { targets: ['ally'] });
    // This caster's earlier one is removed (everywhere), then the new one is applied.
    expect(completed(result).operations.filter(op => op.type === 'removeEffect').map(op => op.id)).toEqual(['mine']);
    expect(effectKeys(result, 'ally')).toEqual([STORM_EFFECT, STORM_EFFECT]);
    expect(hope(result, 'self')).toBe(0);
  });

  it('one run gives the caster\'s exclusive effect to several characters and replaces only the earlier copies', async () => {
    const c = bare('Caster');
    c.features.push({ name: 'Ward Song', text: '', source: 'Homebrew', automation: { rules: [{ id: 'action-use', label: 'Ward Song',
      trigger: { type: 'action' }, steps: [
        { type: 'selectTargets', prompt: 'Everyone', all: true, from: 'allActors', includeSelf: false, min: 0, max: 100, as: 'targets' },
        { type: 'forEach', collection: { expr: 'results.targets' }, item: 'target', maxIterations: 100, steps: [
          { type: 'applyEffect', target: { expr: 'locals.target' },
            effect: { key: 'Ward', name: 'Ward', kind: 'buff', duration: 'manual', stacking: 'replaceSourceEverywhere' } }] }],
      texts: { button: 'Ward Song', reportTitle: 'Homebrew - Ward Song' } }] } as never });
    expect(syncAutomationState(c)).toBeUndefined();
    const key = SOURCE(c).key;
    const b = bare('B');
    b.effects = [{ id: 'old-ward', name: 'Ward', key: 'Ward', kind: 'buff', until: 'manual', sourceKey: key } as never];
    const { result } = await run(c, { a: { name: 'A', sheet: bare('A'), owner: 'p1', connected: true },
      b: { name: 'B', sheet: b, owner: 'p2', connected: true } }, 'action-use');
    const ops = completed(result).operations;
    expect(ops.filter(op => op.type === 'applyEffect').map(op => op.holder)).toEqual(['a', 'b']);
    expect(ops.filter(op => op.type === 'removeEffect').map(op => op.id)).toEqual(['old-ward']);
    expect([effectKeys(result, 'a'), effectKeys(result, 'b')]).toEqual([['Ward'], ['Ward']]);
  });

  it('a unique effect replaces any caster\'s copy on the target', async () => {
    const c = caster(AURA);
    const ally = bare('Ally');
    ally.effects = [{ id: 'theirs', name: AURA_EFFECT, key: AURA_EFFECT, kind: 'buff', until: 'manual', sourceKey: 'card-other' } as never];
    const { result } = await run(c, { ally: { name: 'Ally', sheet: ally, owner: 'p1', connected: true } }, 'action-use', { targets: ['ally'] });
    expect(completed(result).operations.map(op => op.type)).toEqual(expect.arrayContaining(['removeEffect', 'applyEffect']));
    expect(effectKeys(result, 'ally')).toEqual([AURA_EFFECT]);
  });
});

// The batches the runtime builds (as the sheet sends them), with the start sheets and the results.
describe('Host-linked workflow batches', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/host-linked-workflow-batches.json', import.meta.url));
  const tracks = (c: CharacterSheet) => structuredClone({ name: c.name, level: c.level, hp: c.hp, stress: c.stress, hope: c.hope,
    armorTrack: c.armorTrack, permanentHp: c.permanentHp, effects: c.effects });
  const ID = (id: string) => id === 'self' ? 'ACTOR' : id.toUpperCase();

  async function scenario(name: string, c: CharacterSheet, others: Record<string, Other>, rule: string, answers: Answers,
    expected: Record<string, { hope?: number; effects?: string[]; vault?: string[] }>, roll?: { tags: string[]; total: number; hope: number; fear: number }) {
    const run_ = await run(c, others, rule, answers, roll && { roll: posted(roll.tags, roll.total, roll.hope, roll.fear) });
    const result = completed(run_.result);
    const request = buildBatch(run_.before, result, { actor: 'self', actors: Object.fromEntries(['self', ...Object.keys(others)].map(id => [id, ID(id)])),
      source: run_.src, sources: run_.sources, rule });
    const state = result.state;
    const after = Object.fromEntries(Object.keys(expected).map(id => [ID(id), {
      ...expected[id].hope !== undefined && { hope: (state.actors[id] as ActorSnapshot).tracks.hope.current },
      ...expected[id].effects !== undefined && { effects: expected[id].effects },
      ...expected[id].vault !== undefined && { vault: expected[id].vault } }]));
    // The runtime's own result for the actors it stages agrees with the expectation (the host-only sweep is checked by the Java test).
    for (const [id, value] of Object.entries(expected)) if (value.hope !== undefined) expect(after[ID(id)].hope, `${name}: ${id}`).toBe(value.hope);
    return { name, start: { ACTOR: { ...tracks(c), level: c.level, features: c.features, loadout: c.loadout, vault: c.vault, heritage: c.heritage,
      ...c.automationState && { automationState: c.automationState } },
    ...Object.fromEntries(Object.entries(others).flatMap(([id, other]) => other.sheet ? [[ID(id), tracks(other.sheet)]] : [])) },
    request, expected: after };
  }

  it('pins the batches of the runtime, matching the host results', async () => {
    const member = (name: string, hopeOn = 2) => { const sheet = bare(name); sheet.hope.on = hopeOn; return sheet; };
    const storm = caster(STORM);
    storm.hope.on = 4;
    const stormKey = SOURCE(storm).key;
    const holding = member('Other');
    holding.effects = [{ id: 'old-storm', name: STORM_EFFECT, key: STORM_EFFECT, kind: 'buff', until: 'manual', sourceKey: stormKey,
      sourceActorId: 'ACTOR' } as never];
    const armored = member('Ally');
    armored.effects = [{ id: 'their-aura', name: AURA_EFFECT, key: AURA_EFFECT, kind: 'buff', until: 'manual', sourceKey: 'card-9',
      sourceActorId: 'OTHER' } as never];
    const scenarios = [
      await scenario('the vaulting card vaults itself on a 3', caster(VAULTING), {}, 'trigger-resurrect', { faces: [3] },
        { self: { vault: [VAULTING_NAME] } }, { tags: SPELLCAST(VAULTING_NAME), total: 22, hope: 9, fear: 5 }),
      await scenario('a party gift gives the connected party one Hope', caster(LUCK),
        { ally: { name: 'Ally', sheet: member('Ally'), owner: 'p1', connected: true }, other: { name: 'Other', sheet: member('Other', 6), owner: 'p2', connected: true } },
        'action-use', {}, { self: { hope: 3 }, ally: { hope: 3 }, other: { hope: 6 } }),
      await scenario('a rally gives every character a d8 die', caster(RALLY, 5),
        { ally: { name: 'Ally', sheet: member('Ally'), owner: 'p1', connected: false } }, 'action-use', {},
        { self: { effects: [RALLY_EFFECT] }, ally: { effects: [RALLY_EFFECT] } }),
      await scenario('an exclusive effect on an ally leaves the other ally', storm,
        { ally: { name: 'Ally', sheet: member('Ally'), owner: 'p1', connected: true }, other: { name: 'Other', sheet: holding, owner: 'p2', connected: true } },
        'action-use', { targets: ['ally'] }, { self: { hope: 2 }, ally: { effects: [STORM_EFFECT] }, other: { effects: [] } }),
      await scenario('an effect on an NPC token', caster(ANY_ACTOR), { npc: { name: 'Goblin' } }, 'action-use', { targets: ['npc'] },
        { self: { hope: 1 }, npc: { effects: [ANY_ACTOR_EFFECT] } }),
      await scenario('a unique effect replaces another caster\'s on the ally', caster(AURA), { ally: { name: 'Ally', sheet: armored, owner: 'p1', connected: true } },
        'action-use', { targets: ['ally'] }, { ally: { effects: [AURA_EFFECT] } }),
    ];
    if (process.env.UPDATE_HOST_LINKED_WORKFLOWS_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});
