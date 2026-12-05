import { describe, expect, it } from 'vitest';
import { defaultState, GameState, Token } from '../protocol';
import { lightsSeenBy } from './vision';

function light(id: string, ownerOnly?: boolean): GameState['lights'][number] {
  return { id, x: 0, y: 0, range: 100, brightness: 1, on: true, ...(ownerOnly === undefined ? {} : { ownerOnly }) };
}

function token(id: string, controlledBy: string[]): Token {
  return { id, x: 0, y: 0, sizeTiles: 1, rotationDeg: 0, controlledBy } as Token;
}

describe('owner-only lights', () => {
  const state: GameState = {
    ...defaultState(),
    tokens: [token('mine', ['me']), token('theirs', ['other'])],
    lights: [
      light('lamp'),
      light('token-light-theirs'),
      light('token-light-mine', true),
      light('equipment-torch-theirs', true),
      light('equipment-torch-gone', true),
    ],
  };
  const ids = (playerId: string) =>
    lightsSeenBy(state, (t) => !!t.controlledBy?.includes(playerId)).map((l) => l.id);

  it('shows an owner-only light only to the players controlling its token', () => {
    expect(ids('me')).toEqual(['lamp', 'token-light-theirs', 'token-light-mine']);
    expect(ids('other')).toEqual(['lamp', 'token-light-theirs', 'equipment-torch-theirs']);
    expect(ids('nobody')).toEqual(['lamp', 'token-light-theirs']);
  });

  it('keeps the light list as it is when no light is owner-only', () => {
    const plain = { ...state, lights: [light('lamp'), light('token-light-mine')] };
    expect(lightsSeenBy(plain, () => false)).toBe(plain.lights);
  });
});
