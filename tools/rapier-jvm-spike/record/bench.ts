/** Times the browsers' sim (V8) on the parity scenarios with the same per-tick loop as the JVM bench. */
import { readFileSync } from 'node:fs';
import { createDiceSim } from '../../../web/src/dice3d/sim';

async function main() {
  const fx = JSON.parse(readFileSync(process.argv[2], 'utf8'));
  for (let round = 1; round <= 4; round++) {
    for (const s of fx.scenarios) {
      const sim = await createDiceSim();
      let busyMs = 0, busyTicks = 0, worst = 0;
      for (let tick = s.from; tick < s.to; tick++) {
        for (const e of s.events) {
          if (e.at !== tick) continue;
          if (e.add) sim.addThrow(e.add);
          if (e.remove) sim.removeThrow(e.remove);
        }
        const a = performance.now();
        sim.advanceTo(tick + 1, Infinity);
        sim.frame();
        sim.takeImpacts();
        const ms = performance.now() - a;
        if (sim.busy) { busyMs += ms; busyTicks++; }
        worst = Math.max(worst, ms);
      }
      sim.dispose();
      if (round === 4) console.log(`V8 ${s.name.padEnd(18)} avg ${(busyMs / Math.max(1, busyTicks)).toFixed(2)} ms per busy tick, worst call ${worst.toFixed(1)} ms`);
    }
  }
}
main();
