// The descriptors' placements (which rule kinds a step may appear in, directly or nested, with or without an "Only if"
// condition, in which categories) agree with the validator. The validator runs on the test catalogs' steps (each with the declarations
// its entry makes and the steps before it; the test-step-zoo entries hold a sample of every step type) and on every step's new-step default, placed in a rule of every kind; a context rejection
// at the step means "not allowed there", a fully valid rule means "allowed there".
import { describe, expect, it } from 'vitest';
import { fillRuleTexts, fillStepTexts } from '../automation/required-texts';
import { CatalogValidationError } from '../automation/diagnostics';
import { REST_EVENTS, TRIGGER_EVENTS, type Category, type Rule, type Trigger } from '../automation/schema';
import { validateCatalog } from '../automation/validate';
import { stepUnavailable, placeOf, ruleContext } from './contexts';
import { STEPS } from './descriptors';
import { rulesOf, stepsIn } from '../test-support/catalog-rules';
import { testCatalogFiles } from '../test-support/test-catalogs';
import type { Placement, RuleContext } from './types';

type Json = Record<string, unknown>;

const CHOICE_EVENTS: readonly string[] = [...REST_EVENTS, 'rest.reported', 'damage.before'];
const TRIGGERS: Record<RuleContext, Trigger[]> = {
  passive: [{ type: 'passive' }],
  action: [{ type: 'action' }],
  downtime: [{ type: 'action', timing: 'downtime' }, { type: 'action', timing: 'rest' }],
  rollBefore: [{ type: 'roll', phase: 'before', on: 'any', activation: 'optional' }, { type: 'roll', phase: 'before', on: 'any', activation: 'automatic' }],
  rollAfter: [{ type: 'roll', phase: 'after', on: 'any', activation: 'automatic' }, { type: 'roll', phase: 'after', on: 'any', activation: 'optional' }],
  claim: [{ type: 'claim' }],
  watch: [{ type: 'watch', condition: { expr: 'true' }, edge: 'enter' }],
  ...Object.fromEntries(TRIGGER_EVENTS.map(event => [`event:${event}`,
    [{ type: 'event', event, ...CHOICE_EVENTS.includes(event) && { activation: 'optional' } } as Trigger]])),
} as Record<RuleContext, Trigger[]>;
const CONTEXTS = Object.keys(TRIGGERS) as RuleContext[];

interface Sample { step: Json; prefix: Json[]; support: Json[]; category: Category }

const DECLARATIONS = new Set(['resource', 'bindPool', 'counter', 'state']);
const withType = (type: string) => ({ type, ...structuredClone(STEPS[type].defaults) });
/** What the new-step defaults refer to: a counter "uses", a saved value "value", a resource "points", a creature and a mode. */
const DEFAULT_SUPPORT: Json[] = [
  { id: 'support-passive', trigger: { type: 'passive' }, steps: [withType('counter'), withType('state'), withType('resource')] },
  { id: 'support-action', trigger: { type: 'action' }, steps: [withType('createEntity'), withType('setMode')] },
];

/** The declarations of an automation a step may refer to: its passive declarations, created creatures and modes. */
function supportOf(automation: Json, sample: Json): Json[] {
  const declarations: Json[] = [];
  const actions: Json[] = [];
  for (const rule of automation.rules as Json[]) {
    if ((rule.trigger as Json).type === 'passive' && rule.condition === undefined)
      for (const step of rule.steps as Json[]) if (DECLARATIONS.has(step.type as string) && step !== sample) declarations.push(step);
    stepsIn(rule.steps, step => { if ((step.type === 'createEntity' || step.type === 'setMode') && step !== sample) actions.push(step); });
  }
  return [
    ...declarations.length ? [{ id: 'support-passive', trigger: { type: 'passive' }, steps: declarations }] : [],
    ...actions.length ? [{ id: 'support-action', trigger: { type: 'action' }, steps: actions }] : [],
  ];
}

const MAX_SAMPLES = 10;
const samples = new Map<string, Sample[]>();
const seen = new Set<string>();
for (const file of testCatalogFiles())
  for (const { automation, rule } of rulesOf(file))
    stepsIn(rule.steps, (step, topLevel, index) => {
      const type = step.type as string;
      const list = samples.get(type) ?? [];
      const prefix = topLevel ? (rule.steps as Json[]).slice(0, index) : [];
      const key = JSON.stringify([step, prefix.map(item => item.type)]);
      if (list.length >= MAX_SAMPLES || seen.has(key)) return;
      seen.add(key);
      list.push({ step, prefix, support: supportOf(automation, step), category: file.category });
      samples.set(type, list);
    });
const defaultCategory = (type: string, context: RuleContext): Category =>
  STEPS[type].placement.categories?.[0] ?? (context === 'event:armor.cleared' ? 'armor' : 'domain-cards');
const created = withType('createEntity');
const defaultSamples = (type: string): Sample[] => [
  { step: withType(type), prefix: [], support: DEFAULT_SUPPORT, category: 'domain-cards' },
  // A choice with its own placement (a grant's lifetime) is tried with each of its values.
  ...Object.entries(STEPS[type].fields).flatMap(([key, field]) => (field.options ?? []).filter(option => option.placement)
    .map(option => ({ step: { ...withType(type), [key]: option.value }, prefix: [], support: DEFAULT_SUPPORT, category: 'domain-cards' as Category }))),
  // A creature's steps name a creature an earlier step created.
  ...type === 'updateEntity' || type === 'removeEntity' ? [{ step: withType(type), prefix: [created], support: DEFAULT_SUPPORT, category: 'domain-cards' as Category }] : [],
  // Dice steps outside a roll rule read a roll an earlier step made; a loop reads a list an earlier step made.
  ...type === 'editDice' || type === 'selectDice' ? [{ step: { ...withType(type), roll: { expr: 'results.roll' } }, prefix: [withType('roll')],
    support: DEFAULT_SUPPORT, category: 'domain-cards' as Category }] : [],
  ...type === 'forEach' ? [{ step: { ...withType(type), collection: { expr: 'results.list' } }, prefix: [{ type: 'let', value: [1, 2], as: 'list' }],
    support: DEFAULT_SUPPORT, category: 'domain-cards' as Category }] : [],
];

type Outcome = 'valid' | 'context' | 'other' | 'skip';
interface Run { outcome: Outcome; message?: string }

const HANDLERS = { handler: { parameters: {} } };
const TEMPLATES = [{ id: 'template', parameters: {}, steps: [] }];

function run(sample: Sample, trigger: Trigger, category: Category, how: { nested?: boolean; conditional?: boolean } = {}): Run {
  const step = structuredClone(sample.step);
  const prefix = structuredClone(sample.prefix);
  const steps = how.nested ? [...prefix, { type: 'branch', condition: true, then: [step] }] : [...prefix, step];
  const rule = { id: 'rule-under-test', trigger: structuredClone(trigger), ...how.conditional && { condition: true }, steps } as unknown as Rule;
  const support = structuredClone(sample.support) as unknown as Rule[];
  for (const item of [...support, rule]) {
    fillRuleTexts(item, { source: 'Test' });
    fillStepTexts(item.steps, { source: 'Test' });
  }
  const stepPath = `/entries/0/automation/rules/${support.length}/steps/${prefix.length}${how.nested ? '/then/0' : ''}`;
  try {
    validateCatalog({ format: 'dmmap-daggerheart', version: 2, category, templates: TEMPLATES,
      entries: [{ id: 'test', name: 'Test', automation: { rules: [...support, rule] } }] }, { handlers: HANDLERS });
    return { outcome: 'valid' };
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    const diagnostic = error.diagnostics[0];
    if (diagnostic.code !== 'context' && diagnostic.code !== 'declaration') return { outcome: 'other', message: diagnostic.message };
    const atStep = diagnostic.path === stepPath || diagnostic.path.startsWith(`${stepPath}/`);
    return { outcome: atStep ? 'context' : 'skip', message: diagnostic.message };
  }
}

/** Whether the validator accepts some sample of `type` in `context` (true), rejects all for their place (false), or cannot tell. */
function verdict(type: string, context: RuleContext, how: { nested?: boolean; conditional?: boolean; category?: Category } = {},
  candidates?: Sample[]): { allowed?: boolean; message?: string; valid: Sample[] } {
  let rejected: string | undefined;
  const valid: Sample[] = [];
  for (const sample of candidates ?? [...samples.get(type) ?? [], ...defaultSamples(type)])
    for (const trigger of TRIGGERS[context]) {
      const category = how.category ?? (sample.support === DEFAULT_SUPPORT ? defaultCategory(type, context) : sample.category);
      const result = run(sample, trigger, category, how);
      if (result.outcome === 'valid') { valid.push(sample); break; }
      if (result.outcome === 'context') rejected ??= result.message;
    }
  return { allowed: valid.length ? true : rejected !== undefined ? false : undefined, message: rejected, valid };
}

const topLevelIn = (placement: Placement, context: RuleContext) =>
  placement.topLevel === true || Array.isArray(placement.topLevel) && placement.topLevel.includes(context);

describe('step placements agree with the validator', () => {
  const placements = new Map<string, Map<RuleContext, Sample[]>>();

  it.each(Object.keys(STEPS))('%s: allowed in exactly the rule kinds the validator accepts', type => {
    const placement = STEPS[type].placement;
    const problems: string[] = [];
    const accepted = new Map<RuleContext, Sample[]>();
    for (const context of CONTEXTS) {
      const { allowed, message, valid } = verdict(type, context);
      if (allowed) accepted.set(context, valid);
      const described = placement.in.includes(context);
      if (allowed === true && !described) problems.push(`${context}: the validator accepts it, the descriptor does not offer it`);
      if (allowed === false && described) problems.push(`${context}: the descriptor offers it, the validator rejects it ("${message}")`);
    }
    placements.set(type, accepted);
    expect(problems).toEqual([]);
    // Every step is accepted somewhere, so its placement is checked against something.
    expect(accepted.size).toBeGreaterThan(0);
  });

  it.each(Object.keys(STEPS))('%s: nesting, "Only if" and category rules match the validator', type => {
    const placement = STEPS[type].placement;
    const problems: string[] = [];
    const accepted = placements.get(type) ?? new Map<RuleContext, Sample[]>();
    for (const [context, valid] of accepted) {
      const nested = verdict(type, context, { nested: true }, valid);
      if (nested.allowed === true && topLevelIn(placement, context)) problems.push(`${context}: nested steps are accepted, the descriptor says top level only`);
      if (nested.allowed === false && !topLevelIn(placement, context)) problems.push(`${context}: nested steps are rejected ("${nested.message}"), the descriptor allows them`);
      if (context === 'passive') {
        const conditional = verdict(type, context, { conditional: true }, valid);
        if (conditional.allowed === true && placement.unconditional) problems.push('passive: a condition is accepted, the descriptor says unconditional');
        if (conditional.allowed === false && !placement.unconditional) problems.push(`passive: a condition is rejected ("${conditional.message}"), the descriptor allows it`);
      }
    }
    if (placement.categories) {
      const [context, valid] = [...accepted][0] ?? [];
      const other = (['weapons', 'armor'] as Category[]).find(category => !placement.categories!.includes(category))!;
      if (context && verdict(type, context, { category: other }, valid).allowed !== false)
        problems.push(`category ${other}: accepted, the descriptor limits it to ${placement.categories.join(', ')}`);
    }
    expect(problems).toEqual([]);
  });
});

describe('step picker availability', () => {
  it('names the rule kind of every trigger', () => {
    expect(ruleContext({ type: 'action', timing: 'rest' })).toBe('downtime');
    expect(ruleContext({ type: 'roll', phase: 'after', on: 'any', activation: 'optional' })).toBe('rollAfter');
    expect(ruleContext({ type: 'event', event: 'damage.before' })).toBe('event:damage.before');
  });

  it('disables a step with its reason where the validator rejects it', () => {
    const passive = placeOf({ trigger: { type: 'passive' } });
    expect(stepUnavailable('modify', passive)).toBeUndefined();
    expect(stepUnavailable('spend', passive)).toBe(STEPS.spend.placement.reason);
    expect(stepUnavailable('counter', placeOf({ trigger: { type: 'passive' }, condition: true }))).toBe(STEPS.counter.placement.reason);
    expect(stepUnavailable('outgoingDamage', placeOf({ trigger: { type: 'roll', phase: 'before', on: 'damage', activation: 'optional' } }, true)))
      .toBe(STEPS.outgoingDamage.placement.reason);
    expect(stepUnavailable('consumeItem', placeOf({ trigger: { type: 'action' } }, false, 'domain-cards'))).toBe(STEPS.consumeItem.placement.reason);
    expect(stepUnavailable('consumeItem', placeOf({ trigger: { type: 'action' } }, false, 'consumables'))).toBeUndefined();
  });

  it('never disables a test catalog step where it is (the step zoo holds every step type)', () => {
    const problems: string[] = [];
    for (const file of testCatalogFiles())
      for (const { rule, nested } of rulesOf(file)) {
        if (nested) continue;
        const r = rule as unknown as Rule;
        stepsIn(rule.steps, (step, topLevel) => {
          const reason = stepUnavailable(step.type as string, placeOf(r, !topLevel, file.category));
          if (reason) problems.push(`${file.category}/${file.stem} ${r.id}: ${step.type as string} (${reason})`);
        });
      }
    expect(problems).toEqual([]);
  });
});

