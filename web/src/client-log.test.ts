import { describe as suite, expect, it } from 'vitest';
import { batched, describe, throttled } from './client-log';

suite('client log', () => {
  it('describes errors with their name, message and first stack frame', () => {
    const error = new Error('boom');
    error.stack = 'Error: boom\n    at roll (dice.ts:4:2)\n    at other';
    expect(describe(['Watch rules:', error])).toBe('Watch rules: Error: boom (at roll (dice.ts:4:2))');
  });

  it('describes objects as JSON', () => {
    expect(describe(['state', { a: 1 }])).toBe('state {"a":1}');
  });

  it('drops repeated messages and keeps to the per-minute limit', () => {
    const sent: string[] = [];
    let time = 1_000;
    const send = throttled((_level, message) => sent.push(message), () => time);
    send('warn', 'same', 'map');
    send('warn', 'same', 'map');
    for (let i = 0; i < 30; i++) send('warn', `line ${i}`, 'map');
    expect(sent.length).toBe(20);
    expect(sent.filter(m => m === 'same').length).toBe(1);
    time += 61_000;
    send('warn', 'same', 'map');
    expect(sent.at(-1)).toBe('same');
  });
});

suite('action log', () => {
  it('sends the actions of one burst as one batch', () => {
    const batches: string[][] = [];
    const timers: (() => void)[] = [];
    const report = batched(actions => batches.push(actions.map(a => a.label)), 1500, run => timers.push(run));
    report({ label: 'Roll', context: '' });
    report({ label: 'Spend Hope', context: 'Roll Agility' });
    expect(timers.length).toBe(1);
    timers[0]();
    report({ label: 'Close', context: '' });
    timers[1]();
    expect(batches).toEqual([['Roll', 'Spend Hope'], ['Close']]);
  });
});
