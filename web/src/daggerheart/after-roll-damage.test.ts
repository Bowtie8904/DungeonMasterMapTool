// After-roll rules that roll damage from a roll's chat card, on the rendered sheet: Glancing Blow (live domain card) rolls the
// failed attack's weapon damage at half Proficiency and marks a Stress after the damage roll was sent.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalog } from '../test-support/catalog-fixtures';
import type { Automation } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Entry = { id: string; name: string; domain: string; level: number; cardType: string; recall: number; text: string; automation: Automation };
const card = (id: string): DomainCard => {
  const entry = liveCatalog<{ entries: Entry[] }>('domain-cards').entries.find(item => item.id === id)!;
  return { name: entry.name, domain: entry.domain, level: entry.level, type: entry.cardType as DomainCard['type'], recall: entry.recall,
    text: entry.text, automation: entry.automation as never };
};

function fighter(): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 2; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  c.proficiency.on = 2;
  c.activeWeapons = [{ name: 'Longsword', slot: 'Primary', trait: 'Agility', range: 'Melee', damage: 'd10+3', damageType: 'phys', hands: 2,
    tier: 1 }] as CharacterSheet['activeWeapons'];
  c.loadout = [card('glancing-blow')];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

let nextId = 1;
function attack(extra: Partial<RollMessage> = {}): RollMessage {
  const id = 7000 + nextId++;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Longsword', expression: '1d12+1d12+2',
    rolls: [3, 9], total: 14, difficulty: 15, source: 'attack,trait:Agility,action', weapon: 'Longsword', actorId: 'hero',
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [3], total: 3 }, { label: 'Fear die', expression: '1d12', rolls: [9], total: 9 },
      { label: 'Agility', expression: '2', rolls: [], total: 2 }], ...extra } as RollMessage;
}

function render(c: CharacterSheet, commit = vi.fn(async (_request: V2CommitRequest) => true)) {
  const bus = new SheetBus();
  const rolls: RollRequest[] = [];
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onV2Commit: commit,
    actorId: 'hero' }) as unknown as FakeElement;
  return { bus, rolls, commit, root };
}

const backdrop = (body: FakeElement) => body.querySelector('div.dh-rolldlg-backdrop');

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('Glancing Blow from a failed attack\'s chat card', () => {
  it('rolls the attack\'s weapon damage at half Proficiency to the attack\'s recipient and marks a Stress after the send', async () => {
    for (const toId of ['dm', undefined]) {
      const { body } = installFakeDom();
      const c = fighter();
      const ui = render(c);
      await settle();
      const actions = await ui.bus.v2RollActions!(attack(toId ? { toId } : {}));
      expect(actions).toHaveLength(1);
      const button = (actions[0].element as unknown as FakeElement).buttons()[0];
      expect(button.text()).toBe('Glancing Blow (1 Stress)');
      // The run waits in the damage dialog: nothing is committed before the damage is sent.
      const clicked = button.click();
      await settle();
      expect(ui.commit).not.toHaveBeenCalled();
      const dialog = backdrop(body)!;
      expect(dialog).toBeTruthy();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      await clicked;
      expect(ui.rolls).toHaveLength(1);
      expect([ui.rolls[0].weapon, ui.rolls[0].toId]).toEqual(['Longsword', toId]);
      // Half of Proficiency 2: one damage die.
      expect(ui.rolls[0].expression).toMatch(/^1d10/);
      expect(ui.commit).toHaveBeenCalledOnce();
      expect(ui.commit.mock.calls[0][0]).toMatchObject({ rollSent: true, reports: [],
        runs: [{ result: { operations: [{ type: 'spend', amount: 1 }] } }] });
    }
  });

  it('offers nothing on a successful attack', async () => {
    installFakeDom();
    const ui = render(fighter());
    await settle();
    expect(await ui.bus.v2RollActions!(attack({ rolls: [9, 3], total: 16 }))).toEqual([]);
  });

  it('closes the damage dialog without paying when the card left the loadout while it was open', async () => {
    const { body } = installFakeDom();
    const c = fighter();
    const ui = render(c);
    await settle();
    const [action] = await ui.bus.v2RollActions!(attack());
    const clicked = (action.element as unknown as FakeElement).buttons()[0].click();
    await settle();
    c.loadout = [];
    expect(syncAutomationState(c)).toBeUndefined();
    const dialog = backdrop(body)!;
    void dialog.buttons('Roll to chat')[0].click();
    await settle();
    // The dialog stays open with the reason; cancelling it ends the run without a commit.
    expect(ui.rolls).toEqual([]);
    expect(dialog.text()).toContain('Glancing Blow changed and cannot be used on this roll.');
    await dialog.buttons('Cancel')[0].click();
    await settle();
    await clicked;
    expect(ui.commit).not.toHaveBeenCalled();
  });
});
