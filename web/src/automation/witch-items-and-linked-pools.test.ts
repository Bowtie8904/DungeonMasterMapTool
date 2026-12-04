/// Witch items and linked pools: the Enchanted Talisman, Lifeblood Talisman and Rune Ward grants reach the holder of a transferable
// item the host creates (`Effect.linked {to: "itemHolder", item}`), Forest Sprites' effect every party sheet, and every recipient
// spends the caster's token pool through a binding of the applying character's pool (`bindPool {actor: "source"}`), whose mirror
// (`source:<caster>:<pool>`) the host keeps and settles (`LinkedGrants`); Invisibility's recipient spends the caster's pool in its
// roll. The batches are pinned in z1-witch-linked.json, which `Z1HostTest` replays against the host. The sources whose automation
// the pinned batches carry and that differ from the maintained catalog are frozen in test-support/fixtures/automation/witch-items-and-linked-pools.json (keyed
// `<category>:<entry id>[:<feature>]`).
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { liveCatalog } from '../test-support/catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { availableMitigations, applyDamage, computeDamage, type DamageInput } from '../daggerheart/damage';
import { mockCharacter, normalizeSheet, type CharacterSheet } from '../daggerheart/data';
import { updateCharacterAutomation } from '../daggerheart/persist';
import { syncEffectDependencies } from '../daggerheart/engine';
import { sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { buildBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { rollEventContext, rollEventData } from './roll-event';
import { isSourcePoolKey, runRule, sourcePoolKey, sourcePoolLabel, type RuntimeSource } from './runtime';
import type { Automation, Effect, Step } from './schema';
import { FOLDED_OPERATIONS, rollOptionViews, ruleBlocker } from '../daggerheart/automation/surfaces';
import FIXTURES from '../test-support/fixtures/automation/witch-items-and-linked-pools.json';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/z1-witch-linked.json', import.meta.url));
const CASTER = 'pc-1';
const ALLY = 'pc-2';

type Entry = { id: string; name: string; features?: Array<{ name: string; text?: string; automation?: Automation }>; automation?: Automation;
  domain?: string; level?: number; cardType?: string; recall?: number; text?: string };
const entry = (file: string, id: string): Entry => liveCatalog<{ entries: Entry[] }>(file).entries.find(item => item.id === id)!;
/** The automation of an entry (or of its feature): the frozen copy when there is one, else the maintained catalog's. */
const automationOf = (file: string, id: string, feature?: string): Automation => {
  const frozen = (FIXTURES as Record<string, unknown>)[feature === undefined ? `${file}:${id}` : `${file}:${id}:${feature}`];
  if (frozen !== undefined) return structuredClone(frozen) as Automation;
  const e = entry(file, id);
  return structuredClone(feature === undefined ? e.automation : e.features!.find(item => item.name === feature)!.automation)!;
};

function bare(name: string): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.activeWeapons = [];
  c.resources = {}; c.name = name; c.level = 3; c.activeArmor = undefined as never;
  c.hp.on = 0; c.hp.slots = 6; c.stress.on = 0; c.stress.slots = 6; c.hope.on = 4; c.hope.slots = 6; c.armorTrack.on = 0; c.armorTrack.slots = 3;
  c.scars = 0; c.permanentHp = 0;
  return c;
}

/** A character with the Hedge foundation's Enchanted Talisman, or a domain card. */
function talismanWitch(): CharacterSheet {
  const c = bare('Witch');
  const e = entry('classes', 'witch-hedge-foundation');
  const f = e.features!.find(item => item.name === 'Enchanted Talisman')!;
  c.features.push({ name: f.name, text: f.text ?? '', source: e.name, automation: automationOf('classes', e.id, f.name) as never });
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function cardHolder(id: string): CharacterSheet {
  const c = bare('Caster');
  const e = entry('domain-cards', id);
  c.loadout.push({ name: e.name, domain: e.domain!, level: e.level!, type: e.cardType as 'Spell', recall: e.recall!, text: e.text ?? '',
    automation: automationOf('domain-cards', id) as never });
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const sourceOf = (c: CharacterSheet, predicate: (source: RuntimeSource) => boolean): RuntimeSource => {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(predicate)!;
};

async function run(c: CharacterSheet, src: RuntimeSource, rule: string, answers: { amounts?: number[]; targets?: string[] } = {},
  event?: Record<string, unknown>, actors: Record<string, unknown> = {}, prefix = 'z1-effect') {
  const amounts = [...answers.amounts ?? []];
  const sources = sheetSources(c).sources;
  let ids = 0;
  const base = sheetContext(c, { sources });
  const ctx = { ...base, state: { ...base.state, actors: { ...base.state.actors, ...actors } as never },
    party: Object.keys(actors).map(id => ({ id, name: id, connected: true })),
    rollDie: () => 8, createId: () => `${prefix}-${ids++}`,
    interactions: {
      selectTargets: (request: { candidates: { id: string }[] }) => (answers.targets ?? []).filter(id => request.candidates.some(item => item.id === id)),
      requestAmount: () => amounts.shift() ?? 1,
    } };
  const before = structuredClone(ctx.state);
  const result = await runRule(ctx, src, rule, event);
  return { ctx, before, result, sources };
}

/** The applyEffect steps of an automation, depth first. */
function applied(automation: Automation): Effect[] {
  const out: Effect[] = [];
  const walk = (steps: readonly Step[]) => steps.forEach(step => {
    if (step.type === 'applyEffect') out.push(step.effect);
    if (step.type === 'branch') { walk(step.then); walk(step.else ?? []); }
    if (step.type === 'forEach') walk(step.steps);
  });
  for (const rule of automation.rules) walk(rule.steps);
  return out;
}

/** A recipient's copy of a grant, as LinkedGrants stores it (the instance fields plus linkedFrom). */
function linkedCopy(grant: Effect, holder: string, grantId: string, sourceKey: string, source: string): CharacterSheet['effects'][number] {
  const { duration, ...definition } = structuredClone(grant.linked!.effect);
  return { ...definition, id: `linked-${holder}:${grantId}`, until: duration, source, sourceActorId: holder, sourceKey, params: {},
    linkedFrom: `${holder}:${grantId}` } as never;
}

/** The holder of a v2 copy (mirror `source:witch:<pool>`) holding `tokens`. */
function holdingCopy(copy: CharacterSheet['effects'][number], pool: string | undefined, tokens: number): CharacterSheet {
  const v2 = bare('Holder');
  v2.effects.push(copy);
  if (pool) v2.resources = { [sourcePoolKey('witch', pool)]: tokens };
  expect(syncAutomationState(v2)).toBeUndefined();
  return v2;
}

/** Applies `damage` with the named option (by label), as the damage dialog does, and returns the result. */
function damage(c: CharacterSheet, label: string, input: Omit<DamageInput, 'selected'>, faces: number[] = []) {
  const options = availableMitigations(c);
  const option = options.find(item => item.option.label === label)!;
  expect(option, label).toBeDefined();
  const selected: DamageInput = { ...input, selected: new Set([option.id]), quantities: input.quantities && { [option.id]: input.quantities.q },
    rolls: faces.length ? { [option.id]: [...faces] } : {} };
  const rolled = [...faces];
  const result = computeDamage(c, options, selected, () => rolled.shift() ?? 1);
  const summary = applyDamage(c, result, input.type, () => 1);
  return { result, summary, option };
}

const SCENARIOS: Record<string, unknown>[] = [];

describe('Witch item and linked sources', () => {
  it('the live catalog holds the five entries as v2', () => {
    const live = (file: string) => liveCatalog(file);
    for (const [file, id] of [['classes', 'witch-hedge-foundation'], ['domain-cards', 'lifeblood-talisman'], ['domain-cards', 'forest-sprites'],
      ['domain-cards', 'rune-ward'], ['domain-cards', 'invisibility']] as const) {
      const served = live(file).entries.find((item: { id: string }) => item.id === id);
      expect(JSON.stringify(served)).toContain('"rules"');
    }
  });

  it('gives the item-held kinds their item and the mirrored kinds a binding of the applying character\'s pool', () => {
    const talisman = applied(automationOf('classes', 'witch-hedge-foundation', 'Enchanted Talisman'))[0];
    expect(talisman).toMatchObject({ key: 'Enchanted Talisman source', duration: 'rest', stacking: 'replaceKey', while: { expr: 'resources["enchanted-talisman"] > 0' },
      linked: { to: 'itemHolder', item: { name: 'Enchanted Talisman', image: '/item-icons/lorc/gem-pendant.svg' } } });
    const binding = (effect: Effect) => effect.automation!.rules[0].steps[0];
    expect(binding(talisman.linked!.effect)).toEqual({ type: 'bindPool', id: 'enchanted-talisman', pool: 'enchanted-talisman', access: 'write',
      actor: 'source', label: 'Talisman tokens' });
    const lifeblood = applied(automationOf('domain-cards', 'lifeblood-talisman'))[0];
    expect(lifeblood).toMatchObject({ key: 'Lifeblood Talisman source', duration: 'manual', while: { expr: 'actor.tracks.hp.marked > 0' },
      linked: { to: 'itemHolder', item: { name: 'Lifeblood Talisman' } } });
    const rune = applied(automationOf('domain-cards', 'rune-ward'))[0];
    expect(rune).toMatchObject({ while: { expr: 'resources["rune-ward"] > 0' }, linked: { to: 'itemHolder', item: { name: 'Rune Ward' } } });
    const sprites = applied(automationOf('domain-cards', 'forest-sprites'))[0];
    expect(sprites).toMatchObject({ while: { expr: 'resources["sprites"] > 0' }, linked: { to: 'party' } });
    expect(sprites.linked!.item).toBeUndefined();
    const invisibility = applied(automationOf('domain-cards', 'invisibility'))[0];
    expect(invisibility).toMatchObject({ key: 'Invisibility', stacking: 'replaceSourceEverywhere', while: { expr: 'resources["invisibility"] > 0' } });
    expect(binding(invisibility)).toMatchObject({ pool: 'invisibility', actor: 'source', access: 'write' });
  });
});

describe('Enchanted Talisman and Lifeblood Talisman', () => {
  it('imbues the talisman: Hope from 1 to the Hope held, the token pool and the grant', async () => {
    const c = talismanWitch();
    const src = sourceOf(c, source => source.name === 'Enchanted Talisman');
    const { result, before, sources } = await run(c, src, 'action-use', { amounts: [3] });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    // 3 Hope paid, resources["enchanted-talisman"] = 3, the grant marker, once per rest, one report line.
    expect(result.state.actors.self.tracks.hope.current).toBe(1);
    expect(result.state.pools?.['enchanted-talisman']).toBe(3);
    expect(result.state.sources[src.key].counters?.source).toMatchObject({ used: 1, per: 'rest' });
    expect(result.state.actors.self.effects.map(effect => effect.key)).toEqual(['Enchanted Talisman source']);
    expect(result.reports).toContain('Spent 3 Hope to create an Enchanted Talisman with 3 tokens.');
    const request = buildBatch(before, result, { actor: 'self', actors: { self: CASTER }, source: src, sources, rule: 'action-use' });
    SCENARIOS.push({ name: 'imbue the Enchanted Talisman', actor: CASTER, start: { [CASTER]: c }, request });
    // Blocked below 1 Hope.
    const broke = talismanWitch();
    broke.hope.on = 0;
    const brokeSource = sourceOf(broke, source => source.name === 'Enchanted Talisman');
    expect(await ruleBlocker(sheetContext(broke, { sources: sheetSources(broke).sources }), brokeSource,
      brokeSource.automation.rules.find(rule => rule.id === 'action-use')!)).toBe('Not enough Hope');
  });

  it('casts Lifeblood Talisman for one marked HP and a grant that lasts while the caster has marked HP', async () => {
    const c = cardHolder('lifeblood-talisman');
    const src = sourceOf(c, source => source.name === 'Lifeblood Talisman');
    const { result, before, sources } = await run(c, src, 'action-use', {}, undefined, {}, 'lifeblood-1');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.actors.self.tracks.hp.marked).toBe(1);
    expect(result.state.actors.self.effects.map(effect => effect.key)).toEqual(['Lifeblood Talisman source']);
    expect(result.reports).toContain('Created a Lifeblood Talisman. Give it from Loot to transfer its protection.');
    const first = buildBatch(before, result, { actor: 'self', actors: { self: CASTER }, source: src, sources, rule: 'action-use' });
    SCENARIOS.push({ name: 'cast Lifeblood Talisman', actor: CASTER, start: { [CASTER]: structuredClone(c) }, request: first });
    // A second cast marks another HP and replaces the grant, so its item goes too.
    const op = first.operations.find(item => item.type === 'applyEffect') as unknown as { id: string; effect: Effect; params: object };
    const { duration, ...definition } = structuredClone(op.effect);
    c.hp.on = 1;
    c.effects.push({ ...definition, id: op.id, until: duration, source: 'Lifeblood Talisman', sourceActorId: CASTER, sourceKey: src.key, params: {} } as never);
    const again = await run(c, src, 'action-use', {}, undefined, {}, 'lifeblood-2');
    if (again.result.status !== 'completed') throw new Error(JSON.stringify(again.result));
    expect(again.result.state.actors.self.tracks.hp.marked).toBe(2);
    expect(again.result.state.actors.self.effects.map(effect => effect.id)).toEqual(['lifeblood-2-0']);
    const second = buildBatch(again.before, again.result, { actor: 'self', actors: { self: CASTER }, source: src, sources: again.sources, rule: 'action-use' });
    SCENARIOS.push({ name: 'recast Lifeblood Talisman', actor: CASTER, request: second });
  });

  it('the talisman\'s holder spends the creator\'s tokens through the mirror', () => {
    const grant = applied(automationOf('classes', 'witch-hedge-foundation', 'Enchanted Talisman'))[0];
    const c = holdingCopy(linkedCopy(grant, 'witch', 'act', 'feat-1', 'Enchanted Talisman'), 'enchanted-talisman', 3);
    const out = damage(c, 'Enchanted Talisman', { damage: 14, type: 'physical', armor: false, quantities: { q: 2 } });
    expect(out.result.error).toBeNull();
    expect([out.result.hp, out.result.costs[sourcePoolKey('witch', 'enchanted-talisman')], c.hp.on]).toEqual([2, 2, 2]);
    expect(c.resources![sourcePoolKey('witch', 'enchanted-talisman')]).toBe(1);
    // The cost is named by the binding's label (the holder has no definition of the creator's pool).
    expect(sourcePoolLabel(sheetSources(c).sources, sourcePoolKey('witch', 'enchanted-talisman'))).toBe('Talisman tokens');
    // Without the creator's tokens the option is not affordable.
    const empty = holdingCopy(linkedCopy(grant, 'witch', 'act', 'feat-1', 'Enchanted Talisman'), 'enchanted-talisman', 0);
    expect(damage(empty, 'Enchanted Talisman', { damage: 14, type: 'physical', armor: false, quantities: { q: 1 } }).result.error).toBeTruthy();
  });

  it('the Lifeblood Talisman\'s holder spends a Hope to mark one fewer HP when marking 2 or more', () => {
    const grant = applied(automationOf('domain-cards', 'lifeblood-talisman'))[0];
    for (const [amount, hp] of [[5, 1], [14, 3]] as const) {
      const c = holdingCopy(linkedCopy(grant, 'witch', 'act', 'card-1', 'Lifeblood Talisman'), undefined, 0);
      const out = damage(c, 'Lifeblood Talisman', { damage: amount, type: 'physical', armor: false });
      expect([out.result.hp, out.result.error, c.hp.on, c.hope.on], `${amount}`).toEqual([hp, null, hp, 3]);
    }
  });
});

describe('The linked item on load', () => {
  it('loading, normalizing and refreshing a sheet leaves the host-owned item row (marker, name, quantity) as stored', () => {
    const live = (file: string) => liveCatalog(file);
    const files = ['classes', 'domain-cards', 'items', 'consumables', 'weapons', 'armor', 'ancestries', 'communities', 'transformations'].map(live);
    for (const name of ['Enchanted Talisman', 'Lifeblood Talisman', 'Rune Ward']) {
      // The row LinkedGrants.synchronizeItems writes.
      const row = { name, qty: 1, type: 'gear', image: '/item-icons/lorc/rune-stone.svg', note: 'Host note.',
        linkedItem: { sourceActorId: CASTER, grantId: 'grant-1' } };
      const stored = JSON.parse(JSON.stringify({ ...bare('Holder'), inventory: [row] }));
      const c = normalizeSheet(stored, 'Holder');
      updateCharacterAutomation(c, files);
      expect(syncAutomationState(c)).toBeUndefined();
      const saved = JSON.parse(JSON.stringify(c)) as CharacterSheet;
      const item = saved.inventory.find(entry => entry.linkedItem)!;
      // LinkedGrants.validateSave compares exactly these; the item never takes a catalog entry's automation by its name.
      expect([item.name, item.qty, item.linkedItem], name).toEqual([row.name, row.qty, row.linkedItem]);
      expect(item.automation, name).toBeUndefined();
    }
  });
});

describe('Rune Ward and Forest Sprites', () => {
  it('the ward\'s holder rolls the Ward Die for a Hope, and an 8 destroys the creator\'s ward', () => {
    const grant = applied(automationOf('domain-cards', 'rune-ward'))[0];
    for (const face of [3, 8]) {
      const c = holdingCopy(linkedCopy(grant, 'witch', 'act', 'card-1', 'Rune Ward'), 'rune-ward', 1);
      const out = damage(c, 'Rune Ward', { damage: 14, type: 'physical', armor: false }, [face]);
      expect([out.result.damage, c.hp.on, c.hope.on], `${face}`).toEqual([14 - face, 3, 3]);
      expect(c.resources![sourcePoolKey('witch', 'rune-ward')]).toBe(face === 8 ? 0 : 1);
    }
  });

  it('a recipient of the sprites spends one of the caster\'s sprites on an attack bonus or an extra Armor Slot', async () => {
    const grant = applied(automationOf('domain-cards', 'forest-sprites'))[0];
    const copy = linkedCopy(grant, CASTER, 'sprites-grant', 'card-1', 'Forest Sprites');
    const holder = holdingCopy(copy, 'sprites', 2);
    // Armor: the extra slot costs a sprite.
    const armorSheet = structuredClone(holder);
    const armor = damage(armorSheet, 'Forest Sprite: additional Armor Slot', { damage: 8, type: 'physical', armor: true });
    expect([armor.result.armorUsed, armor.result.hp]).toEqual([2, 1]);
    // The attack bonus: offered on attack rolls only, +3 (Forest Sprite nearby), one sprite through the holder's roll batch.
    holder.resources = { [sourcePoolKey(CASTER, 'sprites')]: 2 };
    const ctx = sheetContext(holder, { sources: sheetSources(holder).sources });
    const event = sheetRollEvent(holder, { tags: ['attack', 'action', 'trait:Agility'] });
    const views = (await rollOptionViews(ctx, sheetSources(holder).sources, event.roll, event.meta, () => ({ actor: holder.name })))
      .filter(view => view.name === 'Forest Sprites benefits');
    expect(views.map(view => [view.text, view.value])).toEqual([['Forest Sprite nearby', 3]]);
    const src = sourceOf(holder, source => source.name === 'Forest Sprites benefits');
    expect(src.applier).toBe(CASTER);
    const { result, before, sources } = await run(holder, src, 'option-sprite-attack', {}, { roll: event.roll });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.pools?.[sourcePoolKey(CASTER, 'sprites')]).toBe(1);
    // The roll owner folds the bonus into the roll and commits the option's other operations (FOLDED_OPERATIONS stay with the roll).
    const committed = { ...result, operations: result.operations.filter(op => !FOLDED_OPERATIONS.has(op.type)) };
    const request = buildBatch(before, committed, { actor: 'self', actors: { self: ALLY }, source: src, sources, rule: 'option-sprite-attack' });
    expect(JSON.stringify(request.operations)).toContain(`"pool":"${sourcePoolKey(CASTER, 'sprites')}"`);
    const caster = cardHolder('forest-sprites');
    caster.resources = { sprites: 2 };
    SCENARIOS.push({ name: 'spend a sprite on an attack', actor: ALLY, start: { [CASTER]: caster, [ALLY]: holder }, request });
  });
});

describe('Invisibility', () => {
  const castEvent = () => ({ roll: rollEventData(rollEventContext({ kind: 'action', tags: ['action', 'spellcast', 'card:Invisibility'] }),
    { total: 14, duality: { hope: 8, fear: 6 } }) });

  it('casts on a chosen character: the caster\'s tokens are its Spellcast total and the effect binds them', async () => {
    const c = cardHolder('invisibility');
    const ally = bare('Ally');
    const src = sourceOf(c, source => source.name === 'Invisibility');
    const allySnapshot = sheetContext(ally, { sources: [] }).state.actors.self;
    const { result, before, sources } = await run(c, src, 'trigger-cast', { targets: [ALLY] }, castEvent(),
      { [ALLY]: { ...allySnapshot, id: ALLY, name: 'Ally' } });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const spellcast = Math.max(0, sheetContext(c, { sources }).state.actors.self.stats.spellcast);
    // Stress 1, resources.invisibility = the Spellcast total, the effect on the target.
    expect(result.state.actors.self.tracks.stress.marked).toBe(1);
    expect(result.state.pools?.invisibility).toBe(spellcast);
    expect(result.state.actors[ALLY].effects.map(effect => effect.key)).toEqual(['Invisibility']);
    expect(result.reports).toContain(`Prepared ${spellcast} Invisibility tokens on the caster's card.`);
    const request = buildBatch(before, result, { actor: 'self', actors: { self: CASTER, [ALLY]: ALLY }, source: src, sources, rule: 'trigger-cast' });
    SCENARIOS.push({ name: 'cast Invisibility on an ally', actor: CASTER, start: { [CASTER]: c, [ALLY]: ally }, request, spellcast });
  });

  it('the recipient spends one of the caster\'s tokens on an action roll, never a reaction, and the effect ends with the last', async () => {
    const effect = applied(automationOf('domain-cards', 'invisibility'))[0];
    const { duration, ...definition } = structuredClone(effect);
    const holder = bare('Ally');
    holder.effects.push({ ...definition, id: 'invisible', until: duration, source: 'Invisibility', sourceActorId: CASTER, sourceKey: 'card-1', params: {} } as never);
    holder.resources = { [sourcePoolKey(CASTER, 'invisibility')]: 1 };
    expect(syncAutomationState(holder)).toBeUndefined();
    const sources = sheetSources(holder).sources;
    const ctx = sheetContext(holder, { sources });
    const offered = async (tags: string[]) => {
      const event = sheetRollEvent(holder, { tags });
      return (await rollOptionViews(ctx, sources, event.roll, event.meta, () => ({ actor: holder.name }))).filter(view => view.name === 'Invisibility');
    };
    expect((await offered(['action', 'trait:Agility'])).map(view => [view.text, view.checked])).toEqual([['Spend an Invisibility token on this action roll', true]]);
    expect(await offered(['reaction', 'trait:Agility'])).toEqual([]);
    const src = sources.find(source => source.name === 'Invisibility')!;
    const event = sheetRollEvent(holder, { tags: ['action', 'trait:Agility'] });
    const { result, before } = await run(holder, src, 'option-spend-token', {}, { roll: event.roll });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.pools?.[sourcePoolKey(CASTER, 'invisibility')]).toBe(0);
    const committed = { ...result, operations: result.operations.filter(op => !FOLDED_OPERATIONS.has(op.type)) };
    const request = buildBatch(before, committed, { actor: 'self', actors: { self: ALLY }, source: src, sources, rule: 'option-spend-token' });
    const caster = cardHolder('invisibility');
    caster.resources = { invisibility: 1 };
    SCENARIOS.push({ name: 'spend the last Invisibility token', actor: ALLY, start: { [CASTER]: caster, [ALLY]: structuredClone(holder) }, request });
    // The effect lasts while the mirrored pool holds a token.
    syncEffectDependencies(holder);
    expect(holder.effects.map(item => item.name)).toEqual(['Invisibility']);
    holder.resources = { [sourcePoolKey(CASTER, 'invisibility')]: 0 };
    syncEffectDependencies(holder);
    expect(holder.effects).toEqual([]);
    expect(isSourcePoolKey(sourcePoolKey(CASTER, 'invisibility'))).toBe(true);
  });

  it('pins the batches the host replays (z1-witch-linked.json)', () => {
    expect(SCENARIOS.map(item => item.name)).toEqual(['imbue the Enchanted Talisman', 'cast Lifeblood Talisman', 'recast Lifeblood Talisman', 'spend a sprite on an attack', 'cast Invisibility on an ally',
      'spend the last Invisibility token']);
    const pinned = JSON.parse(JSON.stringify(SCENARIOS));
    if (process.env.UPDATE_WITCH_ITEMS_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(pinned, null, 1)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(pinned);
  });
});
