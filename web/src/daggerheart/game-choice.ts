// The shared choice picker with the game's wording: the counter of a multi-choice card grid and the "(you)" marker of a
// character row are game text.
import { choice, type ChoiceConfig, type ChoiceControl, type ChoiceOption } from '../core/choice';
import { sharedText } from './text-catalog';

/** A {@link choice} picker of a game dialog; its multi-choice counter reads "n of max" from the shared texts. */
export function gameChoice(config: ChoiceConfig): ChoiceControl {
  return choice({ counter: (count, max) => sharedText('choice.counter', { count, max }), ...config });
}

/** How a character or entity shows in a character picker: its portrait, its owning player's colour, and whether it is the player's own. */
export interface CharacterIdentity { image?: string; color?: string; mine?: boolean }

/** The identity of an actor by ID, or undefined for one the client knows nothing more about. */
export type CharacterIdentities = (actorId: string) => CharacterIdentity | undefined;

/**
 * The portrait row of a character or entity: its name, its portrait (the image, else the initial in its player's colour) and
 * the "(you)" marker of the player's own. Only `id` and `name` of `entity` are read, so a row never shows how healthy a
 * character is, whatever else the passed object holds.
 */
export function characterOption(entity: { readonly id: string; readonly name: string }, identity?: CharacterIdentity, disabled?: string): ChoiceOption {
  return { id: entity.id, label: entity.name,
    portrait: { ...identity?.image && { image: identity.image }, ...identity?.color && { color: identity.color } },
    ...identity?.mine && { marker: sharedText('choice.you') }, ...disabled !== undefined && { disabled } };
}

/** A character picker of a game dialog: the characters as portrait rows, one or up to `max` of them chosen. */
export function characterChoice(config: Omit<ChoiceConfig, 'presentation'>): ChoiceControl {
  return gameChoice({ ...config, presentation: 'portraits' });
}

/** A damage type, as a damage choice offers it. */
export type DamageTypeId = 'physical' | 'magic';

/**
 * The Physical | Magic choice of a game dialog: two segmented buttons named `label`, labelled `labels` (by default the damage
 * dialog's "Physical" and "Magic"). `onChange` runs with the type the player chose.
 */
export function damageTypeChoice(label: string, value: DamageTypeId, onChange?: (value: DamageTypeId) => void,
  labels: Record<DamageTypeId, string> = { physical: sharedText('damageDialog.type.physical'), magic: sharedText('damageDialog.type.magic') }): ChoiceControl {
  return gameChoice({ label, presentation: 'segmented', value: [value], class: 'damage-type-choice',
    options: (['physical', 'magic'] as const).map(id => ({ id, label: labels[id] })),
    onChange: ([id]) => onChange?.(id === 'magic' ? 'magic' : 'physical') });
}
