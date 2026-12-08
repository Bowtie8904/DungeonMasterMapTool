import { describe, expect, it } from 'vitest';
import type { DiceImpact } from '../types';
import { MAX_IMPACT_AGE_MS, playable, volumeGain } from './dice-sounds';
import { CHATTER_MIN, diceVoice, voiceLength } from './synth';
import { TICK_MS } from '../constants';

const hit = (over: Partial<DiceImpact> = {}): DiceImpact => ({ tick: 100, kind: 'floor', sides: 12, finish: 'matte', strength: 0.6, x: 0, ...over });
const fixed = () => 0.5;

describe('generated dice sounds', () => {
  it('thumps on the table and walls, and clicks brighter between dice where both dice ring', () => {
    const floor = diceVoice(hit({ kind: 'floor' }), fixed), wall = diceVoice(hit({ kind: 'wall' }), fixed);
    const die = diceVoice(hit({ kind: 'die' }), fixed);
    expect(Math.min(...floor.tones.map(t => t.freq))).toBeLessThan(300);
    expect(Math.min(...wall.tones.map(t => t.freq))).toBeLessThan(300);
    expect(Math.min(...die.tones.map(t => t.freq))).toBeGreaterThan(1000);
    expect(die.tones).toHaveLength(6);
    expect(die.bursts[0].freq).toBeGreaterThan(floor.bursts[0].freq);
  });

  it('sounds the same for every finish', () => {
    expect(diceVoice(hit({ finish: 'metal' }), fixed)).toEqual(diceVoice(hit({ finish: 'matte' }), fixed));
    expect(diceVoice(hit({ finish: 'glass', kind: 'die' }), fixed)).toEqual(diceVoice(hit({ finish: 'gloss', kind: 'die' }), fixed));
  });

  it('sounds higher for small dice, louder for hard hits, and pans with the die', () => {
    expect(diceVoice(hit({ sides: 4 }), fixed).bursts[0].freq).toBeGreaterThan(diceVoice(hit({ sides: 20 }), fixed).bursts[0].freq);
    expect(diceVoice(hit({ strength: 1 }), fixed).bursts[0].gain).toBeGreaterThan(diceVoice(hit({ strength: 0.3 }), fixed).bursts[0].gain);
    expect(diceVoice(hit({ x: -1 }), fixed).pan).toBeLessThan(0);
    expect(diceVoice(hit({ x: 1 }), fixed).pan).toBeGreaterThan(0);
  });

  it('chatters on an edge after a hard landing only, quieter and later', () => {
    const hard = diceVoice(hit({ strength: 0.9 }), fixed), soft = diceVoice(hit({ strength: CHATTER_MIN }), fixed);
    expect(soft.bursts).toHaveLength(1);
    expect(hard.bursts.length).toBeGreaterThan(1);
    expect(hard.bursts[1].at).toBeGreaterThan(0.01);
    expect(hard.bursts[1].gain).toBeLessThan(hard.bursts[0].gain);
    expect(diceVoice(hit({ kind: 'wall', strength: 0.9 }), fixed).bursts).toHaveLength(1);
  });

  it('varies from hit to hit but stays short', () => {
    let seed = 1;
    const rand = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
    const a = diceVoice(hit(), rand), b = diceVoice(hit(), rand);
    expect(a.tones[0].freq).not.toBe(b.tones[0].freq);
    expect(voiceLength(a)).toBeLessThan(0.15);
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
