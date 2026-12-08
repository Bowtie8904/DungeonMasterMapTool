import { afterEach, describe, expect, it, vi } from 'vitest';
import { PhysicalRoller, afterDiceStill, localFaces, rollFaces, setDiceStill, setRollFaces } from './physical-roll';

afterEach(() => { vi.useRealTimers(); setRollFaces(sides => Promise.resolve(localFaces(sides))); setDiceStill(() => Promise.resolve()); });

describe('dice a page rolls for itself', () => {
  it('asks the host and resolves with the faces of its answer', async () => {
    const sent: Array<Record<string, unknown>> = [];
    const roller = new PhysicalRoller(m => { sent.push(m); return true; });
    const faces = roller.roll([12, 6], ['hope', 'other']);
    expect(sent).toEqual([{ type: 'throwRequest', requestId: sent[0].requestId, sides: [12, 6], roles: ['hope', 'other'] }]);
    roller.answered(sent[0].requestId as string, [11, 2]);
    await expect(faces).resolves.toEqual([11, 2]);
  });

  it('rolls locally when it cannot ask, gets no answer in time, loses the connection or gets faces that do not fit', async () => {
    vi.useFakeTimers();
    const fit = (faces: number[], sides: number[]) => faces.length === sides.length && faces.every((f, i) => f >= 1 && f <= sides[i]);
    const offline = new PhysicalRoller(() => false);
    expect(fit(await offline.roll([20]), [20])).toBe(true);
    const sent: Array<Record<string, unknown>> = [];
    const roller = new PhysicalRoller(m => { sent.push(m); return true; }, 1000);
    const late = roller.roll([8]);
    vi.advanceTimersByTime(1000);
    expect(fit(await late, [8])).toBe(true);
    const lost = roller.roll([4, 4]);
    roller.disconnected();
    expect(fit(await lost, [4, 4])).toBe(true);
    const wrong = roller.roll([6]);
    roller.answered(sent.at(-1)!.requestId as string, [9]);
    expect(fit(await wrong, [6])).toBe(true);
  });

  it('rolls through the roller the page set, locally without one', async () => {
    expect((await rollFaces([6, 6])).every(f => f >= 1 && f <= 6)).toBe(true);
    setRollFaces(sides => Promise.resolve(sides.map(() => 3)));
    await expect(rollFaces([6, 6])).resolves.toEqual([3, 3]);
  });
});

describe('work that waits for the dice', () => {
  it('runs once the dice are still, folding the calls made while waiting into one run', async () => {
    let release: () => void = () => {};
    setDiceStill(() => new Promise<void>(resolve => { release = resolve; }));
    const run = vi.fn();
    const later = afterDiceStill(run);
    later(); later(); later();
    await Promise.resolve();
    expect(run).not.toHaveBeenCalled();
    release();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(run).toHaveBeenCalledOnce();
    setDiceStill(() => Promise.reject(new Error('map page gone')));
    later();
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(run).toHaveBeenCalledTimes(2);
  });
});
