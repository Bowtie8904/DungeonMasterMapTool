// Task Z4: the remaining entries this batch converts, each compared with v1 on live v2 sheets (v1's engine was retired in task M2;
// its results are restated here, e.g. `v1Overflow`).
// - Reservoir Plate (`overflowHope` -> an `armor.cleared` rule): every Armor clear (the code-owned damage rewards, rest repair and
//   v1 actions through `armorOverflowHope`, and the v2 runtime's `change clear`) gains the Hope and reports v1's line.
// - Valorstone (an attachment's mitigation): the v2 attachment's rules merge into the featureless armor, whose damage dialog then
//   offers Resilient and resolves it exactly like v1's merged option.
// - Hideous Retribution (`incomingDamage` -> action trigger `offer: "allyDamage"`): see also domain-card-view.test.ts and
//   rollbuttons.test.ts for the chat card and the reaction roll; here the conversion and the damage rule's batch.
// The runtime's batches are pinned in `z4-batches.json`, which `AutomationBatchZ4Test` replays on the host.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { buildBatch } from '../automation-v2/batch';
import { convertV1Automation, convertV1Catalog } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { runRule, type Interactions } from '../automation-v2/runtime';
import { FOLDED_OPERATIONS } from '../automation-v2/surfaces';
import type { Automation as V2Automation } from '../automation-v2/schema';
import { validateCatalog } from '../automation-v2/validate';
import type { RollMessage } from '../protocol';
import { attachBlocker, attachItem, attachmentDef, detachItem } from './attachments';
import { syncAutomationState } from './automation-state';
import { mockCharacter, type CharacterSheet, type InventoryItem } from './data';
import { applyDamage, availableMitigations, computeDamage } from './damage';
import { armorOverflowHope, syncResources } from './engine';
import { availableMoves, resolveRest } from './rest';
import { postedRoll, requestedRollTags } from './v2-sheet';
import type { Automation } from '../automation-v2/v1-types';

type Holder = { id: string; name: string; feature?: { name: string; text: string }; text?: string; automation?: Automation };
const entryOf = (text: string, id: string): Holder => structuredClone((JSON.parse(text).entries as Holder[]).find(entry => entry.id === id)!);
const BATCHES = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/z4-batches.json', import.meta.url));

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

/** One seeded face per die, so both versions roll the same faces in the same order. */
function dice(seed: number) {
  const next = random(seed);
  return (expr: string) => {
    const match = /^(\d*)d(\d+)([+-]\d+)?$/.exec(expr.trim());
    if (!match) throw new Error(`Unexpected dice ${expr}`);
    let total = Number(match[3] ?? 0);
    for (let i = 0; i < Number(match[1] || 1); i++) total += 1 + next(Number(match[2]));
    return total;
  };
}

function baseSheet(next: (n: number) => number): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeArmor = undefined; c.activeWeapons = []; c.carriedArmor = [];
  c.level = 1 + next(10);
  c.hp.slots = 6; c.hp.on = next(4);
  c.stress.slots = 6; c.stress.on = next(7);
  c.hope.slots = 6; c.hope.on = next(7);
  c.armorTrack.slots = 1 + next(6); c.armorTrack.on = next(c.armorTrack.slots + 1);
  return c;
}

const state = (c: CharacterSheet) => ({ hp: c.hp.on, stress: c.stress.on, hope: c.hope.on, armor: c.armorTrack.on });

/** v1's `armorOverflowHope` for Reservoir Plate (`overflowHope: 1`, its feature Overflowing), retired in task M2. */
function v1Overflow(c: CharacterSheet, requested: number, cleared: number): string | null {
  if (requested <= cleared) return null;
  const gained = Math.min(1, Math.max(0, c.hope.slots - c.hope.on));
  c.hope.on += gained;
  return `Overflowing: gained ${gained} Hope.`;
}

describe('Z4 Reservoir Plate: overflowHope is an armor.cleared rule run by every Armor clear', () => {
  const v1 = entryOf(v1CatalogText('armor'), 'reservoir-plate');
  const live = entryOf(liveCatalogText('armor'), 'reservoir-plate');
  const wear = (c: CharacterSheet, entry: Holder) => {
    c.activeArmor = { name: entry.name, score: 6, major: 15, severe: 35, tier: 4, feature: entry.feature, automation: structuredClone(entry.automation) } as never;
    expect(syncAutomationState(c)).toBeUndefined();
  };

  it('converts to an armor.cleared rule that only armor may hold, with literal track changes only', () => {
    // Task TX3a: its label, the armor's name as its run was named before labels were required.
    expect(live.automation).toEqual({ rules: [{ id: 'overflow-hope', label: 'Reservoir Plate', trigger: { type: 'event', event: 'armor.cleared' },
      condition: { expr: 'event.armor.requested > event.armor.cleared' },
      steps: [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1 }] }] });
    const catalog = (category: string, steps: unknown[]) => () => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category,
      entries: [{ id: 'x', name: 'X', automation: { rules: [{ id: 'a', label: 'A', trigger: { type: 'event', event: 'armor.cleared' }, steps }] } }] } as never);
    expect(catalog('armor', [{ type: 'change', resource: { track: 'stress' }, operation: 'clear', amount: 1 }])).not.toThrow();
    // An Armor change would clear Armor again (and the host reads the rule on the sheet before the clear), so it is refused.
    expect(catalog('armor', [{ type: 'change', resource: { track: 'armor' }, operation: 'clear', amount: 1 }])).toThrow(/would clear Armor again/);
    expect(catalog('domain-cards', [])).toThrow(/runs only from armor/);
    expect(catalog('armor', [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1, as: 'gained' }])).toThrow(/literal changes/);
    expect(() => convertV1Automation({ overflowHope: -1 }, 'armor', '/automation')).toThrow(CatalogValidationError);
    expect(convertV1Automation({ overflowHope: 0 }, 'armor', '/automation')).toEqual({ rules: [] });
  });

  it('gains the Hope and reports v1\'s line on every code-owned Armor clear (armorOverflowHope)', () => {
    let gained = 0;
    for (let run = 0; run < 400; run++) {
      const [c1, c2] = [v1, live].map(entry => { const c = baseSheet(random(100 + run)); wear(c, entry); return c; });
      const next = random(7000 + run);
      const requested = next(5);
      const cleared = Math.min(requested, c1.armorTrack.on, next(5));
      const one = v1Overflow(c1, requested, cleared), two = armorOverflowHope(c2, requested, cleared);
      expect(two, `run ${run}`).toBe(one);
      expect(state(c2), `run ${run}`).toEqual(state(c1));
      if (one) gained++;
    }
    expect(gained).toBeGreaterThan(25);
  });

  it('names an Armor-clear rule that cannot run instead of dropping it', () => {
    const c = baseSheet(random(1));
    c.hope.on = 2;
    // A v2 armor row without an instance ID (never synced) is not a runnable source.
    c.activeArmor = { name: live.name, score: 6, major: 15, severe: 35, tier: 4, feature: live.feature, automation: structuredClone(live.automation) } as never;
    expect(armorOverflowHope(c, 3, 1)).toMatch(/^Overflowing: its Armor-clear rule did not run \(.*instance ID/);
    expect(c.hope.on).toBe(2);
  });

  // v1 actions (and their Armor clears) were retired in task M2; the v2 runtime's clear is covered below.
  it('applies on rest repair like v1', () => {
    let gained = 0;
    for (let run = 0; run < 60; run++) {
      // The first sheet wears the v1 armor, whose overflowHope nothing reads any more; v1's rest then ran armorOverflowHope on the
      // repair it requested.
      const sheets = [v1, live].map(entry => { const c = baseSheet(random(300 + run)); wear(c, entry); return c; });
      const armor = sheets[0].armorTrack.on;
      const results = sheets.map(c => resolveRest(c, 'short', [{ move: availableMoves(c, 'short').find(move => move.id === 'repair')!.id }], {}, dice(40 + run)));
      const requested = Number(/= (\d+)\)$/.exec(results[0].lines[0])![1]);
      const line = v1Overflow(sheets[0], requested, armor - sheets[0].armorTrack.on);
      expect(results[1].lines, `rest ${run}`).toEqual([...results[0].lines, ...line ? [line] : []]);
      expect(state(sheets[1])).toEqual(state(sheets[0]));
      if (line) gained++;
    }
    expect(gained).toBeGreaterThan(5);
  });

  it('applies on the Armor clear of a damage reward (Valor-Touched) like v1', () => {
    const card = (automation: unknown, name = 'Valor-Touched') => ({ level: 1, domain: 'Valor', type: 'Ability', name, text: '', recall: 0,
      ...automation !== undefined && { automation } }) as never;
    // v1's damage rewards were retired (task M2): the reward's requested clear of 1 overflows, as v1's, only on an unmarked track.
    let overflowed = 0;
    for (let run = 0; run < 120; run++) {
      const c = baseSheet(random(900 + run));
      c.loadout.push(card(entryOf(liveCatalogText('domain-cards'), 'valor-touched').automation));
      for (let i = 1; i <= 3; i++) c.loadout.push(card(undefined, `Valor card ${i}`));
      wear(c, live);
      syncResources(c);
      const before = state(c);
      const r = computeDamage(c, availableMitigations(c), { damage: 1 + run % 20, type: 'physical', armor: false, selected: new Set() }, () => 1);
      const report = String(r.error ?? applyDamage(c, r, 'physical', () => 1));
      const line = /Overflowing: gained (\d) Hope\./.exec(report);
      if (line) {
        expect([before.armor, report.includes('Valor-Touched: cleared'), c.hope.on], `run ${run}`)
          .toEqual([0, true, before.hope + Math.min(1, c.hope.slots - before.hope)]);
        expect(Number(line[1]), `run ${run}`).toBe(Math.min(1, c.hope.slots - before.hope));
        overflowed++;
      } else expect(c.hope.on, `run ${run}`).toBe(before.hope);
    }
    expect(overflowed).toBeGreaterThan(5);
  });

  /** A v2 action of a feature clearing Armor, run by the runtime on a sheet wearing the live armor. */
  async function runtimeClear(seed: number, amount: number) {
    const mend = { id: 'mend', label: 'Mend', steps: [{ op: 'clear' as const, resource: 'armor' as const, amount }] };
    // v1's action (retired in task M2): clear what is marked, then armorOverflowHope on the requested amount.
    const c1 = baseSheet(random(seed));
    const cleared = Math.min(amount, c1.armorTrack.on);
    c1.armorTrack.on -= cleared;
    const overflow = v1Overflow(c1, amount, cleared);
    const log = overflow ? [overflow] : [];
    const c = baseSheet(random(seed)); wear(c, live);
    c.features.push({ source: 'Test', name: 'Mend', text: '', automation: convertV1Automation({ actions: [mend] }, 'classes', '/automation') as never });
    expect(syncAutomationState(c)).toBeUndefined();
    const sources = sheetSources(c).sources;
    const source = sources.find(item => item.name === 'Mend')!;
    const ctx = sheetContext(c, { sources });
    const before = structuredClone(ctx.state);
    const result = await runRule(ctx, source, 'action-mend');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    return { c, c1, log, result, before, sources, source };
  }

  it('the v2 runtime\'s Armor clear stages the Hope gain and v1\'s line', async () => {
    let gained = 0;
    for (let run = 0; run < 80; run++) {
      const { c1, log, result } = await runtimeClear(500 + run, 1 + run % 4);
      const tracks = result.state.actors.self.tracks;
      expect({ hope: tracks.hope.current, armor: tracks.armor.marked }, `run ${run}`).toEqual({ hope: c1.hope.on, armor: c1.armorTrack.on });
      const line = log.find(entry => entry.startsWith('Overflowing:'));
      expect(result.reports.filter(entry => entry.startsWith('Overflowing:')), `run ${run}`).toEqual(line ? [line] : []);
      if (line) gained++;
    }
    expect(gained).toBeGreaterThan(10);
  });

  it('pins the batches the host replays (AutomationBatchZ4Test)', async () => {
    const scenarios = [];
    for (const [name, seed, amount] of [['over-clear gains Hope', 17, 4], ['exact clear gains nothing', 23, 0]] as const) {
      const { c, c1, result, before, sources, source } = await runtimeClear(seed, amount);
      const request = buildBatch(before, result, { actor: 'self', actors: { self: 'ACTOR' }, source, sources, rule: 'action-mend' });
      const start = structuredClone({ level: c.level, hp: c.hp, stress: c.stress, hope: c.hope, armorTrack: c.armorTrack,
        features: c.features, activeArmor: c.activeArmor, automationState: c.automationState });
      scenarios.push({ name, start, request, expected: { hope: c1.hope.on, armor: c1.armorTrack.on } });
    }
    scenarios.push(await hideousDamage(), await unleashCast());
    if (process.env.UPDATE_Z4_FIXTURE) writeFileSync(BATCHES, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(BATCHES, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});

/** Hideous Retribution's damage rule after a successful reaction: the batch that marks the Stress (v1's host marked 1). */
async function hideousDamage() {
  const card = entryOf(liveCatalogText('domain-cards'), 'hideous-retribution');
  const c = mockCharacter();
  c.loadout = [{ name: card.name, level: 2, domain: 'Dread', type: 'Spell', recall: 2, text: '', automation: card.automation } as never];
  c.vault = []; c.features = []; c.heritage = []; c.inventory = []; c.effects = []; c.stress.on = 0;
  expect(syncAutomationState(c)).toBeUndefined();
  const sources = sheetSources(c).sources;
  const source = sources.find(item => item.name === card.name)!;
  const ctx = { ...sheetContext(c, { sources }), interactions: { requestChatRoll: () => true } as Interactions };
  const before = structuredClone(ctx.state);
  const message: RollMessage = { id: 9001, ts: 90010, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Hideous Retribution reaction',
    expression: '2d12+30', rolls: [9, 4], total: 43, difficulty: 12, actorId: 'hero',
    source: 'reaction,spellcast,card:Hideous Retribution,featureAction:card:Hideous Retribution:reaction' };
  const result = await runRule(ctx, source, 'trigger-damage', { roll: postedRoll(c, message)!.roll });
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  // The sheet posts the chat roll itself and folds it out of the commit (`commitRun`), as for every requestChatRoll.
  const committed = { ...result, operations: result.operations.filter(op => !FOLDED_OPERATIONS.has(op.type)) };
  const request = buildBatch(before, committed, { actor: 'self', actors: { self: 'ACTOR' }, source, sources, rule: 'trigger-damage' });
  return { name: 'Hideous Retribution damage marks a Stress', start: structuredClone({ level: c.level, hp: c.hp, stress: c.stress,
    hope: c.hope, armorTrack: c.armorTrack, loadout: c.loadout, automationState: c.automationState }), request,
    expected: { stress: 1 } };
}

describe('Z4 Hideous Retribution: the incomingDamage selector is the action\'s allyDamage offer', () => {
  it('converts the reaction trigger into the action\'s offer and keeps the damage rule', () => {
    const live = entryOf(liveCatalogText('domain-cards'), 'hideous-retribution').automation as unknown as V2Automation;
    expect(live.rules.map(rule => rule.id)).toEqual(['action-reaction', 'trigger-damage']);
    // Task Z1: the live catalog leaves out an action trigger's default timing and visibility.
    expect(live.rules[0].trigger).toEqual({ type: 'action', offer: 'allyDamage' });
    const convert = (trigger: Record<string, unknown>, action: Record<string, unknown> = { id: 'react', label: 'React', actionRoll: { trait: 'spellcast', reaction: true } }) =>
      () => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [{ id: 'x', name: 'X',
        automation: { actions: [action], conditionalRollTriggers: [{ id: 'react', label: 'React', on: 'incomingDamage', audience: 'ally',
          actionRoll: { trait: 'spellcast', reaction: true }, ...trigger }] } }] });
    expect(convert({})).not.toThrow();
    // v1 never offers another audience or a trigger without actionRoll; it runs only the action of the same ID.
    expect(convert({ audience: 'any' })).toThrow(/audience/);
    expect(convert({ actionRoll: undefined })).toThrow(/actionRoll/);
    expect(convert({ id: 'other' })).toThrow(/sheet action "other"/);
    expect(convert({ label: 'Other text' })).toThrow(/titles/);
    expect(convert({ cost: { stress: 1 } })).toThrow(/Unsupported v1 field "cost"/);
  });

  it('marks the Stress after the posted reaction (the pinned batch)', async () => {
    const scenario = await hideousDamage();
    expect(scenario.request.operations.map(op => op.type)).toEqual(['spend']);
  });
});

const chaos = () => entryOf(liveCatalogText('domain-cards'), 'unleash-chaos');
function chaosSheet(tokens: number) {
  const live = chaos();
  const c = mockCharacter();
  c.loadout = [{ name: live.name, level: 1, domain: 'Arcana', type: 'Spell', recall: 1, text: '', automation: structuredClone(live.automation) } as never];
  c.vault = []; c.features = []; c.heritage = []; c.inventory = []; c.effects = []; c.usage = {};
  c.traits = c.traits.map(trait => trait.name === 'Instinct' ? { ...trait, mod: 3, spellcast: true } : { ...trait, spellcast: false });
  c.resources = { chaos: tokens };
  expect(syncAutomationState(c)).toBeUndefined();
  const sources = sheetSources(c).sources;
  return { c, sources, source: sources.find(item => item.name === live.name)! };
}
const cast = (tags: string[], success = true): RollMessage => ({ id: 9100, ts: 91000, fromId: 'me', from: 'Hero', kind: 'duality',
  label: 'Spellcast Roll', expression: '2d12+3', rolls: success ? [9, 4] : [2, 3], total: success ? 16 : 8, difficulty: 12, actorId: 'hero',
  source: ['action', 'featureAction:card:Unleash Chaos:cast', 'trait:Instinct', 'spellcast', 'card:Unleash Chaos', ...tags].join(',') });

/** Runs Unleash Chaos's cast with `tokens` on the card, spending `amount`; the requested roll is posted with its record. */
async function runCast(tokens: number, amount: number) {
  const { c, sources, source } = chaosSheet(tokens);
  const requests: Parameters<NonNullable<Interactions['requestRoll']>>[0][] = [];
  const ctx = { ...sheetContext(c, { sources }), interactions: { requestAmount: () => amount,
    requestRoll: request => { requests.push(request); return postedRoll(c, cast([`v2record:tokens:${amount}`]))!.roll; } } as Interactions };
  const before = structuredClone(ctx.state);
  return { c, sources, source, before, requests, result: await runRule(ctx, source, 'action-cast') };
}

/** Unleash Chaos's cast of 2 of 3 tokens: the batch the sheet commits after posting the roll (v1's host paid cost {chaos: 2}). */
async function unleashCast() {
  const { c, sources, source, before, result } = await runCast(3, 2);
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  const committed = { ...result, operations: result.operations.filter(op => !FOLDED_OPERATIONS.has(op.type)) };
  const request = buildBatch(before, committed, { actor: 'self', actors: { self: 'ACTOR' }, source, sources, rule: 'action-cast' });
  return { name: 'Unleash Chaos spends the cast tokens', start: structuredClone({ level: c.level, hp: c.hp, stress: c.stress, hope: c.hope,
    armorTrack: c.armorTrack, proficiency: c.proficiency, traits: c.traits, loadout: c.loadout, resources: c.resources,
    automationState: c.automationState }), request,
    expected: { pool: 'chaos', value: 1 } };
}

describe('Z4 Unleash Chaos: castTokens records the spent tokens on the cast roll (requestRoll.record)', () => {
  const v1 = entryOf(v1CatalogText('domain-cards'), 'unleash-chaos');

  it('asks the tokens like v1, spends them and tags the cast roll with them', async () => {
    const action = (v1.automation as { actions: Array<{ id: string; castTokens?: unknown }> }).actions.find(item => item.id === 'cast')!;
    expect(action.castTokens).toEqual({ resource: 'chaos', sides: 10 });
    for (const amount of [1, 2, 3]) {
      const { c, requests, result } = await runCast(3, amount);
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      // v1's host pays cost {chaos: amount} with the roll and stores spentTokens {amount} on it.
      expect(result.state.pools?.chaos).toBe(3 - amount);
      expect(requests).toHaveLength(1);
      expect(requests[0].record).toEqual({ tokens: amount });
      expect(requestedRollTags(c, requests[0])).toEqual(expect.arrayContaining(['action', 'spellcast', 'trait:Instinct',
        'featureAction:card:Unleash Chaos:cast', 'card:Unleash Chaos', `v2record:tokens:${amount}`]));
    }
    // v1 blocks the cast without tokens ("Not enough Unleash Chaos tokens") and refuses more tokens than the card holds.
    const empty = await runCast(0, 1);
    expect(empty.result).toMatchObject({ status: 'failed', diagnostics: [{ message: 'Not enough Unleash Chaos tokens' }] });
    expect((await runCast(2, 3)).result.status).toBe('failed');
  });

  it('rolls exactly the cast\'s recorded tokens as d10 magic damage on a success, like v1\'s host', async () => {
    for (const tokens of [1, 2, 3]) {
      const { c, sources, source } = chaosSheet(0);
      const asked: unknown[] = [];
      const ctx = { ...sheetContext(c, { sources }), interactions: { requestChatRoll: request => { asked.push(request); return true; } } as Interactions };
      const result = await runRule(ctx, source, 'trigger-damage', { roll: postedRoll(c, cast([`v2record:tokens:${tokens}`]))!.roll });
      expect(result.status).toBe('completed');
      // v1 (OnlineSessionServer): damage {dice: "<amount>d10", fixed: true, type: "magic"}, rolled by the host.
      expect(asked).toEqual([expect.objectContaining({ count: tokens, sides: 10, damage: 'magic' })]);
    }
    const { c, sources, source } = chaosSheet(0);
    const ctx = { ...sheetContext(c, { sources }), interactions: { requestChatRoll: () => true } as Interactions };
    // v1's host refuses a cast without spent tokens; a failed cast offers no damage.
    expect(await runRule(ctx, source, 'trigger-damage', { roll: postedRoll(c, cast([]))!.roll }))
      .toMatchObject({ status: 'failed', diagnostics: [{ message: 'This cast has no spent Chaos tokens.' }] });
    expect((await runRule(ctx, source, 'trigger-damage', { roll: postedRoll(c, cast(['v2record:tokens:2'], false))!.roll })).status).toBe('skipped');
  });

  it('commits the token spend and the requested roll (with its record) after the sheet posted it (the pinned batch)', async () => {
    const scenario = await unleashCast();
    expect(scenario.request.operations.map(op => op.type)).toEqual(['spend', 'requestRoll']);
    expect(JSON.stringify(scenario.request.operations[1])).toContain('v2record:tokens:2');
  });
});

describe('Z4 Valorstone: a v2 attachment carries its mitigation into the armor', () => {
  const v1 = entryOf(v1CatalogText('items'), 'valorstone');
  const live = entryOf(liveCatalogText('items'), 'valorstone');
  const stone = (entry: Holder): InventoryItem => ({ name: entry.name, qty: 1, type: 'item', automation: structuredClone(entry.automation) } as never);
  const leather = () => ({ name: 'Leather Armor', score: 3, major: 6, severe: 13, tier: 1 }) as CharacterSheet['activeArmor'];

  it('reads the v2 attach step like v1\'s attach field and refuses mixing formats or duplicate rules', () => {
    const def = attachmentDef(stone(live))!;
    expect({ to: def.to, requires: def.requires, feature: def.feature }).toEqual({ to: 'armor', requires: { noFeature: true },
      feature: (v1.automation as { attach: { feature: unknown } }).attach.feature });
    const gear = leather()!;
    expect(attachBlocker(gear, def)).toBeNull();
    expect(attachBlocker({ ...gear, automation: { modifiers: [{ stat: 'evasion', value: 1 }] } } as never, def)).toMatch(/different automation formats/);
    // An empty v1 block is no automation: the stone joins it and the armor's block becomes the stone's v2 block.
    for (const empty of [{}, { modifiers: [] }]) {
      const armor = { ...leather()!, automation: empty } as never as NonNullable<CharacterSheet['activeArmor']>;
      expect(attachBlocker(armor, def)).toBeNull();
      const c = baseSheet(random(4));
      c.activeArmor = armor;
      c.inventory = [stone(live)];
      attachItem(c, c.inventory[0], armor);
      expect(Object.keys(armor.automation!)).toEqual(['rules']);
    }
    expect(attachBlocker({ ...gear, automation: { rules: [{ id: 'mitigation-resilient', trigger: { type: 'passive' }, steps: [] }] } } as never, def))
      .toMatch(/"mitigation-resilient"/);
    // Attaching gives the featureless armor the feature and the v2 rules; detaching restores it and returns the stone.
    const c = baseSheet(random(3));
    c.activeArmor = leather();
    c.inventory = [stone(live)];
    attachItem(c, c.inventory[0], c.activeArmor!);
    expect(c.activeArmor!.feature?.name).toBe('Resilient');
    expect((c.activeArmor!.automation as unknown as V2Automation).rules.map(rule => rule.id)).toEqual(['mitigation-resilient']);
    detachItem(c, c.activeArmor!, 0);
    expect(c.activeArmor).toEqual(leather());
    expect(c.inventory.map(item => [item.name, item.qty])).toEqual([['Valorstone', 1]]);
  });

  // v1's mitigation options were retired (task M2): v1's merged option is asserted as a literal.
  it('offers and resolves Resilient on the armor like v1', () => {
    let saved = 0;
    for (let run = 0; run < 200; run++) {
      const next = random(1200 + run);
      const c = baseSheet(next);
      c.activeArmor = leather();
      const item = stone(live);
      c.inventory = [item];
      expect(syncAutomationState(c)).toBeUndefined();
      attachItem(c, item, c.activeArmor!);
      c.armorTrack.slots = 1 + next(4); c.armorTrack.on = next(c.armorTrack.slots + 1);
      expect(syncAutomationState(c)).toBeUndefined();
      const options = availableMitigations(c);
      expect(options.map(m => [m.option.label, m.option.passive]), `run ${run}`).toEqual([['Resilient', true]]);
      const r = computeDamage(c, options, { damage: 3 + run % 15, type: 'physical', armor: true, selected: new Set() }, dice(77 + run));
      const report = r.error ?? applyDamage(c, r, 'physical', dice(78 + run));
      if (String(report).includes('Resilient')) saved++;
    }
    expect(saved).toBeGreaterThan(5);
  });
});
