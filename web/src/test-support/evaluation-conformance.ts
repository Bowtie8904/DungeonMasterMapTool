// Test support for the shared host-evaluation fixture (src/test/resources/daggerheart/automation-v2/
// evaluation-conformance.json), used by evaluation-conformance.test.ts and evaluation-coverage.test.ts. The Java host
// runs the same file in EvaluationConformanceTest. Not imported by application code.
import { readFileSync } from 'node:fs';
import { ExpressionError, parseExpression, type ExpressionNode } from '../automation-v2/expression';

export interface EvaluationCase {
  name: string;
  expr?: string;
  value?: unknown;
  sheet?: string;
  stats?: string;
  roots?: Record<string, unknown>;
  disabledActors?: string[];
  /** What independently confirms the outcome: JavaScript semantics, the schema doc, or an evaluate.ts-only choice. */
  verified: 'js' | 'spec' | 'ts';
  /** The TypeScript outcome; also the Java outcome unless `host` is present. */
  expect: Outcome;
  /** The Java host outcome for expressions outside the host evaluation subset. */
  host?: Outcome;
}

export type Outcome = { value: unknown } | { error: { code: string; message: string } };

export interface EvaluationFixture {
  subset: { functions: string[]; excludedFunctions: string[]; operators: string[]; roots: string[]; excludedRoots: string[]; actorFields: string[] };
  defaults: { sheet: string; stats: string; actor: string; roots: Record<string, unknown> };
  sheets: Record<string, Record<string, unknown>>;
  stats: Record<string, Record<string, unknown>>;
  cases: EvaluationCase[];
}

export const FIXTURE_URL = new URL('../../../src/test/resources/daggerheart/automation-v2/evaluation-conformance.json', import.meta.url);

export const readFixture = (): EvaluationFixture => JSON.parse(readFileSync(FIXTURE_URL, 'utf8')) as EvaluationFixture;

/** Every node of an expression in source order (pre-order). */
export function nodes(node: ExpressionNode): ExpressionNode[] {
  switch (node.kind) {
    case 'literal': case 'reference': return [node];
    case 'unary': return [node, ...nodes(node.operand)];
    case 'binary': return [node, ...nodes(node.left), ...nodes(node.right)];
    case 'conditional': return [node, ...nodes(node.condition), ...nodes(node.yes), ...nodes(node.no)];
    case 'call': return [node, ...node.args.flatMap(nodes)];
  }
}

/** Expression texts of a case: its `expr`, or every `{expr}` inside its step-data `value`. */
export function expressions(item: EvaluationCase): string[] {
  if (item.expr !== undefined) return [item.expr];
  const out: string[] = [];
  const visit = (value: unknown) => {
    if (Array.isArray(value)) value.forEach(visit);
    else if (typeof value === 'object' && value !== null) {
      const expr = (value as { expr?: unknown }).expr;
      if (typeof expr === 'string') out.push(expr);
      else Object.values(value).forEach(visit);
    }
  };
  visit(item.value);
  return out;
}

/** Parsed nodes of a case's expressions; unparsable expressions contribute none. */
export function caseNodes(item: EvaluationCase): ExpressionNode[] {
  return expressions(item).flatMap(text => {
    try { return nodes(parseExpression(text)); }
    catch (error) {
      if (error instanceof ExpressionError) return [];
      throw error;
    }
  });
}

/**
 * The host subset rule (HostSubset.java), stated independently here: the first excluded function call, excluded root
 * or bare `actor` reference in source order, as the host's `unsupported` message; undefined when the case is in the subset.
 */
export function subsetViolation(fixture: EvaluationFixture, item: EvaluationCase): string | undefined {
  for (const node of caseNodes(item)) {
    if (node.kind === 'call' && fixture.subset.excludedFunctions.includes(node.name))
      return `Function "${node.name}" is outside the host evaluation subset (column ${node.offset + 1})`;
    if (node.kind === 'reference' && (fixture.subset.excludedRoots.includes(node.path[0]) || node.path[0] === 'actor' && node.path.length === 1))
      return `Reference "${node.path.join('.')}" is outside the host evaluation subset (column ${node.offset + 1})`;
  }
  return undefined;
}

/** Operator names as the fixture lists them. */
export function operatorOf(node: ExpressionNode): string | undefined {
  if (node.kind === 'unary') return node.operator === '!' ? '!' : `unary ${node.operator}`;
  if (node.kind === 'binary') return node.operator;
  if (node.kind === 'conditional') return '?:';
  return undefined;
}
