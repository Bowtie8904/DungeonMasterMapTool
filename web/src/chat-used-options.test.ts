import { describe, expect, it, vi } from 'vitest';
import { renderLogEntry } from './chat';
import { usedOptionCostText } from './chat-used-options';
import { installFakeDom, type FakeElement } from './test-support/fake-dom';
import type { RollMessage } from './protocol';
import { sharedPlural, sharedText } from './daggerheart/text-catalog';

const roll: RollMessage = { id: 1, ts: 0, fromId: 'p1', from: 'Lyra', kind: 'duality', label: 'Longbow - Attack',
  expression: '1d12+1d12+5', rolls: [9, 4], total: 18 };

describe('used roll options on a roll card', () => {
  it('lists each used option in its own row with its cost pills, between the roll and its buttons', () => {
    installFakeDom();
    try {
      const source = { name: 'Heartseeker Arrow', text: 'Proficiency doubled', source: 'Consumable' };
      const m: RollMessage = { ...roll, usedOptions: [
        { name: 'Heartseeker Arrow', costs: [{ kind: 'item', amount: 1, left: 2 }], rollSource: source },
        { name: 'Sharpshooter', costs: [{ kind: 'hope', amount: 1 }] },
        { name: 'Patron’s Pact', costs: [{ kind: 'resource', amount: 1, label: 'Favor' }, { kind: 'stress', amount: 1 }] },
        { name: 'Heartseeker Arrow loaded' },
      ] };
      const buttons = (() => { const node = document.createElement('div'); node.className = 'roll-actions'; return node; });
      const card = renderLogEntry({ kind: 'roll', m }, 'p1', undefined, undefined, buttons) as unknown as FakeElement;
      const rows = card.querySelectorAll('.roll-used-option');
      expect(rows.map(row => row.querySelector('.roll-used-name')!.text()))
        .toEqual(['Heartseeker Arrow', 'Sharpshooter', 'Patron’s Pact', 'Heartseeker Arrow loaded']);
      expect(rows.map(row => row.querySelectorAll('.roll-used-cost').map(pill => pill.text()))).toEqual([
        [sharedText('chat.roll.used.cost.item', { amount: 1, left: 2 })],
        [sharedPlural('chat.roll.used.cost.hope', 1, { amount: 1 })],
        [sharedText('chat.roll.used.cost.resource', { amount: 1, resource: 'Favor' }), sharedPlural('chat.roll.used.cost.stress', 1, { amount: 1 })],
        [],
      ]);
      expect(rows[0].querySelector('.roll-used-cost')!.classList.contains('item')).toBe(true);
      // The option with a source shows it on hover, as the roll area does.
      expect(rows[0].classList.contains('has-source-preview')).toBe(true);
      expect(rows[1].classList.contains('has-source-preview')).toBe(false);
      // The list sits after the roll's body and before its buttons.
      const order = (card.children as FakeElement[]).map(child => child.className);
      expect(order.indexOf('roll-used')).toBeGreaterThan(order.indexOf('roll-body'));
      expect(order.indexOf('roll-used')).toBe(order.indexOf('roll-actions') - 1);
    } finally { vi.unstubAllGlobals(); }
  });

  it('shows nothing for a roll without used options or a secret roll, and skips malformed entries', () => {
    installFakeDom();
    try {
      const plain = renderLogEntry({ kind: 'roll', m: roll }, 'p1') as unknown as FakeElement;
      expect(plain.querySelector('.roll-used')).toBeNull();
      const secret = renderLogEntry({ kind: 'roll', m: { ...roll, secret: true, usedOptions: [{ name: 'Trick' }] } }, 'p1') as unknown as FakeElement;
      expect(secret.querySelector('.roll-used')).toBeNull();
      const odd = renderLogEntry({ kind: 'roll', m: { ...roll, usedOptions: [{ name: ' ' }, { name: 'Trick',
        costs: [{ kind: 'gold', amount: 1 } as never, { kind: 'hope', amount: 2 }] }] } }, 'p1') as unknown as FakeElement;
      expect(odd.querySelectorAll('.roll-used-option').map(row => row.text()))
        .toEqual([`Trick${sharedPlural('chat.roll.used.cost.hope', 2, { amount: 2 })}`]);
    } finally { vi.unstubAllGlobals(); }
  });

  it('names the last consumable instead of zero left', () => {
    expect(usedOptionCostText({ kind: 'item', amount: 1, left: 0 })).toBe(sharedText('chat.roll.used.cost.itemLast', { amount: 1 }));
  });
});
