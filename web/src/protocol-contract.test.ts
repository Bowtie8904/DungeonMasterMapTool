import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import type { ServerMessage } from './protocol';
import type { DmServerMessage } from './dm-chat';

/**
 * The server message set shared with the host. `src/test/resources/protocol/server-messages.json` holds one sample of each
 * message record the host sends (written by `ServerMessageContractTest`); the player page and DM sheets handle
 * `ServerMessage`, the DM chat page `DmServerMessage`.
 */
const samples = JSON.parse(readFileSync(fileURLToPath(new URL('../../src/test/resources/protocol/server-messages.json', import.meta.url)),
  'utf8')) as Array<{ type: string }>;

/** Each type of `ServerMessage`, listed once; the compiler rejects a missing or unknown type. */
const PLAYER_TYPES = {
  catalogChanged: true, sheetChanged: true, hello: true, cardStock: true, partyInventory: true, linkedActors: true, roster: true,
  measurements: true, snapshot: true, delta: true, tokenMoved: true, ack: true, reject: true, clockSync: true, ping: true,
  pause: true, chat: true, chatDeleted: true, chatCleared: true, chatUpdate: true, handouts: true, handoutShow: true, roll: true,
  rollUpdate: true, audio: true, kicked: true, error: true, diceThrow: true, diceTable: true, diceStream: true, throwResult: true,
  dicePresets: true,
} as const satisfies Record<ServerMessage['type'], true>;

/** Each type of `DmServerMessage`, listed once. */
const DM_CHAT_TYPES = {
  dmChatHello: true, roster: true, dmHistory: true, chat: true, roll: true, chatActions: true, chatUpdate: true,
  rollUpdate: true, chatDeleted: true, chatCleared: true, cardStock: true, dmResult: true, ping: true, kicked: true, error: true,
  dicePresets: true, dmDamageTargets: true, dmDamage: true,
} as const satisfies Record<DmServerMessage['type'], true>;

const browserTypes = new Set([...Object.keys(PLAYER_TYPES), ...Object.keys(DM_CHAT_TYPES)]);

describe('server message contract', () => {
  it('has one sample per host message type', () => {
    const types = samples.map(sample => sample.type);
    expect(new Set(types).size).toBe(types.length);
  });

  it('declares every message type the host sends', () => {
    expect(samples.map(sample => sample.type).filter(type => !browserTypes.has(type))).toEqual([]);
  });

  it('receives only message types the host sends', () => {
    const sent = new Set(samples.map(sample => sample.type));
    expect([...browserTypes].filter(type => !sent.has(type))).toEqual([]);
  });
});
