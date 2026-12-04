import { button, el, openDialog } from './core/dom';

export interface ActorChoice { id: string; name: string }

/** Asks which of the player's actors should receive something. A single candidate is chosen without asking. */
export async function pickActor(actors: ActorChoice[], title: string, confirm: string, alwaysAsk = false): Promise<ActorChoice | null> {
  if (actors.length === 1 && !alwaysAsk) return actors[0];
  if (!actors.length) return null;
  return new Promise<ActorChoice | null>((resolve) => {
    const select = el('select', {}, ...actors.map((a) => el('option', { value: a.id }, a.name)));
    select.setAttribute('aria-label', 'Receiving character');
    let selected: ActorChoice | null = null;
    const cancel = button('Cancel', () => dialog.close());
    const ok = button(confirm, () => { selected = actors.find((a) => a.id === select.value) ?? null; dialog.close(); }, { class: 'primary' });
    const dialog = openDialog({ class: 'inventory-picker', title, body: [select], actions: [cancel, ok], actionsClass: 'row',
      onClose: () => resolve(selected) });
  });
}
