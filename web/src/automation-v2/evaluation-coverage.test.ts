import { readdirSync, readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { actorRecord, type ActorSnapshot } from './evaluate';
import { caseNodes, operatorOf, readFixture } from '../test-support/evaluation-conformance';

// Drift guard for the Java host evaluator (dmmt.online.automation.HostEvaluator): every function, operator and error
// code of evaluate.ts must be classified for the host evaluation subset, and every one in the subset must be exercised
// by a shared case of evaluation-conformance.json (and so by the Java conformance test too). A new or changed
// evaluate.ts construct fails here until it is classified and covered.
const read = (name: string) => readFileSync(new URL(name, import.meta.url), 'utf8');
const source = read('./evaluate.ts');
/** Every non-test source file of a package folder, concatenated. */
const readPackage = (folder: string) => readdirSync(new URL(folder, import.meta.url), { recursive: true, encoding: 'utf8' })
  .filter(name => name.endsWith('.ts') && !name.endsWith('.test.ts')).sort()
  .map(name => read(`${folder}${name.replaceAll('\\', '/')}`)).join('\n');
const runtime = readPackage('./runtime/');
const validator = readPackage('./validate/');
const fixture = readFixture();
const inSubset = fixture.cases.filter(item => !item.host);

/** The text of evaluate.ts between two markers. */
function between(start: string, end: string, text = source): string {
  const from = text.indexOf(start);
  const to = text.indexOf(end, from);
  if (from < 0 || to < 0) throw new Error(`The source no longer contains "${start}" … "${end}"; update this guard`);
  return text.slice(from + start.length, to);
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
/**
 * Top-level names an expression can read: runtime.ts `root()` cases and the names its child frames bind
 * (`candidate`, `die`...), plus every name validate.ts adds to an expression scope.
 */
const roots = new Set([
  ...matches(between('private root(frame: Frame, name: string)', 'entity(ref: EntityRef)', runtime), /case '(\w+)':/g),
  ...matches(runtime, /child\(\w+, \{ (\w+):/g),
  ...matches(between('function scopeFor(', 'return scope;', validator), /^\s+(\w+): /gm),
  ...matches(between('function scopeFor(', 'return scope;', validator), /scope\.(\w+) =/g),
  ...matches(validator, /scope: \{ \.\.\.context\.scope, (\w+):/g),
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
    actorFields: new Set(nodes.flatMap(node => node.kind === 'reference' && node.path[0] === 'actor' && node.path[1] ? [node.path[1]] : [])),
  };
};

describe('host evaluation subset drift guard', () => {
  it('classifies every evaluate.ts function as in or outside the host subset', () => {
    const { functions: inside, excludedFunctions: outside } = fixture.subset;
    expect(inside.filter(name => outside.includes(name))).toEqual([]);
    expect([...functions].sort()).toEqual([...inside, ...outside].sort());
  });

  it('classifies every runtime and validator root as in or outside the host subset', () => {
    const { roots: inside, excludedRoots: outside } = fixture.subset;
    expect(inside.filter(name => outside.includes(name))).toEqual([]);
    expect(roots.size).toBeGreaterThan(10);
    expect([...roots].sort()).toEqual([...inside, ...outside].sort());
  });

  it('classifies every actor field the evaluator exposes, and covers each with a shared case', () => {
    const traits = { Agility: 0, Strength: 0, Finesse: 0, Instinct: 0, Presence: 0, Knowledge: 0 };
    const track = { marked: 0, max: 0 };
    const actor: ActorSnapshot = { id: 'a', name: 'A', level: 1, tier: 1, base: { proficiency: 0, spellcast: 0, traits },
      stats: { proficiency: 0, spellcast: 0, evasion: 0, armorScore: 0, majorThreshold: 0, severeThreshold: 0, traits },
      tracks: { hp: track, stress: track, armor: track, hope: { current: 0, max: 0 } }, effects: [] };
    const exposed = Object.keys(actorRecord(actor)).sort();
    expect(exposed.length).toBeGreaterThan(5);
    expect([...fixture.subset.actorFields].sort()).toEqual(exposed);
    expect(fixture.subset.actorFields.filter(name => !used(inSubset).actorFields.has(name))).toEqual([]);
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
