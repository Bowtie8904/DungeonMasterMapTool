import { describe, expect, it } from 'vitest';
import { ABSENT, ActorRef, adapt, Definition, EntityRef, evaluate, evaluateValue, EvaluationError, Optional, parse,
  record, ResourceHandle, toJson, type ActorSnapshot, type EvalEnv, type RuntimeValue } from './evaluate';
import type { Value } from './schema';

const traits = { Agility: 2, Strength: 1, Finesse: 0, Instinct: 1, Presence: -1, Knowledge: 3 };
const hero: ActorSnapshot = {
  id: 'hero', name: 'Hero', level: 4, tier: 2,
  base: { proficiency: 2, spellcast: 3, traits },
  stats: { proficiency: 2, spellcast: 3, evasion: 11, armorScore: 4, majorThreshold: 9, severeThreshold: 17, traits },
  tracks: { hp: { marked: 2, max: 6 }, stress: { marked: 1, max: 6 }, armor: { marked: 0, max: 4 }, hope: { current: 3, max: 6 } },
  effects: [],
};

function env(roots: Record<string, RuntimeValue> = {}): EvalEnv {
  return {
    root: name => name === 'actor' ? new ActorRef('hero') : roots[name],
    actor: id => {
      if (id !== 'hero') throw new EvaluationError('reference', `Unknown actor ${id}`);
      return hero;
    },
    entity: ref => ({ id: ref.id, kind: 'minion', name: 'Imp', stats: { hp: 3 } }),
    queries: {
      hasFeature: name => name === 'Rally', hasSheetFeature: name => name === 'Rally', hasEffect: key => key === 'vulnerable', hasCard: id => id === 'book',
      inLoadout: () => false, equipped: (kind, id) => kind === 'weapons' ? id === 'sword' : kind === 'armor' && id === undefined,
      loadoutCount: domain => domain.toLowerCase() === 'arcana' ? 2 : 0, cardCount: () => 5,
      weaponDie: slot => slot === 'primary' ? 8 : 0,
    },
    track: track => new ResourceHandle('hero', { track }),
    resource: id => new ResourceHandle('hero', { source: 'src', resource: id }),
  };
}

const run = (text: string, roots?: Record<string, RuntimeValue>) => evaluate(parse(text), env(roots));
const failure = (text: string, roots?: Record<string, RuntimeValue>) => {
  try { run(text, roots); } catch (error) {
    if (error instanceof EvaluationError) return error;
    throw error;
  }
  throw new Error(`Expected ${text} to fail`);
};

describe('v2 expression evaluation', () => {
  it('evaluates formulas with documented precedence and actor fields', () => {
    expect(run('1 + 2 * 3')).toBe(7);
    expect(run('(1 + 2) * 3')).toBe(9);
    expect(run('7 % 4 - -1')).toBe(4);
    expect(run('actor.stats.traits.Knowledge + actor.tier * 2')).toBe(7);
    expect(run('actor.tracks.hp.available')).toBe(4);
    expect(run('1 < 2 && 3 >= 3 || false')).toBe(true);
    expect(run('actor.level > 3 ? "veteran" : "novice"')).toBe('veteran');
    expect(run('-0')).toBe(0);
    expect(Object.is(run('-0'), -0)).toBe(false);
  });

  it('implements the documented functions without coercion', () => {
    expect(run('min(4, 2, 9)')).toBe(2);
    expect(run('max(4, 2, 9)')).toBe(9);
    expect(run('floor(2.7) + ceil(2.1) + abs(-1)')).toBe(6);
    expect(run('clamp(12, 0, 10)')).toBe(10);
    expect(run('sum(xs) + count(xs)', { xs: [1, 2, 3] })).toBe(9);
    expect(run('minOf(xs, 99)', { xs: [] })).toBe(99);
    expect(run('maxOf(xs, 0)', { xs: [4, 8] })).toBe(8);
    expect(run('anyOf(bs) && !allOf(bs)', { bs: [true, false] })).toBe(true);
    expect(run('contains(xs, 2)', { xs: [1, 2] })).toBe(true);
    expect(run('hasFeature("Rally") && hasEffect("vulnerable") && hasCard("book") && equipped("weapons", "sword")')).toBe(true);
    expect(run('equipped("armor")')).toBe(true);
    expect(run('weaponDie("primary")')).toBe(8);
    expect(run('weaponDie("secondary")')).toBe(0);
    expect(run('loadoutCount("ARCANA") + cardCount("x")')).toBe(7);
    expect(run('entityStat(e, "hp")', { e: new EntityRef('src', 'minion-1') })).toBe(3);
    expect(run('track("hope")')).toEqual(new ResourceHandle('hero', { track: 'hope' }));
    expect(run('lower("Very Close") == "very close"')).toBe(true);
    expect(run('lower(name)', { name: 'MÊLÉE' })).toBe('mêlée');
    expect(run('lower("")')).toBe('');
    expect(failure('lower(1)').code).toBe('type');
  });

  it('returns explicit optionals for first/at and resolves them only through present/coalesce', () => {
    expect(run('first(xs)', { xs: [] })).toBe(ABSENT);
    expect(run('first(xs)', { xs: [5] })).toEqual(new Optional(true, 5));
    expect(run('present(at(xs, 3))', { xs: [1] })).toBe(false);
    expect(run('coalesce(at(xs, 0), 9)', { xs: [4] })).toBe(4);
    expect(run('coalesce(first(xs), 9)', { xs: [] })).toBe(9);
    expect(failure('first(xs) + 1', { xs: [1] }).code).toBe('type');
    expect(failure('at(xs, -1)', { xs: [1] }).code).toBe('range');
    expect(failure('at(xs, 0.5)', { xs: [1] }).code).toBe('range');
  });

  it('reports division by zero, nonfinite results and invalid ranges instead of defaulting', () => {
    expect(failure('1 / 0').code).toBe('number');
    expect(failure('5 % 0').code).toBe('number');
    expect(failure('1e308 * 10').code).toBe('number');
    expect(failure('clamp(1, 5, 2)').message).toContain('minimum 5 exceeds maximum 2');
  });

  it('rejects mixed-type arithmetic, comparisons and equality', () => {
    expect(failure('1 + "1"').code).toBe('type');
    expect(failure('"a" < "b"').code).toBe('type');
    expect(failure('1 == "1"').message).toContain('Cannot compare');
    expect(failure('!1').code).toBe('type');
    expect(run('true ? 1 : 2 && 1')).toBe(1);
    expect(failure('false ? 1 : 2 && 1').code).toBe('type');
    expect(failure('sum(xs)', { xs: [1, 'x'] }).message).toContain('Element 1');
    expect(failure('xs == xs', { xs: [1] }).message).toContain('scalar values or identity handles');
    expect(failure('equipped("shoes", "x")').code).toBe('value');
    expect(failure('equipped()').code).toBe('arity');
    expect(failure('weaponDie()').code).toBe('arity');
  });

  it('compares handles by identity', () => {
    expect(run('actor == a', { a: new ActorRef('hero') })).toBe(true);
    expect(run('track("hp") != track("stress")')).toBe(true);
    expect(failure('actor == e', { e: new EntityRef('s', 'x') }).code).toBe('type');
  });

  it('reports unknown references, fields and functions with their column', () => {
    const missing = failure('1 + nothing.here');
    expect(missing.code).toBe('reference');
    expect(missing.message).toContain('column 5');
    expect(failure('actor.nope').code).toBe('reference');
    expect(failure('actor.constructor').code).toMatch(/expression|reference/);
    expect(failure('entityStat(e, "mp")', { e: new EntityRef('src', 'minion-1') }).message).toContain('no stat "mp"');
    expect(failure('1 +').code).toBe('expression');
  });

  it('never executes JavaScript', () => {
    expect(failure('globalThis').code).toBe('reference');
    expect(failure('eval("1")').code).toMatch(/expression|function/);
    expect(failure('constructor').code).toMatch(/expression|reference/);
  });

  it('bounds collections', () => {
    expect(failure('count(xs)', { xs: Array.from({ length: 1001 }, () => 1) }).code).toBe('limit');
    expect(() => evaluateValue(Array.from({ length: 1001 }, () => 1), env())).toThrow(/at most 1000/);
  });

  it('evaluates step data as literals, expressions and records and checks declared types', () => {
    const value = evaluateValue({ a: 1, b: { expr: 'actor.level' }, c: ['x'] } as Value, env());
    expect(toJson(value)).toEqual({ a: 1, b: 4, c: ['x'] });
    expect(() => evaluateValue({ expr: 'actor', extra: 1 } as unknown as Value, env())).toThrow(/exactly/);
    expect(evaluateValue({ key: 'k' } as Value, env(), { definition: 'effect' })).toBeInstanceOf(Definition);
    expect(adapt(3, { optional: 'number' }, 'x')).toEqual(new Optional(true, 3));
    expect(() => adapt('3', 'number', 'arg')).toThrow('arg: expected a finite number, got string "3"');
    expect(() => adapt([1, 2], { array: 'number', maxItems: 1 }, 'xs')).toThrow(/at most 1 items/);
    expect(() => adapt(record({ a: 1 }), { object: { a: 'number', b: 'number' } }, 'o')).toThrow(/field "b"/);
    expect(() => adapt(record({ a: 1, z: 2 }), { object: { a: 'number' } }, 'o')).toThrow(/without field "z"/);
    expect(() => adapt('x', { enum: ['a'] }, 'e')).toThrow(/one of/);
  });
});
