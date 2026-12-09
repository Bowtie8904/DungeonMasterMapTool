/**
 * The recipe of a generated dice sound, as plain data (no Web Audio here, so it is unit tested): resin dice on an oak
 * table. Every die sounds the same whatever its finish; only what was hit, the die size and the strength matter.
 *
 * - A hit is a short band of noise (the contact click), the die's own resonances (short decaying sines) and, on the
 *   table or a wall, the wood's body (a low thump and a woody tone).
 * - What was hit sets the character: the table a warm "tock", another die a bright click where both dice ring, a wall a
 *   hollow knock.
 * - Die size sets the pitch of the die: a d4 sounds higher than a d20. The table's body does not change with it.
 * - Each hit lands on a face, an edge or a corner (`bright`): corners click brighter and ring more, faces thump more. The
 *   die's resonances also vary a little per hit, so repeated hits never sound identical.
 * - A die landing hard rocks on an edge and taps once or twice more, quietly (edge chatter).
 * - Strength sets the loudness.
 *
 * Mirrored by `DiceSoundRecipe.java` (the DM's desktop app); change both together.
 */
import type { TraySides } from '../constants';
import type { DiceImpact, ImpactKind } from '../types';

/** A band of noise starting `at` s into the voice: centre frequency (Hz), filter Q, peak gain and decay time (s). */
export interface NoiseBurst { at: number; freq: number; q: number; gain: number; decay: number }
/** A sine tone starting `at` s into the voice: frequency (Hz), peak gain, decay (s); `drop` lowers the pitch to this factor. */
export interface Tone { at: number; freq: number; gain: number; decay: number; drop?: number }
export interface DiceVoice { bursts: NoiseBurst[]; tones: Tone[]; pan: number }

/** Pitch factor per die size: small dice sound higher. */
export const SIZE_PITCH: Record<TraySides, number> = { 2: 1.6, 4: 1.35, 6: 1.2, 8: 1.1, 10: 1, 12: 0.92, 20: 0.85 };

/** Every envelope rises in this time (s): fast, so a hit clicks. */
export const ATTACK_S = 0.0005;
/** Floor hits at least this strong rock on an edge afterwards (edge chatter). */
export const CHATTER_MIN = 0.3;

interface Band { freq: number; gain: number; decay: number }
/** The resonances of a resin die (Hz at pitch 1, gain, decay s). */
const MODES: Band[] = [{ freq: 2100, gain: 0.35, decay: 0.03 }, { freq: 3350, gain: 0.25, decay: 0.022 }, { freq: 5200, gain: 0.14, decay: 0.014 }];

/** Per kind of hit: the contact click, how loud the die rings, and the body of what was hit. */
const KIND: Record<ImpactKind, { click: { freq: number; q: number; gain: number; decay: number }; ring: number; body: (Band & { drop?: number })[] }> = {
  floor: { click: { freq: 1800, q: 0.9, gain: 1, decay: 0.01 }, ring: 0.55,
    body: [{ freq: 210, gain: 0.5, decay: 0.045, drop: 0.85 }, { freq: 470, gain: 0.22, decay: 0.03 }] },
  die: { click: { freq: 4800, q: 1.4, gain: 1.4, decay: 0.005 }, ring: 1, body: [] },
  wall: { click: { freq: 1200, q: 0.8, gain: 0.9, decay: 0.014 }, ring: 0.45,
    body: [{ freq: 150, gain: 0.55, decay: 0.06, drop: 0.8 }, { freq: 340, gain: 0.25, decay: 0.04 }] },
};

/** The voice of one impact. `rand` returns values in [0, 1) (randomness only varies the sound a little). */
export function diceVoice(impact: DiceImpact, rand: () => number = Math.random): DiceVoice {
  const chatter = impact.kind === 'floor' && impact.strength > CHATTER_MIN;
  return voiceOf(impact.kind, impact.strength ** 1.4, impact.sides, impact.x, chatter, rand);
}

/** The voice at loudness `loud` (0..1); `chatter` adds the edge taps. The order of `rand` calls matches the Java copy. */
export function voiceOf(kind: ImpactKind, loud: number, sides: TraySides, x: number, chatter: boolean, rand: () => number): DiceVoice {
  const jitter = (amount: number) => 1 + amount * (rand() * 2 - 1);
  const pitch = SIZE_PITCH[sides] * (0.94 + 0.12 * rand());
  const k = KIND[kind];
  const bright = rand();
  const bursts: NoiseBurst[] = [{ at: 0, freq: k.click.freq * pitch * (0.8 + 0.4 * bright), q: k.click.q, gain: k.click.gain * loud, decay: k.click.decay }];
  const tones: Tone[] = [];
  const ring = (factor: number, level: number) => {
    for (const m of MODES) {
      tones.push({ at: 0, freq: m.freq * pitch * factor * jitter(0.05), gain: m.gain * level * loud * (0.6 + 0.8 * rand()) * (0.7 + 0.6 * bright), decay: m.decay * jitter(0.2) });
    }
  };
  ring(1, k.ring);
  // Between two dice both ring; the other die is a slightly different size.
  if (kind === 'die') ring(1.06 + 0.1 * rand(), k.ring * 0.8);
  for (const b of k.body) {
    const tone: Tone = { at: 0, freq: b.freq * jitter(0.04), gain: b.gain * loud * (1.15 - 0.3 * bright), decay: b.decay };
    if (b.drop) tone.drop = b.drop;
    tones.push(tone);
  }
  if (chatter) {
    const taps = 1 + (rand() < 0.5 ? 1 : 0);
    let at = 0;
    for (let i = 0; i < taps; i++) {
      at += 0.012 + 0.02 * rand();
      const tap = loud * (0.18 + 0.12 * rand()) / (i + 1);
      bursts.push({ at, freq: k.click.freq * pitch * 1.2, q: k.click.q, gain: k.click.gain * tap, decay: k.click.decay * 0.7 });
      for (const m of MODES) tones.push({ at, freq: m.freq * pitch * jitter(0.05), gain: m.gain * k.ring * tap, decay: m.decay * 0.6 });
    }
  }
  return { bursts, tones, pan: x * 0.6 };
}

/** When the last part of a voice has died away (s after its start), for counting how many voices play at once. */
export function voiceLength(voice: DiceVoice): number {
  return Math.max(...voice.bursts.map(b => b.at + b.decay), ...voice.tones.map(t => t.at + t.decay));
}
