/**
 * Writes the fixture `src/test/resources/dice/tray-reference.json` that `TraySimParityTest` checks the JVM dice sim
 * against: several scenarios run on the browsers' own sim (web/src/dice3d), with the throws, a hash of every frame
 * (dice positions and rotations as float32 bits, opacity, glow, impacts) and the results.
 *
 * Run from the repository root (see README.md):
 *   web/node_modules/.bin/esbuild tools/rapier-jvm-spike/record/reference.ts --bundle --platform=node --format=cjs --outfile=tools/rapier-jvm-spike/target/reference.cjs
 *   node tools/rapier-jvm-spike/target/reference.cjs src/test/resources/dice/tray-reference.json [full-dump.json]
 */
import { createHash } from 'node:crypto';
import { writeFileSync } from 'node:fs';
import { TABLE } from '../../../web/src/dice3d/constants';
import { createDiceSim } from '../../../web/src/dice3d/sim';
import type { DiceSim, DiceThrow, DieStart, FrameDie } from '../../../web/src/dice3d/types';

type Seat = 'top' | 'bottom' | 'left' | 'right';
const f = Math.fround;

function random(seed: number): () => number {
  let a = seed | 0;
  return () => {
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** A die thrown from a seat, like web/src/dice3d/sim.test.ts (host-like start states rounded to float32). */
function dieStart(rand: () => number, seat: Seat, i: number, count: number): DieStart {
  const r = (lo: number, hi: number) => lo + (hi - lo) * rand();
  const off = (i - (count - 1) / 2) * 1.7, sp = r(22, 30), side = r(-5, 5), up = r(1, 5);
  const { halfWidth: hw, halfDepth: hd } = TABLE;
  const seats: Record<Seat, { p: number[]; v: number[] }> = {
    bottom: { p: [r(-3, 3) + off, 4, hd - 1.6], v: [side, up, -sp] },
    top: { p: [r(-3, 3) + off, 4, -hd + 1.6], v: [side, up, sp * 0.8] },
    left: { p: [-hw + 1.6, 4, r(-1.5, 1.5) + off], v: [sp, up, side] },
    right: { p: [hw - 1.6, 4, r(-1.5, 1.5) + off], v: [-sp, up, side] },
  };
  const q = [r(-1, 1), r(-1, 1), r(-1, 1), r(-1, 1)];
  const n = Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
  const { p, v } = seats[seat];
  return {
    p: [f(p[0]), f(p[1]), f(p[2])], q: [f(q[0] / n), f(q[1] / n), f(q[2] / n), f(q[3] / n)],
    v: [f(v[0]), f(v[1]), f(v[2])], w: [f(r(-25, 25)), f(r(-25, 25)), f(r(-25, 25))],
  };
}

const FINISHES = ['matte', 'gloss', 'metal', 'glass'] as const;

function makeThrow(id: string, seq: number, startTick: number, seat: Seat, sides: number[], seed = seq, hidden = false): DiceThrow {
  const rand = random(seed * 7919 + 17);
  return {
    throwId: id, seq, startTick, rollerId: 'p1', rollerName: 'Tester',
    dice: sides.map((s, i) => ({
      sides: s as any, role: i === 0 ? 'hope' : i === 1 ? 'fear' : 'other',
      design: { body: '#123456', ink: '#ffffff', finish: FINISHES[(seed + i) % 4] }, ...hidden && { hidden: true as const },
      start: dieStart(rand, seat, i, sides.length),
    })),
  };
}

/** A coin flicked like `DiceTable.spawn` flicks one (copied from sim.test.ts). */
function coinFlick(id: string, seq: number, startTick: number, seed: number): DiceThrow {
  const rand = random(seed * 104729 + 3);
  const r = (lo: number, hi: number) => lo + (hi - lo) * rand();
  const side = r(-2, 2), up = r(15, 19), speed = r(8, 13);
  const length = Math.hypot(side, speed), flip = r(42, 58), wobble = () => r(-2.5, 2.5);
  const half = rand() * Math.PI, heads = rand() < 0.5;
  const q = heads ? [0, Math.sin(half), 0, Math.cos(half)] : [Math.cos(half), 0, -Math.sin(half), 0];
  const start: DieStart = {
    p: [f(r(-3, 3)), 4, f(TABLE.halfDepth - 1.6)], q: q.map(f) as DieStart['q'], v: [f(side), f(up), f(-speed)],
    w: [f(-speed / length * flip + wobble()), f(wobble()), f(-side / length * flip + wobble())],
  };
  return { throwId: id, seq, startTick, rollerId: 'p1', rollerName: 'Tester',
    dice: [{ sides: 2, role: 'other', design: { body: '#d9a93a', ink: '#3a2606', finish: 'metal' }, start }] };
}

/** At loop tick `at`: add `add` (arriving now, possibly after its start: a late throw) or remove a throw. */
interface Event { at: number; add?: DiceThrow; remove?: string }
interface Scenario { name: string; from: number; to: number; chunk: number; events: Event[] }

const SEATS: Seat[] = ['bottom', 'top', 'left', 'right'];
const SIDES = [2, 4, 6, 8, 10, 12, 20];

function scenarios(): Scenario[] {
  const out: Scenario[] = [];
  // The three throws of sim.test.ts, the third arriving 30 ticks late (a snapshot rewind).
  out.push({ name: 'late-throw-rewind', from: 1000, to: 2800, chunk: 1, events: [
    { at: 1000, add: makeThrow('a', 1, 1000, 'bottom', [20, 12, 6]) },
    { at: 1000, add: makeThrow('b', 2, 1010, 'left', [12, 12, 8, 4]) },
    { at: 1060, add: makeThrow('c', 3, 1030, 'top', [10, 10, 20]) },
  ] });
  // A full table: four seats at once, 20 dice each side of the table, removing one throw mid-roll.
  out.push({ name: 'crowded-table', from: 500, to: 2600, chunk: 4, events: [
    { at: 500, add: makeThrow('n1', 1, 510, 'bottom', [20, 20, 12, 12, 10, 10, 8, 8, 6, 6], 11) },
    { at: 500, add: makeThrow('n2', 2, 510, 'top', [6, 6, 6, 6, 6, 4, 4, 4], 12) },
    { at: 500, add: makeThrow('n3', 3, 515, 'left', [12, 10, 8, 20], 13, true) },
    { at: 500, add: makeThrow('n4', 4, 515, 'right', [4, 4, 2, 20, 12], 14) },
    { at: 700, remove: 'n2' },
  ] });
  // Coins (cocked on edge -> nudges) and d4s, one after another so the world empties and restarts between them.
  const coins: Event[] = [];
  for (let k = 0; k < 10; k++) {
    coins.push({ at: 100 + k * 600, add: coinFlick(`coin${k}`, k + 1, 100 + k * 600, k + 1) });
  }
  coins.push({ at: 3100, add: makeThrow('d4s', 20, 3105, 'right', [4, 4, 4, 4, 4, 4], 5) });
  out.push({ name: 'coins-and-d4s', from: 100, to: 6400, chunk: 30, events: coins });
  // A busy random session: 25 throws of random dice from random seats, overlapping, some arriving late.
  const rand = random(424242);
  const busy: Event[] = [];
  let t = 2000;
  for (let k = 0; k < 25; k++) {
    t += Math.floor(rand() * 160);
    const count = 1 + Math.floor(rand() * 6);
    const sides = Array.from({ length: count }, () => SIDES[Math.floor(rand() * SIDES.length)]);
    const lateBy = rand() < 0.3 ? Math.floor(rand() * 60) : 0;
    busy.push({ at: t + lateBy, add: makeThrow(`r${k}`, k + 1, t, SEATS[Math.floor(rand() * 4)], sides, 100 + k) });
  }
  busy.sort((a, b) => a.at - b.at);
  out.push({ name: 'busy-session', from: 2000, to: 9000, chunk: 7, events: busy });
  return out;
}

const fbuf = new Float32Array(1), ubuf = new Uint32Array(fbuf.buffer);
const dbuf = new Float64Array(1), u64 = new BigUint64Array(dbuf.buffer);
const fhex = (v: number) => { fbuf[0] = v; if (fbuf[0] !== v) throw new Error(`not a float32: ${v}`); return ubuf[0].toString(16); };
const dhex = (v: number) => { dbuf[0] = v; return u64[0].toString(16); };

/** The canonical text of one frame; TraySimParityTest builds the same text. */
function frameText(tick: number, dice: FrameDie[], impacts: Array<{ tick: number; kind: string; sides: number; strength: number; x: number }>): string {
  const parts = [`t${tick}`];
  for (const d of dice) {
    parts.push([d.key, d.sides, d.hidden ? 1 : 0, ...d.position.map(fhex), ...d.rotation.map(fhex), dhex(d.opacity),
      d.glow ? `${d.glow.color}/${d.glow.crit ? 1 : 0}/${d.glow.age}` : '-'].join(','));
  }
  for (const i of impacts) parts.push(['i', i.tick, i.kind, i.sides, i.strength.toFixed(6), dhex(i.x)].join(','));
  return parts.join(';');
}

async function run(s: Scenario, dump: string[] | null) {
  const sim: DiceSim = await createDiceSim();
  const results: Array<{ throwId: string; values: number[]; settledTick: number; at: number }> = [];
  let loopTick = s.from;
  sim.onSettled = r => results.push({ ...r, at: loopTick });
  const hashes: string[] = [];
  for (let tick = s.from; tick < s.to;) {
    const target = Math.min(s.to, tick + s.chunk);
    // Events arriving during this chunk are handed over at its start, in list order.
    for (const e of s.events) {
      if (e.at < tick || e.at >= target) continue;
      if (e.add) sim.addThrow(e.add);
      if (e.remove) sim.removeThrow(e.remove);
    }
    sim.advanceTo(target, Infinity);
    loopTick = target;
    const text = frameText(target, sim.frame().dice, sim.takeImpacts());
    dump?.push(`${s.name} ${text}`);
    hashes.push(createHash('sha256').update(text).digest('hex').slice(0, 16));
    tick = target;
  }
  sim.dispose();
  return { name: s.name, from: s.from, to: s.to, chunk: s.chunk, events: s.events, hashes, results };
}

async function main() {
  const [out, dumpFile] = process.argv.slice(2);
  const dump = dumpFile ? [] as string[] : null;
  const runs = [];
  for (const s of scenarios()) {
    const r = await run(s, dump);
    console.log(`${r.name}: ${r.hashes.length} frames, ${r.results.length} results`);
    runs.push(r);
  }
  writeFileSync(out, JSON.stringify({ generatedBy: 'tools/rapier-jvm-spike/record/reference.ts', scenarios: runs }) + '\n');
  if (dumpFile) writeFileSync(dumpFile, dump!.join('\n') + '\n');
}

main().catch(e => { console.error(e); process.exit(1); });
