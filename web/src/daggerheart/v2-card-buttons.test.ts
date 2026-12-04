import { afterEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, settle, type FakeElement } from '../automation-v2/test-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import type { Automation } from '../automation-v2/schema';
import FIXTURES from './__fixtures__/v2-card-buttons.json';
import { favoriteKey } from './quick-access';
import { renderSheetView } from './view';

// A v2 action rule replaces the card's prose control, so no card gets a second control for the same action.

/** Square Up: a Hope feature whose action spends 3 Hope; Quiet Ward: a spell whose action makes the Spellcast roll its text asks for. */
const automation = (name: keyof typeof FIXTURES) => structuredClone(FIXTURES[name]) as unknown as Automation;

function hopeSheet(): CharacterSheet {
  const c = emptyCharacter('Bram');
  c.mancer = { done: true };
  c.hope.on = 4;
  c.features = [{ source: 'Hope feature', name: 'Square Up', hope: true, cost: 3,
    text: '**Spend 3 Hope** to intimidate a target within Close range, making them temporarily *Vulnerable*.',
    automation: automation('squareUp') }];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function spellSheet(): CharacterSheet {
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.traits.find(trait => trait.name === 'Instinct')!.spellcast = true;
  c.loadout = [{ level: 1, domain: 'Arcana', type: 'Spell', name: 'Quiet Ward', text: 'Make a Spellcast roll against a target.',
    recall: 0, spellcast: 'Instinct', catalog: { category: 'domain-cards', id: 'quiet-ward', values: {} },
    automation: automation('quietWard') } as DomainCard];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** Button texts, without the quick-access card's description toggle (which shows the card's name). */
const buttonTexts = (node: FakeElement) => node.querySelectorAll('button')
  .filter(button => !button.classList.contains('quick-description-toggle')).map(button => button.text());
const featureCard = (root: FakeElement) => root.querySelectorAll('.feat').find(node => node.text().includes('Square Up'))!;

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('v2 card actions render once', () => {
  it('gives a Hope feature one spend control: its action row, without the plain Use button', async () => {
    installFakeDom();
    const root = renderSheetView({ character: hopeSheet(), onRoll: () => true }) as unknown as FakeElement;
    await settle();
    expect(buttonTexts(featureCard(root)).filter(text => /Square Up|Use|Hope/.test(text))).toEqual(['Square Up (3 Hope)']);
  });

  it('gives the Hope feature one spend control on the quick-access card too', async () => {
    installFakeDom();
    const c = hopeSheet();
    c.quickAccessFavorites = [favoriteKey('feature', c.features[0])];
    let content: FakeElement | undefined;
    renderSheetView({ character: c, onRoll: () => true, quickAccessVisible: () => true,
      onQuickAccess: node => { content = node as unknown as FakeElement; } });
    await settle();
    expect(buttonTexts(content!).filter(text => /Square Up|Use|Hope/.test(text))).toEqual(['Square Up (3 Hope)']);
  });

  it('keeps one plain Use button for a Hope feature without actions', async () => {
    installFakeDom();
    const c = hopeSheet();
    c.features[0].automation = { rules: [] } as unknown as Automation;
    expect(syncAutomationState(c)).toBeUndefined();
    const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as FakeElement;
    await settle();
    expect(buttonTexts(featureCard(root)).filter(text => /Square Up|Use|Hope/.test(text))).toEqual(['Use (3 Hope)']);
  });

  it('gives a Spellcast domain card one Spellcast control: its action, without the prose button', async () => {
    installFakeDom();
    const root = renderSheetView({ character: spellSheet(), onRoll: () => true,
      supportsDomainCardAutomation: () => true }) as unknown as FakeElement;
    await settle();
    await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
    await settle();
    expect(buttonTexts(root).filter(text => /Spellcast|Cast/.test(text))).toHaveLength(1);
  });
});
