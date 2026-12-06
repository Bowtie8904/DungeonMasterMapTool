// The Group Action Roll panel on the map: the running group action (map state `groupActions`) below the countdowns, above the Tag
// Team Rolls. Everyone sees the leader, each support roll (its label and total) with its result and the lead roll's current bonus,
// never the Difficulty. The player's other characters get Support and, while nobody leads, Lead; the leader's player gets Roll lead
// (the requested trait) and Step down.
import type { GroupActionRequest } from '../api';
import { el } from '../core/dom';
import type { Actor, GameState, GroupAction, GroupActionSupporter } from '../protocol';
import { groupActionButtons, groupBonus, type GroupActionSheet } from '../daggerheart/group-action';
import { sharedText } from '../daggerheart/text-catalog';
import { signed } from '../core/util/format';

/** What the Group Action Roll panel needs from the App shell. */
export interface GroupActionOverlayHost {
  readonly store: { readonly state: GameState | null };
  /** The player's own active characters. */
  ownActors(): Actor[];
  toast(text: string): void;
  /** The sheet of one of the player's own characters, loaded if needed. */
  sheet(actorId: string): Promise<GroupActionSheet | undefined>;
}

export class GroupActionOverlay {
  readonly element = el('aside', { class: 'group-action-overlay hidden', role: 'region' });

  constructor(private readonly host: GroupActionOverlayHost, private readonly send?: (body: GroupActionRequest) => Promise<void>) {}

  render(): void {
    const groups = this.host.store.state?.groupActions ?? [];
    this.element.classList.toggle('hidden', groups.length === 0);
    this.element.setAttribute('aria-label', sharedText('groupAction.panel.aria'));
    this.element.replaceChildren(...groups.map(group => this.group(group)));
  }

  private group(group: GroupAction): HTMLElement {
    const title = sharedText('groupAction.panel.title');
    const head = el('div', { class: 'tag-team-head' }, el('span', {}, title),
      el('span', { class: 'group-action-trait' }, sharedText('groupAction.panel.trait', { trait: group.trait })));
    const panel = el('section', { class: 'tag-team-panel group-action-panel', ariaLabel: title }, head);
    panel.append(group.leader ? this.slot(group.leader.actorId, group.leader.name,
      el('b', {}, group.leader.name), el('span', { class: 'roll-outcome group-action' }, sharedText('groupAction.panel.leading')))
      : el('div', { class: 'tag-team-slot waiting' }, el('span', { class: 'muted' }, sharedText('groupAction.panel.noLeader'))));
    if (group.supporters.length) panel.append(...group.supporters.map(s => this.row(s)));
    else panel.append(el('div', { class: 'muted tag-team-hint' }, sharedText('groupAction.panel.noSupport')));
    panel.append(el('div', { class: 'group-action-bonus' }, sharedText('groupAction.panel.bonus', { modifier: signed(groupBonus(group)) })));
    const buttons = groupActionButtons(group, { ownActors: () => this.host.ownActors(), sheet: id => this.host.sheet(id),
      toast: text => this.host.toast(text), ...this.send && { send: this.send } });
    if (buttons.length) panel.append(el('div', { class: 'tag-team-actions' }, ...buttons));
    return panel;
  }

  /** A support roll's row: portrait, name and roll label, result and total. */
  private row(s: GroupActionSupporter): HTMLElement {
    return this.slot(s.actorId, s.name, el('b', {}, sharedText('groupAction.panel.supportRoll', { name: s.name, label: s.roll.label })),
      result(s), el('strong', { class: 'tag-team-total' }, String(s.roll.total)));
  }

  /** A character's row: portrait, its title over a badge, and anything after them. */
  private slot(actorId: string, name: string, title: HTMLElement, badge: HTMLElement, ...after: HTMLElement[]): HTMLElement {
    const actor = this.host.store.state?.actors.find(a => a.id === actorId);
    const portrait = el('span', { class: 'tag-team-portrait', ariaHidden: 'true' },
      actor?.artwork ? el('img', { src: actor.artwork, alt: '' }) : name.trim().slice(0, 1).toUpperCase());
    if (!actor?.artwork && actor?.ownerColor) portrait.style.backgroundColor = actor.ownerColor;
    return el('div', { class: 'tag-team-slot' }, portrait,
      el('div', { class: 'tag-team-mid' }, title, el('div', { class: 'roll-outcomes' }, badge)), ...after);
  }
}

/** A supporter's result: Success, Failure or Waiting for the GM. */
function result(s: GroupActionSupporter): HTMLElement {
  if (s.success === undefined) return el('span', { class: 'roll-outcome' }, sharedText('groupAction.panel.waitingGm'));
  return el('span', { class: `roll-outcome ${s.success ? 'success' : 'failure'}` },
    sharedText(s.success ? 'groupAction.panel.success' : 'groupAction.panel.failure'));
}
