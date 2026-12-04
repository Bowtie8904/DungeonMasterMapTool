import type { CharacterSheet } from './data';
import type { RollMessage } from '../protocol';
import { sharedText } from './text-catalog';

export type DeathMove = 'blaze' | 'avoid' | 'risk' | 'spectral' | 'egg' | 'battleHardened' | 'unbreakable';

export interface DeathMoveExtras { blessedHope?: number; mask?: boolean; wearingMask?: boolean }
export interface DeathOptions {
  /** A source move's `description` is its declaration's (task TX3c); the core moves' are shared texts. */
  options: Array<{ move: string; label: string; key?: string; disabled?: string; description?: string }>;
  /**
   * Task TX3c: a Hope-spend or Mask bonus's dialog `field` label, and the Mask's `confirm` box and `confirmMissing` refusal, from
   * its declaration.
   */
  bonuses: Array<{ key: string; label: string; kind: 'hopeBonus' | 'hopeSpend' | 'mask'; moves: string[]; bonus?: number; disabled?: string;
    field?: string; confirm?: string; confirmMissing?: string }>;
  undying: boolean;
  /** Task RD4: sources the host left out of the death moves (it cannot use their automation), shown as notes. */
  problems?: string[];
}

/**
 * Task TX3c: the Won't Stay Dead texts of a Risk It All roll: the ones its source declares, which the host sends with the roll
 * (`deathResult.undyingTexts`, its title and confirm button formatted, its description a template). A roll posted before TX3c
 * (stored chat history) has none and keeps the wording it was posted with.
 */
export function undyingTexts(roll: RollMessage): { title: string; confirm: string; description: string } {
  return roll.deathResult?.undyingTexts ?? LEGACY_UNDYING_TEXTS;
}

/** The pre-TX3c Won't Stay Dead texts, read only for rolls in stored chat history that carry none (`undyingTexts`). */
const LEGACY_UNDYING_TEXTS = {
  title: "Won't Stay Dead",
  confirm: "Confirm Won't Stay Dead",
  description: 'Permanently mark one HP ({before} → {after}). This HP can never be healed or cleared by rest. If this is your last nonpermanent HP, you cannot recover. Confirm with your GM.',
};

export function recoverableHp(c: CharacterSheet): number {
  return Math.max(0, c.hp.on - hpHealingFloor(c));
}

export function hpHealingFloor(c: CharacterSheet): number {
  return Math.min(c.hp.slots, (c.permanentHp ?? 0)
    + c.effects.reduce((sum, effect) => sum + Math.max(0, effect.lockedHp ?? 0), 0));
}

export function basicDeathOptions(): DeathOptions {
  return { options: (['blaze', 'avoid', 'risk'] as const).map(move => ({ move, label: sharedText(`death.title.${move}`) })), bonuses: [], undying: false };
}

export function canMakeDeathMove(c: CharacterSheet): boolean {
  return c.hp.slots > 0 && (c.permanentHp ?? 0) < c.hp.slots && c.hp.on === c.hp.slots && !c.pendingDeathRoll && !c.effects.some(e => e.unconsciousHp !== undefined);
}

/**
 * Why a death-move action's button cannot open the death-move dialog now (v1 `actionBlocker`'s death-move checks; task RD4 reads it for
 * a v2 `deathMove {move}` action).
 */
export function deathActionBlocker(c: CharacterSheet): string | undefined {
  if (c.hp.slots > 0 && (c.permanentHp ?? 0) >= c.hp.slots) return sharedText('death.blocked.crossed');
  if (c.hp.on < c.hp.slots || c.pendingDeathRoll) return sharedText('death.blocked.pending');
  return undefined;
}

export function syncDeathState(c: CharacterSheet): void {
  c.permanentHp = Math.max(0, Math.min(c.hp.slots, Math.floor(c.permanentHp ?? 0)));
  c.hp.on = Math.max(hpHealingFloor(c), Math.min(c.hp.slots, c.hp.on));
  c.scars = Math.max(0, Math.min(c.hope.total, Math.floor(c.scars ?? 0)));
  c.hope.slots = Math.max(0, c.hope.total - c.scars);
  c.hope.on = Math.min(c.hope.on, c.hope.slots);
  c.effects = c.effects.filter(e => e.unconsciousHp === undefined || c.hp.on >= e.unconsciousHp);
  c.effects = c.effects.filter(e => {
    if (e.spectralHp === undefined) return true;
    if (c.hp.on >= c.hp.slots) { c.spectralBlocked = true; return false; }
    return c.hp.on >= e.spectralHp;
  });
  if (c.hp.on < c.hp.slots && !c.effects.some(e => e.spectralHp !== undefined)) c.spectralBlocked = false;
}
