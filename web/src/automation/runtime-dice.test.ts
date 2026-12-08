// The runtime's dice requests: every step asks its roller once for all the dice it needs (the game throws them together),
// the roller may answer asynchronously, and `replayDice` hands a re-run the faces of the first run.
import { describe, expect, it, vi } from 'vitest';
import type { ActorSnapshot } from './evaluate';
import { dieByDie, replayDice, runRule, type RolledDice, type RuntimeContext, type RuntimeResult, type RuntimeSource } from './runtime';
import type { Automation, Rule, Step } from './schema';
import { withTexts } from '../test-support/automation-texts';

const traits = { Agility: 0, Strength: 0, Finesse: 0, Instinct: 0, Presence: 0, Knowledge: 0 };
const hero: ActorSnapshot = { id: 'hero', name: 'Hero', level: 1, tier: 1, base: { proficiency: 2, spellcast: 0, traits },
  stats: { proficiency: 2, spellcast: 0, evasion: 10, armorScore: 0, majorThreshold: 5, severeThreshold: 10, traits },
  tracks: { hp: { marked: 0, max: 6 }, stress: { marked: 0, max: 6 }, armor: { marked: 0, max: 3 }, hope: { current: 2, max: 6 } },
  effects: [] };

/** A context whose roller records each request and answers it later (as thrown dice do) with `face(sides)` per die. */
function throwing(face: (sides: number) => number = sides => sides) {
  const requests: number[][] = [];
  const rollDice = vi.fn(async (sides: number[]) => {
    requests.push([...sides]);
    await new Promise(resolve => setTimeout(resolve, 1));
    return sides.map(face);
  });
  const ctx: RuntimeContext = { actor: 'hero', character: { class: 'Bard', subclass: '', ancestries: [], community: '' },
    queries: { hasFeature: () => false, hasSheetFeature: () => false, hasCard: () => false, inLoadout: () => false, equipped: () => false,
      loadoutCount: () => 0, cardCount: () => 0, weaponDie: () => 0 },
    state: { actors: { hero: structuredClone(hero) }, fear: { value: 0, max: 12 }, sources: {}, quantities: {} }, rollDice };
  return { ctx, requests };
}

function source(rule: Rule): RuntimeSource {
  const automation = withTexts({ rules: [rule] } as Automation, 'Source');
  return { key: 'src-1', kind: 'feature', id: 'src', name: 'Source', category: 'classes', automation };
}

const action = (steps: Step[]): Rule => ({ id: 'act', label: 'Act', trigger: { type: 'action' }, steps });
const expr = (text: string) => ({ expr: text });

function completed(result: RuntimeResult) {
  if (result.status !== 'completed') throw new Error(`Expected a completed run, got ${JSON.stringify(result)}`);
  return result;
}

describe('dice requests of steps', () => {
  it('asks once per step for all of its dice and waits for the answer', async () => {
    const { ctx, requests } = throwing();
    const result = completed(await runRule(ctx, source(action([
      { type: 'roll', dice: { count: 3, sides: 6 }, as: 'r' },
      { type: 'damageRoll', dice: { count: 1, sides: 8 }, proficiency: true, as: 'd' },
      { type: 'chatRoll', label: 'Omen', dice: { count: 2, sides: 4 }, as: 'c' },
      { type: 'table', dice: { count: 1, sides: 10 }, outcomes: [{ min: 1, max: 10, text: 'Any.' }], as: 't' },
      { type: 'let', value: expr('results.r.total'), as: 'total' },
    ])), 'act'));
    expect(requests).toEqual([[6, 6, 6], [8, 8], [4, 4], [10]]);
    expect(result.results).toMatchObject({ total: 18, c: 8, t: 10 });
  });

  it('rerolls the selected dice of a local roll in one request', async () => {
    const { ctx, requests } = throwing(sides => sides === 6 ? 1 : sides);
    const result = completed(await runRule(ctx, source(action([
      { type: 'roll', dice: { count: 3, sides: 6 }, as: 'r' },
      { type: 'editDice', roll: expr('results.r'), operation: 'reroll', where: expr('die.face == 1'), as: 'e' },
    ])), 'act'));
    expect(requests).toEqual([[6, 6, 6], [6, 6, 6]]);
    expect((result.results.e as { roll: { dice: { face: number }[] } }).roll.dice.map(die => die.face)).toEqual([1, 1, 1]);
  });

  it('rerolls a rest die in one request', async () => {
    const { ctx, requests } = throwing(() => 3);
    const rule: Rule = { id: 'reroll', label: 'Reroll', trigger: { type: 'event', event: 'rest.reported' }, steps: [{ type: 'rerollRestDie', keep: 'higher' }] };
    const result = completed(await runRule(ctx, source(rule), 'reroll',
      { rest: { kind: 'short', die: { index: 1, expression: '2d4+1', value: 4 } } }));
    expect(requests).toEqual([[4, 4]]);
    expect(result.operations).toContainEqual(expect.objectContaining({ type: 'rerollRestDie', previous: 4, rolled: 7, kept: 7 }));
  });

  it('makes no request for a step without dice, and fails on answers that do not fit', async () => {
    const { ctx, requests } = throwing();
    completed(await runRule(ctx, source(action([{ type: 'roll', dice: { count: 0, sides: 6 }, as: 'r' }])), 'act'));
    expect(requests).toEqual([]);
    const short = await runRule({ ...ctx, rollDice: async () => [3] }, source(action([{ type: 'roll', dice: { count: 2, sides: 6 }, as: 'r' }])), 'act');
    expect(short).toMatchObject({ status: 'failed', diagnostics: [{ code: 'dice', message: 'The die roller returned 1 faces for 2 dice' }] });
    const high = await runRule({ ...ctx, rollDice: dieByDie(() => 7) }, source(action([{ type: 'roll', dice: { count: 1, sides: 6 }, as: 'r' }])), 'act');
    expect(high).toMatchObject({ status: 'failed', diagnostics: [{ code: 'dice', message: 'The die roller returned 7 for a d6' }] });
  });
});

describe('replayDice', () => {
  it('hands a re-run the recorded faces and rolls only what is new', async () => {
    const record: RolledDice[] = [];
    let next = 0;
    const roll = vi.fn((sides: number[]) => sides.map(() => ++next));
    const first = replayDice(record, roll);
    expect([await first([6, 6]), await first([8])]).toEqual([[1, 2], [3]]);
    const again = replayDice(record, roll);
    expect([await again([6, 6]), await again([8])]).toEqual([[1, 2], [3]]);
    expect(roll).toHaveBeenCalledTimes(2);
    // A re-run that asks for other dice from some request on rolls again from there.
    const changed = replayDice(record, roll);
    expect([await changed([6, 6]), await changed([10])]).toEqual([[1, 2], [4]]);
    expect(record).toEqual([{ sides: [6, 6], faces: [1, 2] }, { sides: [10], faces: [4] }]);
  });
});
