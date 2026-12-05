// Import-graph rules for the browser client (docs/REFACTOR_PLAN.md, "Target architecture").
// architecture-baseline.json lists the import cycles that existed when the rules were introduced. A new cycle fails;
// so does a baseline entry that no longer occurs, so that every improvement is recorded. After an intended change,
// rewrite the baseline with: UPDATE_ARCH_BASELINE=1 npx vitest run src/architecture.test.ts
// Two rules have no baseline: the automation engine (automation/) imports only itself, core/ and random-id.ts, never the
// game (daggerheart/) or the app; and production modules never import test-support/, which holds test fixtures and helpers.
import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

const SRC = dirname(fileURLToPath(import.meta.url));
const BASELINE_FILE = join(SRC, 'architecture-baseline.json');
const TEST_SUPPORT = 'test-support';
const ENGINE = 'automation/';
/** What the engine may import besides itself: shared primitives without feature knowledge. */
const ENGINE_DEPENDENCIES = ['core/', 'random-id.ts'];

interface Baseline {
  /** Each import cycle among production modules, as its sorted member list. */
  cycles: string[][];
}

function productionFiles(dir: string): string[] {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) return entry.name === '__snapshots__' || rel(path) === TEST_SUPPORT ? [] : productionFiles(path);
    if (!entry.name.endsWith('.ts') || entry.name.endsWith('.test.ts') || entry.name.endsWith('.d.ts')) return [];
    return entry.name === 'test-setup.ts' ? [] : [path];
  });
}

const IMPORT = /(?:^|\n)\s*(?:import|export)\s[^;]*?from\s+['"](\.{1,2}\/[^'"]+)['"]|import\(\s*['"](\.{1,2}\/[^'"]+)['"]\s*\)/g;

/** The source-relative path (without extension) of every relative import of a file. */
function importsOf(file: string): string[] {
  return [...readFileSync(file, 'utf8').matchAll(IMPORT)]
    .map((match) => rel(resolve(dirname(file), match[1] ?? match[2])).replace(/\.(js|ts)$/, ''));
}

function importGraph(): Map<string, Set<string>> {
  const files = productionFiles(SRC);
  const known = new Set(files.map((f) => rel(f)));
  const graph = new Map<string, Set<string>>();
  for (const file of files) {
    const targets = new Set<string>();
    for (const base of importsOf(file)) {
      const target = [`${base}.ts`, `${base}/index.ts`].find((candidate) => known.has(candidate));
      if (target) targets.add(target);
    }
    graph.set(rel(file), targets);
  }
  return graph;
}

/** Production imports of test-support modules, as "from -> to". */
function testSupportImports(): string[] {
  return productionFiles(SRC).flatMap((file) => importsOf(file)
    .filter((base) => base === TEST_SUPPORT || base.startsWith(`${TEST_SUPPORT}/`))
    .map((base) => `${rel(file)} -> ${base}`));
}

function rel(path: string): string {
  return relative(SRC, path).replaceAll('\\', '/');
}

/** Strongly connected components with more than one member (Tarjan). */
function cycles(graph: Map<string, Set<string>>): string[][] {
  let counter = 0;
  const index = new Map<string, number>();
  const low = new Map<string, number>();
  const stack: string[] = [];
  const onStack = new Set<string>();
  const result: string[][] = [];
  const visit = (node: string): void => {
    index.set(node, counter);
    low.set(node, counter++);
    stack.push(node);
    onStack.add(node);
    for (const next of graph.get(node) ?? []) {
      if (!index.has(next)) {
        visit(next);
        low.set(node, Math.min(low.get(node)!, low.get(next)!));
      } else if (onStack.has(next)) {
        low.set(node, Math.min(low.get(node)!, index.get(next)!));
      }
    }
    if (low.get(node) === index.get(node)) {
      const component: string[] = [];
      let member: string;
      do {
        member = stack.pop()!;
        onStack.delete(member);
        component.push(member);
      } while (member !== node);
      if (component.length > 1) result.push(component.sort());
    }
  };
  for (const node of [...graph.keys()].sort()) if (!index.has(node)) visit(node);
  return result.sort((a, b) => a[0].localeCompare(b[0]));
}

/** Production imports from the engine to anything outside it and its allowed dependencies, as "from -> to". */
function engineImportsOutside(graph: Map<string, Set<string>>): string[] {
  const allowed = (target: string) => [ENGINE, ...ENGINE_DEPENDENCIES].some((prefix) => target.startsWith(prefix));
  return [...graph].flatMap(([from, targets]) =>
    from.startsWith(ENGINE) ? [...targets].filter((t) => !allowed(t)).map((t) => `${from} -> ${t}`) : []).sort();
}

describe('browser client import graph', () => {
  const graph = importGraph();
  const now: Baseline = { cycles: cycles(graph) };
  if (process.env.UPDATE_ARCH_BASELINE) writeFileSync(BASELINE_FILE, `${JSON.stringify(now, null, 2)}\n`);
  const baseline = JSON.parse(readFileSync(BASELINE_FILE, 'utf8')) as Baseline;

  it('has no import cycles beyond the recorded baseline', () => {
    expect(now.cycles).toEqual(baseline.cycles);
  });

  it('keeps the automation engine independent of the game and the app', () => {
    expect(engineImportsOutside(graph)).toEqual([]);
  });

  it('keeps test-support out of production code', () => {
    expect(testSupportImports()).toEqual([]);
  });
});
