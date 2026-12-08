import { afterEach, describe, expect, it, vi } from 'vitest';
import type { LogEntry } from './chat';
import { CHAT_FILTER_KINDS, chatEntryShown, chatFilterKind, chatFilterMode, isOwnEntry, type ChatFilterMode } from './chat-filter';

const roll = (fields: Record<string, unknown>): LogEntry =>
  ({ kind: 'roll', m: { id: 1, ts: 1, fromId: 'p2', from: 'Bo', expression: '1d6', rolls: [3], total: 3, ...fields } }) as LogEntry;
const chat = (fields: Record<string, unknown>): LogEntry =>
  ({ kind: 'chat', m: { id: 1, ts: 1, fromId: 'p2', from: 'Bo', text: 'Hello', ...fields } }) as LogEntry;
const viewer = { playerId: 'p1', actorIds: new Set(['a1']), actorNames: new Set(['Mira']) };

afterEach(() => vi.unstubAllGlobals());

describe('chatFilterKind', () => {
  it('sorts player rolls by their roll tags', () => {
    expect(chatFilterKind(roll({ kind: 'duality', source: 'trait:Agility,action' }))).toBe('actionRolls');
    expect(chatFilterKind(roll({ kind: 'duality', source: 'reaction,trait:Agility,action' }))).toBe('reactionRolls');
    expect(chatFilterKind(roll({ kind: 'duality', source: 'spellcast,trait:Instinct,card:Bolt,action' }))).toBe('spellcastRolls');
    expect(chatFilterKind(roll({ kind: 'duality', source: 'attack,trait:Finesse,action', weapon: 'Dagger' }))).toBe('attackRolls');
    expect(chatFilterKind(roll({ source: 'damage,magicdamage' }))).toBe('damageRolls');
    expect(chatFilterKind(roll({}))).toBe('plainRolls');
    expect(chatFilterKind(roll({ kind: 'duality', deathMove: 'risk' }))).toBe('deathMoves');
  });

  it('keeps GM rolls apart and never filters whispered rolls', () => {
    expect(chatFilterKind(roll({ fromId: 'dm' }))).toBe('gmRolls');
    expect(chatFilterKind(roll({ fromId: 'dm', secret: true }))).toBe('gmSecretRolls');
    expect(chatFilterKind(roll({ fromId: 'dm', toId: 'p1' }))).toBeNull();
    expect(chatFilterKind(roll({ toId: 'dm', source: 'damage' }))).toBeNull();
  });

  it('sorts chat cards by what they report', () => {
    expect(chatFilterKind(chat({ partyEvent: { direction: 'put', category: 'gold', quantity: 2 } }))).toBe('partyInventory');
    expect(chatFilterKind(chat({ sharedCard: {} }))).toBe('offers');
    expect(chatFilterKind(chat({ tagTeamEvent: { kind: 'start', team: { participants: [] } } }))).toBe('tagTeam');
    expect(chatFilterKind(chat({ helpAlly: { helper: 'Bo', ally: 'Mira', die: 6, hopeSpent: 1 } }))).toBe('helpAlly');
    expect(chatFilterKind(chat({ emote: true }))).toBe('emotes');
    expect(chatFilterKind(chat({ fromId: 'dm', system: 'sceneEnd', text: 'SCENE ENDED\nx' }))).toBe('sceneBanners');
    expect(chatFilterKind(chat({ fromId: 'dm', system: 'shortRestFear', text: 'SHORT REST\nx' }))).toBe('gmRestFearRolls');
    expect(chatFilterKind(chat({ fromId: 'dm', system: 'longRestFear', text: 'LONG REST\nx' }))).toBe('gmRestFearRolls');
    expect(chatFilterKind(chat({ fromId: 'dm', reactionPrompt: { trait: 'Agility' } }))).toBe('reactionPrompts');
    expect(chatFilterKind(chat({ fromId: 'dm', groupActionPrompt: { id: 'g', trait: 'Agility' } }))).toBe('groupActionPrompts');
    expect(chatFilterKind(chat({ text: 'ACTION USED\nRally\nBo\n• Everyone gains a die' }))).toBe('actionReports');
    expect(chatFilterKind(chat({ text: 'ACTION USED\nDeath move - Blaze of Glory\nBo\n• Bo goes out', deathMoveReport: true }))).toBe('deathMoves');
  });

  it('always shows plain chat and whispers', () => {
    expect(chatFilterKind(chat({}))).toBeNull();
    expect(chatFilterKind(chat({ toId: 'p1', partyEvent: { direction: 'put', category: 'gold', quantity: 2 } }))).toBeNull();
  });
});

describe('chatEntryShown', () => {
  it('shows all, only the viewer\'s own, or none of a kind', () => {
    const mode = (value: ChatFilterMode) => () => value;
    const theirs = roll({ source: 'damage' });
    const ownBySender = roll({ source: 'damage', fromId: 'p1' });
    const ownByActor = roll({ source: 'damage', actorId: 'a1' });
    expect(chatEntryShown(theirs, viewer, mode('all'))).toBe(true);
    expect(chatEntryShown(theirs, viewer, mode('none'))).toBe(false);
    expect(chatEntryShown(ownBySender, viewer, mode('none'))).toBe(false);
    expect(chatEntryShown(theirs, viewer, mode('mine'))).toBe(false);
    expect(chatEntryShown(ownBySender, viewer, mode('mine'))).toBe(true);
    expect(chatEntryShown(ownByActor, viewer, mode('mine'))).toBe(true);
    expect(chatEntryShown(chat({}), viewer, mode('none'))).toBe(true);
  });

  it('counts help given to and Tag Teams joined by the viewer\'s characters as their own', () => {
    expect(isOwnEntry(chat({ helpAlly: { helper: 'Bo', ally: 'Mira', die: 6, hopeSpent: 1 } }), viewer)).toBe(true);
    expect(isOwnEntry(chat({ tagTeamEvent: { kind: 'pick', team: { participants: [{ actorId: 'a1' }] } } }), viewer)).toBe(true);
    expect(isOwnEntry(chat({ tagTeamEvent: { kind: 'pick', team: { participants: [{ actorId: 'a9' }] } } }), viewer)).toBe(false);
  });
});

describe('chatFilterMode', () => {
  it('defaults to all, and reads "mine" of a GM-only kind as none', () => {
    const stored = new Map([['dmmt.chatFilter.gmRolls', 'mine'], ['dmmt.chatFilter.emotes', 'mine'], ['dmmt.chatFilter.offers', 'bogus']]);
    vi.stubGlobal('localStorage', { getItem: (key: string) => stored.get(key) ?? null });
    expect(chatFilterMode('gmRolls')).toBe('none');
    expect(chatFilterMode('emotes')).toBe('mine');
    expect(chatFilterMode('offers')).toBe('all');
    expect(chatFilterMode('damageRolls')).toBe('all');
  });

  it('shows everything when browser storage is blocked', () => {
    vi.stubGlobal('localStorage', { getItem: () => { throw new Error('blocked'); } });
    expect(CHAT_FILTER_KINDS.every(kind => chatFilterMode(kind.key) === 'all')).toBe(true);
  });
});
