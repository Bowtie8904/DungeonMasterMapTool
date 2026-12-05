// The chat parts of a Tag Team Roll: the summary card the host posts when a Tag Team finishes or ends (player chat and DM
// chat page, read-only), and the outcome badges the map panel shares with it.
import { el } from '../core/dom';
import type { TagTeam, TagTeamParticipant, TagTeamSummary } from '../protocol';
import { sharedJoin, sharedText } from './text-catalog';
import { isTagTeamRoll, tagTeamChosen, tagTeamDamageTotal, tagTeamDamageType } from './tag-team-state';

/** The outcome badges of a Tag Team roll or result: With Hope / With Fear / Critical, and success or failure when known. */
export function tagTeamBadges(outcome: 'hope' | 'fear' | 'crit', success?: boolean): HTMLElement {
  return el('div', { class: 'roll-outcomes' }, el('span', { class: `roll-outcome ${outcome}` }, sharedText(`roll.outcome.${outcome}`)),
    ...success === undefined ? [] : [el('span', { class: `roll-outcome ${success ? 'success' : 'failure'}` },
      sharedText(success ? 'tagTeam.card.success' : 'tagTeam.card.failure'))]);
}

/**
 * Marks a Tag Team roll's card: adds the Tag Team badge to its outcome `badges` and returns the note that its Hope and the pick
 * are on the Tag Team panel on the map (nothing for another roll).
 */
export function tagTeamRollMarks(m: { source?: string }, badges: HTMLElement): HTMLElement[] {
  if (!isTagTeamRoll(m)) return [];
  badges.append(el('span', { class: 'roll-outcome tag-team' }, sharedText('tagTeam.card.badge')));
  return [el('p', { class: 'roll-tag-team-note' }, sharedText('tagTeam.card.note'))];
}

/** The participants' names, joined for a heading ("Ari + Bex"). */
export const tagTeamNames = (team: TagTeam): string => team.participants.map(p => p.name).join(sharedJoin('tagTeam.card.namesJoin'));

/** The short damage type tag of a damage row. */
export const damageTypeTag = (type: 'physical' | 'magic'): HTMLElement =>
  el('span', { class: `tag-team-type ${type}` }, sharedText(`tagTeam.card.type.${type}`));

/** The damage rows of the attackers whose damage is in, with the combined total. */
function damageRows(team: TagTeamSummary): HTMLElement[] {
  const rows = team.participants.filter((p): p is TagTeamParticipant & { damage: NonNullable<TagTeamParticipant['damage']> } => !!p.damage);
  if (!rows.length) return [];
  const total = team.damageTotal ?? tagTeamDamageTotal(team);
  return [el('div', { class: 'tag-team-damage' },
    ...rows.map(p => el('div', { class: 'tag-team-damage-row' },
      el('span', {}, sharedText('tagTeam.summaryCard.damageRow', { name: p.name, label: p.roll?.label ?? '' })), damageTypeTag(p.damage.type),
      el('strong', {}, String(p.damage.total)))),
    el('div', { class: 'tag-team-damage-row total' },
      el('span', {}, sharedText('tagTeam.summaryCard.damageTotal', { total, type: sharedText(`tagTeam.card.typeName.${tagTeamDamageType(team)}`) })),
      el('strong', {}, String(total))))];
}

/** Fills the chat card `card` with the summary of a finished or ended Tag Team. */
export function tagTeamSummaryCard(card: HTMLElement, team: TagTeamSummary): HTMLElement {
  card.classList.add('tag-team-report');
  const name = (actorId: string) => team.participants.find(p => p.actorId === actorId)?.name ?? actorId;
  const chosen = tagTeamChosen(team);
  card.append(el('div', { class: 'tag-team-banner' }, el('strong', {}, sharedText('tagTeam.summaryCard.banner')), el('span', {}, tagTeamNames(team))));
  if (chosen?.roll) {
    card.append(el('div', { class: `tag-team-result ${team.outcome ?? chosen.roll.outcome}` }, el('strong', { class: 'tag-team-total' }, String(chosen.roll.total)),
      el('div', {}, tagTeamBadges(team.outcome ?? chosen.roll.outcome, team.success ?? chosen.roll.success),
        el('div', { class: 'muted' }, sharedText('tagTeam.summaryCard.chosen', { name: chosen.name, label: chosen.roll.label })))));
    for (const other of team.participants) if (other !== chosen && other.roll) card.append(el('div', { class: 'muted' },
      sharedText('tagTeam.summaryCard.unused', { name: other.name, label: other.roll.label, total: other.roll.total })));
  }
  card.append(...damageRows(team));
  const crit = team.outcome === 'crit';
  const lines = [
    ...team.hopeSpent ? [sharedText('tagTeam.summaryCard.hopeSpent', { name: name(team.initiatorId), hope: team.hopeSpent })] : [],
    ...team.way.name ? [sharedText('tagTeam.summaryCard.way', { way: team.way.name })] : [],
    ...team.hopeGained.length ? [sharedText(crit ? 'tagTeam.summaryCard.hopeGainedCrit' : 'tagTeam.summaryCard.hopeGained',
      { names: team.hopeGained.map(name).join(sharedJoin('tagTeam.summaryCard.namesJoin')) })] : [],
    ...team.fearAdded ? [sharedText('tagTeam.summaryCard.fearAdded', { count: team.fearAdded })] : [],
    ...team.ended ? [sharedText('tagTeam.summaryCard.ended')] : [],
  ];
  if (lines.length) card.append(el('div', { class: 'tag-team-facts muted' }, lines.join(sharedJoin('tagTeam.summaryCard.factsJoin'))));
  return card;
}
