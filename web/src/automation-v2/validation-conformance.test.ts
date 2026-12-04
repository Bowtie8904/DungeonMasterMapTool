import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { loadCatalogSources } from './catalog';
import { CatalogValidationError } from './diagnostics';
import type { ValidationOptions } from './schema';
import { CONFORMANCE_DIRECTORY, conformanceCases } from './conformance-fixture';

// Shared with the Java host (CatalogSourcesConformanceTest): both implementations must produce these exact outcomes.
const directory = CONFORMANCE_DIRECTORY;
const read = (name: string): unknown => JSON.parse(readFileSync(new URL(name, directory), 'utf8'));

interface Case {
  name: string;
  input: { file?: string; catalog?: unknown; text?: string; textParts?: Array<[string, number]> };
  options?: { handlers?: string | Record<string, unknown>; templates?: unknown[]; catalogs?: Record<string, string[]>;
    params?: Record<string, 'number' | 'string' | 'boolean'> };
  expect: { sources?: unknown[]; diagnostics?: unknown[] };
}

const sharedCases = conformanceCases<Case>();

/**
 * The catalog envelope version of a case's input, when it can be read without loading the catalog. The Java host still loads
 * version-1 envelopes; this loader rejects every one of them at /version, so the shared version-1 cases are skipped here.
 */
function envelopeVersion(item: Case): unknown {
  if (item.input.file) return (read(item.input.file) as { version?: unknown }).version;
  if (item.input.text !== undefined) {
    try { return (JSON.parse(item.input.text) as { version?: unknown } | null)?.version; } catch { return undefined; }
  }
  return (item.input.catalog as { version?: unknown } | null | undefined)?.version;
}
const cases = sharedCases.filter(item => envelopeVersion(item) !== 1);

function outcome(item: Case): Case['expect'] {
  const options: ValidationOptions = {};
  if (item.options?.handlers)
    options.handlers = (typeof item.options.handlers === 'string' ? read(item.options.handlers) : item.options.handlers) as ValidationOptions['handlers'];
  if (item.options?.templates) options.templates = item.options.templates as ValidationOptions['templates'];
  if (item.options?.catalogs) options.catalogs = item.options.catalogs;
  if (item.options?.params) options.params = item.options.params;
  const input = item.input.file ? read(item.input.file)
    : item.input.textParts ? item.input.textParts.map(([part, count]) => part.repeat(count)).join('')
      : item.input.text ?? item.input.catalog;
  try {
    const { sources } = loadCatalogSources(input, options);
    return { sources: sources.map(source => ({ path: source.path, kind: 'v2',
      ...(source.entryId !== undefined ? { entryId: source.entryId } : {}),
      ...(source.name !== undefined ? { name: source.name } : {}) })) };
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    return { diagnostics: error.diagnostics.map(diagnostic => ({ path: diagnostic.path, code: diagnostic.code,
      ...(diagnostic.code === 'json' ? {} : { message: diagnostic.message }),
      ...(diagnostic.category ? { category: diagnostic.category } : {}),
      ...(diagnostic.entryId ? { entryId: diagnostic.entryId } : {}),
      ...(diagnostic.entryName ? { entryName: diagnostic.entryName } : {}) })) };
  }
}

describe('shared v2 catalog validation conformance', () => {
  it('has uniquely named cases covering valid and invalid input', () => {
    expect(new Set(cases.map(item => item.name)).size).toBe(cases.length);
    expect(cases.some(item => item.expect.sources)).toBe(true);
    expect(cases.some(item => item.expect.diagnostics)).toBe(true);
  });

  it.each(cases.map(item => [item.name, item] as const))('%s', (_name, item) => {
    expect(outcome(item)).toEqual(item.expect);
  });
});
