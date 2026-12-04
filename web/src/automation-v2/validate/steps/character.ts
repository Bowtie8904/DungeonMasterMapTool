// Validators of the steps the core resolves for the character: transform, borrowCard, moveCard, replaceAncestry, helpAlly
// and death moves.

import { reject } from '../../diagnostics';
import { MOVED_CARD, type Step, type ValueType } from '../../schema';
import { HELP_ALLY_CONTEXT, BORROW_CONTEXT, DEATH_MOVE_CONTEXT, DEATH_MOVE_ACTION_CONTEXT } from '../contexts';
import type { Context, StepPlace } from '../scope';
import type { Checker } from '../checker';

export function checkDeathMove(_v: Checker, step: Extract<Step, { type: 'deathMove' }>, at: string, _context: Context, place: StepPlace): void {
  if (!place.topLevel) reject(at, 'context', step.move !== undefined ? DEATH_MOVE_ACTION_CONTEXT : DEATH_MOVE_CONTEXT);
}

// Help an Ally. The help itself is a step of an action rule the core Help an Ally dialog runs; the markers are read by
// the host without running a rule; `helpDie` is a passive declaration whose rule condition gates it.
export function checkHelpAlly(_v: Checker, _step: Extract<Step, { type: 'helpAlly' }>, at: string, context: Context, place: StepPlace): void {
  if (!place.topLevel || context.trigger?.type !== 'action') reject(at, 'context', HELP_ALLY_CONTEXT);
}

export function checkBorrowCard(_v: Checker, _step: Extract<Step, { type: 'borrowCard' }>, at: string, _context: Context, place: StepPlace): ValueType | undefined {
  // A top-level step of an action rule; the chosen card is `{name, level, from}`.
  if (!place.topLevel) reject(at, 'context', BORROW_CONTEXT);
  return { object: { name: 'string', level: 'number', from: 'string' } };
}

export function checkTransform(_v: Checker, step: Extract<Step, { type: 'transform' }>, at: string, _context: Context, _place: StepPlace): void {
  // A catalog form is always named (v1 assumeBeastform); evolution raises a trait of a form the player picks.
  if (step.catalog && step.form === undefined) reject(`${at}/catalog`, 'value', 'A catalog transformation names its form');
  if (step.evolution && step.form !== undefined) reject(`${at}/evolution`, 'value', 'Evolution raises a trait of a form the player picks; remove form or evolution');
}

// A card move binds the card that went to the vault.
export function checkMoveCard(_v: Checker, _step: Extract<Step, { type: 'moveCard' }>, _at: string, _context: Context, _place: StepPlace): ValueType | undefined {
  return MOVED_CARD;
}

// The ancestry (possibly a mixed "A / B") and the one feature of it the character keeps.
export function checkReplaceAncestry(v: Checker, step: Extract<Step, { type: 'replaceAncestry' }>, at: string, context: Context, _place: StepPlace): void {
  v.value(step.ancestry, `${at}/ancestry`, context, 'string');
  v.value(step.feature, `${at}/feature`, context, 'string');
}
