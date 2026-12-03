// Task G3h: the reusable G3 extensions. `counterMax` (v1 `usesOverrides`) and the watch rule producer (v1 `equipEffect`): field
// conversions, browser parity with v1 and the browser half of the watch producer. The host half is HostEffectLifecycleTest.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet, type Feature } from '../daggerheart/data';
import { applyRest, usesMax, type Automation as V1Automation } from '../daggerheart/engine';
import { v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { holdsBrowserWatch, isHostWatch, settleEffects, takeLifecycleReports, watchRuns } from './lifecycle';
import { syncEffectDependencies } from '../daggerheart/engine';
import { counterOverride, runRule } from './runtime';
import type { Automation, Effect, Rule } from './schema';
import { validateCatalog } from './validate';

type Entry = { id: string; name: string; automation?: V1Automation; features?: { name: string; automation?: V1Automation }[] };
const catalog = (file: string): Entry[] =>
  JSON.parse(v1CatalogText(file)).entries;
const entry = (file: string, id: string): Entry => structuredClone(catalog(file).find(item => item.id === id)!);
const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/g3h-conversions.json', import.meta.url));

function sheet(): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeArmor = undefined; c.carriedArmor = []; c.activeWeapons = []; c.carriedWeapons = [];
  return c;
}

const v2 = (automation: unknown, category: Parameters<typeof convertV1Automation>[1]) =>
  convertV1Automation(structuredClone(automation), category, '/automation') as unknown as Automation;

function reject(fn: () => unknown): { path: string; code: string; message: string } {
  try { fn(); } catch (error) {
    expect(error).toBeInstanceOf(CatalogValidationError);
    const { path, code, message } = (error as CatalogValidationError).diagnostics[0];
    return { path, code, message };
  }
  throw new Error('converted');
}

const feature = (name: string, automation: unknown): Feature => ({ name, text: '', automation: automation as V1Automation } as Feature);

describe('G3h usesOverrides -> counterMax', () => {
  it('converts each entry to a counterMax of the named source\'s source counter', () => {
    const devout = entry('classes', 'seraph-divine-wielder-specialization').features![0];
    expect(v2(devout.automation, 'classes').rules).toEqual([{ id: 'uses-overrides', trigger: { type: 'passive' },
      steps: [{ type: 'counterMax', source: 'feat:Sparing Touch', counter: 'source', max: 2 }] }]);
    const virtuoso = entry('classes', 'bard-troubadour-mastery').features![0];
    expect(v2(virtuoso.automation, 'classes').rules[0].steps.map(step => step.type === 'counterMax' && step.source))
      .toEqual(['feat:Relaxing Song', 'feat:Epic Song', 'feat:Heartbreaking Song']);
  });

  it('rejects keys and amounts v1 cannot read as a uses override', () => {
    expect(reject(() => v2({ usesOverrides: { 'Sparing Touch': 2 } }, 'classes')).code).toBe('v1-reference');
    expect(reject(() => v2({ usesOverrides: { 'feat:Sparing Touch': 0 } }, 'classes')).code).toBe('v1-bounds');
    expect(reject(() => v2({ usesOverrides: { 'feat:Sparing Touch': 1.5 } }, 'classes')).code).toBe('v1-bounds');
  });

  it('keeps v1 usesMax on a mixed sheet: a v2 overrider raises a v1 source\'s uses, as the v1 overrider did', () => {
    const sparing = { uses: { max: 1, per: 'longRest' }, actions: [{ id: 'heal', label: 'Heal' }] } as V1Automation;
    for (const override of [{ usesOverrides: { 'feat:Sparing Touch': 2 } }, v2({ usesOverrides: { 'feat:Sparing Touch': 2 } }, 'classes')]) {
      const c = sheet();
      c.features = [feature('Sparing Touch', sparing), feature('Devout', override)];
      expect(usesMax(c, 'feat:Sparing Touch', sparing)).toBe(2);
      c.features = [feature('Sparing Touch', sparing)];
      expect(usesMax(c, 'feat:Sparing Touch', sparing)).toBe(1);
    }
  });

  it('raises a v2 source\'s counter in the runtime, from a v2 or a v1 overrider, while the overrider is active', async () => {
    const target: Automation = { rules: [
      { id: 'limits', trigger: { type: 'passive' }, steps: [{ type: 'counter', id: 'source', max: 1, per: 'longRest' }] },
      { id: 'heal', label: 'Heal', trigger: { type: 'action' }, steps: [{ type: 'use', counter: 'source' }] },
    ] };
    for (const override of [v2({ usesOverrides: { 'feat:Sparing Touch': 2 } }, 'classes'), { usesOverrides: { 'feat:Sparing Touch': 2 } }]) {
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
      automation: v2({ usesOverrides: { 'feat:Sparing Touch': 3 } }, 'domain-cards') } as unknown as CharacterSheet['vault'][number]];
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

describe('G3h surgeResource -> effect.expired consequences', () => {
  const surge = entry('domain-cards', 'wild-surge');
  const converted = () => v2(surge.automation, 'domain-cards');
  const definition = (): Effect => {
    const step = converted().rules.find(rule => rule.id === 'action-use')!.steps.find(item => item.type === 'applyEffect');
    return (step as Extract<Rule['steps'][number], { type: 'applyEffect' }>).effect;
  };

  /** The sheet with the Wild Surge card and its effect applied (v1, or v2 as the G1 batch stores it), the pool at `pool`. */
  function surging(version: 1 | 2, pool: number): CharacterSheet {
    const c = sheet();
    c.stress.on = 1;
    c.loadout = [{ name: 'Wild Surge', domain: 'Sage', level: 7, recall: 2, type: 'spell', text: '', catalog: { id: 'wild-surge', category: 'domain-cards' },
      automation: version === 1 ? surge.automation : converted() } as unknown as CharacterSheet['loadout'][number]];
    c.resources = { 'wild-surge': pool };
    const v1Effect = (surge.automation!.actions![0].steps![2] as unknown as { effect: Record<string, unknown> }).effect;
    if (version === 1) c.effects = [{ ...structuredClone(v1Effect), id: 'surge-1', source: 'Wild Surge' } as unknown as CharacterSheet['effects'][number]];
    else {
      const { duration, ...rest } = definition();
      c.effects = [{ ...rest, id: 'surge-1', until: duration, source: 'Wild Surge', sourceActorId: 'self', params: {} } as unknown as CharacterSheet['effects'][number]];
    }
    syncAutomationState(c);
    if (version === 2) (c.effects[0] as { sourceKey?: string }).sourceKey = c.loadout[0].instanceId;
    return c;
  }

  it('lasts while the pool is 1-6 and carries v1\'s two consequences', () => {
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

  it('ends past 6 with a Stress and an empty pool, as v1\'s host after the roll (the browser settling)', () => {
    for (const pool of [3, 6, 7, 9]) {
      const c = surging(2, pool);
      const result = settleEffects(c);
      expect(result.problems).toEqual([]);
      // v1 ArcanaSageRules.finishForms: above 6 marks a Stress, empties the pool and ends the form; otherwise nothing.
      expect([c.effects.length, c.stress.on, c.resources!['wild-surge']], String(pool)).toEqual(pool > 6 ? [0, 2, 0] : [1, 1, pool]);
      expect(result.reports).toEqual(pool > 6 ? ['Wild Surge exceeded 6: the form ends and you mark an additional Stress.'] : []);
    }
    // The sheet's own settling queues the line for the sheet view to post (v1 put it on the roll card).
    const local = surging(2, 7);
    syncEffectDependencies(local);
    expect(takeLifecycleReports(local)).toEqual(['Wild Surge exceeded 6: the form ends and you mark an additional Stress.']);
    expect(takeLifecycleReports(local)).toEqual([]);
    // An empty pool (v1 tokenResource) ends it without consequences.
    const empty = surging(2, 0);
    settleEffects(empty);
    expect([empty.effects.length, empty.stress.on]).toEqual([0, 1]);
  });

  it('marks a Stress and empties the pool at a rest, as v1 applyRest', () => {
    for (const kind of ['short', 'long'] as const) {
      const [v1, v2c] = [surging(1, 4), surging(2, 4)];
      applyRest(v1, kind);
      const lines = applyRest(v2c, kind);
      expect([v2c.effects.length, v2c.stress.on, v2c.resources!['wild-surge']]).toEqual([v1.effects.length, v1.stress.on, v1.resources!['wild-surge']]);
      expect(v2c.stress.on).toBe(2);
      expect(lines).toEqual(['Wild Surge ends at rest: mark an additional Stress.']);
    }
  });

  it('accepts only consequences the lifecycle applies in an effect.expired rule', () => {
    const catalogOf = (steps: unknown[]) => ({ format: 'dmmap-daggerheart', version: 2, category: 'classes',
      entries: [{ id: 'x', name: 'X', automation: { rules: [{ id: 'gone', trigger: { type: 'event', event: 'effect.expired' }, steps }] } }] });
    expect(() => validateCatalog(catalogOf([{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1 }, { type: 'report', text: 'Gone.' }]))).not.toThrow();
    for (const step of [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: { expr: 'actor.level' } },
      { type: 'changeFear', operation: 'gain', amount: 1 }, { type: 'report', text: 'Gone {x}.', values: { x: 1 } }])
      expect(reject(() => validateCatalog(catalogOf([step]))).code).toBe('context');
  });
});

describe('G3h fallbackEffect -> branch on hasPool', () => {
  const train = { actions: [{ id: 'train', label: 'Train', steps: [{ op: 'gain', resource: 'slayer-dice', amount: 1,
    fallbackEffect: { name: 'Slayer Die', kind: 'buff', until: 'manual' } }] }] };

  it('converts the step to a branch that runs it while a source defines the pool, else applies the effect', () => {
    const rule = v2(train, 'classes').rules.find(item => item.id === 'action-train')!;
    expect(rule.steps).toEqual([{ type: 'branch', condition: { expr: 'hasPool("slayer-dice")' },
      then: [{ type: 'change', operation: 'gain', resource: { resource: 'slayer-dice' }, amount: 1 }],
      else: [{ type: 'applyEffect', effect: { key: 'Slayer Die', name: 'Slayer Die', kind: 'buff', duration: 'manual', stacking: 'replaceKey' } }] }]);
    expect(reject(() => v2({ actions: [{ id: 'x', label: 'X', steps: [{ op: 'mark', resource: 'stress', amount: 1,
      fallbackEffect: { name: 'Y', kind: 'buff' } }] }] }, 'classes')).code).toBe('v1-resource');
  });

  it('matches v1 runAction with and without a source that defines the pool (v1 or v2)', async () => {
    const pool = { resources: [{ id: 'slayer-dice', label: 'Slayer dice', initial: 0 }] } as V1Automation;
    for (const definer of [undefined, pool, v2(pool, 'classes')]) {
      const c = sheet();
      c.features = [feature('Training', v2(train, 'classes')), ...definer ? [feature('Pool', definer)] : []];
      syncAutomationState(c);
      const { sources } = sheetSources(c);
      const ctx = sheetContext(c, { sources });
      expect(ctx.queries.hasPool!('slayer-dice')).toBe(!!definer);
      const result = await runRule(ctx, sources.find(item => item.name === 'Training')!, 'action-train');
      if (definer === pool) {
        // hasPool reads v1 resource definitions as v1 does, but a v2 binding of a pool only a v1 source defines is not
        // available yet (the general mixed-sheet limit of pool bindings, N1/N2), so the run fails visibly instead of guessing.
        expect(result.status === 'failed' && result.diagnostics[0].message).toBe('Resource unavailable: no active v2 source shares the pool "slayer-dice"');
        continue;
      }
      expect(result.status, JSON.stringify(result)).toBe('completed');
      const operations = result.status === 'completed' ? result.operations.map(op => op.type) : [];
      // v1: the gain while some active source defines the resource, else "gained Slayer Die".
      expect(operations).toEqual(definer ? ['change'] : ['applyEffect']);
    }
  });
});

describe('G3h equipEffect -> host-applied watch rules', () => {
  const panoply = entry('armor', 'vowkeepers-panoply');

  it('converts to an enter rule that applies the effect unless it is held and an exit rule that removes it', () => {
    const rules = v2(panoply.automation, 'armor').rules;
    const enter = rules.find(rule => rule.id === 'equip-effect')!;
    const exit = rules.find(rule => rule.id === 'unequip-effect')!;
    expect(enter.trigger).toEqual({ type: 'watch', condition: { expr: 'equipped("armor", source.id)' }, edge: 'enter' });
    expect(enter.condition).toEqual({ expr: '!hasEffect("Oathbound")' });
    expect(enter.steps).toEqual([{ type: 'applyEffect', effect: { key: 'Oathbound', name: 'Oathbound', kind: 'buff', duration: 'manual',
      stacking: 'stack', text: '+2 Evasion while pursuing your vow. Use Break vow when you break it.',
      automation: { rules: [{ id: 'modifiers-0', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 2 }] }] } } }]);
    expect(exit).toMatchObject({ trigger: { type: 'watch', edge: 'exit' }, steps: [{ type: 'removeEffect', key: 'Oathbound', fromSource: true }] });
    expect(isHostWatch(enter) && isHostWatch(exit)).toBe(true);
  });

  it('is armor only, as v1 reads it from the equipped armor', () => {
    expect(reject(() => v2(panoply.automation, 'weapons')).code).toBe('v1-ambiguous');
  });

  it('leaves host-applied watch rules to the host and resolves equipped() to the catalog ID', () => {
    const automation = v2(panoply.automation, 'armor');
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

  it('pins the converted entries the host tests read (g3h-conversions.json)', () => {
    const converted = {
      'vowkeepers-panoply': v2(panoply.automation, 'armor'),
      'seraph-divine-wielder-specialization': v2(entry('classes', 'seraph-divine-wielder-specialization').features![0].automation, 'classes'),
      'wild-surge': v2(entry('domain-cards', 'wild-surge').automation, 'domain-cards'),
    };
    if (process.env.UPDATE_G3H_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(converted, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(converted)));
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
    const armor = { name: panoply.name, instanceId: 'armor-1', automation: v2(panoply.automation, 'armor') } as never;
    plain.activeArmor = armor;
    // Host-applied rules (the panoply's) are not the browser's.
    expect(holdsBrowserWatch(plain)).toBe(false);
    // (A literal core track change is host-applied since task K9; an expression amount keeps the rule the browser's.)
    plain.activeArmor = { name: 'X', automation: { rules: [{ id: 'w', trigger: { type: 'watch', condition: true, edge: 'enter' },
      steps: [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: { expr: '1' } }] }] } } as never;
    expect(holdsBrowserWatch(plain)).toBe(true);
  });

  it('runs a browser-run watch rule on its edge, including for a source that left the sheet', () => {
    const watch = (edge: 'enter' | 'exit'): Rule => ({ id: `w-${edge}`, trigger: { type: 'watch', condition: { expr: 'equipped("armor", source.id)' }, edge },
      steps: [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: { expr: '1' } }] });
    const armor = { name: 'Plate', score: 5, major: 11, severe: 27, tier: 3, catalog: { id: 'plate', category: 'armor' },
      automation: { rules: [watch('enter'), watch('exit')] } } as unknown as NonNullable<CharacterSheet['activeArmor']>;
    const off = sheet();
    off.carriedArmor = [armor];
    syncAutomationState(off);
    const on = structuredClone(off);
    on.activeArmor = on.carriedArmor.pop();
    syncAutomationState(on);
    expect(watchRuns(off, on).runs.map(run => run.rule.id)).toEqual(['w-enter']);
    expect(watchRuns(on, off).runs.map(run => run.rule.id)).toEqual(['w-exit']);
    expect(watchRuns(on, on).runs).toEqual([]);
    // A catalog switch of the equipped row between v1 and v2 is no edge: only the watched state crosses one.
    const v1On = structuredClone(on);
    v1On.activeArmor!.automation = { modifiers: [] } as never;
    expect(watchRuns(v1On, on).runs).toEqual([]);
    expect(watchRuns(on, v1On).runs).toEqual([]);
    const v1Off = structuredClone(off);
    v1Off.carriedArmor[0].automation = { modifiers: [] } as never;
    expect(watchRuns(v1Off, on).runs.map(run => run.rule.id)).toEqual(['w-enter']);
    const dropped = structuredClone(on);
    dropped.activeArmor = undefined;
    expect(watchRuns(on, dropped).runs.map(run => [run.rule.id, run.source.name])).toEqual([['w-exit', 'Plate']]);
  });
});
