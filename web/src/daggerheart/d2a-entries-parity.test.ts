// D2-a: end-to-end v1/v2 parity of the maintained entries that the trait-selector conversion completes
// (Cruel Precision: traitChoices; Versatile Fighter: chooseTrait and maximizeDie), on the real sheet and roll dialogs,
// including trait totals that carry v2 passive modifiers from the same and from other sources. The v1 half was retired
// with the v1 engine (task M2); the snapshots hold the transcripts v1 produced.
import { v1CatalogText } from '../catalog-fixtures';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertedFor } from '../automation-v2/test-texts';
import type { TextNames } from '../automation-v2/required-texts';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { Category } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type Weapon } from './data';
import type { Automation } from '../automation-v2/v1-types';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Sheet = ReturnType<typeof emptyCharacter>;

const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '2d8+1', hands: 1, tier: 1 };

function catalogAutomation(id: string): Automation {
  const entry = (JSON.parse(v1CatalogText('domain-cards.json')).entries as { id: string; automation: Automation }[]).find(item => item.id === id);
  if (!entry) throw new Error(`Missing ${id}`);
  return entry.automation;
}

// Task TX3a: named as the sheet row that holds it shows it.
function converted(automation: Automation, category: Category, names: TextNames): Automation {
  return convertedFor<Automation>(automation, category, names);
}

/** A sheet with the (converted) card under test, a second v2 source that raises traits, and a Sword. */
function sheet(card: Automation, name: string, extra?: (c: Sheet) => void): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.stress.on = 2; c.hope.slots = 6; c.stress.slots = 6;
  c.proficiency.on = 2;
  const set = (name: string, mod: number) => { c.traits.find(trait => trait.name === name)!.mod = mod; };
  set('Strength', 1); set('Agility', 1); set('Finesse', 2); set('Instinct', 0); set('Presence', -1); set('Knowledge', 2);
  const raise: Automation = { modifiers: [{ stat: 'trait.Agility', value: 3 }, { stat: 'trait.Strength', value: 1 }] };
  c.features = [{ source: 'Class', name: 'Raiser', text: '', automation: converted(raise, 'classes', { source: 'Raiser', origin: 'Class' }) }];
  c.loadout = [{ name, level: 3, domain: 'Blade', type: 'Ability', recall: 1, text: '', automation: converted(card, 'domain-cards', { source: name }) }];
  c.activeWeapons.push({ ...SWORD });
  extra?.(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: Sheet) {
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const bus = new SheetBus();
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; },
    onV2Commit: commit, supportsRollMultipliers: () => true }) as unknown as FakeElement;
  return { root, rolls, commit, bus };
}

/** Net Stress change of a send: v2 hands its operations to the host commit. */
function netStress(commit: ReturnType<typeof render>['commit']): number {
  let net = 0;
  for (const run of commit.mock.calls.flatMap(call => call[0].runs)) for (const op of run.result.operations) {
    const track = (op.resource as { resource?: { track?: string } } | undefined)?.resource?.track ?? (op.resource as { track?: string } | undefined)?.track;
    if (op.type === 'spend' && track === 'stress' && typeof op.amount === 'number') net += op.amount;
  }
  return net;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const options = (dialog: FakeElement) => dialog.querySelectorAll('select').map(select => ({
  label: select.getAttribute('aria-label'), value: select.value, options: select.querySelectorAll('option').map(option => option.text()) }));

async function openDamage(ui: ReturnType<typeof render>, c: Sheet): Promise<void> {
  expect(ui.bus.damage?.(c.activeWeapons[0].name)).toBe(true);
  await settle();
}

async function openAttack(ui: ReturnType<typeof render>): Promise<void> {
  await ui.root.buttons('Equipment')[0].click();
  await settle();
  await ui.root.buttons().find(button => button.text().startsWith('Attack '))!.click();
  await settle();
}

function requestOf(request: RollRequest | undefined) {
  return request && { label: request.label, source: request.source, expression: request.expression,
    contributions: request.contributions?.map(part => [part.label, part.expression, part.notes]) };
}

describe('D2-a Cruel Precision (traitChoices) on the real damage dialog', () => {
  const NAME = 'Cruel Precision';
  const card = () => catalogAutomation('cruel-precision');

  it('plays as v1 did, for every choice', async () => {
    const transcript: unknown[] = [];
    {
      for (const choice of [undefined, 'Agility', 'Finesse'] as const) {
        const { body } = installFakeDom();
        const c = sheet(card(), NAME);
        const ui = render(c);
        await settle();
        await openDamage(ui, c);
        const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
        const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Cruel Precision'))!;
        const rowText = row.text();
        const select = row.querySelector('select')!;
        const initial = select.value;
        if (choice) { select.value = choice; await select.dispatch('change'); await settle(); }
        const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => /\d+d\d+|Modifier/.test(text));
        const random = vi.spyOn(Math, 'random').mockReturnValue(0);
        await dialog.buttons('Roll to chat')[0].click();
        await settle();
        random.mockRestore();
        transcript.push({ rowText, initial, controls: options(row), preview, request: requestOf(ui.rolls[0]) });
      }
    }
    expect(transcript).toMatchSnapshot();
    const first = transcript[0] as { initial: string; controls: { options: string[] }[]; request: { expression: string } };
    expect(first.initial).toBe('Agility');
    expect(first.controls[0].options).toEqual(['Finesse (+2)', 'Agility (+4)']);
  });

  it.each([[0, 'Finesse'], [2, 'Finesse'], [3, 'Agility']] as const)('defaults to the highest total (the first listed trait on a tie) with a +%i Agility modifier on another source', async (modifier, expected) => {
    const transcripts: unknown[] = [];
    {
      const { body } = installFakeDom();
      const c = sheet(card(), NAME, sheetCharacter => {
        sheetCharacter.features = [];
        sheetCharacter.traits.find(trait => trait.name === 'Finesse')!.mod = 2;
        sheetCharacter.traits.find(trait => trait.name === 'Agility')!.mod = 0;
        if (modifier) sheetCharacter.features.push({ source: 'Class', name: 'Agile', text: '',
          automation: converted({ modifiers: [{ stat: 'trait.Agility', value: modifier }] }, 'classes', { source: 'Agile', origin: 'Class' }) });
      });
      const ui = render(c);
      await settle();
      await openDamage(ui, c);
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Cruel Precision'))!;
      transcripts.push({ controls: options(row), text: row.text() });
    }
    expect(transcripts[0]).toMatchSnapshot();
    expect((transcripts[0] as { controls: { value: string }[] }).controls[0].value).toBe(expected);
  });
});

describe('D2-a Versatile Fighter (chooseTrait and maximizeDie) on the real attack and damage dialogs', () => {
  const NAME = 'Versatile Fighter';
  const card = () => catalogAutomation('versatile-fighter');

  it('swaps the attack trait as v1 did', async () => {
    const transcript: unknown[] = [];
    {
      for (const choice of [undefined, 'Finesse', 'Knowledge', 'Presence'] as const) {
        const { body } = installFakeDom();
        const c = sheet(card(), NAME);
        const ui = render(c);
        await settle();
        await openAttack(ui);
        const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
        const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Versatile Fighter'))!;
        const rowText = row.text();
        const select = row.querySelector('select')!;
        const initial = select.value;
        if (choice) { select.value = choice; await select.dispatch('change'); await settle(); }
        const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => /Modifier/.test(text));
        const random = vi.spyOn(Math, 'random').mockReturnValue(0);
        await dialog.buttons('Roll to chat')[0].click();
        await settle();
        random.mockRestore();
        transcript.push({ rowText, initial, controls: options(row), preview, request: requestOf(ui.rolls[0]) });
      }
    }
    expect(transcript).toMatchSnapshot();
    const first = transcript[0] as { initial: string; controls: { options: string[] }[] };
    expect(first.initial).toBe('Agility');
    expect(first.controls[0].options).toEqual(['Agility (+4)', 'Strength (+2)', 'Finesse (+2)', 'Instinct (+0)', 'Presence (-1)', 'Knowledge (+2)']);
  });

  it('is offered on attacks only, not on a plain trait roll', async () => {
    const seen: boolean[] = [];
    {
      const { body } = installFakeDom();
      const c = sheet(card(), NAME);
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      seen.push(dialog.querySelectorAll('div.dh-roll-option-row').some(node => node.text().includes('Versatile Fighter')));
    }
    expect(seen).toEqual([false]);
  });

  it('maximizes the chosen damage die and pays Stress as v1 did', async () => {
    const transcript: unknown[] = [];
    const nets: number[] = [];
    {
      for (const die of [0, 1] as const) {
        const { body } = installFakeDom();
        const c = sheet(card(), NAME);
        const ui = render(c);
        await settle();
        await openDamage(ui, c);
        const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
        const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('maximum result of one damage die'))!;
        await row.querySelector('input[type="checkbox"]')!.toggle(true);
        await settle();
        const select = row.querySelector('select')!;
        select.value = String(die);
        await select.dispatch('change');
        await settle();
        const rowText = row.text();
        const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => /\d+d\d+/.test(text));
        const random = vi.spyOn(Math, 'random').mockReturnValue(0);
        await dialog.buttons('Roll to chat')[0].click();
        await settle();
        random.mockRestore();
        transcript.push({ rowText, controls: options(row), preview, request: requestOf(ui.rolls[0]) });
        if (die === 0) nets.push(netStress(ui.commit));
      }
    }
    expect(transcript).toMatchSnapshot();
    expect(nets).toEqual([1]);
    expect((transcript[1] as { request: { expression: string } }).request.expression).toContain('8');
  });
});
