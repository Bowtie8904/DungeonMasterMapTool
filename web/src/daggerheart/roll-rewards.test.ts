// What a posted roll's reward claim offers from v2 sources on the rendered sheet, with live class features: an extra reward on a
// critical melee attack (Pummeljoy) and a reward taken instead of Hope (the Warlock's Favor).
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalog } from '../test-support/catalog-fixtures';
import type { Automation } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { renderSheetView, SheetBus } from './view';

type Feature = { name: string; text: string; automation?: Automation };
const feature = (id: string, name: string): Feature =>
  liveCatalog<{ entries: { id: string; features?: Feature[] }[] }>('classes').entries.find(item => item.id === id)!.features!.find(item => item.name === name)!;

function hero(features: Feature[], setup: (c: CharacterSheet) => void = () => {}): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 2; c.hope.slots = 6; c.stress.on = 3; c.stress.slots = 6;
  c.features = features.map(item => ({ source: 'Class', ...structuredClone(item) })) as CharacterSheet['features'];
  setup(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: CharacterSheet, fear = { value: 0 }) {
  const bus = new SheetBus();
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  renderSheetView({ character: c, bus, onRoll: () => true, onLog: () => {}, onV2Commit: commit, actorId: 'hero', gmFear: () => fear.value });
  return { bus, commit };
}

let nextId = 1;
function roll(hope: number, fear: number, extra: Partial<RollMessage> = {}): RollMessage {
  const id = 6600 + nextId++;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Agility', expression: '1d12+1d12', rolls: [hope, fear],
    total: hope + fear, source: 'action,trait:Agility', actorId: 'hero',
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [hope], total: hope }, { label: 'Fear die', expression: '1d12', rolls: [fear], total: fear }],
    ...extra } as RollMessage;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('extra roll rewards', () => {
  const juggernaut = () => hero([feature('brawler-juggernaut-mastery', 'Pummeljoy')], c => {
    c.activeWeapons = [{ name: 'Maul', slot: 'Primary', trait: 'Strength', range: 'Melee', damage: 'd10', damageType: 'phys', hands: 2, tier: 1 }] as CharacterSheet['activeWeapons'];
  });

  it('Pummeljoy: a critical melee attack adds a Hope and clears a Stress to the roll\'s reward', async () => {
    installFakeDom();
    const ui = render(juggernaut());
    await settle();
    const critical = roll(8, 8, { label: 'Maul', source: 'attack,action,trait:Strength', weapon: 'Maul' });
    expect(ui.bus.v2RollReward!(critical)).toMatchObject({ hope: 1, stress: 1, rules: [expect.anything()] });
    const ordinary = roll(9, 4, { label: 'Maul', source: 'attack,action,trait:Strength', weapon: 'Maul' });
    expect(ui.bus.v2RollReward!(ordinary)).toMatchObject({ hope: 0, stress: 0, rules: [] });
  });
});

describe('rewards taken instead of Hope', () => {
  const warlock = () => hero([feature('warlock', 'Favor')], c => { c.resources = { favor: 1 }; });
  const buttons = async (bus: SheetBus, m: RollMessage) =>
    (await bus.v2RollActions!(m)).map(action => (action.element as unknown as FakeElement).buttons()[0]);

  it('Favor: offered while the Hope reward is unclaimed, and commits the reward taken instead', async () => {
    const { body } = installFakeDom();
    const ui = render(warlock());
    await settle();
    const m = roll(9, 4, { rewardClaimed: false });
    const offered = await buttons(ui.bus, m);
    const favor = offered.find(button => button.text().startsWith('Gain 1 Favor instead of Hope'))!;
    expect(favor).toBeDefined();
    body.append(favor.parent!);
    await favor.click();
    await settle();
    expect(ui.commit).toHaveBeenCalledOnce();
    expect(ui.commit.mock.calls[0][0].runs[0].result.operations).toEqual(expect.arrayContaining([
      expect.objectContaining({ type: 'rollReward', instead: true }),
      expect.objectContaining({ type: 'change', operation: 'gain', amount: 1 })]));
  });

  it('Ethereal Visage: removes a Fear instead, reported as cleared Fear, and needs Fear to remove', async () => {
    const { body } = installFakeDom();
    const fear = { value: 0 };
    const ui = render(hero([feature('seraph-winged-sentinel-specialization', 'Ethereal Visage')]), fear);
    await settle();
    const presence = (hope: number, fear: number) => roll(hope, fear, { label: 'Presence', source: 'action,trait:Presence', rewardClaimed: false });
    const none = (await buttons(ui.bus, presence(9, 4))).find(button => button.text().startsWith('Remove 1 Fear instead'))!;
    expect([none.disabled, none.getAttribute('data-chat-action-detail')]).toEqual([true, 'There is not enough GM Fear to remove.']);
    fear.value = 3;
    const remove = (await buttons(ui.bus, presence(10, 2))).find(button => button.text().startsWith('Remove 1 Fear instead'))!;
    body.append(remove.parent!);
    await remove.click();

    await settle();
    expect(ui.commit).toHaveBeenCalledOnce();
    const request = ui.commit.mock.calls[0][0];
    expect(request.runs[0].result.operations).toEqual(expect.arrayContaining([expect.objectContaining({ type: 'rollReward', instead: true }),
      expect.objectContaining({ type: 'changeFear', operation: 'clear' })]));
    expect(request.reports![0].lines).toEqual(['cleared 1 Fear', 'Instead of gaining Hope from this roll.']);
  });

  it('is not offered once the reward was claimed, on a Fear result or on a critical', async () => {
    installFakeDom();
    const ui = render(warlock());
    await settle();
    for (const m of [roll(9, 4, { rewardClaimed: true }), roll(3, 9, { rewardClaimed: false }), roll(6, 6, { rewardClaimed: false })])
      expect((await buttons(ui.bus, m)).some(button => button.text().startsWith('Gain 1 Favor'))).toBe(false);
  });
});
