/**
 * The recipe of a generated dice sound, as plain data (no Web Audio here, so it is unit tested): a short filtered noise
 * burst for the knock, optional ringing tones for hard finishes, and a low thump when a die lands on the table or a wall.
 *
 * - What was hit sets the character: the table is a dull knock with a thump, another die a short bright click, a wall a
 *   hollow knock.
 * - Die size sets the pitch: a d4 sounds higher than a d20.
 * - The finish sets the ring: matte is dry, glossy has a short tick, metal rings low and long, glass pings high.
 * - Strength sets the loudness, and a little randomness keeps repeated hits from sounding identical.
 */
import type { TraySides } from '../constants';
import type { DiceImpact, DieFinish, ImpactKind } from '../types';

/** A band of noise: centre frequency (Hz), filter Q, peak gain and decay time (s). */
export interface NoiseBurst { freq: number; q: number; gain: number; decay: number }
/** A sine tone: frequency (Hz), peak gain, decay time (s); `drop` lowers the pitch to this factor over the decay. */
export interface Tone { freq: number; gain: number; decay: number; drop?: number }
export interface DiceVoice { noise: NoiseBurst; tones: Tone[]; pan: number }

/** Pitch factor per die size: small dice sound higher. */
export const SIZE_PITCH: Record<TraySides, number> = { 4: 1.35, 6: 1.2, 8: 1.1, 10: 1, 12: 0.92, 20: 0.85 };

const KNOCK: Record<ImpactKind, NoiseBurst & { thump?: Tone }> = {
  floor: { freq: 1300, q: 1.3, gain: 1, decay: 0.045, thump: { freq: 150, gain: 0.55, decay: 0.035, drop: 0.6 } },
  die: { freq: 3300, q: 2.4, gain: 2.2, decay: 0.022 },
  wall: { freq: 750, q: 1, gain: 0.9, decay: 0.065, thump: { freq: 115, gain: 0.6, decay: 0.05, drop: 0.7 } },
};

/** The ringing partials of each finish: frequency ratios over `base` Hz, their gains and decay. */
const RING: Record<DieFinish, { base: number; ratios: number[]; gains: number[]; decay: number; dry: number }> = {
  matte: { base: 0, ratios: [], gains: [], decay: 0, dry: 0.8 },
  gloss: { base: 2500, ratios: [1], gains: [0.22], decay: 0.04, dry: 1 },
  metal: { base: 1750, ratios: [1, 2.76, 5.4], gains: [0.32, 0.18, 0.09], decay: 0.24, dry: 1 },
  glass: { base: 3500, ratios: [1, 2.32, 4.25], gains: [0.28, 0.16, 0.07], decay: 0.17, dry: 1 },
};

/** The voice of one impact. `rand` returns values in [0, 1) (randomness only varies the sound a little). */
export function diceVoice(impact: DiceImpact, rand: () => number = Math.random): DiceVoice {
  const pitch = SIZE_PITCH[impact.sides] * (0.94 + 0.12 * rand());
  const knock = KNOCK[impact.kind];
  const ring = RING[impact.finish];
  const loud = impact.strength ** 1.4;
  const noise: NoiseBurst = { freq: knock.freq * pitch, q: knock.q, gain: knock.gain * loud, decay: knock.decay * ring.dry };
  const tones: Tone[] = [];
  if (knock.thump && impact.kind !== 'die') tones.push({ ...knock.thump, freq: knock.thump.freq * pitch, gain: knock.thump.gain * loud });
  // Two dice knocking ring more than a die landing on felt-like wood, so the ring is quieter on the table and walls.
  const ringLevel = impact.kind === 'die' ? 1 : 0.6;
  ring.ratios.forEach((ratio, i) => tones.push({
    freq: ring.base * ratio * pitch, gain: ring.gains[i] * loud * ringLevel, decay: ring.decay * (1 - i * 0.2),
  }));
  return { noise, tones, pan: impact.x * 0.6 };
}

/** The longest any part of a voice sounds (s), for counting how many voices play at once. */
export function voiceLength(voice: DiceVoice): number {
  return Math.max(voice.noise.decay, ...voice.tones.map(t => t.decay));
}
