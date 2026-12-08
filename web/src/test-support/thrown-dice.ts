// A stand-in for the page's physical dice (dice3d/physical-roll.ts `setRollFaces`) that records every throw and answers with
// chosen faces. Call `restore()` after the test (afterEach), which rolls locally again.
import { localFaces, setRollFaces } from '../dice3d/physical-roll';

export interface ThrownDice {
  /** The sides of each throw, in order. */
  readonly throws: number[][];
  restore(): void;
}

/** Answers each throw with `faces(sides)` (default: every die shows its highest face). */
export function fakeThrownDice(faces: (sides: number[], throwIndex: number) => number[] = sides => [...sides]): ThrownDice {
  const throws: number[][] = [];
  setRollFaces(sides => {
    throws.push([...sides]);
    return Promise.resolve(faces(sides, throws.length - 1));
  });
  return { throws, restore: () => setRollFaces(sides => Promise.resolve(localFaces(sides))) };
}
