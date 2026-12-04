import type { CharacterSheet } from './data';
import type { ActiveEffect } from './engine';

/**
 * Task I5: a v2 effect with the `permanent` lifetime. It never expires and no rule removes it (the runtime and the host read it
 * as protected); only sheet edit mode removes it, which reverses the permanent slot grants recorded on it.
 */
export function isPermanentEffect(effect: ActiveEffect): boolean {
  return effect.until === 'permanent';
}

/**
 * Removes a permanent effect in sheet edit mode and reverses its recorded permanent grants, as v1's `removeVitality` reverses
 * Vitality: each grant takes its slots back (never below 0, marks capped by the slots) and lowers the track's total by what the
 * grant raised it, never below the slots. Returns false, changing nothing, outside edit mode or for another effect. The sheet is
 * saved like any edit; the host trusts the save (the game is played among friends), so the save path gains no check.
 */
export function removePermanentEffect(c: CharacterSheet, effect: ActiveEffect, editMode: boolean): boolean {
  if (!editMode || !isPermanentEffect(effect) || !c.effects.includes(effect)) return false;
  // Summed per track, as the host's Vitality save check (SpecialCardActions.preserveSave) computes the expected reversal.
  for (const stat of ['hp', 'stress'] as const) {
    const grants = (effect.permanentGrants ?? []).filter(grant => grant.stat === stat);
    if (!grants.length) continue;
    const slots = grants.reduce((sum, grant) => sum + grant.slots, 0);
    const total = grants.reduce((sum, grant) => sum + grant.total, 0);
    const track = c[stat];
    track.slots = Math.max(0, track.slots - slots);
    track.on = Math.min(track.on, track.slots);
    track.total = Math.max(track.slots, track.total - total);
  }
  c.effects = c.effects.filter(item => item !== effect);
  // A converted Vitality effect keeps v1's marker (convertV1VitalityEffect): record its removal as v1's removeVitality does, so that
  // no migrateVitality re-creates it and the host's Vitality save check accepts the reversal.
  if (effect.vitality === true) {
    c.vitalityEffectRemoved = true;
    c.vitalityRemoval = { effectId: effect.id, editMode: true };
  }
  return true;
}
