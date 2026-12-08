/**
 * Building the Rapier world of the dice tray: integration parameters, the table (floor, walls, ceiling) and the dice.
 * Every number handed to Rapier is a 32-bit float made only with + - * / (`Math.fround`), so every browser feeds the
 * deterministic engine bit-identical inputs.
 *
 * Contact parameters: Rapier mixes two colliders' coefficients with a combine rule, and when the two rules differ the
 * higher one wins (Max > Multiply > Min > Average). Dice use `Average` (lowest), so the table's rule decides:
 * - floor: friction 0.45 with `Max`, restitution 0.32 with `Min`  -> die/floor = 0.45 / 0.32;
 * - walls and ceiling: friction 0.1 with `Min`, restitution 0.6 with `Max` -> die/wall = 0.1 / 0.6;
 * - die/die: both `Average` of 0.25 / 0.45 -> 0.25 / 0.45.
 * So the per-pair table in `CONTACT` is reproduced exactly (dice are the only dynamic bodies).
 */
import type * as RapierModule from '@dimforge/rapier3d-deterministic-compat';
import { CONTACT, DIE_DAMPING, GRAVITY, TABLE, TICK_HZ, type TraySides } from './constants';
import { dieShape } from './geometry';
import type { ThrowDie } from './types';

export type Rapier = typeof RapierModule;
export type PhysicsWorld = RapierModule.World;

const f = Math.fround;
/** Contact forces below this are not reported at all (a resting d4 weighs about 30 force units, a d20 about 140). */
const CONTACT_EVENT_THRESHOLD = 20;
/** Half thickness of the table's floor, walls and ceiling (thick slabs, so nothing tunnels through). */
const SLAB = 1;

/** Sets every integration parameter explicitly (also after restoring a snapshot), so no engine default can differ. */
export function configureWorld(world: PhysicsWorld): void {
  world.gravity = { x: 0, y: f(GRAVITY), z: 0 };
  const p = world.integrationParameters;
  p.dt = f(1 / TICK_HZ);
  p.lengthUnit = 1;
  p.numSolverIterations = 4;
  p.numInternalPgsIterations = 1;
  p.normalizedAllowedLinearError = f(0.005);
  p.normalizedPredictionDistance = f(0.02);
  p.maxCcdSubsteps = 1;
  p.contact_natural_frequency = 30;
}

/** A new world with the table's fixed colliders. */
export function createWorld(R: Rapier): PhysicsWorld {
  const world = new R.World({ x: 0, y: f(GRAVITY), z: 0 });
  configureWorld(world);
  const { halfWidth: hw, halfDepth: hd, ceiling } = TABLE;
  const Rule = R.CoefficientCombineRule;
  const slab = (hx: number, hy: number, hz: number, x: number, y: number, z: number, floor: boolean) => {
    const c = floor ? CONTACT.floor : CONTACT.wall;
    world.createCollider(R.ColliderDesc.cuboid(f(hx), f(hy), f(hz)).setTranslation(f(x), f(y), f(z))
      .setFriction(f(c.friction)).setRestitution(f(c.restitution))
      .setFrictionCombineRule(floor ? Rule.Max : Rule.Min).setRestitutionCombineRule(floor ? Rule.Min : Rule.Max));
  };
  const half = ceiling / 2 + SLAB;
  slab(hw + 2 * SLAB, SLAB, hd + 2 * SLAB, 0, -SLAB, 0, true);
  slab(hw + 2 * SLAB, SLAB, hd + 2 * SLAB, 0, ceiling + SLAB, 0, false);
  slab(SLAB, half, hd + 2 * SLAB, -(hw + SLAB), ceiling / 2, 0, false);
  slab(SLAB, half, hd + 2 * SLAB, hw + SLAB, ceiling / 2, 0, false);
  slab(hw + 2 * SLAB, half, SLAB, 0, ceiling / 2, -(hd + SLAB), false);
  slab(hw + 2 * SLAB, half, SLAB, 0, ceiling / 2, hd + SLAB, false);
  return world;
}

const hullPoints = new Map<TraySides, Float32Array>();

function points(sides: TraySides): Float32Array {
  let pts = hullPoints.get(sides);
  if (!pts) { pts = new Float32Array(dieShape(sides).vertices.flat()); hullPoints.set(sides, pts); }
  return pts;
}

/** Adds a die as a dynamic body at its start state; returns the body handle. */
export function spawnDie(R: Rapier, world: PhysicsWorld, die: ThrowDie): number {
  const { p, q, v, w } = die.start;
  const body = world.createRigidBody(R.RigidBodyDesc.dynamic()
    .setTranslation(f(p[0]), f(p[1]), f(p[2]))
    .setRotation({ x: f(q[0]), y: f(q[1]), z: f(q[2]), w: f(q[3]) })
    .setLinvel(f(v[0]), f(v[1]), f(v[2]))
    .setAngvel({ x: f(w[0]), y: f(w[1]), z: f(w[2]) })
    .setLinearDamping(f(DIE_DAMPING.linear)).setAngularDamping(f(DIE_DAMPING.angular))
    .setCanSleep(true).setCcdEnabled(true));
  const collider = R.ColliderDesc.convexHull(points(die.sides));
  if (!collider) throw new Error(`no convex hull for d${die.sides}`);
  // Contact forces above a small threshold are reported for the dice sounds (sim-impacts.ts); they do not change the physics.
  world.createCollider(collider.setDensity(1)
    .setActiveEvents(R.ActiveEvents.CONTACT_FORCE_EVENTS).setContactForceEventThreshold(f(CONTACT_EVENT_THRESHOLD))
    .setFriction(f(CONTACT.dice.friction)).setRestitution(f(CONTACT.dice.restitution))
    .setFrictionCombineRule(R.CoefficientCombineRule.Average).setRestitutionCombineRule(R.CoefficientCombineRule.Average), body);
  return body.handle;
}
