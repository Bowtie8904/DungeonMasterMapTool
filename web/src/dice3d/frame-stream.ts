/**
 * The motion of the tray for the DM app (`diceFrames`): the DM app simulates the dice itself, but until its physics has
 * loaded (or if it fails) the one page the host picked (`diceStream`) samples its world and sends it; the host forwards it
 * to the DM view and the player screen.
 *
 * - A frame every `STREAM_EVERY_TICKS` ticks, on ticks divisible by it: every die (key, position, rotation, opacity, and
 *   the duality glow of a stopped Hope or Fear die, `STREAM_GLOW`) and the impacts heard since the previous frame.
 * - Frames go out in batches: once they cover `STREAM_BATCH_TICKS` (about 100 ms), at once on a hidden page (its 250 ms
 *   timer sends what it stepped), never more than `STREAM_MAX_FRAMES` per message.
 * - An empty tray is sent once (an empty `d`), then nothing until dice come again.
 */
import type { DiceImpact, DieFinish, ImpactKind, TrayFrame } from './types';

export const STREAM_EVERY_TICKS = 4;
export const STREAM_BATCH_TICKS = 12;
export const STREAM_MAX_FRAMES = 15;

/** `[key, x, y, z, qx, qy, qz, qw, opacity]`, plus the glow code (`STREAM_GLOW`) on a glowing die. */
export type StreamDie = [string, number, number, number, number, number, number, number, number, number?];
/** The tenth entry of a glowing die: gold (roll with Hope), purple (roll with Fear), gold on a critical. */
export const STREAM_GLOW = { gold: 1, purple: 2, crit: 3 } as const;
/** `[kind, strength, sides, finish, x]` */
export type StreamImpact = [ImpactKind, number, number, DieFinish, number];
export interface StreamFrame { t: number; d: StreamDie[]; i: StreamImpact[] }

const round = (value: number, digits: number) => {
  const scale = 10 ** digits;
  return Math.round(value * scale) / scale;
};

export class FrameStream {
  private frames: StreamFrame[] = [];
  /** Impacts heard since the last frame. */
  private heard: StreamImpact[] = [];
  /** Whether the last frame sent (or skipped) had no dice: the DM app already knows the tray is empty. */
  private lastEmpty = true;
  private lastTick: number | null = null;

  constructor(private readonly send: (message: Record<string, unknown>) => boolean) {}

  /** Impacts of the ticks just stepped; they go with the next frame. */
  hear(impacts: DiceImpact[]): void {
    for (const hit of impacts) this.heard.push([hit.kind, round(hit.strength, 3), hit.sides, hit.finish, round(hit.x, 3)]);
  }

  /** The world at tick `t` (divisible by `STREAM_EVERY_TICKS`). */
  sample(t: number, frame: TrayFrame): void {
    this.lastTick = t;
    const empty = frame.dice.length === 0;
    if (empty && this.lastEmpty) {
      this.heard = [];
      return;
    }
    this.lastEmpty = empty;
    const d = frame.dice.map((die): StreamDie => [die.key,
      round(die.position[0], 3), round(die.position[1], 3), round(die.position[2], 3),
      round(die.rotation[0], 4), round(die.rotation[1], 4), round(die.rotation[2], 4), round(die.rotation[3], 4),
      round(die.opacity, 3),
      ...die.glow ? [die.glow.crit ? STREAM_GLOW.crit : STREAM_GLOW[die.glow.color]] : []] as StreamDie);
    this.frames.push({ t, d, i: this.heard });
    this.heard = [];
    if (this.frames.length >= STREAM_MAX_FRAMES) this.flush();
  }

  /** The tray emptied at `tick`: tells the DM app once and sends what is left. */
  end(tick: number): void {
    if (!this.lastEmpty) {
      const next = Math.ceil(tick / STREAM_EVERY_TICKS) * STREAM_EVERY_TICKS;
      this.sample(this.lastTick === null ? next : Math.max(next, this.lastTick + STREAM_EVERY_TICKS), { dice: [] });
    }
    this.flush();
  }

  /** Sends the batch once it covers about 100 ms, or at once on a hidden page. */
  flushIfDue(tick: number, hidden: boolean): void {
    if (this.frames.length && (hidden || tick - this.frames[0].t >= STREAM_BATCH_TICKS)) this.flush();
  }

  private flush(): void {
    if (!this.frames.length) return;
    this.send({ type: 'diceFrames', frames: this.frames });
    this.frames = [];
  }
}
