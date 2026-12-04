import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, relative } from 'node:path';
import { describe, expect, it } from 'vitest';

/** Modules allowed to import the frozen v1 reference: the one-time data migration only (tests are not live code). */
const ALLOWED = new Set(['automation-v2/data-migration.ts', 'automation-v2/migration-v1-reference.ts']);

function sources(dir: string): string[] {
  return readdirSync(dir).flatMap(name => {
    const path = join(dir, name);
    return statSync(path).isDirectory() ? sources(path) : /\.tsx?$/.test(name) ? [path] : [];
  });
}

describe('the frozen v1 reference of the data migration', () => {
  it('is imported by no live module', () => {
    const root = join(__dirname, '..');
    const importers = sources(root)
      .map(path => relative(root, path).split('\\').join('/'))
      .filter(path => !/\.test\.tsx?$/.test(path) && !ALLOWED.has(path))
      .filter(path => /migration-v1-reference/.test(readFileSync(join(root, path), 'utf8')));
    expect(importers).toEqual([]);
  });
});
