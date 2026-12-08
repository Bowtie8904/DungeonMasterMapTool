// Item and linked sources: a talisman grant reaches the holder of a transferable item the host creates (`Effect.linked {to:
// "itemHolder", item}`), a party grant reaches every party sheet, and every recipient spends the caster's token pool through a
// binding of the applying character's pool (`bindPool {actor: "source"}`), whose mirror (`source:<caster>:<pool>`) the host keeps
// and settles (`LinkedGrants`); a targeted effect's recipient spends the caster's pool in its roll. Built from the test entries
// Test Token Talisman, Test Life Talisman, Test Sprite Swarm and Test Vanishing (the host tests WitchItemsAndLinkedPoolsTest and
// OffLoadoutPoolsTest apply batches of the same entries); the batches are pinned in witch-linked-items.json.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { testCatalog, testEntry } from '../test-support/test-catalogs';
import { syncAutomationState } from '../daggerheart/automation-state';
import { availableMitigations, applyDamage, computeDamage, type DamageInput } from '../daggerheart/damage';
import { emptyCharacter, normalizeSheet, type CharacterSheet } from '../daggerheart/data';
import { updateCharacterAutomation } from '../daggerheart/persist';
import { syncEffectDependencies } from '../daggerheart/engine';
import { sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { buildBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { rollEventContext, rollEventData } from './roll-event';
import { isSourcePoolKey, runRule, sourcePoolKey, sourcePoolLabel, type RuntimeSource, dieByDie } from './runtime';
import type { Automation, Effect, Step } from './schema';
import { FOLDED_OPERATIONS, rollOptionViews, ruleBlocker } from '../daggerheart/automation/surfaces';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/witch-linked-items.json', import.meta.url));
const CASTER = 'pc-1';
const ALLY = 'pc-2';
/** The creator of the copies a holder gets. */
const CREATOR = 'creator';
const TALISMAN = 'test-token-talisman-card';
const LIFE = 'test-life-talisman-card';
const SPRITES = 'test-sprite-swarm-card';
const VANISHING = 'test-vanishing-card';

type Entry = { id: string; name: string; automation: Automation; domain: string; level: number; cardType: string; recall: number; text?: string };
const card = (id: string): Entry => structuredClone(testEntry<Entry>('domain-cards', id));
const nameOf = (id: string): string => card(id).name;

function bare(name: string): CharacterSheet {
  const c = emptyCharacter(name);
  c.mancer = { done: true };
  c.traits = c.traits.map(trait => ({ ...trait, mod: 1, spellcast: trait.name === 'Instinct' }));
  c.resources = {}; c.level = 3; c.evasion = 12;
  c.hp.on = 0; c.hp.slots = 6; c.stress.on = 0; c.stress.slots = 6; c.hope.on = 4; c.hope.slots = 6; c.armorTrack.on = 0; c.armorTrack.slots = 3;
  c.scars = 0; c.permanentHp = 0;
  return c;
}

/** A character with the test domain card in its loadout. */
function cardHolder(id: string): CharacterSheet {
  const c = bare('Caster');
  const e = card(id);
  c.loadout.push({ name: e.name, domain: e.domain, level: e.level, type: e.cardType as 'Spell', recall: e.recall, text: e.text ?? '',
    automation: e.automation as never });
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
    rollDice: dieByDie(() => 8), createId: () => `${prefix}-${ids++}`,
    interactions: {
      selectTargets: (request: { candidates: { id: string }[] }) => (answers.targets ?? []).filter(id => request.candidates.some(item => item.id === id)),
      requestAmount: () => amounts.shift() ?? 1,
    } };
  const before = structuredClone(ctx.state);
  const result = await runRule(ctx, src, rule, event);
  return { ctx, before, result, sources };
}

/** The steps of an automation, depth first. */
function stepsOf(automation: Automation): Step[] {
  const out: Step[] = [];
  const walk = (steps: readonly Step[]) => steps.forEach(step => {
    out.push(step);
    if (step.type === 'branch') { walk(step.then); walk(step.else ?? []); }
    if (step.type === 'forEach') walk(step.steps);
  });
  for (const rule of automation.rules) walk(rule.steps);
  return out;
}

/** The effect a test card applies. */
const grantOf = (id: string): Effect => {
  const step = stepsOf(card(id).automation).find(item => item.type === 'applyEffect');
  if (step?.type !== 'applyEffect') throw new Error(`${id} applies no effect`);
  return step.effect;
};
/** The effect a recipient gets from a test card: the linked effect, or the applied effect itself. */
const received = (id: string): Effect => (grantOf(id).linked?.effect as Effect | undefined) ?? grantOf(id);
/** The option text of a recipient's rule. */
const optionText = (id: string, rule: string): string =>
  (received(id).automation!.rules.find(item => item.id === rule)!.texts as { option: string }).option;
/** A card's report text with its values filled in. */
const reportOf = (id: string, values: Record<string, number> = {}): string => {
  const report = stepsOf(card(id).automation).find(step => step.type === 'report') as { text: string };
  return report.text.replace(/\{(\w+)\}/g, (_, key: string) => String(values[key]));
};
/** The recipient's pool binding (its first rule's first step). */
const binding = (effect: Effect) => effect.automation!.rules[0].steps[0];
/** The pool a recipient's binding reaches. */
const poolOf = (id: string): string => (binding(received(id)) as { pool: string }).pool;

/** A recipient's copy of a grant, as LinkedGrants stores it (the instance fields plus linkedFrom). */
function linkedCopy(grant: Effect, holder: string, grantId: string, sourceKey: string, source: string): CharacterSheet['effects'][number] {
  const { duration, ...definition } = structuredClone(grant.linked!.effect);
  return { ...definition, id: `linked-${holder}:${grantId}`, until: duration, source, sourceActorId: holder, sourceKey, params: {},
    linkedFrom: `${holder}:${grantId}` } as never;
}

/** The holder of a copy (mirror `source:<creator>:<pool>`) holding `tokens`. */
function holdingCopy(copy: CharacterSheet['effects'][number], pool: string | undefined, tokens: number): CharacterSheet {
  const v2 = bare('Holder');
  v2.effects.push(copy);
  if (pool) v2.resources = { [sourcePoolKey(CREATOR, pool)]: tokens };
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

describe('Item and linked sources', () => {
  it('gives the item-held kinds their item and the mirrored kinds a binding of the applying character\'s pool', () => {
    for (const id of [TALISMAN, LIFE]) expect(grantOf(id).linked, id).toMatchObject({ to: 'itemHolder', item: { name: nameOf(id) } });
    const sprites = grantOf(SPRITES);
    expect(sprites.linked).toMatchObject({ to: 'party' });
    expect(sprites.linked!.item).toBeUndefined();
    for (const id of [TALISMAN, SPRITES, VANISHING]) {
      expect(binding(received(id)), id).toMatchObject({ type: 'bindPool', actor: 'source', access: 'write' });
    }
  });
});

describe('Token and life talismans', () => {
  it('imbues the talisman: Hope from 1 to the Hope held, the token pool and the grant', async () => {
    const c = cardHolder(TALISMAN);
    const src = sourceOf(c, source => source.name === nameOf(TALISMAN));
    const { result, before, sources } = await run(c, src, 'action-use', { amounts: [3] });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    // 3 Hope paid, the token pool = 3, the grant marker, once per rest, one report line.
    expect(result.state.actors.self.tracks.hope.current).toBe(1);
    expect(result.state.pools?.[poolOf(TALISMAN)]).toBe(3);
    expect(result.state.sources[src.key].counters?.source).toMatchObject({ used: 1, per: 'rest' });
    expect(result.state.actors.self.effects.map(effect => effect.key)).toEqual([grantOf(TALISMAN).key]);
    expect(result.reports).toContain(reportOf(TALISMAN, { amount: 3 }));
    const request = buildBatch(before, result, { actor: 'self', actors: { self: CASTER }, source: src, sources, rule: 'action-use' });
    SCENARIOS.push({ name: 'imbue the token talisman', actor: CASTER, start: { [CASTER]: c }, request });
    // Blocked below 1 Hope, with the Hope amount's own unavailable text.
    const broke = cardHolder(TALISMAN);
    broke.hope.on = 0;
    const brokeSource = sourceOf(broke, source => source.name === nameOf(TALISMAN));
    const imbue = brokeSource.automation.rules.find(rule => rule.id === 'action-use')!;
    const asked = imbue.steps.find(step => step.type === 'requestAmount') as { unavailable?: string };
    expect(await ruleBlocker(sheetContext(broke, { sources: sheetSources(broke).sources }), brokeSource, imbue)).toBe(asked.unavailable);
  });

  it('casts the life talisman for one marked HP and a grant that lasts while the caster has marked HP', async () => {
    const c = cardHolder(LIFE);
    const src = sourceOf(c, source => source.name === nameOf(LIFE));
    const { result, before, sources } = await run(c, src, 'action-use', {}, undefined, {}, 'life-1');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.actors.self.tracks.hp.marked).toBe(1);
    expect(result.state.actors.self.effects.map(effect => effect.key)).toEqual([grantOf(LIFE).key]);
    expect(result.reports).toContain(reportOf(LIFE));
    const first = buildBatch(before, result, { actor: 'self', actors: { self: CASTER }, source: src, sources, rule: 'action-use' });
    SCENARIOS.push({ name: 'cast the life talisman', actor: CASTER, start: { [CASTER]: structuredClone(c) }, request: first });
    // A second cast marks another HP and replaces the grant, so its item goes too.
    const op = first.operations.find(item => item.type === 'applyEffect') as unknown as { id: string; effect: Effect; params: object };
    const { duration, ...definition } = structuredClone(op.effect);
    c.hp.on = 1;
    c.effects.push({ ...definition, id: op.id, until: duration, source: nameOf(LIFE), sourceActorId: CASTER, sourceKey: src.key, params: {} } as never);
    const again = await run(c, src, 'action-use', {}, undefined, {}, 'life-2');
    if (again.result.status !== 'completed') throw new Error(JSON.stringify(again.result));
    expect(again.result.state.actors.self.tracks.hp.marked).toBe(2);
    expect(again.result.state.actors.self.effects.map(effect => effect.id)).toEqual(['life-2-0']);
    const second = buildBatch(again.before, again.result, { actor: 'self', actors: { self: CASTER }, source: src, sources: again.sources, rule: 'action-use' });
    SCENARIOS.push({ name: 'recast the life talisman', actor: CASTER, request: second });
  });

  it('the talisman\'s holder spends the creator\'s tokens through the mirror', () => {
    const grant = grantOf(TALISMAN);
    const pool = poolOf(TALISMAN);
    const label = optionText(TALISMAN, 'mitigation-protect');
    const c = holdingCopy(linkedCopy(grant, CREATOR, 'act', 'card-1', nameOf(TALISMAN)), pool, 3);
    const out = damage(c, label, { damage: 14, type: 'physical', armor: false, quantities: { q: 2 } });
    expect(out.result.error).toBeNull();
    expect([out.result.hp, out.result.costs[sourcePoolKey(CREATOR, pool)], c.hp.on]).toEqual([2, 2, 2]);
    expect(c.resources![sourcePoolKey(CREATOR, pool)]).toBe(1);
    // The cost is named by the binding's label (the holder has no definition of the creator's pool).
    expect(sourcePoolLabel(sheetSources(c).sources, sourcePoolKey(CREATOR, pool))).toBe((binding(received(TALISMAN)) as { label: string }).label);
    // Without the creator's tokens the option is not affordable.
    const empty = holdingCopy(linkedCopy(grant, CREATOR, 'act', 'card-1', nameOf(TALISMAN)), pool, 0);
    expect(damage(empty, label, { damage: 14, type: 'physical', armor: false, quantities: { q: 1 } }).result.error).toBeTruthy();
  });

  it('the life talisman\'s holder spends a Hope to mark one fewer HP when marking 2 or more', () => {
    const grant = grantOf(LIFE);
    for (const [amount, hp] of [[5, 1], [14, 3]] as const) {
      const c = holdingCopy(linkedCopy(grant, CREATOR, 'act', 'card-1', nameOf(LIFE)), undefined, 0);
      const out = damage(c, optionText(LIFE, 'mitigation-protect'), { damage: amount, type: 'physical', armor: false });
      expect([out.result.hp, out.result.error, c.hp.on, c.hope.on], `${amount}`).toEqual([hp, null, hp, 3]);
    }
  });
});

describe('The linked item on load', () => {
  it('loading, normalizing and refreshing a sheet leaves the host-owned item row (marker, name, quantity) as stored', () => {
    const files = ['classes', 'domain-cards', 'items', 'consumables', 'weapons', 'armor', 'ancestries', 'communities', 'transformations'].map(name => testCatalog(name));
    // A catalog item of the row's name has automation; the row never takes it.
    for (const name of ['Test Linked Grant Item']) {
      expect(files.flatMap(file => file.entries).find(item => item.name === name)?.automation).toBeDefined();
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

describe('A party-linked pool', () => {
  it('a recipient of the sprites spends one of the caster\'s sprites on an attack bonus or an extra Armor Slot', async () => {
    const grant = grantOf(SPRITES);
    const pool = poolOf(SPRITES);
    const benefits = received(SPRITES).name;
    const copy = linkedCopy(grant, CASTER, 'sprites-grant', 'card-1', nameOf(SPRITES));
    const holder = holdingCopy(copy, pool, 2);
    // Armor: the extra slot costs a sprite.
    const armorSheet = structuredClone(holder);
    const armor = damage(armorSheet, optionText(SPRITES, 'mitigation-sprite-armor'), { damage: 8, type: 'physical', armor: true });
    expect([armor.result.armorUsed, armor.result.hp]).toEqual([2, 1]);
    // The attack bonus: offered on attack rolls only, +3, one sprite through the holder's roll batch.
    holder.resources = { [sourcePoolKey(CASTER, pool)]: 2 };
    const ctx = sheetContext(holder, { sources: sheetSources(holder).sources });
    const event = sheetRollEvent(holder, { tags: ['attack', 'action', 'trait:Agility'] });
    const views = (await rollOptionViews(ctx, sheetSources(holder).sources, event.roll, event.meta, () => ({ actor: holder.name })))
      .filter(view => view.name === benefits);
    expect(views.map(view => [view.text, view.value])).toEqual([[optionText(SPRITES, 'option-sprite-attack'), 3]]);
    const src = sourceOf(holder, source => source.name === benefits);
    expect(src.applier).toBe(CASTER);
    const { result, before, sources } = await run(holder, src, 'option-sprite-attack', {}, { roll: event.roll });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.pools?.[sourcePoolKey(CASTER, pool)]).toBe(1);
    // The roll owner folds the bonus into the roll and commits the option's other operations (FOLDED_OPERATIONS stay with the roll).
    const committed = { ...result, operations: result.operations.filter(op => !FOLDED_OPERATIONS.has(op.type)) };
    const request = buildBatch(before, committed, { actor: 'self', actors: { self: ALLY }, source: src, sources, rule: 'option-sprite-attack' });
    expect(JSON.stringify(request.operations)).toContain(`"pool":"${sourcePoolKey(CASTER, pool)}"`);
    const caster = cardHolder(SPRITES);
    caster.resources = { [pool]: 2 };
    SCENARIOS.push({ name: 'spend a sprite on an attack', actor: ALLY, start: { [CASTER]: caster, [ALLY]: holder }, request });
  });
});

describe('A targeted effect spending the caster\'s pool', () => {
  const castEvent = () => ({ roll: rollEventData(rollEventContext({ kind: 'action', tags: ['action', 'spellcast', `card:${nameOf(VANISHING)}`] }),
    { total: 14, duality: { hope: 8, fear: 6 } }) });

  it('casts on a chosen character: the caster\'s tokens are its Spellcast total and the effect binds them', async () => {
    const c = cardHolder(VANISHING);
    const ally = bare('Ally');
    const src = sourceOf(c, source => source.name === nameOf(VANISHING));
    const allySnapshot = sheetContext(ally, { sources: [] }).state.actors.self;
    const { result, before, sources } = await run(c, src, 'trigger-cast', { targets: [ALLY] }, castEvent(),
      { [ALLY]: { ...allySnapshot, id: ALLY, name: 'Ally' } });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const spellcast = Math.max(0, sheetContext(c, { sources }).state.actors.self.stats.spellcast);
    // Stress 1, the token pool = the Spellcast total, the effect on the target.
    expect(result.state.actors.self.tracks.stress.marked).toBe(1);
    expect(result.state.pools?.[poolOf(VANISHING)]).toBe(spellcast);
    expect(result.state.actors[ALLY].effects.map(effect => effect.key)).toEqual([grantOf(VANISHING).key]);
    expect(result.reports).toContain(reportOf(VANISHING, { tokens: spellcast }));
    const request = buildBatch(before, result, { actor: 'self', actors: { self: CASTER, [ALLY]: ALLY }, source: src, sources, rule: 'trigger-cast' });
    SCENARIOS.push({ name: 'cast the vanishing card on an ally', actor: CASTER, start: { [CASTER]: c, [ALLY]: ally }, request, spellcast });
  });

  it('the recipient spends one of the caster\'s tokens on an action roll, never a reaction, and the effect ends with the last', async () => {
    const effect = grantOf(VANISHING);
    const pool = poolOf(VANISHING);
    const { duration, ...definition } = structuredClone(effect);
    const holder = bare('Ally');
    holder.effects.push({ ...definition, id: 'vanished', until: duration, source: nameOf(VANISHING), sourceActorId: CASTER, sourceKey: 'card-1', params: {} } as never);
    holder.resources = { [sourcePoolKey(CASTER, pool)]: 1 };
    expect(syncAutomationState(holder)).toBeUndefined();
    const sources = sheetSources(holder).sources;
    const ctx = sheetContext(holder, { sources });
    const offered = async (tags: string[]) => {
      const event = sheetRollEvent(holder, { tags });
      return (await rollOptionViews(ctx, sources, event.roll, event.meta, () => ({ actor: holder.name }))).filter(view => view.name === effect.name);
    };
    expect((await offered(['action', 'trait:Agility'])).map(view => [view.text, view.checked])).toEqual([[optionText(VANISHING, 'option-spend-token'), true]]);
    expect(await offered(['reaction', 'trait:Agility'])).toEqual([]);
    const src = sources.find(source => source.name === effect.name)!;
    const event = sheetRollEvent(holder, { tags: ['action', 'trait:Agility'] });
    const { result, before } = await run(holder, src, 'option-spend-token', {}, { roll: event.roll });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.pools?.[sourcePoolKey(CASTER, pool)]).toBe(0);
    const committed = { ...result, operations: result.operations.filter(op => !FOLDED_OPERATIONS.has(op.type)) };
    const request = buildBatch(before, committed, { actor: 'self', actors: { self: ALLY }, source: src, sources, rule: 'option-spend-token' });
    const caster = cardHolder(VANISHING);
    caster.resources = { [pool]: 1 };
    SCENARIOS.push({ name: 'spend the last vanishing token', actor: ALLY, start: { [CASTER]: caster, [ALLY]: structuredClone(holder) }, request });
    // The effect lasts while the mirrored pool holds a token.
    syncEffectDependencies(holder);
    expect(holder.effects.map(item => item.name)).toEqual([effect.name]);
    holder.resources = { [sourcePoolKey(CASTER, pool)]: 0 };
    syncEffectDependencies(holder);
    expect(holder.effects).toEqual([]);
    expect(isSourcePoolKey(sourcePoolKey(CASTER, pool))).toBe(true);
  });

  it('pins the batches (witch-linked-items.json)', () => {
    expect(SCENARIOS.map(item => item.name)).toEqual(['imbue the token talisman', 'cast the life talisman', 'recast the life talisman',
      'spend a sprite on an attack', 'cast the vanishing card on an ally', 'spend the last vanishing token']);
    const pinned = JSON.parse(JSON.stringify(SCENARIOS));
    if (process.env.UPDATE_WITCH_ITEMS_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(pinned, null, 1)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(pinned);
  });
});
