// A source's declarations (resources, pool bindings, counters, state, entity kinds and mode groups), read from its rules before
// any rule is checked, with the checks of the declarations and host-read markers that must stand directly in a rule.

import { reject } from '../diagnostics';
import type { Automation, Rule, Step } from '../schema';
import { walkSteps } from '../step-tree';
import type { Checker } from './checker';
import { COMPANION_CONTEXT, COUNTER_MAX_CONTEXT, CREATION_CONTEXT, DEATH_MOVE_ACTION_CONTEXT, DEATH_MOVE_CONTEXT, DEATH_MOVE_FIELDS,
  DEATH_MOVE_SHAPE, DECLARATIONS, ENTITY_POOL_CONTEXT, FORM_CONTEXT, HELP_ALLY_CONTEXT, HELP_MARKER_CONTEXT, HOST_MARKERS,
  LIFE_WARD_CONTEXT, TAG_TEAM_CONTEXT, UNARMORED_CONTEXT } from './contexts';
import { declarations, storable, type Declarations } from './scope';

/** What a source may declare once, collected over its rules. */
interface SourceOnce {
  generatedWeapon: boolean;
  /** At most one companion and one companionTraining declaration per source. */
  companionSteps: Set<string>;
  /** Entity pools by resource, checked against the resource declarations once every rule was read. */
  entityPools: { resource: string; path: string }[];
  /** The forms this source declares, as `<group>/<name>`. */
  forms: Set<string>;
  /** A source declares at most one death move. */
  deathMove: boolean;
}

/** The declarations of an automation block; `singleRulePath` is the path of a rule definition validated on its own. */
export function declareSource(v: Checker, automation: Automation, path: string, singleRulePath?: string): Declarations {
  const declared = declarations();
  const ids = new Set<string>();
  const once: SourceOnce = { generatedWeapon: false, companionSteps: new Set(), entityPools: [], forms: new Set(), deathMove: false };
  for (const [i, rule] of automation.rules.entries()) {
    const rulePath = singleRulePath ?? `${path}/rules/${i}`;
    // A generated weapon is source configuration the sheet reads without running the rule.
    for (const [j, step] of rule.steps.entries()) {
      if (step.type !== 'generatedWeapon') continue;
      const at = `${rulePath}/steps/${j}`;
      if (rule.trigger.type !== 'passive' || rule.condition !== undefined)
        reject(at, 'context', 'A generated weapon requires an unconditional passive rule');
      if (once.generatedWeapon) reject(at, 'duplicate', 'A source grants at most one generated weapon');
      once.generatedWeapon = true;
    }
    if (ids.has(rule.id)) reject(`${path}/rules/${i}/id`, 'duplicate', `Duplicate rule "${rule.id}"`);
    // State field edits run as a one-step rule with this ID (surfaces.ts stateFieldEdit).
    if (rule.id === 'state-field') reject(`${path}/rules/${i}/id`, 'reserved', 'The rule ID "state-field" is reserved for state field edits');
    ids.add(rule.id);
    for (const [j, step] of rule.steps.entries()) {
      const at = `${rulePath}/steps/${j}`;
      markerChecks(v, automation, rule, step, at, once);
      if ((DECLARATIONS as readonly string[]).includes(step.type)) declare(declared, rule, step as Extract<Step, { type: typeof DECLARATIONS[number] }>, at);
    }
    for (const step of walkSteps(rule.steps)) {
      if (step.type === 'createEntity') {
        const stats = declared.entities.get(step.kind) ?? new Set<string>();
        Object.keys(step.stats).forEach(stat => stats.add(stat));
        declared.entities.set(step.kind, stats);
      } else if (step.type === 'setMode') declared.modes.add(step.group);
    }
  }
  // An entity pool counts entities in a local resource the source can change: its own resource, or a pool binding with
  // write access.
  for (const pool of once.entityPools) {
    if (!declared.resources.has(pool.resource)) reject(pool.path, 'reference', `Undeclared resource "${pool.resource}"`);
    if (declared.bindings.get(pool.resource)?.access === 'read')
      reject(pool.path, 'reference', `The pool binding "${pool.resource}" is read-only; entities need a resource the source can change`);
  }
  return declared;
}

/** The counter a step names, declared anywhere in the automation's rules. */
function declaredCounter(automation: Automation, id: string): Extract<Step, { type: 'counter' }> | undefined {
  return automation.rules.flatMap(item => item.steps)
    .find((item): item is Extract<Step, { type: 'counter' }> => item.type === 'counter' && item.id === id);
}

/** The checks of the host-read markers and source-level declarations of a rule's top-level step. */
function markerChecks(v: Checker, automation: Automation, rule: Rule, step: Step, at: string, once: SourceOnce): void {
  if ((HOST_MARKERS as readonly string[]).includes(step.type) && rule.condition !== undefined)
    reject(at, 'context', 'Token markers require an unconditional passive rule');
  if (step.type === 'counterMax' && rule.condition !== undefined) reject(at, 'context', COUNTER_MAX_CONTEXT);
  if (step.type === 'companion' || step.type === 'companionTraining' || step.type === 'unarmoredBase'
    || step.type === 'creation' || step.type === 'ignoreWeaponBurden') {
    const message = step.type === 'unarmoredBase' ? UNARMORED_CONTEXT : step.type === 'creation' || step.type === 'ignoreWeaponBurden' ? CREATION_CONTEXT : COMPANION_CONTEXT;
    if (rule.trigger.type !== 'passive' || rule.condition !== undefined) reject(at, 'context', message);
    if (once.companionSteps.has(step.type)) reject(at, 'duplicate', `A source declares at most one ${step.type} step`);
    once.companionSteps.add(step.type);
  }
  if ((step.type === 'helpExperiences' || step.type === 'helpEvasion') && rule.condition !== undefined)
    reject(at, 'context', HELP_MARKER_CONTEXT);
  if ((step.type === 'tagTeamBonus' || step.type === 'tagTeamWay') && rule.condition !== undefined)
    reject(at, 'context', TAG_TEAM_CONTEXT);
  if (step.type === 'helpAlly' && (rule.trigger.type !== 'action' || rule.steps.filter(item => item.type === 'helpAlly').length > 1))
    reject(at, 'context', HELP_ALLY_CONTEXT);
  if (step.type === 'helpEvasion' || step.type === 'tagTeamWay') {
    // The host spends a use of this counter when it gives the Evasion or starts the Tag Team Roll, so its maximum must be a
    // number it can read.
    const counter = declaredCounter(automation, step.counter);
    if (!counter) reject(`${at}/counter`, 'reference', `Undeclared counter "${step.counter}"`);
    if (typeof counter.max !== 'number') reject(`${at}/counter`, 'value', `The counter of ${step.type} needs a literal maximum`);
  }
  if (step.type === 'deathMove') deathMoveChecks(v, automation, rule, step, at, once);
  if (step.type === 'entityPool') {
    if (rule.trigger.type !== 'passive' || rule.condition !== undefined) reject(at, 'context', ENTITY_POOL_CONTEXT);
    if (once.entityPools.some(pool => pool.resource === step.resource))
      reject(`${at}/resource`, 'duplicate', `Resource "${step.resource}" already counts entities of this source`);
    once.entityPools.push({ resource: step.resource, path: `${at}/resource` });
  }
  if (step.type === 'form' || step.type === 'formWaiver') {
    if (rule.trigger.type !== 'passive' || rule.condition !== undefined) reject(at, 'context', FORM_CONTEXT);
    // A form is found by its name within its family, so a source declares each name once.
    if (step.type === 'form') {
      const key = `${step.group}/${step.name}`;
      if (once.forms.has(key)) reject(`${at}/name`, 'duplicate', `Form "${step.name}" of "${step.group}" is already declared by this source`);
      once.forms.add(key);
    }
  }
}

/** A death-move action opens the core dialog; a declaration is read by the code-owned death resolution. */
function deathMoveChecks(v: Checker, automation: Automation, rule: Rule, step: Extract<Step, { type: 'deathMove' }>, at: string,
  once: SourceOnce): void {
  if (step.move !== undefined) {
    if (step.kind !== undefined || step.moves !== undefined || step.bonus !== undefined || step.counter !== undefined
      || step.texts !== undefined)
      reject(at, 'value', DEATH_MOVE_FIELDS);
    if (rule.trigger.type !== 'action' || (rule.trigger.timing ?? 'action') !== 'action')
      reject(at, 'context', DEATH_MOVE_ACTION_CONTEXT);
    return;
  }
  if (step.kind === undefined) reject(at, 'value', DEATH_MOVE_SHAPE);
  if (rule.trigger.type !== 'passive' || rule.condition !== undefined) reject(at, 'context', DEATH_MOVE_CONTEXT);
  if ((step.kind === 'lifeWard') !== (v.effectDepth > 0)) reject(at, 'context', LIFE_WARD_CONTEXT);
  if (once.deathMove) reject(at, 'duplicate', 'A source declares at most one death move');
  once.deathMove = true;
  if (step.counter !== undefined) {
    if (step.kind === 'hopeBonus' || step.kind === 'undying' || step.kind === 'lifeWard')
      reject(`${at}/counter`, 'value', `A ${step.kind} death move spends no use; remove counter`);
    const counter = declaredCounter(automation, step.counter);
    if (!counter) reject(`${at}/counter`, 'reference', `Undeclared counter "${step.counter}"`);
    if (typeof counter.max !== 'number') reject(`${at}/counter`, 'value', 'The counter of a death move needs a literal maximum');
  }
}

/** Records a resource, pool binding, counter or state declaration; each ID and pool once. */
function declare(declared: Declarations, rule: Rule, declaration: Extract<Step, { type: typeof DECLARATIONS[number] }>, at: string): void {
  if (rule.trigger.type !== 'passive' || rule.condition !== undefined)
    reject(at, 'declaration', 'Resources, counters and state require an unconditional passive rule');
  const local = declaration.type === 'resource' || declaration.type === 'bindPool';
  const duplicate = local ? declared.resources.has(declaration.id)
    : declaration.type === 'counter' ? declared.counters.has(declaration.id) : declared.states.has(declaration.id);
  if (duplicate) reject(`${at}/id`, 'duplicate', `Duplicate ${local ? 'resource' : declaration.type} "${declaration.id}"`);
  if (declaration.type === 'resource' && declaration.pool !== undefined) {
    if (declared.pools.has(declaration.pool)) reject(`${at}/pool`, 'duplicate', `Duplicate pool "${declaration.pool}"`);
    if ([...declared.bindings.values()].some(binding => binding.pool === declaration.pool))
      reject(`${at}/pool`, 'reference', `This source shares pool "${declaration.pool}"; it cannot also bind it`);
    declared.pools.add(declaration.pool);
  }
  if (declaration.type === 'bindPool') {
    if (declared.pools.has(declaration.pool))
      reject(`${at}/pool`, 'reference', `This source shares pool "${declaration.pool}"; it cannot also bind it`);
    if ([...declared.bindings.values()].some(binding => binding.pool === declaration.pool))
      reject(`${at}/pool`, 'duplicate', `Pool "${declaration.pool}" is already bound`);
    declared.bindings.set(declaration.id, { pool: declaration.pool, access: declaration.access });
  }
  if (local) declared.resources.add(declaration.id);
  else if (declaration.type === 'counter') declared.counters.add(declaration.id);
  else declared.states.set(declaration.id, declaration.optional ? { optional: storable(declaration.valueType) } : storable(declaration.valueType));
}

/**
 * The automation's presentation: the counter the card's Spellcast roll spends is declared by the source, and an editable state
 * field names a declared number state (optional or not), once, or an enum state (a choice field); `once` (an optional state
 * only) makes the field read-only once it holds a value. A sheet button menu has a unique id and holds at least one rule, and a
 * rule's `presentation.menu` names one of them.
 */
export function presentationChecks(automation: Automation, path: string, declared: Declarations, singleRulePath?: string): void {
  const fields = new Set<string>();
  const spellcastCounter: unknown = automation.presentation?.spellcastCounter;
  if (typeof spellcastCounter === 'string' && !declared.counters.has(spellcastCounter))
    reject(`${path}/presentation/spellcastCounter`, 'reference', `Undeclared counter "${spellcastCounter}"`);
  automation.presentation?.stateFields?.forEach((field, i) => {
    const at = `${path}/presentation/stateFields/${i}/state`;
    const type = declared.states.get(field.state);
    if (!type) reject(at, 'reference', `Undeclared state "${field.state}"`);
    const optional = typeof type === 'object' && 'optional' in type;
    const inner = optional ? type.optional : type;
    if (inner !== 'number' && !(typeof inner === 'object' && 'enum' in inner))
      reject(at, 'state', `State field "${field.state}" must be a number or enum state`);
    if (field.once && !optional)
      reject(`${path}/presentation/stateFields/${i}/once`, 'state', `State field "${field.state}" can only be set once when its state is optional`);
    if (fields.has(field.state)) reject(at, 'duplicate', `Duplicate state field "${field.state}"`);
    fields.add(field.state);
  });
  // A sheet button menu has a unique id and at least one rule in it; a rule's menu is one of them.
  const menus = new Set<string>();
  automation.presentation?.actionMenus?.forEach((menu, i) => {
    if (menus.has(menu.id)) reject(`${path}/presentation/actionMenus/${i}/id`, 'duplicate', `Duplicate action menu "${menu.id}"`);
    menus.add(menu.id);
  });
  const used = new Set<string>();
  automation.rules.forEach((rule, i) => {
    const menu: unknown = rule.presentation?.menu;
    if (typeof menu !== 'string') return;
    if (!menus.has(menu)) reject(`${singleRulePath ?? `${path}/rules/${i}`}/presentation/menu`, 'reference', `Undeclared action menu "${menu}"`);
    used.add(menu);
  });
  automation.presentation?.actionMenus?.forEach((menu, i) => {
    if (!used.has(menu.id)) reject(`${path}/presentation/actionMenus/${i}`, 'reference', `Action menu "${menu.id}" has no rule in it`);
  });
}
