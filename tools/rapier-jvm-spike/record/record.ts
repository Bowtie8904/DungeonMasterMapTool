/**
 * Spike: records every call the real dice sim (web/src/dice3d) makes into the Rapier WebAssembly module, so the JVM
 * replay (RapierReplay.java) can run the same calls on the same .wasm under Chicory and compare bit for bit.
 *
 * The log is a flat list of events:
 *   ['w', ptr, base64]                    bytes JS glue wrote into wasm memory
 *   ['c', name, args, ret, children]      export call; children are the imports wasm called during it
 *   ['i', name, args, ret, children]      import call; children are its writes and nested export calls
 *   ['h', tick, sha256, bytes]            hash of the whole wasm memory at a tick boundary
 *   ['r', throwId, values, settledTick]   a settled result (for the report)
 * Numbers are encoded as the hex of their float64 bits (exact, keeps -0/NaN), BigInts as 'n<decimal>'.
 */
import { createHash } from 'node:crypto';
import { writeFileSync } from 'node:fs';
import { gzipSync } from 'node:zlib';

type Ev = unknown[];
const top: Ev[] = [];
const stack: Ev[][] = [top];
let memory: WebAssembly.Memory | null = null;
let recording = !process.env.NO_RECORD;
let stepNanos = 0n, steps = 0;

const f64 = new Float64Array(1);
const u64 = new BigUint64Array(f64.buffer);
function enc(v: unknown): unknown {
  if (typeof v === 'number') { f64[0] = v; return u64[0].toString(16); }
  if (typeof v === 'bigint') return 'n' + v.toString();
  if (typeof v === 'boolean') return v ? 'b1' : 'b0';
  if (v === undefined) return null;
  return 'o'; // a JS object handed to/through an import (never a wasm value)
}

function recordWrite(view: ArrayBufferView, byteOffset: number, byteLength: number): void {
  if (!recording || !memory || view.buffer !== memory.buffer || byteLength === 0) return;
  const bytes = new Uint8Array(memory.buffer, byteOffset, byteLength);
  stack[stack.length - 1].push(['w', byteOffset, Buffer.from(bytes).toString('base64')]);
}

// JS glue writes into wasm memory through typed-array .set and DataView setters.
const typedProto = Object.getPrototypeOf(Uint8Array.prototype);
const origSet = typedProto.set;
typedProto.set = function (this: Uint8Array, src: ArrayLike<number>, offset = 0) {
  origSet.call(this, src, offset);
  recordWrite(this, this.byteOffset + offset * this.BYTES_PER_ELEMENT, src.length * this.BYTES_PER_ELEMENT);
};
for (const [name, size] of [['setInt8', 1], ['setUint8', 1], ['setInt16', 2], ['setUint16', 2], ['setInt32', 4],
  ['setUint32', 4], ['setFloat32', 4], ['setFloat64', 8], ['setBigInt64', 8], ['setBigUint64', 8]] as const) {
  const orig = (DataView.prototype as any)[name];
  (DataView.prototype as any)[name] = function (this: DataView, off: number, ...rest: unknown[]) {
    orig.call(this, off, ...rest);
    recordWrite(this, this.byteOffset + off, size);
  };
}

function wrap(kind: 'c' | 'i', name: string, fn: (...a: unknown[]) => unknown) {
  if (name.startsWith('rawphysicspipeline_step')) {
    const inner = fn;
    fn = (...a: unknown[]) => { const t0 = process.hrtime.bigint(); try { return inner(...a); } finally { stepNanos += process.hrtime.bigint() - t0; steps++; } };
  }
  return (...args: unknown[]) => {
    if (!recording) return fn(...args);
    const children: Ev[] = [];
    const ev: Ev = [kind, name, args.map(enc), null, children];
    stack[stack.length - 1].push(ev);
    stack.push(children);
    try {
      const ret = fn(...args);
      ev[3] = enc(ret);
      return ret;
    } finally {
      stack.pop();
    }
  };
}

const origInstantiate = WebAssembly.instantiate;
(WebAssembly as any).instantiate = async (src: BufferSource, imports: Record<string, Record<string, unknown>>) => {
  const wrappedImports: Record<string, Record<string, unknown>> = {};
  for (const [mod, fns] of Object.entries(imports)) {
    wrappedImports[mod] = {};
    for (const [n, f] of Object.entries(fns)) {
      wrappedImports[mod][n] = typeof f === 'function' ? wrap('i', n, f as any) : f;
    }
  }
  if (memory) return (origInstantiate as any)(src, imports); // only the first (Rapier) module is recorded
  const res = await (origInstantiate as any)(src, wrappedImports) as WebAssembly.WebAssemblyInstantiatedSource;
  if (!res.instance) return res;
  const exports: Record<string, unknown> = {};
  for (const [n, v] of Object.entries(res.instance.exports)) {
    exports[n] = typeof v === 'function' ? wrap('c', n, v as any) : v;
  }
  memory = res.instance.exports.memory as WebAssembly.Memory;
  return { instance: { exports }, module: res.module };
};

function hashMemory(tick: number): void {
  const buf = new Uint8Array(memory!.buffer);
  top.push(['h', tick, createHash('sha256').update(buf).digest('hex'), buf.length]);
}

async function main(): Promise<void> {
  const { createDiceSim } = await import('../../../web/src/dice3d/sim');
  const { TABLE } = await import('../../../web/src/dice3d/constants');
  const sim = await createDiceSim();

  // Throws like web/src/dice3d/sim.test.ts makes them (host-like start states rounded to float32).
  function random(seed: number): () => number {
    let a = seed | 0;
    return () => {
      a = (a + 0x6d2b79f5) | 0;
      let t = Math.imul(a ^ (a >>> 15), 1 | a);
      t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
      return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
  }
  type Seat = 'top' | 'bottom' | 'left' | 'right';
  const fr = Math.fround;
  function dieStart(rand: () => number, seat: Seat, i: number, count: number) {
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
      p: [fr(p[0]), fr(p[1]), fr(p[2])], q: [fr(q[0] / n), fr(q[1] / n), fr(q[2] / n), fr(q[3] / n)],
      v: [fr(v[0]), fr(v[1]), fr(v[2])], w: [fr(r(-25, 25)), fr(r(-25, 25)), fr(r(-25, 25))],
    } as any;
  }
  function makeThrow(id: string, seq: number, startTick: number, seat: Seat, sides: number[]) {
    const rand = random(seq * 7919 + 17);
    return {
      throwId: id, seq, startTick, rollerId: 'p1', rollerName: 'Tester',
      dice: sides.map((s, i) => ({
        sides: s, role: i === 0 ? 'hope' : i === 1 ? 'fear' : 'other',
        design: { body: '#123456', ink: '#ffffff', finish: 'matte' }, start: dieStart(rand, seat, i, sides.length),
      })),
    } as any;
  }

  const results: Array<{ throwId: string; values: number[]; settledTick: number }> = [];
  sim.onSettled = r => { results.push(r); top.push(['r', r.throwId, r.values, r.settledTick]); };

  sim.addThrow(makeThrow('a', 1, 1000, 'bottom', [20, 12, 6]));
  sim.addThrow(makeThrow('b', 2, 1010, 'left', [12, 12, 8, 4]));
  hashMemory(0);
  let tick = 1000;
  const lateAt = 1060;
  for (; tick < 4000; tick++) {
    if (tick === lateAt) sim.addThrow(makeThrow('c', 3, 1030, 'top', [10, 10, 20])); // late: forces a snapshot rewind
    sim.advanceTo(tick + 1);
    sim.takeImpacts();
    if (tick % 4 === 0) sim.frame(); // the streaming page reads a frame every 4th tick
    if (tick % 30 === 0) hashMemory(tick);
    if (!sim.busy && tick > lateAt) break;
  }
  hashMemory(tick);
  recording = false;

  let calls = 0, writes = 0, imports = 0;
  const count = (evs: Ev[]) => { for (const e of evs) { if (e[0] === 'c') calls++; if (e[0] === 'w') writes++; if (e[0] === 'i') imports++; if (e[0] === 'c' || e[0] === 'i') count(e[4] as Ev[]); } };
  count(top);
  const out = process.argv[2];
  writeFileSync(out, gzipSync(JSON.stringify(top)));
  console.log(`ticks up to ${tick}; ${calls} export calls, ${imports} import calls, ${writes} memory writes`);
  console.log('results', JSON.stringify(results));
  console.log(`${steps} physics steps, avg ${(Number(stepNanos) / 1e6 / steps).toFixed(3)} ms (V8)`);
}

main().catch(e => { console.error(e); process.exit(1); });
