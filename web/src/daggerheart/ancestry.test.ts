import { describe, expect, it } from 'vitest';
import { rollTargets } from './engine';

describe('ancestry roll targets', () => {
  it('replaces action with reaction and keeps the mode ahead of bounded source descriptions', () => {
    const targets = ['spellcast', 'trait:Instinct', `card:${'Long spell name'.repeat(8)}`, 'action'];
    const reaction = rollTargets(targets, true);
    expect(reaction).not.toContain('action');
    expect(reaction).toContain('trait:Instinct');
    expect(reaction.join(',').slice(0, 80).split(',')).toContain('reaction');
    expect(rollTargets(reaction, false)).not.toContain('reaction');
    expect(rollTargets(reaction, false)[0]).toBe('action');
  });
});
