// Reusable effect extensions: `counterMax`, effect.expired consequences, a branch on `hasPool` and the watch rule producer
// (browser half; the host half is HostEffectLifecycleTest). Catalog-derived automation is frozen in test-support/fixtures/automation/effect-extensions.json.
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet, type Feature } from '../daggerheart/data';
import { applyRest } from '../daggerheart/engine';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { holdsBrowserWatch, settleEffects, takeLifecycleReports, watchRuns } from '../daggerheart/automation/lifecycle';
import { syncEffectDependencies } from '../daggerheart/engine';
import { counterOverride, runRule } from './runtime';
import type { Automation, Effect, Rule } from './schema';
import { validateCatalog } from './validate';
import { withTexts } from '../test-support/automation-texts';
import FIXTURES from '../test-support/fixtures/automation/effect-extensions.json';

/** A fresh copy of a frozen automation block. */
const frozen = (name: keyof typeof FIXTURES): Automation => structuredClone(FIXTURES[name]) as unknown as Automation;

function sheet(): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeArmor = undefined; c.carriedArmor = []; c.activeWeapons = []; c.carriedWeapons = [];
  return c;
}

function reject(fn: () => unknown): { path: string; code: string; message: string } {
  try { fn(); } catch (error) {
    expect(error).toBeInstanceOf(CatalogValidationError);
    const { path, code, message } = (error as CatalogValidationError).diagnostics[0];
    return { path, code, message };
  }
  throw new Error('accepted');
}

// A v2 automation carries its required texts, as the row shows them.
const feature = (name: string, automation: Automation): Feature => ({ name, text: '', automation: withTexts(automation, name) } as Feature);

describe('counterMax', () => {
  it('raises a v2 source\'s counter in the runtime from a v2 overrider while the overrider is active', async () => {
    const target: Automation = { rules: [
      { id: 'limits', trigger: { type: 'passive' }, steps: [{ type: 'counter', id: 'source', max: 1, per: 'longRest' }] },
      { id: 'heal', label: 'Heal', trigger: { type: 'action' }, steps: [{ type: 'use', counter: 'source' }] },
    ] };
    for (const override of [frozen('sparingTouchOverride')]) {
      const c = sheet();
      c.features = [feature('Sparing Touch', target), feature('Devout', override)];
      syncAutomationState(c);
      const { sources } = sheetSources(c);
      const ctx = sheetContext(c, { sources });
      const source = sources.find(item => item.name === 'Sparing Touch')!;
      expect(counterOverride(ctx, source, 'source')).toBe(2);
      expect(counterOverride(ctx, source, 'other')).toBe(0);
      const first = await runRule(ctx, source, 'heal');
      expect(first.status).toBe('completed');
      const second = await runRule({ ...ctx, state: first.status === 'completed' ? first.state : ctx.state }, source, 'heal');
      expect(second.status).toBe('completed');
      const third = await runRule({ ...ctx, state: second.status === 'completed' ? second.state : ctx.state }, source, 'heal');
      expect(third.status).toBe('failed');
    }
    // Without the overrider (or on a vault card, which is not active) the declared maximum stands.
    const c = sheet();
    c.features = [feature('Sparing Touch', target)];
    c.vault = [{ name: 'Devout card', domain: 'Splendor', level: 1, recall: 0, type: 'ability', text: '',
      automation: frozen('sparingTouchCardOverride') } as unknown as CharacterSheet['vault'][number]];
    syncAutomationState(c);
    const { sources } = sheetSources(c);
    expect(counterOverride(sheetContext(c, { sources }), sources.find(item => item.name === 'Sparing Touch')!, 'source')).toBe(0);
  });

  it('accepts counterMax only directly in an unconditional passive rule', () => {
    const catalogOf = (rule: Rule) => ({ format: 'dmmap-daggerheart', version: 2, category: 'classes', entries: [{ id: 'x', name: 'X', automation: { rules: [rule] } }] });
    const step = { type: 'counterMax', source: 'feat:Sparing Touch', counter: 'source', max: 2 } as const;
    expect(() => validateCatalog(catalogOf({ id: 'a', trigger: { type: 'passive' }, steps: [step] }))).not.toThrow();
    for (const rule of [
      { id: 'a', trigger: { type: 'passive' }, condition: { expr: 'actor.level > 1' }, steps: [step] },
      { id: 'a', trigger: { type: 'passive' }, steps: [{ type: 'branch', condition: true, then: [step] }] },
    ] as Rule[])
      expect(reject(() => validateCatalog(catalogOf(rule)))).toMatchObject({ code: 'context', message: 'counterMax must be directly in an unconditional passive rule' });
    expect(reject(() => validateCatalog(catalogOf({ id: 'a', trigger: { type: 'passive' }, steps: [{ ...step, source: 'card:Copycat/X' }] }))).code).toBe('schema');
  });
});

describe('effect.expired consequences (Wild Surge)', () => {
  const surge = () => frozen('wildSurge');
  const definition = (): Effect => {
    const step = surge().rules.find(rule => rule.id === 'action-use')!.steps.find(item => item.type === 'applyEffect');
    return (step as Extract<Rule['steps'][number], { type: 'applyEffect' }>).effect;
  };

  /** The sheet with the Wild Surge card and its effect applied as the batch stores it, the pool at `pool`. */
  function surging(pool: number): CharacterSheet {
    const c = sheet();
    c.stress.on = 1;
    c.loadout = [{ name: 'Wild Surge', domain: 'Sage', level: 7, recall: 2, type: 'spell', text: '', catalog: { id: 'wild-surge', category: 'domain-cards' },
      automation: surge() } as unknown as CharacterSheet['loadout'][number]];
    c.resources = { 'wild-surge': pool };
    const { duration, ...rest } = definition();
    c.effects = [{ ...rest, id: 'surge-1', until: duration, source: 'Wild Surge', sourceActorId: 'self', params: {} } as unknown as CharacterSheet['effects'][number]];
    syncAutomationState(c);
    (c.effects[0] as { sourceKey?: string }).sourceKey = c.loadout[0].instanceId;
    return c;
  }

  it('lasts while the pool is 1-6 and carries two consequences', () => {
    const effect = definition();
    expect(effect.while).toEqual({ expr: '(resources["wild-surge"] > 0) && (resources["wild-surge"] <= 6)' });
    expect(effect.automation!.rules.filter(rule => rule.trigger.type === 'event').map(rule => [rule.id, rule.condition, rule.steps])).toEqual([
      ['surge-exceeded', { expr: 'event.effect.cause == "lifecycle" && resources["wild-surge"] > 6' }, [
        { type: 'report', text: 'Wild Surge exceeded 6: the form ends and you mark an additional Stress.' },
        { type: 'change', resource: { track: 'stress' }, operation: 'mark', amount: 1 },
        { type: 'change', resource: { resource: 'wild-surge' }, operation: 'set', amount: 0 }]],
      ['surge-rest', { expr: 'event.effect.cause == "duration"' }, expect.any(Array)],
    ]);
  });

  it('ends past 6 with a Stress and an empty pool (the browser settling)', () => {
    for (const pool of [3, 6, 7, 9]) {
      const c = surging(pool);
      const result = settleEffects(c);
      expect(result.problems).toEqual([]);
      // Above 6 marks a Stress, empties the pool and ends the form; otherwise nothing.
      expect([c.effects.length, c.stress.on, c.resources!['wild-surge']], String(pool)).toEqual(pool > 6 ? [0, 2, 0] : [1, 1, pool]);
      expect(result.reports).toEqual(pool > 6 ? ['Wild Surge exceeded 6: the form ends and you mark an additional Stress.'] : []);
    }
    // The sheet's own settling queues the line for the sheet view to post.
    const local = surging(7);
    syncEffectDependencies(local);
    expect(takeLifecycleReports(local)).toEqual(['Wild Surge exceeded 6: the form ends and you mark an additional Stress.']);
    expect(takeLifecycleReports(local)).toEqual([]);
    // An empty pool ends it without consequences.
    const empty = surging(0);
    settleEffects(empty);
    expect([empty.effects.length, empty.stress.on]).toEqual([0, 1]);
  });

  it('marks a Stress and empties the pool at a rest', () => {
    for (const kind of ['short', 'long'] as const) {
      const v2c = surging(4);
      const lines = applyRest(v2c, kind);
      // The form ends, a Stress is marked and the pool empties.
      expect([v2c.effects.length, v2c.stress.on, v2c.resources!['wild-surge']]).toEqual([0, 2, 0]);
      expect(lines).toEqual(['Wild Surge ends at rest: mark an additional Stress.']);
    }
  });

  it('accepts only consequences the lifecycle applies in an effect.expired rule', () => {
    const catalogOf = (steps: unknown[]) => ({ format: 'dmmap-daggerheart', version: 2, category: 'classes',
      entries: [{ id: 'x', name: 'X', automation: withTexts({ rules: [{ id: 'gone', trigger: { type: 'event', event: 'effect.expired' }, steps }] }, 'X') }] });
    expect(() => validateCatalog(catalogOf([{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1 }, { type: 'report', text: 'Gone.' }]))).not.toThrow();
    for (const step of [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: { expr: 'actor.level' } },
      { type: 'changeFear', operation: 'gain', amount: 1 }, { type: 'report', text: 'Gone {x}.', values: { x: 1 } }])
      expect(reject(() => validateCatalog(catalogOf([step]))).code).toBe('context');
  });
});

describe('branch on hasPool', () => {
  it('gains in the pool with a source that defines it, else applies the effect', async () => {
    for (const definer of [undefined, frozen('slayerDicePool')]) {
      const c = sheet();
      c.features = [feature('Training', frozen('training')), ...definer ? [feature('Pool', definer)] : []];
      syncAutomationState(c);
      const { sources } = sheetSources(c);
      const ctx = sheetContext(c, { sources });
      expect(ctx.queries.hasPool!('slayer-dice')).toBe(!!definer);
      const result = await runRule(ctx, sources.find(item => item.name === 'Training')!, 'action-train');
      expect(result.status, JSON.stringify(result)).toBe('completed');
      const operations = result.status === 'completed' ? result.operations.map(op => op.type) : [];
      // The gain while some active source defines the resource, else the Slayer Die effect.
      expect(operations).toEqual(definer ? ['change'] : ['applyEffect']);
    }
  });
});

describe('host-applied watch rules (Vowkeeper’s Panoply)', () => {
  const panoply = { name: 'Vowkeeper’s Panoply' };

  it('leaves host-applied watch rules to the host and resolves equipped() to the catalog ID', () => {
    const automation = frozen('vowkeepersPanoply');
    const armor = { name: panoply.name, score: 5, major: 11, severe: 27, tier: 3, catalog: { id: 'vowkeepers-panoply', category: 'armor' },
      automation } as unknown as NonNullable<CharacterSheet['activeArmor']>;
    const before = sheet();
    before.carriedArmor = [armor];
    syncAutomationState(before);
    const after = structuredClone(before);
    after.activeArmor = after.carriedArmor.pop();
    syncAutomationState(after);
    const { sources } = sheetSources(after);
    const source = sources.find(item => item.kind === 'armor')!;
    expect(source.id).toBe('vowkeepers-panoply');
    const rule = source.automation.rules.find(item => item.id === 'equip-effect')!;
    expect(rule.trigger.type === 'watch' && sheetContext(after, { sources }).queries.equipped('armor', source.id)).toBe(true);
    // Both rules are host-applied: the browser producer runs neither.
    expect(watchRuns(before, after).runs).toEqual([]);
  });

  it('removes only the effects of its key the running source applied with fromSource', async () => {
    const remover = (fromSource: boolean): Automation => ({ rules: [{ id: 'drop', label: 'Drop', trigger: { type: 'action' },
      steps: [{ type: 'removeEffect', key: 'Oathbound', ...fromSource && { fromSource: true as const } }] }] });
    for (const fromSource of [true, false]) {
      const c = sheet();
      c.features = [feature('Vow', remover(fromSource))];
      syncAutomationState(c);
      const key = c.features[0].instanceId!;
      c.effects = [{ id: 'own', key: 'Oathbound', name: 'Oathbound', kind: 'buff', until: 'manual', sourceKey: key } as never,
        { id: 'player', name: 'Oathbound', kind: 'buff', until: 'manual' } as never];
      const { sources } = sheetSources(c);
      const result = await runRule(sheetContext(c, { sources }), sources[0], 'drop');
      const removed = result.status === 'completed' ? result.operations.filter(op => op.type === 'removeEffect').map(op => op.id) : [];
      expect(removed.sort(), String(fromSource)).toEqual(fromSource ? ['own'] : ['own', 'player']);
    }
  });

  it('skips sheets without a browser-run watch rule before building any source', () => {
    const plain = sheet();
    expect(holdsBrowserWatch(plain)).toBe(false);
    const armor = { name: panoply.name, instanceId: 'armor-1', automation: frozen('vowkeepersPanoply') } as never;
    plain.activeArmor = armor;
    // Host-applied rules (the panoply's) are not the browser's.
    expect(holdsBrowserWatch(plain)).toBe(false);
    // (A literal core track change is host-applied; an expression amount keeps the rule the browser's.)
    plain.activeArmor = { name: 'X', automation: { rules: [{ id: 'w', trigger: { type: 'watch', condition: true, edge: 'enter' },
      steps: [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: { expr: '1' } }] }] } } as never;
    expect(holdsBrowserWatch(plain)).toBe(true);
  });

  it('runs a browser-run watch rule on its edge, including for a source that left the sheet', () => {
    const watch = (edge: 'enter' | 'exit'): Rule => ({ id: `w-${edge}`, trigger: { type: 'watch', condition: { expr: 'equipped("armor", source.id)' }, edge },
      steps: [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: { expr: '1' } }] });
    const armor = { name: 'Plate', score: 5, major: 11, severe: 27, tier: 3, catalog: { id: 'plate', category: 'armor' },
      automation: withTexts({ rules: [watch('enter'), watch('exit')] }, 'Plate') } as unknown as NonNullable<CharacterSheet['activeArmor']>;
    const off = sheet();
    off.carriedArmor = [armor];
    syncAutomationState(off);
    const on = structuredClone(off);
    on.activeArmor = on.carriedArmor.pop();
    syncAutomationState(on);
    expect(watchRuns(off, on).runs.map(run => run.rule.id)).toEqual(['w-enter']);
    expect(watchRuns(on, off).runs.map(run => run.rule.id)).toEqual(['w-exit']);
    expect(watchRuns(on, on).runs).toEqual([]);
    // A switch of the equipped row to automation without rules is no edge: only the watched state crosses one.
    const unsupportedOn = structuredClone(on);
    unsupportedOn.activeArmor!.automation = { modifiers: [] } as never;
    expect(watchRuns(unsupportedOn, on).runs).toEqual([]);
    expect(watchRuns(on, unsupportedOn).runs).toEqual([]);
    const unsupportedOff = structuredClone(off);
    unsupportedOff.carriedArmor[0].automation = { modifiers: [] } as never;
    expect(watchRuns(unsupportedOff, on).runs.map(run => run.rule.id)).toEqual(['w-enter']);
    const dropped = structuredClone(on);
    dropped.activeArmor = undefined;
    expect(watchRuns(on, dropped).runs.map(run => [run.rule.id, run.source.name])).toEqual([['w-exit', 'Plate']]);
  });
});
