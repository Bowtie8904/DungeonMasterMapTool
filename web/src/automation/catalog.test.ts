import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { loadCatalog, parseCatalogJson } from './catalog';
import { CatalogValidationError } from './diagnostics';
import { type Catalog, type Signature, type ValidationOptions } from './schema';
import { withTexts } from '../test-support/automation-texts';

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
    // The rule carries its required texts, so each case tests only its own problem.
    entries: [{ id: 'example', name: 'Example', automation: withTexts({
      rules: [{ id: 'use', label: 'Use', trigger, steps, ...extra }],
    }, 'Example') }],
  };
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
    const input = catalog();
    input.entries[0].automation = { rules: [] };
    const result = loadCatalog({ ...input, note: { arbitrary: [null, true, 7] }, entries: [{
      ...input.entries[0], _editorOriginal: { automation: { arbitrary: 'not a rule' } },
    }] });
    expect(result.note).toEqual({ arbitrary: [null, true, 7] });
    expect(result.entries[0]._editorOriginal).toEqual({ automation: { arbitrary: 'not a rule' } });
    expect(rules(result)).toEqual([]);
  });

  it.each([undefined, null, 0, 1, 3, '1', '2', true, 2.5])('rejects unsupported or nonnumeric version %s', version => {
    const input: Record<string, unknown> = catalog();
    if (version !== undefined) input.version = version;
    else delete input.version;
    const error = invalid(input, '/version', 'version');
    expect(error.message).toContain('Supported catalog version is 2');
  });

  it('does not accept hybrids, sources without rules or silently reinterpret bad envelopes', () => {
    invalid({ ...catalog(), format: 'something-else' }, '/format');
    invalid({ ...catalog(), category: 'unknown' }, '/category');
    invalid({ ...catalog(), entries: 'wrong' }, '/entries');
    invalid({ ...catalog(), entries: [{ id: 'a', name: 'A', automation: { actions: [] } }] }, '/entries/0/automation', 'v1-source');
    expect(loadCatalog({ ...catalog(), entries: [{ id: 'a', name: 'A', automation: { rules: [] } }] }).entries[0].automation?.rules).toEqual([]);
    invalid({ ...catalog(), entries: [{ id: 'a', name: 'A', automation: { rules: [], actions: [] } }] }, '/entries/0/automation/actions');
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
      { type: 'event', event: 'session.started' }))).not.toThrow();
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
