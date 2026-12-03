import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { installFakeDom, settle, type FakeElement } from '../automation-v2/test-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import type { Automation } from './engine';
import { favoriteKey } from './quick-access';
import { renderSheetView } from './view';

// A converted (v2) source shows its actions exactly where its v1 counterpart did: a v2 action rule replaces the card's prose
// control as v1 `actions` do, so no card gets a second control for the same action.

type Version = 'v1' | 'v2';

/** Square Up as the v1 class catalog defines it: a Hope feature whose action spends 3 Hope. */
const SQUARE_UP_V1 = { actions: [{ id: 'use', label: 'Square Up',
  texts: { button: 'Square Up', chatButton: 'Square Up', roll: 'Square Up' }, cost: { hope: 3 } }] };

/** A spell whose v1 action makes the Spellcast roll the card text asks for. */
const WARD_V1 = { actions: [{ id: 'cast', label: 'Cast', actionRoll: { trait: 'spellcast' } }] };

const automation = (v1: object, version: Version, category: 'classes' | 'domain-cards') =>
  (version === 'v1' ? structuredClone(v1) : convertV1Automation(structuredClone(v1), category, '/automation')) as unknown as Automation;

function hopeSheet(version: Version): CharacterSheet {
  const c = emptyCharacter('Bram');
  c.mancer = { done: true };
  c.hope.on = 4;
  c.features = [{ source: 'Hope feature', name: 'Square Up', hope: true, cost: 3,
    text: '**Spend 3 Hope** to intimidate a target within Close range, making them temporarily *Vulnerable*.',
    automation: automation(SQUARE_UP_V1, version, 'classes') }];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function spellSheet(version: Version): CharacterSheet {
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.traits.find(trait => trait.name === 'Instinct')!.spellcast = true;
  c.loadout = [{ level: 1, domain: 'Arcana', type: 'Spell', name: 'Quiet Ward', text: 'Make a Spellcast roll against a target.',
    recall: 0, spellcast: 'Instinct', catalog: { category: 'domain-cards', id: 'quiet-ward', values: {} },
    automation: automation(WARD_V1, version, 'domain-cards') } as DomainCard];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** Button texts, without the quick-access card's description toggle (which shows the card's name). */
const buttonTexts = (node: FakeElement) => node.querySelectorAll('button')
  .filter(button => !button.classList.contains('quick-description-toggle')).map(button => button.text());
const featureCard = (root: FakeElement) => root.querySelectorAll('.feat').find(node => node.text().includes('Square Up'))!;

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('v2 card actions render once, where v1 rendered them', () => {
  it('gives a converted Hope feature one spend control: its action row, without the plain Use button', async () => {
    installFakeDom();
    const controls: Record<Version, string[]> = { v1: [], v2: [] };
    for (const version of ['v1', 'v2'] as const) {
      const root = renderSheetView({ character: hopeSheet(version), onRoll: () => true }) as unknown as FakeElement;
      await settle();
      controls[version] = buttonTexts(featureCard(root)).filter(text => /Square Up|Use|Hope/.test(text));
    }
    expect(controls.v1).toEqual(['Square Up (3 Hope)']);
    expect(controls.v2).toEqual(controls.v1);
  });

  it('gives the Hope feature one spend control on the quick-access card too', async () => {
    installFakeDom();
    const controls: Record<Version, string[]> = { v1: [], v2: [] };
    for (const version of ['v1', 'v2'] as const) {
      const c = hopeSheet(version);
      c.quickAccessFavorites = [favoriteKey('feature', c.features[0])];
      let content: FakeElement | undefined;
      renderSheetView({ character: c, onRoll: () => true, quickAccessVisible: () => true,
        onQuickAccess: node => { content = node as unknown as FakeElement; } });
      await settle();
      controls[version] = buttonTexts(content!).filter(text => /Square Up|Use|Hope/.test(text));
    }
    expect(controls.v1).toEqual(['Square Up (3 Hope)']);
    expect(controls.v2).toEqual(controls.v1);
  });

  it('keeps one plain Use button for a Hope feature without actions', async () => {
    installFakeDom();
    const c = hopeSheet('v2');
    c.features[0].automation = { rules: [] } as unknown as Automation;
    expect(syncAutomationState(c)).toBeUndefined();
    const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as FakeElement;
    await settle();
    expect(buttonTexts(featureCard(root)).filter(text => /Square Up|Use|Hope/.test(text))).toEqual(['Use (3 Hope)']);
  });

  it('gives a converted Spellcast domain card one Spellcast control: its action, without the prose button', async () => {
    installFakeDom();
    const controls: Record<Version, string[]> = { v1: [], v2: [] };
    for (const version of ['v1', 'v2'] as const) {
      const root = renderSheetView({ character: spellSheet(version), onRoll: () => true,
        supportsDomainCardAutomation: () => true }) as unknown as FakeElement;
      await settle();
      await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
      await settle();
      controls[version] = buttonTexts(root).filter(text => /Spellcast|Cast/.test(text));
    }
    expect(controls.v1).toHaveLength(1);
    expect(controls.v2).toEqual(controls.v1);
  });
});
