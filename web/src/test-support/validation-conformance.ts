// Test support: the shared validation conformance fixture (src/test/resources/daggerheart/automation-v2/validation-conformance.json),
// read by this loader and the Java host's (CatalogSourcesConformanceTest).
import { readFileSync } from 'node:fs';
import { UNSUPPORTED_SOURCE } from '../automation/catalog';

export const CONFORMANCE_DIRECTORY = new URL('../../../src/test/resources/daggerheart/automation-v2/', import.meta.url);

/**
 * The browser's wording of the two envelope messages the host words differently: the fixture keeps the host's wording until the
 * host loader accepts version-2 catalogs only too (then the fixture takes these messages and this mapping goes).
 */
export function browserMessage(message: string): string {
  const version = /^Supported catalog versions are 1 and 2; received (.*)$/.exec(message);
  if (version) return `Supported catalog version is 2; received ${version[1]}`;
  if (message === 'Version-2 catalogs cannot contain a version-1 automation source; migrate this source or keep the catalog envelope at version 1')
    return UNSUPPORTED_SOURCE;
  return message;
}

/** The fixture's cases, with every expected diagnostic message in the browser's wording. */
export function conformanceCases<T extends { expect: { diagnostics?: unknown[] } }>(): T[] {
  const { cases } = JSON.parse(readFileSync(new URL('validation-conformance.json', CONFORMANCE_DIRECTORY), 'utf8')) as { cases: T[] };
  for (const item of cases)
    for (const diagnostic of (item.expect.diagnostics ?? []) as Array<{ message?: string }>)
      if (diagnostic.message !== undefined) diagnostic.message = browserMessage(diagnostic.message);
  return cases;
}
