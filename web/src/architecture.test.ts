// Import-graph rules for the browser client (docs/REFACTOR_PLAN.md, "Target architecture").
// architecture-baseline.json lists the violations that existed when the rules were introduced. A new violation fails;
// so does a baseline entry that no longer occurs, so that every improvement is recorded. After an intended change,
// rewrite the baseline with: UPDATE_ARCH_BASELINE=1 npx vitest run src/architecture.test.ts
// Test fixtures and helpers live in test-support/; production modules never import them (no baseline for that rule).
import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

const SRC = dirname(fileURLToPath(import.meta.url));
const BASELINE_FILE = join(SRC, 'architecture-baseline.json');
const TEST_SUPPORT = 'test-support';

interface Baseline {
  /** Each import cycle among production modules, as its sorted member list. */
  cycles: string[][];
  /** Production imports from automation-v2 (the generic engine) into daggerheart, as "from -> to". */
  engineToDaggerheart: string[];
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

function current(): Baseline {
  const graph = importGraph();
  const engineToDaggerheart = [...graph].flatMap(([from, targets]) =>
    from.startsWith('automation-v2/') ? [...targets].filter((t) => t.startsWith('daggerheart/')).map((t) => `${from} -> ${t}`) : []);
  return { cycles: cycles(graph), engineToDaggerheart: engineToDaggerheart.sort() };
}

describe('browser client import graph', () => {
  const now = current();
  if (process.env.UPDATE_ARCH_BASELINE) writeFileSync(BASELINE_FILE, `${JSON.stringify(now, null, 2)}\n`);
  const baseline = JSON.parse(readFileSync(BASELINE_FILE, 'utf8')) as Baseline;

  it('has no import cycles beyond the recorded baseline', () => {
    expect(now.cycles).toEqual(baseline.cycles);
  });

  it('has no automation-v2 -> daggerheart imports beyond the recorded baseline', () => {
    expect(now.engineToDaggerheart).toEqual(baseline.engineToDaggerheart);
  });

  it('keeps test-support out of production code', () => {
    expect(testSupportImports()).toEqual([]);
  });
});
