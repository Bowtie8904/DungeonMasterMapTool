// Converting v1 automation that cannot run live as v2 yet, by what it uses. Shared by the maintained-catalog rewrite
// (rewrite-catalogs.ts, task R3) and the browser's on-load conversion of stored copies (daggerheart/stored-copies.ts, task Q1),
// so a stored copy is never converted where the same catalog entry would be held back. Browser-safe (no Node imports).

import { isObject } from './diagnostics';

/**
 * Converting entries that cannot run live as v2 yet, by what their v1 automation uses, each with its named reason. A rule
 * is removed by the task that makes the live path read the v2 form; the next run then rewrites the entries it held.
 */
export const HOLD_BACK_RULES: ReadonlyArray<{ reason: string; holds: (v1Entry: unknown) => boolean }> = [
  {
    // rest.ts `downtimeActions` lists only v1 actions with `timing: "downtime"`/`"rest"`; the v2 sheet hides rules with
    // that timing ("Choose this move in the rest dialog"), so a rewritten entry would lose its rest-dialog move.
    reason: 'rest/downtime action: the rest dialog lists only v1 downtime actions (task L2 adds v2 rest/downtime actions to the rest dialog)',
    holds: entry => someObject(entry, value => typeof value.timing === 'string' && value.timing !== 'action'),
  },
];

function someObject(value: unknown, test: (value: Record<string, unknown>) => boolean): boolean {
  if (Array.isArray(value)) return value.some(item => someObject(item, test));
  if (!isObject(value)) return false;
  return test(value) || Object.values(value).some(item => someObject(item, test));
}

/** The first `HOLD_BACK_RULES` reason that holds a converting v1 entry (or sheet row) on v1, if any. */
export function holdBackRuleReason(v1Entry: unknown): string | undefined {
  return HOLD_BACK_RULES.find(rule => rule.holds(v1Entry))?.reason;
}
