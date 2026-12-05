// Shared and cross-source resource pools and the ownerless core tracks (scars, permanentHp) in the runtime.
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Shared and cross-source pools".
import { describe, expect, it } from 'vitest';
import { buildBatch } from '../daggerheart/automation/batch';
import type { ActorSnapshot } from './evaluate';
import { collectPassiveStats, resolvePool, runRule, type RuntimeContext, type RuntimeResult, type RuntimeSource, type WorkflowState } from './runtime';
import type { Automation, Rule, Step } from './schema';
import { validateCatalog } from './validate';
import { withTexts } from '../test-support/automation-texts';

const traits = { Agility: 0, Strength: 0, Finesse: 0, Instinct: 0, Presence: 0, Knowledge: 0 };
const hero = (): ActorSnapshot => ({
  id: 'hero', name: 'Hero', level: 3, tier: 2, base: { proficiency: 1, spellcast: 0, traits },
  stats: { proficiency: 1, spellcast: 0, evasion: 10, armorScore: 3, majorThreshold: 8, severeThreshold: 15, traits },
  tracks: { hp: { marked: 1, max: 6 }, stress: { marked: 0, max: 6 }, armor: { marked: 0, max: 3 }, hope: { current: 5, max: 5 },
    scars: { marked: 1, max: 6 }, permanentHp: { marked: 0, max: 6 } },
  effects: [],
});

function validated(name: string, automation: Automation, key: string, extra: Partial<RuntimeSource> = {}): RuntimeSource {
  // The rules carry their required texts, as the source shows them.
  withTexts(automation, name);
  validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'classes', entries: [{ id: key, name, automation }] });
  return { key, kind: 'feature', id: key, name, category: 'classes', automation, ...extra };
}

const passive = (...steps: Step[]): Rule => ({ id: 'pools', trigger: { type: 'passive' }, steps });
const action = (id: string, ...steps: Step[]): Rule => ({ id, label: id, trigger: { type: 'action' }, steps });

/** Warlock-like owner: shares the character pool `favor`. */
const patron = validated('Favor', { rules: [passive({ type: 'resource', id: 'favor', label: 'Favor', initial: 3, pool: 'favor' })] }, 'feat-1');
/** Summoner-like owner whose local ID differs from the pool ID, with a cap. */
const circles = validated('Summon Entity', { rules: [passive(
  { type: 'resource', id: 'first', label: 'First Circle', initial: 0, max: { expr: 'actor.level' }, pool: 'summoner-circle-1' })] }, 'feat-2');

function state(sources: WorkflowState['sources'] = {}, pools?: Record<string, number>): WorkflowState {
  return { actors: { hero: hero() }, fear: { value: 0, max: 12 }, sources, quantities: {}, ...pools && { pools } };
}

function context(sources: RuntimeSource[], pools?: Record<string, number>): RuntimeContext {
  return {
    actor: 'hero', character: { class: 'Warlock', subclass: '', ancestries: [], community: '' },
    queries: { hasFeature: () => false, hasSheetFeature: () => false, hasCard: () => false, inLoadout: () => false, equipped: () => false,
      loadoutCount: () => 0, cardCount: () => 0, weaponDie: () => 0 },
    state: state({}, pools), sources: Object.fromEntries(sources.map(source => [source.key, source])),
  };
}

function completed(result: RuntimeResult) {
  if (result.status !== 'completed') throw new Error(`Expected completion, got ${JSON.stringify(result)}`);
  return result;
}
function failure(result: RuntimeResult) {
  if (result.status !== 'failed') throw new Error(`Expected failure, got ${JSON.stringify(result)}`);
  return result.diagnostics[0];
}

describe('shared pools: one source declares, another spends, reads and resets', () => {
  /** A different source spending and reading both pools through explicit bindings. */
  const binder = validated('Dark Aegis', { rules: [
    passive({ type: 'bindPool', id: 'favor', pool: 'favor', access: 'write' },
      { type: 'bindPool', id: 'spirits', pool: 'summoner-circle-1', access: 'read' }),
    action('spend', { type: 'spend', resource: { resource: 'favor' }, amount: 1 },
      { type: 'let', value: { expr: 'resources.favor * 10 + resources.spirits' }, as: 'held' }),
    action('sneak', { type: 'change', resource: { expr: 'resource("spirits")' }, operation: 'gain', amount: 1 }),
  ] }, 'feat-3');
  const resetter = validated('Dismissal', { rules: [
    passive({ type: 'bindPool', id: 'spirits', pool: 'summoner-circle-1', access: 'write' }),
    action('dismiss', { type: 'change', resource: { resource: 'spirits' }, operation: 'set', amount: 0 }),
  ] }, 'feat-4');
  const ownSpend = validated('Favor', { rules: [passive({ type: 'resource', id: 'favor', label: 'Favor', initial: 3, pool: 'favor' }),
    action('pay', { type: 'spend', resource: { resource: 'favor' }, amount: 1 })] }, 'feat-1');

  it('rejects one source binding the same pool twice', () => {
    expect(() => validated('Twice', { rules: [passive({ type: 'bindPool', id: 'a', pool: 'p', access: 'read' },
      { type: 'bindPool', id: 'b', pool: 'p', access: 'write' })] }, 'x')).toThrow(/is already bound/);
  });

  it('spends the character-level pool value, writing no source record', async () => {
    const ctx = context([patron, circles, binder], { favor: 2 });
    const result = completed(await runRule(ctx, binder, 'spend'));
    expect(result.results.held).toBe(10 + 0);
    expect(result.state.pools).toEqual({ favor: 1 });
    expect(result.state.sources).toEqual({});
    expect(result.operations).toEqual([{ type: 'spend', resource: { resource: { actor: 'hero', pool: 'favor' } },
      amount: 1, before: 2, after: 1 }]);
    expect(ctx.state.pools).toEqual({ favor: 2 });
  });

  it('the sharing source reaches the same value through its own resource ID', async () => {
    const result = completed(await runRule(context([ownSpend, binder], { favor: 2 }), ownSpend, 'pay'));
    expect(result.state.pools).toEqual({ favor: 1 });
    expect(result.operations[0]).toMatchObject({ resource: { resource: { pool: 'favor' } } });
  });

  it('uses the defining source\'s initial value and maximum while nothing is stored', async () => {
    const ctx = context([patron, circles, binder, resetter], { 'summoner-circle-1': 2 });
    expect(completed(await runRule(ctx, binder, 'spend')).results.held).toBe(20 + 2);
    const reset = completed(await runRule(ctx, resetter, 'dismiss'));
    expect(reset.state.pools).toEqual({ 'summoner-circle-1': 0 });
    expect(reset.operations[0]).toMatchObject({ type: 'change', operation: 'set', before: 2, after: 0 });
  });

  it('lets several active sources share one value; the last one defines it, as v1 does', async () => {
    const second = validated('Second Favor', { rules: [passive({ type: 'resource', id: 'tokens', label: 'Tokens', initial: 1, max: 1, pool: 'favor' })] }, 'feat-9');
    // Nothing stored: the last definition's initial value (1).
    expect(completed(await runRule(context([patron, second, circles, binder]), binder, 'spend')).state.pools).toEqual({ favor: 0 });
    // Two copies of the same item share one value.
    const copy = { ...patron, key: 'item-2' };
    const result = completed(await runRule(context([patron, copy, circles, binder], { favor: 2 }), binder, 'spend'));
    expect(result.state.pools).toEqual({ favor: 1 });
  });

  it('keeps the value while no sharing source is active, but cannot change it then', async () => {
    const stored = { ...patron, inactive: true };
    const reader = validated('Reader', { rules: [passive({ type: 'bindPool', id: 'favor', pool: 'favor', access: 'read' }),
      action('read', { type: 'let', value: { expr: 'resources.favor' }, as: 'held' })] }, 'feat-5');
    expect(completed(await runRule(context([stored, reader], { favor: 2 }), reader, 'read')).results.held).toBe(2);
    expect(failure(await runRule(context([stored, circles, binder], { favor: 2 }), binder, 'spend')))
      .toMatchObject({ code: 'reference', message: 'Resource unavailable: no active v2 source shares the pool "favor"' });
    expect(failure(await runRule(context([stored, reader]), reader, 'read')).message)
      .toBe('Resource unavailable: no active v2 source shares the pool "favor"');
  });

  it('sends the pool operation in the host batch without a source snapshot', async () => {
    const ctx = context([patron, circles, binder], { favor: 2 });
    const result = completed(await runRule(ctx, binder, 'spend'));
    const batch = buildBatch(ctx.state, result, { actor: 'hero', actors: { hero: 'pc-1' }, source: binder,
      sources: [patron, circles, binder], rule: 'spend' });
    expect(Object.keys(batch.sources)).toEqual(['feat-3']);
    expect(batch.operations[0]).toEqual({ type: 'spend', resource: { resource: { actor: 'pc-1', pool: 'favor' } }, amount: 1, before: 2, after: 1 });
  });

  it('fails a write through a read-only binding, even through a handle from an expression', async () => {
    const diagnostic = failure(await runRule(context([patron, circles, binder]), binder, 'sneak'));
    expect(diagnostic).toMatchObject({ code: 'resource', path: '/rules/2/steps/0',
      message: 'The pool binding for "summoner-circle-1" is read-only; bind it with access "write" to spend or change it' });
  });

  it('a borrowed card reaches the character\'s pools, and keeps only the pools it shares itself under its prefix', async () => {
    const scope = 'Copycat/Dark Army/';
    const borrowedBinder = { ...binder, key: 'card-1/borrowed', kind: 'borrowed' as const, poolScope: scope };
    expect(completed(await runRule(context([patron, circles, borrowedBinder], { favor: 2 }), borrowedBinder, 'spend')).state.pools)
      .toEqual({ favor: 1 });
    const borrowedSharer = { ...patron, key: 'card-1/borrowed/spell:x', kind: 'spell' as const, poolScope: scope };
    expect(resolvePool([patron, borrowedSharer, borrowedBinder], borrowedBinder, 'favor'))
      .toEqual({ key: `${scope}favor`, definition: { source: borrowedSharer, resource: 'favor' } });
    expect(resolvePool([patron, borrowedSharer, binder], binder, 'favor'))
      .toEqual({ key: 'favor', definition: { source: patron, resource: 'favor' } });
    const spent = completed(await runRule(context([patron, circles, borrowedSharer, borrowedBinder], { favor: 2, [`${scope}favor`]: 5 }), borrowedBinder, 'spend'));
    expect(spent.state.pools).toEqual({ favor: 2, [`${scope}favor`]: 4 });
  });

  it('reads a bound pool in a passive modifier (external @value binding)', () => {
    const ghost = validated('Ghost', { rules: [
      passive({ type: 'bindPool', id: 'ghosts', pool: 'summoner-circle-1', access: 'read' }),
      { id: 'evasion', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: { expr: 'min(resources.ghosts, 1)' } }] },
    ] }, 'feat-5');
    const ctx = context([circles, ghost], { 'summoner-circle-1': 2 });
    const values = collectPassiveStats(ctx, [ghost], ['evasion']);
    expect(values.diagnostics).toEqual([]);
    expect(values.operations).toEqual([expect.objectContaining({ type: 'modify', stat: 'evasion', value: 1 })]);
  });
});

describe('ownerless core tracks: scars and permanently marked HP', () => {
  const src = validated('Doom', { rules: [
    action('scar', { type: 'change', resource: { track: 'scars' }, operation: 'mark', amount: 3, as: 'gained' }),
    action('heal', { type: 'change', resource: { track: 'scars' }, operation: 'clear', amount: 5, as: 'healed' }),
    action('veil', { type: 'change', resource: { track: 'permanentHp' }, operation: 'mark', amount: 9, as: 'lost' },
      { type: 'let', value: { expr: 'actor.tracks.hp.marked' }, as: 'hp' }),
    action('pay', { type: 'spend', resource: { expr: 'track("scars")' }, amount: 1 }),
    action('unmark', { type: 'change', resource: { expr: 'track("permanentHp")' }, operation: 'clear', amount: 1 }),
  ] }, 'feat-1');

  it('marking scars crosses out Hope slots and loses Hope above the new maximum', async () => {
    const result = completed(await runRule(context([src]), src, 'scar'));
    expect(result.results.gained).toBe(3);
    expect(result.state.actors.hero.tracks).toMatchObject({ scars: { marked: 4, max: 6 }, hope: { current: 2, max: 2 } });
    expect(result.operations[0]).toMatchObject({ resource: { resource: { actor: 'hero', track: 'scars' } }, before: 1, after: 4 });
  });

  it('clearing scars restores Hope slots without granting Hope', async () => {
    const result = completed(await runRule(context([src]), src, 'heal'));
    expect(result.results.healed).toBe(1);
    expect(result.state.actors.hero.tracks).toMatchObject({ scars: { marked: 0 }, hope: { current: 5, max: 6 } });
  });

  it('permanently marking HP also marks that many HP, bounded by the HP slots', async () => {
    const result = completed(await runRule(context([src]), src, 'veil'));
    expect(result.results).toMatchObject({ lost: 6, hp: 6 });
    expect(result.state.actors.hero.tracks.permanentHp).toEqual({ marked: 6, max: 6 });
  });

  it('never pays a cost with them and never clears permanent HP, even through handles', async () => {
    expect(failure(await runRule(context([src]), src, 'pay')))
      .toMatchObject({ code: 'resource', message: 'Scars and permanently marked HP cannot pay a cost' });
    expect(failure(await runRule(context([src]), src, 'unmark')))
      .toMatchObject({ code: 'resource', message: 'Permanently marked HP can only be marked' });
  });

  it('fails visibly for an actor snapshot without the track', async () => {
    const ctx = context([src]);
    delete ctx.state.actors.hero.tracks.scars;
    expect(failure(await runRule(ctx, src, 'scar')))
      .toMatchObject({ code: 'reference', message: 'The scars track of actor "hero" is not available' });
  });
});
