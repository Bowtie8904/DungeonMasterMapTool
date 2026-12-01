// D2-a: end-to-end v1/v2 parity of the maintained entries that the trait-selector conversion completes
// (Cruel Precision: traitChoices; Versatile Fighter: chooseTrait and maximizeDie), on the real sheet and roll dialogs,
// including trait totals that carry v1 and v2 passive modifiers from the same and from other sources.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { Category } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type Weapon } from './data';
import type { Automation } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Sheet = ReturnType<typeof emptyCharacter>;

const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '2d8+1', hands: 1, tier: 1 };

function catalogAutomation(id: string): Automation {
  const path = fileURLToPath(new URL('../../../dmmap-daggerheart/domain-cards.json', import.meta.url));
  const entry = (JSON.parse(readFileSync(path, 'utf8')).entries as { id: string; automation: Automation }[]).find(item => item.id === id);
  if (!entry) throw new Error(`Missing ${id}`);
  return entry.automation;
}

function converted(automation: Automation, category: Category): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'host', name: 'Host', automation }] }).entries[0].automation as unknown as Automation;
}

type Version = 1 | 2;
/** A sheet with the card under test, a second source that raises traits, and a Sword; each source is v1 or v2. */
function sheet(card: Automation, name: string, cardVersion: Version, modifierVersion: Version, extra?: (c: Sheet) => void): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.stress.on = 2; c.hope.slots = 6; c.stress.slots = 6;
  c.proficiency.on = 2;
  const set = (name: string, mod: number) => { c.traits.find(trait => trait.name === name)!.mod = mod; };
  set('Strength', 1); set('Agility', 1); set('Finesse', 2); set('Instinct', 0); set('Presence', -1); set('Knowledge', 2);
  const raise: Automation = { modifiers: [{ stat: 'trait.Agility', value: 3 }, { stat: 'trait.Strength', value: 1 }] };
  c.features = [{ source: 'Class', name: 'Raiser', text: '', automation: modifierVersion === 1 ? raise : converted(raise, 'classes') }];
  c.loadout = [{ name, level: 3, domain: 'Blade', type: 'Ability', recall: 1, text: '',
    automation: cardVersion === 1 ? card : converted(card, 'domain-cards') }];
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

/** Net Stress change of a send: v1 mutates the sheet, v2 hands its operations to the host commit. */
function netStress(c: Sheet, before: number, commit: ReturnType<typeof render>['commit'], version: Version): number {
  if (version === 1) return c.stress.on - before;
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

  it.each([[1, 1], [2, 1], [1, 2], [2, 2]] as const)('plays the same with card v%i and trait modifiers v%i, for every choice', async (cardVersion, modifierVersion) => {
    const transcripts: unknown[][] = [[], []];
    for (const version of [1, 2] as const) {
      for (const choice of [undefined, 'Agility', 'Finesse'] as const) {
        const { body } = installFakeDom();
        const c = sheet(card(), NAME, version === 1 ? 1 : cardVersion, version === 1 ? 1 : modifierVersion);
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
        transcripts[version - 1].push({ rowText, initial, controls: options(row), preview, request: requestOf(ui.rolls[0]) });
      }
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    const first = transcripts[0][0] as { initial: string; controls: { options: string[] }[]; request: { expression: string } };
    expect(first.initial).toBe('Agility');
    expect(first.controls[0].options).toEqual(['Finesse (+2)', 'Agility (+4)']);
  });

  it.each([[0, 'Finesse'], [2, 'Finesse'], [3, 'Agility']] as const)('defaults to the highest total (the first listed trait on a tie) with a +%i Agility modifier on another source', async (modifier, expected) => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = sheet(card(), NAME, version, version, sheetCharacter => {
        sheetCharacter.features = [];
        sheetCharacter.traits.find(trait => trait.name === 'Finesse')!.mod = 2;
        sheetCharacter.traits.find(trait => trait.name === 'Agility')!.mod = 0;
        if (modifier) sheetCharacter.features.push({ source: 'Class', name: 'Agile', text: '',
          automation: version === 1 ? { modifiers: [{ stat: 'trait.Agility', value: modifier }] }
            : converted({ modifiers: [{ stat: 'trait.Agility', value: modifier }] }, 'classes') });
      });
      const ui = render(c);
      await settle();
      await openDamage(ui, c);
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Cruel Precision'))!;
      transcripts.push({ controls: options(row), text: row.text() });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { controls: { value: string }[] }).controls[0].value).toBe(expected);
  });
});

describe('D2-a Versatile Fighter (chooseTrait and maximizeDie) on the real attack and damage dialogs', () => {
  const NAME = 'Versatile Fighter';
  const card = () => catalogAutomation('versatile-fighter');

  it.each([[1, 1], [2, 1], [1, 2], [2, 2]] as const)('swaps the attack trait the same with card v%i and trait modifiers v%i', async (cardVersion, modifierVersion) => {
    const transcripts: unknown[][] = [[], []];
    for (const version of [1, 2] as const) {
      for (const choice of [undefined, 'Finesse', 'Knowledge', 'Presence'] as const) {
        const { body } = installFakeDom();
        const c = sheet(card(), NAME, version === 1 ? 1 : cardVersion, version === 1 ? 1 : modifierVersion);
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
        transcripts[version - 1].push({ rowText, initial, controls: options(row), preview, request: requestOf(ui.rolls[0]) });
      }
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    const first = transcripts[0][0] as { initial: string; controls: { options: string[] }[] };
    expect(first.initial).toBe('Agility');
    expect(first.controls[0].options).toEqual(['Agility (+4)', 'Strength (+2)', 'Finesse (+2)', 'Instinct (+0)', 'Presence (-1)', 'Knowledge (+2)']);
  });

  it('is offered on attacks only, not on a plain trait roll', async () => {
    const seen: boolean[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = sheet(card(), NAME, version, version);
      const ui = render(c);
      await settle();
      await ui.root.querySelector('div.trait')!.click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      seen.push(dialog.querySelectorAll('div.dh-roll-option-row').some(node => node.text().includes('Versatile Fighter')));
    }
    expect(seen).toEqual([false, false]);
  });

  it.each([1, 2] as const)('maximizes the chosen damage die and pays Stress identically (modifiers v%i)', async modifierVersion => {
    const transcripts: unknown[][] = [[], []];
    const nets: number[] = [];
    for (const version of [1, 2] as const) {
      for (const die of [0, 1] as const) {
        const { body } = installFakeDom();
        const c = sheet(card(), NAME, version, version === 1 ? 1 : modifierVersion);
        const before = c.stress.on;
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
        transcripts[version - 1].push({ rowText, controls: options(row), preview, request: requestOf(ui.rolls[0]) });
        if (die === 0) nets.push(netStress(c, before, ui.commit, version));
      }
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect(nets).toEqual([1, 1]);
    expect((transcripts[0][1] as { request: { expression: string } }).request.expression).toContain('8');
  });
});
