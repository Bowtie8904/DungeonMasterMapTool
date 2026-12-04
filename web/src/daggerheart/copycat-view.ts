import { el } from '../core/dom';
import type { CharacterSheet } from './data';
import { copycatCost, fetchCopycatCandidates, type CopycatCandidate } from './copycat';
import { rich } from './rich';
import { sharedText } from './text-catalog';

/** Task J3: the card the player picks for a v2 `borrowCard` step, from the host's list of other characters' cards of level `maxLevel` or lower. */
export async function pickCopycatCard(c: CharacterSheet, actorId: string, maxLevel: number): Promise<CopycatCandidate | undefined> {
  const candidates = (await fetchCopycatCandidates(actorId)).filter(candidate => candidate.card.level <= maxLevel);
  let picked: CopycatCandidate | undefined;
  await chooseCopycatCard(c, candidates, async candidate => { picked = candidate; });
  return picked;
}

export function chooseCopycatCard(c: CharacterSheet, candidates: CopycatCandidate[], submit: (candidate: CopycatCandidate) => Promise<void>): Promise<void> {
  return new Promise(resolve => {
    const dialog = el('dialog', { class: 'dh dh-rolldlg dh-copycat-dialog', ariaLabel: sharedText('copycat.ariaLabel') });
    const error = el('div', { class: 'error', role: 'alert' });
    const list = el('div', { class: 'list dh-copycat-list' });
    const search = el('input', { type: 'search', placeholder: sharedText('copycat.searchPlaceholder'), ariaLabel: sharedText('copycat.searchAria') });
    const rows: Array<{ node: HTMLElement; text: string }> = [];
    const none = el('p', { class: 'muted', hidden: true, role: 'status' }, sharedText('copycat.noMatch'));
    search.addEventListener('input', () => {
      const terms = search.value.trim().toLowerCase().split(/\s+/).filter(Boolean);
      rows.forEach(row => { row.node.hidden = !terms.every(term => row.text.includes(term)); });
      none.hidden = !candidates.length || rows.some(row => !row.node.hidden);
    });
    const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
    let busy = false;
    const buttons: HTMLButtonElement[] = [];
    const paint = () => buttons.forEach((button, index) => {
      const cost = copycatCost(candidates[index].card.level);
      button.disabled = busy || cost > c.hope.on;
      button.title = cost > c.hope.on ? sharedText('copycat.requires', { cost, hope: c.hope.on }) : '';
    });
    for (const candidate of candidates) {
      const card = candidate.card;
      const button = el('button', { type: 'button', class: 'small primary' }, sharedText('copycat.copy', { cost: copycatCost(card.level) }));
      buttons.push(button);
      button.addEventListener('click', async () => {
        if (busy || copycatCost(card.level) > c.hope.on) { paint(); return; }
        busy = true; cancel.disabled = true; paint(); error.textContent = '';
        try { await submit(candidate); dialog.close(); }
        catch (e) { error.textContent = (e as Error).message; }
        finally { busy = false; cancel.disabled = false; paint(); }
      });
      const node = el('div', { class: 'dcard' }, el('div', { class: 'hd' }, sharedText('copycat.cardHeader', { level: card.level, domain: card.domain, type: card.type })),
        el('span', { class: 'nm' }, card.name), el('p', { class: 'muted' }, sharedText('copycat.from', { actor: candidate.actorName })), rich(card.text), button);
      rows.push({ node, text: `${card.name} ${card.domain} ${card.type} ${card.level} ${card.text} ${candidate.actorName} ${(card.spells ?? []).map(spell => `${spell.name} ${spell.text}`).join(' ')}`.toLowerCase() });
      list.append(node);
    }
    list.append(none);
    if (!candidates.length) list.append(el('p', { class: 'muted' }, sharedText('copycat.none')));
    cancel.addEventListener('click', () => dialog.close());
    dialog.addEventListener('cancel', event => { if (busy) event.preventDefault(); });
    dialog.addEventListener('close', () => { dialog.remove(); resolve(); }, { once: true });
    dialog.append(el('h4', {}, sharedText('copycat.title')), el('p', { class: 'muted' }, sharedText('copycat.text')),
      search, list, error, el('div', { class: 'acts' }, cancel));
    paint();
    document.body.append(dialog);
    dialog.showModal();
  });
}
