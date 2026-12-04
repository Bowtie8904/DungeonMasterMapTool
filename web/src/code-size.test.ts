// Production files stay at or under 800 lines and functions at or under 80 lines (docs/DEVELOPMENT.md, "Code conventions").
// A function is measured from its first line (without leading comments) to its last, and a nested function also counts
// towards the enclosing one (test-support/typescript-source.ts).
//
// code-size-allowlist.json records the files and functions that were over the limit when the check was introduced, each with
// its size then. The list only shrinks: a listed entry may not grow, and an entry that is back within the limit (or gone)
// must be removed.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { WEB, functionSizes, isProduction, lineCount, parse, sourceFiles } from './test-support/typescript-source';

const FILE_LIMIT = 800;
const FUNCTION_LIMIT = 80;
const ALLOW_LIST = 'src/code-size-allowlist.json';

interface AllowList {
  /** Production file path to its size in lines. */
  files: Record<string, number>;
  /** `path#function` to its size in lines. */
  functions: Record<string, number>;
}

/** Every production file and function over its limit, with its size in lines. */
function oversized(): AllowList {
  const result: AllowList = { files: {}, functions: {} };
  for (const path of sourceFiles().filter(isProduction)) {
    const file = parse(path);
    const lines = lineCount(file);
    if (lines > FILE_LIMIT) result.files[path] = lines;
    for (const fn of functionSizes(file)) if (fn.lines > FUNCTION_LIMIT) result.functions[`${path}#${fn.name}`] = fn.lines;
  }
  return result;
}

function compare(sizes: Record<string, number>, listed: Record<string, number>, limit: number): string[] {
  const report: string[] = [];
  for (const [key, size] of Object.entries(sizes)) {
    const allowed = listed[key];
    if (allowed === undefined) report.push(`over the limit of ${limit} lines, split it: "${key}": ${size}`);
    else if (size > allowed) report.push(`grew from ${allowed} to ${size} lines, split it: ${key}`);
  }
  for (const key of Object.keys(listed)) {
    if (!(key in sizes)) report.push(`within the limit (or gone) now, remove it from ${ALLOW_LIST}: ${key}`);
  }
  return report;
}

describe('code size', () => {
  const listed = JSON.parse(readFileSync(join(WEB, ALLOW_LIST), 'utf8')) as AllowList;

  it('the allow-list is sorted', () => {
    for (const section of [listed.files, listed.functions]) expect(Object.keys(section)).toEqual(Object.keys(section).sort());
  });

  it('production files and functions stay within the size limits', () => {
    const sizes = oversized();
    const report = [
      ...compare(sizes.files, listed.files, FILE_LIMIT),
      ...compare(sizes.functions, listed.functions, FUNCTION_LIMIT),
    ];
    expect(report.join('\n'), 'Code size check (docs/DEVELOPMENT.md, "Code conventions")').toBe('');
  });

  it('names and measures functions', () => {
    const file = parse('example.ts', [
      'export function outer(a: number) {',
      '  const inner = () => {',
      '    return a;',
      '  };',
      '  list.forEach((x) => {',
      '    use(x);',
      '  });',
      '  return inner();',
      '}',
      'class Box {',
      '  constructor() {}',
      '  /** Doc. */',
      '  get size() {',
      '    return 1;',
      '  }',
      '  overload(): void;',
      '  overload() {}',
      '}',
      'const handlers = { onRoll: function () {}, onRoll2: () => 1 };',
      'const pattern = /\\/\\/ not a comment {/;',
      '',
    ].join('\n'));
    expect(functionSizes(file)).toEqual([
      { name: 'outer', lines: 9 },
      { name: 'outer/inner', lines: 3 },
      { name: 'outer/forEach()', lines: 3 },
      { name: 'Box/constructor', lines: 1 },
      { name: 'Box/get size', lines: 3 },
      { name: 'Box/overload', lines: 1 },
      { name: 'onRoll', lines: 1 },
      { name: 'onRoll2', lines: 1 },
    ]);
    expect(lineCount(file)).toBe(20);
  });
});
