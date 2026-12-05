import { CANCEL_LABEL, button, openDialog } from './core/dom';
import { choice } from './core/choice';

/** A character of the player offered by {@link pickActor}, with its portrait when it has one. */
export interface ActorChoice { id: string; name: string; artwork?: string }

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
      options: actors.map(actor => ({ id: actor.id, label: actor.name, portrait: actor.artwork ? { image: actor.artwork } : {} })) });
    const cancel = button(CANCEL_LABEL, () => dialog.close());
    const ok = button(confirm, () => { selected = actors.find((a) => a.id === picker.value) ?? null; dialog.close(); }, { class: 'primary' });
    const dialog = openDialog({ class: 'inventory-picker', title, body: [picker.element], actions: [cancel, ok], cancel,
      primary: ok, onClose: () => resolve(selected) });
    picker.focus();
  });
}
