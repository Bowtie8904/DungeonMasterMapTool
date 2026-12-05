import { el, openDialog } from '../core/dom';
import { TRAIT_ORDER, TraitName } from './data';
import type { BeastformChoice } from './druid';
import { sharedPlural, sharedText } from './text-catalog';
import { choiceField, type ChoiceControl, type ChoiceOption } from '../core/choice';
import { cardChips, cardFeatures, cardSections, cardSubtitle, cardTags, cardText, type CardChip } from './card-sections';
import { gameChoice } from './game-choice';

/** A transformation form as the form dialog shows it: the `form` step. */
export interface FormView {
  name: string;
  tier: number;
  examples?: string;
  trait?: string;
  bonus?: number;
  evasion?: number;
  damage?: string;
  range?: string;
  advantages?: string[];
  features?: Array<{ name: string; text: string }>;
  evolved?: { maxTier: number };
  hybrid?: { count: number; maxTier: number; advantages: number; features: number; stress: number };
}

export interface FormDialogOptions {
  /** Every form of the family; the dialog lists those of at most `tier` and offers the others as parts of evolved and hybrid forms. */
  forms: readonly FormView[];
  tier: number;
  evolution: boolean;
  /** The family's name in the dialog ("Beastform"). */
  label: string;
}

/** A form's advantages and features across the parts of a hybrid, each once. */
function parts(forms: readonly FormView[], categories: readonly string[]): { advantages: string[]; features: Array<{ name: string; text: string }> } {
  const chosen = forms.filter(form => categories.includes(form.name));
  return {
    advantages: [...new Set(chosen.flatMap(form => form.advantages ?? []))],
    features: [...new Map(chosen.flatMap(form => form.features ?? []).map(feature => [feature.name, feature])).values()],
  };
}

/** A form's stat chips: its tier, then (for a form with stats) its trait bonus, Evasion bonus and attack. */
function formChips(form: FormView): CardChip[] {
  const tier: CardChip = { label: sharedText('formDialog.tier', { tier: form.tier }) };
  if (form.trait === undefined) return [tier];
  return [tier, { label: form.trait, value: sharedText('formDialog.chip.bonus', { bonus: form.bonus }) },
    { label: sharedText('formDialog.chip.evasion'), value: sharedText('formDialog.chip.bonus', { bonus: form.evasion }) },
    { label: sharedText('formDialog.chip.attack', { range: form.range ?? sharedText('formDialog.meleeRange'), damage: form.damage }) }];
}

/** A form as a card of the form picker: its examples, stat chips, advantages and features. */
function formOption(form: FormView): ChoiceOption {
  const description = cardSections(!!form.examples && cardSubtitle(form.examples), cardChips(formChips(form)),
    !!form.advantages?.length && cardTags(sharedText('formDialog.advantagesHeading'), form.advantages), ...cardFeatures(form.features ?? []));
  return { id: form.name, label: form.name, group: String(form.tier), description };
}

/** A picker of forms, with their tiers as the group filter. */
function formPicker(label: string, forms: readonly FormView[], onChange?: () => void, max = 1): ChoiceControl {
  const tiers = [...new Set(forms.map(form => form.tier))].sort((a, b) => a - b);
  return gameChoice({ label, options: forms.map(formOption), max, presentation: 'cards', onChange,
    value: max === 1 && forms.length ? [forms[0].name] : [], groups: tiers.map(tier => ({ id: String(tier), label: sharedText('formDialog.tier', { tier }) })) });
}

/** The hybrid form's parts: `h.count` ordinary forms, then advantages and features of the chosen ones. */
function hybridParts(catalog: readonly FormView[], h: NonNullable<FormView['hybrid']>, details: HTMLElement): () => Omit<BeastformChoice, 'form'> {
  const holder = el('div');
  let advantages: ChoiceControl | undefined;
  let features: ChoiceControl | undefined;
  const refresh = () => {
    const available = parts(catalog, categories.values);
    advantages = gameChoice({ label: sharedPlural('formDialog.chooseAdvantages', h.advantages, { count: h.advantages }), max: Math.max(1, h.advantages), min: 0,
      options: available.advantages.map(name => ({ id: name, label: name })), value: advantages?.values ?? [] });
    features = gameChoice({ label: sharedPlural('formDialog.chooseFeatures', h.features, { count: h.features }), max: Math.max(1, h.features), min: 0,
      options: available.features.map(f => ({ id: f.name, label: f.name, description: cardSections(cardText(f.text)) })), value: features?.values ?? [],
      presentation: 'cards', class: 'dh-feature-cards' });
    holder.replaceChildren(choiceField(el('h4', {}, sharedPlural('formDialog.chooseAdvantages', h.advantages, { count: h.advantages })), advantages),
      choiceField(el('h4', {}, sharedPlural('formDialog.chooseFeatures', h.features, { count: h.features })), features));
  };
  const categories = formPicker(sharedPlural('formDialog.chooseCategories', h.count, { count: h.count, stress: h.stress }),
    catalog.filter(f => f.tier <= h.maxTier && !f.evolved && !f.hybrid), () => refresh(), Math.max(1, h.count));
  details.append(choiceField(el('p', {}, sharedPlural('formDialog.chooseCategories', h.count, { count: h.count, stress: h.stress })), categories), holder);
  refresh();
  return () => ({ categories: categories.values, advantages: advantages!.values, features: features!.values });
}

/**
 * The form dialog (Beastform). `submit` receives the choice and may throw to show its message and keep the dialog open;
 * `cancel` runs when the player closes the dialog without a choice.
 */
export function chooseForm(options: FormDialogOptions, submit: (choice: BeastformChoice) => void, cancel?: () => void): void {
  const { forms: catalog, evolution, label } = options;
  const details = el('div');
  const select = formPicker(sharedText('formDialog.categoryAria', { label }), catalog.filter(f => f.tier <= options.tier), () => update());
  const trait = gameChoice({ label: sharedText('formDialog.traitAria'), options: TRAIT_ORDER.map(name => ({ id: name, label: name })), value: [TRAIT_ORDER[0]] });
  const error = el('div', { class: 'error', role: 'alert' });
  const go = el('button', { type: 'button', class: 'primary' }, sharedText('formDialog.transform'));
  const close = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  let chosen = false;
  let selection: () => BeastformChoice = () => ({ form: select.value });
  const update = () => {
    const form = catalog.find(f => f.name === select.value)!;
    details.replaceChildren();
    const choice: BeastformChoice = { form: form.name };
    if (form.evolved) {
      const base = formPicker(sharedText('formDialog.baseCategory'), catalog.filter(f => f.tier <= form.evolved!.maxTier && !f.evolved && !f.hybrid));
      details.append(choiceField(sharedText('formDialog.baseCategory'), base));
      selection = () => ({ ...choice, base: base.value });
    } else if (form.hybrid) {
      const hybrid = hybridParts(catalog, form.hybrid, details);
      selection = () => ({ ...choice, ...hybrid() });
    } else selection = () => choice;
  };
  close.addEventListener('click', () => dialog.close());
  go.addEventListener('click', () => {
    try { submit({ ...selection(), ...(evolution ? { trait: trait.value as TraitName } : {}) }); chosen = true; dialog.close(); }
    catch (e) { error.textContent = (e as Error).message; }
  });
  update();
  const dialog = openDialog({ class: 'dh dh-rolldlg dh-option-rolldlg dh-form-dialog', wide: true, ariaLabel: sharedText('formDialog.ariaLabel', { label }), heading: 'h4',
    title: evolution ? sharedText('formDialog.evolution') : label,
    body: [el('div', { class: 'dh-roll-options' }, select.element, details), ...(evolution ? [choiceField(sharedText('formDialog.evolutionTrait'), trait)] : []), error],
    actions: [close, go], cancel: close, primary: go, onClose: () => { if (!chosen) cancel?.(); } });
  select.focus();
}

/**
 * The dialog of a `transform` step. It checks the choice as the step composes it (`check` throws the message to show) and
 * keeps the dialog open on a problem; it resolves undefined when the player cancels.
 */
export function formDialog(options: FormDialogOptions, check: (choice: BeastformChoice) => void): Promise<BeastformChoice | undefined> {
  return new Promise(resolve => chooseForm(options, choice => { check(choice); resolve(choice); }, () => resolve(undefined)));
}
