import { afterEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import type { Automation } from '../automation/schema';
import FIXTURES from '../test-support/fixtures/daggerheart/card-action-buttons.json';
import { favoriteKey } from './quick-access';
import { renderSheetView } from './view';
import { sharedPlural, sharedText } from './text-catalog';

// An action rule replaces the card's prose control, so no card gets a second control for the same action.

/** A Hope feature whose action (Stare Down) spends 3 Hope; Quiet Ward: a spell whose action makes the Spellcast roll its text asks for. */
const automation = (name: keyof typeof FIXTURES) => structuredClone(FIXTURES[name]) as unknown as Automation;

function hopeSheet(): CharacterSheet {
  const c = emptyCharacter('Bram');
  c.mancer = { done: true };
  c.hope.on = 4;
  c.features = [{ source: 'Hope feature', name: 'Test Hope Spend Feature', hope: true, cost: 3,
    text: '**Spend 3 Hope** to steady yourself.',
    automation: automation('hopeSpend') }];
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
/** The Hope-spending controls among a node's buttons: the action's button and the plain Use button. */
const spendTexts = (node: FakeElement) => buttonTexts(node)
  .filter(text => text.includes('Stare Down') || text.includes(sharedText('sheet.feature.use')));
/** The action button's label: the action's name with its cost of 3 Hope. */
const actionButton = () => sharedText('cost.withCost', { text: 'Stare Down',
  cost: sharedText('cost.part', { amount: 3, resource: sharedPlural('track.hope', 3) }) });
const featureCard = (root: FakeElement) => root.querySelectorAll('.feat').find(node => node.text().includes('Test Hope Spend Feature'))!;

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('v2 card actions render once', () => {
  it('gives a Hope feature one spend control: its action row, without the plain Use button', async () => {
    installFakeDom();
    const root = renderSheetView({ character: hopeSheet(), onRoll: () => true }) as unknown as FakeElement;
    await settle();
    expect(spendTexts(featureCard(root))).toEqual([actionButton()]);
  });

  it('gives the Hope feature one spend control on the quick-access card too', async () => {
    installFakeDom();
    const c = hopeSheet();
    c.quickAccessFavorites = [favoriteKey('feature', c.features[0])];
    let content: FakeElement | undefined;
    renderSheetView({ character: c, onRoll: () => true, quickAccessVisible: () => true,
      onQuickAccess: node => { content = node as unknown as FakeElement; } });
    await settle();
    expect(spendTexts(content!)).toEqual([actionButton()]);
  });

  it('keeps one plain Use button for a Hope feature without actions', async () => {
    installFakeDom();
    const c = hopeSheet();
    c.features[0].automation = { rules: [] } as unknown as Automation;
    expect(syncAutomationState(c)).toBeUndefined();
    const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as FakeElement;
    await settle();
    expect(spendTexts(featureCard(root))).toEqual([sharedText('cost.withCost',
      { text: sharedText('sheet.feature.use'), cost: sharedText('sheet.feature.hopeCost', { cost: 3 }) })]);
  });

  it('gives a Hope feature whose cost is paid on the roll cards no plain Use button', async () => {
    installFakeDom();
    const c = hopeSheet();
    c.features[0].automation = { rules: [{ id: 'trigger-steady', label: 'Steady',
      trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional', audience: 'any', scope: 'any' },
      steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 3 }],
      texts: { chatButton: 'Steady', reportTitle: 'Steady' } }] } as unknown as Automation;
    expect(syncAutomationState(c)).toBeUndefined();
    const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as FakeElement;
    await settle();
    expect(spendTexts(featureCard(root))).toEqual([]);
  });

  it('gives a Spellcast domain card one Spellcast control: its action, without the prose button', async () => {
    installFakeDom();
    const root = renderSheetView({ character: spellSheet(), onRoll: () => true }) as unknown as FakeElement;
    await settle();
    await root.querySelectorAll('button').find(button => button.text() === sharedText('sheet.tab.cards'))!.click();
    await settle();
    // The action's own button (labelled "Cast" by its automation) or the card's prose Spellcast button.
    expect(buttonTexts(root).filter(text => text === 'Cast' || text === sharedText('sheet.cards.spellcast'))).toEqual(['Cast']);
  });
});
