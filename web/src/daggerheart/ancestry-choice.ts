import { el } from '../core/dom';
import { CompendiumEntry, fetchCompendiumCategory } from './compendium';
import { ancestryFeatureChoices } from './rules';
import { rich } from './rich';
import { isKey } from '../keys';
import { sharedText } from './text-catalog';

export interface AncestryChoice { ancestry: string; feature: string }

export function ancestryPicker(entries: CompendiumEntry[], choice: AncestryChoice, change: () => void, allowAncestry = false, excludeFeature?: string): HTMLElement {
  const box = el('div', {});
  const draw = () => {
    const features = ancestryFeatureChoices(entries, choice.ancestry).filter((f) => f.name !== excludeFeature);
    if (!features.some((f) => f.name === choice.feature)) choice.feature = '';
    const select = el('select', { ariaLabel: sharedText('ancestryChoice.featureAria') }, el('option', { value: '' }, sharedText('ancestryChoice.chooseFeature')),
      ...features.map((f) => el('option', { value: f.name }, f.name)));
    select.value = choice.feature;
    select.addEventListener('change', () => { choice.feature = select.value; draw(); change(); });
    const ancestry = el('select', { ariaLabel: sharedText('ancestryChoice.ancestryAria') }, el('option', { value: '' }, sharedText('ancestryChoice.chooseAncestry')),
      ...entries.map((e) => el('option', { value: e.name }, e.name)));
    ancestry.value = choice.ancestry;
    ancestry.addEventListener('change', () => { choice.ancestry = ancestry.value; choice.feature = ''; draw(); change(); });
    box.replaceChildren(...(allowAncestry ? [el('label', {}, sharedText('ancestryChoice.ancestryLabel'), ancestry)] : []),
      el('label', {}, sharedText('ancestryChoice.featureLabel'), select),
      ...features.filter((f) => f.name === choice.feature).map((f) => rich(f.text)));
  };
  draw();
  return box;
}

export async function chooseAncestryFeature(host: HTMLElement, ancestry: string, allowAncestry: boolean, currentFeature?: string): Promise<{ choice: AncestryChoice; entries: CompendiumEntry[] } | null> {
  const { entries } = await fetchCompendiumCategory('ancestries');
  return new Promise((resolve) => {
    const choice = { ancestry: allowAncestry ? '' : ancestry, feature: '' };
    const dialog = el('dialog', { class: 'dh dh-rolldlg dh-option-rolldlg' });
    const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
    const go = el('button', { type: 'button', class: 'primary' }, sharedText('ancestryChoice.choose'));
    go.disabled = true;
    cancel.addEventListener('click', () => dialog.close());
    go.addEventListener('click', () => {
      if (!ancestryFeatureChoices(entries, choice.ancestry).some((f) => f.name === choice.feature)) return;
      resolve({ choice, entries });
      dialog.close();
    });
    dialog.addEventListener('close', () => { resolve(null); dialog.remove(); }, { once: true });
    dialog.addEventListener('keydown', (event) => { if (isKey(event, 'Escape')) event.stopPropagation(); });
    dialog.append(el('h4', {}, sharedText(allowAncestry ? 'ancestryChoice.title.changeShape' : 'ancestryChoice.title.skinDeep')),
      el('div', { class: 'dh-roll-options' }, ancestryPicker(entries, choice, () => { go.disabled = !choice.feature; }, allowAncestry, allowAncestry ? undefined : currentFeature)), el('div', { class: 'acts' }, cancel, go));
    host.ownerDocument.body.append(dialog);
    dialog.showModal();
  });
}
