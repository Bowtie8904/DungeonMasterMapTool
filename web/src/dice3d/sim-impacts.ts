/**
 * Hears the dice hitting things, for the dice sounds. Rapier reports the contact force of every die contact above a small
 * threshold after each step; a hit is a contact whose force jumps (a new contact, or a face slapping down while the die
 * tumbles), as opposed to a die resting or sliding on the table. Strength is the force in multiples of the die's weight.
 *
 * Only sound depends on this: the physics and the results do not, so it may differ slightly between browsers.
 */
import { GRAVITY, TABLE } from './constants';
import type { PhysicsWorld, Rapier } from './sim-world';
import type { DiceImpact, DieFinish, ImpactKind } from './types';
import type { TraySides } from './constants';

/** A contact this many times the die's weight or more can be a hit; at `RESTING` or below it is a die lying or sliding. */
export const IMPACT_MIN = 3;
export const RESTING = 1.6;
/** A contact already touching is heard again only when its force jumps by this factor (a face slapping down). */
export const JUMP = 2.5;
/** The force ratio heard at full strength is `IMPACT_MIN * 2 ** STRENGTH_OCTAVES`. */
export const STRENGTH_OCTAVES = 6;

export interface ImpactDie { sides: TraySides; finish: DieFinish; mass: number; x: number }

/** How loud a contact of `ratio` times the die's weight is (0..1); 0 below `IMPACT_MIN`. */
export function impactStrength(ratio: number): number {
  if (!(ratio >= IMPACT_MIN)) return 0;
  return Math.min(1, Math.log2(ratio / IMPACT_MIN) / STRENGTH_OCTAVES + 0.08);
}

/** Whether a contact is a hit: strong enough, and either new (or nearly so) or much harder than on the tick before. */
export function isHit(ratio: number, before: number): boolean {
  return ratio >= IMPACT_MIN && (before <= RESTING || ratio >= before * JUMP);
}

export class ImpactListener {
  readonly queue: InstanceType<Rapier['EventQueue']>;
  private before = new Map<string, number>();
  private now = new Map<string, number>();
  /** The last tick whose impacts were collected: a rewind's resimulation of earlier ticks adds nothing. */
  private heard = -Infinity;
  private impacts: DiceImpact[] = [];

  constructor(R: Rapier) {
    this.queue = new R.EventQueue(true);
  }

  /** Collects the hits of the step just taken for tick `t`; `dice` maps a die's collider handle to the die. */
  collect(world: PhysicsWorld, t: number, dice: Map<number, ImpactDie>): void {
    this.now.clear();
    const fresh = t > this.heard;
    this.queue.drainContactForceEvents(event => {
      const h1 = event.collider1(), h2 = event.collider2();
      const a = dice.get(h1), b = dice.get(h2);
      // The die that moves makes the sound (a lying die has no mass: it is a fixed body until it fades).
      const die = a && a.mass > 0 ? a : b && b.mass > 0 ? b : undefined;
      if (!die) return;
      const ratio = event.totalForceMagnitude() / (die.mass * -GRAVITY);
      const key = h1 < h2 ? `${h1}:${h2}` : `${h2}:${h1}`;
      this.now.set(key, ratio);
      if (!fresh || !isHit(ratio, this.before.get(key) ?? 0)) return;
      const other = die === a ? h2 : h1;
      const kind: ImpactKind = a && b ? 'die' : surface(world, other);
      const x = Math.max(-1, Math.min(1, die.x / TABLE.halfWidth));
      this.impacts.push({ tick: t, kind, sides: die.sides, finish: die.finish, strength: impactStrength(ratio), x });
    });
    [this.before, this.now] = [this.now, this.before];
    if (fresh) this.heard = t;
  }

  /** The hits collected since the last call, oldest first. */
  take(): DiceImpact[] {
    const out = this.impacts;
    this.impacts = [];
    return out;
  }

  /** Forgets the contacts of a world that was replaced (its collider handles are reused by the next one). */
  reset(): void {
    this.before.clear();
  }

  free(): void {
    this.queue.free();
  }
}

/** The table's floor lies below y = 0; every other table collider is a wall or the ceiling. */
function surface(world: PhysicsWorld, handle: number): ImpactKind {
  const collider = world.getCollider(handle);
  return collider && collider.translation().y < 0 ? 'floor' : 'wall';
}
