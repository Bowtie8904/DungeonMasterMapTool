// Task I6: the served ancestry catalog as automation v2 reads it (`ancestries()`, `ancestryFeatures(name)` and the core-owned
// `replaceAncestry` step). Contract: "I6: ancestry choice" in docs/AUTOMATION_V2_SCHEMA.md.

import type { Rule } from '../automation-v2/schema';
import { fetchCompendiumCategory, type CompendiumEntry } from './compendium';

/** The fields of an ancestry entry the collections read. */
export interface AncestryCatalogEntry { name: string; features?: readonly { name: string }[] }

let loaded: CompendiumEntry[] | undefined;

/** Loads (or reloads) the served ancestry catalog for the runs that read it. */
export async function loadAncestryCatalog(): Promise<CompendiumEntry[]> {
  loaded = (await fetchCompendiumCategory('ancestries')).entries;
  return loaded;
}

/** The ancestry catalog loaded last, or undefined before the first load. */
export const loadedAncestryCatalog = (): CompendiumEntry[] | undefined => loaded;

/** Whether a rule reads the ancestry catalog: a `replaceAncestry` step or an `ancestries()`/`ancestryFeatures()` expression. */
export function readsAncestryCatalog(rule: Rule): boolean {
  const text = JSON.stringify(rule);
  return text.includes('"type":"replaceAncestry"') || /\bancestr(?:ies|yFeatures)\s*\(/.test(text);
}

/**
 * The names of the features of `ancestry` a character may keep, as v1's `ancestryFeatureChoices` (rules.ts) lists them: every
 * feature of a single ancestry, and for a mixed "A / B" the first feature of A and the second of B. Empty when not served.
 */
export function ancestryFeatureNames(entries: readonly AncestryCatalogEntry[], ancestry: string): string[] {
  const names = ancestry.split(' / ');
  return names.flatMap((name, i) => {
    const entry = entries.find(e => e.name === name);
    return (entry?.features ?? []).flatMap((f, j) => names.length > 1 && i !== j ? [] : [f.name]);
  });
}
