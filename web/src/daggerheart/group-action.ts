// Group Action Rolls in the browser: how a lead or support roll is recognised, the marks on their chat cards, the live group
// actions (map state `groupActions`) the chat prompt reads, and the buttons the chat prompt and the map panel share. Every roll uses
// the trait the GM requested and opens at once, with no host round trip: the support roll is a reaction roll tagged
// `groupSupport:<id>`, the leader's lead roll an action roll tagged `groupLead:<id>` with one breakdown entry per judged supporter.
// Only taking and giving up the lead go to the host first.
import { groupAction, type GroupActionRequest } from '../api';
import { el } from '../core/dom';
import type { Actor, GroupAction, RollContribution } from '../protocol';
import { sharedText } from './text-catalog';
import { signed } from '../core/util/format';
import type { SheetBus } from './sheet/sheet-bus';

/** The parts of a player's open sheet the buttons use (a `RollButtonSheet`; not imported, so the chat imports stay acyclic). */
export interface GroupActionSheet { bus: SheetBus }

/** The tags of a support and a lead roll (`groupSupport:<group id>`, `groupLead:<group id>`). */
export const GROUP_SUPPORT_TAG = 'groupSupport:';
export const GROUP_LEAD_TAG = 'groupLead:';
const SUPPORT = /^groupSupport:[a-z0-9]+$/;
const LEAD = /^groupLead:[a-z0-9]+$/;

const tags = (m: { source?: string }): string[] => (m.source ?? '').split(',');
export const isGroupLeadRoll = (m: { source?: string }): boolean => !tags(m).includes('reaction') && tags(m).some(tag => LEAD.test(tag));
export const isGroupSupportRoll = (m: { source?: string }): boolean => tags(m).includes('reaction') && tags(m).some(tag => SUPPORT.test(tag));

/** Adds the Group action or Group support badge to a roll card's outcome `badges`. */
export function groupRollMarks(m: { source?: string }, badges: HTMLElement): void {
  const key = isGroupLeadRoll(m) ? 'groupAction.card.leadBadge' : isGroupSupportRoll(m) ? 'groupAction.card.supportBadge' : undefined;
  if (key) badges.append(el('span', { class: 'roll-outcome group-action' }, sharedText(key)));
}

let live: readonly GroupAction[] = [];
/** The App shell keeps the live group actions here (map state `groupActions`); the chat prompt and the lead roll read them. */
export function setLiveGroupActions(groups: readonly GroupAction[] | undefined): void {
  live = groups ?? [];
}
export const liveGroupAction = (id: string): GroupAction | undefined => live.find(group => group.id === id);

/** The lead roll's bonus: +1 per succeeded and -1 per failed support roll (open results count nothing). */
export const groupBonus = (group: GroupAction): number =>
  group.supporters.reduce((sum, s) => sum + (s.success === undefined ? 0 : s.success ? 1 : -1), 0);

/** The lead roll's breakdown entries: one per judged supporter, +1 or -1. */
export function leadContributions(group: GroupAction): RollContribution[] {
  return group.supporters.flatMap(s => s.success === undefined ? []
    : [{ label: sharedText('groupAction.lead.contribution', { name: s.name }), expression: s.success ? '1' : '-1' }]);
}

/** What the buttons need: the player's characters, their sheets and the host request. */
export interface GroupActionButtonHost {
  /** The player's own active characters. */
  ownActors(): Actor[];
  sheet(actorId: string): Promise<GroupActionSheet | undefined>;
  toast(message: string): void;
  /** The host request (the real one unless a test replaces it). */
  send?: (body: GroupActionRequest) => Promise<void>;
}

/**
 * The buttons of the player's characters in `group`: for each character that neither supports nor leads, Support and, while nobody
 * leads, Lead; for the player's leader, Roll lead (the requested trait with the current bonus) and Step down. A player with several
 * characters gets the Support and Lead buttons per character, named.
 */
export function groupActionButtons(group: GroupAction, host: GroupActionButtonHost): HTMLButtonElement[] {
  const own = host.ownActors();
  const named = own.length > 1;
  const leader = group.leader;
  const buttons: HTMLButtonElement[] = [];
  if (leader && own.some(actor => actor.id === leader.actorId)) {
    const roll = el('button', { type: 'button', class: 'small primary' },
      sharedText('groupAction.panel.rollLead', { trait: group.trait, modifier: signed(groupBonus(group)) }));
    roll.addEventListener('click', () => { void leadRoll(group, leader.actorId, host); });
    buttons.push(roll, request(sharedText('groupAction.panel.stepDown'), { actorId: leader.actorId, groupId: group.id, action: 'stepDown' }, host));
  }
  for (const actor of own) {
    if (actor.id === leader?.actorId || group.supporters.some(s => s.actorId === actor.id)) continue;
    const support = el('button', { type: 'button', class: 'small' },
      named ? sharedText('groupAction.panel.supportNamed', { name: actor.name }) : sharedText('groupAction.panel.support'));
    support.addEventListener('click', () => { void supportRoll(group, actor.id, host); });
    buttons.push(support);
    if (!leader) buttons.push(request(named ? sharedText('groupAction.panel.leadNamed', { name: actor.name }) : sharedText('groupAction.panel.lead'),
      { actorId: actor.id, groupId: group.id, action: 'lead' }, host));
  }
  return buttons;
}

/** A button that sends `body` to the host (taking or giving up the lead). */
function request(label: string, body: GroupActionRequest, host: GroupActionButtonHost): HTMLButtonElement {
  const button = el('button', { type: 'button', class: 'small' }, label);
  button.addEventListener('click', async () => {
    button.disabled = true;
    try {
      await (host.send ?? groupAction)(body);
    } catch (error) {
      host.toast((error as Error).message);
      button.disabled = false;
    }
  });
  return button;
}

/** Opens the support roll of `actorId`: a reaction roll of the requested trait, tagged for `group`. */
export async function supportRoll(group: GroupAction, actorId: string, host: GroupActionButtonHost): Promise<void> {
  try {
    const sheet = await host.sheet(actorId);
    if (!sheet?.bus.reactionRoll) throw new Error(sharedText('rollButtons.reaction.openSheet'));
    if (!sheet.bus.reactionRoll(group.trait, group.trait, [`${GROUP_SUPPORT_TAG}${group.id}`])) host.toast(sharedText('rollButtons.reaction.notOpened'));
  } catch (error) {
    host.toast((error as Error).message);
  }
}

/**
 * Opens the leader's lead roll: an action roll of the requested trait, tagged for `group`, with one breakdown entry per supporter
 * judged when the roll dialog opens.
 */
export async function leadRoll(group: GroupAction, actorId: string, host: GroupActionButtonHost): Promise<void> {
  try {
    const sheet = await host.sheet(actorId);
    if (!sheet?.bus.actionRoll) throw new Error(sharedText('rollButtons.reaction.openSheet'));
    const current = liveGroupAction(group.id) ?? group;
    if (!sheet.bus.actionRoll(group.trait, group.trait, [`${GROUP_LEAD_TAG}${group.id}`], leadContributions(current)))
      host.toast(sharedText('rollButtons.reaction.notOpened'));
  } catch (error) {
    host.toast((error as Error).message);
  }
}
