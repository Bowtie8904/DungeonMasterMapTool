import { el } from '../login';
import { CharacterSheet, TRAIT_ORDER, TraitName, tierOf } from './data';
import { BeastformChoice, beastformCatalog } from './druid';

/**
 * A transformation form as the form dialog shows it: v1 `BeastformDef` and the v2 `form` step (task J1) both have this shape, so the
 * same dialog serves a v1 Beastform action and a v2 `transform` step.
 */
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

/** A form's advantages and features across the parts of a hybrid, each once (v1 `beastformParts`). */
function parts(forms: readonly FormView[], categories: readonly string[]): { advantages: string[]; features: Array<{ name: string; text: string }> } {
  const chosen = forms.filter(form => categories.includes(form.name));
  return {
    advantages: [...new Set(chosen.flatMap(form => form.advantages ?? []))],
    features: [...new Map(chosen.flatMap(form => form.features ?? []).map(feature => [feature.name, feature])).values()],
  };
}

/**
 * The form dialog (v1's Beastform dialog). `submit` receives the choice and may throw to show its message and keep the dialog open;
 * `cancel` runs when the player closes the dialog without a choice.
 */
export function chooseForm(options: FormDialogOptions, submit: (choice: BeastformChoice) => void, cancel?: () => void): void {
  const { forms: catalog, evolution, label } = options;
  const dialog = el('dialog', { class: 'dh dh-rolldlg dh-option-rolldlg', ariaLabel: `Choose ${label}` });
  const select = el('select', { ariaLabel: `${label} category` }, ...catalog.filter(f => f.tier <= options.tier)
    .map(f => el('option', { value: f.name }, `Tier ${f.tier}: ${f.name}`)));
  const trait = el('select', { ariaLabel: 'Evolution trait' }, ...TRAIT_ORDER.map(name => el('option', { value: name }, name)));
  const details = el('div', { class: 'dh-roll-options' });
  const error = el('div', { class: 'error', role: 'alert' });
  const go = el('button', { type: 'button', class: 'primary' }, 'Transform');
  const close = el('button', { type: 'button' }, 'Cancel');
  let chosen = false;
  let selection: () => BeastformChoice = () => ({ form: select.value });
  const update = () => {
    const form = catalog.find(f => f.name === select.value)!;
    details.replaceChildren(el('p', { class: 'muted' }, form.examples ?? form.name));
    const choice: BeastformChoice = { form: form.name };
    if (form.evolved) {
      const base = el('select', { ariaLabel: 'Base category' }, ...catalog.filter(f => f.tier <= form.evolved!.maxTier && !f.evolved && !f.hybrid)
        .map(f => el('option', { value: f.name }, f.name)));
      details.append(el('label', {}, 'Base category', base));
      selection = () => ({ ...choice, base: base.value });
    } else if (form.hybrid) {
      const h = form.hybrid;
      const holder = el('div');
      const categories = catalog.filter(f => f.tier <= h.maxTier && !f.evolved && !f.hybrid).map(f => {
        const box = el('input', { type: 'checkbox' });
        return { name: f.name, box, node: el('label', { class: 'dh-roll-option' }, box, f.name) };
      });
      let advantages: Array<{ name: string; box: HTMLInputElement }> = [];
      let features: Array<{ name: string; box: HTMLInputElement }> = [];
      const refresh = () => {
        const available = parts(catalog, categories.filter(x => x.box.checked).map(x => x.name));
        const checked = new Set([...advantages, ...features].filter(x => x.box.checked).map(x => x.name));
        const advantageNodes = available.advantages.map(name => {
          const box = el('input', { type: 'checkbox', checked: checked.has(name) });
          return { name, box, node: el('label', { class: 'dh-roll-option' }, box, name) };
        });
        const featureNodes = available.features.map(f => {
          const box = el('input', { type: 'checkbox', checked: checked.has(f.name) });
          return { name: f.name, box, node: el('label', { class: 'dh-roll-option' }, box, `${f.name}: ${f.text}`) };
        });
        advantages = advantageNodes; features = featureNodes;
        holder.replaceChildren(el('h4', {}, `Choose ${h.advantages} advantages`), ...advantageNodes.map(x => x.node),
          el('h4', {}, `Choose ${h.features} features`), ...featureNodes.map(x => x.node));
      };
      categories.forEach(x => x.box.addEventListener('change', refresh));
      details.append(el('p', {}, `Choose ${h.count} categories; mark ${h.stress} additional Stress.`),
        ...categories.map(x => x.node), holder);
      refresh();
      selection = () => ({ ...choice, categories: categories.filter(x => x.box.checked).map(x => x.name),
        advantages: advantages.filter(x => x.box.checked).map(x => x.name), features: features.filter(x => x.box.checked).map(x => x.name) });
    } else {
      details.append(el('p', {}, `${form.trait} +${form.bonus} | Evasion +${form.evasion} | ${form.range ?? 'Melee'} ${form.damage} physical`),
        el('p', {}, `Advantages: ${(form.advantages ?? []).join(', ')}`),
        ...(form.features ?? []).map(f => el('p', {}, `${f.name}: ${f.text}`)));
      selection = () => choice;
    }
  };
  select.addEventListener('change', update);
  close.addEventListener('click', () => dialog.close());
  go.addEventListener('click', () => {
    try { submit({ ...selection(), ...(evolution ? { trait: trait.value as TraitName } : {}) }); chosen = true; dialog.close(); }
    catch (e) { error.textContent = (e as Error).message; }
  });
  dialog.addEventListener('close', () => { dialog.remove(); if (!chosen) cancel?.(); }, { once: true });
  dialog.append(el('h4', {}, evolution ? 'Evolution' : label), select, details,
    ...(evolution ? [el('label', {}, 'Evolution: raise one trait by +1', trait)] : []),
    error, el('div', { class: 'acts' }, close, go));
  document.body.append(dialog);
  update();
  dialog.showModal();
}

export function chooseBeastform(c: CharacterSheet, evolution: boolean, submit: (choice: BeastformChoice) => void): void {
  chooseForm({ forms: beastformCatalog(c), tier: tierOf(c.level), evolution, label: 'Beastform' }, submit);
}

/**
 * Task J1: the dialog of a v2 `transform` step. It checks the choice as the step composes it (`check` throws v1's message) and keeps
 * the dialog open on a problem, as v1's dialog does; it resolves undefined when the player cancels.
 */
export function formDialog(options: FormDialogOptions, check: (choice: BeastformChoice) => void): Promise<BeastformChoice | undefined> {
  return new Promise(resolve => chooseForm(options, choice => { check(choice); resolve(choice); }, () => resolve(undefined)));
}
