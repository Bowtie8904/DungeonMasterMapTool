// The Automation tab: one card per behaviour reading WHEN / ONLY IF / DO, its "What players see"
// texts and its plain-words summary; add, duplicate, delete, rename and reorder behaviours; steps listed with their summaries,
// reordered, edited with descriptor-driven controls and added through the step picker. Entries whose automation sits in features or
// spells (classes, ancestries…) pick which one to edit. Nested automations (an effect's "While it lasts") are drawn the same way.

import { button, el } from '../core/dom';
import { isObject } from '../core/util/json';
import type { ChatButtonStyle, Rule, Trigger, ValueType } from '../automation/schema';
import { chatButtonRule } from '../automation/validate';
import { placeOf, ruleContext } from './contexts';
import { duplicateProblem } from './checks';
import { conditionEditor } from './condition-editor';
import { SHAPES, STEPS, TRIGGERS } from './descriptors';
import { BEHAVIOUR_KINDS, EDITOR_WORDS, LIMIT_BEHAVIOUR, PLACEHOLDER_OTHER, PLACEHOLDER_WORDS, PRESET_WORDS, words } from './editor-words';
import { fieldRows, textControl, type FieldContext } from './field-controls';
import {
  addRule, addStep, automationSources, childPointer, duplicateRule, knownStep, nestedTextNames, renameRule, ruleOfStep, splitPointer,
  stepType, textsNaming, type AutomationSource, type EntryModel, type OpenSet,
} from './model';
import { requiredTextFields, prefillRequiredTexts, type RequiredTextField } from './player-texts';
import { presentationFor, REPORT_CHOICES, reportChoosable, reportedDice, reportMode, reports, type ReportChoice } from './chat-report';
import { addPreset, PRESETS, presetFits } from './presets';
import { openStepPicker } from './step-picker';
import { summarizeSteps, summaryLines, summaryNames, type SummaryNames } from './summary';
import type { FieldTable } from './types';
import { focusKey, row, select } from './ui';
import { whenSentence } from './when-sentence';
import { capitalize } from '../core/util/format';

/** What the tab needs from the editor shell. */
export interface AutomationEnv {
  model: EntryModel;
  expert: boolean;
  setExpert(on: boolean): void;
  /** Steps whose settings are open. */
  expanded: OpenSet;
  /** The automation picked in the source dropdown. */
  source: string;
  setSource(pointer: string): void;
  /** Called on every change to refresh live parts (summaries); cleared on each draw. */
  live: Array<() => void>;
  refresh(): void;
  /** The step picker's example in words (see `PickerOptions.example`). */
  example?(type: string): Promise<string | undefined>;
}


/** The earlier results a rule's formulas may read, with a best-guess type (picks are lists of words, the rest numbers). */
function resultTypes(steps: unknown): Record<string, ValueType> {
  const results: Record<string, ValueType> = {};
  const visit = (value: unknown): void => {
    if (Array.isArray(value)) value.forEach(visit);
    else if (isObject(value)) {
      if (typeof value.as === 'string' && typeof value.type === 'string') results[value.as] = value.type === 'choose' ? { array: 'string', maxItems: 100 } : 'number';
      for (const [key, child] of Object.entries(value)) if (key !== 'automation') visit(child);
    }
  };
  visit(steps);
  return results;
}

function ruleLabel(rule: unknown, index: number): string {
  return isObject(rule) && typeof rule.label === 'string' && rule.label.trim() ? rule.label : words(EDITOR_WORDS.behaviourNumber, { n: index + 1 });
}

/** The field context of one behaviour: its automation's names and where its formulas and steps run. */
function ruleContextOf(env: AutomationEnv, automationPointer: string, rulePointer: string): FieldContext {
  const model = env.model;
  const automation = model.get(automationPointer);
  const rule = model.get(rulePointer);
  const names = summaryNames(automation);
  const trigger = isObject(rule) && isObject(rule.trigger) ? rule.trigger as unknown as Trigger : { type: 'action' } as Trigger;
  let context;
  try { context = ruleContext(trigger); } catch { context = 'action' as const; }
  const ctx: FieldContext = {
    model, expert: env.expert, setExpert: env.setExpert, names,
    place: { context, resources: Object.keys(names.resources), results: resultTypes(isObject(rule) ? rule.steps : undefined) },
    where: isObject(rule) ? placeOf({ trigger, condition: (rule as Record<string, unknown>).condition as Rule['condition'] }, false, model.category as never) : undefined,
    steps: pointer => stepList(env, ctx, automationPointer, rulePointer, pointer, true),
    condition: (pointer, label) => conditionEditor(ctx, pointer, label),
    automation: pointer => automationView(env, pointer, true),
    refresh: env.refresh,
  };
  return ctx;
}

/** A step list (the behaviour's "Do", or a nested one: Then, Otherwise, For each, a table row). */
function stepList(env: AutomationEnv, ctx: FieldContext, automationPointer: string, rulePointer: string, listPointer: string, nested: boolean): HTMLElement {
  const model = env.model;
  const list = model.get(listPointer);
  const box = el('div', { class: `ee-steps${nested ? ' ee-steps-nested' : ''}` });
  const steps = Array.isArray(list) ? list : [];
  if (!steps.length && !nested) box.append(el('p', { class: 'ee-muted' }, EDITOR_WORDS.noSteps));
  const ol = el('ol', { class: 'ee-step-list' });
  steps.forEach((step, i) => ol.append(stepCard(env, ctx, rulePointer, listPointer, i, steps.length, step)));
  box.append(ol);
  const rule = model.get(rulePointer);
  const behaviour = ruleLabel(rule, Number(splitPointer(rulePointer)[1]));
  const add = focusKey(button(EDITOR_WORDS.addStep, () => {
    const value = model.get(rulePointer);
    if (!isObject(value) || !isObject(value.trigger)) return;
    const where = placeOf(value as unknown as Rule, nested, model.category as never);
    openStepPicker({
      behaviour, where, ...steps.length && { after: steps.length }, ...env.example && { example: env.example },
      pick: type => {
        const pointer = addStep(model, listPointer, undefined, type, nestedTextNames(model, automationPointer));
        env.expanded.add(pointer);
        env.refresh();
      },
    });
  }, { class: 'ee-add-step', ariaLabel: `${EDITOR_WORDS.addStep}: ${behaviour}` }), `${listPointer}#add`);
  box.append(add);
  return box;
}

function stepCard(env: AutomationEnv, ctx: FieldContext, rulePointer: string, listPointer: string, index: number, count: number, step: unknown): HTMLElement {
  const model = env.model;
  const pointer = childPointer(listPointer, index);
  const type = stepType(step);
  const open = env.expanded.has(pointer);
  const item = el('li', { class: `ee-step${open ? ' open' : ''}` });
  item.dataset.pointer = pointer;
  item.tabIndex = -1;
  const summary = el('span', { class: 'ee-step-summary' });
  const drawSummary = () => {
    const lines = summarizeSteps([model.get(pointer)], { names: ctx.names });
    summary.textContent = lines.map(line => line.text).join(' ');
  };
  drawSummary();
  env.live.push(drawSummary);
  const name = knownStep(type) ? STEPS[type!].name : EDITOR_WORDS.custom;
  const label = `${words(EDITOR_WORDS.stepNumber, { n: index + 1 })}, ${name}`;
  const move = (to: number) => model.move(listPointer, index, to);
  const head = el('div', { class: 'ee-step-head' },
    el('span', { class: 'ee-step-number' }, String(index + 1)), summary,
    focusKey(button('↑', () => move(index - 1), { ariaLabel: `${EDITOR_WORDS.moveUp}: ${label}`, disabled: index === 0, class: 'icon' }), `${pointer}#up`),
    focusKey(button('↓', () => move(index + 1), { ariaLabel: `${EDITOR_WORDS.moveDown}: ${label}`, disabled: index === count - 1, class: 'icon' }), `${pointer}#down`),
    focusKey(button(open ? EDITOR_WORDS.done : EDITOR_WORDS.edit, () => {
      if (open) env.expanded.delete(pointer); else env.expanded.add(pointer);
      env.refresh();
    }, { ariaLabel: `${open ? EDITOR_WORDS.done : EDITOR_WORDS.edit}: ${label}` }), `${pointer}#edit`));
  item.append(head);
  if (open) {
    const body = el('div', { class: 'ee-step-body' });
    if (knownStep(type) && isObject(step)) {
      body.append(el('p', { class: 'ee-help' }, STEPS[type!].help), ...fieldRows(ctx, pointer, STEPS[type!].fields, step));
    } else body.append(el('p', { class: 'ee-chip' }, EDITOR_WORDS.customStep));
    body.append(button(EDITOR_WORDS.removeStep, () => {
      env.expanded.delete(pointer);
      model.remove(pointer);
    }, { class: 'danger', ariaLabel: `${EDITOR_WORDS.removeStep}: ${label}` }));
    item.append(body);
  }
  void rulePointer;
  return item;
}

/** The `{placeholders}` a text uses, in words. */
function placeholderHelp(text: string): string {
  const found = [...new Set([...text.matchAll(/(?<!\{)\{([A-Za-z][\w.]*)\}/g)].map(match => match[1]))];
  const list = found.length ? found : ['source'];
  return words(EDITOR_WORDS.textsHelp, { placeholders: list.map(name => `{${name}} ${PLACEHOLDER_WORDS[name] ?? PLACEHOLDER_OTHER}`).join(', ') });
}

/** The required texts of a behaviour and of its steps, with their prefills; none when the rule cannot be read. */
function requiredOf(env: AutomationEnv, automationPointer: string, rule: unknown): RequiredTextField[] {
  try {
    return requiredTextFields(rule as Rule, nestedTextNames(env.model, automationPointer));
  } catch {
    return [];
  }
}

/** One required text: its field marked required, its help with the placeholders it uses, and the suggestion while it is empty. */
function requiredTextLine(env: AutomationEnv, ctx: FieldContext, rulePointer: string, field: RequiredTextField): HTMLElement {
  const model = env.model;
  const pointer = rulePointer + field.pointer;
  const current = model.get(pointer);
  const stepName = field.step && knownStep(field.step) ? `${STEPS[field.step].name}: ` : '';
  const label = `${stepName}${field.name}`;
  const control = textControl(ctx, pointer, label, false);
  const help = el('small', { class: 'ee-help' }, `${field.help} ${placeholderHelp(typeof current === 'string' ? current : field.value)}`);
  const line = el('div', { class: 'ee-field ee-required' },
    el('span', { class: 'ee-field-name' }, label, el('span', { class: 'ee-required-mark' }, ` (${EDITOR_WORDS.required})`)), control, help);
  if ((typeof current !== 'string' || !current.trim()) && field.value.trim())
    line.append(button(words(EDITOR_WORDS.suggestion, { text: field.value }), () => model.set(pointer, field.value, true), { class: 'link' }));
  return line;
}

/** The report texts of the behaviour's own report, which the Chat report section shows instead of "What players see". */
const REPORT_TEXTS = new Set(['/texts/reportTitle', '/texts/report']);

const CHAT_BUTTON_STYLES: readonly ChatButtonStyle[] = ['primary', 'secondary', 'tertiary'];
const CHAT_BUTTON_WORDS: Record<ChatButtonStyle, string> = { primary: EDITOR_WORDS.chatButtonPrimary,
  secondary: EDITOR_WORDS.chatButtonSecondary, tertiary: EDITOR_WORDS.chatButtonTertiary };

/**
 * The style a behaviour's chat button gets without `presentation.chatButton`: an after-roll button is secondary when its
 * trigger names a source and tertiary otherwise, a chat follow-up is primary, and a claim, an ally-damage reaction or a rest
 * reroll is secondary (rollSection and rollbuttons.ts).
 */
function defaultChatButton(trigger: Trigger): ChatButtonStyle {
  if (trigger.type === 'roll') return trigger.on.startsWith('source:') ? 'secondary' : 'tertiary';
  return trigger.type === 'action' && trigger.offer !== 'allyDamage' ? 'primary' : 'secondary';
}

/** "Chat button style": the behaviour's `presentation.chatButton`, or Automatic to leave it to the defaults. */
function chatButtonRow(env: AutomationEnv, rulePointer: string, rule: Record<string, unknown>, label: string): HTMLElement | undefined {
  const trigger = rule.trigger as Trigger | undefined;
  if (!isObject(trigger) || !chatButtonRule(trigger)) return undefined;
  const current = isObject(rule.presentation) ? rule.presentation.chatButton : undefined;
  const options = [{ value: '', label: words(EDITOR_WORDS.chatButtonAuto, { style: CHAT_BUTTON_WORDS[defaultChatButton(trigger)] }) },
    ...CHAT_BUTTON_STYLES.map(value => ({ value, label: CHAT_BUTTON_WORDS[value] }))];
  const pick = focusKey(select(options, typeof current === 'string' ? current : '', `${EDITOR_WORDS.chatButton}: ${label}`), `${rulePointer}#chatButton`);
  pick.addEventListener('change', () => {
    const now = env.model.get(rulePointer);
    if (!isObject(now)) return;
    const { chatButton: _old, ...rest } = isObject(now.presentation) ? now.presentation : {};
    void _old;
    const next = { ...rest, ...pick.value && { chatButton: pick.value } };
    env.model.set(`${rulePointer}/presentation`, (Object.keys(next).length ? next : undefined) as never, true);
  });
  return row(EDITOR_WORDS.chatButton, pick, EDITOR_WORDS.chatButtonHelp);
}

/** "What players see": the behaviour's required texts (and its steps'), marked required, then its other texts. */
function textsSection(env: AutomationEnv, ctx: FieldContext, automationPointer: string, rulePointer: string): HTMLElement {
  const model = env.model;
  const rule = model.get(rulePointer);
  const box = el('section', { class: 'ee-texts' }, el('h4', {}, EDITOR_WORDS.whatPlayersSee));
  const style = isObject(rule) ? chatButtonRow(env, rulePointer, rule, ruleLabel(rule, Number(splitPointer(rulePointer).at(-1)))) : undefined;
  if (style) box.append(style);
  // The behaviour's report title and lines live in its Chat report section (when it has one).
  const inReport = (relative: string, step?: string) => !step && REPORT_TEXTS.has(relative) && reportMode(rule) !== 'none';
  const shown = new Set<string>();
  for (const field of requiredOf(env, automationPointer, rule)) {
    shown.add(rulePointer + field.pointer);
    if (inReport(field.pointer, field.step)) continue;
    box.append(requiredTextLine(env, ctx, rulePointer, field));
  }
  const others: HTMLElement[] = [];
  for (const [key, field] of Object.entries(SHAPES.texts.fields)) {
    const pointer = `${rulePointer}/texts/${key}`;
    if (shown.has(pointer) || inReport(`/texts/${key}`)) continue;
    if (field.kind === 'list') {
      others.push(...fieldRows(ctx, `${rulePointer}/texts`, { [key]: field }, isObject(isObject(rule) ? rule.texts : undefined) ? (rule as { texts: Record<string, unknown> }).texts : {}));
      continue;
    }
    others.push(row(field.name, textControl(ctx, pointer, field.name, false), field.help));
  }
  box.append(el('details', { class: 'ee-more' }, el('summary', {}, EDITOR_WORDS.textsMore), ...others));
  return box;
}

const RULE_MORE: FieldTable = Object.fromEntries(Object.entries(SHAPES.rule.fields)
  .filter(([key]) => !['trigger', 'condition', 'label', 'texts', 'steps'].includes(key)));

/** The settings of the chat report (its follow-up action and claims), shown in the Chat report section, not hidden as advanced. */
const REPORT_EXTRAS = ['followUp', 'invite'] as const;

/**
 * "Chat report": whether the behaviour posts a card to the chat when used, its title and lines, and what the card offers
 * (a follow-up action, claims). Absent for kinds that post no report of their own (`reportMode` "none").
 */
function chatReportSection(env: AutomationEnv, ctx: FieldContext, automationPointer: string, rulePointer: string): HTMLElement | undefined {
  const model = env.model;
  const rule = model.get(rulePointer);
  const mode = reportMode(rule);
  if (mode === 'none' || !isObject(rule)) return undefined;
  const box = el('section', { class: 'ee-rule-part ee-chat-report' }, el('h4', {}, EDITOR_WORDS.chatReport));
  box.dataset.pointer = `${rulePointer}#report`;
  const label = ruleLabel(rule, Number(splitPointer(rulePointer).at(-1)));
  if (mode === 'always') box.append(el('p', { class: 'ee-help' }, EDITOR_WORDS.chatReportAlways));
  else {
    const choices: Record<ReportChoice, string> = { auto: EDITOR_WORDS.chatReportAuto, explicit: EDITOR_WORDS.chatReportExplicit, off: EDITOR_WORDS.chatReportOff };
    const help: Record<ReportChoice, string> = { auto: EDITOR_WORDS.chatReportAutoHelp, explicit: EDITOR_WORDS.chatReportExplicitHelp, off: EDITOR_WORDS.chatReportOffHelp };
    const pick = focusKey(select(REPORT_CHOICES.map(value => ({ value, label: choices[value] })), mode, `${EDITOR_WORDS.chatReportPick}: ${label}`), `${rulePointer}#report`);
    pick.addEventListener('change', () => {
      const current = model.get(rulePointer);
      if (!isObject(current)) return;
      const choice = pick.value as ReportChoice;
      const presentation = presentationFor(current.presentation, choice);
      // A report needs a title: switching one on fills in the usual one when there is none.
      // The rule is changed in place, so its card and open steps stay open.
      if (choice !== 'off') {
        const texts = isObject(current.texts) ? current.texts : {};
        if (typeof texts.reportTitle !== 'string' || !texts.reportTitle.trim()) {
          try {
            const next = { ...structuredClone(current), ...presentation ? { presentation } : {} };
            if (!presentation) delete next.presentation;
            const filled = prefillRequiredTexts(next as unknown as Rule, nestedTextNames(model, automationPointer));
            if (filled.texts?.reportTitle) model.set(`${rulePointer}/texts/reportTitle`, filled.texts.reportTitle);
          } catch { /* left for the checks to name */ }
        }
      }
      model.set(`${rulePointer}/presentation`, presentation as never, true);
    });
    box.append(row(EDITOR_WORDS.chatReportPick, pick, help[mode as ReportChoice]));
  }
  if (reports(mode)) {
    const title = requiredOf(env, automationPointer, rule).find(field => !field.step && field.pointer === '/texts/reportTitle');
    if (title) box.append(requiredTextLine(env, ctx, rulePointer, title));
    const texts = isObject(rule.texts) ? rule.texts : {};
    // Explicit reports show only the "Tell the table" lines: their own report lines would not be shown.
    if (mode !== 'explicit' || texts.report !== undefined)
      box.append(...fieldRows(ctx, `${rulePointer}/texts`, { report: SHAPES.texts.fields.report }, texts));
  }
  if (reportChoosable(rule)) {
    const extras: FieldTable = Object.fromEntries(REPORT_EXTRAS.map(key => {
      const { advanced: _advanced, ...shown } = SHAPES.rule.fields[key];
      void _advanced;
      return [key, shown];
    }));
    if (reports(mode)) box.append(...fieldRows(ctx, rulePointer, extras, {}));
    else {
      const set = Object.fromEntries(Object.entries(extras).filter(([key]) => rule[key] !== undefined));
      if (Object.keys(set).length) box.append(el('p', { class: 'ee-help' }, EDITOR_WORDS.chatReportOffExtras), ...fieldRows(ctx, rulePointer, set, {}));
    }
  }
  if (reports(mode) && mode !== 'explicit') {
    const dice = reportedDice(rule);
    if (dice) box.append(el('p', { class: 'ee-help' }, dice === 'requestRoll' ? EDITOR_WORDS.chatReportRequestRoll : EDITOR_WORDS.chatReportDice));
  }
  if (reports(mode)) box.append(el('small', { class: 'ee-help' }, EDITOR_WORDS.chatReportTest));
  return box;
}

/** Duplicate, greyed out with the reason when the copy would not be valid (`duplicateProblem`). */
function duplicateButton(model: EntryModel, pointer: string, label: string): HTMLElement {
  const problem = duplicateProblem(model, pointer);
  const item = button(EDITOR_WORDS.duplicate, () => { if (!duplicateProblem(model, pointer)) duplicateRule(model, pointer); },
    { ariaLabel: `${EDITOR_WORDS.duplicate}: ${label}${problem ? `. ${problem}` : ''}`, disabled: !!problem, ...problem && { title: problem } });
  return item;
}

function ruleCard(env: AutomationEnv, automationPointer: string, index: number, count: number): HTMLElement {
  const model = env.model;
  const listPointer = childPointer(automationPointer, 'rules');
  const pointer = childPointer(listPointer, index);
  const rule = model.get(pointer);
  const card = el('article', { class: 'ee-rule' });
  card.dataset.pointer = pointer;
  if (!isObject(rule) || !isObject(rule.trigger) || typeof rule.trigger.type !== 'string' || !Object.hasOwn(TRIGGERS, rule.trigger.type)) {
    card.append(el('p', { class: 'ee-chip' }, EDITOR_WORDS.customStep));
    return card;
  }
  const ctx = ruleContextOf(env, automationPointer, pointer);
  const type = rule.trigger.type as Trigger['type'];
  const label = ruleLabel(rule, index);

  // Header: kind, name (rename offers to update texts that say the old name), order, duplicate, delete.
  const kind = focusKey(select(BEHAVIOUR_KINDS.map(item => ({ value: item.type, label: TRIGGERS[item.type].name })), type,
    `${EDITOR_WORDS.changeType}: ${label}`), `${pointer}#kind`);
  kind.addEventListener('change', () => {
    const next = kind.value as Trigger['type'];
    model.set(`${pointer}/trigger`, { type: next, ...structuredClone(TRIGGERS[next].defaults) }, true);
  });
  const name = focusKey(el('input', { type: 'text', class: 'ee-rule-name', value: typeof rule.label === 'string' ? rule.label : '' }), `${pointer}/label`);
  name.setAttribute('aria-label', EDITOR_WORDS.behaviourName);
  const offer = el('div', { class: 'ee-offer', role: 'status' });
  let before = typeof rule.label === 'string' ? rule.label : '';
  name.addEventListener('focus', () => { const value = model.get(`${pointer}/label`); before = typeof value === 'string' ? value : ''; });
  name.addEventListener('input', () => {
    if (name.value === '' && model.loadedValue(`${pointer}/label`) !== '') model.set(`${pointer}/label`, undefined);
    else model.set(`${pointer}/label`, name.value);
  });
  name.addEventListener('change', () => {
    const old = before;
    const next = name.value;
    offer.replaceChildren();
    if (!old || old === next || !next.trim()) return;
    const naming = textsNaming(model.get(pointer), old, pointer);
    if (!naming.length) return;
    offer.append(el('span', {}, words(EDITOR_WORDS.renameOffer, { count: naming.length, old, name: next })),
      button(EDITOR_WORDS.renameYes, () => {
        model.set(`${pointer}/label`, old);
        renameRule(model, pointer, next, true);
        offer.replaceChildren();
        env.refresh();
      }, { class: 'primary' }),
      button(EDITOR_WORDS.renameNo, () => offer.replaceChildren()));
    before = next;
  });
  // Behaviours start collapsed, showing their plain-words summary; the toggle opens the settings.
  const open = env.expanded.has(pointer);
  const toggle = focusKey(button(open ? '▾' : '▸', () => {
    if (open) env.expanded.delete(pointer); else env.expanded.add(pointer);
    env.refresh();
  }, { class: 'icon ee-rule-toggle', ariaLabel: `${open ? EDITOR_WORDS.hideBehaviour : EDITOR_WORDS.showBehaviour}: ${label}` }), `${pointer}#toggle`);
  toggle.setAttribute('aria-expanded', String(open));
  if (!open) card.classList.add('collapsed');
  const header = el('header', { class: 'ee-rule-head' }, toggle, kind, name,
    focusKey(button('↑', () => model.move(listPointer, index, index - 1), { class: 'icon', ariaLabel: `${EDITOR_WORDS.moveUp}: ${label}`, disabled: index === 0 }), `${pointer}#up`),
    focusKey(button('↓', () => model.move(listPointer, index, index + 1), { class: 'icon', ariaLabel: `${EDITOR_WORDS.moveDown}: ${label}`, disabled: index === count - 1 }), `${pointer}#down`),
    duplicateButton(model, pointer, label),
    button(EDITOR_WORDS.delete, () => model.remove(pointer), { class: 'danger', ariaLabel: `${EDITOR_WORDS.delete}: ${label}` }));
  card.append(header, offer);

  // In plain words, kept up to date as the GM types.
  const plain = el('div', { class: 'ee-plain' });
  const drawPlain = () => {
    const names: SummaryNames = summaryNames(model.get(automationPointer));
    const lines = summaryLines(model.get(pointer), { names });
    plain.replaceChildren(...lines.map(line => el('div', { class: 'ee-plain-line' }, line)));
  };
  drawPlain();
  env.live.push(drawPlain);
  if (!open) {
    card.append(el('section', { class: 'ee-rule-part ee-plain-box' }, plain));
    return card;
  }

  const section = (title: string, ...content: HTMLElement[]) => el('section', { class: 'ee-rule-part' }, el('h4', {}, title), ...content);
  const trigger = rule.trigger as Record<string, unknown>;
  const report = chatReportSection(env, ctx, automationPointer, pointer);
  card.append(
    section(EDITOR_WORDS.when, ...whenSentence(ctx, `${pointer}/trigger`, type, trigger)),
    section(EDITOR_WORDS.onlyIf, conditionEditor(ctx, `${pointer}/condition`, `${EDITOR_WORDS.onlyIf}: ${label}`)),
    section(EDITOR_WORDS.do, stepList(env, ctx, automationPointer, pointer, `${pointer}/steps`, false)),
    ...report ? [report] : [],
    textsSection(env, ctx, automationPointer, pointer));
  // The report's follow-up action and claims sit in the Chat report section of the behaviours that can post one.
  const moved = reportChoosable(rule) ? ['description', ...REPORT_EXTRAS] : ['description'];
  const more = Object.fromEntries(Object.entries(RULE_MORE).filter(([key]) => !moved.includes(key)));
  // Only the keys the editor does not know count as "other settings"; the rest have their own controls on the card.
  const moreValue = Object.fromEntries(Object.entries(rule).filter(([key]) => Object.hasOwn(more, key) || !Object.hasOwn(SHAPES.rule.fields, key)));
  card.append(el('details', { class: 'ee-more' }, el('summary', {}, EDITOR_WORDS.moreSettings),
    row(SHAPES.rule.fields.description.name, textControl(ctx, `${pointer}/description`, SHAPES.rule.fields.description.name, true), SHAPES.rule.fields.description.help),
    ...fieldRows(ctx, pointer, more, moreValue)));

  card.append(el('section', { class: 'ee-rule-part ee-plain-box' }, el('h4', {}, EDITOR_WORDS.plainWords), plain,
    el('small', { class: 'ee-help' }, EDITOR_WORDS.plainWordsHelp)));
  return card;
}

/** The behaviours of one automation, with "+ Add a behaviour". */
function automationView(env: AutomationEnv, automationPointer: string, nested: boolean): HTMLElement {
  const model = env.model;
  const automation = model.get(automationPointer);
  const rules = isObject(automation) && Array.isArray(automation.rules) ? automation.rules : [];
  const box = el('div', { class: `ee-automation${nested ? ' nested' : ''}` });
  if (!rules.length && !nested) box.append(el('p', { class: 'ee-muted' }, EDITOR_WORDS.noBehaviours));
  rules.forEach((_, i) => box.append(ruleCard(env, automationPointer, i, rules.length)));
  const menu = el('div', { class: 'ee-add-behaviour', role: 'group' });
  menu.setAttribute('aria-label', EDITOR_WORDS.addBehaviourTitle);
  const kinds = nested ? BEHAVIOUR_KINDS.filter(kind => kind.type !== 'claim') : BEHAVIOUR_KINDS;
  menu.append(el('h4', {}, EDITOR_WORDS.addBehaviour));
  for (const kind of kinds) {
    menu.append(button(kind.name, () => {
      // A new behaviour opens, so the GM can set it up at once.
      env.expanded.add(addRule(model, automationPointer, kind.type, nestedTextNames(model, automationPointer)));
      env.refresh();
    }, { class: 'ee-kind', title: kind.example, ariaLabel: `${EDITOR_WORDS.addBehaviourTitle}: ${kind.name}. ${kind.example}` }));
  }
  if (!nested) {
    // A usage limit is an always-on behaviour with a "Uses per …" step; offered on its own, as GMs look for it by name.
    menu.append(button(LIMIT_BEHAVIOUR.name, () => {
      const names = nestedTextNames(model, automationPointer);
      const rule = addRule(model, automationPointer, 'passive', names);
      addStep(model, childPointer(rule, 'steps'), undefined, 'counter', names);
      env.expanded.add(rule);
      env.refresh();
    }, { class: 'ee-kind', title: LIMIT_BEHAVIOUR.example, ariaLabel: `${EDITOR_WORDS.addBehaviourTitle}: ${LIMIT_BEHAVIOUR.name}. ${LIMIT_BEHAVIOUR.example}` }));
  }
  // "Start from a common pattern": only the presets whose behaviour would be valid here are offered.
  const names = nestedTextNames(model, automationPointer);
  const presets = PRESETS.filter(preset => presetFits(model, automationPointer, preset, names));
  if (presets.length) {
    const row = el('div', { class: 'ee-presets', role: 'group' });
    row.setAttribute('aria-label', PRESET_WORDS.title);
    row.append(el('h5', {}, PRESET_WORDS.title));
    for (const preset of presets) {
      const { name, example } = PRESET_WORDS[preset];
      row.append(button(name, () => {
        env.expanded.add(addPreset(model, automationPointer, preset, nestedTextNames(model, automationPointer)));
        env.refresh();
      }, { class: 'ee-kind ee-preset', title: example, ariaLabel: `${PRESET_WORDS.title}: ${name}. ${example}` }));
    }
    menu.append(row);
  }
  box.append(menu);
  return box;
}

function sourceLabel(source: AutomationSource): string {
  if (source.kind === 'entry') return capitalize(EDITOR_WORDS.sourceEntry);
  const name = source.name || EDITOR_WORDS.unnamed;
  return capitalize(words(source.kind === 'feature' ? EDITOR_WORDS.sourceFeature : EDITOR_WORDS.sourceSpell, { name }));
}

/** The Automation tab. */
export function automationTab(env: AutomationEnv): HTMLElement {
  const model = env.model;
  const sources = automationSources(model.entry);
  const source = sources.find(item => item.pointer === env.source) ?? sources[0];
  const box = el('div', { class: 'ee-automation-tab' }, el('p', { class: 'ee-muted' }, EDITOR_WORDS.automationIntro));
  if (sources.length > 1) {
    const pick = focusKey(select(sources.map(item => {
      const automation = model.get(item.pointer);
      const count = isObject(automation) && Array.isArray(automation.rules) ? automation.rules.length : 0;
      return { value: item.pointer, label: `${sourceLabel(item)} (${count})` };
    }), source.pointer, EDITOR_WORDS.sourcePick), '#source');
    pick.addEventListener('change', () => env.setSource(pick.value));
    box.append(row(EDITOR_WORDS.sourcePick, pick));
  }
  if (source) box.append(automationView(env, source.pointer, false));
  return box;
}

/** The number of behaviours of an entry (the tab's count). */
export function behaviourCount(entry: Record<string, unknown>, model?: EntryModel): number {
  void model;
  return automationSources(entry).reduce((sum, source) => {
    const automation = (source.pointer === '/automation' ? entry.automation : undefined) ?? lookup(entry, source.pointer);
    return sum + (isObject(automation) && Array.isArray(automation.rules) ? automation.rules.length : 0);
  }, 0);
}

function lookup(entry: Record<string, unknown>, pointer: string): unknown {
  const keys = pointer.slice(1).split('/');
  let current: unknown = entry;
  for (const key of keys) current = Array.isArray(current) ? current[Number(key)] : isObject(current) ? current[key] : undefined;
  return current;
}

export { ruleOfStep };
