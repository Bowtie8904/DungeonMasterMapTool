import { describe, expect, it } from 'vitest';
import { TimingCollector } from './client-timings';

describe('TimingCollector', () => {
  it('sums each operation and lists the slowest samples, then starts over', () => {
    let now = 0;
    const timings = new TimingCollector(() => now);
    timings.record('message roll', 12.4);
    timings.record('message roll', 150.6);
    timings.record('main thread stall', 420);
    now = 60_000;
    expect(timings.take()).toEqual({
      seconds: 60,
      ops: {
        'message roll': { count: 2, total: 163, max: 151 },
        'main thread stall': { count: 1, total: 420, max: 420 },
      },
      slow: [{ name: 'main thread stall', ms: 420 }, { name: 'message roll', ms: 151 }],
    });
    now = 120_000;
    expect(timings.take()).toBeNull();
  });

  it('keeps only the ten slowest samples', () => {
    const timings = new TimingCollector(() => 0);
    for (let i = 0; i < 15; i++) timings.record('commit: total', 100 + i);
    const report = timings.take()!;
    expect(report.slow).toHaveLength(10);
    expect(report.slow[0]).toEqual({ name: 'commit: total', ms: 114 });
    expect(report.slow[9]).toEqual({ name: 'commit: total', ms: 105 });
  });
});
