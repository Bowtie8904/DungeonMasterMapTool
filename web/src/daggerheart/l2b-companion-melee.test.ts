// Task L2b: the critical Melee reward of Pummeljoy (now a live v2 roll reward bonus) on a companion's attack follows v1's
// criticalMeleeBonus: granted only while the companion is available and its attack is Melee. v1's host test
// (companionMeleeAttackInheritsOwnerCriticalBenefitsButNotWhenUnavailableOrOutOfRange) reads the v1 catalogs.
import { describe, expect, it } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { installFakeDom } from '../automation-v2/test-dom';
import { syncAutomationState } from './automation-state';
import { criticalMeleeBonus } from './brawler';
import { emptyCharacter, type CharacterSheet } from './data';
import type { Automation } from './engine';
import type { RollMessage } from '../protocol';
import { renderSheetView, SheetBus } from './view';

type Entry = { id: string; features: Array<{ name: string; text: string; automation?: Automation }> };
const classes = (JSON.parse(v1CatalogText('classes.json')) as { entries: Entry[] }).entries;
const features = (id: string) => structuredClone(classes.find(entry => entry.id === id)!.features);

function sheet(version: 1 | 2, companion: { range: string; unavailable?: boolean }): CharacterSheet {
  const c = emptyCharacter('Rae');
  c.mancer = { done: true };
  c.features = [...features('ranger-beastbound-foundation'), ...features('brawler-juggernaut-mastery').filter(f => f.name === 'Pummeljoy')]
    .map(feature => {
      let automation = feature.automation;
      if (version === 2 && automation) {
        try { automation = convertV1Automation(structuredClone(automation), 'classes', '/automation') as unknown as Automation; }
        catch (error) { if (!(error instanceof CatalogValidationError)) throw error; }
      }
      return { source: 'Class', name: feature.name, text: feature.text, ...automation && { automation } };
    });
  c.activeWeapons = [];
  c.stress.on = 3;
  c.companion = { name: 'Ash', attack: 'Bite', damageType: 'phys', damage: 'd6', range: companion.range, evasion: 10, experienceStats: [], training: [],
    stress: { on: 0, slots: 3, total: 3 }, ...companion.unavailable && { unavailable: true } } as never;
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const bite = (n: number, hope: number, fear: number): RollMessage => ({ id: n, ts: n * 10, fromId: 'me', from: 'Rae', kind: 'duality',
  label: 'Attack - Ash: Bite', expression: '1d12+1d12', rolls: [hope, fear], total: hope + fear, source: 'companion,attack,spellcast,action',
  weapon: 'Ash: Bite', rewardClaimed: false,
  breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [hope], total: hope }, { label: 'Fear die', expression: '1d12', rolls: [fear], total: fear }] });

describe('companion critical Melee reward (Pummeljoy)', () => {
  it.each([
    ['an available Melee companion', { range: 'Melee' }, 1],
    ['an unavailable Melee companion', { range: 'Melee', unavailable: true }, 0],
    ['a companion out of Melee range', { range: 'Far' }, 0],
  ])('grants the same bonus as v1 for %s', (_name, companion, hope) => {
    const v1 = criticalMeleeBonus(sheet(1, companion), 'Ash: Bite', true);
    expect(v1.hope).toBe(hope ? 1 : 0);
    installFakeDom();
    const bus = new SheetBus();
    renderSheetView({ character: sheet(2, companion), bus, onRoll: () => true, onLog: () => {} });
    const bonus = bus.v2RollReward!(bite(7000 + hope, 7, 7));
    expect({ hope: bonus.hope, stress: bonus.stress }).toEqual({ hope: v1.hope, stress: v1.stress });
  });
});
