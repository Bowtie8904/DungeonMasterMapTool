import { describe, expect, it } from 'vitest';
import { activeCardSources, copycatCost, prepareBorrowedCard, uniqueCopycatCandidates } from './copycat';
import { currentSession, startSession } from '../core/session';
import { emptyCharacter, type DomainCard } from './data';
import { applyRest } from './engine';

const card = (name: string, level = 3): DomainCard => ({ name, level, domain: 'Grace', type: 'Ability', recall: 1, text: '' });
const borrow = (copied: DomainCard) => {
  const c = emptyCharacter('Borrower');
  c.loadout = [{ ...card('Copycat', 8), borrowedCard: { sourceActorId: 'other', sourceActorName: 'Other', card: prepareBorrowedCard(copied) } }];
  return c;
};

describe('Copycat', () => {
  it('namespaces every v2 effect group of a borrowed card the same way and leaves mode groups', () => {
    const effect = (key: string, group: string, extra: object = {}) => ({ key, name: key, kind: 'buff', duration: 'rest', stacking: 'stack', group, ...extra });
    const copied = { ...card('Stances'), automation: { rules: [
      { id: 'enter', label: 'Enter', trigger: { type: 'action' }, steps: [
        { type: 'setMode', group: 'stance', mode: 'calm', effect: effect('Calm', 'stance', { automation: { rules: [{ id: 'inner', trigger: { type: 'action' },
          steps: [{ type: 'applyEffect', effect: effect('Inner', 'inner') }] }] } }) },
        { type: 'applyEffect', effect: effect('Aura', 'stance', { linked: { to: 'party', effect: effect('Shared', 'stance') } }) }] },
      { id: 'leave', label: 'Leave', trigger: { type: 'action' }, steps: [{ type: 'clearMode', group: 'stance' }] }] } } as never;
    const rules = (prepareBorrowedCard(copied).automation as unknown as { rules: Array<{ steps: Array<Record<string, any>> }> }).rules;
    const set = rules[0].steps[0];
    expect([set.group, rules[1].steps[0].group]).toEqual(['stance', 'stance']);
    expect(set.effect.group).toBe('Copycat_Stances_stance');
    expect(set.effect.automation.rules[0].steps[0].effect.group).toBe('Copycat_Stances_inner');
    expect(rules[0].steps[1].effect.group).toBe('Copycat_Stances_stance');
    expect(rules[0].steps[1].effect.linked.effect.group).toBe('Copycat_Stances_stance');
  });
  it('suspends borrowed automation while its source is disabled and restores it on enabling', () => {
    const c = borrow(card('Borrowed'));
    try {
      expect(activeCardSources(c).map(source => source.name)).toContain('Borrowed');
      currentSession().disabledActors = new Set(['other']);
      expect(activeCardSources(c).map(source => source.name)).not.toContain('Borrowed');
      expect(c.loadout[0].borrowedCard).toBeDefined();
      startSession();
      expect(activeCardSources(c).map(source => source.name)).toContain('Borrowed');
    } finally { startSession(); }
  });
  it('rounds half printed level up and offers unique other-actor cards in ascending level', () => {
    expect(Array.from({ length: 8 }, (_, i) => copycatCost(i + 1))).toEqual([1, 1, 2, 2, 3, 3, 4, 4]);
    const candidate = (actorId: string, name: string, level: number) => ({ actorId, actorName: actorId, card: card(name, level) });
    const choices = uniqueCopycatCandidates([
      candidate('other', 'Eight', 8), candidate('self', 'Mine', 1), candidate('other', 'Five', 5),
      candidate('third', 'Five', 5), candidate('other', 'One', 1), candidate('other', 'Nine', 9),
      { actorId: 'other', actorName: 'other', card: { ...card('Copycat', 8), automation: { rules: [{ id: 'use', trigger: { type: 'action' },
        steps: [{ type: 'borrowCard', prompt: 'Choose', maxLevel: 8, as: 'copied' }] }] } } },
    ], 'self', 8);
    expect(choices.map(choice => choice.card.name)).toEqual(['One', 'Five', 'Eight']);
    expect(choices[1].actorId).toBe('other');
  });

  it('rewrites nested featureAction and option tags', () => {
    const tags = { rules: [], notes: ['featureAction:card:Book/Spell:cast', 'option:card:Book/Spell:bonus'] };
    const copied: DomainCard = { ...card('Book'), spells: [{ name: 'Spell', text: '', automation: tags }] };
    expect(prepareBorrowedCard(copied).spells![0].automation!.notes![0]).toBe('featureAction:card:Copycat/Book/Spell:cast');
    expect(prepareBorrowedCard(copied).spells![0].automation!.notes![1]).toBe('option:card:Copycat/Book/Spell:bonus');
  });

  it.each(['short', 'long'] as const)('removes copied automation, effects and uses on %s rest, even vaulted', kind => {
    const c = borrow(card('Tokens'));
    c.effects.push({ id: 'copy', name: 'Copycat/Tokens: Bonus', kind: 'buff', until: 'manual' });
    c.usage['card:Copycat/Tokens'] = { used: 1, per: 'longRest' };
    c.usage['card:Copycat'] = { used: 1, per: 'longRest' };
    c.vault.push(c.loadout.pop()!);
    applyRest(c, kind);
    expect(c.vault[0].borrowedCard).toBeUndefined();
    expect(c.effects).toHaveLength(0);
    expect(c.usage).toEqual(kind === 'short' ? { 'card:Copycat': { used: 1, per: 'longRest' } } : {});
  });
});
