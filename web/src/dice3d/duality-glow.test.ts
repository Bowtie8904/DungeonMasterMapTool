import { describe, expect, it } from 'vitest';
import { FrameStream, STREAM_GLOW } from './frame-stream';
import { dualityGlow } from './sim-engine';
import type { DiceThrow, DieRole, FrameDie } from './types';
import { glowLook } from './view/look';
import { TICK_HZ } from './constants';

const design = { body: '#000000', ink: '#ffffff', finish: 'matte' } as const;
const start = { p: [0, 4, 0], q: [0, 0, 0, 1], v: [0, 0, 0], w: [0, 0, 0] } as DiceThrow['dice'][number]['start'];
const duality = (roles: DieRole[], hidden = false): DiceThrow => ({ throwId: 't', seq: 1, startTick: 0, rollerId: 'p', rollerName: 'Kael',
  dice: roles.map(role => ({ sides: 12 as const, role, design, start, ...hidden && role !== 'other' ? { hidden: true as const } : {} })) });

describe('the duality glow', () => {
  it('lights the Hope die gold with Hope, the Fear die purple with Fear, and both gold on a critical', () => {
    const t = duality(['hope', 'fear', 'other']);
    expect(dualityGlow(t, [9, 4, 6], 10)).toEqual([{ color: 'gold', crit: false, age: 10 }, undefined, undefined]);
    expect(dualityGlow(t, [3, 8, 6], 10)).toEqual([undefined, { color: 'purple', crit: false, age: 10 }, undefined]);
    expect(dualityGlow(t, [7, 7, 1], 0)).toEqual([{ color: 'gold', crit: true, age: 0 }, { color: 'gold', crit: true, age: 0 }, undefined]);
  });

  it('leaves other throws and dice the page cannot read dark', () => {
    expect(dualityGlow(duality(['other', 'other']), [3, 3], 5)).toBeUndefined();
    expect(dualityGlow(duality(['hope', 'fear'], true), [9, 2], 5)).toBeUndefined();
  });

  it('fades the halo in, breathes, and bursts only during the first second of a critical', () => {
    expect(glowLook(0, false, 1).alpha).toBe(0);
    const settled = glowLook(TICK_HZ, false, 1);
    expect(settled.alpha).toBeCloseTo(0.55);
    expect(settled.burst).toBeUndefined();
    expect(glowLook(TICK_HZ, false, 0.5).alpha).toBeCloseTo(0.275);
    expect(glowLook(TICK_HZ / 2, true, 1).burst).toBeDefined();
    expect(glowLook(TICK_HZ, true, 1).burst).toBeUndefined();
  });

  it('streams the glow as a tenth entry of a glowing die', () => {
    const sent: Array<Record<string, unknown>> = [];
    const stream = new FrameStream(m => { sent.push(m); return true; });
    const die = (key: string, glow?: FrameDie['glow']): FrameDie => ({ key, sides: 12, design, hidden: false,
      position: [0, 1, 0], rotation: [0, 0, 0, 1], opacity: 1, ...glow && { glow } });
    stream.sample(4, { dice: [die('t:0', { color: 'gold', crit: false, age: 4 }), die('t:1', { color: 'gold', crit: true, age: 4 }),
      die('t:2', { color: 'purple', crit: false, age: 4 }), die('t:3')] });
    stream.flushIfDue(4, true);
    const d = (sent[0].frames as Array<{ d: unknown[][] }>)[0].d;
    expect(d.map(entry => entry[9])).toEqual([STREAM_GLOW.gold, STREAM_GLOW.crit, STREAM_GLOW.purple, undefined]);
    expect(d[3]).toHaveLength(9);
  });
});
