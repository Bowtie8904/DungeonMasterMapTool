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
`RapierModule` for the wasm-bindgen glue (JS object heap emulation, the 29 imports). The module is `src/main/resources/dice/rapier_wasm3d_bg.wasm`
(at first the npm file; now our own build, see the last section).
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

# Our own Rapier build for the JVM (2026-12-11)

`src/main/resources/dice/rapier_wasm3d_bg.wasm` is now our own build of Rapier js-v0.21.0 (deterministic, 3D), made
by `rapier-build/build.sh`, instead of the npm file:

- `rapier-build/split-solver-stages.patch` wraps the solver's stage blocks (`staged_island_solver::worker::run_worker`,
  42k instructions, and `StagedIslandSolver::init_and_solve`, 25k) in `split(|| ...)`, a `#[inline(never)]` generic, so
  each block becomes its own function (made with `rapier-build/split-blocks.cjs`). Code layout only.
- `wasm-opt` off (its -O4 inlining built the 158k-instruction function); `wasm-bindgen` pinned to npm's 0.2.129 and
  `strip = true` kept, so the glue ABI stays the one `RapierModule` implements.
- Result: the largest function is 20k instructions; Chicory compiles all of them.

Variants tried on the way (largest functions): no wasm-opt 47k/34k; `-inline-threshold=50` 34k/26k; threshold 0
42k/25k -- inlining was not the cause of the last two, the solver functions themselves were.

**Parity:** the patched build in the JVM matches the npm build in V8 on every frame and result of the four parity
scenarios (so do the unpatched local builds). The browsers keep the npm package for now.

**Speed** (warm, per busy tick; Chicory with `ByteArrayMemory`):

| scenario | V8 (npm) | JVM, npm wasm | JVM, our build |
|---|---|---|---|
| late throw (10 dice) | 0.08 ms | 3.5 ms | 1.1-1.3 ms |
| crowded table (27 dice) | 0.15 ms | 6.7 ms | 2.3-2.9 ms |
| coins and d4s | 0.03 ms | 1.2 ms | 0.4-0.6 ms |
| busy session | 0.19 ms | 6.0 ms | 2.1-3.1 ms |

Late-throw catch-up (worst call) dropped from ~0.4 s to ~0.18 s; cold start ~4 s (1.2 s with the compile cache).
At 120 Hz a crowded roll now takes about a quarter of one core.

**Reproducibility:** `build.sh` remaps source paths (`--remap-path-prefix`), so the binary carries no local paths
or user names. Builds from different clone folders still differ in function *order* only (Cargo's crate metadata hash
includes the checkout path, which changes symbol names and so the link order); the code is the same, and both builds
tested pass `TraySimParityTest`. That test is the gate for any rebuild.

# Native engine on Windows: Wasmtime (2026-12-11)

On Windows x64 the DM app runs the same Rapier module as native code with Wasmtime 51.0.0 (the official C API release,
checksum-pinned in `pom.xml`, downloaded by the Maven profile `wasmtime-windows-x64` and bundled in the jar), called
through Java's foreign function API (`dmmt.app.dice.physics.WasmtimeEngine`). Chicory stays as the engine everywhere
else and whenever Wasmtime cannot load (`ChicoryEngine`; both behind `WasmEngine`). `-Ddmmt.dice.engine=chicory|wasmtime`
forces one; `-Ddmmt.dice.wasmtime=<path>` uses another `wasmtime.dll`.

**Parity:** `TraySimParityTest` runs every scenario on both engines; Wasmtime matches the browsers bit for bit too.

**Speed** (warm, per busy tick):

| scenario | V8 | Chicory | Wasmtime |
|---|---|---|---|
| late throw (10 dice) | 0.08 ms | 1.0-1.3 ms | 0.23 ms |
| crowded table (27 dice) | 0.15 ms | 2.0-2.9 ms | 0.40 ms |
| coins and d4s | 0.03 ms | 0.4-0.6 ms | 0.07 ms |
| busy session | 0.19 ms | 1.9-3.1 ms | 0.37 ms |

A full table now costs about 5 % of one core. Start: the DLL is extracted to `%TEMP%\dmmt-dice-physics\wasmtime-51.0.0`,
Cranelift compiles the module in 1.2-3.4 s (not cached; Wasmtime could serialize it, but loading serialized code from a
user-writable folder needs care). The DLL adds 21 MB to the jar.
