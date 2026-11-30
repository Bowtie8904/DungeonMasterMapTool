import Ajv2020, { type ErrorObject } from 'ajv/dist/2020.js';
import sharedSchema from '../../../src/main/resources/daggerheart/automation-v2.schema.json';
import { templatePlaceholders, validateTexts } from '../daggerheart/texts';
import { assertJson, CatalogValidationError, isObject, pointer, reject, type Diagnostic } from './diagnostics';
import { ExpressionError, expressionType, isAssignable, parseExpression, ROLL_CONTEXT, ROLL_DIE, typeName } from './expression';
import type { Automation, Catalog, CatalogSource, Dice, ResourceRef, Rule, Signature, Step, Template,
  Trigger, ValidationOptions, Value, ValueType } from './schema';

const ajv = new Ajv2020({ strict: true, strictRequired: false, allErrors: true, allowUnionTypes: true });
const catalogShape = ajv.compile<Catalog>(sharedSchema);
const signatureShape = ajv.compile<Signature>({ $ref: `${sharedSchema.$id}#/$defs/signature` });
export const MAX_EXPANDED_STEPS = 10000;
export const MAX_WORKFLOW_DEPTH = 32;

function shapeDiagnostics(errors: readonly ErrorObject[], prefix = ''): Diagnostic[] {
  return errors.filter(error => !['if', 'anyOf', 'oneOf'].includes(error.keyword)).slice(0, 25).map(error => {
    let path = prefix + error.instancePath;
    let message = error.message ?? 'Invalid value';
    if (error.keyword === 'additionalProperties') {
      path = pointer(path, String(error.params.additionalProperty));
      message = 'Unknown field';
    } else if (error.keyword === 'required') {
      path = pointer(path, String(error.params.missingProperty));
      message = 'Required field is missing';
    } else if (error.keyword === 'enum') message = `Expected one of ${JSON.stringify(error.params.allowedValues)}`;
    else if (error.keyword === 'const') message = `Expected ${JSON.stringify(error.params.allowedValue)}`;
    return { path, code: 'schema', message };
  });
}

interface Context {
  scope: Record<string, ValueType>;
  resources: Set<string>;
  counters: Set<string>;
  trigger?: Trigger;
  inventory?: boolean;
}

function scopeFor(resources: Set<string>, parameters: Record<string, ValueType>, trigger?: Trigger): Record<string, ValueType> {
  const scope: Record<string, ValueType> = {
    actor: 'actor', source: { object: { id: 'string', name: 'string', category: 'string' } },
    gm: { object: { fear: 'number' } },
    resources: { object: Object.fromEntries([...resources].map(id => [id, 'number' as const])) },
    params: { object: parameters }, results: { object: {} }, locals: { object: {} },
  };
  if (trigger?.type === 'roll') scope.event = { object: { roll: trigger.phase === 'before' ? ROLL_CONTEXT : 'roll' } };
  if (trigger?.type === 'event' && trigger.event === 'rest.completed')
    scope.event = { object: { rest: { object: { kind: 'string' } } } };
  if (trigger?.type === 'event' && trigger.event.startsWith('damage.'))
    scope.event = { object: { damage: { object: { amount: 'number', severity: 'number', markedHp: 'number', type: 'string' } } } };
  return scope;
}

function fork(context: Context): Context {
  return { ...context, scope: structuredClone(context.scope) };
}

class Validator {
  private readonly templates = new Map<string, { value: Template; path: string }>();
  private readonly sizes = new Map<string, { count: number; depth: number }>();
  private readonly templateContexts = new Set<string>();

  constructor(private readonly catalog: Catalog, private readonly handlers: Readonly<Record<string, Signature>>) {
    for (const [i, template] of (catalog.templates ?? []).entries()) {
      const path = `/templates/${i}`;
      if (this.templates.has(template.id)) reject(`${path}/id`, 'duplicate', `Duplicate template "${template.id}"`);
      this.templates.set(template.id, { value: template, path });
    }
  }

  validate(): void {
    for (const [id, template] of this.templates) this.templateSize(id, `${template.path}/id`, []);
    for (const { value, path } of this.templates.values()) {
      const context: Context = { scope: scopeFor(new Set(), value.parameters), resources: new Set(), counters: new Set() };
      this.steps(value.steps, `${path}/steps`, context);
      if (value.returns) this.value(value.returns.value, `${path}/returns/value`, context, value.returns.type);
    }
    const ids = new Set<string>();
    for (const [i, entry] of this.catalog.entries.entries()) {
      if (ids.has(entry.id)) reject(`/entries/${i}/id`, 'duplicate', `Duplicate entry ID "${entry.id}"`);
      ids.add(entry.id);
      this.source(entry, `/entries/${i}`);
    }
  }

  private source(source: CatalogSource, path: string): void {
    if (source.automation) this.automation(source.automation, `${path}/automation`);
    for (const key of ['features', 'spells'] as const)
      source[key]?.forEach((child, i) => this.source(child, `${path}/${key}/${i}`));
  }

  private automation(automation: Automation, path: string,
    inventory = this.catalog.category === 'items' || this.catalog.category === 'consumables',
    parameters: Record<string, ValueType> = {}): void {
    const resources = new Set<string>();
    const counters = new Set<string>();
    const ids = new Set<string>();
    for (const [i, rule] of automation.rules.entries()) {
      if (ids.has(rule.id)) reject(`${path}/rules/${i}/id`, 'duplicate', `Duplicate rule "${rule.id}"`);
      ids.add(rule.id);
      for (const [j, step] of rule.steps.entries()) {
        if (step.type !== 'resource' && step.type !== 'counter') continue;
        const declarationPath = `${path}/rules/${i}/steps/${j}`;
        if (rule.trigger.type !== 'passive' || rule.condition !== undefined)
          reject(declarationPath, 'declaration', 'Resources and counters require an unconditional passive rule');
        const names = step.type === 'resource' ? resources : counters;
        if (names.has(step.id)) reject(`${declarationPath}/id`, 'duplicate', `Duplicate ${step.type} "${step.id}"`);
        names.add(step.id);
      }
    }
    this.texts(automation.texts, `${path}/texts`);
    automation.rules.forEach((rule, i) => {
      const rulePath = `${path}/rules/${i}`;
      this.measure(rule.steps, `${rulePath}/steps`, []);
      const context: Context = { scope: scopeFor(resources, parameters, rule.trigger), resources, counters, trigger: rule.trigger, inventory };
      this.rule(rule, rulePath, context);
    });
  }

  private rule(rule: Rule, path: string, context: Context): void {
    if ((rule.trigger.type === 'action' || rule.trigger.type === 'roll' && rule.trigger.activation !== 'automatic') && !rule.label)
      reject(`${path}/label`, 'label', 'User-invoked rules require a label');
    if (rule.trigger.type === 'roll') {
      if (rule.trigger.defaultOn !== undefined && (rule.trigger.phase !== 'before' || rule.trigger.activation !== 'optional'))
        reject(`${path}/trigger/defaultOn`, 'trigger', 'defaultOn is only valid for optional before-roll choices');
      if (rule.trigger.activation === 'required' && rule.trigger.phase !== 'before')
        reject(`${path}/trigger/activation`, 'trigger', 'Required selection only applies before a roll');
      if (rule.trigger.section !== undefined && rule.trigger.phase !== 'after')
        reject(`${path}/trigger/section`, 'trigger', 'Chat sections only apply after a roll');
    }
    this.texts(rule.texts, `${path}/texts`);
    if (rule.condition !== undefined) this.value(rule.condition, `${path}/condition`, context, 'boolean');
    this.steps(rule.steps, `${path}/steps`, context, true);
  }

  private texts(texts: Automation['texts'], path: string): void {
    if (!texts) return;
    const issues = validateTexts(texts, path);
    if (issues.length) reject(path, 'text', issues[0]);
  }

  private value(value: Value, path: string, context: Context, expected?: ValueType): ValueType {
    let actual: ValueType;
    if (typeof value === 'number') actual = 'number';
    else if (typeof value === 'boolean') actual = 'boolean';
    else if (typeof value === 'string') actual = 'string';
    else if (Array.isArray(value)) {
      const itemType = typeof expected === 'object' && 'array' in expected ? expected.array : undefined;
      const types = value.map((item, i) => this.value(item, pointer(path, i), context, itemType));
      let element = types[0] ?? itemType ?? 'number';
      for (const type of types) {
        if (isAssignable(element, type)) element = type;
        else if (!isAssignable(type, element)) reject(path, 'type', 'Collections must contain one consistent type');
      }
      actual = { array: element, maxItems: value.length };
    } else if (Object.hasOwn(value, 'expr')) {
      if (typeof value.expr !== 'string') reject(`${path}/expr`, 'expression', 'Expected an expression string');
      try {
        actual = expressionType(parseExpression(value.expr), context.scope);
      } catch (error) {
        if (!(error instanceof ExpressionError)) throw error;
        reject(`${path}/expr`, 'expression', error.message);
      }
    } else {
      const fields = typeof expected === 'object' && 'object' in expected ? expected.object : {};
      actual = { object: Object.fromEntries(Object.entries(value)
        .map(([key, child]) => [key, this.value(child, pointer(path, key), context, fields[key])])) };
    }
    if (expected && !isAssignable(actual, expected))
      reject(path, 'type', `Expected ${typeName(expected)}, got ${typeName(actual)}`);
    return actual;
  }

  private resource(ref: ResourceRef, path: string, context: Context): void {
    if ('expr' in ref) this.value(ref, path, context, 'resource');
    else if ('resource' in ref && !context.resources.has(ref.resource))
      reject(`${path}/resource`, 'reference', `Undeclared source resource "${ref.resource}"; cross-source resources require an explicit binding`);
  }

  private dice(dice: Dice, path: string, context: Context): void {
    this.value(dice.count, `${path}/count`, context, 'number');
    this.value(dice.sides, `${path}/sides`, context, 'number');
    if (dice.bonus !== undefined) this.value(dice.bonus, `${path}/bonus`, context, 'number');
  }

  private binding(name: string, type: ValueType, path: string, context: Context, root = 'results'): void {
    const values = context.scope[root];
    if (typeof values === 'string' || !('object' in values)) reject(path, 'scope', `Invalid ${root} scope`);
    if (Object.hasOwn(values.object, name)) reject(path, 'duplicate', `Binding "${root}.${name}" already exists`);
    values.object[name] = type;
  }

  private arguments(args: Record<string, Value>, parameters: Record<string, ValueType>, path: string, context: Context): void {
    for (const key of Object.keys(parameters))
      if (!Object.hasOwn(args, key)) reject(pointer(path, key), 'argument', `Missing argument "${key}"`);
    for (const [key, value] of Object.entries(args)) {
      if (!Object.hasOwn(parameters, key)) reject(pointer(path, key), 'argument', `Unknown argument "${key}"`);
      this.value(value, pointer(path, key), context, parameters[key]);
    }
  }

  private allowed(step: Step, trigger: Trigger | undefined, path: string, inventory?: boolean): void {
    if (step.type === 'consumeItem' && inventory === false)
      reject(path, 'context', 'consumeItem requires an inventory source, not a feature or effect');
    if (!trigger) return;
    const passive = trigger.type === 'passive';
    if (['resource', 'counter', 'modify'].includes(step.type) && !passive)
      reject(path, 'context', `${step.type} requires a passive rule`);
    if (step.type === 'grant' && (step.lifetime === 'source') !== passive)
      reject(`${path}/lifetime`, 'context', 'Source-lifetime grants require a passive rule; permanent grants require an event or action');
    if (passive && !['resource', 'counter', 'modify', 'grant', 'let', 'branch', 'forEach', 'call'].includes(step.type))
      reject(path, 'context', `${step.type} cannot run in a passive rule`);
    if (step.type === 'rollModifier' && trigger.type !== 'roll')
      reject(path, 'context', 'rollModifier requires a roll trigger');
    if (step.type === 'rollOutcome' && (trigger.type !== 'roll' || trigger.phase !== 'after'))
      reject(path, 'context', 'rollOutcome requires an after-roll trigger');
  }

  private templateContext(id: string, trigger: Trigger | undefined, path: string, inventory?: boolean): void {
    const key = `${id}:${trigger?.type ?? 'template'}:${trigger?.type === 'roll' ? trigger.phase : ''}:${inventory}`;
    if (this.templateContexts.has(key)) return;
    this.templateContexts.add(key);
    const visit = (steps: Step[]) => {
      for (const step of steps) {
        this.allowed(step, trigger, path, inventory);
        if (step.type === 'call') this.templateContext(step.template, trigger, path, inventory);
        else if (step.type === 'branch') { visit(step.then); visit(step.else ?? []); }
        else if (step.type === 'forEach') visit(step.steps);
      }
    };
    const template = this.templates.get(id);
    if (template) visit(template.value.steps);
  }

  private steps(steps: Step[], path: string, context: Context, declarations = false): void {
    steps.forEach((step, i) => {
      const at = pointer(path, i);
      this.allowed(step, context.trigger, at, context.inventory);
      let output: ValueType | undefined;
      switch (step.type) {
        case 'resource':
        case 'counter':
          if (!declarations || !context.trigger)
            reject(at, 'declaration', 'Declare resources and counters directly in an unconditional passive rule, not a workflow or template');
          if (step.type === 'resource') {
            this.value(step.initial, `${at}/initial`, { ...context, scope: { ...context.scope, resources: { object: {} } } }, 'number');
            if (step.max !== undefined) this.value(step.max, `${at}/max`, context, 'number');
            if (typeof step.initial === 'number' && typeof step.max === 'number' && step.initial > step.max)
              reject(`${at}/initial`, 'bounds', 'Initial value exceeds the resource maximum');
          } else this.value(step.max, `${at}/max`, context, 'number');
          break;
        case 'modify': this.value(step.value, `${at}/value`, context, 'number'); break;
        case 'grant': this.value(step.amount, `${at}/amount`, context, 'number'); break;
        case 'spend':
        case 'change':
          this.resource(step.resource, `${at}/resource`, context);
          if (step.type === 'change' && 'track' in step.resource
              && (step.operation === 'gain' && step.resource.track !== 'hope' || step.operation === 'mark' && step.resource.track === 'hope'))
            reject(`${at}/operation`, 'resource', 'Gain Hope; mark HP, Stress or Armor. Use clear or set explicitly for other changes');
          if (step.amount !== 'all') this.value(step.amount, `${at}/amount`, context, 'number');
          else if (step.type === 'change' && !['clear', 'mark'].includes(step.operation))
            reject(`${at}/amount`, 'amount', '"all" is only defined for clear or mark');
          if (step.type === 'change' && step.target) {
            this.value(step.target, `${at}/target`, context, 'actor');
            if (!('track' in step.resource))
              reject(`${at}/resource`, 'resource', 'Cross-actor changes require an explicit core track, not a source-local resource');
          }
          if (step.type === 'change') output = 'number';
          break;
        case 'use':
          if (!context.counters.has(step.counter)) reject(`${at}/counter`, 'reference', `Undeclared counter "${step.counter}"`);
          break;
        case 'consumeItem':
          this.value(step.amount, `${at}/amount`, context, 'number');
          break;
        case 'roll': this.dice(step.dice, `${at}/dice`, context); output = 'roll'; break;
        case 'rollModifier':
          if (step.value !== undefined) this.value(step.value, `${at}/value`, context, 'number');
          if (step.dice) this.dice(step.dice, `${at}/dice`, context);
          break;
        case 'rollOutcome': break;
        case 'editDice':
          this.value(step.roll, `${at}/roll`, context, 'roll');
          this.value(step.where, `${at}/where`, { ...context, scope: { ...context.scope, die: ROLL_DIE } }, 'boolean');
          if (step.operation === 'set') {
            if (step.value === undefined) reject(`${at}/value`, 'value', 'Setting a die requires a value');
            this.value(step.value, `${at}/value`, { ...context, scope: { ...context.scope, die: ROLL_DIE } }, 'number');
          } else if (step.value !== undefined) reject(`${at}/value`, 'value', 'Only set accepts an explicit die value');
          output = 'roll';
          break;
        case 'choose': {
          if (step.min > step.max || step.max > step.options.length)
            reject(`${at}/max`, 'bounds', 'Require min <= max <= number of distinct options');
          const ids = new Set<string>();
          step.options.forEach((option, j) => {
            if (ids.has(option.id)) reject(`${at}/options/${j}/id`, 'duplicate', `Duplicate choice "${option.id}"`);
            ids.add(option.id);
            if (option.condition !== undefined) this.value(option.condition, `${at}/options/${j}/condition`, context, 'boolean');
          });
          output = { array: 'string', maxItems: step.max };
          break;
        }
        case 'selectTargets':
          if (step.min > step.max) reject(`${at}/max`, 'bounds', 'Target maximum must be at least the minimum');
          if (step.filter !== undefined)
            this.value(step.filter, `${at}/filter`, { ...context, scope: { ...context.scope, candidate: 'actor' } }, 'boolean');
          output = { array: 'actor', maxItems: step.max };
          break;
        case 'let': output = this.value(step.value, `${at}/value`, context); break;
        case 'branch':
          this.value(step.condition, `${at}/condition`, context, 'boolean');
          this.steps(step.then, `${at}/then`, fork(context));
          this.steps(step.else ?? [], `${at}/else`, fork(context));
          break;
        case 'forEach': {
          const type = this.value(step.collection, `${at}/collection`, context);
          if (typeof type === 'string' || !('array' in type)) reject(`${at}/collection`, 'type', 'Iteration requires a bounded collection');
          const child = fork(context);
          this.binding(step.item, type.array, `${at}/item`, child, 'locals');
          this.steps(step.steps, `${at}/steps`, child);
          break;
        }
        case 'call': {
          const template = this.templates.get(step.template);
          if (!template) reject(`${at}/template`, 'reference', `Unknown template "${step.template}"`);
          this.arguments(step.args, template.value.parameters, `${at}/args`, context);
          this.templateContext(step.template, context.trigger, `${at}/template`, context.inventory);
          output = template.value.returns?.type;
          break;
        }
        case 'handler': {
          if (!Object.hasOwn(this.handlers, step.handler))
            reject(`${at}/handler`, 'handler', `No registered handler "${step.handler}"; a catalog cannot supply executable code`);
          const signature = this.handlers[step.handler];
          this.arguments(step.args, signature.parameters, `${at}/args`, context);
          output = signature.output;
          break;
        }
        case 'applyEffect':
        case 'setMode': {
          if (step.type === 'applyEffect' && step.target) this.value(step.target, `${at}/target`, context, 'actor');
          const bindings = Object.fromEntries(Object.entries(step.effect.bindings ?? {})
            .map(([key, value]) => [key, this.value(value, pointer(`${at}/effect/bindings`, key), context)]));
          if (step.effect.automation) this.automation(step.effect.automation, `${at}/effect/automation`, false, bindings);
          if (step.type === 'applyEffect') output = 'effect';
          break;
        }
        case 'removeEffect':
          if (step.target) this.value(step.target, `${at}/target`, context, 'actor');
          break;
        case 'createEntity':
          for (const [key, value] of Object.entries(step.stats)) this.value(value, pointer(`${at}/stats`, key), context, 'number');
          output = 'entity';
          break;
        case 'report': {
          const values = step.values ?? {};
          for (const [key, value] of Object.entries(values)) {
            const type = this.value(value, pointer(`${at}/values`, key), context);
            if (!['number', 'string', 'boolean'].some(scalar => scalar === type))
              reject(pointer(`${at}/values`, key), 'type', 'Report substitutions must be scalar values');
          }
          for (const name of templatePlaceholders(step.text))
            if (!Object.hasOwn(values, name)) reject(`${at}/text`, 'text', `Missing report value "{${name}}"`);
          break;
        }
      }
      if ('as' in step && step.as) {
        if (!output) reject(`${at}/as`, 'output', 'This operation does not return a value');
        this.binding(step.as, output, `${at}/as`, context);
      }
    });
  }

  private templateSize(id: string, path: string, stack: string[]): { count: number; depth: number } {
    if (stack.includes(id)) reject(path, 'cycle', `Template cycle: ${[...stack, id].join(' -> ')}`);
    const cached = this.sizes.get(id);
    if (cached) return cached;
    const template = this.templates.get(id);
    if (!template) reject(path, 'reference', `Unknown template "${id}"`);
    if (stack.length >= MAX_WORKFLOW_DEPTH) reject(path, 'limit', `Template depth exceeds ${MAX_WORKFLOW_DEPTH}`);
    const size = this.measure(template.value.steps, `${template.path}/steps`, [...stack, id]);
    this.sizes.set(id, size);
    return size;
  }

  private measure(steps: Step[], path: string, stack: string[]): { count: number; depth: number } {
    let count = 0;
    let depth = 1;
    steps.forEach((step, i) => {
      const at = pointer(path, i);
      let nested = { count: 0, depth: 0 };
      if (step.type === 'call') nested = this.templateSize(step.template, `${at}/template`, stack);
      else if (step.type === 'branch') {
        const yes = this.measure(step.then, `${at}/then`, stack);
        const no = this.measure(step.else ?? [], `${at}/else`, stack);
        nested = { count: Math.max(yes.count, no.count), depth: Math.max(yes.depth, no.depth) };
      } else if (step.type === 'forEach') {
        nested = this.measure(step.steps, `${at}/steps`, stack);
        nested = { ...nested, count: nested.count * step.maxIterations };
      } else if ((step.type === 'applyEffect' || step.type === 'setMode') && step.effect.automation) {
        for (const [j, rule] of step.effect.automation.rules.entries()) {
          const size = this.measure(rule.steps, `${at}/effect/automation/rules/${j}/steps`, stack);
          nested = { count: nested.count + size.count, depth: Math.max(nested.depth, size.depth) };
        }
      }
      count += 1 + nested.count;
      depth = Math.max(depth, 1 + nested.depth);
      if (count > MAX_EXPANDED_STEPS) reject(at, 'limit', `Expanded workflow exceeds ${MAX_EXPANDED_STEPS} steps`);
      if (depth > MAX_WORKFLOW_DEPTH) reject(at, 'limit', `Workflow depth exceeds ${MAX_WORKFLOW_DEPTH}`);
    });
    return { count, depth };
  }
}

/** Strict, non-mutating validation. Returns the same object only after structural and semantic checks pass. */
export function validateCatalog(value: unknown, options: ValidationOptions = {}): Catalog {
  try {
    assertJson(value);
    if (!catalogShape(value)) throw new CatalogValidationError(shapeDiagnostics(catalogShape.errors ?? []));
    const handlers = options.handlers ?? {};
    assertJson(handlers);
    for (const [key, signature] of Object.entries(handlers))
      if (!signatureShape(signature))
        throw new CatalogValidationError(shapeDiagnostics(signatureShape.errors ?? [], pointer('/handlers', key)));
    new Validator(value, handlers).validate();
    return value;
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}

export function requireEnvelope(value: unknown, version: number): asserts value is Record<string, unknown> {
  assertJson(value);
  if (!isObject(value)) reject('', 'catalog', 'Expected a catalog object');
  if (value.format !== 'dmmap-daggerheart') reject('/format', 'format', 'Expected "dmmap-daggerheart"');
  if (value.version !== version) reject('/version', 'version', `Expected catalog version ${version}, received ${JSON.stringify(value.version) ?? 'missing'}`);
}
