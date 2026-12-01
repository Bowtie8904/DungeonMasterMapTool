// D2-c1: v1/v2 parity of the outgoing damage configuration of roll options (`proficiency`, `damageDie`, `multiplier`,
// `magicDamage`) and of `magicOnly`, on the real sheet and its roll dialogs.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { rollTriggerViews, type V2CommitRequest } from '../automation-v2/surfaces';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { Category } from '../automation-v2/schema';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type Weapon } from './data';
import { availableRollTriggers, type Automation } from './engine';
import { postedRoll } from './v2-sheet';
import { renderSheetView, SheetBus, type RollRequest } from './view';

function converted(automation: Automation, category: Category = 'classes'): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'ward', name: 'Ward', automation }] }).entries[0].automation as unknown as Automation;
}

const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '1d8', hands: 1, tier: 1 };

function character(automation: Automation, version: 1 | 2, weapon: Weapon = SWORD) {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4;
  c.stress.on = 2;
  c.hope.slots = 6;
  c.stress.slots = 6;
  c.proficiency.on = 2;
  c.features = [{ source: 'Class', name: 'Ward', text: '', automation: version === 1 ? automation : converted(automation) }];
  c.activeWeapons.push({ ...weapon });
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: ReturnType<typeof emptyCharacter>, multipliers = true) {
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const bus = new SheetBus();
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; },
    onV2Commit: commit, supportsRollMultipliers: () => multipliers }) as unknown as FakeElement;
  return { root, rolls, commit, bus };
}

/** Net Stress change of a send: v1 mutates the sheet, v2 hands its operations to the host commit. */
function stressChange(c: ReturnType<typeof emptyCharacter>, before: number, commit: ReturnType<typeof render>['commit'], version: 1 | 2) {
  if (version === 1) return c.stress.on - before;
  let net = 0;
  for (const run of commit.mock.calls.flatMap(call => call[0].runs)) for (const op of run.result.operations)
    if (op.type === 'spend' && ((op.resource as { resource?: { track?: string } }).resource?.track
      ?? (op.resource as { track?: string }).track) === 'stress' && typeof op.amount === 'number') net += op.amount;
  return net;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const OPTIONS = {
  proficiency: { id: 'bonus', label: 'Reprisal', roll: 'damage', proficiency: 1, cost: { stress: 1 } },
  multiplier: { id: 'double', label: 'First Strike', roll: 'damage', multiplier: 2 },
  magic: { id: 'smite', label: 'Smite', roll: 'damage', multiplier: 2, magicDamage: true, excludeRolls: ['spelldamage'] },
  all: { id: 'all', label: 'Everything', roll: 'damage', proficiency: 2, multiplier: 2, magicDamage: true, defaultOn: true },
} as const;

describe('D2-c1 outgoing damage options: sheet and dialog parity', () => {
  it.each([
    ['proficiency', [OPTIONS.proficiency]],
    ['multiplier', [OPTIONS.multiplier]],
    ['multiplier and magic', [OPTIONS.magic]],
    ['every field on one option', [OPTIONS.all]],
    ['composition across options', [OPTIONS.proficiency, OPTIONS.multiplier, { ...OPTIONS.magic, id: 'smite2' }]],
  ] as const)('matches the rendered damage dialog and outgoing damage roll: %s', async (_name, options) => {
    for (const critical of [false, true]) {
      const transcripts: unknown[] = [];
      for (const version of [1, 2] as const) {
        const { body } = installFakeDom();
        const c = character({ rollOptions: options.map(option => ({ ...option })) } as Automation, version);
        const ui = render(c);
        await settle();
        expect(ui.bus.damage?.('Sword', critical)).toBe(true);
        await settle();
        const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
        for (const row of dialog.querySelectorAll('div.dh-roll-option-row')) {
          const box = row.querySelector('input[type="checkbox"]')!;
          if (!box.checked && !box.disabled) await box.toggle(true);
        }
        await settle();
        const rows = dialog.querySelectorAll('div.dh-roll-option-row').map(row => row.text());
        const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => /\d+d\d+/.test(text));
        const error = dialog.querySelector('div.error')?.text();
        const stress = c.stress.on;
        await dialog.buttons('Roll to chat')[0].click();
        await settle();
        expect(ui.rolls).toHaveLength(1);
        const [request] = ui.rolls;
        transcripts.push({ rows, preview, error, label: request.label, source: request.source, expression: request.expression,
          contributions: request.contributions?.map(part => [part.label, part.expression, part.notes]),
          stress: stressChange(c, stress, ui.commit, version) });
      }
      expect(transcripts[1]).toEqual(transcripts[0]);
    }
  });

  it('doubles, adds Proficiency dice and labels magic damage exactly like v1 for the real Smite and First Strike data', async () => {
    const first = { rollOptions: [{ id: 'first-strike', label: 'First Strike (double damage)', roll: 'damage', multiplier: 2 }] } as Automation;
    const smite = { rollOptions: [{ id: 'damage', label: 'Smite: double weapon damage (magic)', roll: 'damage',
      excludeRolls: ['spelldamage'], multiplier: 2, magicDamage: true, defaultOn: true }] } as Automation;
    for (const auto of [first, smite]) {
      const transcripts: unknown[] = [];
      for (const version of [1, 2] as const) {
        const { body } = installFakeDom();
        const c = character(auto, version);
        const ui = render(c);
        await settle();
        expect(ui.bus.damage?.('Sword')).toBe(true);
        await settle();
        const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
        const box = dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!;
        if (!box.checked) await box.toggle(true);
        await settle();
        await dialog.buttons('Roll to chat')[0].click();
        await settle();
        transcripts.push({ ...ui.rolls[0], ref: undefined, contributions: ui.rolls[0].contributions?.map(part => [part.label, part.expression, part.notes]) });
      }
      expect(transcripts[1]).toEqual(transcripts[0]);
    }
  });

  it.each([false, true])('blocks a multiplier on a host without roll multipliers like v1 (host supports: %s)', async supported => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({ rollOptions: [{ ...OPTIONS.multiplier }] } as Automation, version);
      const ui = render(c, supported);
      await settle();
      expect(ui.bus.damage?.('Sword')).toBe(true);
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      await dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      const button = dialog.buttons('Roll to chat')[0];
      transcripts.push({ disabled: button.disabled, error: dialog.querySelector('div.error')?.text() });
      if (!button.disabled) { await button.click(); await settle(); expect(ui.rolls).toHaveLength(1); }
      else expect(ui.rolls).toEqual([]);
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect(transcripts[0]).toMatchObject({ disabled: !supported });
  });

  it('carries attack Proficiency and the damage die to the damage roll like v1', async () => {
    const options = [{ id: 'honed', label: 'Honed', roll: 'attack', proficiency: 1, cost: { stress: 1 } },
      { id: 'big', label: 'Devastating', roll: 'attack', damageDie: 20, cost: { stress: 1 } },
      { id: 'bigger', label: 'Colossal', roll: 'attack', damageDie: 12, proficiency: 2 }];
    for (const chosen of [[0], [1], [2], [0, 1, 2]]) {
      const transcripts: unknown[] = [];
      for (const version of [1, 2] as const) {
        const { body } = installFakeDom();
        const c = character({ rollOptions: options.map(option => ({ ...option })) } as Automation, version);
        const ui = render(c);
        await settle();
        await ui.root.buttons('Equipment')[0].click();
        await settle();
        await ui.root.buttons().find(button => button.text().startsWith('Attack '))!.click();
        await settle();
        const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
        const rows = dialog.querySelectorAll('div.dh-roll-option-row');
        for (const index of chosen) await rows[index].querySelector('input[type="checkbox"]')!.toggle(true);
        await settle();
        const stress = c.stress.on;
        await dialog.buttons('Roll to chat')[0].click();
        await settle();
        expect(ui.rolls).toHaveLength(1);
        const [request] = ui.rolls;
        transcripts.push({ rows: rows.map(row => row.text()), source: request.source,
          stress: stressChange(c, stress, ui.commit, version) });
        // The chat card's Damage button reads these tags back: it opens the damage dialog with the carried values.
        const tags = request.source!.split(',');
        const proficiency = tags.find(tag => tag.startsWith('proficiency:'));
        const die = tags.find(tag => tag.startsWith('damageDie:'));
        expect(!!proficiency).toBe(chosen.some(index => options[index].proficiency));
        expect(!!die).toBe(chosen.some(index => options[index].damageDie));
      }
      expect(transcripts[1]).toEqual(transcripts[0]);
    }
  });

  it('carries the attack damage die and Proficiency into the damage dialog opened from the attack', async () => {
    const options = [{ id: 'big', label: 'Devastating', roll: 'attack', damageDie: 20, proficiency: 1 }];
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({ rollOptions: options.map(option => ({ ...option })) } as Automation, version);
      const ui = render(c);
      await settle();
      await ui.root.buttons('Equipment')[0].click();
      await settle();
      await ui.root.buttons().find(button => button.text().startsWith('Attack '))!.click();
      await settle();
      let dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      await dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      const attack = ui.rolls[0];
      const tags = attack.source!.split(',');
      const proficiency = Number(tags.find(tag => tag.startsWith('proficiency:'))!.split(':')[1]);
      const damageDie = Number(tags.find(tag => tag.startsWith('damageDie:'))!.split(':')[1]);
      expect(ui.bus.damage?.('Sword', false, undefined, proficiency, undefined, undefined, undefined, { damageDie })).toBe(true);
      await settle();
      dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      const damage = ui.rolls[1];
      transcripts.push({ attack: attack.source, label: damage.label, expression: damage.expression, source: damage.source,
        contributions: damage.contributions?.map(part => [part.label, part.expression]) });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect(JSON.stringify(transcripts[0])).toContain('d20');
  });
});

describe('D2-c1 maximizeDie parity', () => {
  const maximize = { id: 'maximum', label: 'Maximize a damage die', roll: 'damage', maximizeDie: true, cost: { stress: 1 } };
  const dagger: Weapon = { ...SWORD, name: 'Dagger', slot: 'Secondary', damage: '1d6' };

  it.each([
    ['the first die', [maximize], '0', false, undefined],
    ['the second die of a critical hit', [maximize], '1', true, undefined],
    ['composition with a doubling option and extra Proficiency', [maximize, { id: 'double', label: 'Double', roll: 'damage', multiplier: 2, proficiency: 1 }], '2', false, undefined],
    ['a weapon without damage dice', [maximize], '0', false, { ...SWORD, damage: '4' }],
  ] as const)('matches the Damage die control, preview and outgoing damage for %s', async (_name, options, choice, critical, weapon) => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({ rollOptions: options.map(option => ({ ...option })) } as Automation, version, weapon);
      c.proficiency.on = 2;
      const ui = render(c);
      await settle();
      expect(ui.bus.damage?.('Sword', critical)).toBe(true);
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      for (const row of dialog.querySelectorAll('div.dh-roll-option-row')) await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      const control = () => dialog.querySelectorAll('select').find(select => select.ariaLabel === 'Damage die to maximize')!;
      const choices = control() ? control().querySelectorAll('option').map(option => [option.value, option.text()]) : [];
      if (control() && choices.some(([value]) => value === choice)) { control().value = choice; await control().dispatch('change'); await settle(); }
      const rows = dialog.querySelectorAll('div.dh-roll-option-row').map(row => row.text());
      const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => /\d/.test(text) && !text.startsWith('Applied'));
      const send = dialog.buttons('Roll to chat')[0];
      const state = { disabled: send.disabled, error: dialog.querySelector('div.error')?.text() };
      if (!send.disabled) { await send.click(); await settle(); }
      const [request] = ui.rolls;
      transcripts.push({ choices, rows, preview, state, request: request && { label: request.label, expression: request.expression, source: request.source,
        contributions: request.contributions?.map(part => [part.label, part.expression, part.notes]) } });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
  });

  it('keeps the control pointed at a valid die as the damage expression changes', async () => {
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({ rollOptions: [{ ...maximize }, { id: 'more', label: 'More', roll: 'damage', proficiency: 2 }] } as Automation, version);
      const ui = render(c);
      await settle();
      expect(ui.bus.damage?.('Sword')).toBe(true);
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const rows = dialog.querySelectorAll('div.dh-roll-option-row');
      await rows[0].querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      const select = dialog.querySelectorAll('select').find(item => item.ariaLabel === 'Damage die to maximize')!;
      expect(select.querySelectorAll('option').length).toBe(2);
      select.value = '1'; await select.dispatch('change');
      await rows[1].querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      expect(select.querySelectorAll('option').length).toBe(4);
      expect(select.value).toBe('1');
    }
  });

  it('is offered on damage rolls only', async () => {
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({ rollOptions: [{ ...maximize, roll: 'attack' }] } as Automation, version);
      c.activeWeapons.push({ ...dagger });
      const ui = render(c);
      await settle();
      await ui.root.buttons('Equipment')[0].click();
      await settle();
      await ui.root.buttons().find(button => button.text().startsWith('Attack '))!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      expect(dialog.querySelectorAll('select').some(select => select.ariaLabel === 'Damage die to maximize')).toBe(false);
    }
  });
});

describe('D2-c1 secondaryWeaponDie parity', () => {
  const dagger: Weapon = { name: 'Dagger', slot: 'Secondary', damageType: 'phys', trait: 'Finesse', range: 'Melee', damage: '1d6+2', hands: 1, tier: 1 };
  it.each([
    ['a Secondary weapon with a die', { ...dagger }],
    ['a larger Secondary die', { ...dagger, damage: '2d10' }],
    ['no Secondary weapon', undefined],
    ['a Secondary weapon without a die', { ...dagger, damage: '4' }],
  ] as const)('matches the offered option, preview and damage roll with %s', async (_name, secondary) => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({ rollOptions: [{ id: 'secondary', label: 'Add a secondary weapon die', roll: 'damage', secondaryWeaponDie: true,
        cost: { hope: 1 } }, { id: 'plain', label: 'Plain', roll: 'damage', value: 1 }] } as Automation, version);
      if (secondary) c.activeWeapons.push({ ...secondary });
      const ui = render(c);
      await settle();
      expect(ui.bus.damage?.('Sword')).toBe(true);
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const rows = dialog.querySelectorAll('div.dh-roll-option-row').map(row => row.text());
      for (const row of dialog.querySelectorAll('div.dh-roll-option-row')) await row.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => /\d+d\d+/.test(text));
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      const [request] = ui.rolls;
      transcripts.push({ rows, preview, expression: request.expression, contributions: request.contributions?.map(part => [part.label, part.expression]) });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { rows: string[] }).rows.length).toBe(secondary && /d\d/.test(secondary.damage) ? 2 : 1);
  });

  it('rejects secondaryWeaponDie beside the dice fields it replaces', () => {
    expect(() => converted({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', secondaryWeaponDie: true, dice: '1d6' }] } as Automation)).toThrow(/dice/);
  });
});

describe('D2-c1 magicOnly: availability parity', () => {
  const magicSword: Weapon = { ...SWORD, name: 'Staff', damageType: 'magic', trait: 'Instinct' };

  it.each([[SWORD, 'physical'], [magicSword, 'magic']] as const)('offers a magicOnly damage option only for magic damage: %s weapon', async (weapon, kind) => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character({ rollOptions: [{ id: 'charge', label: 'Spend Charge', roll: 'damage', magicOnly: true, value: 10 }] } as Automation,
        version, weapon);
      const ui = render(c);
      await settle();
      expect(ui.bus.damage?.(weapon.name)).toBe(true);
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const rows = dialog.querySelectorAll('div.dh-roll-option-row').map(row => row.text());
      if (rows.length) {
        await dialog.querySelector('div.dh-roll-option-row')!.querySelector('input[type="checkbox"]')!.toggle(true);
        await settle();
        await dialog.buttons('Roll to chat')[0].click();
        await settle();
      }
      transcripts.push({ rows, expression: ui.rolls[0]?.expression });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { rows: string[] }).rows.length).toBe(kind === 'magic' ? 1 : 0);
  });

  it.each([[SWORD, false], [magicSword, true]] as const)('offers a magicOnly after-roll trigger like v1 for %s', async (weapon, shown) => {
    const trigger = { id: 'use', label: 'Jump Scare', on: 'damage', magicOnly: true, cost: { stress: 1 } };
    const message = (): RollMessage => ({ id: 1, ts: 1, fromId: 'me', from: 'Hero', kind: 'damage',
      label: `${weapon.name} damage`, expression: '1d8', rolls: [5], total: 5, source: 'damage', weapon: weapon.name, ref: 'r1' });
    const outcome: boolean[] = [];
    for (const version of [1, 2] as const) {
      installFakeDom();
      const c = character({ rollTriggers: [trigger] } as Automation, version, weapon);
      const roll = message();
      if (version === 1) {
        outcome.push(availableRollTriggers(c, { source: 'damage', hope: 0, fear: 0, total: 5, kind: 'damage', weapon: weapon.name })
          .some(item => item.trigger.id === 'use'));
      } else {
        const posted = postedRoll(c, roll)!;
        const views = await rollTriggerViews(sheetContext(c), sheetSources(c).sources, posted.roll, posted.meta, () => ({ actor: c.name }));
        outcome.push(views.some(view => view.rule.id === 'trigger-use'));
      }
    }
    expect(outcome).toEqual([shown, shown]);
  });

  it('rejects magicOnly on an attack option, where v1 reads a companion weapon the roll event does not describe as magic', () => {
    expect(() => converted({ rollOptions: [{ id: 'a', label: 'A', roll: 'attack', magicOnly: true, value: 1 }] } as Automation))
      .toThrow(/magicOnly/);
  });
});
