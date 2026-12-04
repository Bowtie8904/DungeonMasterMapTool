// @deprecated Production data: only for production-data-validity.test.ts. Tests use test-support/test-catalogs.ts (see docs/DEVELOPMENT.md, "Test data").
// Test helper: the maintained catalogs (dmmap-daggerheart/<category>/<entry>.json, one file per entry) and the rules and
// steps inside them, for the descriptor, context and summary tests.
import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { CATEGORIES, type Category } from '../automation/schema';
import { isObject } from '../core/util/json';

export const CATALOG_ROOT = fileURLToPath(new URL('../../../dmmap-daggerheart/', import.meta.url));

export interface CatalogFile { category: Category; stem: string; entry: Record<string, unknown> }

let cache: CatalogFile[] | undefined;

/** Every maintained entry file, in category and file order. */
export function catalogFiles(): CatalogFile[] {
  if (cache) return cache;
  cache = [];
  for (const category of CATEGORIES) {
    const folder = `${CATALOG_ROOT}${category}/`;
    for (const name of readdirSync(folder).filter(item => item.endsWith('.json') && item !== '_category.json').sort())
      cache.push({ category, stem: name.slice(0, -5), entry: JSON.parse(readFileSync(folder + name, 'utf8')) as Record<string, unknown> });
  }
  return cache;
}

type Json = Record<string, unknown>;

export interface FoundRule {
  file: CatalogFile;
  /** The automation holding the rule. */
  automation: Json;
  rule: Json;
  /** Inside an effect, feature, attachment or companion option of the entry (not the entry's or its features' own automation). */
  nested: boolean;
}

/** Every rule of an entry: its own automation, its features' and spells', and the automations nested in steps. */
export function rulesOf(file: CatalogFile): FoundRule[] {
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
