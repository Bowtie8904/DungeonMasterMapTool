import type { CharacterSheet } from './data';
import type { ActiveEffect } from './engine';
import { isPermanentEffect, removePermanentEffect } from './permanent-effect';

export function isVitalityEffect(effect: ActiveEffect): boolean {
  return effect.vitality === true;
}

/**
 * Records the permanent Vitality benefits of a sheet that lists `vitalityBenefits` but holds no Vitality effect. Its HP/Stress
 * slots were already granted, so this only records them as the permanent Vitality instance (`until: "permanent"`, with one
 * `permanentGrants` record per granted track and a passive +2 thresholds `modify` when chosen), never granting them again.
 * The host builds the same instance (`SpecialCardActions`); removal in edit mode reverses it (permanent-effect.ts).
 */
export function migrateVitality(c: CharacterSheet): void {
  if (!c.vitalityBenefits?.length || c.vitalityEffectRemoved || c.effects.some(isVitalityEffect)) return;
  const permanentGrants: Array<{ stat: 'hp' | 'stress'; slots: number; total: number }> = [];
  for (const stat of ['hp', 'stress'] as const) if (c.vitalityBenefits.includes(stat))
    permanentGrants.push({ stat, slots: 1, total: c[stat].total === c[stat].slots ? 1 : 0 });
  const thresholds = c.vitalityBenefits.includes('thresholds');
  c.effects.push({
    key: 'Vitality', name: 'Vitality', kind: 'buff', stacking: 'stack',
    text: 'Permanent benefits: ' + c.vitalityBenefits.map(benefit => benefit === 'thresholds' ? '+2 to both damage thresholds' : `+1 ${benefit === 'hp' ? 'HP' : 'Stress'} slot`).join(', ') + '. Removable only in sheet edit mode; removal reverses these benefits.',
    automation: { rules: thresholds ? [{ id: 'modifiers-0', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'thresholds', value: 2 }] }] : [] },
    id: 'vitality-permanent', until: 'permanent', source: 'Vitality', permanentGrants, vitality: true,
  } as unknown as ActiveEffect);
}

/** Removes the Vitality instance in sheet edit mode, reversing its recorded grants (see `removePermanentEffect`). */
export function removeVitality(c: CharacterSheet, effect: ActiveEffect, editMode: boolean): void {
  if (isPermanentEffect(effect)) removePermanentEffect(c, effect, editMode);
}
