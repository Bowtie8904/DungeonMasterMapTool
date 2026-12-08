// The rule code's dice (rests, damage reduction, a companion's rescue) rolled physically: the rule code is synchronous and
// asks a `DiceRoll` for each expression, so a real run first finds the dice it needs, throws them together (`rollFaces`), and
// then runs again with those faces. Previews never throw; retries and rebases replay the faces of the real run.
import { rollFaces } from '../dice3d/physical-roll';
import type { DiceRoll } from './engine';

/** One expression the rule code rolled and the total it got. */
export interface RecordedRoll { expression: string; value: number }

const TERMS = /([+-]?)(?:(\d*)d(\d+)|(\d+))/g;

function terms(expression: string) {
  return [...expression.toLowerCase().replace(/\s/g, '').matchAll(TERMS)].map(m => ({
    sign: m[1] === '-' ? -1 : 1, count: m[3] ? (m[2] ? Number(m[2]) : 1) : 0, sides: m[3] ? Number(m[3]) : 0, constant: m[4] ? Number(m[4]) : 0,
  }));
}

/** The dice of an expression such as "1d4+2" or "2d6-1d4", one entry of sides per die. */
export function expressionSides(expression: string): number[] {
  return terms(expression).flatMap(t => Array.from({ length: t.count }, () => t.sides));
}

/** The expression's total with `faces` (one per die of {@link expressionSides}, in order). */
export function expressionTotal(expression: string, faces: readonly number[]): number {
  let at = 0;
  let total = 0;
  for (const t of terms(expression)) {
    if (!t.sides) total += t.sign * t.constant;
    else for (let i = 0; i < t.count; i++) total += t.sign * (faces[at++] ?? 1);
  }
  return total;
}

/** Hands out recorded totals per expression, in the order they were rolled. */
class Replay {
  private readonly queues = new Map<string, number[]>();

  constructor(rolls: readonly RecordedRoll[]) {
    for (const r of rolls) this.queue(r.expression).push(r.value);
  }

  private queue(expression: string): number[] {
    let queue = this.queues.get(expression);
    if (!queue) this.queues.set(expression, queue = []);
    return queue;
  }

  take(expression: string): number | undefined {
    return this.queues.get(expression)?.shift();
  }

  add(expression: string, value: number): void {
    this.queue(expression).push(value);
  }

  get unused(): number {
    return [...this.queues.values()].reduce((n, q) => n + q.length, 0);
  }
}

/** A pass that needs more dice than it was given this many times in a row has a rule that never settles. */
const MAX_PASSES = 12;

/**
 * Runs `run` (which must not change anything outside the values it returns: it runs more than once) with dice thrown
 * physically. The first pass gives each unknown expression a stand-in (every die showing 1) and notes it; the noted dice are thrown together
 * (one throw), and the run is repeated with their faces until a pass needs no new dice (a rule whose later dice depend on
 * earlier ones throws again). `known` are the rolls of an earlier attempt of the same action (a retry), which are used first.
 * Returns the last pass's value and the rolls it used, in order (what a rebase or retry replays).
 */
export async function rollPhysically<T>(run: (roll: DiceRoll) => T, known: readonly RecordedRoll[] = []): Promise<{ value: T; rolls: RecordedRoll[] }> {
  const available = [...known];
  for (let pass = 0; pass < MAX_PASSES; pass++) {
    const replay = new Replay(available);
    const used: RecordedRoll[] = [];
    const needed: string[] = [];
    const value = run(expression => {
      if (!expressionSides(expression).length) return expressionTotal(expression, []);
      const total = replay.take(expression);
      if (total !== undefined) {
        used.push({ expression, value: total });
        return total;
      }
      needed.push(expression);
      return expressionTotal(expression, []);
    });
    if (!needed.length) return { value, rolls: used };
    const sides = needed.flatMap(expressionSides);
    const faces = await rollFaces(sides);
    let at = 0;
    for (const expression of needed) {
      const count = expressionSides(expression).length;
      available.push({ expression, value: expressionTotal(expression, faces.slice(at, at + count)) });
      at += count;
    }
  }
  throw new Error('The rule kept asking for new dice.');
}

/**
 * A roller that replays `rolls` (a rebase or retry of an action whose dice were thrown) and fails with `changed()` when the
 * run asks for a die that was not thrown. `finish()` fails the same way when a thrown die was left over.
 */
export function replayRolls(rolls: readonly RecordedRoll[], changed: () => Error): { roll: DiceRoll; finish(): void } {
  const replay = new Replay(rolls);
  return {
    roll: expression => {
      if (!expressionSides(expression).length) return expressionTotal(expression, []);
      const total = replay.take(expression);
      if (total === undefined) throw changed();
      return total;
    },
    finish: () => { if (replay.unused) throw changed(); },
  };
}

/**
 * A preview's roller: recorded totals where the action already threw them, else a stand-in (every die showing 1), noting that the value is
 * not known yet (`pending`). It never throws dice.
 */
export function previewRolls(rolls: readonly RecordedRoll[] = []): { roll: DiceRoll; readonly pending: boolean } {
  const replay = new Replay(rolls);
  let pending = false;
  return {
    roll: expression => {
      if (!expressionSides(expression).length) return expressionTotal(expression, []);
      const total = replay.take(expression);
      if (total !== undefined) return total;
      pending = true;
      return expressionTotal(expression, []);
    },
    get pending() { return pending; },
  };
}
