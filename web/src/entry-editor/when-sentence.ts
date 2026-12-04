// Task CE7: the "When" part of a behaviour as a sentence with dropdowns in it (mockup Automation.html: "Before you make [an attack
// roll] [with this weapon], it is [a choice the player may take]"), one sentence per kind of behaviour (`WHEN_SENTENCES`), built
// from the trigger descriptors (`TRIGGERS`). Fields a sentence does not name, rare ones and settings that do not apply to the chosen
// event sit under "More settings", so every field stays reachable; unknown keys are kept as they are, as everywhere else.

import { isObject } from '../automation-v2/diagnostics';
import { REST_EVENTS, type Trigger } from '../automation-v2/schema';
import { EVENTS, TRIGGERS } from './descriptors';
import { WHEN_SENTENCES } from './editor-words';
import { choiceControl, fieldControl, fieldRows, toggleControl, type FieldContext } from './field-controls';
import { childPointer } from './model';
import type { ChoiceOption, FieldDescriptor, FieldTable } from './types';
import { el } from './ui';

/** Events whose behaviour is a rest choice or an incoming-damage option, so the player may be asked (`activation`). */
const CHOICE_EVENTS: readonly string[] = [...REST_EVENTS, 'damage.before'];

/** The sentence of a trigger and the fields it shows inline. */
function sentenceOf(type: Trigger['type'], trigger: Record<string, unknown>): string {
  switch (type) {
    case 'roll': return WHEN_SENTENCES.roll;
    case 'event': return typeof trigger.event === 'string' && CHOICE_EVENTS.includes(trigger.event) || trigger.activation !== undefined
      ? WHEN_SENTENCES.eventChoice : WHEN_SENTENCES.event;
    default: return WHEN_SENTENCES[type];
  }
}

/** "Ticked at first" only where it means something: an optional choice before a roll or in a dialog, or when it is set. */
function showsDefaultOn(type: Trigger['type'], trigger: Record<string, unknown>): boolean {
  if (trigger.defaultOn !== undefined) return true;
  if (trigger.activation !== 'optional') return false;
  return type === 'roll' ? trigger.phase !== 'after' : true;
}

/** A dropdown's choices in the sentence's words (same values as the descriptor's). */
function sentenceOptions(key: string, field: FieldDescriptor): FieldDescriptor {
  if (key === 'event') return { ...field, options: (field.options ?? []).map(option => ({ ...option, label: EVENTS[option.value as keyof typeof EVENTS]?.when ?? option.label })) };
  const words = WHEN_SENTENCES.options[key];
  if (!words) return field;
  return { ...field, options: (field.options ?? []).map((option): ChoiceOption => ({ ...option, label: words[String(option.value)] ?? option.label })) };
}

/** One inline control of the sentence, with the field's help as its tooltip. */
function inlineControl(ctx: FieldContext, pointer: string, key: string, field: FieldDescriptor): HTMLElement {
  const fieldPointer = childPointer(pointer, key);
  let control: HTMLElement;
  if (field.kind === 'toggle') {
    const box = toggleControl(ctx, fieldPointer, field);
    const text = WHEN_SENTENCES.toggles[key] ?? field.name;
    // A tick box with its words (clicking the words ticks it); a custom value stays a chip next to them.
    control = (box as HTMLInputElement).type === 'checkbox'
      ? el('label', { class: 'ee-when-toggle' }, box, text) : el('span', { class: 'ee-when-toggle' }, text, ' ', box);
    // "ticked at first" sits in brackets after the choice; the claim options are sentences of their own.
    if (key === 'defaultOn') control = el('span', { class: 'ee-when-aside' }, ' (', control, ')');
  } else if (field.kind === 'choice') {
    const words = sentenceOptions(key, field);
    control = choiceControl(ctx, fieldPointer, words, words.options, WHEN_SENTENCES.unset[key]);
  }
  else control = fieldControl(ctx, fieldPointer, field, key);
  control.title = field.help;
  control.dataset.field = key;
  return control;
}

/**
 * The "When" part: the sentence, the trigger kind's help, then "More settings" (the other and the rare fields, and keys the editor
 * does not know). `trigger` is the rule's trigger object; `pointer` points at it.
 */
export function whenSentence(ctx: FieldContext, pointer: string, type: Trigger['type'], trigger: Record<string, unknown>): HTMLElement[] {
  const fields = TRIGGERS[type].fields;
  const template = sentenceOf(type, trigger);
  const inline = new Set<string>();
  const sentence = el('p', { class: 'ee-when-sentence' });
  let index = 0;
  for (const match of template.matchAll(/\{(\w+)\}/g)) {
    const key = match[1];
    if (match.index! > index) sentence.append(template.slice(index, match.index));
    index = match.index! + match[0].length;
    const field = fields[key];
    if (!field || key === 'defaultOn' && !showsDefaultOn(type, trigger)) continue;
    inline.add(key);
    sentence.append(inlineControl(ctx, pointer, key, field));
  }
  if (index < template.length) sentence.append(template.slice(index));
  // Everything else: settings the sentence leaves out are rare or do not apply here, so they wait under "More settings".
  const rest: FieldTable = Object.fromEntries(Object.entries(fields).filter(([key]) => !inline.has(key))
    .map(([key, field]) => [key, { ...field, advanced: true } as FieldDescriptor]));
  const others = Object.fromEntries(Object.entries(trigger).filter(([key]) => !inline.has(key)));
  const parts: HTMLElement[] = [sentence, el('small', { class: 'ee-help' }, TRIGGERS[type].help)];
  if (isObject(trigger)) parts.push(...fieldRows(ctx, pointer, rest, others));
  return parts;
}
