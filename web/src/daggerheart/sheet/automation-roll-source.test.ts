import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../automation-state';
import { emptyCharacter, type CharacterSheet } from '../data';
import type { ActiveEffect } from '../engine';
import { automationRollSource } from './automation-context';

function runner(effectText?: string): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.features = [{ source: 'Class', name: 'Runner', text: 'Run a straight path and attack along it.', automation: { rules: [] } }] as never;
  expect(syncAutomationState(c)).toBeUndefined();
  const origin = (c.features[0] as unknown as { instanceId: string }).instanceId;
  c.effects.push({ id: 'e1', name: 'Running', kind: 'buff', until: 'manual', source: 'Runner', sourceKey: origin,
    ...effectText && { text: effectText } } as unknown as ActiveEffect);
  return c;
}

describe('the source an effect\'s rule shows on hover', () => {
  it('is the feature that applied the effect when the effect has no text of its own', () => {
    expect(automationRollSource(runner(), { key: 'effect:e1' }))
      .toEqual({ name: 'Runner', text: 'Run a straight path and attack along it.', source: 'Class' });
  });

  it('is the effect itself when it has its own text', () => {
    expect(automationRollSource(runner('Keep running.'), { key: 'effect:e1' })).toMatchObject({ name: 'Running', text: 'Keep running.' });
  });
});
