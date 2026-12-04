// D2-c2: converter, validator and runtime behavior of resourceRoll/hopeDice, allResourceDice, linkedDamage and combo (mechanical parity).
import { describe, expect, it } from 'vitest';
import { CatalogValidationError } from './diagnostics';
import { convertV1Automation } from './convert-v1';
import type { ActorSnapshot } from './evaluate';
import { CANCELLED, runRule, type AmountRequest, type ChatRollRequest, type RuntimeContext, type RuntimeSource, type WorkflowState } from './runtime';
import type { Automation, Category, Rule } from './schema';
import { validateCatalog } from './validate';
import { withTexts } from './test-texts';

const convert = (automation: unknown, category: Category = 'domain-cards'): Automation => convertV1Automation(automation, category, '/automation');
const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;

function reason(fn: () => unknown): string {
  try { fn(); } catch (error) {
    if (error instanceof CatalogValidationError) return error.diagnostics.map(item => `${item.code} ${item.path}: ${item.message}`).join('\n');
    throw error;
  }
  return '';
}

const traits = { Agility: 2, Strength: 3, Finesse: 0, Instinct: 1, Presence: 0, Knowledge: 3 };
const hero: ActorSnapshot = { id: 'hero', name: 'Hero', level: 5, tier: 3, base: { proficiency: 2, spellcast: 0, traits },
  stats: { proficiency: 3, spellcast: 0, evasion: 11, armorScore: 3, majorThreshold: 8, severeThreshold: 15, traits },
  tracks: { hp: { marked: 0, max: 6 }, stress: { marked: 1, max: 6 }, armor: { marked: 1, max: 3 }, hope: { current: 4, max: 6 } }, effects: [] };

function context(requests: { amounts: AmountRequest[]; chat: ChatRollRequest[] }, answers: { amount?: number | 'cancel'; chat?: boolean } = {}): RuntimeContext {
  const state: WorkflowState = { actors: { hero: structuredClone(hero) }, fear: { value: 0, max: 12 }, sources: {}, quantities: {} };
  return { actor: 'hero', character: { class: 'Wizard', subclass: '', ancestries: [], community: '' }, state,
    queries: { hasFeature: () => false, hasSheetFeature: () => false, hasCard: () => false, inLoadout: () => false, equipped: () => false, loadoutCount: () => 0, cardCount: () => 0, weaponDie: () => 0 },
    interactions: {
      requestAmount: request => { requests.amounts.push(request); return answers.amount === 'cancel' ? CANCELLED : answers.amount ?? 2; },
      requestChatRoll: request => { requests.chat.push(request); return answers.chat ?? true; },
    } };
}

function source(automation: Automation): RuntimeSource {
  validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'domain-cards', entries: [{ id: 'src', name: 'Source', automation }] });
  return { key: 'src-1', kind: 'card', id: 'src', name: 'Source', category: 'domain-cards', automation, inventory: false };
}

describe('D2-c2 resource roll conversion', () => {
  const action = (extra: Record<string, unknown>) => ({ actions: [{ id: 'go', label: 'Roar', ...extra }] });

  it('converts a typed resource roll into an amount, a host-rolled damage roll and the payment, without a report', () => {
    const go = rule(convert(action({ resourceRoll: { resource: 'stress', sides: 20, bonusPerDie: 2, type: 'magic' }, cost: { hope: 1 } })), 'action-go');
    expect(go.steps).toEqual([
      { type: 'requestAmount', prompt: 'Stress to mark', min: 1, max: { expr: 'actor.tracks.stress.max - actor.tracks.stress.marked' }, maxLimit: 1000,
        as: 'amount', unavailable: 'Not enough free Stress', submit: 'Mark Stress and roll' },
      { type: 'requestChatRoll', label: 'Roar', count: { expr: 'results.amount' }, sides: 20, spent: 'Stress', damage: 'magic', bonus: { expr: 'results.amount * 2' } },
      { type: 'spend', resource: { track: 'hope' }, amount: 1 },
      { type: 'spend', resource: { track: 'stress' }, amount: { expr: 'results.amount' } }]);
    expect(go.presentation).toEqual({ noReport: true });
  });

  it('converts Hope dice as a Hope resource roll of its type and leaves an untyped roll without the damage flag', () => {
    expect(rule(convert(action({ hopeDice: { sides: 6, type: 'physical' } })), 'action-go').steps.slice(0, 2)).toEqual([
      { type: 'requestAmount', prompt: 'Hope to spend', min: 1, max: { expr: 'actor.tracks.hope.current' }, maxLimit: 1000, as: 'amount',
        unavailable: 'Not enough Hope', submit: 'Spend Hope and roll' },
      { type: 'requestChatRoll', label: 'Roar', count: { expr: 'results.amount' }, sides: 6, spent: 'Hope', damage: 'physical' }]);
    expect(rule(convert(action({ resourceRoll: { resource: 'hope', sides: 4 } })), 'action-go').steps[1]).not.toHaveProperty('damage');
  });

  it('places the chosen amount where v1 pays it: in the cost order, before the uses and steps', () => {
    const go = rule(convert({ uses: { max: 1, per: 'rest' }, ...action({ resourceRoll: { resource: 'hope', sides: 6 }, cost: { stress: 1 },
      steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }) }), 'action-go');
    expect(go.steps.map(step => step.type)).toEqual(['requestAmount', 'requestChatRoll', 'spend', 'spend', 'use', 'change']);
  });

  it('runs: asks for the amount, posts the damage roll before it pays, and cancels or fails without paying', async () => {
    const converted = convert(action({ resourceRoll: { resource: 'hope', sides: 6, bonusPerDie: 1, type: 'magic' } }));
    const requests = { amounts: [] as AmountRequest[], chat: [] as ChatRollRequest[] };
    const result = await runRule(context(requests, { amount: 3 }), source(converted), 'action-go');
    expect(result.status).toBe('completed');
    expect(requests.amounts).toEqual([{ prompt: 'Hope to spend', min: 1, max: 4, as: 'amount', submit: 'Spend Hope and roll' }]);
    expect(requests.chat).toEqual([{ label: 'Roar', count: 3, sides: 6, spent: 'Hope', damage: 'magic', bonus: 3, origin: { source: 'src-1', rule: 'action-go' } }]);
    const operations = result.status === 'completed' ? result.operations.map(operation => operation.type) : [];
    expect(operations).toEqual(['requestChatRoll', 'spend']);

    const cancelled = { amounts: [] as AmountRequest[], chat: [] as ChatRollRequest[] };
    expect((await runRule(context(cancelled, { amount: 'cancel' }), source(converted), 'action-go')).status).toBe('cancelled');
    expect(cancelled.chat).toEqual([]);
    const unsent = { amounts: [] as AmountRequest[], chat: [] as ChatRollRequest[] };
    const failed = await runRule(context(unsent, { amount: 2, chat: false }), source(converted), 'action-go');
    expect(failed.status).toBe('failed');
    expect(failed.status === 'failed' ? failed.diagnostics[0].message : '').toBe('The roll was not sent');
  });

  it.each([
    ['a roll on a class feature', action({ resourceRoll: { resource: 'hope', sides: 6 } }), 'classes', 'v1-ambiguous'],
    ['a zero bonus per die with too many sides', action({ resourceRoll: { resource: 'hope', sides: 2000 } }), 'domain-cards', 'v1-dice'],
    ['a fractional bonus per die', action({ resourceRoll: { resource: 'hope', sides: 6, bonusPerDie: 0.5 } }), 'domain-cards', 'v1-bounds'],
    ['Hope dice with an unknown type', action({ hopeDice: { sides: 6, type: 'fire' } }), 'domain-cards', 'v1-unsupported|one of'],
    ['an unknown key', action({ resourceRoll: { resource: 'hope', sides: 6, extra: 1 } }), 'domain-cards', 'v1-unsupported'],
  ])('rejects %s at the original path', (_name, input, category, code) => {
    const message = reason(() => convert(input, category as Category));
    expect(message).toMatch(new RegExp(`${code}|resourceRoll|hopeDice`));
    expect(message).toMatch(/\/actions\/0\/(resourceRoll|hopeDice)/);
  });
});

describe('D2-c2 option conversion', () => {
  it('converts allResourceDice into a guarded roll of the whole pool, ahead of the option\'s other steps', () => {
    const option = rule(convert({ resources: [{ id: 'pool', label: 'Pool', initial: 0 }], rollOptions: [{ id: 'all', label: 'All', roll: 'damage',
      allResourceDice: { resource: 'pool', sides: 8 }, value: 1, multiplier: 2, steps: [{ op: 'clear', resource: 'pool', amount: 'all' }] }] }), 'option-all');
    // The guard follows the roll modifier: a leading require is a row blocker that outranks uses and costs, which v1 does not do for a short pool.
    expect(option.steps.map(step => step.type)).toEqual(['rollModifier', 'require', 'outgoingDamage', 'change']);
    expect(option.steps[1]).toEqual({ type: 'require', when: { expr: 'resources["pool"] >= 1' }, unavailable: '{source}: no dice left' });
    expect(option.steps[0]).toEqual({ type: 'rollModifier', value: 1, dice: { count: { expr: 'resources["pool"]' }, sides: 8 } });
  });

  it('converts the linked damage with the default multiplier, an explicit one and the quantity', () => {
    const converted = convert({ rollOptions: [
      { id: 'a', label: 'A', roll: 'attack', linkedDamageTrait: 'Strength' },
      { id: 'b', label: 'B', roll: 'attack', linkedDamageTrait: 'Agility', linkedDamageMultiplier: 3 },
      { id: 'c', label: 'C', roll: 'attack', linkedDamageTrait: 'Strength', quantity: { resource: 'stress', label: 'Uses', max: 2 } },
      { id: 'd', label: 'D', roll: 'attack', linkedDamageTrait: 'Strength', input: { label: 'Amount', min: 0, max: 2, default: 1 } }] });
    const linked = (id: string) => rule(converted, `option-${id}`).steps.find(step => step.type === 'outgoingDamage');
    expect(linked('a')).toEqual({ type: 'outgoingDamage', linkedDamage: { expr: '2 * actor.stats.traits.Strength' } });
    expect(linked('b')).toEqual({ type: 'outgoingDamage', linkedDamage: { expr: '3 * actor.stats.traits.Agility' } });
    expect(linked('c')).toEqual({ type: 'outgoingDamage', linkedDamage: { expr: '2 * results.quantity * actor.stats.traits.Strength' } });
    expect(linked('d')).toEqual({ type: 'outgoingDamage', linkedDamage: { expr: '2 * actor.stats.traits.Strength' } });
  });

  it('converts combo into the outgoingDamage setting, together with the other damage settings', () => {
    const converted = convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', combo: true, proficiency: 1, cost: { stress: 1 } },
      { id: 'b', label: 'B', roll: 'damage', combo: false, value: 1 }] });
    expect(rule(converted, 'option-a').steps).toContainEqual({ type: 'outgoingDamage', proficiency: 1, combo: true });
    expect(rule(converted, 'option-b').steps.some(step => step.type === 'outgoingDamage')).toBe(false);
  });

  it('evaluates the linked damage while the option runs and emits it as a number', async () => {
    const converted = convert({ rollOptions: [{ id: 'c', label: 'C', roll: 'attack', linkedDamageTrait: 'Strength',
      quantity: { resource: 'stress', label: 'Uses', max: 3 } }] });
    const requests = { amounts: [] as AmountRequest[], chat: [] as ChatRollRequest[] };
    const roll = { kind: 'action', tags: ['attack'], weapon: false, magic: false, weaponName: '', weaponRange: '', ownWeapon: false, damageSource: '', spellCard: '', spellDomain: '',
      total: 0, hasDuality: false, hope: 0, fear: 0, critical: false, outcome: '', successKnown: false, success: false, difficulty: 0, dice: [] };
    const result = await runRule(context(requests, { amount: 3 }), source(converted), 'option-c', { roll } as never);
    expect(result.status === 'completed' ? result.operations.find(operation => operation.type === 'outgoingDamage') : undefined)
      .toMatchObject({ type: 'outgoingDamage', linkedDamage: 18 });
  });

  it('fails an option whose pool is empty with the row message of the source', async () => {
    const converted = convert({ resources: [{ id: 'pool', label: 'Pool', initial: 0 }], rollOptions: [{ id: 'all', label: 'All', roll: 'damage',
      allResourceDice: { resource: 'pool', sides: 8 } }] });
    const requests = { amounts: [] as AmountRequest[], chat: [] as ChatRollRequest[] };
    const roll = { kind: 'damage', tags: ['damage'], weapon: true, magic: false, weaponName: 'Sword', weaponRange: 'Melee', ownWeapon: true, damageSource: '', spellCard: '', spellDomain: '',
      total: 0, hasDuality: false, hope: 0, fear: 0, critical: false, outcome: '', successKnown: false, success: false, difficulty: 0, dice: [] };
    const result = await runRule(context(requests), source(converted), 'option-all', { roll } as never);
    expect(result.status).toBe('failed');
    expect(result.status === 'failed' ? [result.diagnostics[0].code, result.diagnostics[0].message] : []).toEqual(['unavailable', 'Source: no dice left']);
  });
});

describe('D2-c2 validation of the new step fields', () => {
  const catalogWith = (step: Record<string, unknown>, trigger: Record<string, unknown> = { type: 'action' }, presentation?: Record<string, unknown>) => ({
    format: 'dmmap-daggerheart', version: 2, category: 'domain-cards',
    entries: [{ id: 'x', name: 'X', automation: withTexts({ rules: [{ id: 'r', label: 'R', trigger, ...presentation && { presentation }, steps: [step] }] }, 'X') }] });
  const before = { type: 'roll', phase: 'before', on: 'damage', activation: 'optional' };

  it('accepts the new fields', () => {
    for (const step of [
      { type: 'requestChatRoll', label: 'L', count: 2, sides: 6, damage: 'magic', bonus: 4, spent: 'Hope' },
      { type: 'requestAmount', prompt: 'P', min: 1, max: 3, as: 'a', submit: 'Go' },
      { type: 'require', when: true, unavailable: 'No' }])
      expect(() => validateCatalog(catalogWith(step))).not.toThrow();
    for (const step of [{ type: 'outgoingDamage', combo: true }, { type: 'outgoingDamage', linkedDamage: 4 }, { type: 'outgoingDamage', linkedDamage: { expr: '2 * actor.stats.traits.Strength' } },
      { type: 'require', when: { expr: 'actor.level > 1' }, unavailable: '{source}: no' }])
      expect(() => validateCatalog(catalogWith(step, before))).not.toThrow();
    expect(() => validateCatalog(catalogWith({ type: 'spend', resource: { track: 'stress' }, amount: 1 }, { type: 'action' }, { noReport: true }))).not.toThrow();
  });

  it.each([
    [{ type: 'requestChatRoll', label: 'L', count: 1, damage: 'fire' }, 'schema', ''],
    [{ type: 'requestChatRoll', label: 'L', count: 1, spent: ' ' }, 'schema', ''],
    [{ type: 'requestChatRoll', label: 'L', count: 1, bonus: { expr: 'true' } }, 'type', ''],
    [{ type: 'requestAmount', prompt: 'P', min: 1, max: 3, as: 'a', submit: '  ' }, 'schema', ''],
    [{ type: 'require', when: true, unavailable: ' ' }, 'schema', ''],
    [{ type: 'requestChatRoll', label: 'L', count: 2, spent: 'Hope' }, 'value', 'A spent or damage roll requires sides'],
    [{ type: 'requestChatRoll', label: 'L', count: 2, sides: 6, spent: 'Hope', keep: 1 }, 'value', 'A spent or damage roll cannot keep dice or add a base'],
    [{ type: 'requestChatRoll', label: 'L', count: 2, sides: 6, spent: 'Hope', base: { label: 'B', value: 1 } }, 'value', 'A spent or damage roll cannot keep dice or add a base'],
    // A damage roll without spent is v1's host-rolled feature damage (task G2c); keep and base still reject.
    [{ type: 'requestChatRoll', label: 'L', count: 2, sides: 6, damage: 'magic', keep: 1 }, 'value', 'A spent or damage roll cannot keep dice or add a base'],
    [{ type: 'requestChatRoll', label: 'L', count: 2, sides: 6, bonus: 1 }, 'value', 'bonus requires spent or damage'],
    [{ type: 'requestChatRoll', label: 'L', count: 2, sides: 6, spent: 'Hope', bonus: -1 }, 'schema', ''],
    [{ type: 'require', when: { expr: 'actor.level' }, unavailable: 'No' }, 'type', ''],
  ])('rejects %j', (step, code, message) => {
    const found = reason(() => validateCatalog(catalogWith(step as Record<string, unknown>)));
    expect(found).toContain('/rules/0/steps/0');
    if (message) expect(found).toContain(`${code} `), expect(found).toContain(message);
  });

  it.each([
    [{ type: 'outgoingDamage', combo: false }, ''],
    [{ type: 'outgoingDamage', linkedDamage: { expr: 'true' } }, ''],
  ])('rejects the outgoingDamage setting %j', (step, message) => {
    const found = reason(() => validateCatalog(catalogWith(step as Record<string, unknown>, before)));
    expect(found).toContain('/rules/0/steps/0');
    if (message) expect(found).toContain(message);
  });

  it('rejects noReport unless it is true on a user-invoked rule', () => {
    expect(reason(() => validateCatalog(catalogWith({ type: 'spend', resource: { track: 'stress' }, amount: 1 }, { type: 'action' }, { noReport: false })))).toContain('/presentation/noReport');
    expect(reason(() => validateCatalog(catalogWith({ type: 'spend', resource: { track: 'stress' }, amount: 1 }, before, { noReport: true })))).toContain('noReport must be true and only applies to action and after-roll rules');
  });

  it('still requires one setting on outgoingDamage', () => {
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage' }, before)))).toContain('rules/0/steps/0');
  });
});
