// Live browser catalog loader (automation v2 task R1). Every compendium category the sheet, the Mancer and the compendium
// read goes through `loadCompendiumFile`, which runs the mixed loader `loadCatalogSources` and routes each explicit
// automation source to exactly one interpreter: a source with `rules` runs in the v2 runtime (dispatch.ts, the D1
// surfaces and F1's commit path) and every other source stays verbatim on the v1 engine (engine.ts).
// Contract: docs/AUTOMATION_V2.md (task R), docs/AUTOMATION_V2_SCHEMA.md "Live catalog loading (R1)".

import { loadCatalogSources, automationKind, type LegacySource, type SourceReport } from '../automation-v2/catalog';
import { CatalogValidationError, isObject, type Diagnostic } from '../automation-v2/diagnostics';
import type { Automation as V2Automation } from '../automation-v2/schema';
import type { CompendiumFile } from './compendium';

/**
 * Whether the live loader converts v1 sources on load (R1 routing decision: no). The host has no v1 converter, so it
 * keeps running every v1 source as v1 (host reads, stored copies, host-owned actions) until its JSON is rewritten as v2
 * (task R3). Converting in the browser alone would run one source as v2 in the browser and as v1 on the host. The
 * maintained catalogs therefore go live as v2 when R3 rewrites them; until then only sources that are already v2 run
 * in the v2 runtime. `loadCompendiumFile(..., {convert: true})` applies the contract's on-load conversion (whole
 * entries only) for tests and for the later switch.
 */
export const LIVE_ON_LOAD_CONVERSION = false;

/**
 * How one explicit automation source was routed:
 * - `v2`: already a v2 block, validated, runs in the v2 runtime;
 * - `converted`: a v1 source converted on load (only with `convert`), runs in the v2 runtime;
 * - `legacy`: a v1 source that cannot convert (see `legacy`), runs verbatim on the v1 engine;
 * - `v1`: a v1 source that runs verbatim on the v1 engine because conversion is off, or because another source of the
 *   same entry cannot convert (an entry is v2 only when its whole entry converts, as the coverage test counts it).
 */
export interface SourceRoute extends Omit<SourceReport, 'status'> {
  status: 'v2' | 'converted' | 'legacy' | 'v1';
  route: 'v1' | 'v2';
}

export interface CompendiumLoad {
  /** The category file with each source's automation as it runs: v2 blocks, or the verbatim v1 automation. */
  file: CompendiumFile;
  /** Every explicit automation source in document order. */
  sources: SourceRoute[];
  /** v1 sources that could not convert (only with `convert`), with diagnostics and owning backlog tasks. */
  legacy: LegacySource[];
}

interface Located { path: string; holder: Record<string, unknown>; entry: number; top: boolean; name?: string; entryId?: string }

/** Explicit automation sources in `loadCatalogSources`' visit order: an entry, then its features and spells, depth first. */
function locate(entries: unknown[]): Located[] {
  const found: Located[] = [];
  const walk = (source: unknown, path: string, entry: number, top: boolean): void => {
    if (!isObject(source)) return;
    if (source.automation !== undefined)
      found.push({ path: `${path}/automation`, holder: source, entry, top,
        ...typeof source.name === 'string' && { name: source.name },
        ...top && typeof source.id === 'string' && { entryId: source.id } });
    for (const key of ['features', 'spells'] as const) {
      const children = source[key];
      if (Array.isArray(children)) children.forEach((child, i) => walk(child, `${path}/${key}/${i}`, entry, false));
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

function attributed(error: CatalogValidationError, map: ReadonlyArray<[string, string]>, document: unknown): CatalogValidationError {
  return new CatalogValidationError(error.diagnostics.map(({ entryId: _id, entryName: _name, category: _category, ...diagnostic }): Diagnostic =>
    ({ ...diagnostic, path: realPath(diagnostic.path, map) })), document);
}

/**
 * Loads one compendium category file through the mixed loader. A version-2 envelope is validated in full and may hold only
 * v2 sources (`loadCatalogSources`). Any other envelope is a version-1 envelope, which the host has already checked with its
 * historical v1 rules; as on the host (`CatalogSources.validateV2Sources`), only its explicit sources are passed to the
 * mixed loader, each at its own position and without catalog templates, so v1 metadata and entries keep loading exactly
 * as before. Invalid v2 sources throw a `CatalogValidationError` naming the category, entry and JSON Pointer; the file is
 * never returned partially. The input is not changed.
 */
export function loadCompendiumFile(input: unknown, category: string, options: { convert?: boolean } = {}): CompendiumLoad {
  if (!isObject(input)) throw new CatalogValidationError([{ path: '', code: 'catalog', message: 'Expected a catalog object' }], input);
  const file = structuredClone(input) as unknown as CompendiumFile & Record<string, unknown>;
  const entries: unknown[] = Array.isArray(file.entries) ? file.entries : [];
  const located = locate(entries);
  const convert = options.convert === true;
  if (input.version === 2) {
    const result = loadCatalogSources(input);
    return { file, sources: result.sources.map(source => ({ ...source, status: 'v2', route: 'v2' })), legacy: [] };
  }
  const included = located.filter(source => convert || automationKind(source.holder.automation) === 'v2');
  const routes: SourceRoute[] = located.map(({ path, name, entryId }) => ({ path, ...entryId !== undefined && { entryId },
    ...name !== undefined && { name }, status: 'v1', route: 'v1' }));
  if (!included.length) return { file, sources: routes, legacy: [] };
  const catalogCategory = typeof file.category === 'string' ? file.category : category;
  // Each source becomes its own synthetic entry (a nested source the only feature of one), so a malformed or unvalidated
  // v1 part of the real entry cannot fail it, while the converter still sees entry-level sources with their entry name.
  const map: Array<[string, string]> = [];
  const synthetic = included.map((source, i) => {
    const name = validName(source.name) ? source.name : 'source';
    const automation = structuredClone(source.holder.automation);
    map.push([source.top ? `/entries/${i}/automation` : `/entries/${i}/features/0/automation`, source.path]);
    return source.top ? { id: `source-${i}`, name, automation }
      : { id: `source-${i}`, name: 'source', features: [{ name, automation }] };
  });
  let result: ReturnType<typeof loadCatalogSources>;
  try {
    result = loadCatalogSources({ format: 'dmmap-daggerheart', version: 1, category: catalogCategory, entries: synthetic });
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw attributed(error, map, input);
  }
  const status = new Map(result.sources.map(source => [realPath(source.path, map), source.status]));
  const legacy = result.legacy.map(({ entryId: _synthetic, name: _name, ...source }): LegacySource => {
    const path = realPath(source.path, map);
    const real = located.find(item => item.path === path);
    return { ...source, path, ...real?.entryId !== undefined && { entryId: real.entryId }, ...real?.name !== undefined && { name: real.name },
      diagnostics: attributed(new CatalogValidationError(source.diagnostics), map, input).diagnostics };
  });
  // An entry is v2 only when every one of its sources converts; otherwise all of its v1 sources stay v1.
  const blocked = new Set(located.filter(source => status.get(source.path) === 'legacy').map(source => source.entry));
  const converted = result.catalog.entries;
  included.forEach((source, i) => {
    const kind = status.get(source.path);
    const route = routes[located.indexOf(source)];
    if (kind === 'v2') { route.status = 'v2'; route.route = 'v2'; return; }
    if (kind === 'legacy') { route.status = 'legacy'; return; }
    if (kind !== 'converted' || blocked.has(source.entry)) return;
    const holder = source.top ? converted[i] : converted[i].features![0];
    source.holder.automation = holder.automation as V2Automation;
    route.status = 'converted';
    route.route = 'v2';
  });
  return { file, sources: routes, legacy };
}
