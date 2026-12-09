/**
 * The tray's own bookkeeping next to the Rapier world (still counters, nudges, frozen results). It is snapshotted and
 * restored together with the world, so a rewind brings back exactly the state the world had.
 */
import type { DiceThrow } from './types';

export interface DieMeta {
  /** Rapier body handle; restored worlds keep their handles, so this maps to the same body after a rewind. */
  handle: number;
  /** Consecutive ticks the die has been still. */
  still: number;
  nudges: number;
  /**
   * The pose the die has stayed near (position, then rotation quaternion) and the tick it was taken at, or -1 when
   * none is taken yet; see `REST_TICKS`.
   */
  rest: number[];
  restTick: number;
  /** The read value once the throw has stopped, else 0. */
  value: number;
}

export interface ThrowMeta {
  def: DiceThrow;
  dice: DieMeta[];
  /** The tick the throw stopped on (its dice froze), or -1 while rolling. */
  settledTick: number;
}

/** A deep copy of the bookkeeping (throw definitions are immutable and shared). */
export function cloneMeta(list: readonly ThrowMeta[]): ThrowMeta[] {
  return list.map(t => ({ def: t.def, settledTick: t.settledTick, dice: t.dice.map(d => ({ ...d, rest: [...d.rest] })) }));
}

/**
 * A seeded random source in [0, 1) for nudges (mulberry32 on 32-bit integer math), keyed by the throw, the die and
 * the nudge count, so every browser nudges the same die the same way.
 */
export function nudgeRandom(startTick: number, seq: number, die: number, nudge: number): () => number {
  let a = Math.imul(startTick % 0x100000000 | 0, 0x9e3779b1) ^ Math.imul(seq | 0, 0x85ebca6b)
    ^ Math.imul(die + 1, 0xc2b2ae35) ^ Math.imul(nudge + 1, 0x27d4eb2f);
  return () => {
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
