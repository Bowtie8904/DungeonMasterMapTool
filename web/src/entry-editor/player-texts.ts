// Task CE1: the required player-visible texts of a behaviour (TX2b) and of its steps (TX3b), shown filled in and prefilled for a
// new behaviour (docs/CATALOG_EDITOR.md, principle 7). Which texts are required and what they are prefilled with are not decided
// here: `requiredRuleTexts`/`requiredStepTexts` (validate.ts) say which, and the generators' own fill helpers
// (`fillRuleTexts`/`fillStepTexts`, automation-v2/required-texts.ts) write the values, so the editor prefills exactly what the
// converter and the data migration write.

import { isObject, pointer } from '../automation-v2/diagnostics';
import { fillRuleTexts, fillStepTexts, type TextNames } from '../automation-v2/required-texts';
import type { Rule, Step, Trigger } from '../automation-v2/schema';
import { requiredRuleTexts, requiredStepTexts, stepTextValue } from '../automation-v2/validate';
import { randomId } from '../random-id';
import { SHAPES, STEPS, TRIGGERS } from './descriptors';

export interface RequiredTextField {
  /** JSON Pointer of the text inside the rule: `/label`, `/texts/button`, `/steps/2/then/0/unavailable`. */
  pointer: string;
  /** The field's key: `label`, a `texts` field, or the step field. */
  field: string;
  /** The step type for a step text. */
  step?: string;
  /** Plain name and help of the field (descriptors). */
  name: string;
  help: string;
  /** The text: the rule's own, or the prefilled one when it was missing (empty when nothing can be prefilled). */
  value: string;
  /** The value is a prefill (the rule did not set it). */
  prefilled: boolean;
}

const text = (value: unknown) => typeof value === 'string' && value.trim() ? value : undefined;

/** Visits every step of `value` the way `fillStepTexts` does (all nested values but nested automations), with its pointer. */
function visitSteps(value: unknown, at: string, visit: (step: Step, at: string) => void): void {
  if (Array.isArray(value)) value.forEach((item, i) => visitSteps(item, pointer(at, i), visit));
  else if (isObject(value)) {
    if (typeof value.type === 'string') visit(value as unknown as Step, at);
    for (const [key, child] of Object.entries(value)) if (key !== 'automation') visitSteps(child, pointer(at, key), visit);
  }
}

function stepFields(original: unknown, filled: unknown, at: string): RequiredTextField[] {
  const fields: RequiredTextField[] = [];
  const before = new Map<string, Step>();
  visitSteps(original, at, (step, path) => before.set(path, step));
  visitSteps(filled, at, (step, path) => {
    for (const key of requiredStepTexts(step)) {
      // Task TX3c: a `texts.<field>` text lives in the step's `texts` object (death moves, the companion).
      const [head, nested] = key.split('.');
      const outer = STEPS[step.type]?.fields[head];
      const descriptor = nested === undefined ? outer : outer?.fields?.[nested];
      const previous = before.get(path);
      const own = text(previous ? stepTextValue(previous, key) : undefined);
      fields.push({ pointer: nested === undefined ? pointer(path, key) : pointer(pointer(path, head), nested), field: key, step: step.type,
        name: descriptor?.name ?? key, help: descriptor?.help ?? '', value: own ?? text(stepTextValue(step, key)) ?? '', prefilled: own === undefined });
    }
  });
  return fields;
}

/**
 * The required texts of a behaviour and of its steps (nested ones too), each with its value: the rule's own, or for a missing one
 * the prefill the generators write (named by `names`: the entry, or the behaviour, for a new one). Does not change `rule`.
 */
export function requiredTextFields(rule: Rule, names: TextNames): RequiredTextField[] {
  const filled = prefillRequiredTexts(rule, names);
  const fields: RequiredTextField[] = requiredRuleTexts(filled).map(key => {
    const own = text(key === 'label' ? rule.label : rule.texts?.[key]);
    const descriptor = key === 'label' ? SHAPES.rule.fields.label : SHAPES.texts.fields[key];
    return { pointer: key === 'label' ? '/label' : `/texts/${key}`, field: key, name: descriptor.name, help: descriptor.help,
      value: own ?? text(key === 'label' ? filled.label : filled.texts?.[key]) ?? '', prefilled: own === undefined };
  });
  return [...fields, ...stepFields(rule.steps, filled.steps, '/steps')];
}

/** The required texts of one step (a new step from the picker), prefilled when missing. Pointers are relative to the step. */
export function requiredStepTextFields(step: Step, names: TextNames): RequiredTextField[] {
  const filled = structuredClone(step);
  fillStepTexts(filled, names);
  return stepFields(step, filled, '');
}

/** A copy of `rule` with every missing required text (its own and its steps') prefilled. */
export function prefillRequiredTexts(rule: Rule, names: TextNames): Rule {
  const filled = structuredClone(rule);
  fillRuleTexts(filled, names);
  fillStepTexts(filled.steps, names);
  return filled;
}

/** A copy of `step` with its missing required texts prefilled. */
export function prefillStepTexts(step: Step, names: TextNames): Step {
  const filled = structuredClone(step);
  fillStepTexts(filled, names);
  return filled;
}

/** A new behaviour of the trigger kind (the trigger's defaults, a fresh id, no steps) with its required texts prefilled. */
export function newRule(type: Trigger['type'], names: TextNames, steps: Step[] = []): Rule {
  const trigger = { type, ...structuredClone(TRIGGERS[type].defaults) } as Trigger;
  return prefillRequiredTexts({ id: randomId(), trigger, steps }, names);
}

/** A new step of `type` (its descriptor's defaults) with its required texts prefilled. */
export function newStep(type: string, names: TextNames): Step {
  const descriptor = STEPS[type];
  if (!descriptor) throw new Error(`No descriptor for step type "${type}"`);
  return prefillStepTexts({ type, ...structuredClone(descriptor.defaults) } as unknown as Step, names);
}
