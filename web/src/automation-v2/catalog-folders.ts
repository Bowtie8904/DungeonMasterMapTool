// Catalog folder layout (task C1, user request 2026-12-03): one folder per category, one file per entry.
//
//   <catalog root>/<category>/_category.json   optional: the envelope fields (format, version, category, label, ...) and
//                                              `order`, the entry file names (without .json) in combined-list order
//   <catalog root>/<category>/<stem>.json      one entry object; <stem> is derived from the entry id (`entryStem`)
//
// The host (CatalogFolders.java) reads a folder once, caches it and serves the category as one combined envelope
// ({...envelope fields, entries}), exactly the format the single `<category>.json` file had. This module is the Node side
// used by the tooling (migrate-data, the split command) and by the tests. The naming and order rules are
// shared with the host and pinned by `src/test/resources/daggerheart/catalog-entry-file-names.json`.
//
// Order: the stems listed in `order` that exist, in that order (a stem listed twice counts once, a missing one is ignored),
// then every unlisted entry file by its name (case-insensitive, then exact), so a copied file shows up at the end.
// A folder and an old single file of the same category: the folder wins and the single file is reported, never read.

import { existsSync, mkdirSync, readdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { fileURLToPath } from 'node:url';

/** The maintained catalogs (`dmmap-daggerheart/`), the source of truth for the shipped content (user decision 2026-12-04). */
export const CATALOG_DIRECTORY = fileURLToPath(new URL('../../../dmmap-daggerheart/', import.meta.url));
export const CATEGORY_FILE = '_category.json';
export const ORDER_FIELD = 'order';
/** Suffix of an old single-file catalog after its conversion to a folder (`<category>.json.single-file.bak`). */
export const LEGACY_BACKUP_SUFFIX = '.single-file.bak';
/** The maintained categories; a folder with one of these names is a category even without `_category.json`. */
export const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'] as const;
const CATEGORY_NAME = /^(?!texts$)[A-Za-z0-9_-]{1,64}$/;
/** Task TX2a: the shared texts file at the catalog root (`text-catalog.ts`); never a category, so `texts` is not a category name. */
export const TEXTS_FILE = 'texts.json';
const RESERVED = /^(con|prn|aux|nul|com[0-9]|lpt[0-9])$/i;
const MAX_STEM = 100;

type Json = null | boolean | number | string | Json[] | { [key: string]: Json };
type Row = Record<string, unknown>;
const isObject = (value: unknown): value is Row => typeof value === 'object' && value !== null && !Array.isArray(value);

/**
 * The file name stem (without `.json`) of a new entry file: the id with every character (Unicode code point) outside
 * `A-Z a-z 0-9 _ -` replaced by `_`, `entry` when empty, at most 100 characters; a Windows device name (CON, NUL, COM1, ...) or `_category`
 * gets a trailing `_`; a stem already taken case-insensitively gets `-2`, `-3`, ... `taken` holds the lower-case stems in use
 * and receives the new one. Deterministic: the same ids in the same order give the same stems.
 */
export function entryStem(id: unknown, taken: Set<string>): string {
  let base = (typeof id === 'string' ? id : '').replace(/[^A-Za-z0-9_-]/gu, '_').slice(0, MAX_STEM);
  if (!base) base = 'entry';
  if (RESERVED.test(base) || base.toLowerCase() === '_category') base += '_';
  let stem = base;
  for (let n = 2; taken.has(stem.toLowerCase()); n++) stem = `${base}-${n}`;
  taken.add(stem.toLowerCase());
  return stem;
}

const byName = (a: string, b: string) => {
  const x = a.toLowerCase();
  const y = b.toLowerCase();
  return x < y ? -1 : x > y ? 1 : a < b ? -1 : a > b ? 1 : 0;
};

/** The combined-list order of a folder's entry stems (see the header). */
export function orderStems(order: unknown, stems: readonly string[]): string[] {
  const present = new Set(stems);
  const result: string[] = [];
  const listed = new Set<string>();
  for (const stem of Array.isArray(order) ? order : []) {
    if (typeof stem !== 'string' || !present.has(stem) || listed.has(stem)) continue;
    listed.add(stem);
    result.push(stem);
  }
  return [...result, ...stems.filter(stem => !listed.has(stem)).sort(byName)];
}

export const isEntryFile = (name: string) => name.endsWith('.json') && name !== CATEGORY_FILE && !name.startsWith('.');

export interface EntryFile { stem: string; path: string; text: string; value: unknown }

export interface CategoryFolder {
  category: string;
  folder: string;
  /** The envelope fields from `_category.json` (without `order` and `entries`), or the defaults when it is missing. */
  header: Row;
  /** `_category.json` as read, if present. */
  headerText?: string;
  /** Entry files in combined-list order. */
  entries: EntryFile[];
}

const LABELS: Record<string, string> = {
  ancestries: 'Ancestries', armor: 'Armor', classes: 'Classes', communities: 'Communities', consumables: 'Consumables',
  'domain-cards': 'Domain cards', items: 'Items', transformations: 'Transformations', weapons: 'Weapons',
};

/** The envelope a folder without `_category.json` gets. */
export const defaultHeader = (category: string): Row =>
  ({ format: 'dmmap-daggerheart', version: 2, category, label: LABELS[category] ?? category });

const parse = (path: string, text: string): unknown => {
  try {
    return JSON.parse(text.replace(/^﻿/, ''));
  } catch (error) {
    throw new Error(`${path} is not valid JSON: ${(error as Error).message}`);
  }
};

/** Reads one category folder (every entry file parsed; a malformed file throws naming it). */
export function readCategoryFolder(folder: string, category = basename(folder)): CategoryFolder {
  const headerPath = join(folder, CATEGORY_FILE);
  let header = defaultHeader(category);
  let headerText: string | undefined;
  let order: unknown;
  if (existsSync(headerPath)) {
    headerText = readFileSync(headerPath, 'utf8');
    const value = parse(headerPath, headerText);
    if (!isObject(value)) throw new Error(`${headerPath} must be a JSON object`);
    const { [ORDER_FIELD]: listed, entries: _ignored, ...rest } = value;
    header = rest;
    order = listed;
  }
  const names = readdirSync(folder).filter(isEntryFile).filter(name => statSync(join(folder, name)).isFile());
  const stems = orderStems(order, names.map(name => name.slice(0, -5)));
  const entries = stems.map(stem => {
    const path = join(folder, `${stem}.json`);
    const text = readFileSync(path, 'utf8');
    return { stem, path, text, value: parse(path, text) };
  });
  return { category, folder, header, ...headerText !== undefined && { headerText }, entries };
}

/** The combined envelope the host serves for a folder: the envelope fields, then `entries`. */
export const combine = (folder: CategoryFolder): Row => ({ ...folder.header, entries: folder.entries.map(entry => entry.value) });

/**
 * The combined envelope as text built from the entry files' own texts (each at column 0, joined by `,` and a line break), as
 * the host serves it. `entryTexts(combinedText(folder), eol)` gives each entry's text back, so a tool can edit entries inside
 * the combined text (migrate-data) and write back only the entry files whose text changed.
 */
export function combinedText(folder: CategoryFolder, eol = '\n'): string {
  const head = JSON.stringify(folder.header);
  const entries = folder.entries.map(entry => entry.text.replace(/^﻿/, '').trimEnd());
  return `${head.slice(0, -1)}${Object.keys(folder.header).length ? ',' : ''}"entries":[${entries.length ? `${eol}${entries.join(`,${eol}`)}${eol}` : ''}]}${eol}`;
}

/**
 * The file changes that write an edited combined text (`combinedText` of `folder`, edited in place) back to the folder: each
 * entry file whose text changed (ignoring a trailing line break) and `_category.json` when the envelope fields changed. The
 * entries must be the same ones in the same order.
 */
export function changesFromCombinedText(folder: CategoryFolder, text: string): FileChange[] {
  const eol = folder.entries.find(entry => entry.text.includes('\r\n')) || folder.headerText?.includes('\r\n') ? '\r\n' : '\n';
  const parsed = JSON.parse(text) as Row;
  const after = entryTexts(text, '\n');
  if (!Array.isArray(parsed.entries) || after.length !== folder.entries.length || parsed.entries.length !== after.length)
    throw new Error(`${folder.folder}: the edited catalog no longer has the folder's ${folder.entries.length} entries`);
  const changes: FileChange[] = [];
  folder.entries.forEach((entry, index) => {
    const before = entry.text.replace(/^﻿/, '');
    const own = before.includes('\r\n') ? '\r\n' : before.includes('\n') ? '\n' : eol;
    const next = after[index].trimEnd().split('\n').join(own);
    if (next !== before.trimEnd()) changes.push({ path: entry.path, before: entry.text, after: `${next}${own}` });
  });
  const { entries: _entries, ...header } = parsed;
  if (!sameJson(header, folder.header)) {
    const headerPath = join(folder.folder, CATEGORY_FILE);
    const current = folder.headerText !== undefined ? parse(headerPath, folder.headerText) as Row : {};
    const own = folder.headerText?.includes('\r\n') ? '\r\n' : folder.headerText !== undefined ? '\n' : eol;
    const order = current[ORDER_FIELD] ?? folder.entries.map(entry => entry.stem);
    changes.push({ path: headerPath, ...folder.headerText !== undefined && { before: folder.headerText },
      after: jsonFileText({ ...header, [ORDER_FIELD]: order }, own) });
  }
  return changes;
}

/** Whether `folder` is a category folder: a known category name, or any folder holding `_category.json`. */
export function isCategoryFolder(root: string, name: string): boolean {
  const path = join(root, name);
  return CATEGORY_NAME.test(name) && existsSync(path) && statSync(path).isDirectory()
    && ((CATEGORIES as readonly string[]).includes(name) || existsSync(join(path, CATEGORY_FILE)));
}

export interface CatalogSource {
  category: string;
  /** The category folder, or the old single file when no folder exists. */
  kind: 'folder' | 'file';
  path: string;
  /** An old single file next to a folder of the same category: ignored (the folder wins) and reported. */
  ignored?: string;
}

/** The categories of a catalog root, by name: folders, then old single files without a folder. */
export function catalogSources(root: string): CatalogSource[] {
  if (!existsSync(root)) return [];
  const names = readdirSync(root);
  const sources = new Map<string, CatalogSource>();
  for (const name of names) if (isCategoryFolder(root, name)) sources.set(name, { category: name, kind: 'folder', path: join(root, name) });
  for (const name of names) {
    if (!name.endsWith('.json') || !CATEGORY_NAME.test(name.slice(0, -5)) || !statSync(join(root, name)).isFile()) continue;
    const category = name.slice(0, -5);
    const folder = sources.get(category);
    if (folder) folder.ignored = join(root, name);
    else sources.set(category, { category, kind: 'file', path: join(root, name) });
  }
  return [...sources.values()].sort((a, b) => byName(`${a.category}.json`, `${b.category}.json`));
}

/** One category's combined envelope (folder, or an old single file). */
export function readCatalog(root: string, category: string): Row {
  const source = catalogSources(root).find(item => item.category === category);
  if (!source) throw new Error(`No catalog "${category}" in ${root}`);
  if (source.kind === 'folder') return combine(readCategoryFolder(source.path, category));
  const value = parse(source.path, readFileSync(source.path, 'utf8'));
  if (!isObject(value)) throw new Error(`${source.path} must be a JSON object`);
  return value;
}

/** The text of an entry file (or `_category.json`): one-space JSON, the given line ending, a final line break. */
export const jsonFileText = (value: unknown, eol = '\r\n') => `${JSON.stringify(value, null, 1).replace(/\n/g, eol)}${eol}`;

export interface FileChange { path: string; before?: string; after?: string }

/**
 * The file changes that make `folder` (a category folder, existing or not) hold `envelope`: entry files are matched by id to the
 * existing files (an entry keeps its file name), new entries get `entryStem` names in list order, entries no longer listed are
 * deleted (`after` undefined), and `_category.json` records the envelope fields and the order. An existing entry file whose
 * value is unchanged keeps its text byte for byte. `eol` is used for new and rewritten files.
 */
export function planCategoryFolder(folder: string, envelope: Row, eol = '\r\n', texts: ReadonlyArray<string | undefined> = []): FileChange[] {
  const category = typeof envelope.category === 'string' ? envelope.category : basename(folder);
  const existing = existsSync(folder) ? readCategoryFolder(folder, category) : undefined;
  const byId = new Map<string, EntryFile>();
  for (const entry of existing?.entries ?? [])
    if (isObject(entry.value) && typeof entry.value.id === 'string' && !byId.has(entry.value.id)) byId.set(entry.value.id, entry);
  const entries = Array.isArray(envelope.entries) ? envelope.entries : [];
  const taken = new Set<string>(['_category']);
  const kept = new Set<string>();
  const assigned: Array<{ entry: unknown; file?: EntryFile; stem?: string }> = entries.map(entry => {
    const file = isObject(entry) && typeof entry.id === 'string' ? byId.get(entry.id) : undefined;
    if (file && !kept.has(file.stem)) { kept.add(file.stem); taken.add(file.stem.toLowerCase()); return { entry, file, stem: file.stem }; }
    return { entry };
  });
  for (const file of existing?.entries ?? []) if (!kept.has(file.stem)) taken.delete(file.stem.toLowerCase());
  for (const item of assigned) if (!item.stem) item.stem = entryStem(isObject(item.entry) ? item.entry.id : undefined, taken);
  const changes: FileChange[] = [];
  assigned.forEach((item, index) => {
    const path = join(folder, `${item.stem}.json`);
    if (item.file && JSON.stringify(item.file.value) === JSON.stringify(item.entry)) return;
    const before = item.file?.text ?? (existsSync(path) ? readFileSync(path, 'utf8') : undefined);
    const text = texts[index];
    const after = text !== undefined && sameJson(parse(path, text), item.entry) ? text : jsonFileText(item.entry, eol);
    changes.push({ path, ...before !== undefined && { before }, after });
  });
  for (const file of existing?.entries ?? []) if (!kept.has(file.stem) && !assigned.some(item => item.stem === file.stem))
    changes.push({ path: file.path, before: file.text });
  const { entries: _entries, ...header } = envelope;
  const headerPath = join(folder, CATEGORY_FILE);
  const headerValue = { ...header, [ORDER_FIELD]: assigned.map(item => item.stem!) };
  const headerBefore = existing?.headerText;
  if (headerBefore === undefined || JSON.stringify(parse(headerPath, headerBefore)) !== JSON.stringify(headerValue))
    changes.push({ path: headerPath, ...headerBefore !== undefined && { before: headerBefore }, after: jsonFileText(headerValue, eol) });
  return changes;
}

/** Applies planned changes: each file written to a temporary file beside it, then renamed over it; deletions last. */
export function applyChanges(changes: readonly FileChange[]): void {
  for (const change of changes) {
    if (change.after === undefined) continue;
    mkdirSync(join(change.path, '..'), { recursive: true });
    const temp = `${change.path}.${process.pid}.tmp`;
    writeFileSync(temp, change.after);
    renameSync(temp, change.path);
  }
  for (const change of changes) if (change.after === undefined) rmSync(change.path, { force: true });
}

/**
 * Converts an old single-file category (`<root>/<category>.json`) to its folder, as the host does on first read: the folder is
 * written beside it under a temporary name, read back and compared with the file's envelope, then renamed into place, and the
 * old file is kept as `<category>.json.single-file.bak`. Returns the folder, or throws (nothing changed) when the file cannot be
 * laid out (not an envelope, an entry without a text id, duplicate ids) or a folder already exists.
 */
export function splitSingleFile(root: string, category: string, options: { backup?: boolean } = {}): string {
  const file = join(root, `${category}.json`);
  const folder = join(root, category);
  if (existsSync(folder)) throw new Error(`${folder} already exists; the folder wins and ${file} is not read. Move ${file} aside.`);
  const text = readFileSync(file, 'utf8');
  const envelope = parse(file, text);
  if (!isObject(envelope) || !Array.isArray(envelope.entries)) throw new Error(`${file} must be a JSON object with an "entries" list`);
  const ids = new Set<string>();
  envelope.entries.forEach((entry, index) => {
    if (!isObject(entry) || typeof entry.id !== 'string' || !entry.id) throw new Error(`${file}: entries[${index}] has no text id`);
    if (ids.has(entry.id)) throw new Error(`${file}: duplicate id "${entry.id}"`);
    ids.add(entry.id);
  });
  const eol = text.includes('\r\n') ? '\r\n' : '\n';
  const staging = join(root, `.${category}.converting-${process.pid}`);
  rmSync(staging, { recursive: true, force: true });
  try {
    applyChanges(planCategoryFolder(staging, envelope, eol, entryTexts(text, eol)));
    if (!sameJson(combine(readCategoryFolder(staging, category)), envelope)) throw new Error(`${file}: the folder written does not read back as the file; nothing changed`);
    renameSync(staging, folder);
  } finally {
    rmSync(staging, { recursive: true, force: true });
  }
  if (options.backup === false) rmSync(file);
  else {
    let backup = `${file}${LEGACY_BACKUP_SUFFIX}`;
    for (let n = 2; existsSync(backup); n++) backup = `${file}.single-file-${n}.bak`;
    renameSync(file, backup);
  }
  return folder;
}

/**
 * The text of each element of the top-level `entries` array, moved to column 0 (each following line loses the element's own
 * indentation) and ending with `eol`, so a split keeps every entry's hand formatting. Empty when the text cannot be scanned.
 */
export function entryTexts(text: string, eol: string): string[] {
  const body = text.replace(/^﻿/, '');
  let at = 0;
  const ws = () => { while (at < body.length && /\s/.test(body[at])) at++; };
  const str = () => { at++; while (at < body.length && body[at] !== '"') { if (body[at] === '\\') at++; at++; } at++; };
  const skip = (): void => {
    ws();
    if (body[at] === '{' || body[at] === '[') {
      const close = body[at] === '{' ? '}' : ']';
      at++; ws();
      if (body[at] === close) { at++; return; }
      for (;;) {
        if (close === '}') { ws(); str(); ws(); at++; }
        skip(); ws();
        if (body[at++] !== ',') return;
      }
    } else if (body[at] === '"') str();
    else while (at < body.length && !/[\s,\]}]/.test(body[at])) at++;
  };
  try {
    ws();
    if (body[at++] !== '{') return [];
    for (;;) {
      ws();
      const keyStart = at;
      str();
      const key = JSON.parse(body.slice(keyStart, at)) as string;
      ws(); at++; ws();
      if (key === 'entries' && body[at] === '[') {
        at++;
        const texts: string[] = [];
        ws();
        if (body[at] === ']') return texts;
        for (;;) {
          ws();
          const start = at;
          skip();
          const lead = /[ \t]*$/.exec(body.slice(body.lastIndexOf('\n', start - 1) + 1, start))![0];
          texts.push(`${body.slice(start, at).split(/\r?\n/).map((line, i) => i && line.startsWith(lead) ? line.slice(lead.length) : line).join(eol)}${eol}`);
          ws();
          if (body[at++] !== ',') return texts;
        }
      }
      skip(); ws();
      if (body[at++] !== ',') return [];
    }
  } catch {
    return [];
  }
}

/** JSON value equality with object key order ignored and array order kept. */
export function sameJson(a: unknown, b: unknown): boolean {
  if (Array.isArray(a) || Array.isArray(b))
    return Array.isArray(a) && Array.isArray(b) && a.length === b.length && a.every((item, i) => sameJson(item, b[i]));
  if (isObject(a) || isObject(b)) {
    if (!isObject(a) || !isObject(b)) return false;
    const keys = Object.keys(a);
    return keys.length === Object.keys(b).length && keys.every(key => Object.hasOwn(b, key) && sameJson(a[key], b[key]));
  }
  return a === b;
}

export type { Json };
