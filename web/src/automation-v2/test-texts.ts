// Test helpers (task TX2b): every rule carries its required player-visible texts (`requiredRuleTexts`). Fixtures that build rules
// without them get the texts the app showed before they were required (`fillAutomationTexts`, as the converter writes them), named
// as the sheet shows the source (its row name and, for a class or heritage feature row, its origin), so the fixtures' expected
// output stays what it was.

import { compactAutomation, convertV1Automation } from './convert-v1';
import { fillAutomationTexts, type TextNames } from './required-texts';
import type { Automation, Category } from './schema';
import { validateCatalog } from './validate';

/** The automation (changed in place) with its missing required texts filled for a source named `source`. */
export function withTexts<T>(automation: T, source: string, origin?: string): T {
  fillAutomationTexts(automation as unknown as Automation, { source, ...origin && { origin } });
  return automation;
}

/**
 * A v1 automation converted as a catalog entry's (`convertV1Catalog`: compact and validated), its texts named as the sheet row that
 * holds it shows it (`names`), not as the test's dummy catalog entry.
 */
export function convertedFor<T = Automation>(v1: unknown, category: Category, names: TextNames): T {
  const automation = compactAutomation(convertV1Automation(structuredClone(v1), category, '/entries/0/automation', new Map(),
    names.source, names.source, names));
  validateCatalog({ format: 'dmmap-daggerheart', version: 2, category, entries: [{ id: 'host', name: names.source, automation }] });
  return automation as unknown as T;
}
