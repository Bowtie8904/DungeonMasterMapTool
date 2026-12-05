// Test support: the rules and steps inside catalog entries (the test catalogs' entries, or entries a test builds), for the
// descriptor, context, summary and editor tests that walk every rule or step of a set of entries.
import { isObject } from '../core/util/json';
import type { Category } from '../automation/schema';

type Json = Record<string, unknown>;

/** One entry file: its category, file stem and entry (the shape of `testCatalogFiles()`). */
export interface EntryFile { category: Category; stem: string; entry: Record<string, unknown> }

export interface FoundRule {
  file: EntryFile;
  /** The automation holding the rule. */
  automation: Json;
  rule: Json;
  /** Inside an effect, feature, attachment or companion option of the entry (not the entry's or its features' own automation). */
  nested: boolean;
}

/** Every rule of an entry: its own automation, its features' and spells', and the automations nested in steps. */
export function rulesOf(file: EntryFile): FoundRule[] {
  const found: FoundRule[] = [];
  const visit = (value: unknown, nested: boolean): void => {
    if (Array.isArray(value)) return value.forEach(item => visit(item, nested));
    if (!isObject(value)) return;
    for (const [key, child] of Object.entries(value)) {
      if (key === 'automation' && isObject(child) && Array.isArray(child.rules)) {
        for (const rule of child.rules) if (isObject(rule)) {
          found.push({ file, automation: child, rule, nested });
          visit(rule.steps, true);
        }
      } else if (key === 'features' || key === 'spells') visit(child, nested);
      else visit(child, nested || key !== 'entries');
    }
  };
  visit({ entries: [file.entry] }, false);
  return found;
}

/** Every step in `steps`, nested ones too (branches, loops, table rows, granted weapon bonuses), with whether it is top level. */
export function stepsIn(steps: unknown, visit: (step: Json, topLevel: boolean, index: number) => void, topLevel = true): void {
  if (!Array.isArray(steps)) return;
  steps.forEach((step, index) => {
    if (!isObject(step) || typeof step.type !== 'string') return;
    visit(step, topLevel, index);
    for (const key of ['then', 'else', 'steps'] as const) stepsIn(step[key], visit, false);
    if (Array.isArray(step.outcomes)) step.outcomes.forEach(outcome => isObject(outcome) && stepsIn(outcome.steps, visit, false));
  });
}
