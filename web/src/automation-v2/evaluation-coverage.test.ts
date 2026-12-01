import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { caseNodes, operatorOf, readFixture } from './evaluation-fixture';

// Drift guard for the Java host evaluator (dmmt.online.automation.HostEvaluator): every function, operator and error
// code of evaluate.ts must be classified for the host evaluation subset, and every one in the subset must be exercised
// by a shared case of evaluation-conformance.json (and so by the Java conformance test too). A new or changed
// evaluate.ts construct fails here until it is classified and covered.
const source = readFileSync(new URL('./evaluate.ts', import.meta.url), 'utf8');
const fixture = readFixture();
const inSubset = fixture.cases.filter(item => !item.host);

/** The text of evaluate.ts between two markers. */
function between(start: string, end: string): string {
  const from = source.indexOf(start);
  const to = source.indexOf(end, from);
  if (from < 0 || to < 0) throw new Error(`evaluate.ts no longer contains "${start}" … "${end}"; update this guard`);
  return source.slice(from + start.length, to);
}

const matches = (text: string, pattern: RegExp) => [...text.matchAll(pattern)].map(match => match[1]);

const callBlock = between("case 'call': {", 'default: return fail(\'function\'');
const unaryBlock = between("case 'unary':", "case 'binary': {");
const binaryBlock = between("case 'binary': {", "case 'conditional':");
const evaluationCode = between('export function equal(', 'export function adapt(');

const functions = new Set(matches(callBlock, /case '(\w+)':/g));
const operators = new Set([
  ...matches(unaryBlock, /node\.operator === '(.)'/g).map(op => op === '!' ? op : `unary ${op}`),
  ...matches(binaryBlock, /operator === '([^']+)'/g),
  ...matches(binaryBlock, /case '([^']+)':/g),
  ...source.includes("case 'conditional':") ? ['?:'] : [],
]);
/** Codes evaluate(), evaluateValue(), equal() and parse() can raise. */
const codes = new Set([...matches(evaluationCode, /fail\('(\w+)'/g), ...matches(evaluationCode, /EvaluationError\('(\w+)'/g)]);
/** Codes no shared case can reach, with the reason. */
const UNREACHABLE_CODES: Record<string, string> = {
  operator: 'the parser only produces the operators evaluate() handles',
};

const used = (items: typeof fixture.cases) => {
  const nodes = items.flatMap(caseNodes);
  return {
    functions: new Set(nodes.flatMap(node => node.kind === 'call' ? [node.name] : [])),
    operators: new Set(nodes.flatMap(node => operatorOf(node) ?? [])),
    roots: new Set(nodes.flatMap(node => node.kind === 'reference' ? [node.path[0]] : [])),
  };
};

describe('host evaluation subset drift guard', () => {
  it('classifies every evaluate.ts function as in or outside the host subset', () => {
    const { functions: inside, excludedFunctions: outside } = fixture.subset;
    expect(inside.filter(name => outside.includes(name))).toEqual([]);
    expect([...functions].sort()).toEqual([...inside, ...outside].sort());
  });

  it('lists every evaluate.ts operator', () => {
    expect([...operators].sort()).toEqual([...fixture.subset.operators].sort());
  });

  it('covers every subset function, operator and root with a shared in-subset case', () => {
    const covered = used(inSubset);
    expect(fixture.subset.functions.filter(name => !covered.functions.has(name))).toEqual([]);
    expect(fixture.subset.operators.filter(name => !covered.operators.has(name))).toEqual([]);
    expect(fixture.subset.roots.filter(name => !covered.roots.has(name))).toEqual([]);
  });

  it('covers every excluded function and root with a host-rejected case', () => {
    const rejected = used(fixture.cases.filter(item => item.host));
    expect(fixture.subset.excludedFunctions.filter(name => !rejected.functions.has(name))).toEqual([]);
    expect(fixture.subset.excludedRoots.filter(name => !rejected.roots.has(name))).toEqual([]);
  });

  it('covers every evaluation error code with an in-subset case', () => {
    expect(codes.size).toBeGreaterThan(5);
    const reached = new Set(inSubset.flatMap(item => 'error' in item.expect ? [item.expect.error.code] : []));
    expect([...codes].filter(code => !reached.has(code) && !(code in UNREACHABLE_CODES))).toEqual([]);
    expect(Object.keys(UNREACHABLE_CODES).filter(code => !codes.has(code) || reached.has(code))).toEqual([]);
  });
});
