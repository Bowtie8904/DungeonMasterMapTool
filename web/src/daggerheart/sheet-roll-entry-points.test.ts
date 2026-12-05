// Rolls and stat sources the rendered sheet offers for automation sources, with test catalog entries: a card's Spellcast roll with its
// Spellcast Difficulty, the reaction roll a chat prompt opens, spell damage counted by the Spellcast trait, a resource roll paid in gold,
// and the stat source tooltip with a passive modifier the sheet cannot fold.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { sheetSources } from './automation/dispatch';
import type { Automation } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { withTexts } from '../test-support/automation-texts';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import { sharedText } from './text-catalog';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Entry = { id: string; name: string; text: string; automation?: Automation; domain?: string; level?: number; cardType?: string; recall?: number };
const entry = (category: string, id: string): Entry => testEntry<Entry>(category, id);
type RuleTexts = { id: string; texts?: Record<string, string>; steps: Array<Record<string, unknown>> };
const rule = (found: Entry, id: string) => (found.automation!.rules as unknown as RuleTexts[]).find(item => item.id === id)!;
const rollToChat = () => sharedText('rollDialog.go');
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
  const commit = vi.fn(async (_request: CommitRequest) => true);
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onLog: () => {},
    onCommit: commit, actorId: 'hero' }) as unknown as FakeElement;
  return { bus, rolls, commit, root };
}

const backdrop = (body: FakeElement) => body.querySelector('div.dh-rolldlg-backdrop')!;

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('Spellcast rolls of v2 cards', () => {
  it('the card\'s Spellcast roll carries its Spellcast Difficulty', async () => {
    const { body } = installFakeDom();
    const found = entry('domain-cards', 'test-spellcast-difficulty-card');
    const c = hero(sheet => { sheet.loadout = [card(found.id, { spellcast: 'Instinct' })]; });
    const ui = render(c);
    await settle();
    await ui.root.buttons(sharedText('sheet.tab.cards'))[0].click();
    await settle();
    await ui.root.buttons(sharedText('sheet.cards.spellcast'))[0].click();
    await settle();
    await backdrop(body).buttons(rollToChat())[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].difficulty).toBe(found.automation!.presentation!.spellcastDifficulty);
    expect(ui.rolls[0].source!.split(',')).toEqual(expect.arrayContaining(['spellcast', 'trait:Instinct', `card:${found.name}`]));
  });
});

describe('reaction rolls from a chat prompt', () => {
  it('opens the trait\'s roll dialog as a reaction', async () => {
    const { body } = installFakeDom();
    const ui = render(hero());
    await settle();
    expect(ui.bus.reactionRoll!('Agility', 'Agility')).toBe(true);
    await settle();
    await backdrop(body).buttons(rollToChat())[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    // The dialog sends a reaction roll of the trait, without the action tag.
    expect([ui.rolls[0].label, ui.rolls[0].source, ui.rolls[0].kind]).toEqual(['Agility', 'reaction', 'duality']);
    expect(ui.rolls[0].contributions!.map(part => part.label)).toContain('Agility trait');
  });
});

describe('spell damage counted by the Spellcast trait', () => {
  it('a summoned spirit\'s damage rolls one die per point of Spellcast trait', async () => {
    const { body } = installFakeDom();
    const found = entry('domain-cards', 'test-spellcast-damage-card');
    const summon = rule(found, 'action-use').steps.find(step => step.type === 'applyEffect')!.effect as { key: string; name: string };
    const damage = rule(found, 'trigger-damage');
    const dice = (damage.steps.find(step => step.type === 'requestDamage')!.dice as { sides: number }).sides;
    const c = hero(sheet => {
      sheet.loadout = [card(found.id)];
      sheet.effects = [{ id: 'spirit-1', key: summon.key, name: summon.name, kind: 'buff', until: 'rest', text: '' }] as never;
    });
    const ui = render(c);
    await settle();
    const id = 9900;
    const attack = { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: rule(found, 'action-attack').texts!.roll,
      expression: '1d12+1d12+3', rolls: [9, 4], total: 16, actorId: 'hero',
      source: `action,spellcast,trait:Instinct,featureAction:card:${found.name}:attack`,
      breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [9], total: 9 }, { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 }] } as RollMessage;
    const actions = await ui.bus.rollActions!(attack);
    const button = actions.map(action => (action.element as unknown as FakeElement).buttons()[0]).find(item => item.text().includes(damage.texts!.chatButton))!;
    const clicked = button.click();
    await settle();
    await backdrop(body).buttons(rollToChat())[0].click();
    await settle();
    await clicked;
    expect(ui.rolls).toHaveLength(1);
    // The hero's Spellcast trait (Instinct) is 3.
    expect(ui.rolls[0].expression).toMatch(new RegExp(`^3d${dice}`));
  });
});

describe('resource rolls', () => {
  it('rolls a die per handful of gold as magic damage, without an action tag', async () => {
    const { body } = installFakeDom();
    const found = entry('consumables', 'test-gold-roll-consumable');
    const throwRule = rule(found, 'action-throw');
    const chatRoll = throwRule.steps.find(step => step.type === 'requestChatRoll')!;
    const submit = throwRule.steps.find(step => step.type === 'requestAmount')!.submit as string;
    const c = hero(sheet => {
      sheet.inventory = [{ name: found.name, note: '', type: 'consumable', qty: 1, automation: found.automation }] as CharacterSheet['inventory'];
      sheet.gold = 30;
    });
    const ui = render(c);
    await settle();
    await ui.root.buttons(sharedText('sheet.tab.loot'))[0].click();
    await settle();
    void ui.root.buttons().find(button => button.text().includes(throwRule.texts!.button))!.click();
    await settle();
    const dialog = body.querySelectorAll('dialog').find(item => item.open)!;
    const amount = dialog.querySelector('input')!;
    amount.value = '2';
    await amount.dispatch('input');
    await dialog.buttons().find(button => button.text().startsWith(submit))!.click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].expression).toBe(`2d${chatRoll.sides}`);
    expect(ui.rolls[0].source).toBe('damage,magicdamage');
    expect(ui.bus.sent.get(ui.rolls[0].ref!)!.input.tags).toEqual(['damage', 'magicdamage']);
  });
});

describe('stat source tooltips', () => {
  const half = withTexts({ rules: [{ id: 'half', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: { expr: '1 / 2' } }] }] },
    'Test Half Step', 'Class') as unknown as Automation;

  it('lists a v2 modifier that is not whole as a problem instead of adding it', async () => {
    const { body: _body } = installFakeDom();
    const c = hero(sheet => { sheet.features = [{ source: 'Class', name: 'Test Half Step', text: '', automation: half }] as CharacterSheet['features']; });
    expect(sheetSources(c).problems).toEqual([]);
    const ui = render(c);
    await settle();
    const evasion = ui.root.querySelector('.v-e')!;
    expect(evasion.classList.contains('src-problem')).toBe(true);
    await evasion.dispatch('focus');
    const tooltip = ui.root.querySelector('.stat-tooltip')!;
    const problem = tooltip.querySelector('.sr.problem')!;
    expect(problem.text()).toContain('Test Half Step');
    expect(problem.title).toMatch(/whole|floor\(\) or ceil\(\)/);
    await evasion.dispatch('blur');
    expect(ui.root.querySelector('.stat-tooltip')).toBeNull();
  });
});
