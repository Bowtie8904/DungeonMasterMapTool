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
