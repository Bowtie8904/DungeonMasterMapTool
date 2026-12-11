/**
 * Dice a page rolls for itself (automation steps, rests, damage reduction, companion rescues, Experience refunds...): the
 * page asks the host (`throwRequest`), the host throws them on everyone's tray when the table has physical dice, and answers
 * with the faces once the roller's dice stopped (`throwResult`). Without physical dice the host answers at once with its
 * own dice. The detached character sheet asks the same way; the player's map page simulates its dice.
 *
 * Every caller gets the faces asynchronously and must not show a result before they arrive. Code that runs more than once
 * for one action (previews, re-staging, retries) must reuse the faces of the first run instead of asking again.
 */
import { recordTiming } from '../client-timings';
import { randomId } from '../random-id';
import type { DieRole } from './types';

/** One face per entry of `sides`, in order. */
export type RollFaces = (sides: number[], roles?: DieRole[]) => Promise<number[]>;

/** A request with no answer by then (host gone, dice lost) is rolled locally. */
export const THROW_ANSWER_TIMEOUT_MS = 20000;

/** Faces rolled locally with a cryptographic random source (when the host cannot be asked). */
export function localFaces(sides: number[]): number[] {
  const buffer = new Uint32Array(1);
  return sides.map(side => {
    // Rejection sampling keeps every face equally likely.
    const limit = Math.floor(0x100000000 / side) * side;
    for (;;) {
      globalThis.crypto.getRandomValues(buffer);
      if (buffer[0] < limit) return 1 + (buffer[0] % side);
    }
  });
}

interface Waiting { sides: number[]; resolve(faces: number[]): void; timer: ReturnType<typeof setTimeout> }

/** Asks the host over one connection and hands each answer to the request it belongs to. */
export class PhysicalRoller {
  private readonly waiting = new Map<string, Waiting>();

  constructor(private readonly send: (message: Record<string, unknown>) => boolean,
              private readonly timeoutMs = THROW_ANSWER_TIMEOUT_MS) {}

  readonly roll: RollFaces = (sides, roles) => {
    if (!sides.length) return Promise.resolve([]);
    const requestId = randomId();
    const message: Record<string, unknown> = { type: 'throwRequest', requestId, sides };
    if (roles?.length === sides.length) message.roles = roles;
    return new Promise<number[]>(resolve => {
      const timer = setTimeout(() => this.settle(requestId, null), this.timeoutMs);
      this.waiting.set(requestId, { sides, resolve, timer });
      if (!this.send(message)) this.settle(requestId, null);
    });
  };

  /** The host's answer (`throwResult`). Faces that do not fit the request are replaced by local ones. */
  answered(requestId: string, values: unknown): void {
    this.settle(requestId, values);
  }

  /** The connection closed: its requests will not be answered, so they are rolled locally. */
  disconnected(): void {
    for (const requestId of [...this.waiting.keys()]) this.settle(requestId, null);
  }

  private settle(requestId: string, values: unknown): void {
    const waiting = this.waiting.get(requestId);
    if (!waiting) return;
    this.waiting.delete(requestId);
    clearTimeout(waiting.timer);
    const fits = Array.isArray(values) && values.length === waiting.sides.length
      && values.every((v, i) => Number.isInteger(v) && v >= 1 && v <= waiting.sides[i]);
    waiting.resolve(fits ? (values as number[]) : localFaces(waiting.sides));
  }
}

let current: RollFaces = sides => Promise.resolve(localFaces(sides));

/** Rolls dice through the page's connection (set by the page), or locally when the page has none. */
export function rollFaces(sides: number[], roles?: DieRole[]): Promise<number[]> {
  return current(sides, roles);
}

/** Sets how this page rolls its dice (the map page and the detached sheet use their connection's `PhysicalRoller`). */
export function setRollFaces(roll: RollFaces): void {
  current = roll;
}

declare global {
  /** The map page's `whenDiceStill`, for the detached sheets it opened. */
  interface Window { dmmtDiceStill?: () => Promise<void> }
}

let still: () => Promise<void> = () => Promise.resolve();

/**
 * Resolves once none of this player's dice roll on this page's tray (at once without one; other players' dice do not count).
 * Work that would stall the dice for a moment, such as redrawing a character sheet after a host change, waits for it.
 */
export function whenDiceStill(): Promise<void> {
  return still();
}

/** Sets how this page waits for its dice (the map page asks its tray; the detached sheet asks the map page that opened it). */
export function setDiceStill(wait: () => Promise<void>): void {
  still = wait;
}

/**
 * A function that runs `run` once the dice are still; calls made while waiting are folded into that one run, so a burst of
 * changes redraws once.
 */
export function afterDiceStill(run: () => void): () => void {
  let waiting = false;
  return () => {
    if (waiting) return;
    waiting = true;
    const since = performance.now();
    void whenDiceStill().catch(() => undefined).then(() => {
      waiting = false;
      recordTiming('sheet redraw waited for dice', performance.now() - since);
      run();
    });
  };
}
