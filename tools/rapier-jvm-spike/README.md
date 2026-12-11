# Spike: Rapier dice physics inside the JVM (Chicory)

Question: can the DM desktop app run the same dice physics as the browsers (instead of replaying a player's stream)?
The browsers use `@dimforge/rapier3d-deterministic-compat` (Rapier compiled to WebAssembly). This spike runs that exact
`.wasm` in the JVM with [Chicory](https://chicory.dev) (pure-Java WebAssembly runtime) and checks it bit for bit.

## How it works

1. `record/record.ts` runs the real `TraySim` (`web/src/dice3d`) in Node with three throws (10 dice; throw `c` arrives
   30 ticks late, so the sim restores a snapshot and re-simulates). A hook around `WebAssembly.instantiate` logs every
   export call (args, result), every import callback (args wasm passed, value JS returned), every byte the JS glue wrote
   into wasm memory, and a SHA-256 of the whole wasm memory every 30 ticks.
2. `RapierReplay.java` loads the same `.wasm` in Chicory, answers imports from the log, replays every export call with
   the recorded arguments and compares results, import arguments (which carry all dice positions and rotations) and the
   memory hashes.

## Run

```
cd tools/rapier-jvm-spike
mvn -q dependency:copy-dependencies -DoutputDirectory=target/lib
../../web/node_modules/.bin/esbuild record/record.ts --bundle --platform=node --format=cjs --outfile=target/record.cjs
node target/record.cjs target/trace.json.gz
javac -d target/classes -cp "target/lib/*" src/main/java/dmmt/spike/RapierReplay.java
java -cp "target/classes;target/lib/*" dmmt.spike.RapierReplay ../../web/node_modules/@dimforge/rapier3d-deterministic-compat/dist/rapier_wasm3d_bg.wasm target/trace.json.gz compiled 3
```

(`interp` instead of `compiled` uses Chicory's interpreter; `NO_RECORD=1 node target/record.cjs x` times V8 alone.)

## Results (2026-12-11, Temurin 25, Node 20)

| | per physics step (10 dice) | bit-identical |
|---|---|---|
| V8 (Node) | 0.24 ms | reference |
| Chicory interpreter | 6.5-7.3 ms | yes: 0 of 360,859 values differ, 24/24 memory hashes equal |
| Chicory compiled (runtime, warm) | 2.7-2.9 ms | yes: same |

- Determinism holds, including snapshot take/restore and the rewind.
- Negative control: flipping the lowest bit of one die's start velocity gives mismatches at once and the replay loses
  sync, so the check is not vacuous.
- Compiling the module at runtime takes about 3 s (once per app start; Chicory also has a build-time compiler).
  Four huge functions (28k-159k wasm instructions, likely the solver/pipeline) exceed JVM method limits and stay
  interpreted, which is most of the gap to V8.
- At 120 Hz, 2.8 ms per step is about a third of one core while 10 dice roll; a rewind of 240 ticks would take ~0.7 s.

## Not covered

The replay feeds recorded calls; it does not yet contain a Java version of the wasm-bindgen glue or of `TraySim`'s
logic (throw schedule, snapshots/rewind, settle/nudge, freezing, fresh world when empty). The trace shows which part of
the glue is needed: 106 distinct exports/imports.

# Prototype: the dice tray in the JVM (`dmmt.app.dice.physics`)

`TraySim` is a line-by-line port of `web/src/dice3d/sim-engine.ts` (with `sim-world.ts`, `sim-state.ts`,
`sim-impacts.ts`) on the same Rapier `.wasm`, run by Chicory. `RapierWorld` stands in for Rapier's TS `World` and
`RapierModule` for the wasm-bindgen glue (JS object heap emulation, the 29 imports). The pom copies the `.wasm` from
`web/node_modules` into the jar (`/dice/rapier_wasm3d_bg.wasm`), so the DM app always runs the browsers' exact binary.
Not wired into `DmDice` yet: the DM view still plays the streamed frames.

## Parity

`TraySimParityTest` replays the scenarios in `src/test/resources/dice/tray-reference.json` (written by
`record/reference.ts` from the browsers' own sim) and compares a hash of every frame (positions and rotations as
float32 bits, opacity, glow, impacts) and every result:

- late throw with a snapshot rewind (10 dice), crowded table (27 dice from four seats, one throw removed mid-roll,
  a hidden throw), 10 coins and six d4s (nudges, world restarts), a busy session of 25 random overlapping throws
  (some late) -- all bit-identical, 3,535 frames, 42 results.
- Negative control: disabling nudges in the Java port only fails 3 of 4 scenarios.

Regenerate the fixture after any change to the browser sim, `geometry.ts` or the Rapier version:

```
web/node_modules/.bin/esbuild tools/rapier-jvm-spike/record/reference.ts --bundle --platform=node --format=cjs --outfile=tools/rapier-jvm-spike/target/reference.cjs
node tools/rapier-jvm-spike/target/reference.cjs src/test/resources/dice/tray-reference.json
```

## Speed (2026-12-11, warm, same per-tick loop; `record/bench.ts` for V8)

| scenario | V8 per busy tick | JVM per busy tick |
|---|---|---|
| late throw (10 dice) | 0.08 ms | 3.5 ms |
| crowded table (27 dice) | 0.15 ms | 6.7 ms |
| coins and d4s | 0.03 ms | 1.2 ms |
| busy session | 0.19 ms | 6.0 ms |

- The tick budget at 120 Hz is 8.3 ms: the JVM keeps up, but uses most of a core during a crowded roll, and a late
  throw's catch-up (re-simulating up to 2 s) takes up to ~0.4 s.
- Profile: ~70 % of the time is Chicory's interpreter running four huge Rapier functions that exceed the JVM's 64 KB
  method limit and cannot be compiled (Chicory compiles up to ~24k wasm instructions per function). From the call
  graph (`wasm-opt --print-call-graph`): function 2683 (159k instructions) and 357 (37k) run on every physics step;
  305 (28k) only in `serializeAll` (a snapshot every 12 ticks) and 1435 (48k) only in `deserializeAll` (rewinds).
- Binaryen 123 cannot fix this: it has no outlining/function-splitting pass, and `-Oz` shrinks these functions by
  under 1 % (2683: 159,333 -> 158,485). Remaining routes: build Rapier ourselves with less inlining and ship that one
  build to the browsers and the JVM alike (needs the Rust toolchain and the same `enhanced-determinism` build), a
  custom wasm function splitter, or a native runtime (Wasmtime via JNI) instead of Chicory.
- Cold start: 5-8 s (parse + compile); with the compile cache (`-Ddmmt.dice.cacheDir=<dir>`, 1.4 MB) 1.2 s.
