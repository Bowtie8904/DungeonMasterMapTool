// Loading the physics: worlds created at the same time must share one start of the Rapier WASM module (two starts left
// the first world running on the second instance's memory, and two browsers got different dice).
import { afterEach, describe, expect, it, vi } from 'vitest';

const RAPIER = '@dimforge/rapier3d-deterministic-compat';

afterEach(() => {
  vi.doUnmock(RAPIER);
  vi.resetModules();
});

describe('dice physics loading', () => {
  it('starts Rapier once for worlds created at the same time', async () => {
    vi.resetModules();
    let starts = 0;
    vi.doMock(RAPIER, async importOriginal => {
      const real = await importOriginal<typeof import('@dimforge/rapier3d-deterministic-compat')>();
      return { ...real, init: async () => { starts++; return real.init(); } };
    });
    const { createDiceSim } = await import('./sim');
    const sims = await Promise.all([createDiceSim(), createDiceSim(), createDiceSim()]);
    sims.push(await createDiceSim());
    expect(starts).toBe(1);
    for (const sim of sims) sim.dispose();
  });
});
