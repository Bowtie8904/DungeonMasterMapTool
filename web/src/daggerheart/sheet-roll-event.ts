// The before-roll `event.roll` of a roll made from a character sheet. It lives apart from
// the sheet UI so the engine's roll bonuses (passive roll modifiers) and the roll dialog describe a roll the
// same way. Contract: docs/AUTOMATION_V2_SCHEMA.md, "Expressions".

import type { RollSource } from '../protocol';
import type { RollContextData } from '../automation/evaluate';
import { rollEventContext, rollKind, type SelectedWeapon } from '../automation/roll-event';
import type { RollMeta } from '../automation/runtime';
import { activeCards } from './copycat';
import type { CharacterSheet, Weapon } from './data';

/** What the roll owner knows about a roll it is about to make. */
export interface SheetRollInput {
  /** Roll tags, as sent with the roll. */
  tags: readonly string[];
  /** Selected weapon after any weapon profile. */
  weapon?: Weapon;
  /** Feature, card, item or weapon that owns the roll. */
  rollSource?: RollSource;
  /** Fear die from the attack that opened a weapon-damage roll. */
  attackFear?: number;
  /** Outcome of the attack that opened a weapon-damage roll. */
  attackOutcome?: 'hope' | 'fear' | 'critical';
}

const CARD_TAG = /^(?:featureAction:)?card:(?:Copycat\/)?([^/:]+)/;
const NOT_OWN = new Set(['companion', 'feature']);

/** The selected weapon as the roll owner reports it. Companion and feature/spell profiles are not own weapons. */
export function selectedWeapon(weapon: Weapon): SelectedWeapon {
  return { name: weapon.name, range: weapon.range, damageType: weapon.damageType, own: !NOT_OWN.has(weapon.generated ?? '') };
}

/** The active domain card whose spellcast or spell damage made this roll, by its card tags or roll source. */
function spellCard(c: CharacterSheet, tags: readonly string[], rollSource?: RollSource): { id: string; domain: string } | undefined {
  if (!tags.includes('spellcast') && !tags.includes('spelldamage')) return undefined;
  const cards = activeCards(c);
  const names = [...tags.flatMap(tag => CARD_TAG.exec(tag)?.[1] ?? []), ...rollSource ? [rollSource.name] : []];
  for (const name of names) {
    const card = cards.find(item => item.name === name) ?? cards.find(item => item.spells?.some(spell => spell.name === name));
    const id = card?.catalog?.id;
    if (card && id && card.domain) return { id, domain: card.domain };
  }
  return undefined;
}

/** Before-roll `event.roll` and trigger metadata for a roll made from this sheet. */
export function sheetRollEvent(c: CharacterSheet, input: SheetRollInput, actor = 'self'): { roll: RollContextData; meta: RollMeta } {
  const tags = [...input.tags];
  const spell = spellCard(c, tags, input.rollSource);
  const selected = input.weapon && selectedWeapon(input.weapon);
  const roll = rollEventContext({ kind: rollKind(tags), tags, ...selected && { weapon: selected },
    ...input.rollSource && { damageSource: input.rollSource.name }, ...spell && { spellCard: spell },
    ...input.attackOutcome && { attackOutcome: input.attackOutcome } });
  const weapon = input.weapon && selected?.own && !tags.includes('spelldamage')
    ? { slot: input.weapon.slot === 'Secondary' ? 'secondary' as const : 'primary' as const,
      ...input.weapon.instanceId && { source: input.weapon.instanceId },
      ...input.weapon.classifiers?.length && { classifiers: input.weapon.classifiers } } : undefined;
  return { roll, meta: { actor, ...weapon && { weapon } } };
}
