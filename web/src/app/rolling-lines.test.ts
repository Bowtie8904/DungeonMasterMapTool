import { afterEach, expect, it, vi } from 'vitest';
import { sharedText } from '../daggerheart/text-catalog';
import type { DiceThrow } from '../dice3d/types';
import { installFakeDom, type FakeElement } from '../test-support/fake-dom';
import { chatHandlers } from './handlers/chat';
import { diceHandlers } from './handlers/dice';
import { routeMessage, type MessageHandlers } from './message-router';
import { RollingLines } from './rolling-lines';

afterEach(() => vi.unstubAllGlobals());

const lines = (rolling: RollingLines) => (rolling.element as unknown as FakeElement).children as FakeElement[];

it('adds one "is rolling" line per throw at the end of the log and removes it when the throw ends', () => {
  installFakeDom();
  const changed = vi.fn();
  const rolling = new RollingLines(changed);
  rolling.start('t1', 'Kael');
  rolling.start('t1', 'Kael');
  rolling.start('t2', 'Gamemaster');
  expect(lines(rolling).map(line => line.text())).toEqual([sharedText('chat.rolling', { name: 'Kael' }),
    sharedText('chat.rolling', { name: 'Gamemaster' })]);
  expect(lines(rolling)[0].querySelectorAll('i')).toHaveLength(3);
  expect(lines(rolling)[0].querySelector('.chat-rolling-dots')!.getAttribute('aria-hidden')).toBe('true');
  rolling.finish('t1');
  rolling.finish('unknown');
  expect(lines(rolling).map(line => line.dataset.throwId)).toEqual(['t2']);
  rolling.clear();
  expect(lines(rolling)).toEqual([]);
  expect(changed).toHaveBeenCalledTimes(4);
});

it('routes throws, table switches and streaming to the tray, and a roll card of a throw ends its throw', () => {
  const tray = { addThrow: vi.fn(), setTable: vi.fn(), setStream: vi.fn(), rollArrived: vi.fn() };
  const physicalRoller = { answered: vi.fn() };
  const chat = { log: [], add: vi.fn(), render: vi.fn(), refreshCardStock: vi.fn() };
  const sheets = { deliverRoll: vi.fn(), deliverRollUpdate: vi.fn() };
  const handlers = { ...chatHandlers({ store: { state: null, applyRollUpdate: vi.fn() }, chat, sheets, tray }),
    ...diceHandlers({ tray, physicalRoller }) } as MessageHandlers;
  const t: DiceThrow = { throwId: 't1', seq: 0, startTick: 5, rollerId: 'p1', rollerName: 'Kael', dice: [] };
  routeMessage(handlers, { type: 'diceThrow', ...t });
  routeMessage(handlers, { type: 'diceTable', enabled: false });
  routeMessage(handlers, { type: 'diceStream', on: true });
  routeMessage(handlers, { type: 'roll', id: 1, ts: 1, from: 'Kael', fromId: 'p1', expression: '1d6', rolls: [4], total: 4 } as never);
  routeMessage(handlers, { type: 'roll', id: 2, ts: 2, from: 'Kael', fromId: 'p1', expression: '1d6', rolls: [4], total: 4, throwId: 't1' } as never);
  expect(tray.addThrow).toHaveBeenCalledWith(t);
  expect(tray.setTable).toHaveBeenCalledWith(false);
  expect(tray.setStream).toHaveBeenCalledWith(true);
  expect(tray.rollArrived.mock.calls).toEqual([['t1']]);
  expect(chat.add).toHaveBeenCalledTimes(2);
});
