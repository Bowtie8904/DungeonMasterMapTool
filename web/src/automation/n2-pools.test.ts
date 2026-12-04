// Shared pools: group caps and re-clamping, the clamping order of pools, and the gold core track. Contract:
// docs/AUTOMATION_V2_SCHEMA.md, "Shared and cross-source pools".
import { describe, expect, it } from 'vitest';
import type { ActorSnapshot } from './evaluate';
import { runRule, sharedPoolInitials, type RuntimeContext, type RuntimeResult, type RuntimeSource } from './runtime';
import type { Automation, Rule, Step } from './schema';
import { validateCatalog } from './validate';
import { withTexts } from '../test-support/automation-texts';

const traits = { Agility: 0, Strength: 0, Finesse: 0, Instinct: 0, Presence: 0, Knowledge: 0 };
const hero = (gold = 25): ActorSnapshot => ({
  id: 'hero', name: 'Hero', level: 3, tier: 2, base: { proficiency: 1, spellcast: 0, traits },
  stats: { proficiency: 1, spellcast: 0, evasion: 10, armorScore: 3, majorThreshold: 8, severeThreshold: 15, traits },
  tracks: { hp: { marked: 1, max: 6 }, stress: { marked: 0, max: 6 }, armor: { marked: 0, max: 3 }, hope: { current: 5, max: 5 },
    scars: { marked: 0, max: 6 }, permanentHp: { marked: 0, max: 6 }, gold: { current: gold } },
  effects: [],
});

function source(name: string, automation: Automation, key: string, extra: Partial<RuntimeSource> = {}): RuntimeSource {
  // The rules carry their required texts, as the source shows them.
  withTexts(automation, name);
  validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'classes', entries: [{ id: key, name, automation }] });
  return { key, kind: 'feature', id: key, name, category: 'classes', automation, ...extra };
}

const passive = (...steps: Step[]): Rule => ({ id: 'pools', trigger: { type: 'passive' }, steps });
const action = (id: string, ...steps: Step[]): Rule => ({ id, label: id, trigger: { type: 'action' }, steps });

function context(sources: RuntimeSource[], pools?: Record<string, number>, actor = hero()): RuntimeContext {
  return {
    actor: 'hero', character: { class: 'Summoner', subclass: '', ancestries: [], community: '' },
    queries: { hasFeature: () => false, hasSheetFeature: () => false, hasCard: () => false, inLoadout: () => false, equipped: () => false,
      loadoutCount: () => 0, cardCount: () => 0, weaponDie: () => 0 },
    state: { actors: { hero: actor }, fear: { value: 0, max: 12 }, sources: {}, quantities: {}, ...pools && { pools } },
    sources: Object.fromEntries(sources.map(item => [item.key, item])),
  };
}

function completed(result: RuntimeResult) {
  if (result.status !== 'completed') throw new Error(`Expected completion, got ${JSON.stringify(result)}`);
  return result;
}

describe('group caps and re-clamping', () => {
  const circles = source('Circles', { rules: [passive(
    { type: 'resource', id: 'red', label: 'Red', initial: 0, max: 5, group: 'Circles', groupMax: { expr: 'actor.level' }, pool: 'red' },
    { type: 'resource', id: 'blue', label: 'Blue', initial: 0, max: 5, group: 'Circles', groupMax: { expr: 'actor.level' }, pool: 'blue' }),
    action('blue', { type: 'change', resource: { resource: 'blue' }, operation: 'gain', amount: 3 }),
    action('setBlue', { type: 'change', resource: { resource: 'blue' }, operation: 'set', amount: 2 })] }, 'feat-1', { poolOrder: 0 });

  it('caps a gain at the room the group has left', async () => {
    const result = completed(await runRule(context([circles], { red: 2 }), circles, 'blue'));
    expect(result.state.pools).toEqual({ red: 2, blue: 1 });
    expect(result.operations[0]).toMatchObject({ requested: 3, amount: 1, before: 0, after: 1 });
    expect((await runRule(context([circles], { red: 2 }), circles, 'setBlue')).status).toBe('failed');
  });

  it('caps local resources by the other local resources of their group', async () => {
    const local = source('Local', { rules: [passive(
      { type: 'resource', id: 'a', label: 'A', initial: 3, group: 'G', groupMax: 4 },
      { type: 'resource', id: 'b', label: 'B', initial: 0, group: 'G', groupMax: 4 }),
      action('gain', { type: 'change', resource: { resource: 'b' }, operation: 'gain', amount: 5 })] }, 'feat-2');
    const result = completed(await runRule(context([local]), local, 'gain'));
    expect(result.state.sources['feat-2'].resources).toEqual({ b: 1 });
  });

  it('re-clamps stored pool values to their maximum and group room in declaration order, and stores absent initial values', () => {
    const extra = source('Extra', { rules: [passive({ type: 'resource', id: 'green', label: 'Green', initial: 1, max: { expr: 'actor.tier - 1' }, pool: 'green' })] },
      'feat-3', { poolOrder: 1 });
    // Level 3: red 2 and blue 4 (above its group room of 1) become 2 and 1; green has no stored value and starts at 1.
    expect(sharedPoolInitials(context([circles, extra], { red: 2, blue: 4 }))).toEqual(new Map([['blue', 1], ['green', 1]]));
    const lower = hero();
    lower.level = 1;
    expect(sharedPoolInitials(context([circles], { red: 2, blue: 0 }, lower))).toEqual(new Map([['red', 1]]));
  });
});

describe('declaration order for group clamping', () => {
  const declare = (key: string, order: number, id: string, max: number) => source(key, { rules: [passive(
    { type: 'resource', id, label: id, initial: 0, max, group: 'G', groupMax: 3, pool: id })] }, key, { poolOrder: order });

  it('clamps an ID at the position it was first declared, with its last definition\'s values (A(X), B(Y), C(X))', () => {
    // X keeps A's position (first) but takes C's maximum 2; Y comes second.
    const a = declare('a', 0, 'x', 5), b = declare('b', 1, 'y', 5), c = declare('c', 2, 'x', 2);
    expect(sharedPoolInitials(context([a, b, c], { x: 3, y: 3 }))).toEqual(new Map([['x', 2], ['y', 1]]));
    // Ranked by the defining (last) source instead, Y would be clamped first and keep 3.
  });

  it('a gain on a pool above its capacity sets min(capacity, before + n)', async () => {
    const grow = source('Grow', { rules: [passive({ type: 'resource', id: 'x', label: 'X', initial: 0, max: 5, group: 'G', groupMax: 3, pool: 'x' },
      { type: 'resource', id: 'y', label: 'Y', initial: 0, max: 5, group: 'G', groupMax: 3, pool: 'y' }),
    action('gain', { type: 'change', resource: { resource: 'y' }, operation: 'gain', amount: 1 })] }, 'g', { poolOrder: 0 });
    const result = completed(await runRule(context([grow], { x: 2, y: 3 }), grow, 'gain'));
    expect(result.operations[0]).toMatchObject({ before: 3, after: 1 });
  });
});

describe('the gold core track', () => {
  const purse = source('Purse', { rules: [
    action('pay', { type: 'spend', resource: { track: 'gold' }, amount: 10 }),
    action('earn', { type: 'change', resource: { track: 'gold' }, operation: 'gain', amount: { expr: 'actor.tracks.gold.current' } })] }, 'item-1');

  it('spends and gains coins without a maximum', async () => {
    const paid = completed(await runRule(context([purse]), purse, 'pay'));
    expect(paid.state.actors.hero.tracks.gold).toEqual({ current: 15 });
    expect(paid.operations[0]).toEqual({ type: 'spend', resource: { resource: { actor: 'hero', track: 'gold' } }, amount: 10, before: 25, after: 15 });
    const earned = completed(await runRule(context([purse]), purse, 'earn'));
    expect(earned.state.actors.hero.tracks.gold).toEqual({ current: 50 });
  });

  it('cannot pay more than the coins held and cannot be marked', async () => {
    expect((await runRule(context([purse], undefined, hero(9)), purse, 'pay')).status).toBe('failed');
    expect(() => source('Bad', { rules: [action('m', { type: 'change', resource: { track: 'gold' }, operation: 'mark', amount: 1 })] }, 'x'))
      .toThrow(/Gain Hope/);
  });
});
