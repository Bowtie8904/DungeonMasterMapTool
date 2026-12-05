import { el, openDialog } from '../core/dom';
import { CompendiumEntry, fetchCompendiumCategory } from './compendium';
import { ancestryFeatureChoices } from './rules';
import { rich } from './rich';
import { sharedJoin, sharedText } from './text-catalog';
import { choiceField, type ChoiceOption } from '../core/choice';
import { gameChoice } from './game-choice';

export interface AncestryChoice { ancestry: string; feature: string }

/**
 * The ancestry feature a downtime move or transformation keeps, as a card picker of the ancestry's features (each with its
 * text); with `allowAncestry` an ancestry picker comes first. `choice` holds the answer and `change` runs after each change.
 */
export function ancestryPicker(entries: CompendiumEntry[], choice: AncestryChoice, change: () => void, allowAncestry = false, excludeFeature?: string): HTMLElement {
  const featureOptions = (): ChoiceOption[] => {
    const features = ancestryFeatureChoices(entries, choice.ancestry).filter((f) => f.name !== excludeFeature);
    if (!features.some((f) => f.name === choice.feature)) choice.feature = '';
    return features.map((f) => ({ id: f.name, label: f.name, description: rich(f.text) }));
  };
  const feature = gameChoice({ label: sharedText('ancestryChoice.featureAria'), options: featureOptions(), value: [choice.feature], presentation: 'cards',
    onChange: ([id]) => { choice.feature = id ?? ''; change(); } });
  const ancestry = gameChoice({ label: sharedText('ancestryChoice.ancestryAria'), value: [choice.ancestry], presentation: 'cards',
    options: entries.map((e) => ({ id: e.name, label: e.name,
      ...e.features?.length && { meta: e.features.map((f) => f.name).join(sharedJoin('ancestryChoice.featuresJoin')) } })),
    onChange: ([id]) => { choice.ancestry = id ?? ''; choice.feature = ''; feature.setOptions(featureOptions(), []); change(); } });
  return el('div', { class: 'dh-ancestry-choice' }, ...(allowAncestry ? [choiceField(sharedText('ancestryChoice.ancestryLabel'), ancestry)] : []),
    choiceField(sharedText('ancestryChoice.featureLabel'), feature));
}

export async function chooseAncestryFeature(host: HTMLElement, ancestry: string, allowAncestry: boolean, currentFeature?: string): Promise<{ choice: AncestryChoice; entries: CompendiumEntry[] } | null> {
  const { entries } = await fetchCompendiumCategory('ancestries');
  return new Promise((resolve) => {
    const choice = { ancestry: allowAncestry ? '' : ancestry, feature: '' };
    const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
    const go = el('button', { type: 'button', class: 'primary' }, sharedText('ancestryChoice.choose'));
    go.disabled = true;
    cancel.addEventListener('click', () => dialog.close());
    go.addEventListener('click', () => {
      if (!ancestryFeatureChoices(entries, choice.ancestry).some((f) => f.name === choice.feature)) return;
      resolve({ choice, entries });
      dialog.close();
    });
    const dialog = openDialog({ class: 'dh dh-rolldlg dh-option-rolldlg', wide: true, owner: host.ownerDocument, heading: 'h4',
      title: sharedText(allowAncestry ? 'ancestryChoice.title.changeShape' : 'ancestryChoice.title.skinDeep'),
      body: [el('div', { class: 'dh-roll-options' }, ancestryPicker(entries, choice, () => { go.disabled = !choice.feature; }, allowAncestry, allowAncestry ? undefined : currentFeature))],
      actions: [cancel, go], cancel, primary: go, onClose: () => resolve(null) });
  });
}
