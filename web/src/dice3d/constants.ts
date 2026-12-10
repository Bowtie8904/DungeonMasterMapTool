/**
 * Shared numbers of the physical dice tray. Every browser simulates the same throws on the same fixed ticks, so these
 * must be identical everywhere; the host mirrors the table, tick and spawn values in `dmmt.online.dice.DiceTable`.
 */

/** Fixed physics steps per second. Tick `n` covers host time `[n, n + 1) * 1000 / TICK_HZ` milliseconds. */
export const TICK_HZ = 120;
export const TICK_MS = 1000 / TICK_HZ;

/** The host tick at a host time in milliseconds (`ClockSync.serverNow`). */
export function tickAt(serverMs: number): number {
  return Math.floor(serverMs / TICK_MS);
}

/**
 * The table in world units: x to the right, z towards the bottom of the screen, y up. Walls stand on its edges and a
 * ceiling at `TABLE.ceiling`; every viewer fits the whole table into their map area (the tray is fixed to the screen).
 */
export const TABLE = { halfWidth: 13, halfDepth: 7.5, ceiling: 14 } as const;

/** Gravity (world units per second squared); dice are about two units across. */
export const GRAVITY = -9.82 * 6;

/** Contact behaviour of dice against the floor, each other and the walls. */
export const CONTACT = {
  floor: { friction: 0.45, restitution: 0.32 },
  dice: { friction: 0.25, restitution: 0.45 },
  wall: { friction: 0.1, restitution: 0.6 },
} as const;
export const DIE_DAMPING = { linear: 0.1, angular: 0.12 } as const;

/** A die counts as still below these speeds; a throw has stopped when all its dice were still for `SETTLE_TICKS`. */
export const STILL_LINEAR = 0.15;
export const STILL_ANGULAR = 0.3;
export const SETTLE_TICKS = 18;
/**
 * A die that jitters in place (a coin rocking on another coin keeps shaking above the still speeds) also counts as
 * still once it has stayed within `REST_DRIFT` units and `REST_TURN_DOT` (|q.q'| = cos 5 degrees: 10 degrees of
 * turn) of one pose for `REST_TICKS` (0.6 s), however fast it shakes. Only for dice lying on a face (not cocked): a leaning
 * die must really stop before it is nudged. Literals, not Math.cos, so every browser compares the same numbers.
 */
export const REST_DRIFT = 0.1;
export const REST_TURN_DOT = 0.996195;
export const REST_TICKS = Math.round(0.6 * TICK_HZ);
/** A die whose top face normal points less straight up than this is cocked (leaning) and gets a nudge. */
export const COCKED_UP = 0.93;
export const MAX_NUDGES = 4;
/** A throw is read as it lies after this many ticks, nudges or not (9 s). */
export const THROW_TIMEOUT_TICKS = 9 * TICK_HZ;

/** Stopped dice stay frozen for `HOLD_TICKS`, then fade out over `FADE_TICKS` and leave the world. */
export const HOLD_TICKS = Math.round(2.5 * TICK_HZ);
export const FADE_TICKS = Math.round(0.6 * TICK_HZ);

/** How far back a late throw can be fitted in by rewinding (2 s), and how often the world is snapshotted. */
export const REWIND_TICKS = 2 * TICK_HZ;
export const SNAPSHOT_EVERY_TICKS = 12;

/** The dice the tray can throw; a roll with any other die (or more than `MAX_THROW_DICE`) is rolled instantly. */
/**
 * The d2 is thrown as a coin (`geometry.ts`). A d100 is thrown as two d10s printing 00..90 and 0..9 as side texts; the host
 * reads them together (`PhysicalDice.onTray`), so the tray itself never sees a d100.
 */
export const TRAY_SIDES = [2, 4, 6, 8, 10, 12, 20] as const;
export type TraySides = typeof TRAY_SIDES[number];
export const MAX_THROW_DICE = 20;
