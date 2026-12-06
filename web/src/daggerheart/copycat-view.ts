import { el, loadingNote, openDialog } from '../core/dom';
import type { CharacterSheet } from './data';
import { copycatCost, fetchCopycatCandidates, type CopycatCandidate } from './copycat';
import { rich } from './rich';
import { sharedText } from './text-catalog';
import type { ChoiceControl, ChoiceOption } from '../core/choice';
import { gameChoice } from './game-choice';
import { cardSections, cardSubtitle, cardText } from './card-sections';

/** The card the player picks for a `borrowCard` step, from the host's list of other characters' cards of level `maxLevel` or lower. */
export async function pickCopycatCard(c: CharacterSheet, actorId: string, maxLevel: number): Promise<CopycatCandidate | undefined> {
  let picked: CopycatCandidate | undefined;
  await chooseCopycatCard(c, fetchCopycatCandidates(actorId, maxLevel), async candidate => { picked = candidate; });
  return picked;
}

/**
 * The Copycat dialog: the candidates as a searchable card picker (an unaffordable card is greyed with the Hope it needs) and the
 * copy button, which names the chosen card's cost and runs `submit`; a failed submit keeps the dialog open with its message.
 * Given a pending list, the dialog opens at once with a loading note and fills in when the list arrives (a failed download
 * shows its message, and the player cancels).
 */
export function chooseCopycatCard(c: CharacterSheet, pending: CopycatCandidate[] | Promise<CopycatCandidate[]>,
  submit: (candidate: CopycatCandidate) => Promise<void>): Promise<void> {
  return new Promise(resolve => {
    const error = el('div', { class: 'error', role: 'alert' });
    const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
    const go = el('button', { type: 'button', class: 'primary' });
    const content = el('div', {}, loadingNote(sharedText('copycat.loading'), { delayed: true }));
    let busy = false;
    let picker: ChoiceControl | undefined;
    let candidates: CopycatCandidate[] = [];
    const options = (): ChoiceOption[] => candidates.map((candidate, index) => {
      const card = candidate.card;
      const cost = copycatCost(card.level);
      return { id: String(index), label: card.name, meta: sharedText('copycat.cardHeader', { level: card.level, domain: card.domain, type: card.type }),
        description: cardSections(cardSubtitle(sharedText('copycat.from', { actor: candidate.actorName })), cardText(rich(card.text))),
        keywords: `${card.domain} ${card.type} ${card.level} ${candidate.actorName} ${(card.spells ?? []).map(spell => `${spell.name} ${spell.text}`).join(' ')}`,
        ...cost > c.hope.on && { disabled: sharedText('copycat.requires', { cost, hope: c.hope.on }) } };
    });
    const chosen = () => !picker || picker.value === '' ? undefined : candidates[Number(picker.value)];
    const paint = () => {
      const candidate = chosen();
      const cost = candidate ? copycatCost(candidate.card.level) : 0;
      go.textContent = sharedText('copycat.copy', { cost });
      go.disabled = busy || !candidate || cost > c.hope.on;
      if (picker) picker.disabled = busy;
    };
    go.addEventListener('click', async () => {
      const candidate = chosen();
      if (busy || !candidate || copycatCost(candidate.card.level) > c.hope.on) { paint(); return; }
      busy = true; cancel.disabled = true; paint(); error.textContent = '';
      try { await submit(candidate); dialog.close(); }
      catch (e) { error.textContent = (e as Error).message; }
      finally { busy = false; cancel.disabled = false; paint(); }
    });
    cancel.addEventListener('click', () => dialog.close());
    paint();
    const dialog = openDialog({ class: 'dh dh-rolldlg dh-copycat-dialog', wide: true, ariaLabel: sharedText('copycat.ariaLabel'), heading: 'h4',
      title: sharedText('copycat.title'), body: [el('p', { class: 'muted' }, sharedText('copycat.text')), content, error],
      actions: [cancel, go], cancel, primary: go, onClose: resolve });
    const fill = (list: CopycatCandidate[]) => {
      if (!dialog.open) return;
      candidates = list;
      if (candidates.length) picker = gameChoice({ label: sharedText('copycat.title'), options: options(), presentation: 'cards', search: true,
        class: 'dh-copycat-list', searchLabel: sharedText('copycat.searchPlaceholder'), noMatch: sharedText('copycat.noMatch'),
        onChange: () => { error.textContent = ''; paint(); } });
      content.replaceChildren(picker ? picker.element : el('p', { class: 'muted' }, sharedText('copycat.none')));
      paint();
      picker?.focus();
    };
    if (Array.isArray(pending)) fill(pending);
    else pending.then(fill, (e: Error) => {
      if (!dialog.open) return;
      content.replaceChildren();
      error.textContent = e.message;
    });
  });
}
