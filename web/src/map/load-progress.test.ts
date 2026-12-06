import { describe, expect, it } from 'vitest';
import { LoadProgress } from './load-progress';
import { progressFraction } from '../app/loading-overlay';

describe('LoadProgress', () => {
  it('sums bytes and counts finished files', () => {
    const progress = new LoadProgress();
    progress.begin('a');
    progress.begin('b');
    progress.bytes('a', 50, 100);
    progress.bytes('b', 10, 300);
    expect(progress.snapshot()).toEqual({ count: 2, done: 0, loaded: 60, total: 400 });
    expect(progress.pending).toBe(2);
    progress.finish('a');
    expect(progress.snapshot()).toEqual({ count: 2, done: 1, loaded: 110, total: 400 });
    expect(progressFraction(progress.snapshot())).toBeCloseTo(110 / 400);
  });

  it('falls back to the file count while a size is unknown', () => {
    const progress = new LoadProgress();
    progress.begin('a');
    progress.begin('b');
    progress.bytes('a', 50, null);
    progress.finish('b');
    const snapshot = progress.snapshot();
    expect(snapshot.total).toBeNull();
    expect(progressFraction(snapshot)).toBe(0.5);
  });

  it('ignores a total smaller than the received bytes (a compressed response)', () => {
    const progress = new LoadProgress();
    progress.begin('a');
    progress.bytes('a', 500, 100);
    expect(progress.snapshot().total).toBeNull();
  });

  it('forgets finished downloads for the next map', () => {
    const progress = new LoadProgress();
    progress.begin('a');
    progress.begin('b');
    progress.finish('a');
    progress.forgetFinished();
    expect(progress.snapshot()).toEqual({ count: 1, done: 0, loaded: 0, total: null });
    expect(progressFraction({ count: 0, done: 0, loaded: 0, total: 0 })).toBeNull();
  });
});
