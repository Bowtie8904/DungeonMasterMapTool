// The semantic validator: one `Validator` per catalog or template library checks sources, rules and steps. Each step type is
// checked by its validator in `STEP_VALIDATORS` (steps/index.ts), which reaches the validator through `Checker`.

import { pointer } from '../../core/util/json';
import { templatePlaceholders } from '../../core/util/text-template';
import { CatalogValidationError, reject } from '../diagnostics';
import { ExpressionError, expressionType, isAssignable, parseExpression, typeName } from '../expression';
import { AFTER_ROLL_DICE, BEFORE_ROLL_DICE, CLAIM_STEPS } from '../step-sets';
import { walkStepPaths, walkSteps } from '../step-tree';
import { REST_EVENTS, type Automation, type Catalog, type CatalogIds, type CatalogSource, type Category, type DefinitionKind, type Dice, type Effect, type ResourceRef, type Rule, type Signature, type Step, type Template, type Trigger, type ValidationOptions, type Value, type ValueType } from '../schema';
import { optionTableAtTopLevel, PASSIVE_ONLY, DAMAGE_AFTER_CONTEXT, ARMOR_CLEARED_CONTEXT, ARMOR_CLEARED_STEPS, HELP_ALLY_CONTEXT, TRANSFORM_CONTEXT, SUMMON_CONTEXT, SUMMON_REQUESTED_ROLL, BORROW_CONTEXT, REPLACE_ANCESTRY_CONTEXT, GAIN_ITEM_CONTEXT, REFRESH_USES_CONTEXT, RESTORE_USE_CONTEXT, EXPIRY_CONTEXT, isLiteralTrackChange, isExpiryConsequence, PASSIVE_STEPS, isClaimSourceExpression, isClaimSourceTarget, REROLL_REST_DIE_CONTEXT, restRule, isRollRewardRule, isInsteadRewardRule, INSTEAD_REWARD_CONTEXT, userInvoked, chatButtonRule, CHAT_BUTTON_CONTEXT, sheetButtonRule, SHEET_BUTTON_CONTEXT, MENU_BUTTON_CONTEXT } from './contexts';
import { type Declarations, declarations, type Context, scopeFor } from './scope';
import { definitionShapes, shapeDiagnostics, checkType, isOptional } from './shapes';
import { templateSize, measureSteps } from './size';
import { checkEffect } from './steps/effects';
import { missingRuleTexts, missingTextMessage, missingStepTexts, missingStepTextMessage, validateTexts } from './texts';
import { declareSource, presentationChecks } from './declarations';
import { STEP_VALIDATORS, type StepValidator } from './steps';
import type { Checker } from './checker';

export class Validator implements Checker {
  readonly templates = new Map<string, { value: Template; path: string }>();
  private readonly own: string[] = [];
  readonly sizes = new Map<string, { count: number; depth: number }>();
  private readonly templateContexts = new Set<string>();
  readonly handlers: Readonly<Record<string, Signature>>;
  /** The depth of effect automation being validated (an effect's damage.after rules and unarmored base never run). */
  effectDepth = 0;
  private readonly catalogs?: CatalogIds;
  /** The typed saved bindings of the effect instance being validated (`ValidationOptions.params`). */
  private readonly params: Record<string, ValueType>;

  constructor(readonly category: Category | undefined, templates: readonly Template[] | undefined,
    options: ValidationOptions) {
    this.handlers = options.handlers ?? {};
    this.catalogs = options.catalogs;
    this.params = { ...options.params ?? {} };
    for (const [i, template] of (options.templates ?? []).entries()) {
      if (this.templates.has(template.id)) reject(`/options/templates/${i}/id`, 'duplicate', `Duplicate template "${template.id}"`);
      this.templates.set(template.id, { value: template, path: `/options/templates/${i}` });
    }
    for (const [i, template] of (templates ?? []).entries()) {
      const path = `/templates/${i}`;
      if (this.templates.has(template.id)) reject(`${path}/id`, 'duplicate', `Duplicate template "${template.id}"`);
      this.templates.set(template.id, { value: template, path });
      this.own.push(template.id);
    }
  }

  validateTemplates(): void {
    for (const id of this.own) templateSize(this, id, `${this.templates.get(id)!.path}/id`, []);
    for (const id of this.own) {
      const { value, path } = this.templates.get(id)!;
      for (const [name, type] of Object.entries(value.parameters)) checkType(type, pointer(`${path}/parameters`, name), false);
      if (value.returns) checkType(value.returns.type, `${path}/returns/type`, false);
      const context: Context = { scope: scopeFor(declarations(), value.parameters), declared: declarations() };
      this.steps(value.steps, `${path}/steps`, context);
      if (value.returns) this.value(value.returns.value, `${path}/returns/value`, context, value.returns.type);
    }
  }

  validateEntries(entries: Catalog['entries']): void {
    const ids = new Set<string>();
    for (const [i, entry] of entries.entries()) {
      if (ids.has(entry.id)) reject(`/entries/${i}/id`, 'duplicate', `Duplicate entry ID "${entry.id}"`);
      ids.add(entry.id);
      this.source(entry, `/entries/${i}`);
    }
  }

  private source(source: CatalogSource, path: string): void {
    if (source.automation) this.automation(source.automation, `${path}/automation`, undefined, this.params);
    for (const key of ['features', 'spells'] as const)
      source[key]?.forEach((child, i) => this.source(child, `${path}/${key}/${i}`));
  }

  automation(automation: Automation, path: string,
    inventory = this.category === 'items' || this.category === 'consumables' || this.category === 'weapons',
    parameters: Record<string, ValueType> = {}, singleRulePath?: string): Declarations {
    const declared = declareSource(this, automation, path, singleRulePath);
    this.texts(automation.texts, `${path}/texts`);
    presentationChecks(automation, path, declared, singleRulePath);
    const stats = new Set([...declared.entities.values()].flatMap(set => [...set]));
    automation.rules.forEach((rule, i) => {
      const rulePath = singleRulePath ?? `${path}/rules/${i}`;
      measureSteps(this, rule.steps, `${rulePath}/steps`, []);
      const context: Context = { scope: scopeFor(declared, parameters, rule.trigger), declared, trigger: rule.trigger, inventory, stats,
        rules: automation.rules };
      this.rule(rule, rulePath, context);
    });
    return declared;
  }

  /** The rule's trigger as its kind allows it, and the steps a lifecycle event rule may have. */
  private triggerChecks(rule: Rule, path: string, context: Context): void {
    if (rule.trigger.type === 'roll') {
      if (rule.trigger.defaultOn !== undefined && (rule.trigger.phase !== 'before' || rule.trigger.activation !== 'optional'))
        reject(`${path}/trigger/defaultOn`, 'trigger', 'defaultOn is only valid for optional before-roll choices');
      if (rule.trigger.activation === 'required' && rule.trigger.phase !== 'before')
        reject(`${path}/trigger/activation`, 'trigger', 'Required selection only applies before a roll');
      for (const field of ['repeatable', 'group'] as const)
        if (rule.trigger[field] !== undefined && rule.trigger.phase !== 'after')
          reject(`${path}/trigger/${field}`, 'trigger', 'Roll claims only apply after a roll');
      if (rule.trigger.groupScope !== undefined && rule.trigger.group === undefined)
        reject(`${path}/trigger/groupScope`, 'trigger', 'groupScope requires a claim group');
    }
    if (rule.trigger.type === 'event') {
      const { activation, defaultOn, event } = rule.trigger;
      if ((activation !== undefined || defaultOn !== undefined) && event !== 'damage.before' && event !== 'rest.reported'
          && !(REST_EVENTS as readonly string[]).includes(event))
        reject(`${path}/trigger/${activation !== undefined ? 'activation' : 'defaultOn'}`, 'trigger',
          'Activation only applies to damage.before and rest choices');
      // A rest report's die is rerolled by a button of the report.
      if (event === 'rest.reported' && (activation !== 'optional' || defaultOn !== undefined))
        reject(`${path}/trigger/activation`, 'trigger', 'A rest.reported rule is optional, without defaultOn');
      if (event === 'damage.after' && (this.category !== 'domain-cards' || this.effectDepth > 0)) reject(`${path}/trigger/event`, 'context', DAMAGE_AFTER_CONTEXT);
      // The rest dialog offers a rest choice as a switch, so it is optional (or automatic: always on).
      if ((REST_EVENTS as readonly string[]).includes(event) && activation === 'required')
        reject(`${path}/trigger/activation`, 'trigger', 'A rest choice is optional or automatic');
      if (defaultOn !== undefined && activation !== 'optional')
        reject(`${path}/trigger/defaultOn`, 'trigger', 'defaultOn is only valid for optional choices');
    }
    // The rest reads one restConfig of a rest choice or downtime action rule.
    if (restRule(rule.trigger) && rule.steps.filter(step => step?.type === 'restConfig').length > 1) {
      const second = rule.steps.findIndex((step, j) => step?.type === 'restConfig' && rule.steps.slice(0, j).some(prior => prior?.type === 'restConfig'));
      reject(`${path}/steps/${second}`, 'duplicate', 'A rest choice or downtime action declares one restConfig');
    }
    if (rule.trigger.type === 'watch') {
      this.value(rule.trigger.condition, `${path}/trigger/condition`, context, 'boolean');
      if (rule.trigger.given !== undefined) this.value(rule.trigger.given, `${path}/trigger/given`, context, 'boolean');
    }
    // The effect lifecycle applies an effect.expired rule's steps itself, browser and host alike.
    if (rule.trigger.type === 'event' && rule.trigger.event === 'effect.expired')
      rule.steps.forEach((step, j) => { if (!isExpiryConsequence(step)) reject(`${path}/steps/${j}`, 'context', EXPIRY_CONTEXT); });
    // Every Armor clear applies the equipped armor's armor.cleared rules itself (browser, runtime and host alike).
    if (rule.trigger.type === 'event' && rule.trigger.event === 'armor.cleared') {
      if (this.category !== 'armor' || this.effectDepth > 0) reject(`${path}/trigger/event`, 'context', ARMOR_CLEARED_CONTEXT);
      rule.steps.forEach((step, j) => {
        if (!isLiteralTrackChange(step) || (step as { resource?: { track?: unknown } }).resource?.track === 'armor')
          reject(`${path}/steps/${j}`, 'context', ARMOR_CLEARED_STEPS);
      });
    }
  }

  private rule(rule: Rule, path: string, context: Context): void {
    if (userInvoked(rule.trigger) && !rule.label)
      reject(`${path}/label`, 'label', 'User-invoked rules require a label');
    this.triggerChecks(rule, path, context);
    if (rule.presentation?.confirm !== undefined && !userInvoked(rule.trigger))
      reject(`${path}/presentation/confirm`, 'presentation', 'Confirmation text only applies to user-invoked rules');
    // An after-roll rule reports too (one whose own roll is its record does not).
    if (rule.presentation?.noReport !== undefined && (rule.presentation.noReport !== true
        || rule.trigger.type !== 'action' && !(rule.trigger.type === 'roll' && rule.trigger.phase === 'after')))
      reject(`${path}/presentation/noReport`, 'presentation', 'noReport must be true and only applies to action and after-roll rules');
    // An after-roll rule may report only its own lines too (Zone of Protection's activation).
    if (rule.presentation?.explicitReport !== undefined && (rule.presentation.explicitReport !== true
        || rule.trigger.type !== 'action' && !(rule.trigger.type === 'roll' && rule.trigger.phase === 'after')))
      reject(`${path}/presentation/explicitReport`, 'presentation', 'explicitReport must be true and only applies to action and after-roll rules');
    if (rule.presentation?.chatButton !== undefined && !chatButtonRule(rule.trigger))
      reject(`${path}/presentation/chatButton`, 'presentation', CHAT_BUTTON_CONTEXT);
    for (const field of ['sheetButton', 'menu'] as const)
      if (rule.presentation?.[field] !== undefined && !sheetButtonRule(rule.trigger))
        reject(`${path}/presentation/${field}`, 'presentation', SHEET_BUTTON_CONTEXT);
    if (rule.presentation?.sheetButton !== undefined && rule.presentation.menu !== undefined)
      reject(`${path}/presentation/sheetButton`, 'presentation', MENU_BUTTON_CONTEXT);
    // A damage.before rule (a mitigation option) may carry `optionId` only: the option that keeps its effect (`unlessOption`).
    const damageOption = rule.trigger.type === 'event' && rule.trigger.event === 'damage.before';
    if ((rule.presentation?.selectionGroup !== undefined || rule.presentation?.optionValue !== undefined
        || rule.presentation?.optionDice !== undefined || rule.presentation?.mergeRollModifier !== undefined
        || rule.presentation?.optionId !== undefined && !damageOption || rule.presentation?.optionOwnUses !== undefined)
      && (rule.trigger.type !== 'roll' || rule.trigger.phase !== 'before'))
      reject(`${path}/presentation/selectionGroup`, 'presentation', 'Selection groups apply only to before-roll options');
    if (rule.presentation?.optionOwnUses && !rule.presentation.optionId)
      reject(`${path}/presentation/optionOwnUses`, 'presentation', 'Option-specific uses require an option ID');
    if (rule.presentation?.optionValue !== undefined)
      this.value(rule.presentation.optionValue, `${path}/presentation/optionValue`, context, 'number');
    if (rule.presentation?.optionDice !== undefined)
      this.dice(rule.presentation.optionDice, `${path}/presentation/optionDice`, context);
    this.texts(rule.texts, `${path}/texts`);
    if (rule.followUp !== undefined) this.followUp(rule, path, context);
    if (rule.invite !== undefined) this.invite(rule, path, context);
    if (rule.trigger.type === 'claim' && rule.trigger.opens !== undefined) this.opens(rule, rule.trigger.opens, path);
    if (rule.condition !== undefined) this.value(rule.condition, `${path}/condition`, context, 'boolean');
    // Roll reward bonuses fold into the roll's one reward claim, so their rule is never run as a trigger.
    const reward = rule.steps.findIndex(step => step.type === 'rollReward');
    const insteadReward = reward >= 0 && (rule.steps[reward] as { instead?: true }).instead === true;
    if (insteadReward && !isInsteadRewardRule(rule)) reject(`${path}/steps/${reward}`, 'context', INSTEAD_REWARD_CONTEXT);
    if (reward >= 0 && !insteadReward && !isRollRewardRule(rule))
      reject(`${path}/steps/${reward}`, 'context', 'rollReward requires an automatic after-roll rule for the roller (audience self, no claims or presentation) whose steps are all rollReward');
    optionTableAtTopLevel(rule, path);
    // A summon commits as runs of several sources, which a requested roll's paid prefix cannot split.
    const found: string[] = [];
    let requests = false;
    for (const [step, at] of walkStepPaths(rule.steps, `${path}/steps`)) {
      if (step.type === 'summonEntities') found.push(at);
      if (step.type === 'requestRoll') requests = true;
    }
    if (found.length && requests) reject(found[0], 'context', SUMMON_REQUESTED_ROLL);
    this.steps(rule.steps, `${path}/steps`, context, true);
    // An expression-valued claim limit is evaluated when the run completes, so it reads the run's results.
    if (rule.invite !== undefined && typeof rule.invite.maxClaims === 'object')
      this.value(rule.invite.maxClaims, `${path}/invite/maxClaims`, context, 'number');
    // Every player-visible text of the rule is explicit (checked last, so a rule's other problems are named first).
    const missing = missingRuleTexts(rule)[0];
    if (missing) reject(missing === 'label' ? `${path}/label` : `${path}/texts/${missing}`, 'texts', missingTextMessage(missing));
  }

  /**
   * A chat follow-up: a rule that posts a chat report (an action or an after-roll rule, with a report) names another
   * action rule of the same source that is offered in the chat (`visibility` `chat` or `both`). A template rule has no source rules.
   */
  private followUp(rule: Rule, path: string, context: Context): void {
    const at = `${path}/followUp`;
    if (rule.trigger.type !== 'action' && !(rule.trigger.type === 'roll' && rule.trigger.phase === 'after'))
      reject(at, 'context', 'A chat follow-up belongs to the chat report of an action or an after-roll rule');
    if (rule.presentation?.noReport) reject(at, 'context', 'A rule without a report has no chat report to carry its follow-up');
    // Rules are validated within their automation, so the source's rules are always known here.
    const target = (context.rules ?? []).find(item => item.id === rule.followUp);
    if (!target) reject(at, 'reference', `Unknown rule "${rule.followUp}"`);
    if (target.id === rule.id) reject(at, 'reference', 'A rule cannot be its own follow-up');
    if (target.trigger.type !== 'action' || (target.trigger.visibility ?? 'sheet') === 'sheet')
      reject(at, 'reference', `Rule "${rule.followUp}" must be an action rule offered in the chat (visibility "chat" or "both")`);
  }

  /**
   * Chat claims: a rule that posts a chat report (an action or an after-roll rule, with a report) invites claim rules
   * of the same source, which other characters claim from that report.
   */
  private invite(rule: Rule, path: string, context: Context): void {
    const at = `${path}/invite`;
    if (rule.trigger.type !== 'action' && !(rule.trigger.type === 'roll' && rule.trigger.phase === 'after'))
      reject(at, 'context', 'An invitation belongs to the chat report of an action or an after-roll rule');
    if (rule.presentation?.noReport) reject(at, 'context', 'A rule without a report has no chat report to carry its invitation');
    rule.invite!.rules.forEach((id, i) => {
      const target = (context.rules ?? []).find(item => item.id === id);
      if (!target) reject(`${at}/rules/${i}`, 'reference', `Unknown rule "${id}"`);
      if (target.trigger.type !== 'claim') reject(`${at}/rules/${i}`, 'reference', `Rule "${id}" must be a claim rule`);
    });
  }

  /**
   * The action a claim opens (`trigger.opens`): an action rule, offered on the sheet, of a feature the claim rule's own
   * `applyEffect` grants, so the claimant's sheet can run it once the claim was applied.
   */
  private opens(rule: Rule, opens: { effect: string; feature: number; rule: string }, path: string): void {
    const at = `${path}/trigger/opens`;
    let applied: { features?: { automation?: { rules: Rule[] } }[] } | undefined;
    for (const step of walkSteps(rule.steps))
      if (step.type === 'applyEffect' && applied === undefined && step.effect.key === opens.effect) applied = step.effect;
    if (applied === undefined) reject(`${at}/effect`, 'reference', `The claim applies no effect "${opens.effect}"`);
    const feature = (applied as { features?: { automation?: { rules: Rule[] } }[] }).features?.[opens.feature];
    if (!feature) reject(`${at}/feature`, 'reference', `Effect "${opens.effect}" has no feature ${opens.feature}`);
    const target = feature.automation?.rules.find(item => item.id === opens.rule);
    if (!target || target.trigger.type !== 'action' || target.trigger.visibility === 'chat')
      reject(`${at}/rule`, 'reference', `Rule "${opens.rule}" must be an action rule of the feature that is offered on the sheet`);
  }

  private texts(texts: Automation['texts'], path: string): void {
    if (!texts) return;
    const issues = validateTexts(texts, path);
    if (issues.length) reject(path, 'text', issues[0]);
  }

  private literal(value: string, expected: ValueType | undefined, path: string): ValueType {
    if (typeof expected === 'object' && 'enum' in expected) {
      if (!expected.enum.includes(value)) reject(path, 'enum', `Expected one of ${JSON.stringify(expected.enum)}`);
      return expected;
    }
    if (typeof expected === 'object' && 'catalog' in expected) {
      const ids = this.catalogs?.[expected.catalog];
      if (ids && !ids.includes(value)) reject(path, 'catalog', `Unknown ${expected.catalog} ID "${value}"`);
      return expected;
    }
    return 'string';
  }

  private definition(value: Value, kind: DefinitionKind, path: string, context: Context): ValueType {
    const shape = definitionShapes[kind] as (value: unknown) => boolean;
    if (!shape(value)) throw new CatalogValidationError(shapeDiagnostics(definitionShapes[kind].errors ?? [], path));
    if (kind === 'effect') checkEffect(this, value as unknown as Effect, path, context);
    else this.automation({ rules: [value as unknown as Rule] }, path, false, {}, path);
    return { definition: kind };
  }

  /**
   * Explicit text substitutions (`report.values`, and `requestChatRoll.values` and `startCountdown.values`): scalar values
   * or bounded arrays of scalars, one for every placeholder of `text`.
   */
  substitutions(values: Record<string, Value>, text: string, textPath: string, at: string, context: Context,
    builtin: readonly string[] = []): void {
    for (const [key, value] of Object.entries(values)) {
      const type = this.value(value, pointer(`${at}/values`, key), context);
      const scalar = (item: unknown) => ['number', 'string', 'boolean'].some(name => name === item);
      // A bounded array of scalars is listed as its items joined by ", " (the faces of a roll).
      if (!scalar(type) && !(typeof type === 'object' && 'array' in type && scalar(type.array)))
        reject(pointer(`${at}/values`, key), 'type', 'Report substitutions must be scalar values or arrays of scalar values');
    }
    for (const name of templatePlaceholders(text))
      if (!Object.hasOwn(values, name) && !builtin.includes(name)) reject(textPath, 'text', `Missing report value "{${name}}"`);
  }

  value(value: Value, path: string, context: Context, expected?: ValueType): ValueType {
    const target = typeof expected === 'object' && 'optional' in expected ? expected.optional : expected;
    if (typeof target === 'object' && 'definition' in target) return this.definition(value, target.definition, path, context);
    let actual: ValueType;
    if (typeof value === 'number') actual = 'number';
    else if (typeof value === 'boolean') actual = 'boolean';
    else if (typeof value === 'string') actual = this.literal(value, target, path);
    else if (Array.isArray(value)) {
      const itemType = typeof target === 'object' && 'array' in target ? target.array : undefined;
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
        actual = expressionType(parseExpression(value.expr), context.scope, { stats: context.stats, catalogs: this.catalogs });
      } catch (error) {
        if (!(error instanceof ExpressionError)) throw error;
        reject(`${path}/expr`, 'expression', error.message);
      }
    } else {
      const fields = typeof target === 'object' && 'object' in target ? target.object : {};
      actual = { object: Object.fromEntries(Object.entries(value)
        .map(([key, child]) => [key, this.value(child, pointer(path, key), context, fields[key])])) };
    }
    if (expected && !isAssignable(actual, expected))
      reject(path, 'type', `Expected ${typeName(expected)}, got ${typeName(actual)}`);
    return actual;
  }

  /** A resource reference of a step that writes it (`spend`/`change`). */
  resource(ref: ResourceRef, path: string, context: Context): void {
    if ('expr' in ref) this.value(ref, path, context, 'resource');
    else if ('resource' in ref && !context.declared.resources.has(ref.resource))
      reject(`${path}/resource`, 'reference', `Undeclared source resource "${ref.resource}"; cross-source resources require an explicit binding`);
    else if ('resource' in ref && context.declared.bindings.get(ref.resource)?.access === 'read')
      reject(`${path}/resource`, 'resource', `Pool binding "${ref.resource}" is read-only; bind it with access "write" to spend or change it`);
  }

  dice(dice: Dice, path: string, context: Context): void {
    this.value(dice.count, `${path}/count`, context, 'number');
    this.value(dice.sides, `${path}/sides`, context, 'number');
    if (dice.bonus !== undefined) this.value(dice.bonus, `${path}/bonus`, context, 'number');
  }

  binding(name: string, type: ValueType, path: string, context: Context, root = 'results'): void {
    const values = context.scope[root];
    if (typeof values === 'string' || !('object' in values)) reject(path, 'scope', `Invalid ${root} scope`);
    if (Object.hasOwn(values.object, name)) reject(path, 'duplicate', `Binding "${root}.${name}" already exists`);
    values.object[name] = type;
  }

  arguments(args: Record<string, Value>, parameters: Record<string, ValueType>, path: string, context: Context): void {
    for (const [key, type] of Object.entries(parameters))
      if (!Object.hasOwn(args, key) && !isOptional(type)) reject(pointer(path, key), 'argument', `Missing argument "${key}"`);
    for (const [key, value] of Object.entries(args)) {
      if (!Object.hasOwn(parameters, key)) reject(pointer(path, key), 'argument', `Unknown argument "${key}"`);
      this.value(value, pointer(path, key), context, parameters[key]);
    }
  }

  /** Validates min/max selection bounds; an expression-valued maximum must declare the largest value it can take. */
  bounds(step: { min: Value; max: Value; maxLimit?: number }, path: string, context: Context,
    limit: number | undefined, message: string): number {
    this.value(step.min as Value, `${path}/min`, context, 'number');
    this.value(step.max as Value, `${path}/max`, context, 'number');
    let bound: number;
    if (typeof step.max === 'number') {
      if (step.maxLimit !== undefined) reject(`${path}/maxLimit`, 'bounds', 'maxLimit only applies to an expression-valued maximum');
      bound = step.max;
    } else {
      if (step.maxLimit === undefined) reject(`${path}/maxLimit`, 'bounds', 'An expression-valued maximum requires maxLimit');
      bound = step.maxLimit;
    }
    if (typeof step.min === 'number' && step.min > bound) reject(`${path}/max`, 'bounds', message);
    if (limit !== undefined && bound > limit) reject(`${path}/${typeof step.max === 'number' ? 'max' : 'maxLimit'}`, 'bounds', message);
    return bound;
  }

  private allowed(step: Step, trigger: Trigger | undefined, path: string, inventory?: boolean): void {
    if (step.type === 'consumeItem' && inventory === false)
      reject(path, 'context', 'consumeItem requires an inventory or weapon source, not a feature or effect');
    if (!trigger) return;
    if (trigger.type === 'claim') {
      // The claimant runs the rule, so it may change only the claimant's own tracks and effects.
      if (!CLAIM_STEPS.has(step.type)) reject(path, 'context', `${step.type} cannot run in a claim rule`);
      if ((step.type === 'spend' || step.type === 'change') && !(typeof step.resource === 'object' && 'track' in step.resource))
        reject(`${path}/resource`, 'context', 'A claim rule changes only the claimant\'s core tracks');
      // A `change` of a core track may name the inviting character (`event.claim.source`) as its target.
      if (step.type === 'change' && step.target !== undefined && !isClaimSourceTarget(step)) {
        if (!isClaimSourceExpression(step.target)) reject(`${path}/target`, 'context', 'A claim rule changes only the claimant or the inviting character');
        reject(`${path}/resource`, 'context', 'A claim rule marks hp, stress or armor and gains hope of the inviting character only');
      }
      if ((step.type === 'applyEffect' || step.type === 'removeEffect') && step.target !== undefined)
        reject(`${path}/target`, 'context', 'A claim rule changes only the claimant');
    }
    const passive = trigger.type === 'passive';
    // A rest choice and a downtime action declare how they change the rest with `restConfig` too.
    // A death-move action (`move`) is a step of an action rule.
    if (PASSIVE_ONLY.has(step.type) && !passive && !(step.type === 'restConfig' && restRule(trigger))
        && !(step.type === 'deathMove' && step.move !== undefined))
      reject(path, 'context', `${step.type} requires a passive rule`);
    if (step.type === 'grant' && (step.lifetime === 'source') !== passive)
      reject(`${path}/lifetime`, 'context', 'Source-lifetime grants require a passive rule; permanent grants require an event or action');
    if (passive && !PASSIVE_STEPS.has(step.type))
      reject(path, 'context', `${step.type} cannot run in a passive rule`);
    if (step.type === 'rollModifier' && trigger.type !== 'roll')
      reject(path, 'context', 'rollModifier requires a roll trigger');
    if (step.type === 'rollOutcome' && (trigger.type !== 'roll' || trigger.phase !== 'after'))
      reject(path, 'context', 'rollOutcome requires an after-roll trigger');
    if (step.type === 'repostRoll' && (trigger.type !== 'roll' || trigger.phase !== 'after'))
      reject(path, 'context', 'repostRoll requires an after-roll trigger');
    if (step.type === 'summonEntities' && trigger.type !== 'action') reject(path, 'context', SUMMON_CONTEXT);
    if (step.type === 'borrowCard' && trigger.type !== 'action') reject(path, 'context', BORROW_CONTEXT);
    if (step.type === 'replaceAncestry' && trigger.type !== 'action') reject(path, 'context', REPLACE_ANCESTRY_CONTEXT);
    if (step.type === 'gainItem' && trigger.type !== 'action') reject(path, 'context', GAIN_ITEM_CONTEXT);
    if (step.type === 'refreshUses' && trigger.type !== 'action' && !restRule(trigger)) reject(path, 'context', REFRESH_USES_CONTEXT);
    if (step.type === 'restoreUse' && trigger.type !== 'action' && !(trigger.type === 'roll' && trigger.phase === 'after'))
      reject(path, 'context', RESTORE_USE_CONTEXT);
    if (step.type === 'rerollRestDie' && (trigger.type !== 'event' || trigger.event !== 'rest.reported'))
      reject(path, 'context', REROLL_REST_DIE_CONTEXT);
    if (step.type === 'helpAlly' && trigger.type !== 'action') reject(path, 'context', HELP_ALLY_CONTEXT);
    if (step.type === 'transform' && trigger.type !== 'action') reject(path, 'context', TRANSFORM_CONTEXT);
    if (step.type === 'rollDifficulty' && (trigger.type !== 'roll' || trigger.phase !== 'before'))
      reject(path, 'context', 'rollDifficulty requires a before-roll trigger');
    if (step.type === 'rollTrait' && (trigger.type !== 'roll' || trigger.phase !== 'before'))
      reject(path, 'context', 'rollTrait requires a before-roll trigger');
    if (step.type === 'dualityDice') {
      if (trigger.type !== 'roll') reject(path, 'context', 'dualityDice requires a roll trigger');
      if (BEFORE_ROLL_DICE.has(step.operation) && trigger.phase !== 'before')
        reject(`${path}/operation`, 'context', `${step.operation} requires a before-roll trigger`);
      if (AFTER_ROLL_DICE.has(step.operation) && trigger.phase !== 'after')
        reject(`${path}/operation`, 'context', `${step.operation} requires an after-roll trigger`);
    }
    if ((step.type === 'adjustDamage' || step.type === 'damageGate' || step.type === 'damageDice' || step.type === 'companionIntercept')
        && (trigger.type !== 'event' || trigger.event !== 'damage.before'))
      reject(path, 'context', `${step.type} requires the damage.before event`);
  }

  templateContext(id: string, trigger: Trigger | undefined, path: string, inventory?: boolean): void {
    const key = `${id}:${trigger?.type ?? 'template'}:${trigger?.type === 'roll' ? trigger.phase : ''}:${trigger?.type === 'event' ? trigger.event : ''}:${inventory}`;
    if (this.templateContexts.has(key)) return;
    this.templateContexts.add(key);
    const visit = (steps: Step[]) => {
      for (const step of walkSteps(steps)) {
        this.allowed(step, trigger, path, inventory);
        if (trigger?.type === 'roll' && trigger.phase === 'after' && (step.type === 'rollOutcome' || step.type === 'rollModifier'
            || step.type === 'dualityDice' && step.operation !== 'repeat'))
          reject(path, 'context', `${step.type} changes the roll in chat, which the host applies only from a rule's own steps, not from a template`);
        if (trigger?.type === 'roll' && trigger.phase === 'after' && step.type === 'repostRoll')
          reject(path, 'context', 'repostRoll posts the roll in chat again, which the host does only from a rule\'s own steps, not from a template');
        if (trigger?.type === 'roll' && trigger.phase === 'after' && step.type === 'editDice' && /\bparams\b/.test(step.roll.expr))
          reject(path, 'context', 'editDice of a roll passed into a template can change the roll in chat, which the host applies only from a rule\'s own steps');
        if (step.type === 'call') this.templateContext(step.template, trigger, path, inventory);
      }
    };
    const template = this.templates.get(id);
    if (template) visit(template.value.steps);
  }

  /** Checks each step where it stands, through its validator in `STEP_VALIDATORS`, then its `as` binding and required texts. */
  steps(steps: Step[], path: string, context: Context, topLevel = false): void {
    steps.forEach((step, i) => {
      const at = pointer(path, i);
      this.allowed(step, context.trigger, at, context.inventory);
      const check = Object.hasOwn(STEP_VALIDATORS, step.type) ? STEP_VALIDATORS[step.type] as StepValidator : undefined;
      const output = check?.(this, step, at, context, { topLevel, siblings: steps, index: i }) ?? undefined;
      if ('as' in step && step.as) {
        if (!output) reject(`${at}/as`, 'output', 'This operation does not return a value');
        this.binding(step.as, output, `${at}/as`, context);
      }
      // The step's player-visible texts are explicit (checked last, so its other problems are named first).
      const missing = missingStepTexts(step)[0];
      if (missing) reject(`${at}/${missing.replace('.', '/')}`, 'texts', missingStepTextMessage(missing));
    });
  }

}
