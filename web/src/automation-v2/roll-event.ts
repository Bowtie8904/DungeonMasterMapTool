// Automation v2 roll-event producer (backlog task D1). The roll owner describes the roll it makes; this module
// turns that into the documented `event.roll` value. Contract: docs/AUTOMATION_V2_SCHEMA.md, "Expressions".

import { checkRollContext, checkRollData, type RollContextData, type RollData, type RollDie } from './evaluate';

export type RollKind = 'action' | 'reaction' | 'damage' | 'plain';

/** The weapon selected for a roll, after any weapon profile (such as a Versatile alternate) is applied. */
export interface SelectedWeapon {
  name: string;
  /** Effective range; `""` when the effective profile has none. */
  range: string;
  /** Effective damage type. */
  damageType: string;
  /** One of the actor's own active weapons, including effect replacements; false for companion and feature/spell profiles. */
  own: boolean;
}

export interface RollEventInput {
  kind: RollKind;
  tags: readonly string[];
  weapon?: SelectedWeapon;
  /** Display name of the feature, card or item whose damage roll this is. Ignored for non-damage rolls. */
  damageSource?: string;
  /** Catalog ID and domain of the active domain card whose spellcast or spell damage produced the roll. */
  spellCard?: { id: string; domain: string };
  /** Outcome of the attack roll this damage roll follows (a damage roll opened from that roll's chat card). Ignored for other rolls. */
  attackOutcome?: 'hope' | 'fear' | 'critical';
}

/** Finished-roll values added to a roll context. */
export interface RollOutcomeInput {
  total: number;
  /** Hope and Fear die faces of a Duality roll; omitted for other rolls. */
  duality?: { hope: number; fear: number };
  /** Known difficulty; omitted when the roll's success is unknown. */
  difficulty?: number;
  dice?: readonly RollDie[];
  /** Every face of the posted roll message in order (`event.roll.faces`); defaults to the dice faces. */
  faces?: readonly number[];
  /** Host-authoritative Hope/Fear override of a Duality roll (dice and total unchanged). */
  outcome?: 'hope' | 'fear';
}

/** Roll kind from the roll's tags: damage, reaction, action, otherwise plain. */
export function rollKind(tags: readonly string[]): RollKind {
  return tags.includes('damage') ? 'damage' : tags.includes('reaction') ? 'reaction' : tags.includes('action') ? 'action' : 'plain';
}

/** The validated before-roll `event.roll` context. */
export function rollEventContext(input: RollEventInput): RollContextData {
  const tags = [...input.tags];
  const weapon = input.weapon;
  const card = input.spellCard?.id && input.spellCard.domain ? input.spellCard : undefined;
  return checkRollContext({
    kind: input.kind,
    tags,
    weapon: !!weapon,
    magic: tags.includes('magicdamage') || tags.includes('spelldamage') || !!weapon?.own && weapon.damageType === 'magic',
    weaponName: weapon?.name ?? '',
    weaponRange: weapon?.range ?? '',
    ownWeapon: weapon?.own ?? false,
    damageSource: input.kind === 'damage' ? input.damageSource ?? '' : '',
    spellCard: card?.id ?? '',
    spellDomain: card?.domain ?? '',
    attackOutcome: input.kind === 'damage' ? input.attackOutcome ?? '' : '',
  }, 'event.roll');
}

/** The validated after-roll `event.roll` data. A Hope/Fear tie is critical; unknown success stays unknown. */
export function rollEventData(context: RollContextData, result: RollOutcomeInput): RollData {
  const duality = result.duality;
  const critical = !!duality && duality.hope === duality.fear;
  const successKnown = result.difficulty !== undefined;
  return checkRollData({
    ...context,
    total: result.total,
    hasDuality: !!duality,
    hope: duality?.hope ?? 0,
    fear: duality?.fear ?? 0,
    critical,
    outcome: duality ? result.outcome ?? (duality.hope >= duality.fear ? 'hope' : 'fear') : '',
    successKnown,
    success: successKnown && (critical || result.total >= result.difficulty!),
    difficulty: result.difficulty ?? 0,
    dice: (result.dice ?? []).map(die => ({ ...die })),
    ...result.faces && { faces: [...result.faces] },
  }, 'event.roll');
}
