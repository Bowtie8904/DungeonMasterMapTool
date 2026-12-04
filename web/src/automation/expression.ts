import { TRACKS, type Category, type CatalogIds, type ValueType } from './schema';

export type ExpressionNode =
  | { kind: 'literal'; value: string | number | boolean; offset: number }
  | { kind: 'reference'; path: string[]; offset: number }
  | { kind: 'call'; name: string; args: ExpressionNode[]; offset: number }
  | { kind: 'unary'; operator: string; operand: ExpressionNode; offset: number }
  | { kind: 'binary'; operator: string; left: ExpressionNode; right: ExpressionNode; offset: number }
  | { kind: 'conditional'; condition: ExpressionNode; yes: ExpressionNode; no: ExpressionNode; offset: number };

export class ExpressionError extends Error {
  constructor(message: string, readonly offset: number) {
    super(`${message} (column ${offset + 1})`);
    this.name = 'ExpressionError';
  }
}

interface Token { kind: 'number' | 'string' | 'name' | 'symbol' | 'end'; text: string; offset: number }
const PRECEDENCE: Readonly<Record<string, number>> = {
  '||': 1, '&&': 2, '==': 3, '!=': 3, '<': 4, '<=': 4, '>': 4, '>=': 4,
  '+': 5, '-': 5, '*': 6, '/': 6, '%': 6,
};
const RESERVED = new Set(['__proto__', 'prototype', 'constructor']);

function tokenize(text: string): Token[] {
  if (text.length > 4096) throw new ExpressionError('Expression exceeds 4096 characters', 4096);
  const tokens: Token[] = [];
  let offset = 0;
  while (offset < text.length) {
    if (/\s/.test(text[offset])) { offset++; continue; }
    const rest = text.slice(offset);
    let kind: Token['kind'];
    let value: string;
    if (rest[0] === '"') {
      const match = /^"(?:[^"\\\u0000-\u001f]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*"/.exec(rest);
      if (!match) throw new ExpressionError('Expected a JSON-quoted string', offset);
      kind = 'string'; value = match[0];
    } else {
      const number = /^(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?/.exec(rest);
      const name = /^[A-Za-z_][A-Za-z0-9_]*/.exec(rest);
      const symbol = /^(?:&&|\|\||==|!=|<=|>=|[+\-*/%<>!?:().,\[\]])/.exec(rest);
      if (number) { kind = 'number'; value = number[0]; }
      else if (name) { kind = 'name'; value = name[0]; }
      else if (symbol) { kind = 'symbol'; value = symbol[0]; }
      else throw new ExpressionError(`Unexpected character ${JSON.stringify(rest[0])}`, offset);
    }
    tokens.push({ kind, text: value, offset });
    if (tokens.length > 1024) throw new ExpressionError('Expression exceeds 1024 tokens', offset);
    offset += value.length;
  }
  tokens.push({ kind: 'end', text: '', offset });
  return tokens;
}

/** Parses data, never JavaScript. Evaluation belongs to the workflow-runtime task. */
export function parseExpression(text: string): ExpressionNode {
  const tokens = tokenize(text);
  let index = 0;
  let depth = 0;
  const peek = () => tokens[index];
  const take = () => tokens[index++];
  const accept = (text: string) => {
    if (peek().text !== text) return false;
    take(); return true;
  };
  const expect = (text: string) => {
    if (!accept(text)) throw new ExpressionError(`Expected "${text}"`, peek().offset);
  };
  function primary(): ExpressionNode {
    const token = take();
    if (token.kind === 'number') {
      const value = Number(token.text);
      if (!Number.isFinite(value)) throw new ExpressionError('Number must be finite', token.offset);
      return { kind: 'literal', value, offset: token.offset };
    }
    if (token.kind === 'string') return { kind: 'literal', value: JSON.parse(token.text) as string, offset: token.offset };
    if (token.text === 'true' || token.text === 'false')
      return { kind: 'literal', value: token.text === 'true', offset: token.offset };
    if (token.text === '(') {
      const node = expression();
      expect(')');
      return node;
    }
    if (token.kind !== 'name') throw new ExpressionError('Expected a value or reference', token.offset);
    if (RESERVED.has(token.text)) throw new ExpressionError('Reserved reference name', token.offset);
    if (accept('(')) {
      const args: ExpressionNode[] = [];
      if (!accept(')')) {
        do { args.push(expression()); } while (accept(','));
        expect(')');
      }
      return { kind: 'call', name: token.text, args, offset: token.offset };
    }
    const path = [token.text];
    while (peek().text === '.' || peek().text === '[') {
      const bracket = take().text === '[';
      const part = take();
      if (part.kind !== (bracket ? 'string' : 'name'))
        throw new ExpressionError(bracket ? 'Map keys must be literal JSON strings' : 'Expected a field name', part.offset);
      const key: string = bracket ? JSON.parse(part.text) as string : part.text;
      if (RESERVED.has(key)) throw new ExpressionError('Reserved reference name', part.offset);
      path.push(key);
      if (bracket) expect(']');
    }
    return { kind: 'reference', path, offset: token.offset };
  }
  function expression(minimum = 0): ExpressionNode {
    if (++depth > 64) throw new ExpressionError('Expression nesting exceeds 64', peek().offset);
    let left: ExpressionNode;
    if (['!', '-', '+'].includes(peek().text)) {
      const token = take();
      left = { kind: 'unary', operator: token.text, operand: expression(7), offset: token.offset };
    } else left = primary();
    while (Object.hasOwn(PRECEDENCE, peek().text) && PRECEDENCE[peek().text] >= minimum) {
      const token = take();
      left = { kind: 'binary', operator: token.text, left,
        right: expression(PRECEDENCE[token.text] + 1), offset: token.offset };
    }
    if (minimum === 0 && accept('?')) {
      const yes = expression();
      expect(':');
      left = { kind: 'conditional', condition: left, yes, no: expression(), offset: left.offset };
    }
    depth--;
    return left;
  }
  const result = expression();
  if (peek().kind !== 'end') throw new ExpressionError(`Unexpected token "${peek().text}"`, peek().offset);
  return result;
}

const traits: ValueType = { object: {
  Agility: 'number', Strength: 'number', Finesse: 'number', Instinct: 'number', Presence: 'number', Knowledge: 'number',
} };
const markedTrack: ValueType = { object: { marked: 'number', max: 'number', available: 'number' } };
export const ROLL_CONTEXT: ValueType = { object: {
  kind: 'string', tags: { array: 'string', maxItems: 1000 }, weapon: 'boolean', magic: 'boolean',
  weaponName: 'string', weaponRange: 'string', ownWeapon: 'boolean', damageSource: 'string',
  spellCard: 'string', spellDomain: 'string', attackOutcome: 'string',
} };
export const ROLL_DIE: ValueType = { object: {
  face: 'number', sides: 'number', kept: 'boolean', source: 'string', pool: 'string', option: 'string',
  resource: 'string', index: 'number',
} };
export const ROLL_RESULT: ValueType = { object: {
  ...ROLL_CONTEXT.object, total: 'number', hasDuality: 'boolean', hope: 'number', fear: 'number',
  critical: 'boolean', outcome: 'string', successKnown: 'boolean', success: 'boolean', difficulty: 'number',
  dice: { array: ROLL_DIE, maxItems: 1000 }, faces: { array: 'number', maxItems: 1000 },
} };
const SHAPES: Readonly<Record<string, ValueType>> = {
  actor: { object: {
    id: 'string', name: 'string', level: 'number', tier: 'number', hasSpellcast: 'boolean',
    base: { object: { proficiency: 'number', spellcast: 'number', traits } },
    stats: { object: { proficiency: 'number', spellcast: 'number', evasion: 'number', armorScore: 'number',
      majorThreshold: 'number', severeThreshold: 'number', traits } },
    tracks: { object: { hp: markedTrack, stress: markedTrack, armor: markedTrack,
      hope: { object: { current: 'number', max: 'number' } }, scars: markedTrack, permanentHp: markedTrack,
      gold: { object: { current: 'number' } }, companionStress: markedTrack } },
    // Task K7: the keys of the effects the actor holds (a v1 effect's name), so a rule can test another character's effects.
    effectKeys: { array: 'string', maxItems: 1000 },
  } },
  roll: ROLL_RESULT,
  entity: { object: { id: 'string', kind: 'string', name: 'string' } },
  effect: { object: { id: 'string', key: 'string' } },
  resource: { object: { id: 'string' } },
};

export function isAssignable(actual: ValueType, expected: ValueType): boolean {
  if (typeof expected === 'object' && 'optional' in expected)
    return isAssignable(typeof actual === 'object' && 'optional' in actual ? actual.optional : actual, expected.optional);
  if (typeof actual === 'object' && 'optional' in actual) return false;
  if (typeof expected === 'object' && 'definition' in expected)
    return typeof actual === 'object' && 'definition' in actual && actual.definition === expected.definition;
  if (typeof expected === 'object' && 'enum' in expected)
    return typeof actual === 'object' && 'enum' in actual && actual.enum.every(value => expected.enum.includes(value));
  if (typeof expected === 'object' && 'catalog' in expected)
    return typeof actual === 'object' && 'catalog' in actual && actual.catalog === expected.catalog;
  actual = scalarOf(actual);
  if (typeof actual === 'string' || typeof expected === 'string') return actual === expected;
  if ('array' in actual && 'array' in expected)
    return actual.maxItems <= expected.maxItems && (actual.maxItems === 0 || isAssignable(actual.array, expected.array));
  if ('object' in actual && 'object' in expected) {
    const keys = Object.keys(actual.object);
    return keys.length === Object.keys(expected.object).length
      && keys.every(key => Object.hasOwn(expected.object, key) && isAssignable(actual.object[key], expected.object[key]));
  }
  return false;
}

/** Enumerations and catalog references behave as strings wherever a plain string is expected. */
export function scalarOf(type: ValueType): ValueType {
  return typeof type === 'object' && ('enum' in type || 'catalog' in type) ? 'string' : type;
}

function joinTypes(a: ValueType, b: ValueType): ValueType | undefined {
  if (isAssignable(a, b)) return b;
  if (isAssignable(b, a)) return a;
  return undefined;
}

export function typeName(type: ValueType): string {
  if (typeof type === 'string') return type;
  if ('array' in type) return `array<${typeName(type.array)}> (at most ${type.maxItems})`;
  if ('enum' in type) return `one of ${JSON.stringify(type.enum)}`;
  if ('optional' in type) return `optional ${typeName(type.optional)}`;
  if ('definition' in type) return `${type.definition} definition`;
  if ('catalog' in type) return `${type.catalog} catalog ID`;
  return 'object';
}

/** Task I6: bounds of the ancestry catalog collections (`ancestries()`, `ancestryFeatures(name)`). */
export const MAX_ANCESTRIES = 1000;
export const MAX_ANCESTRY_FEATURES = 64;

export interface ExpressionEnv {
  /** Stat names declared by createEntity steps of the source; omitted for templates, which cannot know them. */
  stats?: ReadonlySet<string>;
  catalogs?: CatalogIds;
}

const EQUIPMENT: Readonly<Record<string, Category>> = { weapons: 'weapons', armor: 'armor', items: 'items' };

export function expressionType(node: ExpressionNode, scope: Readonly<Record<string, ValueType>>, env: ExpressionEnv = {}): ValueType {
  const error = (reason: string): never => { throw new ExpressionError(reason, node.offset); };
  const typeOf = (child: ExpressionNode) => expressionType(child, scope, env);
  const check = (child: ExpressionNode, expected: ValueType) => {
    const actual = typeOf(child);
    if (!isAssignable(actual, expected))
      throw new ExpressionError(`Expected ${typeName(expected)}, got ${typeName(actual)}`, child.offset);
  };
  switch (node.kind) {
    case 'literal': return typeof node.value as 'string' | 'number' | 'boolean';
    case 'reference': {
      let type: ValueType = { object: { ...scope } };
      for (const key of node.path) {
        if (typeof type === 'string' && Object.hasOwn(SHAPES, type)) type = SHAPES[type];
        if (typeof type === 'string' || !('object' in type) || !Object.hasOwn(type.object, key))
          return error(`Unknown or unavailable reference "${node.path.join('.')}"`);
        type = type.object[key];
      }
      return type;
    }
    case 'unary':
      check(node.operand, node.operator === '!' ? 'boolean' : 'number');
      return node.operator === '!' ? 'boolean' : 'number';
    case 'binary': {
      if (['&&', '||'].includes(node.operator)) {
        check(node.left, 'boolean'); check(node.right, 'boolean'); return 'boolean';
      }
      if (['==', '!='].includes(node.operator)) {
        const left = scalarOf(typeOf(node.left));
        if (typeof left !== 'string') return error('Equality requires scalar values or identity handles');
        check(node.right, left);
        return 'boolean';
      }
      check(node.left, 'number'); check(node.right, 'number');
      if (['/', '%'].includes(node.operator) && node.right.kind === 'literal' && node.right.value === 0)
        return error('Division by zero');
      return ['<', '<=', '>', '>='].includes(node.operator) ? 'boolean' : 'number';
    }
    case 'conditional': {
      check(node.condition, 'boolean');
      return joinTypes(typeOf(node.yes), typeOf(node.no))
        ?? error('Conditional branches must have the same type');
    }
    case 'call': {
      const arity = (minimum: number, maximum = minimum) => {
        if (node.args.length < minimum || node.args.length > maximum)
          error(`${node.name} expects ${minimum === maximum ? minimum : `${minimum}-${maximum}`} arguments`);
      };
      const literal = (index: number): string => {
        const arg = node.args[index];
        if (arg.kind !== 'literal' || typeof arg.value !== 'string') return error(`${node.name} requires a literal key`);
        return arg.value;
      };
      const array = (index: number): { array: ValueType; maxItems: number } => {
        const type = typeOf(node.args[index]);
        if (typeof type === 'string' || !('array' in type)) return error(`${node.name} requires a bounded array`);
        return type;
      };
      const known = (category: Category, index: number) => {
        const arg = node.args[index];
        const ids = env.catalogs?.[category];
        if (ids && arg.kind === 'literal' && typeof arg.value === 'string' && !ids.includes(arg.value))
          error(`Unknown ${category} ID "${arg.value}"`);
      };
      if (['min', 'max', 'floor', 'ceil', 'abs', 'clamp'].includes(node.name)) {
        if (node.name === 'min' || node.name === 'max') arity(2, 16);
        else arity(node.name === 'clamp' ? 3 : 1);
        node.args.forEach(arg => check(arg, 'number'));
        return 'number';
      }
      if (node.name === 'lower') {
        arity(1); check(node.args[0], 'string');
        return 'string';
      }
      if (node.name === 'ancestries') {
        // Task I6: the names of the served ancestry catalog's entries, in catalog order.
        arity(0);
        return { array: 'string', maxItems: MAX_ANCESTRIES };
      }
      if (node.name === 'ancestryFeatures') {
        // Task I6: the features of an ancestry a character may keep (a mixed "A / B": A's first and B's second), by name.
        arity(1); check(node.args[0], 'string');
        return { array: 'string', maxItems: MAX_ANCESTRY_FEATURES };
      }
      if (node.name === 'optionTag') {
        // The `option:` roll tag of one of the source's own before-roll options, by its option ID (task G2e).
        arity(1);
        if (!/^[A-Za-z0-9_-]{1,128}$/.test(literal(0))) return error('optionTag requires a literal option ID');
        return 'string';
      }
      if (node.name === 'weaponDie') {
        arity(1);
        const slot = literal(0);
        if (!['primary', 'secondary'].includes(slot)) return error(`weaponDie requires "primary" or "secondary", not "${slot}"`);
        return 'number';
      }
      if (node.name === 'weaponName' || node.name === 'weaponRange') {
        // Task I7: the name or range text of the active weapon in the slot, absent while the slot is empty.
        arity(1);
        const slot = literal(0);
        if (!['primary', 'secondary'].includes(slot)) return error(`${node.name} requires "primary" or "secondary", not "${slot}"`);
        return { optional: 'string' };
      }
      if (node.name === 'hasEffectTag') {
        // Task I7: whether the actor holds an effect carrying the tag (Effect.tags).
        arity(1); check(node.args[0], 'string');
        return 'boolean';
      }
      if (node.name === 'effectState') {
        // Task K9: the number state of the first effect of the key the actor holds, absent without one.
        arity(2); check(node.args[0], 'string');
        if (!/^[A-Za-z0-9_-]{1,128}$/.test(literal(1))) return error('effectState requires a literal state ID');
        return { optional: 'number' };
      }
      if (node.name === 'companionAvailable') {
        // Task J2: whether the character's companion can act (declared, created, available, an unmarked Stress slot).
        arity(0);
        return 'boolean';
      }
      if (node.name === 'companionTraining') {
        // Task J2: how many times the companion was trained in the option with this ID.
        arity(1); check(node.args[0], 'string');
        return 'number';
      }
      if (node.name === 'hasEffect') {
        arity(1, 2); check(node.args[0], 'string');
        if (node.args.length > 1) check(node.args[1], 'boolean');
        return 'boolean';
      }
      if (['hasFeature', 'hasSheetFeature', 'hasPool', 'loadoutCount', 'cardCount'].includes(node.name)) {
        arity(1); check(node.args[0], 'string');
        return node.name.startsWith('has') ? 'boolean' : 'number';
      }
      if (node.name === 'hasCard' || node.name === 'inLoadout') {
        arity(1); check(node.args[0], 'string'); known('domain-cards', 0);
        return 'boolean';
      }
      if (node.name === 'equipped') {
        arity(1, 2);
        const kind = literal(0);
        if (!Object.hasOwn(EQUIPMENT, kind)) return error(`equipped requires "weapons", "armor" or "items", not "${kind}"`);
        if (node.args.length === 2) { check(node.args[1], 'string'); known(EQUIPMENT[kind], 1); }
        return 'boolean';
      }
      if (node.name === 'track' || node.name === 'resource') {
        arity(1);
        const key = literal(0);
        if (node.name === 'track') {
          if (!(TRACKS as readonly string[]).includes(key)) return error(`Unknown core track "${key}"`);
        } else {
          const resources = scope.resources;
          if (!resources || typeof resources === 'string' || !('object' in resources) || !Object.hasOwn(resources.object, key))
            return error(`Undeclared source resource "${key}"`);
        }
        return 'resource';
      }
      if (node.name === 'count' || node.name === 'contains') {
        arity(node.name === 'count' ? 1 : 2);
        const items = array(0);
        if (node.name === 'contains') check(node.args[1], items.array);
        return node.name === 'count' ? 'number' : 'boolean';
      }
      if (['sum', 'anyOf', 'allOf'].includes(node.name)) {
        arity(1);
        const items = array(0);
        const element = node.name === 'sum' ? 'number' : 'boolean';
        if (items.maxItems > 0 && !isAssignable(items.array, element))
          return error(`${node.name} requires an array of ${element} values`);
        return element;
      }
      if (node.name === 'minOf' || node.name === 'maxOf') {
        arity(2);
        const items = array(0);
        if (items.maxItems > 0 && !isAssignable(items.array, 'number')) return error(`${node.name} requires an array of number values`);
        check(node.args[1], 'number');
        return 'number';
      }
      if (node.name === 'highest') {
        // Task Z3: the `n` largest numbers of the array, largest first (equal numbers keep their order); all of them when n is larger.
        arity(2);
        const items = array(0);
        if (items.maxItems > 0 && !isAssignable(items.array, 'number')) return error('highest requires an array of number values');
        check(node.args[1], 'number');
        return { array: 'number', maxItems: items.maxItems };
      }
      if (node.name === 'first' || node.name === 'at') {
        arity(node.name === 'first' ? 1 : 2);
        const items = array(0);
        if (node.name === 'at') check(node.args[1], 'number');
        return { optional: items.array };
      }
      if (node.name === 'present') {
        arity(1);
        const type = typeOf(node.args[0]);
        if (typeof type === 'string' || !('optional' in type)) return error('present requires an optional value');
        return 'boolean';
      }
      if (node.name === 'coalesce') {
        arity(2);
        const type = typeOf(node.args[0]);
        if (typeof type === 'string' || !('optional' in type)) return error('coalesce requires an optional value');
        check(node.args[1], type.optional);
        return type.optional;
      }
      if (node.name === 'rollRecord') {
        // Task Z4: a number a requested roll carries by name (`requestRoll.record`), 0 when the roll carries none.
        arity(2); check(node.args[0], 'roll');
        if (!/^[A-Za-z_][A-Za-z0-9_]{0,63}$/.test(literal(1))) return error('rollRecord requires a literal record name');
        return 'number';
      }
      if (node.name === 'effectParam') {
        // Task L3: a saved binding (`params`) of the first held effect with the key, or the default of the same scalar type.
        arity(3); check(node.args[0], 'string');
        if (!/^[A-Za-z_][A-Za-z0-9_]{0,63}$/.test(literal(1))) return error('effectParam requires a literal parameter name');
        const type = scalarOf(typeOf(node.args[2]));
        if (type !== 'number' && type !== 'string' && type !== 'boolean') return error('effectParam requires a number, string or boolean default');
        return type;
      }
      if (node.name === 'entityStat') {
        arity(2); check(node.args[0], 'entity');
        const stat = literal(1);
        if (env.stats && !env.stats.has(stat)) return error(`No createEntity step of this source declares the stat "${stat}"`);
        return 'number';
      }
      return error(`Function "${node.name}" is not allowed`);
    }
  }
}
