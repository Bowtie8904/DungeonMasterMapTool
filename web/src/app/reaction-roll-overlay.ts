// The Reaction Roll panel on the map: the open reaction roll the GM asked for (map state `reactionRolls`) below the countdowns, above
// the Group Action and Tag Team Rolls. Everyone sees each recorded roll (its label and total) with its result once judged, never
// the Difficulty. The player's characters that have not rolled yet get the roll button, the same one the chat prompt offers.
import { el } from '../core/dom';
import type { Actor, GameState, ReactionRoll, ReactionRollEntry } from '../protocol';
import { reactionRollButtons } from '../daggerheart/reaction-roll';
import type { GroupActionSheet } from '../daggerheart/group-action';
import { sharedText } from '../daggerheart/text-catalog';

/** What the Reaction Roll panel needs from the App shell. */
export interface ReactionRollOverlayHost {
  readonly store: { readonly state: GameState | null };
  /** The player's own active characters. */
  ownActors(): Actor[];
  toast(text: string): void;
  /** The sheet of one of the player's own characters, loaded if needed. */
  sheet(actorId: string): Promise<GroupActionSheet | undefined>;
}

export class ReactionRollOverlay {
  readonly element = el('aside', { class: 'reaction-roll-overlay hidden', role: 'region' });

  constructor(private readonly host: ReactionRollOverlayHost) {}

  render(): void {
    const reactions = this.host.store.state?.reactionRolls ?? [];
    this.element.classList.toggle('hidden', reactions.length === 0);
    this.element.setAttribute('aria-label', sharedText('reactionRoll.panel.aria'));
    this.element.replaceChildren(...reactions.map(reaction => this.reaction(reaction)));
  }

  private reaction(reaction: ReactionRoll): HTMLElement {
    const title = sharedText('reactionRoll.panel.title');
    const head = el('div', { class: 'tag-team-head' }, el('span', {}, title),
      el('span', { class: 'group-action-trait' }, sharedText('reactionRoll.panel.trait', { trait: reaction.trait })));
    const panel = el('section', { class: 'tag-team-panel reaction-roll-panel', ariaLabel: title }, head);
    if (reaction.rolls.length) panel.append(...reaction.rolls.map(entry => this.row(entry)));
    else panel.append(el('div', { class: 'muted tag-team-hint' }, sharedText('reactionRoll.panel.noRolls')));
    const buttons = reactionRollButtons(reaction.trait, reaction, { ownActors: () => this.host.ownActors(),
      sheet: id => this.host.sheet(id), toast: text => this.host.toast(text) });
    if (buttons.length) panel.append(el('div', { class: 'tag-team-actions' }, ...buttons));
    return panel;
  }

  /** A recorded roll's row: portrait, name and roll label, the result once judged, and the total. */
  private row(entry: ReactionRollEntry): HTMLElement {
    const actor = this.host.store.state?.actors.find(a => a.id === entry.actorId);
    const portrait = el('span', { class: 'tag-team-portrait', ariaHidden: 'true' },
      actor?.artwork ? el('img', { src: actor.artwork, alt: '' }) : entry.name.trim().slice(0, 1).toUpperCase());
    if (!actor?.artwork && actor?.ownerColor) portrait.style.backgroundColor = actor.ownerColor;
    const outcomes = el('div', { class: 'roll-outcomes' });
    if (entry.success !== undefined) outcomes.append(el('span', { class: `roll-outcome ${entry.success ? 'success' : 'failure'}` },
      sharedText(entry.success ? 'reactionRoll.panel.success' : 'reactionRoll.panel.failure')));
    return el('div', { class: 'tag-team-slot' }, portrait,
      el('div', { class: 'tag-team-mid' }, el('b', {}, sharedText('reactionRoll.panel.roll', { name: entry.name, label: entry.roll.label })), outcomes),
      el('strong', { class: 'tag-team-total' }, String(entry.roll.total)));
  }
}
