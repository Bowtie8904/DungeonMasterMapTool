// An automation action's requested roll with the Beastform trait (the trait of the active form's weapon, as a Druid's form attacks use it),
// and the notice the sheet shows when its automatic after-roll triggers cannot be applied.
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Automation, Rule } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { installFakeDom, openDialog, settle, type FakeElement } from '../test-support/fake-dom';
import { withTexts } from '../test-support/automation-texts';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import { sharedText } from './text-catalog';

function hero(rules: Rule[], setup: (c: CharacterSheet) => void = () => {}): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 2; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  c.features = [{ source: 'Class', name: 'Wild Form', text: '', automation: withTexts({ rules }, 'Wild Form', 'Class') as unknown as Automation }];
  setup(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: CharacterSheet, commit = vi.fn(async (_request: CommitRequest) => true)) {
  const bus = new SheetBus();
  const rolls: RollRequest[] = [];
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onLog: () => {},
    onCommit: commit, actorId: 'hero' }) as unknown as FakeElement;
  return { bus, rolls, commit, root };
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('requested rolls with the Beastform trait', () => {
  const strike: Rule = { id: 'strike', label: 'Form strike', trigger: { type: 'action' },
    steps: [{ type: 'requestRoll', trait: 'beastform', attack: true, as: 'r' }] };
  const claws = (c: CharacterSheet) => {
    c.activeWeapons = [{ name: 'Claws', slot: 'Primary', trait: 'Finesse', range: 'Melee', damage: 'd8', damageType: 'phys', hands: 2, tier: 1 }] as CharacterSheet['activeWeapons'];
  };
  const button = (root: FakeElement) => root.buttons().find(item => item.text().startsWith('Form strike'))!;

  it('rolls with the active weapon\'s trait', async () => {
    const { body } = installFakeDom();
    const ui = render(hero([strike], claws));
    await settle();
    expect(button(ui.root).disabled).toBe(false);
    void button(ui.root).click();
    await settle();
    await body.querySelector('dialog.dh-roll-dialog')!.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].source!.split(',')).toEqual(expect.arrayContaining(['attack', 'trait:Finesse']));
  });

  it('uses the unarmed attack trait without another weapon', async () => {
    const { body } = installFakeDom();
    const ui = render(hero([strike], c => { c.unarmedTrait = 'Finesse'; }));
    await settle();
    expect(button(ui.root).disabled).toBe(false);
    void button(ui.root).click();
    await settle();
    await body.querySelector('dialog.dh-roll-dialog')!.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(ui.rolls[0].source!.split(',')).toEqual(expect.arrayContaining(['attack', 'trait:Finesse']));
  });
});

describe('automatic after-roll triggers', () => {
  const blessing: Rule = { id: 'blessing', label: 'Blessing', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'automatic' },
    steps: [{ type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 1 }] };

  it('tells the player when the host cannot apply them', async () => {
    const { body } = installFakeDom();
    const commit = vi.fn(async (_request: CommitRequest): Promise<boolean> => { throw new Error('Host connection lost'); });
    const ui = render(hero([blessing]), commit);
    await settle();
    const request: RollRequest = { label: 'Agility', expression: '2d12', kind: 'duality', source: 'action,trait:Agility', ref: 'roll-1' };
    ui.bus.recordSent('roll-1', { request, input: { tags: ['action', 'trait:Agility'] } });
    const id = 7700;
    ui.bus.rollPosted!({ id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Agility', expression: '2d12', rolls: [8, 4], total: 12,
      source: 'action,trait:Agility', ref: 'roll-1', actorId: 'hero',
      breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [8], total: 8 }, { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 }] } as RollMessage);
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    expect(openDialog(body, sharedText('v2sheet.rollTriggersTitle'))!.text())
      .toContain(sharedText('v2sheet.unavailable.rollTriggers', { problem: 'Host connection lost' }));
  });
});
