// A critical Melee roll reward (a `rollReward` on a critical Melee attack, the Juggernaut's Pummeljoy) on a companion's attack:
// "Test Critical Melee Reward" of the test subclass "Test Companion Class: Companion Path" declares it. It is granted only while
// the companion is available and its attack is Melee.
import { describe, expect, it } from 'vitest';
import { testCatalog } from '../test-support/test-catalogs';
import { installFakeDom } from '../test-support/fake-dom';
import { syncAutomationState } from './automation-state';
import { companionWeapon } from './companion';
import { emptyCharacter, type CharacterSheet } from './data';
import type { Automation } from '../automation/schema';
import type { RollMessage } from '../protocol';
import { renderSheetView, SheetBus } from './view';

type Entry = { id: string; features: Array<{ name: string; text: string; automation?: Automation }> };
const classes = testCatalog<{ entries: Entry[] }>('classes').entries;
const features = (id: string) => structuredClone(classes.find(entry => entry.id === id)!.features);
const REWARD = 'Test Critical Melee Reward';
/** The Hope and Stress the reward's `rollReward` step declares. */
const declared = (() => {
  const rule = features('test-companion-class-companion-path-specialization').find(f => f.name === REWARD)!.automation!.rules[0];
  const step = rule.steps.find(item => item.type === 'rollReward') as unknown as { hope: number; stress: number };
  return { hope: step.hope, stress: step.stress };
})();

function sheet(companion: { range: string; unavailable?: boolean }): CharacterSheet {
  const c = emptyCharacter('Rae');
  c.mancer = { done: true };
  c.features = [...features('test-companion-class-companion-path-foundation'),
    ...features('test-companion-class-companion-path-specialization').filter(f => f.name === REWARD)]
    .map(feature => ({ source: 'Class', name: feature.name, text: feature.text, ...feature.automation && { automation: feature.automation } }));
  c.activeWeapons = [];
  c.stress.on = 3;
  c.companion = { name: 'Ash', attack: 'Bite', damageType: 'phys', damage: 'd6', range: companion.range, evasion: 10, experienceStats: [], training: [],
    stress: { on: 0, slots: 3, total: 3 }, ...companion.unavailable && { unavailable: true } } as never;
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const bite = (c: CharacterSheet, n: number, hope: number, fear: number): RollMessage => {
  const weapon = companionWeapon(c)!.name;
  return { id: n, ts: n * 10, fromId: 'me', from: 'Rae', kind: 'duality', label: `Attack - ${weapon}`, expression: '1d12+1d12', rolls: [hope, fear],
    total: hope + fear, source: 'companion,attack,spellcast,action', weapon, rewardClaimed: false,
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [hope], total: hope }, { label: 'Fear die', expression: '1d12', rolls: [fear], total: fear }] };
};

describe('a critical Melee roll reward on a companion attack', () => {
  it.each([
    ['an available Melee companion', { range: 'Melee' }, true],
    ['an unavailable Melee companion', { range: 'Melee', unavailable: true }, false],
    ['a companion out of Melee range', { range: 'Far' }, false],
  ])('grants the declared reward only for %s', (_name, companion, granted) => {
    installFakeDom();
    const bus = new SheetBus();
    const c = sheet(companion);
    renderSheetView({ character: c, bus, onRoll: () => true, onLog: () => {} });
    const bonus = bus.chatRollReward!(bite(c, 7000 + (granted ? 1 : 0), 7, 7));
    expect({ hope: bonus.hope, stress: bonus.stress }).toEqual(granted ? declared : { hope: 0, stress: 0 });
  });
});
