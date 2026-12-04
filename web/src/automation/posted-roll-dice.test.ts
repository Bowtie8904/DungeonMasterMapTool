// After-roll rules that pick and edit dice of a posted roll, run on live catalog entries: Fearsome Attack rerolls chosen damage
// dice, Manipulate Magic doubles one, and the Foraged Luck Charm rerolls one die of any pool. Hand-written rules cover the edits the
// runtime refuses.
import { describe, expect, it } from 'vitest';
import { liveCatalog } from '../test-support/catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, type CharacterSheet } from '../daggerheart/data';
import { postedRoll } from '../daggerheart/sheet/posted-roll';
import type { RollMessage } from '../protocol';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { CANCELLED, runRule, type DiceRequest, type Interactions } from './runtime';
import type { Automation, Rule } from './schema';
import { withTexts } from '../test-support/automation-texts';

type Feature = { name: string; text: string; automation?: Automation };
type Entry = { id: string; name: string; text: string; automation?: Automation; features?: Feature[] };
const entry = (category: string, id: string): Entry => liveCatalog<{ entries: Entry[] }>(category).entries.find(item => item.id === id)!;
const feature = (id: string, name: string): Feature => entry('classes', id).features!.find(item => item.name === name)!;

function hero(features: Feature[], setup: (c: CharacterSheet) => void = () => {}): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  c.features = features.map(item => ({ source: 'Class', ...structuredClone(item) })) as CharacterSheet['features'];
  setup(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

let nextId = 1;
function damageRoll(faces: number[], sides = 8): RollMessage {
  const id = 6100 + nextId++;
  const total = faces.reduce((sum, face) => sum + face, 0) + 3;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', label: 'Longsword damage', expression: `${faces.length}d${sides}+3`, rolls: faces, total,
    source: 'damage,magicdamage', actorId: 'hero',
    breakdown: [{ label: 'Longsword', expression: `${faces.length}d${sides}+3`, rolls: faces, total }] } as RollMessage;
}

function actionRoll(hope: number, fear: number, extra: number): RollMessage {
  const id = 6100 + nextId++;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Agility', expression: '1d12+1d12+1d6', rolls: [hope, fear, extra],
    total: hope + fear + extra, source: 'action,trait:Agility', actorId: 'hero',
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [hope], total: hope }, { label: 'Fear die', expression: '1d12', rolls: [fear], total: fear },
      { label: 'Bonus die', expression: '1d6', rolls: [extra], total: extra }] } as RollMessage;
}

/** Runs an after-roll rule of the named source on the posted roll, answering the dice selection with `select`. */
async function run(c: CharacterSheet, name: string, ruleId: string, m: RollMessage, select: (request: DiceRequest) => unknown = () => CANCELLED,
  answers: Partial<Interactions> = {}) {
  const sources = sheetSources(c).sources;
  const source = sources.find(item => item.name === name)!;
  const asked: DiceRequest[] = [];
  const interactions: Interactions = { selectDice: request => { asked.push(request); return select(request) as never; }, ...answers };
  const result = await runRule({ ...sheetContext(c, { sources }), interactions }, source, ruleId, { roll: postedRoll(c, m)!.roll });
  return { result, asked };
}

const operations = (result: Awaited<ReturnType<typeof run>>['result']) => result.status === 'completed' ? result.operations : [];
const diagnostic = (result: Awaited<ReturnType<typeof run>>['result']) => result.status === 'failed' ? result.diagnostics[0] : undefined;

describe('Fearsome Attack: reroll chosen damage dice', () => {
  // The Favor pool is declared by the Warlock's Favor feature and held in the sheet's resources.
  const warlock = () => hero([feature('warlock', 'Favor'), feature('warlock-pact-of-the-wrathful-mastery', 'Fearsome Attack')],
    c => { c.resources = { favor: 2 }; });

  it('offers every damage die and rerolls the chosen ones for a Favor', async () => {
    const c = warlock();
    const { result, asked } = await run(c, 'Fearsome Attack', 'trigger-reroll', damageRoll([2, 7, 1]), () => [2, 0]);
    expect(asked).toHaveLength(1);
    expect(asked[0].dice.map(die => [die.index, die.face, die.sides])).toEqual([[0, 2, 8], [1, 7, 8], [2, 1, 8]]);
    expect([asked[0].min, asked[0].max]).toEqual([1, 3]);
    const ops = operations(result);
    expect(ops.map(op => op.type)).toEqual(['spend', 'editDice']);
    expect(ops[1]).toMatchObject({ operation: 'reroll', dice: [0, 2] });
  });

  it('refuses a selection that is not a list of offered, distinct dice in range', async () => {
    const c = warlock();
    for (const [answer, message] of [
      ['two', 'The selection must be a list of die indexes'],
      [[0, 0], 'The selection contains duplicates'],
      [[5], 'Die 5 cannot be selected'],
      [[], 'Select 1 to 2, got 0'],
    ] as const) {
      const { result } = await run(c, 'Fearsome Attack', 'trigger-reroll', damageRoll([2, 7]), () => answer);
      expect(diagnostic(result)).toMatchObject({ code: 'interaction', message });
    }
  });

  it('is cancelled when the player closes the selection', async () => {
    const { result } = await run(warlock(), 'Fearsome Attack', 'trigger-reroll', damageRoll([2, 7]));
    expect(result.status).toBe('cancelled');
  });
});

describe('Manipulate Magic: double one damage die', () => {
  const sorcerer = () => hero([feature('sorcerer-primal-origin-foundation', 'Manipulate Magic')]);

  it('doubles exactly the chosen die', async () => {
    const { result } = await run(sorcerer(), 'Manipulate Magic', 'trigger-damage', damageRoll([3, 5]), () => [1]);
    expect(operations(result).find(op => op.type === 'editDice')).toMatchObject({ operation: 'double', dice: [1] });
  });
});

describe('Foraged Luck Charm: reroll one die of any pool', () => {
  const charmed = () => {
    const automation = entry('consumables', 'foraged-charm').automation!;
    const step = automation.rules[0].steps.find(item => item.type === 'applyEffect') as Extract<Rule['steps'][number], { type: 'applyEffect' }>;
    return hero([], c => {
      c.effects = [{ ...structuredClone(step.effect), id: 'charm-1', until: 'manual', source: 'Foraged Luck Charm' }] as never;
    });
  };

  it('rerolls the Hope die through the Duality dice, and any other die as an edit of any pool', async () => {
    const hope = await run(charmed(), 'Foraged Luck Charm', 'trigger-reroll', actionRoll(3, 9, 2), () => [0]);
    expect(operations(hope.result).map(op => [op.type, op.operation ?? op.die])).toEqual([['dualityDice', 'reroll'], ['removeEffect', undefined]]);
    const extra = await run(charmed(), 'Foraged Luck Charm', 'trigger-reroll', actionRoll(3, 9, 2), () => [2]);
    expect(operations(extra.result).find(op => op.type === 'editDice')).toMatchObject({ operation: 'reroll', dice: [2], anyPool: true });
  });
});

describe('edits the runtime refuses', () => {
  const after = (steps: Rule['steps']): Feature => ({ name: 'Tinker', text: '', automation: withTexts({ rules: [{ id: 'edit', label: 'Tinker',
    trigger: { type: 'roll', phase: 'after', on: 'any', activation: 'optional', audience: 'self', scope: 'any' }, steps }] }, 'Tinker', 'Class') as Automation });

  it('leaves the Duality dice to dualityDice', async () => {
    const c = hero([after([{ type: 'editDice', roll: { expr: 'event.roll' }, operation: 'reroll', where: { expr: 'die.pool == "hope"' } }])]);
    const { result } = await run(c, 'Tinker', 'edit', actionRoll(3, 9, 2));
    expect(diagnostic(result)).toMatchObject({ code: 'dice', message: 'Die 0 is the Hope die; edit Duality dice with dualityDice' });
  });

  it('doubles only one die of a posted roll', async () => {
    const c = hero([after([{ type: 'editDice', roll: { expr: 'event.roll' }, operation: 'double', where: { expr: 'true' } }])]);
    const { result } = await run(c, 'Tinker', 'edit', damageRoll([3, 5]));
    expect(diagnostic(result)).toMatchObject({ code: 'dice', message: 'Doubling edits exactly one die of the posted roll; this edit selects 2' });
  });

  it('sets a die to a value within its sides', async () => {
    const c = hero([after([{ type: 'editDice', roll: { expr: 'event.roll' }, operation: 'set', value: 8, where: { expr: 'die.index == 0' } }])]);
    const { result } = await run(c, 'Tinker', 'edit', damageRoll([3, 5]));
    expect(operations(result)).toEqual([expect.objectContaining({ type: 'editDice', operation: 'set', dice: [0], values: [8] })]);
  });

  it('adds a whole Duality bonus from 1 to 100 after the roll', async () => {
    for (const [value, ok] of [[2, true], [0, false], [1.5, false]] as const) {
      const c = hero([after([{ type: 'dualityDice', operation: 'bonus', die: 'hope', value }])]);
      const { result } = await run(c, 'Tinker', 'edit', actionRoll(3, 9, 2));
      if (ok) expect(operations(result)).toEqual([expect.objectContaining({ type: 'dualityDice', operation: 'bonus', value })]);
      else expect(diagnostic(result)).toMatchObject({ code: 'range' });
    }
  });

  it('selects no dice when none match, and fails when fewer than required match', async () => {
    const none = hero([after([{ type: 'selectDice', roll: { expr: 'event.roll' }, prompt: 'Pick', where: { expr: 'die.face > 6' }, min: 0, max: 2, as: 'dice' }])]);
    const empty = await run(none, 'Tinker', 'edit', damageRoll([3, 5]));
    expect(empty.asked).toEqual([]);
    expect(empty.result.status === 'completed' && empty.result.results.dice).toEqual([]);
    const required = hero([after([{ type: 'selectDice', roll: { expr: 'event.roll' }, prompt: 'Pick', where: { expr: 'die.face > 6' }, min: 1, max: 2, as: 'dice' }])]);
    const failed = await run(required, 'Tinker', 'edit', damageRoll([3, 5]));
    expect(diagnostic(failed.result)).toMatchObject({ code: 'nodice' });
  });
});
