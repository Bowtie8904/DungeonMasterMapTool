import { describe, expect, it } from 'vitest';
import { coinCommand, emoteCommand } from './chat-command';
import type { Actor } from './protocol';
import { sharedText } from './daggerheart/text-catalog';

const actors: Actor[] = [
  { id: 'one', name: 'Old', ownerId: 'player', disabled: true },
  { id: 'two', name: 'Mara', ownerId: 'player' },
  { id: 'three', name: 'Rook', ownerId: 'player' },
];

describe('/coin', () => {
  it('rolls a d2 without words and prints two single words on the coin with them', () => {
    expect(coinCommand('/coin')).toEqual({ expression: '1d2' });
    expect(coinCommand('  /Coin   ')).toEqual({ expression: '1d2' });
    expect(coinCommand('/coin  left   right ')).toEqual({ expression: '1d2', coin: ['left', 'right'] });
    expect(coinCommand('/coin Überwältigend Nein')).toEqual({ expression: '1d2', coin: ['Überwältigend', 'Nein'] });
  });
  it('refuses one word, three words and words over 24 characters, and ignores other commands', () => {
    for (const bad of ['/coin left', '/coin a b c', `/coin ${'x'.repeat(25)} no`])
      expect(coinCommand(bad)).toEqual({ error: sharedText('chat.command.coinUsage') });
    expect(coinCommand('/coins')).toBeNull();
    expect(coinCommand('/roll 1d2')).toBeNull();
  });
});

describe('/em', () => {
  it('uses the first enabled character and sends readable text to older hosts', () => {
    expect(emoteCommand('/EM   says hello to the dogs.', actors)).toEqual({
      text: 'Mara says hello to the dogs.', emoteText: 'says hello to the dogs.',
    });
  });
  it('requires an action and an active character without treating other commands as emotes', () => {
    expect(emoteCommand('/em', actors)).toEqual({ error: sharedText('chat.command.emoteUsage') });
    expect(emoteCommand('/em waves', [])).toEqual({ error: sharedText('chat.command.emoteActor') });
    expect(emoteCommand('/emote waves', actors)).toBeNull();
    expect(emoteCommand('hello', actors)).toBeNull();
  });
});
