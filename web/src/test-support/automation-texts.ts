// Test helper: every rule carries its required player-visible texts (`requiredRuleTexts`). Fixtures that build rules without them
// get the texts `fillAutomationTexts` writes, named as the sheet shows the source (its row name and, for a class or heritage
// feature row, its origin).

import { fillAutomationTexts } from '../automation-v2/required-texts';
import type { Automation } from '../automation-v2/schema';

/** The automation (changed in place) with its missing required texts filled for a source named `source`. */
export function withTexts<T>(automation: T, source: string, origin?: string): T {
  fillAutomationTexts(automation as unknown as Automation, { source, ...origin && { origin } });
  return automation;
}
