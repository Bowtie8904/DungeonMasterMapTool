/**
 * Plays the dice sounds: each impact the physics reports (`DiceSim.takeImpacts`) becomes a short sound at the moment it
 * happened. The sounds have their own audio context and the player's own "Dice volume", so they are independent of the
 * music and ambience the DM plays; only the player's sound switch (Settings > Audio) silences them too.
 *
 * Where the sound comes from is a `DiceSoundSource`: generated sounds now (`SynthSource`); recorded files can replace it
 * later by implementing the same interface.
 */
import { TICK_MS } from '../constants';
import type { DiceImpact } from '../types';
import { ATTACK_S, diceVoice, voiceLength } from './synth';

/** Plays one impact into `out` at audio time `when` and returns when it ends. */
export interface DiceSoundSource {
  play(ctx: BaseAudioContext, out: AudioNode, impact: DiceImpact, when: number): number;
}

/** Impacts older than this (a page that caught up after a pause) are not played any more. */
export const MAX_IMPACT_AGE_MS = 300;
/** Sound plays this long after the moment it belongs to, so a batch of ticks keeps its rhythm. */
export const PLAY_DELAY_S = 0.03;
/** At most this many sounds play at once; quieter extra hits are dropped. */
export const MAX_VOICES = 10;

/** The impacts worth playing now: recent ones, the strongest of each tick, kind and die size only, oldest first. */
export function playable(impacts: DiceImpact[], nowTick: number): DiceImpact[] {
  const oldest = nowTick - MAX_IMPACT_AGE_MS / TICK_MS;
  const best = new Map<string, DiceImpact>();
  for (const impact of impacts) {
    if (impact.tick < oldest || impact.strength <= 0) continue;
    const key = `${impact.tick}:${impact.kind}:${impact.sides}`;
    const before = best.get(key);
    if (!before || impact.strength > before.strength) best.set(key, impact);
  }
  return [...best.values()].sort((a, b) => a.tick - b.tick);
}

/** Generated sounds: filtered noise clicks plus tones (see `synth.ts`). */
export class SynthSource implements DiceSoundSource {
  private noise: AudioBuffer | null = null;

  play(ctx: BaseAudioContext, out: AudioNode, impact: DiceImpact, when: number): number {
    const voice = diceVoice(impact);
    const pan = ctx.createStereoPanner();
    pan.pan.value = voice.pan;
    pan.connect(out);
    for (const burst of voice.bursts) {
      const start = when + burst.at;
      const source = ctx.createBufferSource();
      source.buffer = this.noiseBuffer(ctx);
      const band = ctx.createBiquadFilter();
      band.type = 'bandpass';
      band.frequency.value = Math.min(burst.freq, ctx.sampleRate * 0.45);
      band.Q.value = burst.q;
      source.connect(band).connect(envelope(ctx, pan, burst.gain, start, burst.decay));
      source.start(start, Math.random() * 0.4, burst.decay + 0.02);
    }
    for (const tone of voice.tones) {
      const start = when + tone.at;
      const osc = ctx.createOscillator();
      osc.frequency.setValueAtTime(tone.freq, start);
      if (tone.drop) osc.frequency.exponentialRampToValueAtTime(tone.freq * tone.drop, start + tone.decay);
      osc.connect(envelope(ctx, pan, tone.gain, start, tone.decay));
      osc.start(start);
      osc.stop(start + tone.decay + 0.02);
    }
    return when + voiceLength(voice);
  }

  private noiseBuffer(ctx: BaseAudioContext): AudioBuffer {
    if (!this.noise || this.noise.sampleRate !== ctx.sampleRate) {
      const buffer = ctx.createBuffer(1, Math.round(ctx.sampleRate * 0.5), ctx.sampleRate);
      const data = buffer.getChannelData(0);
      for (let i = 0; i < data.length; i++) data[i] = Math.random() * 2 - 1;
      this.noise = buffer;
    }
    return this.noise;
  }
}

/** A gain node that rises in `ATTACK_S` to `peak` and decays exponentially over `decay` seconds, connected to `out`. */
function envelope(ctx: BaseAudioContext, out: AudioNode, peak: number, when: number, decay: number): GainNode {
  const gain = ctx.createGain();
  gain.gain.setValueAtTime(0.0001, when);
  gain.gain.linearRampToValueAtTime(Math.max(0.0001, peak), when + ATTACK_S);
  gain.gain.exponentialRampToValueAtTime(0.0001, when + ATTACK_S + decay);
  gain.connect(out);
  return gain;
}

export interface DiceSoundOptions {
  /** The player's dice volume, 0..1. */
  volume(): number;
  /** The player's sound switch is off. */
  muted(): boolean;
  source?: DiceSoundSource;
}

export class DiceSounds {
  private ctx: AudioContext | null = null;
  private out: GainNode | null = null;
  private voices: number[] = [];
  private readonly source: DiceSoundSource;
  /** The first click or key press on the page starts the audio (browsers allow sound only after one). */
  private readonly unlock = () => {
    if (this.options.muted() || this.options.volume() <= 0) return;
    const ctx = this.context();
    if (ctx && ctx.state !== 'running') void ctx.resume();
  };

  constructor(private readonly options: DiceSoundOptions) {
    this.source = options.source ?? new SynthSource();
    if (typeof window === 'undefined') return;
    window.addEventListener('pointerdown', this.unlock, true);
    window.addEventListener('keydown', this.unlock, true);
  }

  /** Plays the recent impacts (`nowTick` is the tick the world was just stepped to). */
  play(impacts: DiceImpact[], nowTick: number): void {
    if (!impacts.length || this.options.muted() || this.options.volume() <= 0) return;
    const ctx = this.context();
    if (!ctx || ctx.state !== 'running') return;
    this.out!.gain.value = volumeGain(this.options.volume());
    const now = ctx.currentTime;
    this.voices = this.voices.filter(end => end > now);
    for (const impact of playable(impacts, nowTick)) {
      if (this.voices.length >= MAX_VOICES) break;
      const when = Math.max(now, now + PLAY_DELAY_S + (impact.tick - nowTick) * TICK_MS / 1000);
      this.voices.push(this.source.play(ctx, this.out!, impact, when));
    }
  }

  dispose(): void {
    if (typeof window === 'undefined') return;
    window.removeEventListener('pointerdown', this.unlock, true);
    window.removeEventListener('keydown', this.unlock, true);
    void this.ctx?.close();
    this.ctx = null;
    this.out = null;
  }

  /** The audio context, created on first use; browsers start it only after a click or key press on the page. */
  private context(): AudioContext | null {
    if (this.ctx) return this.ctx;
    const Ctor = window.AudioContext ?? (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (!Ctor) return null;
    const ctx = new Ctor();
    const out = ctx.createGain();
    const limiter = ctx.createDynamicsCompressor();
    limiter.threshold.value = -6;
    limiter.ratio.value = 12;
    limiter.attack.value = 0.002;
    limiter.release.value = 0.08;
    out.connect(limiter).connect(ctx.destination);
    this.ctx = ctx;
    this.out = out;
    void ctx.resume();
    return ctx;
  }
}

/** The output gain of the dice volume slider (a squared curve, so the low end of the slider stays usable). */
export function volumeGain(volume: number): number {
  const v = Math.max(0, Math.min(1, volume));
  return v * v * 0.9;
}
