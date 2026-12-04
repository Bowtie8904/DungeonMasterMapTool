// The critical Melee reward of Pummeljoy (a v2 roll reward bonus) on a companion's attack (asserted as literals): granted only
// while the companion is available and its attack is Melee.
import { describe, expect, it } from 'vitest';
import { liveCatalog } from '../test-support/catalog-fixtures';
import { installFakeDom } from '../test-support/fake-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import type { Automation } from '../automation-v2/schema';
import type { RollMessage } from '../protocol';
import { renderSheetView, SheetBus } from './view';

type Entry = { id: string; features: Array<{ name: string; text: string; automation?: Automation }> };
const classes = liveCatalog<{ entries: Entry[] }>('classes').entries;
const features = (id: string) => structuredClone(classes.find(entry => entry.id === id)!.features);

function sheet(companion: { range: string; unavailable?: boolean }): CharacterSheet {
  const c = emptyCharacter('Rae');
  c.mancer = { done: true };
  c.features = [...features('ranger-beastbound-foundation'), ...features('brawler-juggernaut-mastery').filter(f => f.name === 'Pummeljoy')]
    .map(feature => ({ source: 'Class', name: feature.name, text: feature.text, ...feature.automation && { automation: feature.automation } }));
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
  ])('grants the expected bonus for %s', (_name, companion, hope) => {
    installFakeDom();
    const bus = new SheetBus();
    renderSheetView({ character: sheet(companion), bus, onRoll: () => true, onLog: () => {} });
    const bonus = bus.v2RollReward!(bite(7000 + hope, 7, 7));
    expect({ hope: bonus.hope, stress: bonus.stress }).toEqual({ hope, stress: hope });
  });
});
