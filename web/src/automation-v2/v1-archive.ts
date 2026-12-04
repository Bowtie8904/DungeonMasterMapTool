// Test support: the v1 archive (`src/test/resources/daggerheart/automation-v2/catalog-v1-sources.json`), the v1 originals of the
// maintained-catalog automation sources that task R3 converted to v2. The catalog files are the source of truth (user decision
// 2026-12-04): nothing regenerates them from this archive any more, and the archive is frozen as a test fixture for
// - the v1 engine and v1/v2 parity tests, which read the pre-R3 v1 catalogs (`restoreV1Catalog`, catalog-fixtures.ts `v1Catalog`);
// - the converter's regression snapshot (`archiveConversions`, v1-archive.test.ts): converting every archived v1 source still gives
//   the v2 block recorded in `catalog-v1-conversions.json`.
// The host side reads the same archive (src/test/java/dmmt/online/V1Catalogs.java).

import { existsSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { loadCatalogSources } from './catalog';
import { CATALOG_DIRECTORY, catalogSources, readCatalog } from './catalog-folders';
import { isObject } from './diagnostics';

export const ARCHIVE_PATH = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/catalog-v1-sources.json', import.meta.url));
export const CONVERSIONS_PATH = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/catalog-v1-conversions.json', import.meta.url));

export type Json = null | boolean | number | string | Json[] | { [key: string]: Json };
/** Archived v1 automation per entry ID and source key inside the entry (`/automation`, `/features/name=Kick/automation`). */
export type ArchiveFile = Record<string, Record<string, Json>>;
/** Per logical catalog file name (`classes.json`). */
export type Archive = Record<string, ArchiveFile>;

const hasRules = (automation: unknown) => isObject(automation) && Object.hasOwn(automation, 'rules');
const unescape = (text: string) => text.replace(/~1/g, '/').replace(/~0/g, '~');
/** A nested source's stable identity among its siblings: its `_catalogFeatureId`, else its name. */
const identityOf = (source: unknown): string | undefined => !isObject(source) ? undefined
  : typeof source._catalogFeatureId === 'string' ? `id=${source._catalogFeatureId}`
    : typeof source.name === 'string' ? `name=${source.name}` : undefined;
const matchesIdentity = (source: unknown, identity: string) => identityOf(source) === identity
  || identity.startsWith('name=') && isObject(source) && source.name === identity.slice(5);

/**
 * The holder an archive key names (nested sources by `_catalogFeatureId` or name, never by position), or undefined when no single
 * source of the entry matches it (the DM renamed or removed it in the catalog editor).
 */
export function holderByKey(entry: Record<string, unknown>, key: string): Record<string, unknown> | undefined {
  const parts = key.split('/').slice(1, -1);
  let node: unknown = entry;
  for (let i = 0; i < parts.length; i++) {
    const part = unescape(parts[i]);
    if ((parts[i - 1] === 'features' || parts[i - 1] === 'spells') && Array.isArray(node)) {
      const found = node.filter(child => matchesIdentity(child, part));
      if (found.length !== 1) return undefined;
      node = found[0];
    } else node = isObject(node) ? node[part] : undefined;
  }
  return isObject(node) ? node : undefined;
}

/**
 * The parsed catalog with archived v1 originals restored where the file holds a v2 block: the maintained catalog as it was before
 * R3, in a version-1 envelope (the only one that may hold v1 sources). A source without a record (one the DM automated in the
 * editor, such as A Soldier's Bond) keeps its v2 block; a record whose source no longer exists is skipped.
 */
export function restoreV1Catalog<T extends { entries?: unknown[] }>(catalog: T, archive: ArchiveFile | undefined): T {
  const result = structuredClone(catalog);
  if (archive && Object.keys(archive).length && (result as { version?: unknown }).version === 2) (result as { version?: unknown }).version = 1;
  if (!archive || !Array.isArray(result.entries)) return result;
  for (const entry of result.entries) {
    if (!isObject(entry) || typeof entry.id !== 'string' || !archive[entry.id]) continue;
    for (const [key, automation] of Object.entries(archive[entry.id])) {
      const holder = holderByKey(entry, key);
      if (holder && hasRules(holder.automation)) holder.automation = structuredClone(automation);
    }
  }
  return result;
}

/** The maintained categories by their logical file names (`classes.json`), the keys of the archive. */
export function catalogFiles(): string[] {
  return catalogSources(CATALOG_DIRECTORY).map(source => `${source.category}.json`);
}

export function readArchive(): Archive {
  if (!existsSync(ARCHIVE_PATH)) return {};
  const parsed = JSON.parse(readFileSync(ARCHIVE_PATH, 'utf8')) as { files?: Archive };
  return parsed.files ?? {};
}

export interface ArchiveConversions {
  /** The converter's v2 block per file, entry ID and archive key. */
  files: Record<string, ArchiveFile>;
  /** Records not converted: `file :: id :: key (reason)`. */
  skipped: string[];
}

/**
 * Converts every archived v1 source with the live converter (the loader's conversion of a whole entry, as task R3 did), in the
 * context of its entry as the maintained catalog now holds it. A record whose source no longer exists is skipped and named.
 */
export function archiveConversions(archive: Archive = readArchive()): ArchiveConversions {
  const files: Record<string, ArchiveFile> = {};
  const skipped: string[] = [];
  for (const file of Object.keys(archive).sort()) {
    const live = readCatalog(CATALOG_DIRECTORY, file.slice(0, -5)) as { entries?: unknown[] } & Record<string, unknown>;
    const entries = new Map((live.entries ?? []).filter(isObject).map(entry => [String(entry.id), entry]));
    for (const [id, records] of Object.entries(archive[file]).sort(([a], [b]) => a.localeCompare(b))) {
      const entry = entries.get(id);
      if (!entry) { skipped.push(...Object.keys(records).map(key => `${file} :: ${id} :: ${key} (no such entry)`)); continue; }
      const original = structuredClone(entry);
      const placed: string[] = [];
      for (const [key, automation] of Object.entries(records)) {
        const holder = holderByKey(original, key);
        if (!holder) { skipped.push(`${file} :: ${id} :: ${key} (no such source)`); continue; }
        holder.automation = structuredClone(automation);
        placed.push(key);
      }
      if (!placed.length) continue;
      const { catalog, legacy } = loadCatalogSources({ ...live, version: 1, entries: [original] });
      if (legacy.length) {
        skipped.push(...placed.map(key => `${file} :: ${id} :: ${key} (does not convert: ${legacy.flatMap(source => source.diagnostics)[0]?.message ?? 'legacy'})`));
        continue;
      }
      const converted = catalog.entries[0] as unknown as Record<string, unknown>;
      (files[file] ??= {})[id] = Object.fromEntries(placed.map(key => [key, holderByKey(converted, key)!.automation as Json]));
    }
  }
  return { files, skipped };
}

/** The converter snapshot file's text (one-space JSON with a final line break). */
export function renderConversions(files: Record<string, ArchiveFile>): string {
  return `${JSON.stringify({
    format: 'dmmap-daggerheart-v1-conversions',
    note: 'The converter\'s v2 block for every archived v1 source of catalog-v1-sources.json, per file, entry ID and source. Written by web/src/automation-v2/v1-archive.test.ts (V1_CONVERSIONS_OUT=1) and asserted there: a converter change that changes one is a visible change. The maintained catalogs are the source of truth and are never regenerated from this (user decision 2026-12-04).',
    files,
  }, null, 1)}\n`;
}

export function readConversions(): Record<string, ArchiveFile> {
  return (JSON.parse(readFileSync(CONVERSIONS_PATH, 'utf8')) as { files: Record<string, ArchiveFile> }).files;
}
