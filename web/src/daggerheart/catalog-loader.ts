// Live browser catalog loader (automation v2 tasks R1 and M2). Every compendium category the sheet, the Mancer and the
// compendium read goes through `loadCompendiumFile`, which runs the mixed loader `loadCatalogSources`: a source with `rules`
// runs in the v2 runtime (dispatch.ts, the D1 surfaces and F1's commit path), and a v1 source of an external or old catalog
// is converted on load (whole entries only). There is no v1 interpreter: a v1 source that cannot convert runs nowhere. It
// stays verbatim in the served file (no data is dropped), is reported in `problems`, and the sheet reports it on the row
// that copies it (v2 dispatch, `sheetSources`).
// Contract: docs/AUTOMATION_V2.md (tasks R and M), docs/AUTOMATION_V2_SCHEMA.md "Live catalog loading (R1)".

import { loadCatalogSources, automationKind, type LegacySource, type SourceReport } from '../automation-v2/catalog';
import { CatalogValidationError, isObject, type Diagnostic } from '../automation-v2/diagnostics';
import type { Automation as V2Automation } from '../automation-v2/schema';
import type { CompendiumFile } from './compendium';

/**
 * How one explicit automation source was routed:
 * - `v2`: already a v2 block, validated, runs in the v2 runtime;
 * - `converted`: a v1 source converted on load, runs in the v2 runtime;
 * - `legacy`: a v1 source that cannot convert (see `legacy` and `problems`): kept verbatim, runs nowhere;
 * - `v1`: a v1 source kept verbatim because conversion was turned off (`convert: false`: the DM's served catalogs, task M5) or because another
 *   source of the same entry cannot convert (an entry is v2 only when its whole entry converts, as the coverage test counts
 *   it); it runs nowhere and is reported in `problems`;
 * - `invalid`: runs nowhere (see `problems`). An invalid v2 block stays in the file, where the sheet's v2 dispatch reports it
 *   on that source and refuses to run it; a v1 source in a version-2 envelope loses its automation.
 */
export interface SourceRoute extends Omit<SourceReport, 'status'> {
  status: 'v2' | 'converted' | 'legacy' | 'v1' | 'invalid';
  route: 'v2' | 'none';
}

/**
 * Task M5: the `v1-source` message of a v1 source of a catalog the host serves (loaded with `convert: false`). The host runs only
 * the catalog's own copy, so a v1 entry there fails on the host (SourceAutomation.requireCurrent); the browser does not convert it
 * on load either, so both sides agree that it does not run until the DM converts the catalog once with the data migration.
 */
export const V1_CATALOG_SOURCE = 'Version-1 automation in the DM\'s catalog; it does not run on the host or in the browser. '
  + 'The DM converts it once with npm run automation:migrate-data (docs/DAGGERHEART_DATA.md, "Migrating your data to v2")';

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
  /** The category file with each source's automation as it runs: v2 blocks, or the verbatim v1 automation. */
  file: CompendiumFile;
  /** Every explicit automation source in document order. */
  sources: SourceRoute[];
  /** v1 sources that could not convert, with diagnostics and owning backlog tasks. */
  legacy: LegacySource[];
  /** Invalid sources and envelope problems. They never fail the rest of the file. */
  problems: CatalogProblem[];
}

interface Located { path: string; holder: Record<string, unknown>; entry: number; top: boolean; name?: string; entryId?: string;
  /** Task TX3a: the entry's own name and kind, which name a nested source's origin in its filled texts (`catalogTextNames`). */
  parent?: { name?: unknown; kind?: unknown } }

/** Explicit automation sources in `loadCatalogSources`' visit order: an entry, then its features and spells, depth first. */
function locate(entries: unknown[]): Located[] {
  const found: Located[] = [];
  const walk = (source: unknown, path: string, entry: number, top: boolean, parent?: Record<string, unknown>): void => {
    if (!isObject(source)) return;
    if (source.automation !== undefined)
      found.push({ path: `${path}/automation`, holder: source, entry, top,
        ...typeof source.name === 'string' && { name: source.name },
        ...top && typeof source.id === 'string' && { entryId: source.id },
        ...parent && { parent: { name: parent.name, kind: parent.kind } } });
    for (const key of ['features', 'spells'] as const) {
      const children = source[key];
      if (Array.isArray(children)) children.forEach((child, i) => walk(child, `${path}/${key}/${i}`, entry, false, parent ?? source));
    }
  };
  entries.forEach((entry, i) => walk(entry, `/entries/${i}`, i, true));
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
 * Loads one compendium category file through the mixed loader; it never throws for invalid automation. A version-2 envelope
 * is validated in full; any other envelope is a version-1 envelope, which the host has already checked with its historical
 * v1 rules. In either, explicit sources are passed to the mixed loader each at its own position (catalog templates only in
 * a version-2 envelope), as on the host (`CatalogSources.validateV2Sources`), so v1 metadata and entries keep loading
 * exactly as before. v1 sources are converted on load (`convert`, on unless a test turns it off); one that cannot convert, or
 * whose entry has another source that cannot, runs nowhere and is reported in `problems`. A source that fails validation is
 * reported in `problems` with the category, entry and JSON Pointer of the served file and runs nowhere (see `SourceRoute`),
 * while every other source loads; problems of the version-2 envelope itself are reported without failing its sources. The
 * input is not changed.
 */
export function loadCompendiumFile(input: unknown, category: string, options: { convert?: boolean } = {}): CompendiumLoad {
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
      return { file, sources: routes, legacy: [], problems };
    } catch (error) {
      if (!(error instanceof CatalogValidationError)) throw error;
      // Envelope problems are reported; the sources are isolated below, each failing on its own.
      const own = error.diagnostics.filter(diagnostic => !located.some(source =>
        diagnostic.path === source.path || diagnostic.path.startsWith(`${source.path}/`)));
      if (own.length) problems.push(problem(new CatalogValidationError(own, input)));
    }
  }
  const convert = options.convert !== false || v2Envelope;
  const catalogCategory = typeof file.category === 'string' ? file.category : category;
  const templates = v2Envelope && file.templates !== undefined ? { templates: file.templates } : {};
  const invalid = new Set<Located>();
  const failures = new Map<Located, CatalogProblem>();
  let pending = located.filter(source => convert || automationKind(source.holder.automation) === 'v2');
  let result: ReturnType<typeof loadCatalogSources> | undefined;
  let map: Array<[string, string]> = [];
  // Each source becomes its own synthetic entry (a nested source the only feature of one), so a malformed or unvalidated
  // v1 part of the real entry cannot fail it, while the converter still sees entry-level sources with their entry name.
  // A source whose validation fails leaves the batch and the rest is loaded again, so one source never fails another.
  while (pending.length) {
    map = [];
    const synthetic = pending.map((source, i) => {
      const name = validName(source.name) ? source.name : 'source';
      const automation = structuredClone(source.holder.automation);
      map.push([source.top ? `/entries/${i}/automation` : `/entries/${i}/features/0/automation`, source.path]);
      // A nested source keeps its entry's name and kind, which name its origin in the texts the conversion fills (task TX3a).
      const parent = source.parent;
      // A weapon's feature names its passive roll modifiers' breakdown line (task TX3a).
      return source.top ? { id: `source-${i}`, name, automation, ...isObject(source.holder.feature) && { feature: source.holder.feature } }
        : { id: `source-${i}`, name: validName(parent?.name) ? parent.name : 'source',
          ...typeof parent?.kind === 'string' && { kind: parent.kind }, features: [{ name, automation }] };
    });
    try {
      result = loadCatalogSources({ format: 'dmmap-daggerheart', version: v2Envelope ? 2 : 1, category: catalogCategory,
        entries: synthetic, ...templates });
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
      for (const [i, diagnostics] of blamed) {
        invalid.add(pending[i]);
        failures.set(pending[i], problem(attributed(diagnostics, map, input), pending[i]));
      }
      pending = pending.filter(source => !invalid.has(source));
      result = undefined;
    }
  }
  const status = new Map(result?.sources.map(source => [realPath(source.path, map), source.status]) ?? []);
  const legacy = (result?.legacy ?? []).map(({ entryId: _synthetic, name: _name, ...source }): LegacySource => {
    const path = realPath(source.path, map);
    const real = located.find(item => item.path === path);
    return { ...source, path, ...real?.entryId !== undefined && { entryId: real.entryId }, ...real?.name !== undefined && { name: real.name },
      diagnostics: attributed(source.diagnostics, map, input).diagnostics };
  });
  /** Validation diagnostics of v1 sources whose conversion failed: unconvertible, reported with the other v1 sources below. */
  const unconverted = new Map<Located, readonly Diagnostic[]>();
  for (const source of invalid) {
    const route = routes[located.indexOf(source)];
    if (!v2Envelope && automationKind(source.holder.automation) === 'v1') {
      route.status = 'legacy';
      unconverted.set(source, failures.get(source)!.diagnostics);
      failures.delete(source);
      continue;
    }
    route.status = 'invalid';
    if (automationKind(source.holder.automation) === 'v1') delete source.holder.automation;
  }
  // Sources fail across retries in any order; report them in document order after the envelope's own problems.
  problems.push(...located.flatMap(source => failures.has(source) ? [failures.get(source)!] : []));
  // An entry is v2 only when every one of its sources converts; otherwise all of its v1 sources stay verbatim and run nowhere.
  const blocked = new Set(located.filter(source => status.get(source.path) === 'legacy' || routes[located.indexOf(source)].status === 'legacy')
    .map(source => source.entry));
  pending.forEach((source, i) => {
    const kind = status.get(source.path);
    const route = routes[located.indexOf(source)];
    if (kind === 'v2') { route.status = 'v2'; route.route = 'v2'; return; }
    if (kind === 'legacy') { route.status = 'legacy'; return; }
    if (kind !== 'converted' || blocked.has(source.entry)) return;
    const converted = result!.catalog.entries[i];
    source.holder.automation = (source.top ? converted : converted.features![0]).automation as V2Automation;
    route.status = 'converted';
    route.route = 'v2';
  });
  // Task M2: there is no v1 interpreter, so every v1 source left verbatim is a visible problem (in document order, after the
  // envelope's and the invalid sources'): its own conversion diagnostics, or why its entry stayed unconverted.
  const reasons = new Map<string, readonly Diagnostic[]>(legacy.map(source => [source.path, source.diagnostics]));
  for (const source of located) {
    const route = routes[located.indexOf(source)];
    if (route.status !== 'legacy' && route.status !== 'v1') continue;
    const own = reasons.get(source.path) ?? unconverted.get(source);
    const message = route.status === 'legacy' ? 'Version-1 automation that cannot convert to v2; it does not run'
      : convert ? 'Version-1 automation of an entry with another source that cannot convert to v2; it does not run'
        : V1_CATALOG_SOURCE;
    const diagnostics: Diagnostic[] = [{ path: source.path, code: 'v1-source', message,
      ...source.entryId !== undefined && { entryId: source.entryId }, ...source.name !== undefined && { entryName: source.name } },
      ...own ?? []];
    problems.push(problem(new CatalogValidationError(diagnostics, input), source));
  }
  return { file, sources: routes, legacy, problems };
}
