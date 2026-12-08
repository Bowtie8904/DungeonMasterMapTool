import { TraySim } from './sim-engine';
import type { Rapier } from './sim-world';
import type { DiceSim } from './types';

let rapier: Promise<Rapier> | null = null;

/**
 * Loads and starts the Rapier physics engine (deterministic build, WASM inlined) once per page, as its own chunk, so
 * nothing of it loads while physical dice are off. Starting it twice at the same time instantiates the WASM module twice
 * and leaves worlds of the first instance running on the memory of the second (wrong dice results), so every world shares
 * this one start.
 */
function loadRapier(): Promise<Rapier> {
  rapier ??= import('@dimforge/rapier3d-deterministic-compat').then(async R => {
    await R.init();
    return R;
  });
  rapier.catch(() => { rapier = null; });
  return rapier;
}

/** Creates the shared dice world. */
export async function createDiceSim(): Promise<DiceSim> {
  return new TraySim(await loadRapier());
}
