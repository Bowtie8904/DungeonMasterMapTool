// Task K6: DM-managed effects on the rendered sheet, v1 instance against v2 instance (shared fixture dm-custom-effects.json):
// the effects page badges, the roll dialog's DM options, and roll expiry for a transactional roll.
import { readFileSync } from 'node:fs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1DmEffect, DM_USES_STATE } from '../automation-v2/convert-v1';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type Weapon } from './data';
import type { ActiveEffect } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';

interface FixtureCase { v1: Record<string, unknown>; v2: Record<string, unknown> | null }
const FIXTURE = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/dm-custom-effects.json', import.meta.url), 'utf8')) as { cases: FixtureCase[] };
const fixture = (name: string): FixtureCase => structuredClone(FIXTURE.cases.find(entry => entry.v1.name === name)!);
const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '2d8+1', hands: 1, tier: 1 };

function character(...effects: Record<string, unknown>[]) {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.stress.on = 2; c.hope.slots = 6; c.stress.slots = 6;
  c.activeWeapons.push({ ...SWORD });
  c.effects = effects as unknown as ActiveEffect[];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: ReturnType<typeof emptyCharacter>, onRoll: (request: RollRequest, bus: SheetBus) => boolean | Promise<boolean> = () => true) {
  const bus = new SheetBus();
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return onRoll(request, bus); },
    onV2Commit: commit, supportsDomainCardAutomation: () => true }) as unknown as FakeElement;
  return { root, rolls, commit, bus };
}

const message = (request: RollRequest): RollMessage => ({ id: 7, ts: 70, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Attack',
  expression: '1d12+1d12', rolls: [8, 4], total: 12, source: request.source, ref: request.ref,
  breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [8], total: 8 }, { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 }] } as RollMessage);

const spends = (commit: ReturnType<typeof render>['commit']) => commit.mock.calls.flatMap(([request]) => request.runs)
  .flatMap(run => run.result.operations).filter(op => op.type === 'setState' && op.state === DM_USES_STATE).map(op => op.value);

async function attackDialog(ui: ReturnType<typeof render>, body: FakeElement) {
  await settle();
  await ui.root.buttons('Equipment')[0].click();
  await settle();
  await ui.root.buttons().find(button => button.text().startsWith('Attack '))!.click();
  await settle();
  return body.querySelector('div.dh-rolldlg-backdrop')!;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('K6 DM effects on the rendered sheet', () => {
  it.each(['Blessing', 'Fleeting Blessing', 'Hex', 'Shaken', 'Fortified'])('%s: the effects page shows the same card for both instances', async name => {
    const card = async (version: 'v1' | 'v2') => {
      installFakeDom();
      const ui = render(character(fixture(name)[version]!));
      await settle();
      await ui.root.buttons().find(button => button.text().startsWith('Effects'))!.click();
      await settle();
      const effect = ui.root.querySelectorAll('div.feat').find(node => node.text().includes(name))!;
      return { badges: effect.querySelectorAll('div.badges').map(node => node.text()),
        remove: effect.buttons('Remove')[0] };
    };
    const v1 = await card('v1');
    const v2 = await card('v2');
    expect(v2.badges).toEqual(v1.badges);
    expect(v1.badges.length).toBeGreaterThan(0);
    expect([v2.remove.disabled, v2.remove.title]).toEqual([true, 'Only the DM can remove this effect.']);
  });

  it('spends one use for a roll with two of the effect\'s options ticked: they share one group', async () => {
    const v1 = { ...fixture('Blessing').v1, id: 'dm-two', rollOptions: [1, 2].map(n => ({ id: `part-${n}`, label: `Boon ${n}`, roll: 'attack',
      value: n, hostOwned: true, exclusive: 'dm-effect:dm-two' })), actions: undefined, modifiers: undefined };
    const { body } = installFakeDom();
    const ui = render(character(convertV1DmEffect(v1) as unknown as Record<string, unknown>));
    const dialog = await attackDialog(ui, body);
    for (const label of ['Boon 1', 'Boon 2']) {
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes(label))!;
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
    }
    // Both ticked: the roll is blocked, as v1's host refused it ("Choose only one option from this effect"); nothing is spent.
    expect(dialog.text()).toContain('Choose only one cost or bonus from each exclusive group');
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(0);
    expect(spends(ui.commit)).toEqual([]);
    const second = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Boon 2'))!;
    await second.querySelector('input[type="checkbox"]')!.toggle(false);
    await settle();
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(spends(ui.commit)).toEqual([1]);
  });

  it('spends a roll-expiry use when the roll also carries a host-owned v1 option the host broadcasts before it answers', async () => {
    // v1's host spent the use while posting the transactional roll; v2's automatic rule needs the sheet to know the roll's ref.
    const expiring = fixture('Fleeting Blessing').v2!;
    const hostOwned = { ...fixture('Bane').v1, id: 'dm-bane', rollOptions: [{ id: 'part-0', label: 'Bane', roll: 'action', value: 0,
      hostOwned: true, dice: '-1d6', exclusive: 'dm-effect:dm-bane' }] };
    const { body } = installFakeDom();
    const ui = render(character(expiring, hostOwned), async (request, bus) => {
      expect(request.hostOptions).toEqual([{ key: 'effect:dm-bane', id: 'part-0' }]);
      bus.deliverRoll(message(request));
      await settle();
      return true;
    });
    const dialog = await attackDialog(ui, body);
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Bane'))!;
    await row.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(spends(ui.commit)).toEqual([1]);
  });

  // Task M3b: a DM penalty die is a subtracted rollModifier die. The roll writes it as v1 did (engine.ts signedDice): a negative
  // dice term in the expression and the contribution, which the host rolls as a subtracted die (pool "subtracted").
  it('Curse: a -1d6 penalty die to attack rolls is subtracted from the attack roll, as v1', async () => {
    const { body } = installFakeDom();
    const ui = render(character(fixture('Curse').v2!));
    const dialog = await attackDialog(ui, body);
    expect(dialog.querySelectorAll('div.dh-roll-option-row').some(node => node.text().includes('Curse'))).toBe(false);
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    const [request] = ui.rolls;
    expect(request.expression).toMatch(/^2d12[^]*-1d6$/);
    expect(request.contributions).toContainEqual(expect.objectContaining({ label: 'Curse', expression: '0-1d6' }));
    expect(ui.commit).not.toHaveBeenCalled();
  });

  it('Bane: a selected -1d6 penalty option is subtracted from the roll and spends its use, as v1', async () => {
    const { body } = installFakeDom();
    const ui = render(character(fixture('Bane').v2!));
    const dialog = await attackDialog(ui, body);
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Bane'))!;
    expect(row.text()).toContain('-1d6');
    await row.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    const [request] = ui.rolls;
    expect(request.expression).toMatch(/^2d12[^]*-1d6$/);
    expect(request.contributions?.filter(part => part.expression.endsWith('-1d6'))).toHaveLength(1);
    expect(spends(ui.commit)).toEqual([0]);
  });
});
