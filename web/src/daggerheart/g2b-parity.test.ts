// G2b: per-roll claims, ally/any after-roll triggers and the RollTrigger rows G2b converts. Field conversions, v1 proofs for
// the inert rows, the sheet's claim filtering (host claims, reconnects), another character's roll read from its host-derived
// identity, and end-to-end v1/v2 parity of the maintained entries G2b completes (Failsafe Brigandine, Endless Charisma,
// Vitality Manipulation, Support Tank, Blink Out). The host side is in AutomationBatchClaimsTest and OnlineSessionServerTest.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { buildBatch } from '../automation-v2/batch';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { runRule } from '../automation-v2/runtime';
import type { Automation as V2Automation, Category, Rule, Step } from '../automation-v2/schema';
import { commitRun, type V2CommitRequest } from '../automation-v2/surfaces';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { actionBlocker, availableRollTriggers, type Automation } from './engine';
import { rollContext } from './rollbuttons';
import { postedRoll, ruleClaims } from './v2-sheet';
import { renderSheetView, SheetBus } from './view';

const catalogDirectory = fileURLToPath(new URL('../../../dmmap-daggerheart/', import.meta.url));

type Entry = { id: string; name: string; text?: string; domain?: string; automation?: Automation;
  features?: { name: string; text?: string; automation?: Automation }[] };
function entry(file: string, id: string): Entry {
  const found = (JSON.parse(readFileSync(`${catalogDirectory}${file}`, 'utf8')).entries as Entry[]).find(item => item.id === id);
  if (!found) throw new Error(`Missing ${file} ${id}`);
  return found;
}

function convert(automation: unknown, category: Category = 'classes'): V2Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, entries: [{ id: 'x', name: 'X', automation }] })
    .entries[0].automation as V2Automation;
}

function rejection(automation: unknown): string {
  try { convert(automation); } catch (error) {
    if (error instanceof CatalogValidationError) return `${error.diagnostics[0].path.replace('/entries/0/automation', '')}: ${error.diagnostics[0].message}`;
    throw error;
  }
  return 'converted';
}

const trigger = (fields: Record<string, unknown>, extra: Record<string, unknown> = {}) =>
  ({ ...extra, rollTriggers: [{ id: 't', label: 'T', on: 'action', ...fields }] });
const rule = (automation: V2Automation, id = 'trigger-t') => automation.rules.find(item => item.id === id)!;
const steps = (automation: V2Automation): Step[] => rule(automation).steps;

let nextId = 1;
function message(extra: Partial<RollMessage> = {}): RollMessage {
  const id = 1000 + nextId++;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Agility', expression: '1d12+1d12+2',
    rolls: [8, 4], total: 14, source: 'trait:Agility,action', actorId: 'hero',
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [8], total: 8 }, { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 },
      { label: 'Agility', expression: '2', rolls: [], total: 2 }], ...extra };
}

afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals(); });

describe('G2b field conversion', () => {
  it('converts the per-roll claims onto the after-roll trigger', () => {
    expect(rule(convert(trigger({ exclusiveRollGroup: 'brace' }))).trigger).toMatchObject({ group: 'brace' });
    expect(rule(convert(trigger({ repeatable: true }))).trigger).toMatchObject({ repeatable: true });
    expect(rule(convert(trigger({ repeatable: false }))).trigger).not.toHaveProperty('repeatable');
    expect(rule(convert(trigger({ dualityDieBonus: { die: 'hope', value: 3 }, endEffect: 'Contacts' }))).trigger)
      .toMatchObject({ group: 'Contacts', groupScope: 'actor' });
    expect(rule(convert(trigger({ endEffect: 'Contacts' }))).trigger).not.toHaveProperty('group');
    expect(rejection(trigger({ dualityDieBonus: { die: 'hope', value: 3 }, endEffect: 'C', exclusiveRollGroup: 'g' })))
      .toMatch(/^\/rollTriggers\/0\/exclusiveRollGroup: v1 claims both/);
  });

  it('converts endEffect to a removal of the effect name after the posted-roll changes and before the steps', () => {
    expect(steps(convert(trigger({ dualityDieBonus: { die: 'fear', value: 3 }, endEffect: 'Contacts',
      steps: [{ op: 'gain', resource: 'hope', amount: 1 }] })))).toEqual([
      { type: 'require', when: { expr: 'event.roll.hasDuality' }, unavailable: 'This feature requires a Duality roll.' },
      { type: 'dualityDice', operation: 'bonus', die: 'fear', value: 3 },
      { type: 'removeEffect', key: 'Contacts' },
      { type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 1 }]);
  });

  it('converts spendHopeAmount to an amount request before the costs and a Hope spend with v1\'s host line', () => {
    expect(steps(convert(trigger({ spendHopeAmount: true, cost: { stress: 1 } })))).toEqual([
      { type: 'requestAmount', prompt: 'Hope to spend', min: 1, max: { expr: 'actor.tracks.hope.current' }, maxLimit: 1000,
        as: 'hopeAmount', unavailable: 'Not enough hope', submit: 'Spend Hope' },
      { type: 'spend', resource: { track: 'stress' }, amount: 1 },
      { type: 'spend', resource: { track: 'hope' }, amount: { expr: 'results.hopeAmount' } },
      { type: 'report', text: 'Spent {amount} Hope.', values: { amount: { expr: 'results.hopeAmount' } } }]);
  });

  it('converts tokenGain to an amount request and a capped gain with v1\'s host line', () => {
    const resources = { resources: [{ id: 'feed', label: 'Feed', initial: 0, max: 6 }] };
    expect(steps(convert(trigger({ tokenGain: { resource: 'feed', max: 6 }, cost: { stress: 1 } }, resources)))).toEqual([
      { type: 'requestAmount', prompt: 'HP marked by the target', min: 1, max: 6, as: 'tokens' },
      { type: 'spend', resource: { track: 'stress' }, amount: 1 },
      { type: 'let', as: 'tokensBefore', value: { expr: 'resources["feed"]' } },
      { type: 'change', resource: { resource: 'feed' }, operation: 'set', amount: { expr: 'min(6, resources["feed"] + results.tokens)' } },
      { type: 'report', text: 'Gained {gained} Feed ({total}/6).',
        values: { gained: { expr: 'resources["feed"] - results.tokensBefore' }, total: { expr: 'resources["feed"]' } } }]);
  });

  it('converts the selectAmount heal form (G2c) to an uncharged amount whose marked HP are cleared after the steps', () => {
    expect(steps(convert(trigger({ selectAmount: { resource: 'hp', label: 'HP', min: 0, heal: true }, steps: [{ op: 'gain', resource: 'hope', amount: 1 }] })))).toEqual([
      { type: 'requestAmount', prompt: 'HP', min: 0, max: 1000, as: 'amount' },
      { type: 'report', text: 'Selected {amount} hp.', values: { amount: { expr: 'results.amount' } } },
      { type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 1 },
      { type: 'change', resource: { track: 'hp' }, operation: 'clear', amount: { expr: 'results.amount' } }]);
    expect(rejection(trigger({ selectAmount: { resource: 'stress', label: 'S', heal: true } }))).toMatch(/^\/rollTriggers\/0\/selectAmount\/resource: /);
  });

  it('applies tokenGain like v1\'s host: capped at max, lowering a pool already above it', async () => {
    const automation = convert(trigger({ tokenGain: { resource: 'feed', max: 6 } }, { resources: [{ id: 'feed', label: 'Feed tokens', initial: 0 }] }));
    for (const [before, amount, after, gained] of [[2, 3, 5, 3], [4, 5, 6, 2], [8, 1, 6, -2]] as const) {
      const c = emptyCharacter('Hero');
      c.features = [{ source: 'Class', name: 'Trick', text: '', automation: automation as unknown as Automation }];
      // A v1 resource converts to a shared pool (N2): its value is the sheet's resources map.
      c.resources = { feed: before };
      expect(syncAutomationState(c)).toBeUndefined();
      const source = sheetSources(c).sources[0];
      const ctx = { ...sheetContext(c, { sources: [source] }), interactions: { requestAmount: async () => amount } };
      const result = await runRule(ctx, source, 'trigger-t', { roll: postedRoll(c, message())!.roll });
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      // v1 (OnlineSessionServer tokenGain): after = min(max, before + amount); "Gained <after - before> Feed tokens (after/max)."
      expect(result.state.pools?.feed).toBe(after);
      expect(result.operations.at(-1)).toMatchObject({ type: 'report', text: `Gained ${gained} Feed tokens (${after}/6).` });
    }
  });

  it('converts choices to a choice and one branch per benefit that replaces the trigger\'s addDice and steps', () => {
    expect(steps(convert(trigger({ cost: { stress: 1 }, addDice: '1', steps: [{ op: 'gain', resource: 'hope', amount: 1 }], choices: [
      { id: 'reach', label: 'Extend reach' }, { id: 'bonus', label: '+2', addDice: '2' },
      { id: 'heal', label: 'Heal', steps: [{ op: 'clear', resource: 'hp', amount: 1 }] }] })))).toEqual([
      { type: 'choose', prompt: 'T', options: [{ id: 'reach', label: 'Extend reach' }, { id: 'bonus', label: '+2' }, { id: 'heal', label: 'Heal' }],
        min: 1, max: 1, as: 'choice' },
      { type: 'spend', resource: { track: 'stress' }, amount: 1 },
      { type: 'branch', condition: { expr: 'contains(results.choice, "reach")' }, then: [{ type: 'rollModifier', value: 1 },
        { type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 1 }] },
      { type: 'branch', condition: { expr: 'contains(results.choice, "bonus")' }, then: [{ type: 'rollModifier', value: 2 },
        { type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 1 }] },
      { type: 'branch', condition: { expr: 'contains(results.choice, "heal")' }, then: [{ type: 'rollModifier', value: 1 },
        { type: 'change', operation: 'clear', resource: { track: 'hp' }, amount: 1 }] }]);
    expect(rejection(trigger({ choices: [{ id: 'a', label: 'A' }, { id: 'a', label: 'B' }] }))).toBe('/rollTriggers/0/choices/1/id: Duplicate choice ID "a"');
    expect(rejection(trigger({ choices: [] }))).toBe('/rollTriggers/0/choices: Choices must offer 1-256 benefits');
  });

  it('converts a trigger selectAmount like v1\'s host: added to the cost, stored, or added to the roll', () => {
    const pool = { resources: [{ id: 'fane', label: 'Fane', initial: 0 }, { id: 'layers', label: 'Layers', initial: 0 }] };
    expect(steps(convert(trigger({ selectAmount: { resource: 'hope', label: 'Hope to spend' }, cost: { hope: 1 } })))).toEqual([
      { type: 'require', when: { expr: '(actor.tracks.hope.current) >= 1' }, unavailable: 'Not enough hope' },
      { type: 'requestAmount', prompt: 'Hope to spend', min: 1, max: { expr: 'actor.tracks.hope.current' }, maxLimit: 1000, as: 'amount', unavailable: 'Not enough hope' },
      { type: 'spend', resource: { track: 'hope' }, amount: { expr: '(1) + results.amount' } },
      { type: 'report', text: 'Selected {amount} hope.', values: { amount: { expr: 'results.amount' } } }]);
    expect(steps(convert(trigger({ selectAmount: { resource: 'stress', label: 'Extra', min: 0, store: 'layers', base: 1 } }, pool)))).toEqual([
      { type: 'requestAmount', prompt: 'Extra', min: 0, max: { expr: 'actor.tracks.stress.max - actor.tracks.stress.marked' }, maxLimit: 1000,
        as: 'amount', unavailable: 'Not enough stress' },
      { type: 'spend', resource: { track: 'stress' }, amount: { expr: 'results.amount' } },
      { type: 'report', text: 'Selected {amount} stress.', values: { amount: { expr: 'results.amount' } } },
      { type: 'change', resource: { resource: 'layers' }, operation: 'clear', amount: 'all' },
      { type: 'change', resource: { resource: 'layers' }, operation: 'gain', amount: { expr: 'results.amount + 1' } }]);
    expect(steps(convert(trigger({ on: 'spellcast', selectAmount: { resource: 'fane', label: 'Tokens', addToRoll: true } }, pool))).slice(1)).toEqual([
      { type: 'requestAmount', prompt: 'Tokens', min: 1, max: { expr: 'resources["fane"]' }, maxLimit: 1000, as: 'amount', unavailable: 'Not enough fane' },
      { type: 'spend', resource: { resource: 'fane' }, amount: { expr: 'results.amount' } },
      { type: 'report', text: 'Selected {amount} fane.', values: { amount: { expr: 'results.amount' } } },
      { type: 'rollModifier', value: { expr: 'results.amount' } }]);
    expect(rejection(trigger({ selectAmount: { resource: 'hope', label: 'H', addToRoll: true }, addDice: '1' })))
      .toBe('/rollTriggers/0/addDice: v1 adds the selected amount to the roll instead of addDice; remove addDice');
  });

  it('converts a conditioned trigger cost to an availability check while the declared cost is paid, as v1\'s host does', () => {
    expect(steps(convert(trigger({ cost: { stress: 1 }, costConditions: [{ markedHp: 2, cost: { stress: 3 } }] })))).toEqual([
      { type: 'require', when: { expr: '((actor.tracks.hp.marked >= 2) ? (3) : (1)) <= actor.tracks.stress.max - actor.tracks.stress.marked' },
        unavailable: 'Not enough free STRESS' },
      { type: 'spend', resource: { track: 'stress' }, amount: 1 }]);
  });

  it('converts actionRoll to v1\'s Spellcast blocker and table, confirm and keepItem to nothing, as v1 ignores them on a trigger', () => {
    const plain = steps(convert(trigger({ cost: { hope: 1 } })));
    for (const field of [{ table: { dice: '1d6', outcomes: [{ min: 1, max: 6, text: 'x' }] } }, { confirm: 'Sure?' }, { keepItem: true },
      { keepItem: false }, { actionRoll: { trait: 'Agility' } }])
      expect(steps(convert(trigger({ cost: { hope: 1 }, ...field }), 'consumables')), JSON.stringify(field)).toEqual(plain);
    expect(rule(convert(trigger({ confirm: 'Sure?' }))).presentation?.confirm).toBeUndefined();
    expect(steps(convert(trigger({ actionRoll: { trait: 'spellcast', reaction: true } })))).toEqual([
      { type: 'require', when: { expr: 'actor.hasSpellcast' }, unavailable: 'No Spellcast trait is available' }]);
  });
});

describe('G2b v1 proofs for the inert trigger rows', () => {
  it('v1 offers, blocks and charges a chat roll trigger identically with or without table, confirm, keepItem and actionRoll', () => {
    const c = emptyCharacter('Hero');
    c.hope.on = 3; c.hope.slots = 6;
    const base = { id: 't', label: 'T', on: 'action', cost: { hope: 1 } };
    const blockers = (extra: Record<string, unknown>) => {
      c.inventory = [{ name: 'Charm', qty: 2, type: 'consumable', automation: { rollTriggers: [{ ...base, ...extra }] } } as CharacterSheet['inventory'][number]];
      return availableRollTriggers(c, rollContext(message())!).map(t => [t.trigger.label, actionBlocker(c, t.key, t.automation, t.trigger)]);
    };
    const plain = blockers({});
    expect(plain).toEqual([['T', null]]);
    for (const extra of [{ table: { dice: '1d6', outcomes: [] } }, { confirm: 'Sure?' }, { keepItem: false }, { actionRoll: { trait: 'Agility' } }])
      expect(blockers(extra), JSON.stringify(extra)).toEqual(plain);
    // Only the Spellcast form blocks, without a Spellcast trait (the v2 require); the item quantity is never read by a trigger.
    expect(blockers({ actionRoll: { trait: 'spellcast' } })).toEqual([['T', 'No Spellcast trait is available']]);
    expect(c.inventory[0].qty).toBe(2);
  });

  it('v1 checks a trigger\'s conditioned cost for availability but its host pays the declared cost', async () => {
    const c = emptyCharacter('Hero');
    c.stress.on = 4; c.stress.slots = 6; c.hp.on = 3;
    c.features = [{ source: 'Class', name: 'Trick', text: '', automation: { rollTriggers: [{ id: 't', label: 'T', on: 'action', cost: { stress: 1 },
      costConditions: [{ markedHp: 2, cost: { stress: 3 } }] }] } as Automation }];
    const [t] = availableRollTriggers(c, rollContext(message())!);
    expect(actionBlocker(c, t.key, t.automation, t.trigger)).toBe('Not enough free STRESS');
    c.hp.on = 0;
    expect(actionBlocker(c, t.key, t.automation, t.trigger)).toBeNull();
    // The v2 rule shows the same blocker and spends the declared cost.
    for (const [hp, blocked] of [[3, true], [0, false]] as const) {
      const v2 = emptyCharacter('Hero');
      v2.stress.on = 4; v2.stress.slots = 6; v2.hp.on = hp;
      v2.features = [{ source: 'Class', name: 'Trick', text: '', automation: convert(c.features[0].automation) as unknown as Automation }];
      expect(syncAutomationState(v2)).toBeUndefined();
      const source = sheetSources(v2).sources[0];
      const result = await runRule(sheetContext(v2, { sources: [source] }), source, 'trigger-t', { roll: postedRoll(v2, message())!.roll });
      if (blocked) expect(result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'unavailable', message: 'Not enough free STRESS' }] });
      else expect(result).toMatchObject({ status: 'completed', operations: [{ type: 'spend', amount: 1 }] });
    }
  });
});

// ---- end-to-end entry parity ----

interface EntryCase {
  id: string;
  /** Places the source (v1 or converted) on the holder's sheet. */
  place: (c: CharacterSheet, v2: boolean) => void;
  /** The roll the triggers react to; `actorId` is the roller. */
  message: () => RollMessage;
  /** The holder's Online Play character ID (the roller is `hero`). */
  holder: string;
}

function card(file: string, id: string, v2: boolean): CharacterSheet['loadout'][number] {
  const found = entry(file, id);
  return { name: found.name, domain: found.domain ?? 'Grace', level: 1, type: 'Spell', recall: 0, text: found.text ?? '',
    automation: (v2 ? convert(found.automation, 'domain-cards') : found.automation) as Automation } as CharacterSheet['loadout'][number];
}

const ENTRIES: EntryCase[] = [
  { id: 'failsafe-brigandine', holder: 'hero',
    place: (c, v2) => { const armor = entry('armor.json', 'failsafe-brigandine');
      c.activeArmor = { name: armor.name, score: 4, major: 7, severe: 15, tier: 2,
        automation: (v2 ? convert(armor.automation, 'armor') : armor.automation) as Automation }; },
    message: () => message({ label: 'Strength Reaction', source: 'trait:Strength,reaction', difficulty: 15 }) },
  { id: 'endless-charisma', holder: 'hero', place: (c, v2) => { c.loadout = [card('domain-cards.json', 'endless-charisma', v2)]; },
    message: () => message({ label: 'Presence', source: 'trait:Presence,action' }) },
  { id: 'vitality-manipulation', holder: 'hero', place: (c, v2) => { c.loadout = [card('domain-cards.json', 'vitality-manipulation', v2)]; },
    message: () => message({ label: 'Vitality Manipulation', source: 'card:Vitality Manipulation,spellcast,action,trait:Instinct', difficulty: 12 }) },
  { id: 'support-tank', holder: 'ally', place: (c, v2) => { c.loadout = [card('domain-cards.json', 'support-tank', v2)]; },
    message: () => message() },
  { id: 'blink-out', holder: 'hero', place: (c, v2) => { c.loadout = [card('domain-cards.json', 'blink-out', v2)]; },
    message: () => message({ label: 'Blink Out', source: 'card:Blink Out,spellcast,action,trait:Instinct', difficulty: 12 }) },
];

function sheetFor(test: EntryCase, v2: boolean): CharacterSheet {
  const c = emptyCharacter(test.holder === 'hero' ? 'Hero' : 'Ally');
  c.mancer = { done: true };
  c.hope.on = 5; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  c.armorTrack = { ...c.armorTrack, slots: 4, on: 0 };
  c.traits = c.traits.map(trait => trait.name === 'Instinct' ? { ...trait, mod: 2, spellcast: true } : trait);
  test.place(c, v2);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** v1's chat card for the holder (rollbuttons): the triggers it offers, with v1's audience and featureUses filters. */
function v1Offered(test: EntryCase, m: RollMessage): Array<{ label: string; claims: string[] }> {
  const c = sheetFor(test, false);
  return availableRollTriggers(c, rollContext(m)!).filter(t => {
    const audience = (t.trigger as { audience?: string }).audience ?? 'self';
    if (audience === 'self' && test.holder !== m.actorId || audience === 'ally' && test.holder === m.actorId) return false;
    if (!t.trigger.repeatable && m.featureUses?.includes(`${test.holder}:${t.key}:${t.trigger.id}`)) return false;
    return !(t.trigger.exclusiveRollGroup && m.featureUses?.includes(`${test.holder}:${t.key}:group:${t.trigger.exclusiveRollGroup}`));
  }).map(t => ({ label: t.trigger.texts?.chatButton ?? t.trigger.label,
    claims: [...t.trigger.repeatable ? [] : [`${test.holder}:${t.key}:${t.trigger.id}`],
      ...t.trigger.exclusiveRollGroup ? [`${test.holder}:${t.key}:group:${t.trigger.exclusiveRollGroup}`] : []] }));
}

/** v2: the real sheet's chat-card controls for the roll, and the commit of the first one. */
async function v2Offered(test: EntryCase, m: RollMessage, click = false) {
  installFakeDom();
  const c = sheetFor(test, true);
  const bus = new SheetBus();
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  renderSheetView({ character: c, bus, onRoll: () => true, onV2Commit: commit, actorId: test.holder });
  await settle();
  const actions = await bus.v2RollActions!(m);
  const buttons = actions.map(action => (action.element as unknown as FakeElement).buttons()[0]);
  const labels = buttons.map(button => button.text().replace(/ \([^)]*\)$/, ''));
  if (click && buttons[0]) { await buttons[0].click(); await settle(); }
  return { c, labels, commit };
}

describe('G2b entry parity: claims and audiences on the real sheet and chat card', () => {
  it.each(ENTRIES.filter(test => test.id !== 'blink-out').map(test => [test.id, test] as const))(
    '%s offers the same triggers as v1 and hides them by the same per-roll claims', async (_id, test) => {
      const m = test.message();
      const v1 = v1Offered(test, m);
      expect(v1.length).toBeGreaterThan(0);
      const v2 = await v2Offered(test, m, true);
      expect(v2.labels).toEqual(v1.map(item => item.label));
      // The first trigger was applied: its run names the roll for the host's claim.
      const run = v2.commit.mock.calls[0][0].runs[0];
      expect(run.roll).toEqual(expect.objectContaining({ id: m.id, ts: m.ts }));
      const v2Rule = run.source.automation.rules.find(item => item.id === run.rule)!;
      // The host records these claims on the roll (AutomationBatch.claimRoll); after a reconnect the sheet only has them.
      const hostClaims = ruleClaims(test.holder, { source: run.source, rule: v2Rule });
      const v1After = v1Offered(test, { ...m, featureUses: v1[0].claims });
      const reconnected = { ...test.message(), featureUses: hostClaims };
      expect((await v2Offered(test, reconnected)).labels).toEqual(v1After.map(item => item.label));
      // The batch carries the roll reference even when nothing changes the roll in chat.
      const batch = buildBatch(run.before, run.result, { actor: 'self', actors: { self: test.holder }, source: run.source,
        sources: [run.source], rule: run.rule, roll: run.roll });
      expect(batch.roll).toEqual({ id: m.id, ts: m.ts, rolls: m.rolls, total: m.total });
    });

  it('offers an ally trigger only on another character\'s roll, reading the roll from the message (Support Tank)', async () => {
    const test = ENTRIES.find(item => item.id === 'support-tank')!;
    const own = { ...test.message(), actorId: 'ally' };
    expect(v1Offered(test, own)).toEqual([]);
    expect((await v2Offered(test, own)).labels).toEqual([]);
    expect((await v2Offered(test, test.message())).labels).toEqual(['Support Tank: reroll Hope', 'Support Tank: reroll Fear']);
  });

  it('Blink Out asks for the Hope to spend and spends it with v1\'s host line', async () => {
    const test = ENTRIES.find(item => item.id === 'blink-out')!;
    const m = test.message();
    expect((await v2Offered(test, m)).labels).toEqual(v1Offered(test, m).map(item => item.label));
    expect((await v2Offered(test, { ...m, total: 10 })).labels).toEqual(v1Offered(test, { ...m, total: 10 }).map(item => item.label));
    const c = sheetFor(test, true);
    const source = sheetSources(c).sources[0];
    const ask = vi.fn(async () => 3);
    const ctx = { ...sheetContext(c, { sources: [source] }), interactions: { requestAmount: ask } };
    const result = await runRule(ctx, source, 'trigger-teleport', { roll: postedRoll(c, m)!.roll });
    expect(ask).toHaveBeenCalledWith(expect.objectContaining({ prompt: 'Hope to spend', min: 1, max: 5 }));
    expect(result).toMatchObject({ status: 'completed', operations: [{ type: 'spend', amount: 3 }, { type: 'report', text: 'Spent 3 Hope.' }] });
  });
});

describe('G2b shared host fixture', () => {
  it('holds the converter\'s output for the entries OnlineSessionServerTest runs through the automation batch', () => {
    const fixture = JSON.parse(readFileSync(fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/roll-claims-parity.json',
      import.meta.url)), 'utf8')) as Record<string, { entry: string; automation: unknown }>;
    for (const key of ['endlessCharisma', 'supportTank'])
      expect(convert(entry('domain-cards.json', fixture[key].entry).automation, 'domain-cards'), key).toEqual(fixture[key].automation);
  });
});

/**
 * The applied state changes of the five entries G2b completes, v1 host against v2 batch: for each, the converted rule's host batch
 * (built here from the converter's rule on a sheet with the tracks of OnlineSessionServerTest's `communitySheet`) is written to
 * the shared fixture `trigger-claims-applied.json`, and `OnlineSessionServerTest.v2TriggerEntriesApplyTheSameStateAsV1` applies it
 * beside the v1 trigger on the host and compares the resulting sheets and rolls. Set G2B_WRITE=1 to regenerate the fixture.
 */
interface AppliedCase {
  id: string; file: string; category: Category; placement: 'activeArmor' | 'loadout'; instance: string; name: string;
  v1Key: string; v1Action: string; rule: string; ally: boolean; amount?: number;
  /** The roll v1's host and the v2 rule accept: its tags, expression, difficulty and the Duality outcome it needs. */
  roll: { source: string; expression: string; difficulty?: number; need: 'failed' | 'hope' | 'any' };
}

const APPLIED: AppliedCase[] = [
  { id: 'failsafe-brigandine', file: 'armor.json', category: 'armor', placement: 'activeArmor', instance: 'brigandine', name: 'Failsafe Brigandine',
    v1Key: 'armor:Failsafe Brigandine', v1Action: 'reroll-strength', rule: 'trigger-reroll-strength', ally: false,
    roll: { source: 'trait:Strength,reaction', expression: '2d12', difficulty: 30, need: 'failed' } },
  { id: 'endless-charisma', file: 'domain-cards.json', category: 'domain-cards', placement: 'loadout', instance: 'charisma', name: 'Endless Charisma',
    v1Key: 'card:Endless Charisma', v1Action: 'hope', rule: 'trigger-hope', ally: false,
    roll: { source: 'trait:Presence,action', expression: '2d12', need: 'any' } },
  { id: 'vitality-manipulation', file: 'domain-cards.json', category: 'domain-cards', placement: 'loadout', instance: 'vitality', name: 'Vitality Manipulation',
    v1Key: 'card:Vitality Manipulation', v1Action: 'calm-hope', rule: 'trigger-calm-hope', ally: false,
    roll: { source: 'card:Vitality Manipulation,spellcast,action,trait:Instinct', expression: '2d12', difficulty: 1, need: 'hope' } },
  { id: 'support-tank', file: 'domain-cards.json', category: 'domain-cards', placement: 'loadout', instance: 'tank', name: 'Support Tank',
    v1Key: 'card:Support Tank', v1Action: 'fear', rule: 'trigger-fear', ally: true,
    roll: { source: 'action', expression: '2d12', need: 'any' } },
  { id: 'blink-out', file: 'domain-cards.json', category: 'domain-cards', placement: 'loadout', instance: 'blink', name: 'Blink Out',
    v1Key: 'card:Blink Out', v1Action: 'teleport', rule: 'trigger-teleport', ally: false, amount: 3,
    roll: { source: 'card:Blink Out,spellcast,action,trait:Instinct', expression: '2d12+30', need: 'any' } },
];

async function appliedBatch(test: AppliedCase) {
  const c = emptyCharacter('V2');
  c.mancer = { done: true };
  // The tracks of OnlineSessionServerTest.communitySheet.
  c.hope = { ...c.hope, on: 5, slots: 6 }; c.hp = { ...c.hp, on: 4, slots: 6 }; c.stress = { ...c.stress, on: 3, slots: 6 };
  c.armorTrack = { ...c.armorTrack, on: 3, slots: 6 };
  const found = entry(test.file, test.id);
  const automation = convert(found.automation, test.category) as unknown as Automation;
  if (test.placement === 'activeArmor') c.activeArmor = { name: found.name, score: 4, major: 7, severe: 15, tier: 2, automation, instanceId: test.instance } as CharacterSheet['activeArmor'];
  else c.loadout = [{ ...card(test.file, test.id, true), instanceId: test.instance } as CharacterSheet['loadout'][number]];
  expect(syncAutomationState(c)).toBeUndefined();
  const source = sheetSources(c).sources[0];
  expect(source.key).toBe(test.instance);
  const ctx = { ...sheetContext(c, { sources: [source] }), interactions: { requestAmount: async () => test.amount ?? 1 } };
  const m = message({ source: test.roll.source, rolls: [8, 4], total: 14 + (test.roll.expression.endsWith('+30') ? 30 : 0),
    ...test.roll.difficulty !== undefined && { difficulty: test.roll.difficulty }, actorId: test.ally ? 'roller' : 'v2' });
  const posted = postedRoll(c, m, undefined, test.ally ? 'v2' : undefined)!;
  const result = await runRule(ctx, source, test.rule, { roll: posted.roll });
  if (result.status !== 'completed') throw new Error(`${test.id}: ${JSON.stringify(result)}`);
  const rule = source.automation.rules.find(item => item.id === test.rule)!;
  const run = commitRun(ctx, source, rule, result, { actor: 'V2' }, { phase: 'after' });
  const batch = buildBatch(ctx.state, run.result, { actor: 'self', actors: { self: 'v2' }, source, sources: [source], rule: test.rule, label: test.name, roll: posted.ref });
  // The host test names its own posted roll.
  delete batch.roll;
  return { ...test, automation: found.automation === undefined ? undefined : convert(found.automation, test.category), batch };
}

describe('G2b applied-state fixture', () => {
  it('holds the converted rules and host batches that OnlineSessionServerTest applies beside v1', async () => {
    const path = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/trigger-claims-applied.json', import.meta.url));
    const cases = await Promise.all(APPLIED.map(appliedBatch));
    const fixture = { description: 'G2b: the converted rule and the host batch (without its roll reference) of each maintained entry G2b completes, '
      + 'generated by g2b-parity.test.ts from convert-v1.ts; OnlineSessionServerTest.v2TriggerEntriesApplyTheSameStateAsV1 applies each beside '
      + 'the v1 trigger on the host and compares the sheets and rolls.', cases };
    if (process.env.G2B_WRITE) writeFileSync(path, `${JSON.stringify(fixture, null, 1)}\n`);
    expect(JSON.parse(readFileSync(path, 'utf8'))).toEqual(JSON.parse(JSON.stringify(fixture)));
  });
});

describe('G2b another character\'s roll on this sheet', () => {
  it('reads weapon and card identity from the host-derived roll identity, never from this sheet', () => {
    const c = emptyCharacter('Ally');
    c.activeWeapons = [{ name: 'Blade', slot: 'Primary', damageType: 'magic', trait: 'Agility', range: 'Far', damage: '1d8', hands: 1, tier: 1, instanceId: 'mine' }];
    const m = message({ weapon: 'Blade', source: 'attack,action', rollIdentity: { weapon: { name: 'Blade', range: 'Melee', damageType: 'phy', own: true,
      slot: 'secondary', source: 'theirs' }, spellCard: { id: 'book', domain: 'Codex' } } });
    const posted = postedRoll(c, m, undefined, 'ally')!;
    expect(posted.roll).toMatchObject({ weapon: true, weaponName: 'Blade', weaponRange: 'Melee', ownWeapon: true, magic: false, spellCard: 'book',
      spellDomain: 'Codex' });
    expect(posted.meta).toEqual({ actor: 'roller:hero', weapon: { slot: 'secondary' } });
    expect(postedRoll(c, message({ weapon: 'Blade' }), undefined, 'ally')!.roll).toMatchObject({ weapon: false, weaponName: '' });
    // The sheet's own roll keeps reading its own sheet.
    expect(postedRoll(c, { ...m, actorId: 'ally' }, undefined, 'ally')!.meta).toEqual({ actor: 'self', weapon: { slot: 'primary', source: 'mine' } });
  });

  it('keeps a repeatable rule on the card after it is applied, and claims the rule once otherwise', async () => {
    installFakeDom();
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    const rules: Rule[] = [
      { id: 'again', label: 'Again', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional', repeatable: true }, steps: [{ type: 'report', text: 'x' }] },
      { id: 'once', label: 'Once', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional' }, steps: [{ type: 'report', text: 'y' }] },
    ];
    c.features = [{ source: 'Class', name: 'Trick', text: '', automation: { rules } as unknown as Automation }];
    expect(syncAutomationState(c)).toBeUndefined();
    const bus = new SheetBus();
    renderSheetView({ character: c, bus, onRoll: () => true, onV2Commit: async () => true, actorId: 'hero' });
    await settle();
    const m = message();
    const actions = await bus.v2RollActions!(m);
    for (const action of actions) { const holder = new FakeElement('div'); holder.append(action.element as unknown as FakeElement); }
    for (const action of actions) { await (action.element as unknown as FakeElement).buttons()[0].click(); await settle(); }
    const labels = async (roll: RollMessage) => (await bus.v2RollActions!(roll)).map(action => (action.element as unknown as FakeElement).buttons()[0].text());
    expect(await labels(m)).toEqual(['Again']);
    const source = sheetSources(c).sources[0];
    expect(ruleClaims('hero', { source, rule: rules[0] })).toEqual([]);
    expect(await labels({ ...message(), featureUses: ruleClaims('hero', { source, rule: rules[1] }) })).toEqual(['Again']);
  });
});

