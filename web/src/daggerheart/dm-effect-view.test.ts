// DM-managed effects on the rendered sheet (effect instances of the shared fixture dm-custom-effects.json): the effects page badges
// and the roll dialog's DM options. test-support/fixtures/daggerheart/dm-effect-view.json holds a Blessing instance with two options.
import { readFileSync } from 'node:fs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { FakeElement, installFakeDom, settle } from '../test-support/fake-dom';
import type { CommitRequest } from './automation/surfaces';
import { syncAutomationState } from './automation-state';
import { DM_USES_STATE } from './dm-effects';
import { emptyCharacter, type Weapon } from './data';
import type { ActiveEffect } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import FIXTURES from '../test-support/fixtures/daggerheart/dm-effect-view.json';
import { sharedText } from './text-catalog';

interface FixtureCase { definition: { name: string }; v2: Record<string, unknown> | null }
const FIXTURE = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/dm-custom-effects.json', import.meta.url), 'utf8')) as { cases: FixtureCase[] };
const fixture = (name: string): FixtureCase => structuredClone(FIXTURE.cases.find(entry => entry.definition.name === name)!);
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
  const commit = vi.fn(async (_request: CommitRequest) => true);
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return onRoll(request, bus); },
    onCommit: commit }) as unknown as FakeElement;
  return { root, rolls, commit, bus };
}

const spends = (commit: ReturnType<typeof render>['commit']) => commit.mock.calls.flatMap(([request]) => request.runs)
  .flatMap(run => run.result.operations).filter(op => op.type === 'setState' && op.state === DM_USES_STATE).map(op => op.value);

async function attackDialog(ui: ReturnType<typeof render>, body: FakeElement) {
  await settle();
  await ui.root.buttons(sharedText('sheet.tab.equipment'))[0].click();
  await settle();
  await ui.root.buttons().find(button => button.text().startsWith(sharedText('sheet.equip.attack', { modifier: '' })))!.click();
  await settle();
  return body.querySelector('div.dh-rolldlg-backdrop')!;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

/** The badges of the card for each fixture effect: its remaining uses (texts.json `effects.dmUses`) and its modifiers. */
const uses = (remaining: number, max: number) => sharedText('effects.dmUses', { remaining, max });
const BADGES: Record<string, () => string[]> = {
  Blessing: () => [uses(2, 2), 'evasion +1next attack roll +1+1d4hpSlots +1'],
  'Fleeting Blessing': () => [`${uses(2, 2)}Expires after action rolls`],
  Hex: () => [`${uses(1, 1)}Expires after magicdamage rolls`, 'next spelldamage roll -1Agility -1'],
  Shaken: () => [`${uses(3, 3)}Expires after Presence rolls`],
  Fortified: () => ['stressSlots +1next reaction roll +1d8'],
};

describe('DM effects on the rendered sheet', () => {
  it.each(['Blessing', 'Fleeting Blessing', 'Hex', 'Shaken', 'Fortified'])('%s: the effects page shows the card\'s badges', async name => {
    const card = async () => {
      installFakeDom();
      const ui = render(character(fixture(name).v2!));
      await settle();
      await ui.root.buttons().find(button => button.text().startsWith(sharedText('sheet.tab.effects')))!.click();
      await settle();
      const effect = ui.root.querySelectorAll('div.feat').find(node => node.text().includes(name))!;
      return { badges: effect.querySelectorAll('div.badges').map(node => node.text()),
        remove: effect.buttons(sharedText('effects.remove'))[0] };
    };
    const v2 = await card();
    expect(v2.badges).toEqual(BADGES[name]());
    expect([v2.remove.disabled, v2.remove.title]).toEqual([true, sharedText('effects.dismiss.dm')]);
  });

  it('spends one use for a roll with two of the effect\'s options ticked: they share one group', async () => {
    const { body } = installFakeDom();
    const ui = render(character(structuredClone(FIXTURES.blessingTwoOptions) as unknown as Record<string, unknown>));
    const dialog = await attackDialog(ui, body);
    for (const label of ['Boon 1', 'Boon 2']) {
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes(label))!;
      await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
    }
    // Both ticked: the roll is blocked; nothing is spent.
    expect(dialog.text()).toContain(sharedText('blocked.exclusiveGroup'));
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(0);
    expect(spends(ui.commit)).toEqual([]);
    const second = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Boon 2'))!;
    await second.querySelector('input[type="checkbox"]')!.toggle(false);
    await settle();
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(spends(ui.commit)).toEqual([1]);
  });

  // A DM penalty die is a subtracted rollModifier die. The roll writes it (engine.ts signedDice) as a negative dice term in the
  // expression and the contribution, which the host rolls as a subtracted die (pool "subtracted").
  it('Curse: a -1d6 penalty die to attack rolls is subtracted from the attack roll', async () => {
    const { body } = installFakeDom();
    const ui = render(character(fixture('Curse').v2!));
    const dialog = await attackDialog(ui, body);
    expect(dialog.querySelectorAll('div.dh-roll-option-row').some(node => node.text().includes('Curse'))).toBe(false);
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    const [request] = ui.rolls;
    expect(request.expression).toMatch(/^2d12[^]*-1d6$/);
    expect(request.contributions).toContainEqual(expect.objectContaining({ label: 'Curse', expression: '0-1d6' }));
    expect(ui.commit).not.toHaveBeenCalled();
  });

  it('Bane: a selected -1d6 penalty option is subtracted from the roll and spends its use', async () => {
    const { body } = installFakeDom();
    const ui = render(character(fixture('Bane').v2!));
    const dialog = await attackDialog(ui, body);
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Bane'))!;
    expect(row.text()).toContain('-1d6');
    await row.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    const [request] = ui.rolls;
    expect(request.expression).toMatch(/^2d12[^]*-1d6$/);
    expect(request.contributions?.filter(part => part.expression.endsWith('-1d6'))).toHaveLength(1);
    expect(spends(ui.commit)).toEqual([0]);
  });
});
