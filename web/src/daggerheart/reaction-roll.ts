// Reaction Rolls the GM asks for (`/reaction <trait> [difficulty]`, an adversary's reaction prompt) in the browser: the open reaction
// roll (map state `reactionRolls`) the chat prompt and the map panel read, and the roll buttons both share. A roll opens at once,
// with no host round trip: a reaction roll tagged `reactionPrompt:<id>` while its prompt is open (the host records it), else a plain
// reaction roll (an older prompt, or one that ended).
import { el } from '../core/dom';
import type { Actor, ReactionRoll } from '../protocol';
import { sharedText } from './text-catalog';
import type { GroupActionSheet } from './group-action';

/** The tag of a recorded reaction roll (`reactionPrompt:<reaction roll id>`). */
export const REACTION_PROMPT_TAG = 'reactionPrompt:';

let live: readonly ReactionRoll[] = [];
/** The App shell keeps the open reaction rolls here (map state `reactionRolls`); the chat prompt reads them. */
export function setLiveReactionRolls(reactions: readonly ReactionRoll[] | undefined): void {
  live = reactions ?? [];
}
export const liveReactionRoll = (id: string | undefined): ReactionRoll | undefined => id ? live.find(r => r.id === id) : undefined;

/** What the buttons need: the player's characters and their sheets. */
export interface ReactionRollButtonHost {
  /** The player's own active characters. */
  ownActors(): Actor[];
  sheet(actorId: string): Promise<GroupActionSheet | undefined>;
  toast(message: string): void;
}

/**
 * The roll buttons of a reaction prompt of `trait`: while its reaction roll `reaction` is open, one for each of the player's
 * characters that has not rolled for it yet (the roll is recorded); otherwise one for each of the player's characters. A player
 * with several characters gets the buttons named.
 */
export function reactionRollButtons(trait: ReactionRoll['trait'], reaction: ReactionRoll | undefined, host: ReactionRollButtonHost): HTMLButtonElement[] {
  const own = host.ownActors();
  const named = own.length > 1;
  const tags = reaction ? [`${REACTION_PROMPT_TAG}${reaction.id}`] : [];
  return own.filter(actor => !reaction?.rolls.some(r => r.actorId === actor.id)).map(actor => {
    const label = sharedText('rollButtons.reaction.label', { actor: actor.name, trait });
    const button = el('button', { class: 'small primary', type: 'button' }, named ? label : sharedText('rollButtons.reaction.button', { trait }));
    button.title = named ? label : sharedText('rollButtons.reaction.title', { trait, actor: actor.name });
    button.addEventListener('click', async () => {
      button.disabled = true;
      try {
        const sheet = await host.sheet(actor.id);
        if (!sheet?.bus.reactionRoll) throw new Error(sharedText('rollButtons.reaction.openSheet'));
        const opened = tags.length ? sheet.bus.reactionRoll(trait, trait, tags) : sheet.bus.reactionRoll(trait, trait);
        if (!opened) throw new Error(sharedText('rollButtons.reaction.notOpened'));
      } catch (error) {
        host.toast((error as Error).message);
      }
      button.disabled = false;
    });
    return button;
  });
}
