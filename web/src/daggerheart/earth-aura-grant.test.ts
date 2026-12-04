// Task M2: the host's Earth aura grant (task TX3c: PartyGrants' copy of the aura effect's partyGrant) is a v2 effect instance: an
// optional +1 on Strength rolls in the selection group `earth-aura`. The browser reads it as an ordinary v2 source (no v1 roll option is interpreted any more).
import { describe, expect, it } from 'vitest';
import { sheetSources } from '../automation-v2/dispatch';
import { emptyCharacter } from './data';
import { syncDerived, type ActiveEffect } from './engine';

/** The instance PartyGrants writes for the druid's aura (DruidEffectsTest checks the host side). */
const GRANT = {
  id: 'earth-aura-druid', key: 'Elemental Aura: Earth - Strength', name: 'Elemental Aura: Earth - Strength', kind: 'buff',
  stacking: 'replaceKey', text: 'Select +1 Strength only while within Close range of the druid. Multiple Earth auras do not stack.',
  automation: { rules: [{ id: 'option-strength', label: 'Earth aura: +1 Strength (within Close range)',
    trigger: { type: 'roll', phase: 'before', on: 'trait:Strength', activation: 'optional', audience: 'self', scope: 'any' },
    steps: [{ type: 'rollModifier', value: 1 }], description: 'Select only while within Close range of the granting druid.',
    presentation: { mergeRollModifier: true, optionId: 'strength', selectionGroup: 'earth-aura' },
    // Task TX3a: the row's name and text and the applied label, as they were shown.
    texts: { name: 'Elemental Aura: Earth - Strength', option: 'Earth aura: +1 Strength (within Close range)',
      applied: 'Elemental Aura: Earth - Strength - Earth aura: +1 Strength (within Close range)' } }] },
  until: 'manual', source: 'Elemental Aura: Earth', sourceActorId: 'druid', partyGrantFrom: 'druid:Elemental Aura: Earth',
  partyGrantDismiss: 'Ends automatically with the granting druid\'s Earth aura; select the roll option only when in range.',
};

describe('the Earth aura grant (task M2)', () => {
  it('is a valid v2 source of an ally sheet with its optional Strength roll rule', () => {
    const c = emptyCharacter('Ally');
    c.effects = [structuredClone(GRANT) as unknown as ActiveEffect];
    syncDerived(c);
    const { sources, problems } = sheetSources(c);
    expect(problems).toEqual([]);
    const source = sources.find(item => item.key === 'effect:earth-aura-druid');
    expect(source?.automation.rules.map(rule => rule.id)).toEqual(['option-strength']);
  });
});
