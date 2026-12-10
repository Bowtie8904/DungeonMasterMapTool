import { describe, expect, it } from 'vitest';
import type { Operation, RuntimeContext, RuntimeSource } from '../../automation/runtime';
import { shortResourceLabel, usedOption, usedOptionCosts } from './used-options';

const source = { key: 'card:fane', name: 'Fane of the Wilds', kind: 'card', automation: { rules: [] } } as unknown as RuntimeSource;
const ctx = { actor: 'self', sources: {} } as unknown as RuntimeContext;
const spend = (resource: object, amount: number): Operation => ({ type: 'spend', resource: { resource }, amount } as unknown as Operation);

describe('used option costs', () => {
  it('merges the roller\'s spends per pool, then lists used-up items with what is left', () => {
    expect(usedOptionCosts(ctx, source, [
      spend({ actor: 'self', track: 'hope' }, 1),
      { type: 'consumeItem', source: 'item:arrow', amount: 1, before: 3, after: 2 } as unknown as Operation,
      spend({ actor: 'self', track: 'hope' }, 2),
      spend({ actor: 'self', track: 'stress' }, 1),
      spend({ actor: 'self', track: 'armor' }, 1),
      // Not costs of the option: another character's spend, a track that is not a cost, a gain.
      spend({ actor: 'ally', track: 'hope' }, 1),
      spend({ actor: 'self', track: 'hp' }, 1),
      { type: 'change', operation: 'gain', resource: { resource: { actor: 'self', track: 'hope' } }, amount: 1 } as unknown as Operation,
    ])).toEqual([{ kind: 'hope', amount: 3 }, { kind: 'stress', amount: 1 }, { kind: 'armor', amount: 1 },
      { kind: 'item', amount: 1, left: 2 }]);
  });

  it('names another resource by its label', () => {
    expect(usedOptionCosts(ctx, source, [spend({ actor: 'self', source: 'card:fane', resource: 'fane' }, 2)]))
      .toEqual([{ kind: 'resource', amount: 2, label: 'fane' }]);
  });

  it('drops the owning source\'s name from a resource label', () => {
    expect(shortResourceLabel('Fane of the Wilds tokens', 'Fane of the Wilds')).toBe('tokens');
    expect(shortResourceLabel('Favor', 'Patron’s Pact')).toBe('Favor');
    expect(shortResourceLabel('Fane of the Wilds', 'Fane of the Wilds')).toBe('Fane of the Wilds');
    expect(shortResourceLabel('Fanes', 'Fane')).toBe('Fanes');
  });

  it('leaves out an empty cost list and an absent source', () => {
    expect(usedOption('Trick', [])).toEqual({ name: 'Trick' });
    expect(usedOption('Trick', [{ kind: 'hope', amount: 1 }], { name: 'Trick', text: 'Rules', source: 'Class' }))
      .toEqual({ name: 'Trick', costs: [{ kind: 'hope', amount: 1 }], rollSource: { name: 'Trick', text: 'Rules', source: 'Class' } });
  });
});
