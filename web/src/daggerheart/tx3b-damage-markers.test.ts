// Task TX3b: a combo or matching-dice option always sends exactly one marked contribution of its own (the host puts its extra dice
// there), whether the rule adds no modifier, a zero one or a non-zero one; the outgoingDamage step must be a top-level step.
import { describe, expect, it, vi } from 'vitest';
import { installFakeDom, settle, type FakeElement } from '../automation-v2/test-dom';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { validateCatalog } from '../automation-v2/validate';
import type { Automation, Step } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type Weapon } from './data';
import { renderSheetView, SheetBus, type RollRequest } from './view';

const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '1d8', hands: 1, tier: 1 };

const option = (steps: Step[], texts: Record<string, string>): Automation => ({ rules: [{ id: 'option', label: 'Option',
  trigger: { type: 'roll', phase: 'before', on: 'damage', activation: 'optional' }, steps,
  texts: { name: 'Ward', option: 'Use the option', applied: 'Ward - Option', ...texts } }] });

async function damageRequest(automation: Automation): Promise<RollRequest> {
  const { body } = installFakeDom();
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.proficiency.on = 1;
  c.loadout = [{ name: 'Ward', level: 1, domain: 'Valor', type: 'Ability', recall: 0, text: '', automation: automation as never }];
  c.activeWeapons.push({ ...SWORD });
  expect(syncAutomationState(c)).toBeUndefined();
  const rolls: RollRequest[] = [];
  const bus = new SheetBus();
  renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onV2Commit: vi.fn(async () => true),
    supportsRollMultipliers: () => true, supportsBrawlerRolls: () => true, supportsSeraphAutomation: () => true, supportsDruidAutomation: () => true }) as unknown as FakeElement;
  await settle();
  expect(bus.damage?.('Sword', false)).toBe(true);
  await settle();
  const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
  for (const row of dialog.querySelectorAll('div.dh-roll-option-row')) await row.querySelector('input[type="checkbox"]')!.toggle(true);
  await settle();
  await dialog.buttons('Roll to chat')[0].click();
  await settle();
  expect(rolls).toHaveLength(1);
  return rolls[0];
}

describe('TX3b combo and matching-dice markers', () => {
  it.each([
    ['no modifier', [], '0'],
    ['a zero modifier', [{ type: 'rollModifier', value: 0 }], '0'],
    ['a non-zero modifier', [{ type: 'rollModifier', value: 2 }], '2'],
  ] as [string, Step[], string][])('marks one contribution of a combo option with %s', async (_name, modifier, expression) => {
    const request = await damageRequest(option([...modifier, { type: 'outgoingDamage', combo: true }], { combo: 'Combo Strike rolls' }));
    const marked = request.contributions!.filter(part => part.combo !== undefined);
    expect(marked).toEqual([expect.objectContaining({ label: 'Ward - Option', expression, combo: 'Combo Strike rolls' })]);
    expect(request.damageRules?.comboDie).toBeGreaterThan(0);
  });

  it.each([
    ['no modifier', [], '0'],
    ['a non-zero modifier', [{ type: 'rollModifier', value: 2 }], '2'],
  ] as [string, Step[], string][])('marks one contribution of a matching-dice option with %s', async (_name, modifier, expression) => {
    const request = await damageRequest(option([...modifier, { type: 'outgoingDamage', matchingDice: true }], {}));
    expect(request.contributions!.filter(part => part.matchingDice)).toEqual([expect.objectContaining({ expression, matchingDice: true })]);
    expect(request.damageRules?.matchingDice).toBe(true);
  });

  // Task TX3c: the host's breakdown notes are labelled by the sources the browser names, not by entry names in host code.
  it('names the maximum-ones note by its damage rules label and the reroll note by the option\'s name', async () => {
    const automation = option([{ type: 'rollModifier', value: 0 }, { type: 'outgoingDamage', rerollBelow: 2 }], {});
    automation.rules.push({ id: 'rules', trigger: { type: 'passive' },
      steps: [{ type: 'damageRules', extraDice: 0, dropLowest: 0, maximumOnes: true, label: 'Exacting' }] } as never);
    const request = await damageRequest(automation);
    expect(request.damageRules).toEqual(expect.objectContaining({ maximumOnes: true, maximumOnesLabel: 'Exacting', rerollBelow: 2,
      rerollBelowLabel: 'Ward' }));
  });

  it('rejects an outgoingDamage step nested in a branch, so a combo is always a top-level step', () => {
    const automation = option([{ type: 'branch', condition: true, then: [{ type: 'outgoingDamage', combo: true }] } as unknown as Step],
      { combo: 'Combo Strike rolls' });
    expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'domain-cards', label: 'Fixtures',
      entries: [{ id: 'ward', name: 'Ward', automation }] } as never)).toThrow(CatalogValidationError);
  });
});
