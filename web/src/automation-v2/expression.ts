import type { ValueType } from './schema';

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
} };
export const ROLL_DIE: ValueType = { object: {
  face: 'number', sides: 'number', kept: 'boolean', source: 'string', pool: 'string',
} };
export const ROLL_RESULT: ValueType = { object: {
  ...ROLL_CONTEXT.object, total: 'number', hasDuality: 'boolean', hope: 'number', fear: 'number',
  critical: 'boolean', outcome: 'string', successKnown: 'boolean', success: 'boolean', difficulty: 'number',
  dice: { array: ROLL_DIE, maxItems: 1000 },
} };
const SHAPES: Readonly<Record<string, ValueType>> = {
  actor: { object: {
    id: 'string', name: 'string', level: 'number', tier: 'number',
    base: { object: { proficiency: 'number', spellcast: 'number', traits } },
    stats: { object: { proficiency: 'number', spellcast: 'number', evasion: 'number', armorScore: 'number',
      majorThreshold: 'number', severeThreshold: 'number', traits } },
    tracks: { object: { hp: markedTrack, stress: markedTrack, armor: markedTrack,
      hope: { object: { current: 'number', max: 'number' } } } },
  } },
  roll: ROLL_RESULT,
  entity: { object: { id: 'string', kind: 'string', name: 'string' } },
  effect: { object: { id: 'string', key: 'string' } },
  resource: { object: { id: 'string' } },
};

export function isAssignable(actual: ValueType, expected: ValueType): boolean {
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

function joinTypes(a: ValueType, b: ValueType): ValueType | undefined {
  if (isAssignable(a, b)) return b;
  if (isAssignable(b, a)) return a;
  return undefined;
}

export function typeName(type: ValueType): string {
  return typeof type === 'string' ? type : 'array' in type ? `array<${typeName(type.array)}> (at most ${type.maxItems})` : 'object';
}

export function expressionType(node: ExpressionNode, scope: Readonly<Record<string, ValueType>>): ValueType {
  const error = (reason: string): never => { throw new ExpressionError(reason, node.offset); };
  const check = (child: ExpressionNode, expected: ValueType) => {
    const actual = expressionType(child, scope);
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
        const left = expressionType(node.left, scope);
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
      return joinTypes(expressionType(node.yes, scope), expressionType(node.no, scope))
        ?? error('Conditional branches must have the same type');
    }
    case 'call': {
      const arity = (minimum: number, maximum = minimum) => {
        if (node.args.length < minimum || node.args.length > maximum)
          error(`${node.name} expects ${minimum === maximum ? minimum : `${minimum}-${maximum}`} arguments`);
      };
      if (['min', 'max', 'floor', 'ceil', 'abs', 'clamp'].includes(node.name)) {
        if (node.name === 'min' || node.name === 'max') arity(2, 16);
        else arity(node.name === 'clamp' ? 3 : 1);
        node.args.forEach(arg => check(arg, 'number'));
        return 'number';
      }
      if (['hasFeature', 'hasEffect', 'loadoutCount', 'cardCount'].includes(node.name)) {
        arity(1); check(node.args[0], 'string');
        return node.name.startsWith('has') ? 'boolean' : 'number';
      }
      if (node.name === 'track' || node.name === 'resource') {
        arity(1);
        const arg = node.args[0];
        if (arg.kind !== 'literal' || typeof arg.value !== 'string') return error(`${node.name} requires a literal key`);
        if (node.name === 'track') {
          if (!['hp', 'stress', 'hope', 'armor'].includes(arg.value)) return error(`Unknown core track "${arg.value}"`);
        } else {
          const resources = scope.resources;
          if (!resources || typeof resources === 'string' || !('object' in resources) || !Object.hasOwn(resources.object, arg.value))
            return error(`Undeclared source resource "${arg.value}"`);
        }
        return 'resource';
      }
      if (node.name === 'count' || node.name === 'contains') {
        arity(node.name === 'count' ? 1 : 2);
        const array = expressionType(node.args[0], scope);
        if (typeof array === 'string' || !('array' in array)) return error(`${node.name} requires a bounded array`);
        if (node.name === 'contains') check(node.args[1], array.array);
        return node.name === 'count' ? 'number' : 'boolean';
      }
      return error(`Function "${node.name}" is not allowed`);
    }
  }
}
