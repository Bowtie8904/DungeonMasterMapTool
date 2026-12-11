#!/bin/bash
# Builds src/main/resources/dice/rapier_wasm3d_bg.wasm: Rapier js-v0.21.0 (the source of the browsers'
# @dimforge/rapier3d-deterministic-compat 0.21.0), deterministic 3D build, with the solver's stage blocks split into
# separate never-inlined functions (split-solver-stages.patch), so Chicory can compile every function in the JVM.
#
# Differences from the npm build, and why:
#  - split-solver-stages.patch: run_worker and init_and_solve were 42k/25k+ wasm instructions; Chicory compiles at
#    most ~24k per function (JVM 64 KB method limit) and interprets the rest (3x slower overall).
#  - wasm-opt off: Binaryen's -O4 inlining built a 158k-instruction function.
#  - wasm-bindgen pinned to 0.2.129 and strip = true (as npm): newer wasm-bindgen, or a kept target_features section,
#    switches the glue to externref / multi-value, which dmmt.app.dice.physics.RapierModule does not implement.
# After building, run TraySimParityTest: it must still match the browsers' npm build frame by frame.
#
# Needs: rustup (stable, target wasm32-unknown-unknown), wasm-pack, git, node. On Windows with the VS 2019 linker,
# keep CARGO_TARGET_DIR short (paths over 260 characters fail to link).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../../.." && pwd)"
WORK="${WORK:-$REPO/tools/rapier-jvm-spike/target/rapier}"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$REPO/tools/rapier-jvm-spike/target/rt}"

# Panic messages embed source paths: map every local prefix to a fixed one, so the binary is the same whoever builds
# it wherever (and carries no user names). rustc sees native paths, so convert them on Windows (Git Bash).
native() { if command -v cygpath > /dev/null; then cygpath -w "$1"; else echo "$1"; fi; }
CARGO_HOME_DIR="${CARGO_HOME:-$HOME/.cargo}"
export RUSTFLAGS="--remap-path-prefix=$(native "$WORK")=/rapier --remap-path-prefix=$(native "$CARGO_HOME_DIR")=/cargo --remap-path-prefix=$(native "$CARGO_TARGET_DIR")=/target"

rm -rf "$WORK"
git clone -q --depth 1 --branch js-v0.21.0 https://github.com/dimforge/rapier "$WORK"
cd "$WORK"
git apply --ignore-whitespace "$HERE/split-solver-stages.patch"

cd bindings/typescript
cargo run -q -p prepare_builds -- -d dim3 -f deterministic
CRATE=builds/rapier3d-deterministic/Cargo.toml
node -e "
const fs = require('fs'); const p = process.argv[1]; let s = fs.readFileSync(p, 'utf8');
s = s.replace(/wasm-opt = \[[\s\S]*?\r?\n\]\r?\n/, 'wasm-opt = false\n');
s = s.replace(/^wasm-bindgen = \"[^\"]*\"/m, 'wasm-bindgen = \"=0.2.129\"');
fs.writeFileSync(p, s);" "$CRATE"
grep -q '^wasm-opt = false' "$CRATE" && grep -q '^wasm-bindgen = "=0.2.129"' "$CRATE"
grep -q '^strip = true' Cargo.toml

cd rapier-compat
wasm-pack build --target web --out-dir ../../rapier-compat/builds/dmmt/wasm-build ../builds/rapier3d-deterministic
cp builds/dmmt/wasm-build/rapier_wasm3d_bg.wasm "$REPO/src/main/resources/dice/rapier_wasm3d_bg.wasm"
echo "Built $REPO/src/main/resources/dice/rapier_wasm3d_bg.wasm; now run TraySimParityTest."
