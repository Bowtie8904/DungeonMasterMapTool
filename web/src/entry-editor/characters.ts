// Task CE7: which characters a step can name ("Whose", "To", "From", a "For each…" list): the picks of the "Ask the player to pick
// characters" steps before it, and the "For each…" steps around it that go through such a pick. Only steps whose results the
// step can read count: earlier steps of its own list and of the lists around it (not those inside an earlier "If…").

import { isObject } from '../automation-v2/diagnostics';
import { parseCharacterList } from './expressions';
import { pointerKeys, ruleOfStep, type EntryModel } from './model';

/** An earlier "Ask the player to pick characters" step: its result name and its number in its list. */
export interface CharacterPick { name: string; step: number }
/** A "For each…" around the step that goes through a pick: the name of its current item. */
export interface CharacterLoop { item: string; name: string; step: number }

export interface CharacterScope { picks: CharacterPick[]; loops: CharacterLoop[] }

/** The picks and loops a step (by its pointer) can name. */
export function characterScope(model: EntryModel, stepPointer: string): CharacterScope {
  const scope: CharacterScope = { picks: [], loops: [] };
  const rulePointer = ruleOfStep(`${stepPointer}/`);
  if (!rulePointer) return scope;
  const keys = pointerKeys(stepPointer.slice(rulePointer.length));
  let container: unknown = model.get(rulePointer);
  for (let i = 0; i < keys.length; i += 2) {
    if (!isObject(container)) return scope;
    if (keys[i] === 'outcomes') {
      const outcomes = container.outcomes;
      container = Array.isArray(outcomes) ? outcomes[Number(keys[i + 1])] : undefined;
      continue;
    }
    const list = container[keys[i]];
    const index = Number(keys[i + 1]);
    if (!Array.isArray(list) || !Number.isInteger(index)) return scope;
    list.slice(0, index).forEach((step, j) => {
      if (isObject(step) && step.type === 'selectTargets' && typeof step.as === 'string') scope.picks.push({ name: step.as, step: j + 1 });
    });
    const step = list[index];
    // A "For each…" around the step (not the step itself) through a pick in scope.
    if (i + 2 < keys.length && isObject(step) && step.type === 'forEach' && typeof step.item === 'string') {
      const pattern = parseCharacterList(step.collection).pattern;
      const pick = pattern.kind === 'picked' ? scope.picks.find(item => item.name === pattern.name) : undefined;
      if (pick) scope.loops.push({ item: step.item, name: pick.name, step: index + 1 });
    }
    container = step;
  }
  return scope;
}
