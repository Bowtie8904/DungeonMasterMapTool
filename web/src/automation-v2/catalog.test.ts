import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { loadCatalog, parseCatalogJson } from './catalog';
import { convertV1Catalog } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { CATEGORIES, type Catalog, type Signature, type ValidationOptions } from './schema';
import { validateCatalog } from './validate';
import { withTexts } from './test-texts';

const fixtureText = (name: string) => readFileSync(new URL(`../../../src/test/resources/daggerheart/automation-v2/${name}.json`, import.meta.url), 'utf8');
const fixture = (name: string): unknown => JSON.parse(fixtureText(name));
const handlers: Record<string, Signature> = {
  'bounded-pool': {
    parameters: { dice: { object: { count: 'number', sides: 'number' } }, targets: { array: 'actor', maxItems: 2 } },
    output: 'roll',
  },
};
const action = { type: 'action' };
const before = { type: 'roll', phase: 'before', on: 'action', activation: 'optional' };
const passive = { type: 'passive' };
function catalog(steps: unknown[] = [], trigger: unknown = action, extra: Record<string, unknown> = {}) {
  return {
    format: 'dmmap-daggerheart', version: 2, category: 'items', label: 'Fixtures',
    // Task TX2b: the rule carries its required texts (filled as the converter writes them), so each case tests only its own problem.
    entries: [{ id: 'example', name: 'Example', automation: withTexts({
      rules: [{ id: 'use', label: 'Use', trigger, steps, ...extra }],
    }, 'Example') }],
  };
}
function legacy(automation: unknown, category = 'items') {
  return { format: 'dmmap-daggerheart', version: 1, category, label: 'Fixtures',
    entries: [{ id: 'example', name: 'Example', automation }] };
}
function invalid(input: unknown, path: string, code?: string, options: ValidationOptions = {}): CatalogValidationError {
  try { loadCatalog(input, options); }
  catch (error) {
    expect(error).toBeInstanceOf(CatalogValidationError);
    if (!(error instanceof CatalogValidationError)) throw error;
    expect(error.diagnostics).toContainEqual(expect.objectContaining({ path, ...(code ? { code } : {}) }));
    expect(error.message).toContain(path || '/');
    return error;
  }
  throw new Error(`Expected rejection at ${path}`);
}
const rules = (value: Catalog) => value.entries[0].automation!.rules;

describe('versioned catalog foundation', () => {
  it.each(['core', 'consumable', 'nested'])('converts the reviewed %s fixture exactly, without mutating or losing content', name => {
    const input = fixture(`v1-${name}`);
    const before = structuredClone(input);
    const expected = fixture(`v2-${name}`);
    const result = convertV1Catalog(input);
    expect(result).toEqual(expected);
    expect(input).toEqual(before);
    expect(loadCatalog(fixtureText(`v1-${name}`))).toEqual(expected);
    expect(loadCatalog(JSON.stringify(result))).toEqual(expected);
    expect(loadCatalog(result)).not.toBe(result);
    expect(validateCatalog(result)).toBe(result);
  });

  it.each(CATEGORIES)('accepts v2 and converts supported v1 automation from %s without a feature-name switch', category => {
    const input = legacy({ modifiers: [{ stat: 'evasion', value: 2 }] }, category);
    input.entries[0].name = 'An entirely different name';
    const result = loadCatalog(input);
    expect(result.category).toBe(category);
    expect(rules(result)[0].steps).toEqual([{ type: 'modify', stat: 'evasion', value: 2 }]);
    expect(loadCatalog(result)).toEqual(result);
  });

  it('converts armor predicates, marked-track modifiers and roll-option die primitives', () => {
    const result = convertV1Catalog(legacy({ modifiers: [
      { stat: 'evasion', requiresArmor: true, markedHpMultiplier: 2 },
    ], rollOptions: [{
      id: 'edge', label: 'Edge', roll: 'action', advantage: 'advantage', ignoreDisadvantage: true,
      advantageDie: 8, hopeDie: 20, fearDie: 20, excludeRolls: ['spellcast'],
    }] }));
    const convertedRules = rules(result);
    expect(convertedRules[0].condition).toEqual({ expr: '(equipped("armor"))' });
    expect(convertedRules[0].steps).toEqual([{
      type: 'modify', stat: 'evasion', value: { expr: 'actor.tracks.hp.marked * 2' },
    }]);
    expect(convertedRules[1].condition).toEqual({ expr: '(!contains(event.roll.tags, "spellcast"))' });
    expect(convertedRules[1].steps).toEqual([
      { type: 'rollModifier', value: 0 },
      { type: 'dualityDice', operation: 'advantage' },
      { type: 'dualityDice', operation: 'ignoreDisadvantage' },
      { type: 'dualityDice', operation: 'advantageDie', size: 8 },
      { type: 'dualityDice', operation: 'replaceDie', die: 'hope', size: 20 },
      { type: 'dualityDice', operation: 'replaceDie', die: 'fear', size: 20 },
    ]);
  });

  it('converts weapon profiles, requirements, reloading and attachment payloads to passive steps', () => {
    const result = convertV1Catalog(legacy({
      alternateProfiles: [{ label: 'Reach', trait: 'Finesse', range: 'Very Far', damage: 'd8+2', damageType: 'magic' }],
      requirement: { trait: 'Strength', min: 1, max: 4 },
      reloading: { dice: 'd6', fail: 1 },
      attach: { to: 'weapon', requires: { damageType: 'phys', nameIncludes: ['bow'] },
        feature: { name: 'Fitted', text: 'A fitted component.' }, automation: { modifiers: [{ stat: 'evasion', value: 1 }] } },
    }, 'weapons'));
    const resultRules = rules(result);
    expect(resultRules.map(rule => rule.steps[0])).toEqual([
      { type: 'weaponProfile', label: 'Reach', trait: 'Finesse', range: 'Very Far', damage: { count: 1, sides: 8, bonus: 2 }, damageType: 'magic' },
      { type: 'weaponRestriction', trait: 'Strength', min: 1, max: 4 },
      { type: 'reloading', dice: { count: 1, sides: 6 }, fail: 1 },
      { type: 'attach', to: 'weapon', requires: { damageType: 'phys', nameIncludes: ['bow'] },
        feature: { name: 'Fitted', text: 'A fitted component.' },
        automation: { rules: [{ id: 'modifiers-0', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 1 }] }] } },
    ]);
  });

  it('validates all nested feature and grimoire source positions with an exact entry-aware path', () => {
    const input = { ...catalog(), entries: [{ id: 'book', name: 'Book', features: [{ name: 'Feature',
      spells: [{ name: 'Spell', automation: { rules: [{
        id: 'broken', trigger: action, label: 'Broken', steps: [{ type: 'spend', resource: { track: 'hope' }, ammount: 1 }],
      }] } }],
    }] }] };
    const error = invalid(input, '/entries/0/features/0/spells/0/automation/rules/0/steps/0/ammount');
    expect(error.diagnostics[0]).toMatchObject({ category: 'items', entryId: 'book', entryName: 'Book' });
    expect(error.message).toContain('entry "book" (Book)');
  });

  it('leaves opaque content/editor snapshots unchanged instead of treating arbitrary nested automation as executable', () => {
    const input = legacy({});
    const result = loadCatalog({ ...input, note: { arbitrary: [null, true, 7] }, entries: [{
      ...input.entries[0], _editorOriginal: { automation: { arbitrary: 'not a rule' } },
    }] });
    expect(result.note).toEqual({ arbitrary: [null, true, 7] });
    expect(result.entries[0]._editorOriginal).toEqual({ automation: { arbitrary: 'not a rule' } });
    expect(rules(result)).toEqual([]);
  });

  it.each([undefined, null, 0, 3, '1', '2', true, 2.5])('rejects unsupported or nonnumeric version %s', version => {
    const input: Record<string, unknown> = catalog();
    if (version !== undefined) input.version = version;
    else delete input.version;
    const error = invalid(input, '/version', 'version');
    expect(error.message).toContain('versions are 1 and 2');
  });

  it('does not accept v1/v2 hybrids or silently reinterpret bad envelopes', () => {
    invalid({ ...catalog(), format: 'something-else' }, '/format');
    invalid({ ...catalog(), category: 'unknown' }, '/category');
    invalid({ ...catalog(), entries: 'wrong' }, '/entries');
    invalid({ ...catalog(), entries: [{ id: 'a', name: 'A', automation: { actions: [] } }] }, '/entries/0/automation', 'v1-source');
    expect(loadCatalog(legacy({ rules: [] })).entries[0].automation?.rules).toEqual([]);
    invalid(legacy({ rules: [], actions: [] }), '/entries/0/automation/actions');
    invalid({ ...legacy({}), templates: [] }, '/templates', 'v1-ambiguous');
    expect(() => convertV1Catalog(catalog())).toThrow('Expected catalog version 1');
  });

  it('rejects invalid JSON and duplicate keys, including escaped spellings and nested fields', () => {
    invalid('{"version":', '', 'json');
    invalid('{"version":1,"version":2}', '/version', 'duplicate-key');
    invalid('{"format":"dmmap-daggerheart","version":1,"category":"items","entries":[{"id":"a","name":"A","na\\u006de":"B"}]}',
      '/entries/0/name', 'duplicate-key');
    invalid('{"entries":[{"id":"a","name":"A","automation":{"actions":[],"actions":[]}}]}',
      '/entries/0/automation/actions', 'duplicate-key');
    expect(parseCatalogJson('{"text":"brace } and quote \\"","metadata":[true,null,-2.5,[],{}]}'))
      .toEqual({ text: 'brace } and quote "', metadata: [true, null, -2.5, [], {}] });
  });

  it('bounds malformed programmatic input before recursive validators or cloning run', () => {
    invalid(catalog([{ type: 'let', as: 'value', value: NaN }]), '/entries/0/automation/rules/0/steps/0/value', 'number');
    const circular: Record<string, unknown> = catalog();
    circular.circular = circular;
    invalid(circular, '/circular', 'cycle');
    invalid({ ...catalog(), extra: new Date() }, '/extra', 'json');
    invalid({ ...catalog(), extra: undefined }, '/extra', 'json');
    invalid({ ...catalog(), extra: Array(1) }, '/extra/0', 'json');
    invalid('{"constructor":{}}', '/constructor', 'reserved');
    expect(() => parseCatalogJson(' '.repeat(8 * 1024 * 1024 + 1))).toThrow('exceeds 8 Mi characters');
    expect(() => parseCatalogJson('['.repeat(66) + '0' + ']'.repeat(66))).toThrow('nesting exceeds 64');
  });
});

describe('strict v2 workflow validation', () => {
  it('accepts composable, parameterized workflows and handler reuse without adding any handler implementation', () => {
    expect(fixture('handler-signatures')).toEqual(handlers);
    const result = loadCatalog(fixture('v2-workflows'), { handlers });
    expect(result.templates).toHaveLength(2);
    expect(result.entries.map(entry => entry.name)).toEqual(['Field Kit', 'Signal Lantern']);
    expect(result.entries[0].automation!.rules[1].steps.find(step => step.type === 'handler'))
      .toMatchObject({ handler: 'bounded-pool', args: { dice: { count: 2, sides: 6 } } });
    expect(result.entries[1].automation!.rules[0].steps.find(step => step.type === 'handler'))
      .toMatchObject({ handler: 'bounded-pool', args: { dice: { count: 3, sides: 10 } } });
    invalid(fixture('v2-workflows'), '/entries/0/automation/rules/1/steps/7/handler', 'handler');
  });

  it.each([
    [{ type: 'unknown' }, '/type'],
    [{ type: 'spend', resource: { track: 'hope' }, amount: '1' }, '/amount'],
    [{ type: 'spend', resource: { track: 'hope' }, amount: -1 }, '/amount'],
    [{ type: 'spend', resource: { track: 'hope' }, amount: 1, cost: 2 }, '/cost'],
    [{ type: 'spend', resource: { track: 'coins' }, amount: 1 }, '/resource/track'],
    [{ type: 'roll', as: 'roll', dice: { count: 1, sides: 1 } }, '/dice/sides'],
    [{ type: 'roll', as: 'roll', dice: { count: 1.5, sides: 6 } }, '/dice/count'],
    [{ type: 'roll', as: 'roll', dice: { count: 1001, sides: 6 } }, '/dice/count'],
    [{ type: 'branch', condition: 1, then: [] }, '/condition'],
    [{ type: 'forEach', collection: { expr: 'actor.level' }, item: 'i', maxIterations: 10, steps: [] }, '/collection'],
    [{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 'all' }, '/amount'],
    [{ type: 'change', resource: { track: 'hp' }, operation: 'gain', amount: 1 }, '/operation'],
    [{ type: 'report', text: '{missing}' }, '/text'],
    [{ type: 'report', text: '{value}', values: { value: { expr: 'actor' } } }, '/values/value'],
    [{ type: 'use', counter: 'undeclared' }, '/counter'],
    [{ type: 'spend', resource: { resource: 'undeclared' }, amount: 1 }, '/resource/resource'],
    [{ type: 'spend', resource: { expr: 'actor.level' }, amount: 1 }, '/resource'],
  ])('rejects invalid primitive %# with an exact path', (step, suffix) => {
    invalid(catalog([step]), `/entries/0/automation/rules/0/steps/0${suffix}`);
  });

  it('rejects duplicate identities, unknown fields and wrong boolean types', () => {
    const input = catalog();
    invalid({ ...input, entries: [...input.entries, ...input.entries] }, '/entries/1/id', 'duplicate');
    input.entries[0].automation.rules.push(input.entries[0].automation.rules[0]);
    invalid(input, '/entries/0/automation/rules/1/id', 'duplicate');
    invalid(catalog([], action, { condtion: true }), '/entries/0/automation/rules/0/condtion');
    invalid(catalog([], { ...before, defaultOn: 1 }), '/entries/0/automation/rules/0/trigger/defaultOn');
    invalid(catalog([], { ...before, phase: 'after', defaultOn: true }), '/entries/0/automation/rules/0/trigger/defaultOn');
    invalid(catalog([], action, { texts: { button: '{unknown}' } }), '/entries/0/automation/rules/0/texts', 'text');
    invalid(catalog([{ type: 'let', as: '__proto__', value: 1 }]), '/entries/0/automation/rules/0/steps/0/as');
    invalid(catalog([{ type: 'resource', id: 'constructor', label: 'Unsafe', initial: 0 }], passive),
      '/entries/0/automation/rules/0/steps/0/id');
  });

  it('requires unconditional, source-local declarations and does not infer missing caps', () => {
    const declaration = { type: 'resource', id: 'resolve', label: 'Resolve', initial: 3 };
    expect(rules(loadCatalog(catalog([declaration], passive)))[0].steps[0]).toEqual(declaration);
    invalid(catalog([declaration]), '/entries/0/automation/rules/0/steps/0', 'declaration');
    invalid(catalog([declaration], passive, { condition: true }), '/entries/0/automation/rules/0/steps/0', 'declaration');
    invalid(catalog([declaration, declaration], passive), '/entries/0/automation/rules/0/steps/1/id', 'duplicate');
    invalid(catalog([{ ...declaration, max: 1 }], passive), '/entries/0/automation/rules/0/steps/0/initial', 'bounds');
    invalid(catalog([{ ...declaration, initial: { expr: 'resources.resolve' } }], passive),
      '/entries/0/automation/rules/0/steps/0/initial/expr', 'expression');
    invalid(catalog([{ type: 'branch', condition: true, then: [declaration] }], passive),
      '/entries/0/automation/rules/0/steps/0/then/0', 'declaration');
  });

  it('prevents imperative passive rules, including effects hidden behind templates', () => {
    invalid(catalog([{ type: 'spend', resource: { track: 'hope' }, amount: 1 }], passive),
      '/entries/0/automation/rules/0/steps/0', 'context');
    invalid(catalog([{ type: 'modify', stat: 'evasion', value: 1 }]), '/entries/0/automation/rules/0/steps/0', 'context');
    invalid(catalog([{ type: 'rollModifier', value: 1 }]), '/entries/0/automation/rules/0/steps/0', 'context');
    invalid(catalog([{ type: 'rollOutcome', outcome: 'hope' }], before), '/entries/0/automation/rules/0/steps/0', 'context');
    invalid({ ...catalog([{ type: 'call', template: 'bad', args: {} }], passive), templates: [{
      id: 'bad', parameters: {}, steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }],
    }] }, '/entries/0/automation/rules/0/steps/0/template', 'context');
    expect(() => loadCatalog(catalog([{ type: 'grant', stat: 'hp', amount: 1, lifetime: 'permanent' }],
      { type: 'event', event: 'source.acquired' }))).not.toThrow();
  });

  it('types named outputs in order and isolates branches, iterations, templates and effect sources', () => {
    const binding = { type: 'let', as: 'amount', value: 2 };
    const spend = { type: 'spend', resource: { track: 'hope' }, amount: { expr: 'results.amount' } };
    expect(() => loadCatalog(catalog([binding, spend]))).not.toThrow();
    invalid(catalog([spend, binding]), '/entries/0/automation/rules/0/steps/0/amount/expr', 'expression');
    invalid(catalog([binding, binding]), '/entries/0/automation/rules/0/steps/1/as', 'duplicate');
    invalid(catalog([{ type: 'branch', condition: true, then: [binding], else: [binding] }, spend]),
      '/entries/0/automation/rules/0/steps/1/amount/expr', 'expression');
    invalid(catalog([{ type: 'let', as: 'x', value: { expr: 'event.roll.total' } }]),
      '/entries/0/automation/rules/0/steps/0/value/expr', 'expression');
    const loop = { type: 'forEach', collection: { expr: 'results.values' }, item: 'value', maxIterations: 2, steps: [binding] };
    invalid(catalog([{ type: 'let', as: 'values', value: [1, 2] }, loop, spend]),
      '/entries/0/automation/rules/0/steps/2/amount/expr', 'expression');
    invalid(catalog([binding, { type: 'applyEffect', effect: {
      key: 'ready', name: 'Ready', kind: 'buff', duration: 'rest', stacking: 'stack',
      automation: { rules: [{ id: 'bonus', trigger: passive, steps: [{ type: 'modify', stat: 'evasion', value: { expr: 'results.amount' } }] }] },
    } }]), '/entries/0/automation/rules/0/steps/1/effect/automation/rules/0/steps/0/value/expr', 'expression');
  });

  it('validates choice counts and duplicate options rather than silently dropping selections', () => {
    const choice = { type: 'choose', prompt: 'Choose', options: [{ id: 'a', label: 'A' }], min: 1, max: 1, as: 'choice' };
    invalid(catalog([{ ...choice, max: 2 }]), '/entries/0/automation/rules/0/steps/0/max', 'bounds');
    invalid(catalog([{ ...choice, min: 2 }]), '/entries/0/automation/rules/0/steps/0/max', 'bounds');
    invalid(catalog([{ ...choice, options: [...choice.options, ...choice.options] }]), '/entries/0/automation/rules/0/steps/0/options/1/id', 'duplicate');
    invalid(catalog([{ ...choice, options: [{ ...choice.options[0], condition: { expr: 'params.missing' } }] }]),
      '/entries/0/automation/rules/0/steps/0/options/0/condition/expr', 'expression');
    invalid(catalog([{ type: 'selectTargets', prompt: 'Recipients', from: 'allActors', includeSelf: false, min: 3, max: 2, as: 'targets' }]),
      '/entries/0/automation/rules/0/steps/0/max', 'bounds');
  });

  it('represents declarative, bounded dice-pool edits with typed predicates, not a feature handler', () => {
    const edit = { type: 'editDice', roll: { expr: 'event.roll' }, operation: 'reroll',
      where: { expr: 'die.kept && die.pool == "guide-dice" && die.face == 1' }, as: 'edited' };
    const after = { type: 'roll', on: 'attack', phase: 'after', activation: 'optional' };
    expect(rules(loadCatalog(catalog([edit], after)))[0].steps).toEqual([edit]);
    invalid(catalog([edit]), '/entries/0/automation/rules/0/steps/0/roll/expr', 'expression');
    invalid(catalog([{ ...edit, operation: 'set' }], after), '/entries/0/automation/rules/0/steps/0/value', 'value');
    invalid(catalog([{ ...edit, value: 2 }], after), '/entries/0/automation/rules/0/steps/0/value', 'value');
    invalid(catalog([{ ...edit, where: { expr: 'die.unknown == 1' } }], after),
      '/entries/0/automation/rules/0/steps/0/where/expr', 'expression');
    expect(() => loadCatalog(catalog([{ ...edit, operation: 'set', value: { expr: 'die.sides' } }], after))).not.toThrow();
  });

  it('captures explicit effect bindings while keeping transient scopes and source-local resources separate', () => {
    const effect = { key: 'ready', name: 'Ready', kind: 'buff', duration: 'rest', stacking: 'replaceSource',
      bindings: { bonus: { expr: 'results.cleared' } },
      automation: { rules: [{ id: 'bonus', trigger: passive, steps: [
        { type: 'modify', stat: 'evasion', value: { expr: 'params.bonus' } },
      ] }] },
    };
    const result = catalog([
      { type: 'change', resource: { track: 'hp' }, operation: 'clear', amount: 2, as: 'cleared' },
      { type: 'applyEffect', effect },
    ]);
    expect(() => loadCatalog(result)).not.toThrow();
    invalid(catalog([{ type: 'applyEffect', effect }]),
      '/entries/0/automation/rules/0/steps/0/effect/bindings/bonus/expr', 'expression');
    invalid(catalog([{ type: 'applyEffect', effect: { ...effect, bindings: { bonus: 'not numeric' } } }]),
      '/entries/0/automation/rules/0/steps/0/effect/automation/rules/0/steps/0/value', 'type');
  });

  it('checks template/handler signatures, nested arguments and declared return types', () => {
    const template = { id: 'echo', parameters: { amount: 'number' }, steps: [],
      returns: { type: 'number', value: { expr: 'params.amount' } } };
    const call = { type: 'call', template: 'echo', args: { amount: 1 }, as: 'echo' };
    expect(() => loadCatalog({ ...catalog([call]), templates: [template] })).not.toThrow();
    invalid({ ...catalog([{ ...call, args: {} }]), templates: [template] },
      '/entries/0/automation/rules/0/steps/0/args/amount', 'argument');
    invalid({ ...catalog([{ ...call, args: { amount: '1' } }]), templates: [template] },
      '/entries/0/automation/rules/0/steps/0/args/amount', 'type');
    invalid({ ...catalog([{ ...call, args: { amount: 1, extra: 2 } }]), templates: [template] },
      '/entries/0/automation/rules/0/steps/0/args/extra', 'argument');
    invalid({ ...catalog([call]), templates: [{ ...template, returns: { type: 'boolean', value: 1 } }] },
      '/templates/0/returns/value', 'type');
    invalid({ ...catalog([call]), templates: [{ id: 'echo', parameters: { amount: 'number' }, steps: [] }] },
      '/entries/0/automation/rules/0/steps/0/as', 'output');
    invalid({ ...catalog([call]), templates: [template, template] }, '/templates/1/id', 'duplicate');
    invalid(catalog([{ type: 'handler', handler: 'bounded-pool', args: {
      dice: { count: '2', sides: 6 }, targets: [],
    } }]), '/entries/0/automation/rules/0/steps/0/args/dice/count', 'type', { handlers });
    expect(() => loadCatalog(catalog([{ type: 'handler', handler: 'bounded-pool', args: {
      dice: { count: 2, sides: 6 }, targets: [],
    }, as: 'pool' }]), { handlers })).not.toThrow();
  });

  it('rejects missing references and direct, indirect or effect-nested template cycles even in unused definitions', () => {
    invalid(catalog([{ type: 'call', template: 'missing', args: {} }]), '/entries/0/automation/rules/0/steps/0/template', 'reference');
    const call = (template: string) => ({ type: 'call', template, args: {} });
    invalid({ ...catalog(), templates: [{ id: 'a', parameters: {}, steps: [call('a')] }] },
      '/templates/0/steps/0/template', 'cycle');
    invalid({ ...catalog(), templates: [
      { id: 'a', parameters: {}, steps: [{ type: 'branch', condition: false, then: [call('b')] }] },
      { id: 'b', parameters: {}, steps: [call('a')] },
    ] }, '/templates/1/steps/0/template', 'cycle');
    invalid({ ...catalog(), templates: [{ id: 'a', parameters: {}, steps: [{
      type: 'applyEffect', effect: { key: 'loop', name: 'Loop', kind: 'buff', duration: 'rest', stacking: 'stack',
        automation: { rules: [{ id: 'later', trigger: action, label: 'Later', steps: [call('a')] }] } },
    }] }] }, '/templates/0/steps/0/effect/automation/rules/0/steps/0/template', 'cycle');
  });

  it('bounds finite loops and expanded acyclic templates instead of accepting unlimited execution', () => {
    const iteration = (steps: unknown[], maxIterations = 1000) => ({
      type: 'forEach', collection: { expr: 'results.values' }, item: 'n', maxIterations, steps,
    });
    const input = catalog([{ type: 'let', as: 'values', value: [1] },
      iteration([iteration([{ type: 'report', text: 'work' }])])]);
    invalid(input, '/entries/0/automation/rules/0/steps/1', 'limit');
    invalid(catalog([iteration([], 1001)]), '/entries/0/automation/rules/0/steps/0/maxIterations');
    const templates = Array.from({ length: 15 }, (_, i) => ({
      id: `t${i}`, parameters: {}, steps: i === 0 ? [{ type: 'report', text: 'work' }]
        : [{ type: 'call', template: `t${i - 1}`, args: {} }, { type: 'call', template: `t${i - 1}`, args: {} }],
    }));
    expect(() => loadCatalog({ ...catalog(), templates })).toThrow('Expanded workflow exceeds 10000 steps');
  });

  it('accepts the exact expansion/depth ceilings and rejects the next step or call level', () => {
    const report = { type: 'report', text: 'work' };
    const steps = [
      { type: 'let', as: 'values', value: [1] },
      { type: 'forEach', collection: { expr: 'results.values' }, item: 'n', maxIterations: 999, steps: Array.from({ length: 10 }, () => report) },
      ...Array.from({ length: 8 }, () => report),
    ];
    expect(() => loadCatalog(catalog(steps))).not.toThrow();
    invalid(catalog([...steps, report]), '/entries/0/automation/rules/0/steps/10', 'limit');
    const templates = Array.from({ length: 32 }, (_, i) => ({
      id: `t${i}`, parameters: {}, steps: i === 0 ? [report] : [{ type: 'call', template: `t${i - 1}`, args: {} }],
    }));
    expect(() => loadCatalog({ ...catalog(), templates })).not.toThrow();
    expect(() => loadCatalog({ ...catalog(), templates: [
      ...templates, { id: 'too-deep', parameters: {}, steps: [{ type: 'call', template: 't31', args: {} }] },
    ] })).toThrow('Workflow depth exceeds 32');
  });
});

describe('lossless v1 conversion boundaries', () => {
  it.each([
    ['@proficiency', 'actor.base.proficiency'],
    ['@total_proficiency', 'actor.stats.proficiency'],
    ['@spellcast', 'actor.base.spellcast'],
    ['@total_spellcast', 'actor.stats.spellcast'],
    ['@Agility', 'actor.base.traits.Agility'],
    ['@total_agility', 'actor.stats.traits.Agility'],
    ['-@level', '-(actor.level)'],
    ['@cards_sage', 'cardCount("sage")'],
  ])('retains the meaning of %s', (value, expr) => {
    expect(rules(loadCatalog(legacy({ modifiers: [{ stat: 'evasion', value }] })))[0].steps)
      .toEqual([{ type: 'modify', stat: 'evasion', value: { expr } }]);
  });

  it('preserves shared limits, independent overrides, bypasses, report timing and ordered dice outputs', () => {
    const result = loadCatalog(fixture('v1-core'));
    const converted = result.entries[0].features![0].automation!.rules;
    expect(converted.find(rule => rule.id === 'action-mend')!.steps.some(step => step.type === 'use')).toBe(false);
    expect(converted.find(rule => rule.id === 'action-release')!.steps.map(step => step.type))
      .toEqual(['let', 'spend', 'use', 'change', 'report']);
    expect(converted.find(rule => rule.id === 'option-guide-die')!.steps.filter(step => step.type === 'use'))
      .toEqual([{ type: 'use', counter: 'option-guide-die' }]);
    const shared = loadCatalog(legacy({ uses: { max: 1, per: 'rest' }, actions: [{ id: 'a', label: 'A' }],
      rollOptions: [{ id: 'b', label: 'B', roll: 'action', value: 1 }],
      rollTriggers: [{ id: 'c', label: 'C', on: 'action' }] }));
    expect(rules(shared).slice(1).map(rule => rule.steps.find(step => step.type === 'use')))
      .toEqual([{ type: 'use', counter: 'source' }, { type: 'use', counter: 'source' }, { type: 'use', counter: 'source' }]);
  });

  it('retains weapon-owned scope instead of granting bonuses to every weapon', () => {
    const result = loadCatalog(legacy({
      modifiers: [{ roll: 'damage', value: 1 }],
      rollOptions: [{ id: 'paired', label: 'Paired', roll: 'damage', value: 1, weapon: 'primary' }],
      rollTriggers: [{ id: 'hit', label: 'Hit', on: 'attack' }],
    }, 'weapons'));
    expect(rules(result).map(rule => rule.trigger)).toMatchObject([
      { scope: 'sourceWeapon' }, { scope: 'primaryWeapon' }, { scope: 'sourceWeapon' },
    ]);
  });

  it('captures optional roll bonuses before their costs and preserves the nonempty-Armor gate', () => {
    const result = loadCatalog(legacy({
      resources: [{ id: 'resolve', label: 'Resolve', initial: 3 }],
      rollOptions: [{ id: 'spend', label: 'Spend', roll: 'damage', value: '@resolve', cost: { resolve: 1 } }],
      modifiers: [{ stat: 'evasion', value: 1, armorFull: true }],
    }));
    expect(rules(result).find(rule => rule.id === 'option-spend')!.steps).toEqual([
      { type: 'rollModifier', value: { expr: 'resources["resolve"]' } },
      { type: 'spend', resource: { resource: 'resolve' }, amount: 1 },
    ]);
    expect(rules(result).find(rule => rule.id === 'modifiers-0')!.condition)
      .toEqual({ expr: '(actor.tracks.armor.max > 0 && actor.tracks.armor.marked >= actor.tracks.armor.max)' });
  });

  it('keeps hidden-difficulty failure table-confirmed, hides it on known successes and does not award Hope through outcome conversion', () => {
    const result = loadCatalog(legacy({ rollTriggers: [
      { id: 'failure', label: 'Failure', on: 'action', when: 'failure' },
      { id: 'known', label: 'Known success', on: 'action', when: 'success' },
      { id: 'hope', label: 'Change outcome', on: 'action', when: 'fear', outcome: 'hope' },
    ] }));
    expect(rules(result)[0].condition).toEqual({ expr: '(event.roll.kind != "damage") && (!event.roll.critical && (!event.roll.successKnown || !event.roll.success))' });
    expect(rules(result)[1].condition).toEqual({ expr: '(event.roll.kind != "damage") && (event.roll.successKnown && (event.roll.critical || event.roll.success))' });
    expect(rules(result)[2].steps).toEqual([{ type: 'rollOutcome', outcome: 'hope' }]);
  });

  it('does not infer caps or recharge rules and retains explicit stock-consumption behavior', () => {
    expect(rules(loadCatalog(legacy({ resources: [{ id: 'favor', label: 'Favor', initial: 3 }] })))[0].steps)
      .toEqual([{ type: 'resource', id: 'favor', label: 'Favor', initial: 3, pool: 'favor' }]);
    expect(rules(loadCatalog(legacy({ actions: [{ id: 'use', label: 'Use', keepItem: true }] }, 'consumables')))[0].steps).toEqual([]);
    expect(rules(loadCatalog(legacy({ rollOptions: [{ id: 'use', label: 'Use', roll: 'action', value: 1 }] }, 'consumables')))[0].steps)
      .toEqual([{ type: 'rollModifier', value: 1 }]);
    expect(rules(loadCatalog(legacy({ rollOptions: [{ id: 'use', label: 'Use', roll: 'action', value: 1, consumeItem: true }] }, 'items')))[0].steps.at(-1))
      .toEqual({ type: 'consumeItem', amount: 1 });
  });

  it('converts source-local resource reset, loss, group and presentation declarations exactly', () => {
    const result = loadCatalog(legacy({ resources: [{
      id: 'circle', label: 'Circle', initial: 1, max: '@level', resetOn: 'shortRest',
      longRestLoss: 2, group: 'Summoning Circles', groupMax: 4, cardOnly: true,
    }] }));
    expect(rules(result)[0].steps).toEqual([{
      type: 'resource', id: 'circle', label: 'Circle',
      initial: { expr: 'min(1, max(0, actor.level))' }, max: { expr: 'max(0, actor.level)' },
      reset: { per: 'shortRest' }, loss: 2, group: 'Summoning Circles', groupMax: 4, cardOnly: true, pool: 'circle',
    }]);
    invalid(legacy({ resources: [{ id: 'circle', label: 'Circle', initial: 1, longRestLoss: -1 }] }),
      '/entries/0/automation/resources/0/longRestLoss', 'v1-bounds');
  });

  it('converts declarative weapon damage rules and damage-type choice to a passive generic primitive', () => {
    const result = loadCatalog(legacy({
      damage: { extraDice: 1, dropLowest: 1, maximumOnes: true, proficiencyOnly: true,
        onesAs: 8, onesBonus: 10, explode: 'repeat', label: 'Brutal' },
      damageTypeChoice: true,
    }, 'weapons'));
    expect(rules(result)).toContainEqual({
      id: 'damage-rules', trigger: passive, steps: [{
        type: 'damageRules', extraDice: 1, dropLowest: 1, maximumOnes: true, proficiencyOnly: true,
        onesAs: 8, onesBonus: 10, explode: 'repeat', label: 'Brutal', typeChoice: true,
      }],
    });
  });

  it.each([
    [{ partyDowntime: true }, '/partyDowntime', 'v1-ambiguous'],
    [{ creation: { hp: 1 } }, '/creation', 'v1-ambiguous'],
    [{ restReroll: 'yes' }, '/restReroll', 'v1-shape'],
    [{ resources: [{ id: 'hp', label: 'HP', initial: 0 }] }, '/resources/0/id', 'v1-ambiguous'],
    [{ modifiers: [{ stat: 'evasion', roll: 'action', value: 1 }] }, '/modifiers/0', 'v1-ambiguous'],
    [{ modifiers: [{ stat: 'evasion', value: '@hp' }] }, '/modifiers/0/value', 'v1-ambiguous'],
    [{ modifiers: [{ stat: 'evasion', value: '@level + 1' }] }, '/modifiers/0/value', 'v1-expression'],
    [{ actions: [{ id: 'a', label: 'A', cost: { 'bad id': 1 } }] }, '/actions/0/cost/bad id', 'v1-id'],
    [{ actions: [{ id: 'a', label: 'A', steps: [{ op: 'clear', resource: 'permanentHp', amount: 1 }] }] }, '/actions/0/steps/0/op', 'v1-ambiguous'],
    [{ rollTriggers: [{ id: 'a', label: 'A', on: 'option:feat:Signature Move:signature' }] }, '/rollTriggers/0/on', 'v1-reference'],
    [{ rollTriggers: [{ id: 'a', label: 'A', on: 'option:card:Move:roll:other:signature' }] }, '/rollTriggers/0/on', 'v1-reference'],
    [{ actions: [{ id: 'a', label: 'A', mutagens: [] }] }, '/actions/0/timing', 'v1-ambiguous'],
    [{ actions: [{ id: 'a', label: 'A', steps: [{ op: 'clear', resource: 'hp', amount: '1d4+1d6' }] }] }, '/actions/0/steps/0/amount', 'v1-dice'],
    [{ rollOptions: [{ id: 'a', label: 'A', roll: 'action', diceByLevel: { '5': 'd8' } }] }, '/rollOptions/0/dice', 'v1-ambiguous'],
    [{ rollTriggers: [{ id: 'a', label: 'A', on: 'unmapped:A' }] }, '/rollTriggers/0/on', 'v1-reference'],
    [{ modifiers: [{ roll: 'any', value: 1 }] }, '/modifiers/0/roll', 'v1-unsupported'],
    [{ modifiers: [{ roll: 'attack', dice: '@tierd6' }] }, '/modifiers/0/dice', 'v1-dice'],
    [{ rollOptions: [{ id: 'a', label: 'A', roll: 'any', value: 1 }] }, '/rollOptions/0/roll', 'v1-unsupported'],
    // Effect-owned resources convert since G3a and Wild Surge's surge resource since G3h; an unloaded weapon still has no lossless conversion.
    [{ actions: [{ id: 'a', label: 'A', steps: [{ op: 'effect', effect: { name: 'E', kind: 'buff',
      unloadedWeapon: 'Gun' } }] }] }, '/actions/0/steps/0/effect/unloadedWeapon', 'v1-unsupported'],
    [{ rollOptions: [{ id: 'a', label: 'A', roll: 'action', value: 1, condition: { unmarkedHp: { min: 1 } } }] },
      '/rollOptions/0/condition/unmarkedHp', 'v1-shape'],
    [{ rollOptions: [{ id: 'a', label: 'A', roll: 'action', value: 1, condition: { unmarkedHp: { max: 2 } } }] },
      '/rollOptions/0/condition/unmarkedHp', 'v1-shape'],
    [{ actions: [{ id: 'a', label: 'A', weaponRange: 'Melee' }] }, '/actions/0/weaponRange', 'v1-ambiguous'],
    [{ actions: [{ id: 'a', label: 'A', weaponRanges: ['Melee'] }] }, '/actions/0/weaponRanges', 'v1-ambiguous'],
    [{ rollOptions: [{ id: 'a', label: 'A', roll: 'attack', value: 1, weaponRanges: [] }] }, '/rollOptions/0/weaponRanges', 'v1-shape'],
    [{ rollTriggers: [{ id: 'a', label: 'A', on: 'attack', weaponRanges: [] }] }, '/rollTriggers/0/weaponRanges', 'v1-shape'],
  ])('rejects unsupported or ambiguous v1 input %# without a success-shaped fallback', (automation, path, code) => {
    invalid(legacy(automation), `/entries/0/automation${path}`, code);
  });

  it('rejects duplicate/conditional IDs and ambiguous resource aliases', () => {
    const source = { actions: [{ id: 'same', label: 'Same' }], conditionalActions: [{ id: 'same', label: 'Other' }] };
    invalid(legacy(source), '/entries/0/automation/conditionalActions/0/id', 'v1-ambiguous');
    invalid(legacy({ resources: [
      { id: 'favor', label: 'Favor', initial: 1 }, { id: 'Favor', label: 'Other', initial: 1 },
    ] }), '/entries/0/automation/resources/1/id', 'v1-ambiguous');
    const input = legacy({ resources: [{ id: 'favor', label: 'Favor', initial: 1 }] });
    invalid({ ...input, entries: [...input.entries, { ...input.entries[0], id: 'another', name: 'Another' }] },
      '/entries/1/automation/resources/0/id', 'v1-ambiguous');
  });
});
