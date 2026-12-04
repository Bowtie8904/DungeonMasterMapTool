// Traversal of automation step trees. A step holds nested step lists in a branch (`then`, `else`), a loop body (`forEach`
// `steps`) and table outcomes (`outcomes[i].steps`); every walker of a rule's steps goes through these functions.
import type { Step } from './schema';

/** A step list nested in a step, with its JSON Pointer below the step (`/then`, `/else`, `/steps`, `/outcomes/<i>/steps`). */
export interface NestedSteps { steps: Step[]; path: string }

/** The step lists nested directly in a step: both arms of a branch, a loop body and each table outcome. */
export function nestedStepLists(step: Step): NestedSteps[] {
  switch (step.type) {
    case 'branch': return [{ steps: step.then, path: '/then' }, { steps: step.else ?? [], path: '/else' }];
    case 'forEach': return [{ steps: step.steps, path: '/steps' }];
    case 'table': return step.outcomes.map((outcome, i) => ({ steps: outcome.steps ?? [], path: `/outcomes/${i}/steps` }));
    default: return [];
  }
}

/** Every step of a list and of the lists nested in it, depth first: each step comes before its nested steps. */
export function* walkSteps(steps: readonly Step[]): Generator<Step> {
  for (const step of steps) {
    yield step;
    for (const nested of nestedStepLists(step)) yield* walkSteps(nested.steps);
  }
}

/** The steps of `walkSteps`, in the same order, each with its JSON Pointer; `path` is the pointer of the list itself. */
export function* walkStepPaths(steps: readonly Step[], path: string): Generator<[Step, string]> {
  for (const [i, step] of steps.entries()) {
    const at = `${path}/${i}`;
    yield [step, at];
    for (const nested of nestedStepLists(step)) yield* walkStepPaths(nested.steps, `${at}${nested.path}`);
  }
}
