/**
 * The shared dice world, stepped on host ticks (see `DiceSim`). Everything that changes the world happens at a tick,
 * in an order every browser shares, so all browsers given the same throws compute the same dice:
 * - tick `t`: removals the local host asked for at `t`, a snapshot when due, throws starting at `t` enter (by `seq`,
 *   dice in order), one `world.step()`, then each throw's settle bookkeeping (nudge, freeze, fade, remove);
 * - while no die is in the world nothing is stepped: the tick jumps to the next throw's start;
 * - a throw that arrives after its start tick is fitted in by restoring the newest snapshot at or before that tick
 *   (world bytes plus the bookkeeping in `sim-state.ts`) and re-simulating up to the tick the sim had reached.
 *   Snapshots are kept for `REWIND_TICKS` (plus the newest one before that window, the base for rewinds into it);
 *   a throw starting earlier than that is skipped (warned): this browser never shows it and never reports it.
 */
import {
  COCKED_UP, FADE_TICKS, HOLD_TICKS, MAX_NUDGES, REST_DRIFT, REST_TICKS, REST_TURN_DOT, REWIND_TICKS, SETTLE_TICKS,
  SNAPSHOT_EVERY_TICKS, STILL_ANGULAR, STILL_LINEAR, THROW_TIMEOUT_TICKS,
} from './constants';
import { dieShape, readDie } from './geometry';
import { ImpactListener, type ImpactDie } from './sim-impacts';
import { cloneMeta, nudgeRandom, type ThrowMeta } from './sim-state';
import { configureWorld, createWorld, spawnDie, type PhysicsWorld, type Rapier } from './sim-world';
import type { DiceImpact, DiceSim, DiceThrow, DieGlow, FrameDie, ThrowResult, TrayFrame } from './types';

type RigidBody = ReturnType<PhysicsWorld['getRigidBody']>;
interface Snapshot { tick: number; world: Uint8Array; meta: ThrowMeta[] }

const f = Math.fround;
const STILL_LINEAR_SQ = STILL_LINEAR * STILL_LINEAR;
const STILL_ANGULAR_SQ = STILL_ANGULAR * STILL_ANGULAR;
const REST_DRIFT_SQ = REST_DRIFT * REST_DRIFT;

export class TraySim implements DiceSim {
  onSettled: ((result: ThrowResult) => void) | null = null;
  private world: PhysicsWorld;
  /** The next tick to simulate: the world holds the state at the start of this tick. */
  private tick = 0;
  /** Throws in the world (rolling, or frozen until removed), in entry order. Snapshotted. */
  private active: ThrowMeta[] = [];
  /** Known throws by (`startTick`, `seq`), kept while a rewind could still enter them. */
  private schedule: DiceThrow[] = [];
  private readonly seen = new Set<string>();
  /** `removeThrow` calls: the tick they happened at, replayed at that tick after a rewind. */
  private readonly removedAt = new Map<string, number>();
  /** Results already handed to `onSettled`. */
  private readonly reported = new Map<string, ThrowResult>();
  private snapshots: Snapshot[] = [];
  private lastSnapshot = -Infinity;
  /** The earliest start tick of throws that arrived late; the next `advanceTo` rewinds to it. */
  private rewindFrom = Infinity;
  private readonly vel = { x: 0, y: 0, z: 0 };
  private readonly impacts: ImpactListener;

  constructor(private readonly R: Rapier) {
    this.world = createWorld(R);
    this.impacts = new ImpactListener(R);
  }

  takeImpacts(): DiceImpact[] {
    return this.impacts.take();
  }

  get busy(): boolean {
    return this.active.length > 0 || this.rewindFrom !== Infinity || this.nextStart() !== Infinity;
  }

  addThrow(t: DiceThrow): void {
    if (this.seen.has(t.throwId)) return;
    this.seen.add(t.throwId);
    const late = t.startTick < this.tick;
    if (late && !this.canRewindTo(t.startTick)) {
      console.warn(`dice throw ${t.throwId} started ${this.tick - t.startTick} ticks ago; too late to fit in, skipped`);
      return;
    }
    let i = this.schedule.length;
    while (i > 0 && compareThrows(this.schedule[i - 1], t) > 0) i--;
    this.schedule.splice(i, 0, t);
    if (late) this.rewindFrom = Math.min(this.rewindFrom, t.startTick);
  }

  removeThrow(throwId: string): void {
    if (this.removedAt.has(throwId)) return;
    this.removedAt.set(throwId, this.tick);
    this.applyRemovals();
  }

  advanceTo(target: number, maxSteps = 240): boolean {
    if (this.rewindFrom !== Infinity) this.rewind();
    let steps = 0;
    while (this.tick < target) {
      if (steps >= maxSteps) return false;
      this.maybeSnapshot();
      if (this.active.length === 0) {
        const next = this.nextStart();
        if (next > this.tick) { this.tick = Math.min(next, target); continue; }
      }
      this.stepTick();
      steps++;
    }
    return true;
  }

  frame(): TrayFrame {
    const dice: FrameDie[] = [];
    for (const th of this.active) {
      const opacity = th.settledTick < 0 ? 1
        : Math.min(1, Math.max(0, 1 - (this.tick - th.settledTick - HOLD_TICKS) / FADE_TICKS));
      const glows = th.settledTick < 0 ? undefined : dualityGlow(th.def, th.dice.map(d => d.value), this.tick - th.settledTick);
      th.dice.forEach((d, i) => {
        const body = this.world.getRigidBody(d.handle);
        const p = body.translation(), q = body.rotation();
        const die = th.def.dice[i];
        dice.push({
          key: `${th.def.throwId}:${i}`, sides: die.sides, design: die.design, hidden: die.hidden === true,
          ...die.faces && { faces: die.faces },
          position: [p.x, p.y, p.z], rotation: [q.x, q.y, q.z, q.w], opacity, ...glows?.[i] && { glow: glows[i] },
        });
      });
    }
    return { dice };
  }

  dispose(): void {
    this.world.free();
    this.impacts.free();
    this.active = [];
    this.schedule = [];
    this.snapshots = [];
    this.rewindFrom = Infinity;
    this.onSettled = null;
  }

  /** The earliest start tick at or after the current tick of a throw still to enter (Infinity when none). */
  private nextStart(): number {
    for (const t of this.schedule) if (t.startTick >= this.tick && !this.removedBefore(t)) return t.startTick;
    return Infinity;
  }

  private removedBefore(t: DiceThrow): boolean {
    const at = this.removedAt.get(t.throwId);
    return at !== undefined && at <= t.startTick;
  }

  private canRewindTo(startTick: number): boolean {
    return startTick >= this.tick - REWIND_TICKS && this.snapshots.length > 0 && this.snapshots[0].tick <= startTick;
  }

  private rewind(): void {
    const from = this.rewindFrom, target = this.tick;
    this.rewindFrom = Infinity;
    let i = this.snapshots.length - 1;
    while (i >= 0 && this.snapshots[i].tick > from) i--;
    if (i < 0) return; // addThrow checked that a base exists
    const snap = this.snapshots[i];
    this.snapshots.length = i + 1;
    this.world.free();
    this.world = this.R.World.restoreSnapshot(snap.world);
    configureWorld(this.world);
    this.active = cloneMeta(snap.meta);
    this.tick = snap.tick;
    this.lastSnapshot = snap.tick;
    this.advanceTo(target, Infinity);
  }

  private maybeSnapshot(): void {
    if (this.tick - this.lastSnapshot < SNAPSHOT_EVERY_TICKS) return;
    this.snapshots.push({ tick: this.tick, world: this.world.takeSnapshot(), meta: cloneMeta(this.active) });
    this.lastSnapshot = this.tick;
    const edge = this.tick - REWIND_TICKS;
    let drop = 0;
    while (drop + 1 < this.snapshots.length && this.snapshots[drop + 1].tick <= edge) drop++;
    if (drop > 0) {
      this.snapshots.splice(0, drop);
      this.forgetBefore(this.snapshots[0].tick);
    }
  }

  /** Drops bookkeeping no rewind can need any more (every rewind starts at or after `oldest`). */
  private forgetBefore(oldest: number): void {
    const gone = (t: DiceThrow) => t.startTick < oldest;
    for (const t of this.schedule) if (gone(t) && (this.removedAt.get(t.throwId) ?? Infinity) < oldest) this.removedAt.delete(t.throwId);
    this.schedule = this.schedule.filter(t => !gone(t));
    for (const [id, r] of this.reported) if (r.settledTick < oldest) this.reported.delete(id);
  }

  private stepTick(): void {
    const t = this.tick;
    this.applyRemovals();
    for (const th of this.schedule) {
      if (th.startTick > t) break;
      if (th.startTick === t && !this.removedBefore(th)) this.enter(th);
    }
    this.world.step(this.impacts.queue);
    this.impacts.collect(this.world, t, this.impactDice());
    for (let i = 0; i < this.active.length; i++) {
      if (this.updateThrow(this.active[i], t)) this.removeAt(i--);
    }
    this.tick = t + 1;
  }

  /** The dice in the world by collider handle, for telling what an impact hit. */
  private impactDice(): Map<number, ImpactDie> {
    const dice = new Map<number, ImpactDie>();
    for (const th of this.active) {
      th.dice.forEach((d, i) => {
        const body = this.world.getRigidBody(d.handle);
        const die = th.def.dice[i];
        dice.set(body.collider(0).handle, { sides: die.sides, finish: die.design.finish, mass: body.mass(), x: body.translation().x });
      });
    }
    return dice;
  }

  private enter(t: DiceThrow): void {
    const dice = t.dice.map(d => ({
      handle: spawnDie(this.R, this.world, d), still: 0, nudges: 0, rest: [0, 0, 0, 0, 0, 0, 1], restTick: -1, value: 0,
    }));
    this.active.push({ def: t, dice, settledTick: -1 });
  }

  private applyRemovals(): void {
    if (this.removedAt.size === 0) return;
    for (let i = 0; i < this.active.length; i++) {
      const at = this.removedAt.get(this.active[i].def.throwId);
      if (at !== undefined && at <= this.tick) this.removeAt(i--);
    }
  }

  private removeAt(index: number): void {
    for (const d of this.active[index].dice) this.world.removeRigidBody(this.world.getRigidBody(d.handle));
    this.active.splice(index, 1);
    // Rapier is deterministic only for identical histories: a world that held dice reuses its slots and handles in another
    // order than a fresh one, and the same throw lands differently. An empty tray therefore starts over with a fresh world,
    // so a page that joined, reloaded or skipped a throw computes the next throws like everyone else.
    if (this.active.length === 0) {
      this.world.free();
      this.world = createWorld(this.R);
      this.impacts.reset();
    }
  }

  /** Settle bookkeeping of one throw after the step of tick `t`; true when its dice leave the world now. */
  private updateThrow(th: ThrowMeta, t: number): boolean {
    if (th.settledTick >= 0) return t >= th.settledTick + HOLD_TICKS + FADE_TICKS;
    let allStill = true;
    for (let i = 0; i < th.dice.length; i++) {
      const d = th.dice[i], body = this.world.getRigidBody(d.handle);
      const lin = body.linvel(this.vel), linSq = lin.x * lin.x + lin.y * lin.y + lin.z * lin.z;
      const ang = body.angvel(this.vel), angSq = ang.x * ang.x + ang.y * ang.y + ang.z * ang.z;
      const slow = body.isSleeping() || (linSq < STILL_LINEAR_SQ && angSq < STILL_ANGULAR_SQ);
      d.still = slow || this.restsInPlace(th, i, body, t) ? d.still + 1 : 0;
      if (d.still < SETTLE_TICKS) allStill = false;
    }
    const timedOut = t - th.def.startTick >= THROW_TIMEOUT_TICKS;
    if (!allStill && !timedOut) return false;
    if (!timedOut && this.nudgeCocked(th)) return false;
    this.freeze(th, t);
    return false;
  }

  /**
   * Whether die `i` lies on a face and has stayed near one pose for `REST_TICKS` (jittering in place counts as
   * resting). The pose is re-taken whenever the die drifts or turns past the tolerances.
   */
  private restsInPlace(th: ThrowMeta, i: number, body: RigidBody, t: number): boolean {
    const d = th.dice[i], p = body.translation(), q = body.rotation(), r = d.rest;
    const dx = p.x - r[0], dy = p.y - r[1], dz = p.z - r[2];
    const dot = Math.abs(q.x * r[3] + q.y * r[4] + q.z * r[5] + q.w * r[6]);
    if (d.restTick < 0 || dx * dx + dy * dy + dz * dz > REST_DRIFT_SQ || dot < REST_TURN_DOT) {
      d.rest = [p.x, p.y, p.z, q.x, q.y, q.z, q.w];
      d.restTick = t;
      return false;
    }
    return t - d.restTick >= REST_TICKS && readDie(dieShape(th.def.dice[i].sides), [q.x, q.y, q.z, q.w]).up >= COCKED_UP;
  }

  /** Nudges every leaning die that has nudges left (an upward hop and a spin); false when none was nudged. */
  private nudgeCocked(th: ThrowMeta): boolean {
    let nudged = false;
    th.dice.forEach((d, i) => {
      if (d.nudges >= MAX_NUDGES) return;
      const body = this.world.getRigidBody(d.handle);
      const q = body.rotation();
      if (readDie(dieShape(th.def.dice[i].sides), [q.x, q.y, q.z, q.w]).up >= COCKED_UP) return;
      const rand = nudgeRandom(th.def.startTick, th.def.seq, i, d.nudges);
      const range = (lo: number, hi: number) => f(lo + (hi - lo) * rand());
      const v = body.linvel(this.vel);
      body.setLinvel({ x: f(v.x + range(-2, 2)), y: f(v.y + 4), z: f(v.z + range(-2, 2)) }, true);
      body.setAngvel({ x: range(-8, 8), y: range(-8, 8), z: range(-8, 8) }, true);
      d.nudges++;
      d.still = 0;
      d.restTick = -1;
      nudged = true;
    });
    return nudged;
  }

  /** The throw has stopped: its dice become fixed bodies, their values are read and reported (once). */
  private freeze(th: ThrowMeta, t: number): void {
    th.settledTick = t;
    th.dice.forEach((d, i) => {
      const body = this.world.getRigidBody(d.handle);
      const q = body.rotation();
      d.value = readDie(dieShape(th.def.dice[i].sides), [q.x, q.y, q.z, q.w]).value;
      body.setBodyType(this.R.RigidBodyType.Fixed, false);
    });
    this.report({ throwId: th.def.throwId, values: th.dice.map(d => d.value), settledTick: t });
  }

  private report(result: ThrowResult): void {
    const before = this.reported.get(result.throwId);
    if (before) {
      if (before.settledTick !== result.settledTick || before.values.join() !== result.values.join()) {
        console.warn(`dice throw ${result.throwId} settled differently after a rewind`, before, result);
      }
      return;
    }
    this.reported.set(result.throwId, result);
    this.onSettled?.(result);
  }
}

function compareThrows(a: DiceThrow, b: DiceThrow): number {
  return a.startTick - b.startTick || a.seq - b.seq;
}

/**
 * The glow of each die of a stopped throw (by index): a duality throw (one Hope and one Fear die) lights up its Hope die gold
 * when Hope is higher, its Fear die purple when Fear is higher, and both dice gold on a critical (equal dice). Dice whose
 * numbers this page does not see never glow, so the light cannot give a secret roll away.
 */
export function dualityGlow(t: DiceThrow, values: readonly number[], age: number): Array<DieGlow | undefined> | undefined {
  const hope = t.dice.findIndex(d => d.role === 'hope'), fear = t.dice.findIndex(d => d.role === 'fear');
  if (hope < 0 || fear < 0 || t.dice[hope].hidden || t.dice[fear].hidden) return undefined;
  const glows: Array<DieGlow | undefined> = t.dice.map(() => undefined);
  if (values[hope] === values[fear]) {
    glows[hope] = { color: 'gold', crit: true, age };
    glows[fear] = { color: 'gold', crit: true, age };
  } else if (values[hope] > values[fear]) {
    glows[hope] = { color: 'gold', crit: false, age };
  } else {
    glows[fear] = { color: 'purple', crit: false, age };
  }
  return glows;
}
