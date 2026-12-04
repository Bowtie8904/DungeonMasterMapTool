// Task CE2: the layout of a formula as written, for the two-way formula patterns (expressions.ts). The automation parser
// (`parseExpression`) gives the tree but drops parentheses; this module finds, for every node of that tree, how many pairs of
// parentheses the author put around it and the exact text it covers, and prints a tree back with the same parentheses. A pattern
// keeps those counts, so building it reproduces the formula character for character.

import { parseExpression, type ExpressionNode } from '../automation-v2/expression';

/** A node of a parsed formula with its source text (`raw`, without its own parentheses) and how many pairs wrap it. */
export interface Syntax {
  node: ExpressionNode;
  /** Children: the operand, the left and right side, the call's arguments, or condition, yes and no. */
  kids: Syntax[];
  wrap: number;
  raw: string;
}

const LITERAL = [/"(?:[^"\\\u0000-\u001f]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*"/y, /(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?/y, /true|false/y];
const REFERENCE = /[A-Za-z_][A-Za-z0-9_]*(?:\s*(?:\.\s*[A-Za-z_][A-Za-z0-9_]*|\[\s*"(?:[^"\\]|\\.)*"\s*\]))*/y;

function sticky(pattern: RegExp, text: string, at: number): number | undefined {
  pattern.lastIndex = at;
  const match = pattern.exec(text);
  return match ? at + match[0].length : undefined;
}

/** The index just after the parenthesis that closes the one at `open` (strings skipped). */
function closing(text: string, open: number): number {
  let depth = 0;
  for (let i = open; i < text.length; i++) {
    const char = text[i];
    if (char === '"') {
      for (i++; i < text.length && text[i] !== '"'; i++) if (text[i] === '\\') i++;
    } else if (char === '(') depth++;
    else if (char === ')' && --depth === 0) return i + 1;
  }
  throw new Error('Unbalanced parentheses');
}

const skipForward = (text: string, at: number) => { while (at < text.length && /\s/.test(text[at])) at++; return at; };
const skipBack = (text: string, at: number) => { while (at > 0 && /\s/.test(text[at - 1])) at--; return at; };

interface Span { syntax: Syntax; start: number; end: number }

/** Parses `text` (throws `ExpressionError` like `parseExpression`) and annotates every node with its text and parentheses. */
export function parseSyntax(text: string): Syntax {
  const root = parseExpression(text);
  return annotate(text, root, 0, text.length).syntax;
}

/** `lo`/`hi` bound the parentheses a node may claim: a call's own parentheses belong to the call, not to its argument. */
function annotate(text: string, node: ExpressionNode, lo: number, hi: number): Span {
  let kids: Span[] = [];
  let start: number;
  let end: number;
  switch (node.kind) {
    case 'literal': {
      start = node.offset;
      end = LITERAL.map(pattern => sticky(pattern, text, start)).find(at => at !== undefined) ?? start;
      break;
    }
    case 'reference':
      start = node.offset;
      end = sticky(REFERENCE, text, start) ?? start;
      break;
    case 'call': {
      start = node.offset;
      const open = text.indexOf('(', start + node.name.length);
      end = closing(text, open);
      kids = node.args.map(arg => annotate(text, arg, open + 1, end - 1));
      break;
    }
    case 'unary':
      start = node.offset;
      kids = [annotate(text, node.operand, node.offset + 1, hi)];
      end = kids[0].end;
      break;
    case 'binary':
      kids = [annotate(text, node.left, lo, node.offset), annotate(text, node.right, node.offset + node.operator.length, hi)];
      start = kids[0].start;
      end = kids[1].end;
      break;
    case 'conditional': {
      const condition = annotate(text, node.condition, lo, hi);
      const question = skipForward(text, condition.end);
      const yes = annotate(text, node.yes, question + 1, hi);
      const colon = skipForward(text, yes.end);
      kids = [condition, yes, annotate(text, node.no, colon + 1, hi)];
      start = condition.start;
      end = kids[2].end;
      break;
    }
  }
  const raw = text.slice(start, end);
  let wrap = 0;
  for (;;) {
    const before = skipBack(text, start) - 1;
    const after = skipForward(text, end);
    if (before < lo || after >= hi || text[before] !== '(' || text[after] !== ')') break;
    wrap++;
    start = before;
    end = after + 1;
  }
  return { syntax: { node, kids: kids.map(kid => kid.syntax), wrap, raw }, start, end };
}

/** A formula tree to print: atoms are printed as given; `wrap` pairs of parentheses go around a node (more when precedence needs them). */
export type Printable = (
  | { kind: 'atom'; text: string; precedence?: number }
  | { kind: 'unary'; operator: string; operand: Printable }
  | { kind: 'binary'; operator: string; left: Printable; right: Printable }
  | { kind: 'call'; name: string; args: Printable[] }
  | { kind: 'conditional'; condition: Printable; yes: Printable; no: Printable }
) & { wrap?: number };

const PRECEDENCE: Readonly<Record<string, number>> = {
  '||': 1, '&&': 2, '==': 3, '!=': 3, '<': 4, '<=': 4, '>': 4, '>=': 4, '+': 5, '-': 5, '*': 6, '/': 6, '%': 6,
};
const UNARY = 8;
const ATOM = 10;

/** The precedence of a formula's outermost operator (an atom, call or parenthesized formula binds tightest). */
export function precedenceOf(node: ExpressionNode): number {
  switch (node.kind) {
    case 'binary': return PRECEDENCE[node.operator];
    case 'unary': return UNARY;
    case 'conditional': return 0;
    default: return ATOM;
  }
}

/** A formula's text from a tree, with the requested parentheses and any precedence needs. */
export function printFormula(item: Printable): string {
  return printed(item).text;
}

function printed(item: Printable): { text: string; precedence: number } {
  const inner = printInner(item);
  const wrap = item.wrap ?? 0;
  return wrap ? { text: '('.repeat(wrap) + inner.text + ')'.repeat(wrap), precedence: ATOM } : inner;
}

const paren = (part: { text: string; precedence: number }, needed: boolean) => needed ? `(${part.text})` : part.text;

function printInner(item: Printable): { text: string; precedence: number } {
  switch (item.kind) {
    case 'atom': return { text: item.text, precedence: item.precedence ?? ATOM };
    case 'unary': {
      const operand = printed(item.operand);
      return { text: item.operator + paren(operand, operand.precedence < UNARY), precedence: UNARY };
    }
    case 'binary': {
      const own = PRECEDENCE[item.operator];
      const left = printed(item.left);
      const right = printed(item.right);
      return { text: `${paren(left, left.precedence < own)} ${item.operator} ${paren(right, right.precedence <= own)}`, precedence: own };
    }
    case 'call': return { text: `${item.name}(${item.args.map(arg => printed(arg).text).join(', ')})`, precedence: ATOM };
    case 'conditional': {
      const condition = printed(item.condition);
      return { text: `${paren(condition, condition.precedence < 1)} ? ${printed(item.yes).text} : ${printed(item.no).text}`, precedence: 0 };
    }
  }
}
