// Automation v2 task R3: rewrites every converting maintained-catalog source in `dmmap-daggerheart/` as a v2
// `rules` block. Since task M2 a file whose sources are all v2 gets the version-2 envelope (else it stays version 1). Run from `web`:
//
//   npm run automation:rewrite-catalogs            rewrite the catalogs and the v1 archive
//   npm run automation:rewrite-catalogs -- --check exit 1 if either is out of date with the converter (no writes)
//
// The rewrite is a pure function of the v1 originals and the converter, so it is deterministic and idempotent and is
// meant to be rerun after every conversion merge:
// - The v1 original of every source it writes as v2 is kept in the archive
//   (`src/test/resources/daggerheart/automation-v2/catalog-v1-sources.json`). Each run first restores those originals,
//   then converts every entry again. An entry whose fields now all convert becomes v2; an entry held back or no longer
//   converting goes back to its archived v1 form; an already-rewritten entry is regenerated if the converter changed.
// - An entry converts only when the whole entry converts, exactly as `coverage.test.ts` counts it
//   (`loadCatalogSources({...file, entries: [entry]})` reports no legacy source). Every other entry stays byte-identical.
// - Only the text of each changed `automation` value is replaced (JSON.stringify with the file's one-space indentation,
//   at the key's indentation and with the file's line endings), so the diff stays reviewable.
// - A source that is v2 in the file without an archive record is hand-authored and never touched. To hand-edit a
//   rewritten entry's v2 block, delete its archive record in the same commit; the script then leaves it alone.
// - Task C1: each category is a folder with one file per entry. The rewrite works on the category's combined text (the entry
//   files' own texts, `catalogText`) and writes back only the entry files whose text changed (and `_category.json` when the
//   envelope version changes); archive and HELD_BACK keys keep the logical file name (`classes.json`).
// Tests use `restoreV1Catalog` to rebuild the pre-R3 v1 catalogs for v1/v2 parity.

import { readFileSync, writeFileSync, existsSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { loadCatalogSources } from './catalog';
import { applyChanges, catalogSources, changesFromCombinedText, combinedText, readCategoryFolder, type FileChange } from './catalog-folders';
import { isObject } from './diagnostics';
import { HOLD_BACK_RULES, holdBackRuleReason } from './hold-back';

export const CATALOG_DIRECTORY = fileURLToPath(new URL('../../../dmmap-daggerheart/', import.meta.url));
export const ARCHIVE_PATH = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/catalog-v1-sources.json', import.meta.url));

/**
 * Converting entries kept on v1 on purpose, keyed `file :: entry id`, each with its named reason. Removing a key here
 * makes the next run rewrite the entry; adding one makes the next run restore its archived v1 form.
 */
export const HELD_BACK: Readonly<Record<string, string>> = {
  // Task K7 released the Summoner subclass entries and Heavenly Aid (held by J0 and K1): the `summoner` class entry, which shares the
  // summoning circle pools they bind, converts now that its distributeHope does.
  // Task RD5 released Stance Fighter, the last entry held here: creation, level-up, the Demiplane import and the known-stance
  // dialog read the stance list of a v2 source (`stanceCatalog`, creation-declarations.ts).
};

/**
 * Converting entries that cannot run live as v2 yet, by what their v1 automation uses (`hold-back.ts`, shared with the
 * browser's on-load conversion of stored copies, task Q1).
 */
export { HOLD_BACK_RULES };

/** Why a converting entry stays v1, if it does: `HELD_BACK` by ID, then the first matching `HOLD_BACK_RULES` reason. */
export function holdBackReason(file: string, id: string, v1Entry: unknown): string | undefined {
  return HELD_BACK[`${file} :: ${id}`] ?? holdBackRuleReason(v1Entry);
}

type Json = null | boolean | number | string | Json[] | { [key: string]: Json };
/** Archived v1 automation per file, entry ID and source key inside the entry (`/automation`, `/features/name=Kick/automation`). */
export type ArchiveFile = Record<string, Record<string, Json>>;
export type Archive = Record<string, ArchiveFile>;

export interface FileRewrite {
  text: string;
  archive: ArchiveFile;
  /** Entry IDs whose sources the script writes as v2 (including unchanged reruns). */
  rewritten: string[];
  /** Converting entries held back by `HELD_BACK` or `HOLD_BACK_RULES`, as `id (reason)`. */
  held: string[];
}

const SOURCE = /^\/entries\/\d+((?:\/(?:features|spells)\/\d+)*)\/automation$/;

/** Byte spans of every explicit automation value, keyed by JSON Pointer. The input is valid JSON (parsed before). */
function automationSpans(text: string): Map<string, [number, number]> {
  const spans = new Map<string, [number, number]>();
  let at = 0;
  const ws = () => { while (at < text.length && /\s/.test(text[at])) at++; };
  const str = (): string => {
    const start = at++;
    while (text[at] !== '"') { if (text[at] === '\\') at++; at++; }
    at++;
    return JSON.parse(text.slice(start, at)) as string;
  };
  const escape = (key: string) => key.replace(/~/g, '~0').replace(/\//g, '~1');
  const value = (path: string): void => {
    ws();
    const start = at;
    if (text[at] === '{') {
      at++; ws();
      if (text[at] === '}') at++;
      else do { ws(); const key = str(); ws(); at++; value(`${path}/${escape(key)}`); ws(); } while (text[at++] === ',');
    } else if (text[at] === '[') {
      at++; ws();
      if (text[at] === ']') at++;
      else { let i = 0; do { value(`${path}/${i++}`); ws(); } while (text[at++] === ','); }
    } else if (text[at] === '"') str();
    else while (at < text.length && !/[\s,\]}]/.test(text[at])) at++;
    if (SOURCE.test(path)) spans.set(path, [start, at]);
  };
  value('');
  return spans;
}

/** Pointers of the explicit automation sources of one entry, relative to the entry (entry first, then features/spells). */
function entrySources(entry: unknown): string[] {
  const found: string[] = [];
  const walk = (source: unknown, path: string) => {
    if (!isObject(source)) return;
    if (source.automation !== undefined) found.push(`${path}/automation`);
    for (const key of ['features', 'spells'] as const)
      if (Array.isArray(source[key])) (source[key] as unknown[]).forEach((child, i) => walk(child, `${path}/${key}/${i}`));
  };
  walk(entry, '');
  return found;
}

function holderAt(entry: Record<string, unknown>, pointer: string): Record<string, unknown> | undefined {
  let node: unknown = entry;
  for (const part of pointer.split('/').slice(1, -1)) node = isObject(node) || Array.isArray(node) ? (node as Record<string, unknown>)[part] : undefined;
  return isObject(node) ? node : undefined;
}

const hasRules = (automation: unknown) => isObject(automation) && Object.hasOwn(automation, 'rules');
const canonical = (value: unknown): string => JSON.stringify(value);

const escape = (text: string) => text.replace(/~/g, '~0').replace(/\//g, '~1');
const unescape = (text: string) => text.replace(/~1/g, '/').replace(/~0/g, '~');
/** A nested source's stable identity among its siblings: its `_catalogFeatureId`, else its name. */
const identityOf = (source: unknown): string | undefined => !isObject(source) ? undefined
  : typeof source._catalogFeatureId === 'string' ? `id=${source._catalogFeatureId}`
    : typeof source.name === 'string' ? `name=${source.name}` : undefined;
const matchesIdentity = (source: unknown, identity: string) => identityOf(source) === identity
  || identity.startsWith('name=') && isObject(source) && source.name === identity.slice(5);

/**
 * The archive key of a source: its positional pointer inside the entry with each feature/spell index replaced by that
 * source's stable identity (`/features/name=Strange Patterns/automation`), so reordering or inserting features never
 * moves a record to another source. Throws when siblings share the identity.
 */
function archiveKey(entry: Record<string, unknown>, pointer: string, where: string): string {
  const parts = pointer.split('/').slice(1);
  let node: unknown = entry;
  const out: string[] = [];
  for (let i = 0; i < parts.length; i++) {
    const part = parts[i];
    if ((parts[i - 1] === 'features' || parts[i - 1] === 'spells') && Array.isArray(node)) {
      const child = node[Number(part)];
      const identity = identityOf(child);
      if (!identity || node.filter(sibling => matchesIdentity(sibling, identity)).length !== 1)
        throw new Error(`${where}: the source at ${pointer} has no unique name or _catalogFeatureId among its siblings, so the v1 archive cannot key it`);
      out.push(escape(identity));
      node = child;
    } else {
      out.push(part);
      node = isObject(node) ? node[part] : undefined;
    }
  }
  return `/${out.join('/')}`;
}

/** The holder an archive key names, or an error naming the record when no single source matches it. */
function holderByKey(entry: Record<string, unknown>, key: string, where: string): Record<string, unknown> {
  const parts = key.split('/').slice(1, -1);
  let node: unknown = entry;
  for (let i = 0; i < parts.length; i++) {
    const part = unescape(parts[i]);
    if ((parts[i - 1] === 'features' || parts[i - 1] === 'spells') && Array.isArray(node)) {
      const found = node.filter(child => matchesIdentity(child, part));
      if (found.length !== 1)
        throw new Error(`${where}: the v1 archive record ${key} matches ${found.length ? 'several sources' : 'no source'} of the entry; `
          + 'rename it back, or update or delete the record in catalog-v1-sources.json');
      node = found[0];
    } else node = isObject(node) ? node[part] : undefined;
  }
  if (!isObject(node)) throw new Error(`${where}: the v1 archive record ${key} matches no source of the entry`);
  return node;
}

/** The entry with every archived v1 original put back where the file now holds the script's v2 block. */
function restoredEntry(entry: Record<string, unknown>, archived: Record<string, Json> | undefined, where: string): Record<string, unknown> {
  const restored = structuredClone(entry);
  for (const [key, automation] of Object.entries(archived ?? {})) {
    const holder = holderByKey(restored, key, where);
    if (hasRules(holder.automation)) holder.automation = structuredClone(automation);
  }
  return restored;
}

/**
 * The parsed catalog with archived v1 originals restored: the maintained catalog as it was before R3 (and later reruns), in a
 * version-1 envelope (the only one that may hold v1 sources).
 */
export function restoreV1Catalog<T extends { entries?: unknown[] }>(catalog: T, archive: ArchiveFile | undefined): T {
  const result = structuredClone(catalog);
  if (archive && Object.keys(archive).length && (result as { version?: unknown }).version === 2) (result as { version?: unknown }).version = 1;
  if (!archive || !Array.isArray(result.entries)) return result;
  result.entries = result.entries.map(entry => isObject(entry) && typeof entry.id === 'string' && archive[entry.id]
    ? restoredEntry(entry, archive[entry.id], `entry "${entry.id}"`) : entry);
  return result;
}

function serialize(value: unknown, indent: string, eol: string): string {
  return JSON.stringify(value, null, 1).split('\n').map((line, i) => (i ? indent + line : line)).join(eol);
}

/**
 * The file text with its envelope `version` set (task M2): 2 once every explicit source of the file is a v2 block, else 1 (a
 * version-2 envelope cannot hold a v1 source). Only the envelope's own `"version"` member before `"entries"` is replaced.
 */
function withEnvelopeVersion(text: string, version: 1 | 2): string {
  const entries = text.indexOf('"entries"');
  const head = entries < 0 ? text : text.slice(0, entries);
  const replaced = head.replace(/("version"\s*:\s*)[12]\b/, `$1${version}`);
  return replaced + text.slice(head.length);
}

/** Rewrites one catalog file's text; `previous` is the file's archive section from the last run. Pure. */
export function rewriteCatalogText(file: string, text: string, previous: ArchiveFile = {}): FileRewrite {
  const raw = JSON.parse(text) as Record<string, unknown>;
  if (raw.version !== 1 && raw.version !== 2) return { text, archive: previous, rewritten: [], held: [] };
  // Each entry is converted from its v1 original, which only a version-1 envelope may hold.
  const v1Envelope = { ...raw, version: 1 };
  const entries = Array.isArray(raw.entries) ? raw.entries : [];
  const ids = new Set<string>();
  const archive: ArchiveFile = {};
  const rewritten: string[] = [];
  const held: string[] = [];
  const replacements: Array<{ pointer: string; automation: unknown }> = [];
  let allV2 = true;
  entries.forEach((entry, index) => {
    if (!isObject(entry) || !JSON.stringify(entry).includes('"automation"')) return;
    const id = typeof entry.id === 'string' ? entry.id : undefined;
    if (id !== undefined && ids.has(id)) throw new Error(`${file}: duplicate entry ID "${id}"; the archive keys entries by ID`);
    if (id !== undefined) ids.add(id);
    const archived = id !== undefined ? previous[id] : undefined;
    const original = restoredEntry(entry, archived, `${file} entry "${id}"`);
    const target = structuredClone(original);
    const sources = entrySources(original);
    const v1 = sources.filter(pointer => !hasRules(holderAt(original, pointer)!.automation));
    const holdReason = id !== undefined ? holdBackReason(file, id, original) : undefined;
    let converts = false;
    if (v1.length && id !== undefined) {
      const { catalog, legacy } = loadCatalogSources({ ...v1Envelope, entries: [original] });
      if (!legacy.length) {
        if (holdReason) held.push(`${id} (${holdReason})`);
        else {
          converts = true;
          for (const pointer of v1) holderAt(target, pointer)!.automation = holderAt(catalog.entries[0] as unknown as Record<string, unknown>, pointer)!.automation;
        }
      }
    }
    if (converts) {
      rewritten.push(id!);
      archive[id!] = Object.fromEntries(v1.map(pointer =>
        [archiveKey(original, pointer, `${file} entry "${id}"`), holderAt(original, pointer)!.automation as Json]));
    }
    for (const pointer of sources) {
      const next = holderAt(target, pointer)!.automation;
      if (!hasRules(next)) allV2 = false;
      if (canonical(next) !== canonical(holderAt(entry, pointer)?.automation))
        replacements.push({ pointer: `/entries/${index}${pointer}`, automation: next });
    }
  });
  const version = allV2 ? 2 : 1;
  const rewrittenText = replacements.length ? replaceAutomationTexts(text, replacements) : text;
  return { text: raw.version === version ? rewrittenText : withEnvelopeVersion(rewrittenText, version), archive, rewritten, held };
}

/**
 * Replaces the text of the named explicit automation values (`/entries/<i>[/features|spells/<j>...]/automation`) of a catalog
 * file and leaves every other byte as it is (also used by the one-time data migration, data-migration.ts). Pure.
 */
export function replaceAutomationTexts(text: string, replacements: ReadonlyArray<{ pointer: string; automation: unknown }>): string {
  const eol = text.includes('\r\n') ? '\r\n' : '\n';
  const spans = automationSpans(text);
  for (const { pointer } of replacements) if (!spans.has(pointer)) throw new Error(`No automation value at ${pointer}`);
  let result = text;
  // Splice from the end so earlier spans stay valid.
  for (const { pointer, automation } of [...replacements].sort((a, b) => spans.get(b.pointer)![0] - spans.get(a.pointer)![0])) {
    const [start, end] = spans.get(pointer)!;
    const lineStart = result.lastIndexOf('\n', start - 1) + 1;
    const indent = /^[ \t]*/.exec(result.slice(lineStart, start))![0];
    result = result.slice(0, start) + serialize(automation, indent, eol) + result.slice(end);
  }
  return result;
}

/**
 * The maintained categories by their logical file names (`classes.json`), the keys of the archive and of `HELD_BACK`. Since task
 * C1 each is a folder with one file per entry (catalog-folders.ts).
 */
export function catalogFiles(): string[] {
  return catalogSources(CATALOG_DIRECTORY).map(source => `${source.category}.json`);
}

/**
 * A maintained category as one text: its folder's combined text (`combinedText`: the entry files' own texts in order), or an old
 * single file's text. The rewrite edits this text and writes back only the entry files whose text changed.
 */
export function catalogText(file: string): string {
  const source = catalogSources(CATALOG_DIRECTORY).find(item => `${item.category}.json` === file);
  if (!source) throw new Error(`No maintained catalog ${file}`);
  return source.kind === 'folder' ? combinedText(readCategoryFolder(source.path, source.category)) : readFileSync(source.path, 'utf8');
}

export function readArchive(): Archive {
  if (!existsSync(ARCHIVE_PATH)) return {};
  const parsed = JSON.parse(readFileSync(ARCHIVE_PATH, 'utf8')) as { files?: Archive };
  return parsed.files ?? {};
}

const sorted = (value: Json): Json => Array.isArray(value) ? value
  : isObject(value) ? Object.fromEntries(Object.keys(value).sort().map(key => [key, (value as Record<string, Json>)[key]])) : value;

export function renderArchive(archive: Archive): string {
  const files = Object.fromEntries(Object.keys(archive).sort().filter(file => Object.keys(archive[file]).length)
    .map(file => [file, sorted(archive[file] as unknown as Json)]));
  return `${JSON.stringify({
    format: 'dmmap-daggerheart-v1-sources',
    note: 'Generated by `npm run automation:rewrite-catalogs` in `web` (web/src/automation-v2/rewrite-catalogs.ts). The v1 original of every maintained-catalog automation source the script rewrote as v2, per file, entry ID and source (nested sources by _catalogFeatureId or name, never by position). The script regenerates each rewritten source from its record: to change a rewritten entry\'s mechanics, edit its record here and rerun the script, or delete the record (the v2 block in the catalog is then maintained by hand). See docs/DAGGERHEART_DATA.md.',
    files,
  }, null, 1)}\n`;
}

export interface RewriteResult {
  /** Per category: its text before and after (`catalogText`) and the files to write (entry files, `_category.json`). */
  files: Array<{ file: string; before: string; after: string; rewritten: string[]; held: string[]; sources: number; changes: FileChange[] }>;
  archiveBefore: string;
  archiveAfter: string;
}

export function planRewrite(): RewriteResult {
  const previous = readArchive();
  const archive: Archive = {};
  const files = catalogSources(CATALOG_DIRECTORY).map(source => {
    const file = `${source.category}.json`;
    const folder = source.kind === 'folder' ? readCategoryFolder(source.path, source.category) : undefined;
    const before = folder ? combinedText(folder) : readFileSync(source.path, 'utf8');
    const result = rewriteCatalogText(file, before, previous[file]);
    archive[file] = result.archive;
    const sources = Object.values(result.archive).reduce((count, entry) => count + Object.keys(entry).length, 0);
    const changes: FileChange[] = result.text === before ? [] : folder ? changesFromCombinedText(folder, result.text)
      : [{ path: source.path, before, after: result.text }];
    return { file, before, after: result.text, rewritten: result.rewritten, held: result.held, sources, changes };
  });
  const archiveBefore = existsSync(ARCHIVE_PATH) ? readFileSync(ARCHIVE_PATH, 'utf8') : '';
  const archiveAfter = renderArchive(archive);
  return { files, archiveBefore, archiveAfter };
}

/** Line endings are a checkout detail (core.autocrlf), not a difference. */
export const sameText = (a: string, b: string) => a.replace(/\r\n/g, '\n') === b.replace(/\r\n/g, '\n');

/** Command line entry point (`rewrite-catalogs-cli.ts`); returns the exit code. */
export function main(argv: string[]): number {
  const check = argv.includes('--check');
  const plan = planRewrite();
  let stale = 0;
  for (const item of plan.files) {
    const changed = item.before !== item.after;
    if (changed) stale++;
    console.log(`${item.file}: ${item.rewritten.length} entries / ${item.sources} sources as v2${changed ? (check ? ' (OUT OF DATE)' : ' (rewritten)') : ''}`);
    for (const held of item.held) console.log(`  held back: ${held}`);
    for (const change of item.changes) console.log(`  ${check ? 'out of date' : 'writes'}: ${change.path}`);
    if (changed && !check) applyChanges(item.changes);
  }
  const archiveChanged = !sameText(plan.archiveBefore, plan.archiveAfter);
  if (archiveChanged) {
    stale++;
    console.log(`${ARCHIVE_PATH}: ${check ? 'OUT OF DATE' : 'rewritten'}`);
    if (!check) writeFileSync(ARCHIVE_PATH, plan.archiveAfter);
  }
  const total = plan.files.reduce((count, item) => count + item.rewritten.length, 0);
  console.log(`${total} entries written as v2.`);
  if (check && stale) {
    console.error('The maintained catalogs are out of date with the converter. Run `npm run automation:rewrite-catalogs` in `web` and commit the result.');
    return 1;
  }
  return 0;
}

