// Task K8: the remaining host-linked workflows. Converted with primitives, no handler: Resurrection (`moveCard {permanent}` after a
// rolled d6), Reassurance (`audience: "otherPlayer"`), v1's `party` and `allActors` targets (`selectTargets {all: true}`), `anyActor`
// (`selectTargets from: "anyActor"`, NPC tokens known by identity only) and `exclusiveSource` / a host-run `endOnSourceSevere`
// (stacking `replaceSourceEverywhere`). v1 resolves them on the Online Play host (`OnlineSessionServer.handleFeature`,
// `resolveFeatureTargets`, `applyFeatureSteps`, `removeSevereEffectsFromSource`, `resolveSplendorAction`) and in the chat card
// (`rollbuttons.ts`); `v1*` below restate that code. The batches are pinned in `k8-host-linked-batches.json`, which
// `AutomationBatchK8Test` replays against the host.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { v1Catalog } from '../catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import type { Automation as V1Automation } from './v1-types';
import { applyLinkedActors, v2HostSheetOptions, type LinkedActors } from '../daggerheart/v2-host';
import { postedRoll } from '../daggerheart/v2-sheet';
import type { LinkedActor, RollMessage } from '../protocol';
import { buildBatch } from './batch';
import { convertV1Automation } from './convert-v1';
import { sheetContext, sheetSources } from './dispatch';
import { actorRecord, sheetlessActor, type ActorSnapshot } from './evaluate';
import { rollEventContext, rollEventData } from './roll-event';
import { runRule, type RuntimeSource } from './runtime';
import type { Automation, Category } from './schema';
import { actionReport, rollTriggerViews } from './surfaces';

type Entry = { id: string; name: string; features?: Array<{ name: string; text?: string; automation?: V1Automation }>;
  spells?: Array<{ name: string; text?: string; automation?: V1Automation }>; automation?: V1Automation;
  domain?: string; level?: number; cardType?: string; recall?: number; text?: string };
const entry = (file: string, id: string): Entry => v1Catalog<{ entries: Entry[] }>(file).entries.find(item => item.id === id)!;
// Task TX3a: the texts named as the row shows them (its name and, for a feature row, its source as origin).
const convert = (automation: unknown, category: Category, name: string, origin?: string): Automation =>
  convertV1Automation(structuredClone(automation), category, '/automation', new Map(), undefined, name, { source: name, ...origin && { origin } });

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

/** The caster with the entry's source (as v2, converted from its archived v1 automation): a feature, or a domain card (or spell). */
function caster(file: string, id: string, feature?: string, level = 3): CharacterSheet {
  const c = bare('Caster', level);
  const e = entry(file, id);
  const category = file as Category;
  if (file === 'domain-cards') {
    const spell = feature === undefined ? undefined : e.spells!.find(item => item.name === feature)!;
    c.loadout.push({ name: e.name, domain: e.domain!, level: e.level!, type: e.cardType as 'Spell', recall: e.recall!, text: e.text ?? '',
      ...spell ? { spells: [{ name: spell.name, text: spell.text ?? '', automation: convert(spell.automation, category, spell.name) as never }] }
        : { automation: convert(e.automation, category, e.name) as never } } as never);
  } else {
    const f = e.features!.find(item => item.name === feature)!;
    c.features.push({ name: f.name, text: f.text ?? '', source: e.name, automation: convert(f.automation, category, f.name, e.name) as never });
  }
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const SOURCE = (c: CharacterSheet, rule?: string): RuntimeSource => {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  // A spell of an owned card is never pool-active (`inactive`), but its rules run.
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
  // The campaign's actors and snapshots as the Online Play sheet builds them (v2HostSheetOptions).
  const actors = Object.entries(others).map(([id, other]) => ({ id, name: other.name, ownerId: other.owner ?? '' }));
  const online = new Set(Object.values(others).filter(other => other.connected).map(other => other.owner));
  const options = v2HostSheetOptions('self', () => undefined, () => actors as never, player => online.has(player), copies);
  const sources = sheetSources(c).sources;
  let ids = 0;
  const ctx = { ...sheetContext(c, { sources, actors: options.v2Actors!(), party: options.v2Party!() }), rollDie: () => faces.shift() ?? 1,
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

/** v1's `resolveFeatureTargets` for `party` (connected players' characters) and `allActors` (characters with a saved sheet). */
function v1Targets(others: Record<string, Other>, mode: 'party' | 'allActors'): string[] {
  return ['self', ...Object.entries(others).filter(([, other]) => mode === 'party' ? !!other.owner && other.connected : !!other.owner && !!other.sheet)
    .map(([id]) => id)];
}

describe('K8 Resurrection (v1 resolveSplendorAction "resurrection")', () => {
  /** v1's host: a d6; on 5 or lower the card is vaulted permanently (resurrectionVaulted), else it stays. */
  const v1 = (die: number) => ({ lines: [`Resurrection d6: ${die}.`, die <= 5 ? 'Resurrection is permanently vaulted.' : 'Resurrection remains available.'],
    vaulted: die <= 5 });

  it.each([1, 3, 5, 6])('rolls a d6 of %i and vaults the card permanently on 5 or lower', async die => {
    const c = caster('domain-cards', 'resurrection');
    const { result, ctx, src, rule } = await run(c, {}, 'trigger-resurrect', { faces: [die] }, { roll: posted(SPELLCAST('Resurrection'), 22, 9, 5) });
    const moves = completed(result).operations.filter(op => op.type === 'moveCard');
    const expected = v1(die);
    expect(moves.length > 0).toBe(expected.vaulted);
    if (expected.vaulted) expect(moves[0]).toMatchObject({ operation: 'vault', permanent: true });
    const lines = actionReport(ctx, src, rule, completed(result), { actor: c.name }).lines;
    expect(lines[0]).toBe(expected.lines[0]);
    // The move's own line stands for v1's "Resurrection is permanently vaulted." (a documented wording difference).
    expect(lines.at(-1)).toBe(expected.vaulted ? 'moved Resurrection to the vault permanently' : expected.lines[1]);
  });

  it('is offered only after the card\'s own Spellcast roll that meets difficulty 20 and is no reaction (v1\'s host checks)', async () => {
    const c = caster('domain-cards', 'resurrection');
    const sources = sheetSources(c).sources;
    const offered = async (tags: string[], total: number, hopeDie = 9, fearDie = 5) => (await rollTriggerViews(sheetContext(c, { sources }),
      sources, posted(tags, total, hopeDie, fearDie), { actor: 'self' }, () => ({ actor: c.name }))).some(view => view.source.name === 'Resurrection');
    expect(await offered(SPELLCAST('Resurrection'), 20)).toBe(true);
    expect(await offered(SPELLCAST('Resurrection'), 14, 7, 7)).toBe(true);
    expect(await offered(SPELLCAST('Resurrection'), 19)).toBe(false);
    expect(await offered([...SPELLCAST('Resurrection'), 'reaction'], 22)).toBe(false);
    expect(await offered(['action', 'card:Resurrection'], 22)).toBe(false);
  });
});

describe('K8 Reassurance (v1 otherPlayerOnly: audience otherPlayer)', () => {
  const message = (actorId: string, fromId: string): RollMessage => ({ id: 21, ts: 1000, kind: 'duality', label: 'Agility action',
    expression: '2d12+2', rolls: [3, 9], total: 14, source: 'action', actorId, fromId, from: 'Someone',
    breakdown: [{ label: 'Hope', expression: '1d12', rolls: [3], total: 3 }, { label: 'Fear', expression: '1d12', rolls: [9], total: 9 },
      { label: 'Modifier', expression: '+2', rolls: [], total: 2 }] }) as unknown as RollMessage;
  /** v1's chat card (`rollbuttons.ts`): an ally rule, not on the character's own roll, not on a roll its own player posted. */
  const v1Offered = (rolledActor: string, fromId: string) => rolledActor !== 'self' && fromId !== 'player-a';

  it.each([
    ['another player\'s character', 'ally', 'player-b'],
    ['a character of the same player', 'twin', 'player-a'],
    ['the character itself', 'self', 'player-a'],
  ])('on a roll of %s matches v1', async (_name, rolledActor, fromId) => {
    const c = caster('domain-cards', 'reassurance');
    const sources = sheetSources(c).sources;
    const roll = postedRoll(c, message(rolledActor, fromId), undefined, 'self', 'player-a')!;
    const views = await rollTriggerViews(sheetContext(c, { sources }), sources, roll.roll, roll.meta, () => ({ actor: c.name }));
    expect(views.some(view => view.source.name === 'Reassurance')).toBe(v1Offered(rolledActor, fromId));
  });

  it('rerolls both Duality dice on the host and spends its use per rest', async () => {
    const c = caster('domain-cards', 'reassurance');
    const roll = postedRoll(c, message('ally', 'player-b'), undefined, 'self', 'player-a')!;
    const { result } = await run(c, {}, 'trigger-use', {}, { roll: roll.roll });
    expect(completed(result).operations).toEqual(expect.arrayContaining([
      expect.objectContaining({ type: 'dualityDice', operation: 'reroll', die: 'duality' })]));
    expect(completed(result).operations).toEqual(expect.arrayContaining([expect.objectContaining({ type: 'use' })]));
  });
});

describe('K8 party and allActors targets (v1 resolveFeatureTargets without a prompt)', () => {
  const party = (): Record<string, Other> => {
    const full = bare('Full'); full.hope.on = 6;
    return {
      near: { name: 'Near', sheet: bare('Near'), owner: 'p1', connected: true },
      away: { name: 'Away', sheet: bare('Away'), owner: 'p2', connected: false },
      full: { name: 'Full', sheet: full, owner: 'p3', connected: true },
      npc: { name: 'Goblin' },
    };
  };

  it('Luckbringer gives every connected party member, the caster included, a Hope without asking', async () => {
    const others = party();
    const offered: string[][] = [];
    const { result } = await run(caster('ancestries', 'halfling', 'Luckbringer'), others, 'action-use', { offered });
    expect(offered).toEqual([]);
    // v1: gain 1 Hope on each target, capped at its slots.
    for (const id of ['self', ...Object.keys(others).filter(id => others[id].sheet)]) {
      const before = id === 'self' ? 2 : others[id].sheet!.hope.on;
      expect(hope(result, id), id).toBe(v1Targets(others, 'party').includes(id) ? Math.min(6, before + 1) : before);
    }
  });

  it.each([[3, false, 6], [5, false, 8], [3, true, 10]])('Rally gives every character with a sheet a Rally Die of the bard (level %i, Epic Poetry %s: d%i)',
    async (level, epic, sides) => {
      const bard = caster('classes', 'bard', 'Rally', level);
      if (epic) bard.features.push({ name: 'Epic Poetry', text: '', source: 'Bard' });
      const others = party();
      const { result } = await run(bard, others, 'action-use');
      // v1: the die by the caster's level, upgraded by the caster's feature (applyFeatureSteps' `die`), on every allActors target.
      const v1Sides = epic ? 10 : level >= 5 ? 8 : 6;
      expect(sides).toBe(v1Sides);
      const applied = completed(result).operations.filter(op => op.type === 'applyEffect');
      expect(applied.map(op => op.holder).sort()).toEqual(v1Targets(others, 'allActors').sort());
      for (const op of applied) expect(op.params).toMatchObject({ dieCount: 1, dieSides: v1Sides, dieBonus: 0 });
    });
});

describe('K8 anyActor targets and replaceSourceEverywhere (v1 exclusiveSource, endOnSourceSevere)', () => {
  it('offers any active actor, NPC tokens and absent players included, and applies Wall Walk to the NPC by identity', async () => {
    const offered: string[][] = [];
    const others: Record<string, Other> = { ally: { name: 'Ally', sheet: bare('Ally'), owner: 'p1', connected: false }, npc: { name: 'Goblin' } };
    const { result } = await run(caster('domain-cards', 'wall-walk'), others, 'action-use', { targets: ['npc'], offered });
    // v1's picker lists every active actor of the campaign (anyActor), the caster included.
    expect(offered).toEqual([['ally', 'npc', 'self']].map(list => expect.arrayContaining(list)));
    expect(offered[0]).toHaveLength(3);
    const op = completed(result).operations.find(item => item.type === 'applyEffect')!;
    expect(op).toMatchObject({ holder: 'npc', effect: { key: 'Wall Walk', stacking: 'replaceSourceEverywhere', duration: 'scene' } });
  });

  it('an actor known by identity only has no tracks to read or change', () => {
    const npc = sheetlessActor('npc', 'Goblin');
    const record = actorRecord(npc) as Record<string, unknown>;
    expect(record.name).toBe('Goblin');
    expect(() => record.tracks).toThrow(/Goblin has no character sheet/);
  });

  it('Eye of the Storm replaces the caster\'s own earlier one on the target, and leaves another caster\'s', async () => {
    const c = caster('ancestries', 'skykin', 'Eye of the Storm');
    const key = SOURCE(c).key;
    const ally = bare('Ally');
    ally.effects = [{ id: 'mine', name: 'Eye of the Storm', key: 'Eye of the Storm', kind: 'buff', until: 'manual', sourceKey: key } as never,
      { id: 'theirs', name: 'Eye of the Storm', key: 'Eye of the Storm', kind: 'buff', until: 'manual', sourceKey: 'feat-other' } as never];
    const { result } = await run(c, { ally: { name: 'Ally', sheet: ally, owner: 'p1', connected: true } }, 'action-use', { targets: ['ally'] });
    // v1: removeSevereEffectsFromSource (this caster's, everywhere) and the target's same-caster effect, then the new one.
    expect(completed(result).operations.filter(op => op.type === 'removeEffect').map(op => op.id)).toEqual(['mine']);
    expect(effectKeys(result, 'ally')).toEqual(['Eye of the Storm', 'Eye of the Storm']);
    expect(hope(result, 'self')).toBe(0);
  });

  it('one run gives the caster\'s exclusive effect to several characters and replaces only the earlier copies (v1 swept once)', async () => {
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

  it('Tava\'s Armor (unique) replaces any caster\'s Tava\'s Armor on the target', async () => {
    const c = caster('domain-cards', 'book-of-ava', 'Tava’s Armor');
    const ally = bare('Ally');
    ally.effects = [{ id: 'theirs', name: "Tava's Armor", key: "Tava's Armor", kind: 'buff', until: 'rest', sourceKey: 'card-other' } as never];
    const { result } = await run(c, { ally: { name: 'Ally', sheet: ally, owner: 'p1', connected: true } }, 'action-armor', { targets: ['ally'] });
    expect(completed(result).operations.map(op => op.type)).toEqual(expect.arrayContaining(['removeEffect', 'applyEffect']));
    expect(effectKeys(result, 'ally')).toEqual(["Tava's Armor"]);
  });
});

// The batches the runtime builds (as the sheet sends them), replayed by `AutomationBatchK8Test` against the host on the start sheets.
describe('K8 batches for the host (read by AutomationBatchK8Test)', () => {
  const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/k8-host-linked-batches.json', import.meta.url));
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
    // The runtime's own result for the actors it stages agrees with v1's (the host-only sweep is checked by the Java test).
    for (const [id, value] of Object.entries(expected)) if (value.hope !== undefined) expect(after[ID(id)].hope, `${name}: ${id}`).toBe(value.hope);
    return { name, start: { ACTOR: { ...tracks(c), level: c.level, features: c.features, loadout: c.loadout, vault: c.vault, heritage: c.heritage,
      ...c.automationState && { automationState: c.automationState } },
    ...Object.fromEntries(Object.entries(others).flatMap(([id, other]) => other.sheet ? [[ID(id), tracks(other.sheet)]] : [])) },
    request, expected: after };
  }

  it('pins the batches of the runtime, matching v1\'s host results', async () => {
    const member = (name: string, hopeOn = 2) => { const sheet = bare(name); sheet.hope.on = hopeOn; return sheet; };
    const eye = caster('ancestries', 'skykin', 'Eye of the Storm');
    eye.hope.on = 4;
    const eyeKey = SOURCE(eye).key;
    const holding = member('Other');
    holding.effects = [{ id: 'old-eye', name: 'Eye of the Storm', key: 'Eye of the Storm', kind: 'buff', until: 'manual', sourceKey: eyeKey,
      sourceActorId: 'ACTOR' } as never];
    const tava = caster('domain-cards', 'book-of-ava', 'Tava’s Armor');
    const armored = member('Ally');
    armored.effects = [{ id: 'their-armor', name: "Tava's Armor", key: "Tava's Armor", kind: 'buff', until: 'rest', sourceKey: 'card-9',
      sourceActorId: 'OTHER' } as never];
    const scenarios = [
      await scenario('Resurrection vaults its card on a 3', caster('domain-cards', 'resurrection'), {}, 'trigger-resurrect', { faces: [3] },
        { self: { vault: ['Resurrection'] } }, { tags: SPELLCAST('Resurrection'), total: 22, hope: 9, fear: 5 }),
      await scenario('Luckbringer gives the connected party one Hope', caster('ancestries', 'halfling', 'Luckbringer'),
        { ally: { name: 'Ally', sheet: member('Ally'), owner: 'p1', connected: true }, other: { name: 'Other', sheet: member('Other', 6), owner: 'p2', connected: true } },
        'action-use', {}, { self: { hope: 3 }, ally: { hope: 3 }, other: { hope: 6 } }),
      await scenario('Rally gives every character a d8 Rally Die', caster('classes', 'bard', 'Rally', 5),
        { ally: { name: 'Ally', sheet: member('Ally'), owner: 'p1', connected: false } }, 'action-use', {},
        { self: { effects: ['Rally Die'] }, ally: { effects: ['Rally Die'] } }),
      await scenario('Eye of the Storm on an ally leaves the other ally', eye,
        { ally: { name: 'Ally', sheet: member('Ally'), owner: 'p1', connected: true }, other: { name: 'Other', sheet: holding, owner: 'p2', connected: true } },
        'action-use', { targets: ['ally'] }, { self: { hope: 2 }, ally: { effects: ['Eye of the Storm'] }, other: { effects: [] } }),
      await scenario('Wall Walk on an NPC token', caster('domain-cards', 'wall-walk'), { npc: { name: 'Goblin' } }, 'action-use', { targets: ['npc'] },
        { self: { hope: 1 }, npc: { effects: ['Wall Walk'] } }),
      await scenario('Tava\'s Armor replaces another caster\'s on the ally', tava, { ally: { name: 'Ally', sheet: armored, owner: 'p1', connected: true } },
        'action-armor', { targets: ['ally'] }, { self: { hope: 1 }, ally: { effects: ["Tava's Armor"] } }),
    ];
    if (process.env.UPDATE_K8_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});
