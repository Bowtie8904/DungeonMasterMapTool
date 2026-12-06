// The chat parts of a Tag Team Roll: the compact cards of the steps the host documents in chat (`tagTeamEvent`: start,
// cancel, pick, damage, end; player chat and DM chat page, read-only, no buttons), the marks of a Tag Team roll's own card
// and the outcome badges the map panel shares with them.
import { el } from '../core/dom';
import type { TagTeam, TagTeamEvent, TagTeamParticipant } from '../protocol';
import { sharedJoin, sharedPlural, sharedText } from './text-catalog';
import { isTagTeamRoll, tagTeamChosen, tagTeamDamageTotal, tagTeamDamageType } from './tag-team-state';

/** The outcome badges of a Tag Team roll or result: With Hope / With Fear / Critical, and success or failure when known. */
export function tagTeamBadges(outcome: 'hope' | 'fear' | 'crit', success?: boolean): HTMLElement {
  return el('div', { class: 'roll-outcomes' }, el('span', { class: `roll-outcome ${outcome}` }, sharedText(`roll.outcome.${outcome}`)),
    ...success === undefined ? [] : [el('span', { class: `roll-outcome ${success ? 'success' : 'failure'}` },
      sharedText(success ? 'tagTeam.card.success' : 'tagTeam.card.failure'))]);
}

/**
 * Marks a Tag Team roll's card: adds the Tag Team Roll badge to its outcome `badges` and returns the note that its Hope and the
 * pick are on the Tag Team Roll panel on the map (nothing for another roll).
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

/** The total box of the roll cards (`.roll-total`: the small TOTAL label above the number). */
const totalBox = (total: number, ...extra: HTMLElement[]): HTMLElement =>
  el('div', { class: 'roll-total' }, el('span', {}, sharedText('chat.roll.total')), el('strong', {}, String(total)), ...extra);

/** The facts line of an event card: small pills. */
const facts = (lines: string[]): HTMLElement[] => lines.length
  ? [el('div', { class: 'tag-team-event-facts' }, ...lines.map(line => el('span', {}, line)))] : [];

/** The Hope the host granted (`hopeGained`), with the critical's Stress. */
function hopeGainedLine(event: TagTeamEvent, name: (actorId: string) => string): string[] {
  if (!event.hopeGained?.length) return [];
  const names = event.hopeGained.map(name).join(sharedJoin('tagTeam.eventCard.namesJoin'));
  return [sharedText(event.team.outcome === 'crit' ? 'tagTeam.eventCard.hopeGainedCrit' : 'tagTeam.eventCard.hopeGained', { names })];
}

/** The picked roll prominent, who picked it, the rolls not used and what the pick brings. */
function pickCard(event: TagTeamEvent, name: (actorId: string) => string): HTMLElement[] {
  const { team } = event;
  const chosen = tagTeamChosen(team);
  if (!chosen?.roll) return [];
  const outcome = team.outcome ?? chosen.roll.outcome;
  const fear = event.fearAdded ?? team.fearAdded;
  const consequence = outcome === 'fear' ? sharedPlural('tagTeam.eventCard.fear', fear ?? 0, { count: fear ?? 0 })
    : sharedText(outcome === 'crit' ? 'tagTeam.eventCard.gainHopeCrit' : 'tagTeam.eventCard.gainHope');
  return [
    el('div', { class: `tag-team-event-pick ${outcome}` },
      el('div', { class: 'tag-team-event-main' },
        el('strong', {}, sharedText('tagTeam.eventCard.picked', { name: chosen.name, label: chosen.roll.label })),
        tagTeamBadges(outcome, team.success ?? chosen.roll.success),
        el('span', { class: 'muted' }, sharedText('tagTeam.eventCard.pickedBy', { name: name(team.chosenBy ?? '') }))),
      totalBox(chosen.roll.total)),
    ...team.participants.filter(p => p !== chosen && p.roll).map(p => el('div', { class: 'tag-team-event-unused' },
      sharedText('tagTeam.eventCard.unused', { name: p.name, label: p.roll!.label, total: p.roll!.total }))),
    el('div', { class: `tag-team-event-consequence ${outcome}` }, consequence),
  ];
}

/** Only the damage: one row per damage roll and the combined total with its type. */
function damageCard(event: TagTeamEvent, name: (actorId: string) => string): HTMLElement[] {
  const { team } = event;
  const rows = team.participants.filter((p): p is TagTeamParticipant & { damage: NonNullable<TagTeamParticipant['damage']> } => !!p.damage);
  const total = event.damageTotal ?? tagTeamDamageTotal(team);
  const type = event.damageType ?? tagTeamDamageType(team);
  return [
    el('div', { class: 'tag-team-event-damage' },
      el('div', { class: 'tag-team-event-rows' }, ...rows.map(p => el('div', { class: 'tag-team-event-row' },
        el('span', {}, sharedText('tagTeam.eventCard.damageRow', { name: p.name, label: p.roll?.label ?? '' })),
        el('strong', {}, String(p.damage.total))))),
      totalBox(total, el('span', { class: `tag-team-event-type ${type}` }, sharedText(`tagTeam.card.typeName.${type}`)))),
    ...facts(hopeGainedLine(event, name)),
  ];
}

/** Fills the chat card `card` with a Tag Team Roll step the host posted; `actorId` is the acting character. */
export function tagTeamEventCard(card: HTMLElement, event: TagTeamEvent, actorId?: string): HTMLElement {
  const { team } = event;
  card.classList.add('tag-team-report', `tag-team-${event.kind}`);
  const name = (id: string) => team.participants.find(p => p.actorId === id)?.name ?? id;
  const actor = actorId && team.participants.some(p => p.actorId === actorId) ? actorId : team.initiatorId;
  const partners = team.participants.filter(p => p.actorId !== actor).map(p => p.name).join(sharedJoin('tagTeam.eventCard.partnersJoin'));
  card.append(el('div', { class: 'tag-team-banner' }, el('strong', {}, sharedText('tagTeam.eventCard.banner')), el('span', {}, tagTeamNames(team))));
  const hope = event.hopeSpent ?? team.hopeSpent;
  switch (event.kind) {
    case 'start':
      card.append(el('div', { class: 'tag-team-event-line' }, sharedText('tagTeam.eventCard.start', { name: name(actor), partners })),
        ...facts([hope ? sharedText('tagTeam.eventCard.hopeSpent', { hope }) : sharedText('tagTeam.eventCard.free'),
          ...team.way.name ? [sharedText('tagTeam.eventCard.way', { way: team.way.name })] : []]));
      break;
    case 'cancel':
      card.append(el('div', { class: 'tag-team-event-line' }, sharedText('tagTeam.eventCard.cancel', { name: name(actor), partners })),
        ...facts(hope ? [sharedText('tagTeam.eventCard.hopeRefunded', { hope })] : []));
      break;
    case 'pick':
      card.append(...pickCard(event, name));
      break;
    case 'damage':
      card.append(...damageCard(event, name));
      break;
    case 'end':
      card.append(el('div', { class: 'tag-team-event-line' }, sharedText('tagTeam.eventCard.end')), ...facts(hopeGainedLine(event, name)));
      break;
  }
  return card;
}
