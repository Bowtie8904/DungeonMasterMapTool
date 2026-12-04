// Rolls and stat sources the rendered sheet offers for v2 sources: a v2 card's Spellcast roll with its Spellcast Difficulty, the
// reaction roll a chat prompt opens, spell damage counted by the Spellcast trait, a resource roll paid in gold, and the stat source
// tooltip with a passive v2 modifier the sheet cannot fold.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalog } from '../test-support/catalog-fixtures';
import { sheetSources } from '../automation-v2/dispatch';
import type { Automation } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { withTexts } from '../test-support/automation-texts';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Entry = { id: string; name: string; text: string; automation?: Automation; domain?: string; level?: number; cardType?: string; recall?: number };
const entry = (category: string, id: string): Entry => liveCatalog<{ entries: Entry[] }>(category).entries.find(item => item.id === id)!;
const card = (id: string, extra: Partial<DomainCard> = {}): DomainCard => {
  const found = entry('domain-cards', id);
  return { name: found.name, domain: found.domain!, level: found.level!, type: found.cardType as DomainCard['type'], recall: found.recall!,
    text: found.text, automation: found.automation as never, ...extra };
};

function hero(setup: (c: CharacterSheet) => void = () => {}): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  c.traits = c.traits.map(trait => trait.name === 'Instinct' ? { ...trait, mod: 3, spellcast: true } : trait);
  setup(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: CharacterSheet) {
  const bus = new SheetBus();
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onLog: () => {},
    onV2Commit: commit, actorId: 'hero' }) as unknown as FakeElement;
  return { bus, rolls, commit, root };
}

const backdrop = (body: FakeElement) => body.querySelector('div.dh-rolldlg-backdrop')!;

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('Spellcast rolls of v2 cards', () => {
  it('Invisibility: the card\'s Spellcast roll carries its Spellcast Difficulty', async () => {
    const { body } = installFakeDom();
    const c = hero(sheet => { sheet.loadout = [card('invisibility', { spellcast: 'Instinct' })]; });
    const ui = render(c);
    await settle();
    await ui.root.buttons('Domain Cards')[0].click();
    await settle();
    await ui.root.buttons('Spellcast roll')[0].click();
    await settle();
    await backdrop(body).buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].difficulty).toBe(10);
    expect(ui.rolls[0].source!.split(',')).toEqual(expect.arrayContaining(['spellcast', 'trait:Instinct', 'card:Invisibility']));
  });
});

describe('reaction rolls from a chat prompt', () => {
  it('opens the trait\'s roll dialog as a reaction', async () => {
    const { body } = installFakeDom();
    const ui = render(hero());
    await settle();
    expect(ui.bus.reactionRoll!('Agility', 'Agility')).toBe(true);
    await settle();
    await backdrop(body).buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    // The dialog sends a reaction roll of the trait, without the action tag.
    expect([ui.rolls[0].label, ui.rolls[0].source, ui.rolls[0].kind]).toEqual(['Agility', 'reaction', 'duality']);
    expect(ui.rolls[0].contributions!.map(part => part.label)).toContain('Agility trait');
  });
});

describe('spell damage counted by the Spellcast trait', () => {
  it('Midnight Spirit: the spirit\'s damage rolls one d6 per point of Spellcast trait', async () => {
    const { body } = installFakeDom();
    const c = hero(sheet => {
      sheet.loadout = [card('midnight-spirit')];
      sheet.effects = [{ id: 'spirit-1', key: 'Midnight Spirit', name: 'Midnight Spirit', kind: 'buff', until: 'rest', text: '' }] as never;
    });
    const ui = render(c);
    await settle();
    const id = 9900;
    const attack = { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Midnight Spirit: attack Spellcast',
      expression: '1d12+1d12+3', rolls: [9, 4], total: 16, actorId: 'hero',
      source: 'action,spellcast,trait:Instinct,featureAction:card:Midnight Spirit:attack',
      breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [9], total: 9 }, { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 }] } as RollMessage;
    const actions = await ui.bus.v2RollActions!(attack);
    const button = actions.map(action => (action.element as unknown as FakeElement).buttons()[0]).find(item => item.text().startsWith('Midnight Spirit damage'))!;
    const clicked = button.click();
    await settle();
    await backdrop(body).buttons('Roll to chat')[0].click();
    await settle();
    await clicked;
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].expression).toMatch(/^3d6/);
  });
});

describe('resource rolls', () => {
  it('Gambler\'s Fallacy: rolls a d20 per handful of gold as magic damage, without an action tag', async () => {
    const { body } = installFakeDom();
    const c = hero(sheet => {
      const found = entry('consumables', 'gamblers-fallacy');
      sheet.inventory = [{ name: found.name, note: '', type: 'consumable', qty: 1, automation: found.automation }] as CharacterSheet['inventory'];
      sheet.gold = 30;
    });
    const ui = render(c);
    await settle();
    await ui.root.buttons('Loot')[0].click();
    await settle();
    void ui.root.buttons().find(button => button.text().startsWith('Throw the jar'))!.click();
    await settle();
    const dialog = body.querySelectorAll('dialog').find(item => item.open)!;
    const amount = dialog.querySelector('input')!;
    amount.value = '2';
    await amount.dispatch('input');
    await dialog.buttons().find(button => button.text().startsWith('Spend'))!.click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].expression).toBe('2d20');
    expect(ui.rolls[0].source).toBe('damage,magicdamage');
    expect(ui.bus.sent.get(ui.rolls[0].ref!)!.input.tags).toEqual(['damage', 'magicdamage']);
  });
});

describe('stat source tooltips', () => {
  const half = withTexts({ rules: [{ id: 'half', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: { expr: '1 / 2' } }] }] },
    'Half Step', 'Class') as unknown as Automation;

  it('lists a v2 modifier that is not whole as a problem instead of adding it', async () => {
    const { body: _body } = installFakeDom();
    const c = hero(sheet => { sheet.features = [{ source: 'Class', name: 'Half Step', text: '', automation: half }] as CharacterSheet['features']; });
    expect(sheetSources(c).problems).toEqual([]);
    const ui = render(c);
    await settle();
    const evasion = ui.root.querySelector('.v-e')!;
    expect(evasion.classList.contains('src-problem')).toBe(true);
    await evasion.dispatch('focus');
    const tooltip = ui.root.querySelector('.stat-tooltip')!;
    const problem = tooltip.querySelector('.sr.problem')!;
    expect(problem.text()).toContain('Half Step');
    expect(problem.title).toMatch(/whole|floor\(\) or ceil\(\)/);
    await evasion.dispatch('blur');
    expect(ui.root.querySelector('.stat-tooltip')).toBeNull();
  });
});
