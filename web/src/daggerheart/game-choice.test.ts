import { afterEach, describe, expect, it, vi } from 'vitest';
import { characterChoice, characterOption } from './game-choice';
import { installFakeDom, type FakeElement } from '../test-support/fake-dom';
import { mockCharacter } from './data';
import { openHelpAlly } from './help-ally';
import { sharedText } from './text-catalog';
import { actorIdentities } from './online-sheet-options';

afterEach(() => vi.unstubAllGlobals());

describe('character picker', () => {
  it('shows identity only: no HP, Stress, Hope, Armor or level even when the snapshot has them', () => {
    installFakeDom();
    const snapshot = { id: 'ally', name: 'Ava', level: 7, tier: 3,
      tracks: { hp: { marked: 5, max: 6 }, stress: { marked: 4, max: 6 }, armor: { marked: 2, max: 3 }, hope: { current: 1, max: 6 } },
      conditions: ['Vulnerable'], effects: [{ id: 'e', key: 'restrained' }] };
    const option = characterOption(snapshot, { image: 'ava.png', color: '#336699', mine: true });
    expect(option).toEqual({ id: 'ally', label: 'Ava', portrait: { image: 'ava.png', color: '#336699' }, marker: sharedText('choice.you') });
    const picker = characterChoice({ label: 'Ally', options: [option, characterOption({ id: 'b', name: 'Bo' })] });
    const rows = (picker.element as unknown as FakeElement).querySelectorAll('.choice-person');
    expect(rows.map(row => row.text())).toEqual([`Ava${sharedText('choice.you')}`, 'BBo']);
    for (const row of rows) expect(row.text()).not.toMatch(/\d|HP|Stress|Hope|Armor|Vulnerable|restrained/i);
    expect(rows[0].title).toBe('');
  });

  it('keeps a target that cannot be chosen listed with its reason', () => {
    installFakeDom();
    const picker = characterChoice({ label: 'Ally', options: [characterOption({ id: 'a', name: 'Ava' }, undefined, 'Out of range')] });
    const row = (picker.element as unknown as FakeElement).querySelector('.choice-person')!;
    expect([row.getAttribute('aria-disabled'), row.title]).toEqual(['true', 'Out of range']);
  });
});

describe('actor identities', () => {
  it('reads the portrait, the owning player colour and ownership of an actor', () => {
    const actors = [{ id: 'a', name: 'Ava', ownerId: 'me', artwork: 'ava.png' }, { id: 'b', name: 'Bo', ownerId: 'them' }, { id: 'n', name: 'Wisp', ownerId: '' }];
    const identities = actorIdentities(() => actors, { playerId: () => 'me', color: id => id === 'them' ? '#aa3300' : undefined });
    expect(['a', 'b', 'n', 'x'].map(identities)).toEqual([{ image: 'ava.png', mine: true }, { color: '#aa3300' }, {}, undefined]);
  });

  it('colours the actor of a player missing from the roster with the colour the actor carries', () => {
    const actors = [{ id: 'b', name: 'Bo', ownerId: 'away', ownerColor: '#2266aa' }, { id: 'c', name: 'Cy', ownerId: 'here', ownerColor: '#000000' }];
    const identities = actorIdentities(() => actors, { playerId: () => 'me', color: id => id === 'here' ? '#aa3300' : undefined });
    expect(['b', 'c'].map(identities)).toEqual([{ color: '#2266aa' }, { color: '#aa3300' }]);
  });

  it('shows the owning player colour on the ally rows of the Help an Ally dialog', () => {
    const dom = installFakeDom();
    const actors = [{ id: 'b', name: 'Bo', ownerId: 'away', ownerColor: '#2266aa' }];
    // The fake DOM drops inline styles; record the custom properties each element is given.
    const styles = new Map<FakeElement, Record<string, string>>();
    const doc = document as unknown as { createElement(tag: string): FakeElement };
    const create = doc.createElement;
    doc.createElement = tag => {
      const node = create(tag);
      node.style = { cssText: '', setProperty: (name: string, value: string) => styles.set(node, { ...styles.get(node), [name]: value }) } as never;
      return node;
    };
    openHelpAlly(dom.body as unknown as HTMLElement, mockCharacter(), () => actors, async () => {}, undefined, undefined,
      actorIdentities(() => actors, { playerId: () => 'me', color: () => undefined }));
    const portraits = dom.body.querySelectorAll('.choice-portrait');
    expect(portraits.map(portrait => styles.get(portrait)?.['--choice-portrait-color'])).toEqual(['#2266aa']);
  });
});
