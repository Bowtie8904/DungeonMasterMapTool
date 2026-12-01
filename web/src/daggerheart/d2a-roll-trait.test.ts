// D2-a: `rollTrait` (chooseTrait) beside the rest of the roll pipeline, v1 against v2 on the real attack dialog:
// passive roll modifiers keyed to the new and the old trait, Experience, advantage, and several trait-swapping options.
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
type Version = 1 | 2;

const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '2d8+1', hands: 1, tier: 1 };
const FIGHTER = (() => {
  const path = fileURLToPath(new URL('../../../dmmap-daggerheart/domain-cards.json', import.meta.url));
  return (JSON.parse(readFileSync(path, 'utf8')).entries as { id: string; automation: Automation }[]).find(item => item.id === 'versatile-fighter')!.automation;
})();
const OTHER_SWAP: Automation = { rollOptions: [{ id: 'swap2', label: 'Other swap', roll: 'attack', weapon: 'any', chooseTrait: true, defaultOn: true }] };

const converted = (automation: Automation, category: Category): Automation =>
  convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'host', name: 'Host', automation }] }).entries[0].automation as unknown as Automation;

interface Card { name: string; automation: Automation; version: Version }
function sheet(cards: Card[], modifiers: Automation | undefined, modifierVersion: Version): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.stress.on = 2; c.hope.slots = 6; c.stress.slots = 6; c.proficiency.on = 2;
  const set = (name: string, mod: number) => { c.traits.find(trait => trait.name === name)!.mod = mod; };
  set('Strength', 1); set('Agility', 2); set('Finesse', 0); set('Instinct', 1); set('Presence', -1); set('Knowledge', 3);
  if (modifiers) c.features = [{ source: 'Class', name: 'Keyed', text: '', automation: modifierVersion === 1 ? modifiers : converted(modifiers, 'classes') }];
  c.loadout = cards.map(card => ({ name: card.name, level: 3, domain: 'Blade', type: 'Ability', recall: 1, text: '',
    automation: card.version === 1 ? card.automation : converted(card.automation, 'domain-cards') }));
  c.experiences = [{ name: 'Trail', mod: 2 }];
  c.activeWeapons.push({ ...SWORD });
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

interface Play { choices: Record<string, string>; experience?: boolean; advantage?: boolean }
async function play(c: Sheet, how: Play) {
  const { body } = installFakeDom();
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
    onV2Commit: commit }) as unknown as FakeElement;
  await settle();
  await root.buttons('Equipment')[0].click();
  await settle();
  await root.buttons().find(button => button.text().startsWith('Attack '))!.click();
  await settle();
  const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
  const rows = dialog.querySelectorAll('div.dh-roll-option-row');
  for (const [name, trait] of Object.entries(how.choices)) {
    const select = rows.find(row => row.text().includes(name))!.querySelector('select')!;
    select.value = trait;
    await select.dispatch('change');
  }
  if (how.experience) {
    // The Experience control is the select that lists the sheet's Experiences, not a trait choice of an option row.
    const select = dialog.querySelectorAll('select').find(candidate => candidate.querySelectorAll('option').some(option => option.text().startsWith('Trail')))!;
    select.value = '0';
    await select.dispatch('change');
  }
  if (how.advantage) await dialog.buttons().find(button => button.text().startsWith('Advantage'))!.click();
  await settle();
  const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => /Modifier/.test(text));
  // v2 rows follow the v1 rows in the dialog whatever their source order, so rows are compared as a set.
  const defaults = rows.map(row => `${row.text().split(' - ')[0]}=${row.querySelector('select')?.value}`).sort();
  vi.spyOn(Math, 'random').mockReturnValue(0);
  await dialog.buttons('Roll to chat')[0].click();
  await settle();
  vi.restoreAllMocks();
  const sent = rolls[0];
  return { preview, defaults, request: sent && { expression: sent.expression, source: sent.source,
    contributions: sent.contributions?.map(part => [part.label, part.expression]) } };
}

const KEYED: Automation = { modifiers: [{ roll: 'trait:Finesse', value: 2 }, { roll: 'trait:Strength', value: 5 }, { roll: 'trait:Knowledge', value: -1 }] } as unknown as Automation;

describe('D2-a rollTrait on the real attack dialog', () => {
  it.each(['Finesse', 'Strength', 'Knowledge', undefined] as const)(
    'applies the roll modifiers keyed to the chosen trait and drops the old trait\'s (%s)', async choice => {
      const results: unknown[][] = [[], []];
      for (const [slot, version] of ([1, 2] as const).entries()) for (const modifierVersion of [1, 2] as const) {
        const c = sheet([{ name: 'Versatile Fighter', automation: FIGHTER, version }], KEYED, version === 1 ? 1 : modifierVersion);
        results[slot].push(await play(c, { choices: choice ? { 'Versatile Fighter': choice } : {} }));
        if (version === 1) break;
      }
      expect(results[1][0]).toEqual(results[0][0]);
      expect(results[1][1]).toEqual(results[0][0]);
      const request = (results[0][0] as { request: { contributions: string[][] } }).request;
      const text = JSON.stringify(request.contributions);
      if (choice === 'Strength') expect(text).toContain('5');
    });

  it.each([{ experience: true }, { advantage: true }, { experience: true, advantage: true }])('combines a swapped trait with %o', async how => {
    const results: unknown[] = [];
    for (const version of [1, 2] as const) {
      const c = sheet([{ name: 'Versatile Fighter', automation: FIGHTER, version }], KEYED, version);
      results.push(await play(c, { choices: { 'Versatile Fighter': 'Finesse' }, ...how }));
    }
    expect(results[1]).toEqual(results[0]);
    const labels = (results[0] as { request: { contributions: string[][] } }).request.contributions.map(part => part[0]);
    expect(labels.some(label => label.startsWith('Finesse trait')), 'the swapped trait is rolled').toBe(true);
    expect(labels.some(label => label.startsWith('Experience - Trail')), 'Experience applies').toBe(!!how.experience);
    expect(labels.includes('Advantage'), 'advantage applies').toBe(!!how.advantage);
  });

  it.each([
    [1, 1], [1, 2], [2, 1], [2, 2],
  ] as const)('lets the first selected swap win with card versions %i then %i, whichever the version', async (first, second) => {
    const baseline = async (cards: Card[]) => play(sheet(cards, undefined, 1), { choices: { 'Versatile Fighter': 'Finesse', 'Other swap': 'Knowledge' } });
    const reference = await baseline([{ name: 'Versatile Fighter', automation: FIGHTER, version: 1 }, { name: 'Other Swap', automation: OTHER_SWAP, version: 1 }]);
    const mixed = await baseline([{ name: 'Versatile Fighter', automation: FIGHTER, version: first }, { name: 'Other Swap', automation: OTHER_SWAP, version: second }]);
    expect(mixed).toEqual(reference);
    // The Finesse swap of the first card is the one used: Finesse is worth 0, Knowledge 3.
    expect(JSON.stringify(reference.request!.contributions)).toContain('Finesse trait');
  });

  it.each([[1, 2], [2, 1]] as const)('follows source order when the second card swaps first (versions %i then %i)', async (first, second) => {
    const choices = { 'Versatile Fighter': 'Finesse', 'Other swap': 'Knowledge' };
    const order = (a: Version, b: Version): Card[] => [{ name: 'Other Swap', automation: OTHER_SWAP, version: a }, { name: 'Versatile Fighter', automation: FIGHTER, version: b }];
    const reference = await play(sheet(order(1, 1), undefined, 1), { choices });
    const mixed = await play(sheet(order(first, second), undefined, 1), { choices });
    expect(mixed).toEqual(reference);
    expect(JSON.stringify(reference.request!.contributions)).toContain('Knowledge trait');
  });
});
