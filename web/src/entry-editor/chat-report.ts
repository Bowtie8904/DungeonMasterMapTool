// Whether and how a behaviour posts a chat report ("ACTION USED" card), for the behaviour card's "Chat report" section and the
// "In plain words" summary. The rules mirror the game: `requiredRuleTexts` says which kinds report (they need a report title),
// `presentation.noReport` / `presentation.explicitReport` (action and after-roll rules only) switch it off or narrow its lines, and
// the host shows the rolls of the run on the report (`AutomationBatchEndpoint.batchMessages`).

import { isObject } from '../core/util/json';
import type { Rule } from '../automation/schema';
import { requiredRuleTexts } from '../automation/validate';
import { walkSteps } from '../automation/step-tree';

/**
 * How a behaviour reports: `none` (its kind posts no report of its own: always-on bonuses, roll options, rest choices, most
 * events), `always` (claims, watches, rest-report buttons: the report cannot be switched off), or for actions and after-roll
 * buttons `auto` (lists what it did), `explicit` (only the cost and its "Tell the table" lines) or `off` (no report).
 */
export type ReportMode = 'none' | 'always' | 'auto' | 'explicit' | 'off';

/** The modes the GM picks between for a behaviour whose report can be switched off. */
export const REPORT_CHOICES = ['auto', 'explicit', 'off'] as const;
export type ReportChoice = typeof REPORT_CHOICES[number];

/** Step types whose dice the host shows on the report (the roll strip); a requested roll also posts its own roll card. */
const REPORTED_DICE: ReadonlySet<string> = new Set(['roll', 'chatRoll', 'damageRoll', 'table', 'editDice', 'requestRoll']);

/** Whether the report of a behaviour of this trigger can be switched off or narrowed (action and after-roll rules). */
export function reportChoosable(rule: unknown): boolean {
  if (!isObject(rule) || !isObject(rule.trigger)) return false;
  return rule.trigger.type === 'action' || rule.trigger.type === 'roll' && rule.trigger.phase === 'after';
}

/** How the behaviour reports (`ReportMode`). Reads any JSON and never throws. */
export function reportMode(rule: unknown): ReportMode {
  if (!isObject(rule) || !isObject(rule.trigger) || !Array.isArray(rule.steps)) return 'none';
  const presentation = isObject(rule.presentation) ? rule.presentation : {};
  let reports: boolean;
  try {
    // Asked as if the report were on: an action with `noReport` still is a kind that reports.
    const { noReport: _off, ...rest } = presentation;
    void _off;
    const asked: Record<string, unknown> = { ...rule };
    // An empty presentation is no presentation (a roll reward bonus is recognised by having none).
    if (Object.keys(rest).length) asked.presentation = rest; else delete asked.presentation;
    reports = requiredRuleTexts(asked as unknown as Rule).includes('reportTitle');
  } catch {
    reports = false;
  }
  if (!reports) return 'none';
  if (!reportChoosable(rule)) return 'always';
  if (presentation.noReport === true) return 'off';
  if (presentation.explicitReport === true) return 'explicit';
  return 'auto';
}

/** Whether the behaviour posts a report when used (it may still post none when an `explicit` run has nothing to say). */
export function reports(mode: ReportMode): boolean {
  return mode === 'always' || mode === 'auto' || mode === 'explicit';
}

/** The `presentation` of a rule set to `choice` (other display settings kept; undefined when nothing is left). */
export function presentationFor(presentation: unknown, choice: ReportChoice): Record<string, unknown> | undefined {
  const { noReport: _off, explicitReport: _explicit, ...rest } = isObject(presentation) ? presentation : {};
  void _off; void _explicit;
  const next = { ...rest, ...choice === 'off' && { noReport: true }, ...choice === 'explicit' && { explicitReport: true } };
  return Object.keys(next).length ? next : undefined;
}

/** What of the behaviour's dice the report shows: a requested roll (shown again under its own roll card), other dice, or none. */
export function reportedDice(rule: unknown): 'requestRoll' | 'dice' | undefined {
  if (!isObject(rule) || !Array.isArray(rule.steps)) return undefined;
  let found: 'requestRoll' | 'dice' | undefined;
  try {
    for (const step of walkSteps(rule.steps as Rule['steps'])) {
      if (step.type === 'requestRoll') return 'requestRoll';
      if (REPORTED_DICE.has(step.type)) found = 'dice';
    }
  } catch {
    return found;
  }
  return found;
}

/** The behaviour's own report lines (`texts.report`), when it sets any. */
export function ownReportLines(rule: unknown): string[] {
  const texts = isObject(rule) && isObject(rule.texts) ? rule.texts : {};
  return Array.isArray(texts.report) ? texts.report.filter((line): line is string => typeof line === 'string' && !!line.trim()) : [];
}
