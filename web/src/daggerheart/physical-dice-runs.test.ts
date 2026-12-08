// The sheet's automation runs throw their dice physically (`rollFaces`): one throw per step, nothing posted or committed before
// the faces arrived, no second run while the dice roll, no throw for blocker probes, and a rule the automatic after-roll
// triggers run twice (the pass of roll changes, then all rules) throws its dice once.
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Automation, Rule } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { withTexts } from '../test-support/automation-texts';
import type { RollMessage } from '../protocol';
import { localFaces, setRollFaces } from '../dice3d/physical-roll';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { renderSheetView, SheetBus, type RollRequest } from './view';

function hero(rules: Rule[]): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 2; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  c.features = [{ source: 'Class', name: 'Omens', text: '', automation: withTexts({ rules }, 'Omens', 'Class') as unknown as Automation }];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: CharacterSheet) {
  const bus = new SheetBus();
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: CommitRequest) => true);
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onLog: () => {},
    onCommit: commit, actorId: 'hero' }) as unknown as FakeElement;
  return { bus, rolls, commit, root };
}

/** The page's physical dice: records each throw and lands it (highest faces) only when `land` is called. */
function heldDice() {
  const throws: number[][] = [];
  const waiting: (() => void)[] = [];
  setRollFaces(sides => new Promise(resolve => {
    throws.push([...sides]);
    waiting.push(() => resolve(sides.map(side => side)));
  }));
  return { throws, land: () => waiting.splice(0).forEach(done => done()) };
}

afterEach(() => { vi.restoreAllMocks(); setRollFaces(sides => Promise.resolve(localFaces(sides))); });

const omen: Rule = { id: 'omen', label: 'Read the omens', trigger: { type: 'action' },
  steps: [{ type: 'roll', dice: { count: 2, sides: 6 }, as: 'r' },
    { type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 1 }] };

describe('sheet actions', () => {
  it('throw a step\'s dice together and commit after they landed, ignoring clicks while they roll', async () => {
    installFakeDom();
    const dice = heldDice();
    const ui = render(hero([omen]));
    await settle();
    // Showing the action (its blocker probe) throws nothing.
    expect(dice.throws).toEqual([]);
    const button = ui.root.buttons().find(item => item.text().startsWith('Read the omens'))!;
    void button.click();
    await settle();
    expect(dice.throws).toEqual([[6, 6]]);
    expect(ui.commit).not.toHaveBeenCalled();
    expect(button.disabled).toBe(true);
    void button.click();
    await settle();
    expect(dice.throws).toHaveLength(1);
    dice.land();
    await settle();
    expect(ui.commit).toHaveBeenCalledOnce();
    // The run rolled the faces that landed.
    const roll = ui.commit.mock.calls[0][0].runs[0].result.operations.find(op => op.type === 'roll');
    expect([...JSON.stringify(roll).matchAll(/"face":(\d+)/g)].map(m => Number(m[1]))).toEqual([6, 6]);
  });
});

describe('automatic after-roll triggers', () => {
  const blessing: Rule = { id: 'blessing', label: 'Blessing', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'automatic' },
    steps: [{ type: 'roll', dice: { count: 1, sides: 4 }, as: 'r' },
      { type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 1 }] };

  it('throw a rule\'s dice once although the rule runs in both passes', async () => {
    installFakeDom();
    const dice = heldDice();
    const ui = render(hero([blessing]));
    await settle();
    const request: RollRequest = { label: 'Agility', expression: '2d12', kind: 'duality', source: 'action,trait:Agility', ref: 'roll-1' };
    ui.bus.recordSent('roll-1', { request, input: { tags: ['action', 'trait:Agility'] } });
    ui.bus.rollPosted!({ id: 7701, ts: 77010, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Agility', expression: '2d12', rolls: [8, 4],
      total: 12, source: 'action,trait:Agility', ref: 'roll-1', actorId: 'hero',
      breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [8], total: 8 }, { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 }] } as RollMessage);
    for (let i = 0; i < 5; i++) { await settle(); dice.land(); }
    await settle();
    expect(dice.throws).toEqual([[4]]);
    expect(ui.commit).toHaveBeenCalledOnce();
  });
});
