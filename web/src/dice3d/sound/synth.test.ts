import { describe, expect, it } from 'vitest';
import type { DiceImpact } from '../types';
import { MAX_IMPACT_AGE_MS, playable, volumeGain } from './dice-sounds';
import { diceVoice, voiceLength } from './synth';
import { TICK_MS } from '../constants';

const hit = (over: Partial<DiceImpact> = {}): DiceImpact => ({ tick: 100, kind: 'floor', sides: 12, finish: 'matte', strength: 0.6, x: 0, ...over });
const fixed = () => 0.5;

describe('generated dice sounds', () => {
  it('knocks with a thump on the table and walls, and clicks without one between dice', () => {
    expect(diceVoice(hit({ kind: 'floor' }), fixed).tones).toHaveLength(1);
    expect(diceVoice(hit({ kind: 'wall' }), fixed).tones).toHaveLength(1);
    expect(diceVoice(hit({ kind: 'die' }), fixed).tones).toHaveLength(0);
    expect(diceVoice(hit({ kind: 'die' }), fixed).noise.freq).toBeGreaterThan(diceVoice(hit({ kind: 'floor' }), fixed).noise.freq);
  });

  it('sounds higher for small dice, louder for hard hits, and pans with the die', () => {
    expect(diceVoice(hit({ sides: 4 }), fixed).noise.freq).toBeGreaterThan(diceVoice(hit({ sides: 20 }), fixed).noise.freq);
    expect(diceVoice(hit({ strength: 1 }), fixed).noise.gain).toBeGreaterThan(diceVoice(hit({ strength: 0.3 }), fixed).noise.gain);
    expect(diceVoice(hit({ x: -1 }), fixed).pan).toBeLessThan(0);
    expect(diceVoice(hit({ x: 1 }), fixed).pan).toBeGreaterThan(0);
  });

  it('rings long on metal, pings on glass and stays dry on matte', () => {
    const metal = diceVoice(hit({ finish: 'metal', kind: 'die' }), fixed);
    const glass = diceVoice(hit({ finish: 'glass', kind: 'die' }), fixed);
    const matte = diceVoice(hit({ finish: 'matte', kind: 'die' }), fixed);
    expect(matte.tones).toHaveLength(0);
    expect(voiceLength(metal)).toBeGreaterThan(voiceLength(glass));
    expect(voiceLength(glass)).toBeGreaterThan(voiceLength(matte));
    expect(glass.tones[0].freq).toBeGreaterThan(metal.tones[0].freq);
  });

  it('plays recent hits only, the strongest of each tick, kind and die size, in order', () => {
    const now = 1000;
    const old = hit({ tick: now - Math.ceil(MAX_IMPACT_AGE_MS / TICK_MS) - 1 });
    const soft = hit({ tick: now - 2, strength: 0.2 }), hard = hit({ tick: now - 2, strength: 0.9 });
    const other = hit({ tick: now - 5, kind: 'die' });
    expect(playable([old, soft, hard, other], now)).toEqual([other, hard]);
  });

  it('turns the volume slider into an output gain, silent at zero', () => {
    expect(volumeGain(0)).toBe(0);
    expect(volumeGain(0.5)).toBeLessThan(volumeGain(1));
    expect(volumeGain(2)).toBe(volumeGain(1));
  });
});
