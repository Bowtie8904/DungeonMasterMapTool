// Browser catalog validation of a whole category (`compendiumProblems`, the entry editor's test sandbox, variant fields).
// Downloaded categories are not validated on download (compendium.ts): each source is validated where it runs (dispatch.ts).
// A source with `rules` that validates runs in the automation runtime (dispatch.ts, the surfaces and the commit path).
// Automation without `rules` runs nowhere: it stays verbatim in the served file (no data is dropped), is reported in
// `problems` with the `v1-source` diagnostic, and the sheet reports it on the row that copies it.
// Contract: docs/AUTOMATION_V2_SCHEMA.md "Catalog loading".

import { isObject } from '../core/util/json';
import { loadCatalogSources, UNSUPPORTED_SOURCE, type SourceReport } from '../automation/catalog';
import { isAutomation } from '../automation/schema';
import { CatalogValidationError, type Diagnostic } from '../automation/diagnostics';
import type { CompendiumFile } from './compendium';

/**
 * How one explicit automation source was routed:
 * - `v2`: a block with `rules`, validated, runs in the automation runtime;
 * - `v1`: automation without `rules`, kept verbatim; it runs nowhere and is reported in `problems`;
 * - `invalid`: a block with `rules` that fails validation; it stays in the file, where the sheet's dispatch reports it on that
 * source and refuses to run it (see `problems`).
 */
export interface SourceRoute extends SourceReport {
  status: 'v2' | 'v1' | 'invalid';
  route: 'v2' | 'none';
}

/** A problem of the file: one invalid source (`path` its automation), or the envelope itself (no `name`). */
export interface CatalogProblem {
  path: string;
  entryId?: string;
  name?: string;
  /** Attributed to the served file: category, entry ID and name, JSON Pointer. */
  diagnostics: readonly Diagnostic[];
  /** One line per diagnostic, as `CatalogValidationError` prints them. */
  message: string;
}

export interface CompendiumLoad {
  /** The category file with each source's automation as it was served. */
  file: CompendiumFile;
  /** Every explicit automation source in document order. */
  sources: SourceRoute[];
  /** Invalid and unsupported sources and envelope problems. They never fail the rest of the file. */
  problems: CatalogProblem[];
}

interface Located { path: string; holder: Record<string, unknown>; top: boolean; name?: string; entryId?: string;
  /** The entry's own name and kind, which name a nested source's origin in its texts. */
  parent?: { name?: unknown; kind?: unknown } }

/** Explicit automation sources in document order: an entry, then its features and spells, depth first. */
function locate(entries: unknown[]): Located[] {
  const found: Located[] = [];
  const walk = (source: unknown, path: string, top: boolean, parent?: Record<string, unknown>): void => {
    if (!isObject(source)) return;
    if (source.automation !== undefined)
      found.push({ path: `${path}/automation`, holder: source, top,
        ...typeof source.name === 'string' && { name: source.name },
        ...top && typeof source.id === 'string' && { entryId: source.id },
        ...parent && { parent: { name: parent.name, kind: parent.kind } } });
    for (const key of ['features', 'spells'] as const) {
      const children = source[key];
      if (Array.isArray(children)) children.forEach((child, i) => walk(child, `${path}/${key}/${i}`, false, parent ?? source));
    }
  };
  entries.forEach((entry, i) => walk(entry, `/entries/${i}`, true));
  return found;
}

const LABEL = /\S/;
const validName = (name: unknown): name is string => typeof name === 'string' && name.length <= 240 && LABEL.test(name);

/** A real JSON Pointer for a diagnostic of the per-source catalog (`map` holds its source prefixes). */
function realPath(path: string, map: ReadonlyArray<[string, string]>): string {
  for (const [synthetic, real] of map) if (path === synthetic || path.startsWith(`${synthetic}/`)) return real + path.slice(synthetic.length);
  return path;
}

function attributed(diagnostics: readonly Diagnostic[], map: ReadonlyArray<[string, string]>, document: unknown): CatalogValidationError {
  return new CatalogValidationError(diagnostics.map(({ entryId: _id, entryName: _name, category: _category, ...diagnostic }): Diagnostic =>
    ({ ...diagnostic, path: realPath(diagnostic.path, map) })), document);
}

const problem = (error: CatalogValidationError, source?: Located): CatalogProblem => ({
  path: source?.path ?? error.diagnostics[0]?.path ?? '',
  ...source?.entryId !== undefined && { entryId: source.entryId }, ...source?.name !== undefined && { name: source.name },
  diagnostics: error.diagnostics, message: error.message,
});

/**
 * Loads one compendium category file; it never throws for invalid automation. A version-2 envelope is validated in full; any
 * other envelope has been checked by the host. In either, explicit sources with `rules` are validated each at its own position (catalog
 * templates only in a version-2 envelope), as on the host (`CatalogSources.validateV2Sources`). A source that fails validation
 * is reported in `problems` with the category, entry and JSON Pointer of the served file and runs nowhere (see `SourceRoute`),
 * while every other source loads; problems of the version-2 envelope itself are reported without failing its sources. The
 * input is not changed.
 */
export function loadCompendiumFile(input: unknown, category: string): CompendiumLoad {
  const file = structuredClone(isObject(input) ? input : { entries: [] }) as unknown as CompendiumFile & Record<string, unknown>;
  const problems: CatalogProblem[] = [];
  if (!isObject(input)) problems.push(problem(new CatalogValidationError([{ path: '', code: 'catalog', message: 'Expected a catalog object' }], input)));
  const entries: unknown[] = Array.isArray(file.entries) ? file.entries : [];
  const located = locate(entries);
  const routes: SourceRoute[] = located.map(({ path, name, entryId }) => ({ path, ...entryId !== undefined && { entryId },
    ...name !== undefined && { name }, status: 'v1', route: 'none' }));
  const v2Envelope = isObject(input) && input.version === 2;
  if (v2Envelope) {
    try {
      loadCatalogSources(input);
      routes.forEach(route => { route.status = 'v2'; route.route = 'v2'; });
      return { file, sources: routes, problems };
    } catch (error) {
      if (!(error instanceof CatalogValidationError)) throw error;
      // Envelope problems are reported; the sources are isolated below, each failing on its own.
      const own = error.diagnostics.filter(diagnostic => !located.some(source =>
        diagnostic.path === source.path || diagnostic.path.startsWith(`${source.path}/`)));
      if (own.length) problems.push(problem(new CatalogValidationError(own, input)));
    }
  }
  const catalogCategory = typeof file.category === 'string' ? file.category : category;
  const templates = v2Envelope && file.templates !== undefined ? { templates: file.templates } : {};
  const failures = new Map<Located, CatalogProblem>();
  let pending = located.filter(source => isAutomation(source.holder.automation));
  // Each source becomes its own synthetic entry (a nested source the only feature of one), so a malformed part of the real
  // entry cannot fail it. A source whose validation fails leaves the batch and the rest is loaded again, so one source never
  // fails another.
  while (pending.length) {
    const map: Array<[string, string]> = [];
    const synthetic = pending.map((source, i) => {
      const name = validName(source.name) ? source.name : 'source';
      const automation = structuredClone(source.holder.automation);
      map.push([source.top ? `/entries/${i}/automation` : `/entries/${i}/features/0/automation`, source.path]);
      const parent = source.parent;
      return source.top ? { id: `source-${i}`, name, automation, ...isObject(source.holder.feature) && { feature: source.holder.feature } }
        : { id: `source-${i}`, name: validName(parent?.name) ? parent.name : 'source',
          ...typeof parent?.kind === 'string' && { kind: parent.kind }, features: [{ name, automation }] };
    });
    try {
      loadCatalogSources({ format: 'dmmap-daggerheart', version: 2, category: catalogCategory, entries: synthetic, ...templates });
      break;
    } catch (error) {
      if (!(error instanceof CatalogValidationError)) throw error;
      const failed = new Map<number, Diagnostic[]>();
      for (const diagnostic of error.diagnostics) {
        const index = /^\/entries\/(\d+)(?:\/|$)/.exec(diagnostic.path);
        if (index) failed.set(Number(index[1]), [...failed.get(Number(index[1])) ?? [], diagnostic]);
      }
      // Without a source to blame (an unknown category, invalid templates), every remaining source fails with it.
      const blamed = failed.size ? [...failed] : pending.map((_, i): [number, Diagnostic[]] => [i, [...error.diagnostics]]);
      for (const [i, diagnostics] of blamed) failures.set(pending[i], problem(attributed(diagnostics, map, input), pending[i]));
      pending = pending.filter(source => !failures.has(source));
    }
  }
  for (const source of pending) Object.assign(routes[located.indexOf(source)], { status: 'v2', route: 'v2' });
  // Problems in document order, after the envelope's own: invalid rule blocks, then automation without rules.
  for (const source of located) {
    const route = routes[located.indexOf(source)];
    const failure = failures.get(source);
    if (failure) {
      route.status = 'invalid';
      problems.push(failure);
    } else if (route.status === 'v1') {
      problems.push(problem(new CatalogValidationError([{ path: source.path, code: 'v1-source', message: UNSUPPORTED_SOURCE,
        ...source.entryId !== undefined && { entryId: source.entryId }, ...source.name !== undefined && { entryName: source.name } }], input), source));
    }
  }
  return { file, sources: routes, problems };
}
