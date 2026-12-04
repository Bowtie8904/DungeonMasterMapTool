// Validators of the steps that add text: report and startCountdown.

import type { Step } from '../../schema';
import type { Context, StepPlace } from '../scope';
import type { Checker } from '../checker';

export function checkStartCountdown(v: Checker, step: Extract<Step, { type: 'startCountdown' }>, at: string, context: Context, _place: StepPlace): void {
  // A GM countdown the host starts; its name is formatted like a report.
  v.value(step.start, `${at}/start`, context, 'number');
  v.substitutions(step.values ?? {}, step.name, `${at}/name`, at, context);
}

// `{source}` is the name of the rule's source unless the step gives a value of that name.
export function checkReport(v: Checker, step: Extract<Step, { type: 'report' }>, at: string, context: Context, _place: StepPlace): void {
  v.substitutions(step.values ?? {}, step.text, `${at}/text`, at, context, ['source']);
}
