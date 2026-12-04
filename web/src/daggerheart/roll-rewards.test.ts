// What a posted roll's reward claim offers from automation sources on the rendered sheet, with test cards held as class features: an
// extra reward on a critical melee attack (test-critical-reward-card) and rewards taken instead of Hope (a pool gain,
// test-reward-instead-card, and removing a Fear, test-fear-instead-card).
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import type { Automation, Rule, Step } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { sharedText } from './text-catalog';
import { renderSheetView, SheetBus } from './view';

type Feature = { name: string; text: string; automation: Automation };
const feature = (id: string): Feature => testEntry<Feature>('domain-cards', id);
/** The chat button text of the card's reward rule (the rule with `rollReward`). */
const rewardRule = (id: string): Rule => feature(id).automation.rules.find(rule => rule.steps.some(step => step.type === 'rollReward'))!;
const chatButton = (id: string) => rewardRule(id).texts!.chatButton!;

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
  const commit = vi.fn(async (_request: CommitRequest) => true);
  renderSheetView({ character: c, bus, onRoll: () => true, onLog: () => {}, onCommit: commit, actorId: 'hero', gmFear: () => fear.value });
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
  const juggernaut = () => hero([feature('test-critical-reward-card')], c => {
    c.activeWeapons = [{ name: 'Maul', slot: 'Primary', trait: 'Strength', range: 'Melee', damage: 'd10', damageType: 'phys', hands: 2, tier: 1 }] as CharacterSheet['activeWeapons'];
  });

  it('a critical melee attack adds the rule\'s Hope and Stress to the roll\'s reward', async () => {
    installFakeDom();
    const ui = render(juggernaut());
    await settle();
    const critical = roll(8, 8, { label: 'Maul', source: 'attack,action,trait:Strength', weapon: 'Maul' });
    const reward = rewardRule('test-critical-reward-card').steps[0] as Extract<Step, { type: 'rollReward' }>;
    expect(ui.bus.chatRollReward!(critical)).toMatchObject({ hope: reward.hope, stress: reward.stress, rules: [expect.anything()] });
    const ordinary = roll(9, 4, { label: 'Maul', source: 'attack,action,trait:Strength', weapon: 'Maul' });
    expect(ui.bus.chatRollReward!(ordinary)).toMatchObject({ hope: 0, stress: 0, rules: [] });
  });
});

describe('rewards taken instead of Hope', () => {
  const INSTEAD = 'test-reward-instead-card';
  const FEAR = 'test-fear-instead-card';
  const warlock = () => hero([feature(INSTEAD)], c => { c.resources = { 'test-favor': 1 }; });
  const buttons = async (bus: SheetBus, m: RollMessage) =>
    (await bus.rollActions!(m)).map(action => (action.element as unknown as FakeElement).buttons()[0]);

  it('a pool gain: offered while the Hope reward is unclaimed, and commits the reward taken instead', async () => {
    const { body } = installFakeDom();
    const ui = render(warlock());
    await settle();
    const m = roll(9, 4, { rewardClaimed: false });
    const offered = await buttons(ui.bus, m);
    const favor = offered.find(button => button.text().startsWith(chatButton(INSTEAD)))!;
    expect(favor).toBeDefined();
    body.append(favor.parent!);
    await favor.click();
    await settle();
    expect(ui.commit).toHaveBeenCalledOnce();
    expect(ui.commit.mock.calls[0][0].runs[0].result.operations).toEqual(expect.arrayContaining([
      expect.objectContaining({ type: 'rollReward', instead: true }),
      expect.objectContaining({ type: 'change', operation: 'gain', amount: 1 })]));
  });

  it('removing a Fear instead: reported as cleared Fear, and needs Fear to remove', async () => {
    const { body } = installFakeDom();
    const fear = { value: 0 };
    const ui = render(hero([feature(FEAR)]), fear);
    await settle();
    const steps = rewardRule(FEAR).steps;
    const require = steps.find(step => step.type === 'require') as Extract<Step, { type: 'require' }>;
    const report = steps.find(step => step.type === 'report') as Extract<Step, { type: 'report' }>;
    const presence = (hope: number, fear: number) => roll(hope, fear, { label: 'Presence', source: 'action,trait:Presence', rewardClaimed: false });
    const none = (await buttons(ui.bus, presence(9, 4))).find(button => button.text().startsWith(chatButton(FEAR)))!;
    expect([none.disabled, none.getAttribute('data-chat-action-detail')]).toEqual([true, require.unavailable]);
    fear.value = 3;
    const remove = (await buttons(ui.bus, presence(10, 2))).find(button => button.text().startsWith(chatButton(FEAR)))!;
    body.append(remove.parent!);
    await remove.click();

    await settle();
    expect(ui.commit).toHaveBeenCalledOnce();
    const request = ui.commit.mock.calls[0][0];
    expect(request.runs[0].result.operations).toEqual(expect.arrayContaining([expect.objectContaining({ type: 'rollReward', instead: true }),
      expect.objectContaining({ type: 'changeFear', operation: 'clear' })]));
    expect(request.reports![0].lines).toEqual([sharedText('report.fear.clear', { amount: 1 }), report.text]);
  });

  it('is not offered once the reward was claimed, on a Fear result or on a critical', async () => {
    installFakeDom();
    const ui = render(warlock());
    await settle();
    for (const m of [roll(9, 4, { rewardClaimed: true }), roll(3, 9, { rewardClaimed: false }), roll(6, 6, { rewardClaimed: false })])
      expect((await buttons(ui.bus, m)).some(button => button.text().startsWith(chatButton(INSTEAD)))).toBe(false);
  });
});
