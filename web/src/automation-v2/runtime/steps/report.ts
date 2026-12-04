// Step handlers that add text: report and startCountdown.

import { formatText, templatePlaceholders } from '../../../core/util/text-template';
import { describe, type RuntimeValue } from '../../evaluate';
import type { Step, Value } from '../../schema';
import type { Frame } from '../context';
import type { Execution } from '../execution';

/**
 * `text` with its placeholders replaced by the evaluated `values` (a report's, a chat-roll consequence's and a countdown
 * name); `keep` names placeholders left for a later formatter (the host's `{result}`).
 */
export function fillTemplate(ex: Execution, frame: Frame, template: string, stepValues: Record<string, Value> | undefined, path: string,
  textField = 'text', keep: readonly string[] = [], values: Record<string, string> = {}): string {
  for (const [key, value] of Object.entries(stepValues ?? {})) {
    const result = ex.value(frame, value, `${path}/values/${key}`);
    const scalar = (item: RuntimeValue) => typeof item === 'number' || typeof item === 'string' || typeof item === 'boolean';
    // An array of scalars is listed as its items joined by ", " (for example the faces of a roll).
    if (Array.isArray(result) && result.every(scalar)) { values[key] = result.map(String).join(', '); continue; }
    if (!scalar(result))
      ex.fail(frame, `${path}/values/${key}`, 'type', `Report values must be numbers, strings, booleans or arrays of them, got ${describe(result)}`);
    values[key] = String(result);
  }
  // `{source}` is the name of the rule's source in report text, unless the step gives a value of that name.
  if (textField === 'text' && !Object.hasOwn(values, 'source') && !keep.includes('source') && templatePlaceholders(template).includes('source'))
    values.source = frame.source.name;
  const missing = templatePlaceholders(template).find(name => !Object.hasOwn(values, name) && !keep.includes(name));
  if (missing !== undefined) ex.fail(frame, `${path}/${textField}`, 'text', `Missing report value "{${missing}}"`);
  // A kept placeholder stays as written; every other one is replaced.
  return formatText(template, { ...values, ...Object.fromEntries(keep.map(name => [name, `{${name}}`])) });
}

/** The text a report step adds. */
export function reportText(ex: Execution, frame: Frame, step: Extract<Step, { type: 'report' }>, path: string): string {
  return fillTemplate(ex, frame, step.text, step.values, path);
}

export async function reportStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'report' }>, path: string): Promise<undefined> {
  const filled: Record<string, string> = {};
  const text = fillTemplate(ex, frame, step.text, step.values, path, 'text', [], filled);
  ex.reports.push(text);
  // A value that states a change of another character's track (`results.<binding>` of that change) names the change on
  // the operation (`changes`: placeholder -> how many operations back), with the template and the values the text was filled
  // from, so the host restates the line with the amount it applied instead of matching the shown text.
  const changes: Record<string, number> = {};
  for (const [key, value] of Object.entries(step.values ?? {})) {
    const expr = typeof value === 'object' && value !== null && !Array.isArray(value) ? (value as { expr?: unknown }).expr : undefined;
    const binding = typeof expr === 'string' ? /^\s*results\.([A-Za-z_][A-Za-z0-9_]*)\s*$/.exec(expr)?.[1] : undefined;
    const at = binding === undefined || !frame.results.has(binding) ? undefined : frame.changeOps?.get(binding);
    if (at !== undefined) changes[key] = ex.operations.length - at;
  }
  ex.emit({ type: 'report', source: frame.source.key, text,
    ...Object.keys(changes).length && { template: step.text, values: filled, changes } });
  return undefined;
}

/** A GM countdown of the session, started by the host when the run commits. */
export async function startCountdownStep(ex: Execution, frame: Frame, step: Extract<Step, { type: 'startCountdown' }>, path: string): Promise<undefined> {
  const start = ex.integer(frame, step.start, `${path}/start`, 1, 100);
  const name = fillTemplate(ex, frame, step.name, step.values, path, 'name').trim().slice(0, 100);
  if (!name) ex.fail(frame, `${path}/name`, 'value', 'A countdown needs a name');
  ex.emit({ type: 'startCountdown', source: frame.source.key, name, start });
  return undefined;
}
