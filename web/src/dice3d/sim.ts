import { TraySim } from './sim-engine';
import type { DiceSim } from './types';

/**
 * Creates the shared dice world. The Rapier physics engine (deterministic build, WASM inlined) is loaded here on first
 * use, as its own chunk, so nothing of it loads while physical dice are off.
 */
export async function createDiceSim(): Promise<DiceSim> {
  const R = await import('@dimforge/rapier3d-deterministic-compat');
  await R.init();
  return new TraySim(R);
}
