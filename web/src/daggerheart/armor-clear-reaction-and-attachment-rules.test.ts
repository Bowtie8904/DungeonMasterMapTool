// Automation entries on sheets, each checked against its expected result (restated here, e.g. `expectedOverflow`), with test catalog
// entries:
// - Test Overflow Armor (an `armor.cleared` rule): every Armor clear (the code-owned damage rewards and rest repair through
//   `armorOverflowHope`, and the runtime's `change clear`) gains the Hope and reports its line.
// - Test Attachment Stone (an attachment's mitigation): the attachment's rules merge into the featureless armor, whose damage dialog
//   then offers the mitigation and resolves it.
// - Test Ally Damage Reaction Card (an action trigger `offer: "allyDamage"`): see also domain-card-view.test.ts and rollbuttons.test.ts
//   for the chat card and the reaction roll; here the entry and the damage rule's batch.
// - Test Cast Token Card (a requested roll's `record`): the cast records the spent tokens, which its damage rule reads.
// The host applies batches of the same mechanisms, built from the same test entries (AutomationBatchArmorClearAndTokensTest).
import { describe, expect, it } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { buildBatch } from './automation/batch';
import { sheetContext, sheetSources } from './automation/dispatch';
import { literalTrackLine, runRule, type Interactions } from '../automation/runtime';
import { FOLDED_OPERATIONS } from './automation/surfaces';
import type { Automation as V2Automation, Step } from '../automation/schema';
import { validateCatalog } from '../automation/validate';
import type { RollMessage } from '../protocol';
import { attachBlocker, attachItem, attachmentDef, detachItem } from './attachments';
import { syncAutomationState } from './automation-state';
import { mockCharacter, type CharacterSheet, type InventoryItem } from './data';
import { applyDamage, availableMitigations, computeDamage } from './damage';
import { armorOverflowHope, syncResources } from './engine';
import { availableMoves, resolveRest } from './rest';
import { postedRoll } from './sheet/posted-roll';
import type { Automation } from '../automation/schema';
import FIXTURES from '../test-support/fixtures/daggerheart/armor-clear-reaction-and-attachment-rules.json';
import { requestedRollTags } from './sheet/automation-context';

type Holder = { id: string; name: string; feature?: { name: string; text: string }; text?: string; automation?: Automation };
const entry = (category: string, id: string): Holder => testEntry<Holder>(category, id);
type Rule = { id: string; label?: string; trigger: Record<string, unknown>; steps: Array<Step & Record<string, unknown>> };
const rulesOf = (holder: Holder) => (holder.automation as unknown as { rules: Rule[] }).rules;

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

/** One seeded face per die, so every sheet rolls the same faces in the same order. */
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

const ARMOR = entry('armor', 'test-overflow-armor');
const OVERFLOW = rulesOf(ARMOR).find(rule => (rule.trigger as { event?: string }).event === 'armor.cleared')!;
/** The armor's Hope gain (a literal change) and the label its line names: the armor's feature. */
const GAIN = OVERFLOW.steps.find(step => step.type === 'change')! as Extract<Step, { type: 'change' }> & { amount: number };
const LABEL = ARMOR.feature!.name;

/** The expected overflow of the armor (its Hope gain, its feature's line) on an Armor clear of `requested` that cleared `cleared`. */
function expectedOverflow(c: CharacterSheet, requested: number, cleared: number): string | null {
  if (requested <= cleared) return null;
  const gained = Math.min(GAIN.amount, Math.max(0, c.hope.slots - c.hope.on));
  c.hope.on += gained;
  return literalTrackLine(LABEL, GAIN, gained);
}

describe('an armor.cleared rule run by every Armor clear', () => {
  /** The same armor without its automation: the sheet the expected results are applied to. */
  const plain: Holder = { ...ARMOR, automation: undefined };
  const wear = (c: CharacterSheet, holder: Holder) => {
    c.activeArmor = { name: holder.name, score: 6, major: 15, severe: 35, tier: 4, feature: holder.feature, automation: structuredClone(holder.automation) } as never;
    expect(syncAutomationState(c)).toBeUndefined();
  };

  it('is an armor.cleared rule that only armor may hold, with literal track changes only', () => {
    expect(OVERFLOW).toMatchObject({ trigger: { type: 'event', event: 'armor.cleared' }, steps: [{ type: 'change', resource: { track: 'hope' } }] });
    const catalog = (category: string, steps: unknown[]) => () => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category,
      entries: [{ id: 'x', name: 'X', automation: { rules: [{ id: 'a', label: 'A', trigger: { type: 'event', event: 'armor.cleared' }, steps }] } }] } as never);
    expect(catalog('armor', [{ type: 'change', resource: { track: 'stress' }, operation: 'clear', amount: 1 }])).not.toThrow();
    // An Armor change would clear Armor again (and the host reads the rule on the sheet before the clear), so it is refused.
    expect(catalog('armor', [{ type: 'change', resource: { track: 'armor' }, operation: 'clear', amount: 1 }])).toThrow(/would clear Armor again/);
    expect(catalog('domain-cards', [])).toThrow(/runs only from armor/);
    expect(catalog('armor', [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1, as: 'gained' }])).toThrow(/literal changes/);
  });

  it('gains the Hope and reports its line on every code-owned Armor clear (armorOverflowHope)', () => {
    let gained = 0;
    for (let run = 0; run < 400; run++) {
      const [c1, c2] = [plain, ARMOR].map(holder => { const c = baseSheet(random(100 + run)); wear(c, holder); return c; });
      const next = random(7000 + run);
      const requested = next(5);
      const cleared = Math.min(requested, c1.armorTrack.on, next(5));
      const one = expectedOverflow(c1, requested, cleared), two = armorOverflowHope(c2, requested, cleared);
      expect(two, `run ${run}`).toBe(one);
      expect(state(c2), `run ${run}`).toEqual(state(c1));
      if (one) gained++;
    }
    expect(gained).toBeGreaterThan(25);
  });

  it('names an Armor-clear rule that cannot run instead of dropping it', () => {
    const c = baseSheet(random(1));
    c.hope.on = 2;
    // An automation armor row without an instance ID (never synced) is not a runnable source.
    c.activeArmor = { name: ARMOR.name, score: 6, major: 15, severe: 35, tier: 4, feature: ARMOR.feature, automation: structuredClone(ARMOR.automation) } as never;
    expect(armorOverflowHope(c, 3, 1)).toMatch(new RegExp(`^${LABEL}: its Armor-clear rule did not run \\(.*instance ID`));
    expect(c.hope.on).toBe(2);
  });

  // The runtime's clear is covered below.
  it('applies on rest repair', () => {
    let gained = 0;
    for (let run = 0; run < 60; run++) {
      // The first sheet wears the armor without its rule; the expected overflow is applied to it on the repair it requested.
      const sheets = [plain, ARMOR].map(holder => { const c = baseSheet(random(300 + run)); wear(c, holder); return c; });
      const armor = sheets[0].armorTrack.on;
      const results = sheets.map(c => resolveRest(c, 'short', [{ move: availableMoves(c, 'short').find(move => move.id === 'repair')!.id }], {}, dice(40 + run)));
      // Test texts word the repair line as "rest.line.repair {cleared} {dice} {roll} {bonus}".
      const requested = Number(/^rest\.line\.repair \d+ \S+ (\d+)/.exec(results[0].lines[0])![1]);
      const line = expectedOverflow(sheets[0], requested, armor - sheets[0].armorTrack.on);
      expect(results[1].lines, `rest ${run}`).toEqual([...results[0].lines, ...line ? [line] : []]);
      expect(state(sheets[1])).toEqual(state(sheets[0]));
      if (line) gained++;
    }
    expect(gained).toBeGreaterThan(5);
  });

  it('applies on the Armor clear of a damage reward', () => {
    const reward = entry('domain-cards', 'test-armor-reward-card');
    const card = { level: 1, domain: 'Valor', type: 'Ability', name: reward.name, text: '', recall: 0, automation: reward.automation } as never;
    // The reward's requested clear of 1 overflows only on an unmarked track.
    let overflowed = 0;
    for (let run = 0; run < 120; run++) {
      const c = baseSheet(random(900 + run));
      c.loadout.push(structuredClone(card));
      wear(c, ARMOR);
      syncResources(c);
      const before = state(c);
      const r = computeDamage(c, availableMitigations(c), { damage: 1 + run % 20, type: 'physical', armor: false, selected: new Set() }, () => 1);
      const report = String(r.error ?? applyDamage(c, r, 'physical', () => 1));
      const gain = Math.min(GAIN.amount, c.hope.slots - before.hope);
      if (report.includes(literalTrackLine(LABEL, GAIN, gain))) {
        // The reward's own report line (`{source}: cleared ...`) names the card.
        expect([before.armor, report.includes(`${reward.name}: cleared`), c.hope.on], `run ${run}`).toEqual([0, true, before.hope + gain]);
        overflowed++;
      } else expect(c.hope.on, `run ${run}`).toBe(before.hope);
    }
    expect(overflowed).toBeGreaterThan(5);
  });

  /** An action of a feature clearing Armor, run by the runtime on a sheet wearing the armor. */
  async function runtimeClear(seed: number, amount: number) {
    // A Mend action clearing `amount` Armor.
    const mend = structuredClone(FIXTURES.mend);
    mend.rules[0].steps[0].amount = amount;
    // The expected result: clear what is marked, then the overflow on the requested amount.
    const c1 = baseSheet(random(seed));
    const cleared = Math.min(amount, c1.armorTrack.on);
    c1.armorTrack.on -= cleared;
    const overflow = expectedOverflow(c1, amount, cleared);
    const c = baseSheet(random(seed)); wear(c, ARMOR);
    c.features.push({ source: 'Test', name: 'Mend', text: '', automation: mend as never });
    expect(syncAutomationState(c)).toBeUndefined();
    const sources = sheetSources(c).sources;
    const source = sources.find(item => item.name === 'Mend')!;
    const ctx = sheetContext(c, { sources });
    const before = structuredClone(ctx.state);
    const result = await runRule(ctx, source, 'action-mend');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    return { c, c1, overflow, result, before, sources, source };
  }

  it('the v2 runtime\'s Armor clear stages the Hope gain and its line', async () => {
    let gained = 0;
    for (let run = 0; run < 80; run++) {
      const { c1, overflow, result } = await runtimeClear(500 + run, 1 + run % 4);
      const tracks = result.state.actors.self.tracks;
      expect({ hope: tracks.hope.current, armor: tracks.armor.marked }, `run ${run}`).toEqual({ hope: c1.hope.on, armor: c1.armorTrack.on });
      expect(result.reports.filter(entry => entry.includes(LABEL)), `run ${run}`).toEqual(overflow ? [overflow] : []);
      if (overflow) gained++;
    }
    expect(gained).toBeGreaterThan(10);
  });

  it('builds the batch the host applies: an over-clear carries the Hope gain and its line, an exact clear neither', async () => {
    for (const [seed, amount, over] of [[17, 4, true], [23, 0, false]] as const) {
      const { c1, result, before, sources, source } = await runtimeClear(seed, amount);
      const request = buildBatch(before, result, { actor: 'self', actors: { self: 'ACTOR' }, source, sources, rule: 'action-mend' });
      const text = JSON.stringify(request);
      expect(text.includes('"track":"hope"'), `seed ${seed}`).toBe(over);
      expect(result.state.actors.self.tracks.hope.current).toBe(c1.hope.on);
    }
  });
});

const REACTION = entry('domain-cards', 'test-ally-damage-reaction-card');

/** The reaction card's damage rule after a successful reaction: the batch that marks the Stress. */
async function reactionDamage() {
  const c = mockCharacter();
  c.loadout = [{ name: REACTION.name, level: 1, domain: 'Dread', type: 'Spell', recall: 1, text: '', automation: REACTION.automation } as never];
  c.vault = []; c.features = []; c.heritage = []; c.inventory = []; c.effects = []; c.stress.on = 0;
  expect(syncAutomationState(c)).toBeUndefined();
  const sources = sheetSources(c).sources;
  const source = sources.find(item => item.name === REACTION.name)!;
  const ctx = { ...sheetContext(c, { sources }), interactions: { requestChatRoll: () => true } as Interactions };
  const before = structuredClone(ctx.state);
  const message: RollMessage = { id: 9001, ts: 90010, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Reaction',
    expression: '2d12+30', rolls: [9, 4], total: 43, difficulty: 12, actorId: 'hero',
    source: `reaction,spellcast,card:${REACTION.name},featureAction:card:${REACTION.name}:reaction` };
  const result = await runRule(ctx, source, 'trigger-damage', { roll: postedRoll(c, message)!.roll });
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  // The sheet posts the chat roll itself and folds it out of the commit (`commitRun`), as for every requestChatRoll.
  const committed = { ...result, operations: result.operations.filter(op => !FOLDED_OPERATIONS.has(op.type)) };
  return buildBatch(before, committed, { actor: 'self', actors: { self: 'ACTOR' }, source, sources, rule: 'trigger-damage' });
}

describe('an ally-damage reaction is the action\'s allyDamage offer', () => {
  it('offers the reaction as the action\'s allyDamage offer and keeps the damage rule', () => {
    const rules = rulesOf(REACTION);
    expect(rules.map(rule => rule.id)).toEqual(['action-reaction', 'trigger-damage']);
    // The catalog leaves out an action trigger's default timing and visibility.
    expect(rules[0].trigger).toEqual({ type: 'action', offer: 'allyDamage' });
  });

  it('marks the Stress after the posted reaction (the batch)', async () => {
    expect((await reactionDamage()).operations.map(op => op.type)).toEqual(['spend']);
  });
});

const TOKENS = entry('domain-cards', 'test-cast-token-card');
const TOKEN_POOL = (rulesOf(TOKENS).flatMap(rule => rule.steps).find(step => step.type === 'resource') as unknown as { pool: string }).pool;
/** The `unavailable` text of a rule's `require` step. */
const unavailable = (rule: string) => (rulesOf(TOKENS).find(item => item.id === rule)!.steps.find(step => step.type === 'require') as unknown as { unavailable: string }).unavailable;
function tokenSheet(tokens: number) {
  const c = mockCharacter();
  c.loadout = [{ name: TOKENS.name, level: 1, domain: 'Arcana', type: 'Spell', recall: 1, text: '', automation: structuredClone(TOKENS.automation) } as never];
  c.vault = []; c.features = []; c.heritage = []; c.inventory = []; c.effects = []; c.usage = {};
  c.traits = c.traits.map(trait => trait.name === 'Instinct' ? { ...trait, mod: 3, spellcast: true } : { ...trait, spellcast: false });
  c.resources = { [TOKEN_POOL]: tokens };
  expect(syncAutomationState(c)).toBeUndefined();
  const sources = sheetSources(c).sources;
  return { c, sources, source: sources.find(item => item.name === TOKENS.name)! };
}
const cast = (tags: string[], success = true): RollMessage => ({ id: 9100, ts: 91000, fromId: 'me', from: 'Hero', kind: 'duality',
  label: 'Spellcast Roll', expression: '2d12+3', rolls: success ? [9, 4] : [2, 3], total: success ? 16 : 8, difficulty: 12, actorId: 'hero',
  source: ['action', `featureAction:card:${TOKENS.name}:cast`, 'trait:Instinct', 'spellcast', `card:${TOKENS.name}`, ...tags].join(',') });

/** Runs the card's cast with `tokens` on the card, spending `amount`; the requested roll is posted with its record. */
async function runCast(tokens: number, amount: number) {
  const { c, sources, source } = tokenSheet(tokens);
  const requests: Parameters<NonNullable<Interactions['requestRoll']>>[0][] = [];
  const ctx = { ...sheetContext(c, { sources }), interactions: { requestAmount: () => amount,
    requestRoll: request => { requests.push(request); return postedRoll(c, cast([`v2record:tokens:${amount}`]))!.roll; } } as Interactions };
  const before = structuredClone(ctx.state);
  return { c, sources, source, before, requests, result: await runRule(ctx, source, 'action-cast') };
}

describe('a cast records the spent tokens on its roll (requestRoll.record)', () => {
  it('asks the tokens, spends them and tags the cast roll with them', async () => {
    for (const amount of [1, 2, 3]) {
      const { c, requests, result } = await runCast(3, amount);
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      // The cast spends the tokens and records the amount on its roll.
      expect(result.state.pools?.[TOKEN_POOL]).toBe(3 - amount);
      expect(requests).toHaveLength(1);
      expect(requests[0].record).toEqual({ tokens: amount });
      expect(requestedRollTags(c, requests[0])).toEqual(expect.arrayContaining(['action', 'spellcast', 'trait:Instinct',
        `featureAction:card:${TOKENS.name}:cast`, `card:${TOKENS.name}`, `v2record:tokens:${amount}`]));
    }
    // The cast is blocked without tokens (its `require` step's text) and refuses more tokens than the card holds.
    const empty = await runCast(0, 1);
    expect(empty.result).toMatchObject({ status: 'failed', diagnostics: [{ message: unavailable('action-cast') }] });
    expect((await runCast(2, 3)).result.status).toBe('failed');
  });

  it('rolls exactly the cast\'s recorded tokens as d10 magic damage on a success', async () => {
    for (const tokens of [1, 2, 3]) {
      const { c, sources, source } = tokenSheet(0);
      const asked: unknown[] = [];
      const ctx = { ...sheetContext(c, { sources }), interactions: { requestChatRoll: request => { asked.push(request); return true; } } as Interactions };
      const result = await runRule(ctx, source, 'trigger-damage', { roll: postedRoll(c, cast([`v2record:tokens:${tokens}`]))!.roll });
      expect(result.status).toBe('completed');
      // Damage of <amount>d10 magic, rolled by the host.
      expect(asked).toEqual([expect.objectContaining({ count: tokens, sides: 10, damage: 'magic' })]);
    }
    const { c, sources, source } = tokenSheet(0);
    const ctx = { ...sheetContext(c, { sources }), interactions: { requestChatRoll: () => true } as Interactions };
    // A cast without spent tokens is refused; a failed cast offers no damage.
    expect(await runRule(ctx, source, 'trigger-damage', { roll: postedRoll(c, cast([]))!.roll }))
      .toMatchObject({ status: 'failed', diagnostics: [{ message: unavailable('trigger-damage') }] });
    expect((await runRule(ctx, source, 'trigger-damage', { roll: postedRoll(c, cast(['v2record:tokens:2'], false))!.roll })).status).toBe('skipped');
  });

  it('commits the token spend and the requested roll (with its record) after the sheet posted it (the batch)', async () => {
    const { sources, source, before, result } = await runCast(3, 2);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const committed = { ...result, operations: result.operations.filter(op => !FOLDED_OPERATIONS.has(op.type)) };
    const request = buildBatch(before, committed, { actor: 'self', actors: { self: 'ACTOR' }, source, sources, rule: 'action-cast' });
    expect(request.operations.map(op => op.type)).toEqual(['spend', 'requestRoll']);
    expect(JSON.stringify(request.operations[1])).toContain('v2record:tokens:2');
  });
});

describe('a v2 attachment carries its mitigation into the armor', () => {
  const STONE = entry('items', 'test-attachment-stone');
  const attach = rulesOf(STONE).flatMap(rule => rule.steps).find(step => step.type === 'attach') as unknown as {
    to: string; requires: unknown; feature: { name: string; text: string }; automation: { rules: Rule[] } };
  const mitigation = attach.automation.rules[0];
  const stone = (holder: Holder): InventoryItem => ({ name: holder.name, qty: 1, type: 'item', automation: structuredClone(holder.automation) } as never);
  const leather = () => ({ name: 'Leather Armor', score: 3, major: 6, severe: 13, tier: 1 }) as CharacterSheet['activeArmor'];

  it('reads the v2 attach step and refuses mixing formats or duplicate rules', () => {
    const def = attachmentDef(stone(STONE))!;
    expect({ to: def.to, requires: def.requires, feature: def.feature }).toEqual({ to: attach.to, requires: attach.requires, feature: attach.feature });
    const gear = leather()!;
    expect(attachBlocker(gear, def)).toBeNull();
    expect(attachBlocker({ ...gear, automation: { modifiers: [{ stat: 'evasion', value: 1 }] } } as never, def)).toMatch(/different automation formats/);
    // An empty block without rules is no automation: the stone joins it and the armor's block becomes the stone's block.
    for (const empty of [{}, { modifiers: [] }]) {
      const armor = { ...leather()!, automation: empty } as never as NonNullable<CharacterSheet['activeArmor']>;
      expect(attachBlocker(armor, def)).toBeNull();
      const c = baseSheet(random(4));
      c.activeArmor = armor;
      c.inventory = [stone(STONE)];
      attachItem(c, c.inventory[0], armor);
      expect(Object.keys(armor.automation!)).toEqual(['rules']);
    }
    expect(attachBlocker({ ...gear, automation: { rules: [{ id: mitigation.id, trigger: { type: 'passive' }, steps: [] }] } } as never, def))
      .toMatch(new RegExp(`"${mitigation.id}"`));
    // Attaching gives the featureless armor the feature and the stone's rules; detaching restores it and returns the stone.
    const c = baseSheet(random(3));
    c.activeArmor = leather();
    c.inventory = [stone(STONE)];
    attachItem(c, c.inventory[0], c.activeArmor!);
    expect(c.activeArmor!.feature?.name).toBe(attach.feature.name);
    expect((c.activeArmor!.automation as unknown as V2Automation).rules.map(rule => rule.id)).toEqual([mitigation.id]);
    detachItem(c, c.activeArmor!, 0);
    expect(c.activeArmor).toEqual(leather());
    expect(c.inventory.map(item => [item.name, item.qty])).toEqual([[STONE.name, 1]]);
  });

  it('offers and resolves the mitigation on the armor', () => {
    let saved = 0;
    for (let run = 0; run < 200; run++) {
      const next = random(1200 + run);
      const c = baseSheet(next);
      c.activeArmor = leather();
      const item = stone(STONE);
      c.inventory = [item];
      expect(syncAutomationState(c)).toBeUndefined();
      attachItem(c, item, c.activeArmor!);
      c.armorTrack.slots = 1 + next(4); c.armorTrack.on = next(c.armorTrack.slots + 1);
      expect(syncAutomationState(c)).toBeUndefined();
      const options = availableMitigations(c);
      // An automatic mitigation: offered under its label, passive.
      expect(options.map(m => [m.option.label, m.option.passive]), `run ${run}`).toEqual([[mitigation.label, true]]);
      const r = computeDamage(c, options, { damage: 3 + run % 15, type: 'physical', armor: true, selected: new Set() }, dice(77 + run));
      const report = r.error ?? applyDamage(c, r, 'physical', dice(78 + run));
      if (String(report).includes(mitigation.label!)) saved++;
    }
    expect(saved).toBeGreaterThan(5);
  });
});
