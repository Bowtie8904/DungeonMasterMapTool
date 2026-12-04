import { afterEach, describe, expect, it } from 'vitest';
import { currentSession, SheetSession, startSession } from './session';

afterEach(() => { startSession(); });

describe('sheet session', () => {
  it('clamps the GM Fear to a whole, non-negative count', () => {
    const session = new SheetSession();
    expect(session.gmFear).toBe(0);
    session.setGmFear(4.7);
    expect(session.gmFear).toBe(4);
    session.setGmFear(-2);
    expect(session.gmFear).toBe(0);
    session.setGmFear(undefined);
    expect(session.gmFear).toBe(0);
  });

  it('starts every connection with fresh state and the page token', () => {
    const first = startSession({ dmSheetToken: 'grant' });
    first.sheetVersions.set('actor', 'v1');
    first.rollClaims.claimed.add('roll|claim');
    first.setGmFear(3);
    expect(currentSession()).toBe(first);
    expect(first.dmSheetToken).toBe('grant');
    const next = startSession();
    expect(currentSession()).toBe(next);
    expect(next.dmSheetToken).toBeUndefined();
    expect(next.sheetVersions.size).toBe(0);
    expect(next.rollClaims.claimed.size).toBe(0);
    expect(next.gmFear).toBe(0);
  });

  it('treats an empty token as a player session', () => {
    expect(startSession({ dmSheetToken: '' }).dmSheetToken).toBeUndefined();
  });
});
