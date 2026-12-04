import { describe, expect, it } from 'vitest';
import { ExpressionError, expressionType, isAssignable, parseExpression, ROLL_RESULT } from './expression';
import type { ValueType } from './schema';

const scope: Record<string, ValueType> = {
  actor: 'actor', event: { object: { roll: ROLL_RESULT } },
  resources: { object: { 'guide-dice': 'number' } },
  params: { object: { threshold: 'number', enabled: 'boolean' } },
  results: { object: { roll: 'roll', targets: { array: 'actor', maxItems: 2 }, choices: { array: 'string', maxItems: 3 } } },
  locals: { object: { target: 'actor' } },
};

describe('v2 expression grammar and type checking (without an evaluator)', () => {
  it.each([
    ['-actor.base.traits.Agility + actor.stats.traits.Agility * 2', 'number'],
    ['actor.level >= 5 ? 8 : 6', 'number'],
    ['ceil(actor.stats.traits.Instinct / 2)', 'number'],
    ['min(1, max(2, abs(-3))) + floor(4.5) % 2', 'number'],
    ['clamp(actor.tier, 1, 4)', 'number'],
    ['resources["guide-dice"] > 0 && !params.enabled', 'boolean'],
    ['event.roll.successKnown && (event.roll.critical || event.roll.success)', 'boolean'],
    ['lower(event.roll.weaponRange) == "melee" && event.roll.weapon && event.roll.ownWeapon', 'boolean'],
    ['event.roll.weaponName', 'string'],
    ['event.roll.damageSource == "Siphon Essence" || event.roll.spellCard == "x"', 'boolean'],
    ['event.roll.spellDomain', 'string'],
    ['event.roll.magic', 'boolean'],
    ['lower("Far")', 'string'],
    ['hasFeature("A differently named feature") || hasEffect("Ready")', 'boolean'],
    ['equipped("armor")', 'boolean'],
    ['weaponDie("secondary") > 0 && weaponDie("primary") == 8', 'boolean'],
    ['loadoutCount("Sage") + cardCount("sage")', 'number'],
    ['count(results.targets)', 'number'],
    ['contains(results.choices, "quiet")', 'boolean'],
    ['locals.target', 'actor'],
    ['results.roll.total', 'number'],
    ['track("hope")', 'resource'],
    ['resource("guide-dice")', 'resource'],
    ['"quoted \\"value\\""', 'string'],
    ['true == false', 'boolean'],
    ['1e2 - +2.5', 'number'],
  ])('types %s as %s', (text, expected) => {
    expect(expressionType(parseExpression(text), scope)).toBe(expected);
  });

  it('makes multiplication bind tighter than addition and boolean operators bind after comparisons', () => {
    expect(parseExpression('1 + 2 * 3 >= 4 && true')).toMatchObject({
      kind: 'binary', operator: '&&',
      left: { kind: 'binary', operator: '>=', left: {
        kind: 'binary', operator: '+', right: { kind: 'binary', operator: '*' },
      } },
    });
    expect(parseExpression('true ? 1 : false ? 2 : 3')).toMatchObject({
      kind: 'conditional', no: { kind: 'conditional' },
    });
    expect(parseExpression('10 - 3 - 2')).toMatchObject({
      kind: 'binary', operator: '-', left: { kind: 'binary', operator: '-' },
    });
  });

  it.each([
    '', '1 +', '(1', '1 2', '01', '1e999', '@level', 'true === true',
    'a = 1', 'actor.level++', 'actor.level; 1', '() => 1', 'new Function("return 1")()',
    'eval("1")', 'Math.max(1, 2)', 'globalThis.process', 'actor.constructor',
    'actor["__proto__"]', 'actor[params.threshold]', 'results.targets[0]',
    '"unterminated', '"\\x20"', '1 /* comment */ + 2',
    'actor.stats.traits.Unknown', 'actor.tracks.hp.current', 'results.missing',
    'true + 1', '1 && true', '!1', '1 == "1"', 'true ? 1 : "text"',
    'floor()', 'clamp(1, 2)', 'min(1)', 'count(actor)', 'contains(results.choices, 1)',
    'hasFeature(1)', 'resource("missing")', 'resource(params.threshold)', 'track("coins")',
    'equipped("armor", 1)', 'weaponDie("third")', 'weaponDie()', 'weaponDie(1)', 'weaponDie("primary", "x")', 'lower(1)', 'lower("a", "b")', 'lower(event.roll.weapon)', 'event.roll.ownWeapon + 1',
    'event.roll.weaponName == 1', 'event.roll.unknownField',
    '1 / 0', '1 % 0',
  ])('rejects unsafe, malformed or ill-typed expressions: %s', text => {
    expect(() => expressionType(parseExpression(text), scope)).toThrow(ExpressionError);
  });

  it('reports exact expression columns and bounds both nesting and token count', () => {
    expect(() => parseExpression('1 + $bad')).toThrow('column 5');
    expect(() => parseExpression('('.repeat(65) + '1' + ')'.repeat(65))).toThrow('nesting exceeds 64');
    expect(() => parseExpression('!'.repeat(65) + 'true')).toThrow('nesting exceeds 64');
    expect(() => parseExpression('1+'.repeat(600) + '1')).toThrow('exceeds 1024 tokens');
    expect(() => parseExpression(' '.repeat(4097))).toThrow('exceeds 4096 characters');
  });

  it('checks structured parameter types and collection bounds without coercion', () => {
    expect(isAssignable({ array: 'actor', maxItems: 2 }, { array: 'actor', maxItems: 3 })).toBe(true);
    expect(isAssignable({ array: 'actor', maxItems: 3 }, { array: 'actor', maxItems: 2 })).toBe(false);
    expect(isAssignable({ array: 'number', maxItems: 0 }, { array: 'string', maxItems: 2 })).toBe(true);
    expect(isAssignable({ object: { count: 'number' } }, { object: { count: 'string' } })).toBe(false);
    expect(isAssignable({ object: { count: 'number', extra: 'number' } }, { object: { count: 'number' } })).toBe(false);
  });
});
