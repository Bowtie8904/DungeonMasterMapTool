import { CANCEL_LABEL, button, openDialog } from './core/dom';
import { choice, type ChoicePortrait } from './core/choice';
import { icon } from './icons';

/**
 * A character of the player offered by {@link pickActor}, with its portrait when it has one; `party` marks the campaign's
 * party inventory (the DM compendium's first target), shown with the chest icon.
 */
export interface ActorChoice { id: string; name: string; artwork?: string; party?: boolean }

/** The chest icon in a portrait circle, sized and stroked like the icon buttons. */
function chestPortrait(): Node {
  const svg = icon('chest');
  for (const [name, value] of [['width', '18'], ['height', '18'], ['fill', 'none'], ['stroke', 'currentColor'], ['stroke-width', '1.65'],
    ['stroke-linecap', 'round'], ['stroke-linejoin', 'round']]) svg.setAttribute(name, value);
  return svg;
}

function portraitOf(actor: ActorChoice): ChoicePortrait {
  return actor.party ? { icon: chestPortrait } : actor.artwork ? { image: actor.artwork } : {};
}

/** The picker's accessible name (UI chrome: the receiving character of a compendium entry or chat card). */
const PICKER_LABEL = 'Receiving character';

/**
 * Asks which of the player's actors should receive something, as a character picker (portrait and name) starting on the first
 * actor. A single candidate is chosen without asking unless `alwaysAsk`.
 */
export async function pickActor(actors: ActorChoice[], title: string, confirm: string, alwaysAsk = false): Promise<ActorChoice | null> {
  if (actors.length === 1 && !alwaysAsk) return actors[0];
  if (!actors.length) return null;
  return new Promise<ActorChoice | null>((resolve) => {
    let selected: ActorChoice | null = null;
    const picker = choice({ label: PICKER_LABEL, presentation: 'portraits', value: [actors[0].id],
      options: actors.map(actor => ({ id: actor.id, label: actor.name, portrait: portraitOf(actor) })) });
    const cancel = button(CANCEL_LABEL, () => dialog.close());
    const ok = button(confirm, () => { selected = actors.find((a) => a.id === picker.value) ?? null; dialog.close(); }, { class: 'primary' });
    const dialog = openDialog({ class: 'inventory-picker', title, body: [picker.element], actions: [cancel, ok], cancel,
      primary: ok, onClose: () => resolve(selected) });
    picker.focus();
  });
}
