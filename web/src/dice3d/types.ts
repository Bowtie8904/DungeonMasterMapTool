/**
 * The interfaces between the parts of the physical dice tray:
 * - `sim.ts` (physics, no DOM, no three.js): one shared world, stepped on host ticks, results read from the dice;
 * - `view/` (three.js, loaded only while 3D dice are shown): draws a `TrayFrame`;
 * - `tray.ts`: wires the socket, the clock, the sim, the view and the chat together.
 */
import type { TraySides } from './constants';

export type DieFinish = 'matte' | 'gloss' | 'metal' | 'glass';

/** Generated body textures (see `view/texture.ts`); a design without one has a solid body. */
export const DIE_TEXTURES = ['gradient', 'marble', 'wood', 'stone', 'nebula', 'flakes', 'swirl', 'scales'] as const;
export type DieTexture = typeof DIE_TEXTURES[number];
/** Number fonts besides the default sans-serif (see `view/fonts.ts`). */
export const DIE_FONTS = ['serif', 'medieval', 'roadrage'] as const;
export type DieFont = typeof DIE_FONTS[number];
/** The highest texture seed. */
export const MAX_TEXTURE_SEED = 9999;

/**
 * How one die looks (`dmmt.online.dice.DieDesign` on the host). Body, number and (optional) edge colours as `#rrggbb`;
 * without `edge` the face edges are a dark line. An optional generated `texture` mixes the body with the `pattern` colour
 * (`strength` 0..1, default 1; `seed` picks the variation, default 0). Without `font` the numbers are sans-serif.
 */
export interface DieDesign {
  body: string; ink: string; finish: DieFinish; edge?: string;
  texture?: DieTexture; pattern?: string; strength?: number; seed?: number; font?: DieFont;
}

/** A player's dice: their Hope die, Fear die and every other die. Stored on the host as a player preference. */
export interface DiceDesigns { hope: DieDesign; fear: DieDesign; other: DieDesign }

export type DieRole = 'hope' | 'fear' | 'other';

/** A die's state at its start tick: position, rotation quaternion `[x, y, z, w]`, linear and angular velocity. */
export interface DieStart { p: [number, number, number]; q: [number, number, number, number]; v: [number, number, number]; w: [number, number, number] }

export interface ThrowDie {
  sides: TraySides;
  role: DieRole;
  design: DieDesign;
  /** Players see `?` instead of numbers (DM secret rolls, whispers they are not part of). */
  hidden?: true;
  /** A d2 flipped with `/coin <word> <word>`: its caps print these words (for 1 and 2) instead of the numbers. */
  faces?: [string, string];
  start: DieStart;
}

/**
 * A throw scheduled by the host (`diceThrow` message). `seq` orders throws that start on the same tick; every
 * browser adds them in (`startTick`, `seq`) order. `rollerId` is the player id of the roller, `'dm'` for the DM.
 */
export interface DiceThrow {
  throwId: string;
  seq: number;
  startTick: number;
  rollerId: string;
  rollerName: string;
  dice: ThrowDie[];
}

/** The outcome of a stopped throw: one value per die, in `DiceThrow.dice` order. */
export interface ThrowResult { throwId: string; values: number[]; settledTick: number }

/** One die as the view draws it. `key` is stable for the die's life (`throwId:index`). */
export interface FrameDie {
  key: string;
  sides: TraySides;
  design: DieDesign;
  hidden: boolean;
  /** A coin's words instead of 1 and 2 (`ThrowDie.faces`). */
  faces?: [string, string];
  position: [number, number, number];
  rotation: [number, number, number, number];
  /** 1 while rolling and resting, falling to 0 while fading out. */
  opacity: number;
  /** The duality outcome this die shows once its throw stopped (see `dualityGlow`), with the ticks since it stopped. */
  glow?: DieGlow;
}

/**
 * The light on a duality die after its throw stopped: gold on the Hope die of a roll with Hope, purple on the Fear die of a
 * roll with Fear, gold on both dice of a critical (with a burst when they stop).
 */
export interface DieGlow { color: 'gold' | 'purple'; crit: boolean; age: number }

export interface TrayFrame { dice: FrameDie[] }

/** What a die hit: the table, a wall (or the ceiling), or another die (rolling or lying). */
export type ImpactKind = 'floor' | 'wall' | 'die';

/**
 * A die hitting something hard enough to be heard, for the dice sounds. `strength` runs from 0 (a light touch) to 1 (a hard
 * throw against a wall); `x` is where it happened, from -1 (left edge of the table) to 1 (right edge).
 */
export interface DiceImpact { tick: number; kind: ImpactKind; sides: TraySides; finish: DieFinish; strength: number; x: number }

/** The physics side of the tray (`sim.ts`). */
export interface DiceSim {
  /** Schedules a throw; one whose start tick has passed is fitted in by rewinding (up to `REWIND_TICKS`), or skipped. */
  addThrow(t: DiceThrow): void;
  /** Drops a throw's dice at once (the host rolled it without the dice, or it is gone). */
  removeThrow(throwId: string): void;
  /** Steps the world up to `tick` (at most `maxSteps` ticks per call; returns false when it is still behind). */
  advanceTo(tick: number, maxSteps?: number): boolean;
  /** True while any die is in the world; when false nothing needs stepping or drawing. */
  readonly busy: boolean;
  /** The dice as they are now, for drawing. */
  frame(): TrayFrame;
  /**
   * The impacts of the ticks stepped since the last call (each tick heard once: a rewind's resimulation adds nothing it
   * already reported), oldest first.
   */
  takeImpacts(): DiceImpact[];
  /** Called once per throw when all its dice have stopped (during `advanceTo`, also during a rewind's resimulation, once). */
  onSettled: ((result: ThrowResult) => void) | null;
  dispose(): void;
}

/** The drawing side of the tray (`view/`). */
export interface DiceView {
  /** Puts the transparent canvas into `host` (positioned over the map, ignoring the pointer) and fits the table into it. */
  attach(host: HTMLElement): void;
  setQuality(quality: 'low' | 'high'): void;
  /** Draws the dice; `showHidden` draws real numbers on hidden dice (the DM's own view). */
  render(frame: TrayFrame, showHidden: boolean): void;
  /** Removes the canvas and frees the WebGL context. */
  dispose(): void;
}
