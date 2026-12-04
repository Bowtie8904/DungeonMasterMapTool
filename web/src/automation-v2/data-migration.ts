// Automation v2 task Q3: the one-time migration of a user's saved data to v2 (user decision 2026-12-02, "Migration scope").
// Run from `web` (see docs/DAGGERHEART_DATA.md, "Migrating your data to v2"):
//
//   npm run automation:migrate-data -- <data folder> --dry-run      report what would change; writes nothing
//   npm run automation:migrate-data -- <data folder>                back up, convert, verify and write
//   npm run automation:migrate-data -- --restore <backup folder>    put the backed-up files back
//
// `<data folder>` is the folder beside the settings file that holds `dmmap-campaigns` and `dmmap-daggerheart`; `--campaigns`
// and `--catalogs` name them when they were configured elsewhere (`online.campaignsDirectory`, `online.daggerheartDirectory`).
//
// What it converts, always through the live converter (convert-v1.ts), so conversions that land later are picked up by a rerun:
// - every saved character sheet (`<campaign>/sheets/<actor>.json`):
//   - rows no catalog names (task Q1's `convertStoredCopies`, unchanged);
//   - rows linked to, or named by, a catalog entry whose catalog copy is now v2: an unchanged linked copy follows the catalog,
//     as the host's hydration (CatalogSheets) does; a stale copy follows it when converting the row's own v1 copy gives exactly
//     the catalog's v2 copy (lossless by construction); any other copy is an override and is reported (owner M);
//   - stored effect instances: DM effects (K6/Q2 `convertV1DmEffect`), the Vitality effect (I5 `convertV1VitalityEffect`) and
//     every other instance (Q3 `convertV1EffectInstance`: `manualChanges`, `sourceActorId`, `sourceKey`). An instance applied by
//     a source that is still v1, or named by a v1 source of its holder, stays v1 (v1 reads it by its v1 fields) and is reported;
//   - every other v1 automation left on the sheet is reported with its location;
// - the DM's Customize copies (`variantOf` entries) in the catalog folder, exactly as task Q2's `customizedCopyConversions`
//   (task C1: a category folder is read as the host serves it and only the changed entry files are backed up and written; an old
//   single-file category the host has not converted yet is handled as one file);
// - every other v1 entry of the catalog folder (homebrew, external, outdated maintained entries) as a whole entry (task M5,
//   `catalogEntryConversions`); one the converter cannot convert stays v1 and is reported with its diagnostics.
// Each source converts whole or stays v1 byte for byte; saved state (`usage`, `resources`, `automationState`, tracks, effect
// IDs and counters) is never edited: the next load seeds the v2 state from it (task B), as for every other v2 source.
//
// Before anything is written, every character is verified with the browser engine: the sheet as stored (with the catalogs as
// they were) and the converted sheet (with the converted catalogs) are loaded as the browser loads them, and their traits,
// Evasion, Armor Score, thresholds, HP/Stress/Hope/Armor slots, Proficiency, loadout size, per-source uses, counters and state,
// and character pools, and each effect's lifetime, DM-effect uses and counter value, must be equal. Roll-time effects (what a rule
// would add to a roll, the effects a source applies when used) are not compared. A character that differs is left unchanged and reported; if the catalog changes alone
// make a character differ, nothing is written at all. A timestamped backup of every file to be changed is written first. The
// migration is idempotent: a second run finds nothing to change.

import { createHash } from 'node:crypto';
import { copyFileSync, existsSync, mkdirSync, readdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { basename, dirname, join, relative, resolve } from 'node:path';
import { automationKind } from './catalog';
import { convertV1EffectInstance } from './convert-v1';
import { CatalogValidationError, isObject, type Diagnostic } from './diagnostics';
import { holdBackRuleReason } from './hold-back';
import { inspectAutomation, owningTasks } from './inventory';
import { randomId } from '../random-id';
import { replaceAutomationTexts } from './automation-text';
import { CATALOG_DIRECTORY, catalogSources, changesFromCombinedText, combinedText, readCategoryFolder, type CategoryFolder, type FileChange } from './catalog-folders';
import { sheetSources } from './dispatch';
import { loadCompendiumFile } from '../daggerheart/catalog-loader';
import { carriesOnlyCatalogLight, type CompendiumFile } from '../daggerheart/compendium';
import { COPY_CATEGORIES, customizedCopyConversions, v2PoolIds, type CopyConversion } from '../daggerheart/customized-copies';
import { normalizeSheet, type CharacterSheet } from '../daggerheart/data';
import { dmEffectUses } from '../daggerheart/dm-effects';
import { referenceDerivedStats, referenceSyncDerived, referenceTraitTotal } from './migration-v1-reference';
import { updateCharacterAutomation } from '../daggerheart/persist';
import { convertStoredCopies } from '../daggerheart/stored-copies';
import { isInstanceId, sourceInstances, syncAutomationState, type CounterState, type SourceInstance, type StateValue } from '../daggerheart/automation-state';
import { poolDieFace } from '../daggerheart/dice-pool-v2';
import { legacyFeatureOrigin } from '../daggerheart/feature-origin';

type Json = any;
type Row = Record<string, Json>;

/** One outcome the migration reports: a conversion, or something it leaves as it is, with why and which task owns it. */
export interface Finding {
  /** `character <campaign>/<actor> (<name>)` or `catalog <file>`. */
  owner: string;
  /** Where in the file: `loadout "Book of Ava"`, `effects "Rage" (e1)`, `entries "Gilded Blade" (gilded-blade-copy)`. */
  where: string;
  status: 'converted' | 'followed-catalog' | 'stays-v1' | 'catalog-v1' | 'verification';
  reason?: string;
  /** Backlog tasks whose fields keep it v1 (stays-v1 and catalog-v1). */
  owners?: string[];
  diagnostics?: string[];
}

export interface MigrationOptions {
  campaigns: string;
  catalogs: string;
  /** Folder that receives the timestamped backup folders. */
  backups: string;
  /** The shipped (maintained) catalogs, to tell an outdated copy of a maintained file apart from the DM's own entries. */
  shipped?: string;
  dryRun?: boolean;
  /** Write a character even when its verification found a difference (never the default). */
  force?: boolean;
  now?: Date;
}

export interface CharacterPlan {
  file: string;
  campaign: string;
  actor: string;
  name: string;
  before: string;
  after?: string;
  findings: Finding[];
  differences: string[];
  verified: boolean;
}

/**
 * One category of the DM's catalog folder. `file` is the category folder (task C1) or an old single file; `before`/`after` are its
 * combined text, and for a folder `changes` are the entry files the migration writes (each backed up on its own).
 */
export interface CatalogPlan { file: string; before: string; after?: string; changes?: FileChange[]; findings: Finding[] }

export interface MigrationPlan {
  characters: CharacterPlan[];
  catalogs: CatalogPlan[];
  /** Problems that stop the whole migration (nothing is written). */
  blockers: string[];
}

export interface MigrationResult extends MigrationPlan {
  written: string[];
  backup?: string;
  report: string;
}

// ---------------------------------------------------------------------------------------------------------------- helpers

const canonical = (value: unknown): string => JSON.stringify(value, (_key, item) => item && typeof item === 'object' && !Array.isArray(item)
  ? Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]])) : item);
const same = (a: unknown, b: unknown) => canonical(a) === canonical(b);
const sha256 = (text: string) => createHash('sha256').update(text, 'utf8').digest('hex');
const isV1 = (automation: unknown) => automation !== undefined && automationKind(automation) === 'v1';
const hasRules = (automation: unknown) => isObject(automation) && Object.hasOwn(automation, 'rules');
const spellsOf = (row: Row): Row[] => Array.isArray(row.spells) ? row.spells.filter(isObject) : [];
const rowHasV1 = (row: Row) => isV1(row.automation) || spellsOf(row).some(spell => isV1(spell.automation));
const message = (d: Diagnostic) => `${d.path}: ${d.message}`;

/** Java's `UUID.nameUUIDFromBytes` (MD5, version 3), as `CatalogFiles.featureId`. */
function nameUuid(text: string): string {
  const bytes = createHash('md5').update(text, 'utf8').digest();
  bytes[6] = (bytes[6] & 0x0f) | 0x30;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = bytes.toString('hex');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

/** The stable identity of a catalog feature (`CatalogFiles.featureId`). */
export function featureId(entry: Row, feature: Row, field: string, index: number): string {
  const id = typeof feature._catalogFeatureId === 'string' ? feature._catalogFeatureId : '';
  return id.trim() ? id : nameUuid(`${entry.id ?? ''}:${field}:${index}:${feature.name ?? ''}`);
}

/** The sheet lists that hold catalog copies, with the category their automation converts under (as task Q1). */
const LISTS: ReadonlyArray<{ list: string; category: (row: Row) => string; nested: boolean }> = [
  { list: 'features', category: () => 'classes', nested: true },
  { list: 'heritage', category: () => 'ancestries', nested: true },
  { list: 'loadout', category: () => 'domain-cards', nested: false },
  { list: 'vault', category: () => 'domain-cards', nested: false },
  { list: 'activeWeapons', category: () => 'weapons', nested: false },
  { list: 'carriedWeapons', category: () => 'weapons', nested: false },
  { list: 'activeArmor', category: () => 'armor', nested: false },
  { list: 'carriedArmor', category: () => 'armor', nested: false },
  { list: 'inventory', category: row => row.type === 'consumable' ? 'consumables' : 'items', nested: false },
];
const FEATURE_CATEGORIES = ['classes', 'ancestries', 'communities', 'transformations'];
const EQUIPMENT_LISTS = new Set(['activeWeapons', 'carriedWeapons', 'activeArmor', 'carriedArmor', 'inventory']);

const rowsOf = (sheet: Row, list: string): Row[] => {
  const value = sheet[list];
  return (Array.isArray(value) ? value : isObject(value) ? [value] : []).filter(isObject);
};

/**
 * A row's own v1 sources converted as a whole, exactly as task Q1 and the loader's conversion mode convert an entry. `as` (task TX3a)
 * converts them as the catalog object they follow (its name, and its entry's name and kind, which name the texts the conversion
 * writes), so a stale copy is compared with the catalog copy by what it does.
 */
function convertRow(category: string, nested: boolean, row: Row, as?: { entry: Row; source: Row }): { automation?: Json; spells?: Json[] } | { reason: string; owners: string[]; diagnostics: string[] } {
  const spells = spellsOf(row);
  const sources = { name: as ? as.source.name : row.name, ...row.automation !== undefined && { automation: row.automation },
    ...spells.length && { spells: spells.map(spell => ({ name: spell.name, ...spell.automation !== undefined && { automation: spell.automation } })) } };
  const held = holdBackRuleReason(sources);
  if (held) return { reason: held, owners: ['L2'], diagnostics: [] };
  const entry = as && as.entry !== as.source ? { id: 'stored-copy', name: as.entry.name, ...as.entry.kind !== undefined && { kind: as.entry.kind },
    features: [sources] }
    : as ? { id: 'stored-copy', ...sources, ...isObject(as.entry.feature) && { feature: as.entry.feature } }
      : nested ? { id: 'stored-copy', name: 'Stored copy', features: [sources] } : { id: 'stored-copy', ...sources };
  const load = loadCompendiumFile({ format: 'dmmap-daggerheart', version: 1, category, label: category, entries: [entry] }, category, { convert: true });
  const blocked = load.sources.filter(source => source.status !== 'converted' && source.status !== 'v2');
  if (blocked.length) {
    const owners = [...new Set(load.legacy.flatMap(source => source.owners))].sort();
    return { reason: `${blocked.length} of ${load.sources.length} automation source(s) cannot convert`, owners: owners.length ? owners : ['A2'],
      diagnostics: [...load.legacy.flatMap(source => source.diagnostics), ...load.problems.flatMap(problem => problem.diagnostics)].map(message) };
  }
  const converted = ((as ? as.entry !== as.source : nested) ? load.file.entries[0].features![0] : load.file.entries[0]) as unknown as Row;
  return { ...converted.automation !== undefined && { automation: converted.automation },
    ...spells.length && { spells: spellsOf(converted).map(spell => spell.automation) } };
}

// --------------------------------------------------------------------------------------------------------------- catalogs

/** A category of a catalog folder: `name` is its logical file name (`items.json`), `path` its folder or old single file. */
interface CatalogFile { name: string; path: string; text: string; json: Row; category: string; folder?: CategoryFolder }

const SERVED = /^[a-z0-9-]{1,64}\.json$/;

/**
 * The categories of a catalog folder as the host serves them (task C1): each category folder as its combined text (the entry files'
 * own texts, `combinedText`), and each old single file (one the host has not converted yet) as it is. A folder wins over a single
 * file of the same category, as on the host.
 */
function readCatalogs(folder: string): CatalogFile[] {
  return catalogSources(folder).filter(source => SERVED.test(`${source.category}.json`)).flatMap(source => {
    const name = `${source.category}.json`;
    let text: string;
    let read: CategoryFolder | undefined;
    let json: Row;
    try {
      read = source.kind === 'folder' ? readCategoryFolder(source.path, source.category) : undefined;
      text = read ? combinedText(read) : readFileSync(source.path, 'utf8');
      json = JSON.parse(text) as Row;
    } catch { return []; }
    if (!isObject(json) || !Array.isArray(json.entries)) return [];
    const category = typeof json.category === 'string' ? json.category : source.category;
    return [{ name, path: source.path, text, json, category, ...read && { folder: read } }];
  });
}

/** The catalogs as the browser serves them (`loadCompendiumFile`, no on-load conversion). */
const compendiumFiles = (catalogs: readonly CatalogFile[]): CompendiumFile[] =>
  catalogs.map(file => loadCompendiumFile(file.json, file.category).file);

/** The catalog object a linked row names (`CatalogSheets`/`SheetReferences`), or undefined. */
function linkedDefinition(catalogs: readonly CatalogFile[], link: Row): Row | undefined {
  const file = catalogs.find(item => item.category === link.category);
  const entry = (file?.json.entries as Json[] | undefined)?.find(item => isObject(item) && item.id === link.id) as Row | undefined;
  if (!entry || link.featureId === undefined && link.feature === undefined) return entry;
  const features = Array.isArray(entry.features) ? entry.features : [];
  return features.find((feature: Json, i: number) => isObject(feature) && (link.featureId !== undefined
    ? link.featureId === featureId(entry, feature, 'features', i) : link.feature === i)) as Row | undefined;
}

/** The catalog entry that holds `definition` (itself, or the entry whose features include it). */
function holderEntry(catalogs: readonly CatalogFile[], definition: Row): Row | undefined {
  for (const file of catalogs) for (const entry of (file.json.entries ?? []) as Json[]) {
    if (!isObject(entry)) continue;
    if (entry === definition || Array.isArray(entry.features) && entry.features.includes(definition)) return entry as Row;
  }
  return undefined;
}

/** The one catalog object of `category` (entries, or the features of the feature categories) with this name; undefined if none or several. */
function namedDefinition(catalogs: readonly CatalogFile[], category: string, name: string): Row | undefined {
  const categories = category === 'classes' || category === 'ancestries' ? FEATURE_CATEGORIES : [category];
  const found = catalogs.filter(file => categories.includes(file.category)).flatMap(file => (file.json.entries as Json[]).flatMap(entry => {
    if (!isObject(entry)) return [];
    const features = FEATURE_CATEGORIES.includes(file.category) && Array.isArray(entry.features) ? entry.features.filter(isObject) : [];
    return [...FEATURE_CATEGORIES.includes(file.category) ? [] : [entry], ...features].filter(item => item.name === name);
  }));
  return found.length === 1 ? found[0] : undefined;
}

/** Every name any catalog object carries (task Q1's `catalogNames`, on the raw files). */
function catalogNameSet(catalogs: readonly CatalogFile[]): Set<string> {
  const names = new Set<string>();
  const walk = (value: unknown): void => {
    if (Array.isArray(value)) value.forEach(walk);
    else if (isObject(value)) {
      if (typeof value.name === 'string') names.add(value.name);
      Object.values(value).forEach(walk);
    }
  };
  catalogs.forEach(file => walk(file.json));
  return names;
}

const entryHasV1 = (entry: Row): boolean => isV1(entry.automation)
  || (['features', 'spells'] as const).some(key => Array.isArray(entry[key]) && entry[key].some((child: Json) => isObject(child) && entryHasV1(child)));

/** One automation value of a catalog file to replace: its JSON Pointer and the v2 automation. */
interface CatalogReplacement { pointer: string; automation: unknown }

/** The value at a JSON Pointer of the loaded catalog (pointers of `loadCompendiumFile` sources). */
function valueAt(root: unknown, pointer: string): unknown {
  return pointer.split('/').slice(1).map(part => part.replace(/~1/g, '/').replace(/~0/g, '~'))
    .reduce<unknown>((value, key) => (isObject(value) || Array.isArray(value) ? (value as Record<string, unknown>)[key] : undefined), root);
}

/**
 * Task M5 (user decision: v1 data conversion is a one-time job): every v1 entry of the DM's catalog file other than a Customize
 * copy (those follow task Q2 above) converts as a whole entry, exactly as the loader's conversion mode converts it: within its whole
 * file (so the converter's catalog-wide checks see every other entry), only when every one of its sources (its own, its features'
 * and its spells') converts, no HOLD_BACK_RULES reason holds it and it declares no v1 character pool a v2 entry of the file also
 * declares. Anything else stays v1, unchanged, and is reported with the reason and the converter's diagnostics. The host and the
 * browser run neither a v1 catalog entry nor an on-load conversion of it (catalog-loader.ts `V1_CATALOG_SOURCE`).
 */
function catalogEntryConversions(file: CatalogFile, shipped: readonly CatalogFile[], owner: string, skip: ReadonlySet<number>)
  : { replacements: CatalogReplacement[]; findings: Finding[] } {
  const replacements: CatalogReplacement[] = [];
  const findings: Finding[] = [];
  const entries = file.json.entries as Json[];
  const candidates = entries.flatMap((entry, index) => isObject(entry) && !skip.has(index) && entryHasV1(entry) ? [{ entry: entry as Row, index }] : []);
  if (!candidates.length) return { replacements, findings };
  const silent = console.warn;
  console.warn = () => undefined;
  let load: ReturnType<typeof loadCompendiumFile>;
  try { load = loadCompendiumFile(file.json, file.category, { convert: true }); } finally { console.warn = silent; }
  const v2Pools = new Set<string>();
  entries.forEach(entry => { if (isObject(entry) && entry.automation !== undefined && automationKind(entry.automation) === 'v2') v2PoolIds(entry.automation, v2Pools); });
  const reference = shipped.find(item => item.name === file.name);
  for (const { entry, index } of candidates) {
    const where = `entries "${String(entry.name)}" (${String(entry.id)})`;
    const shippedEntry = (reference?.json.entries as Json[] | undefined)?.find(item => isObject(item) && item.id === entry.id) as Row | undefined;
    const kind = !shippedEntry ? 'Your own entry (homebrew or external)' : entryHasV1(shippedEntry) ? 'Maintained entry'
      : 'Outdated copy of a maintained entry';
    const prefix = `/entries/${index}`;
    const sources = load.sources.filter(source => source.path === `${prefix}/automation` || source.path.startsWith(`${prefix}/`));
    const blocked = sources.filter(source => source.status !== 'converted' && source.status !== 'v2');
    const holders: Row[] = [entry, ...(['features', 'spells'] as const).flatMap(key => Array.isArray(entry[key]) ? (entry[key] as Json[]).filter(isObject) : [])];
    const held = holders.map(holder => holder.automation !== undefined ? holdBackRuleReason({ name: holder.name, automation: holder.automation }) : undefined)
      .find(reason => reason !== undefined);
    const pools = holders.flatMap(holder => isObject(holder.automation) && Array.isArray(holder.automation.resources)
      ? holder.automation.resources.flatMap((resource: Json) => isObject(resource) && typeof resource.id === 'string' ? [resource.id.toLowerCase()] : []) : []);
    if (blocked.length) {
      const legacy = load.legacy.filter(source => sources.some(item => item.path === source.path));
      const owners = [...new Set(legacy.flatMap(source => source.owners))].sort();
      const diagnostics = [...legacy.flatMap(source => source.diagnostics),
        ...load.problems.filter(problem => sources.some(item => item.path === problem.path)).flatMap(problem => problem.diagnostics)]
        .filter(diagnostic => diagnostic.code !== 'v1-source').map(message);
      findings.push({ owner, where, status: 'stays-v1', owners: owners.length ? owners : ['M'],
        reason: `${kind} stays v1: ${blocked.length} of ${sources.length} automation source(s) cannot convert; rewrite it as v2 by hand or remove it`,
        ...diagnostics.length && { diagnostics } });
    } else if (held) findings.push({ owner, where, status: 'stays-v1', owners: ['L2'], reason: `${kind} stays v1: ${held}` });
    else if (pools.some(id => v2Pools.has(id)))
      findings.push({ owner, where, status: 'stays-v1', owners: ['M'],
        reason: `${kind} stays v1: it declares a v1 character pool that a v2 entry of the file also declares; choose an explicit shared-source binding by hand` });
    else {
      for (const source of sources) if (source.status === 'converted') replacements.push({ pointer: source.path, automation: structuredClone(valueAt(load.file, source.path)) });
      findings.push({ owner, where, status: 'converted', reason: `${kind} converted to v2 as a whole entry (task M5)${kind.startsWith('Outdated')
        ? '; replacing the file with the shipped one also picks up later catalog changes' : ''}` });
    }
  }
  return { replacements, findings };
}

/** Plans the conversion of the DM's catalog folder: Customize copies as task Q2, every other v1 entry as task M5. */
function planCatalog(file: CatalogFile, shipped: readonly CatalogFile[]): { plan: CatalogPlan; replacements: CatalogReplacement[] } {
  const owner = `catalog ${file.name}`;
  const findings: Finding[] = [];
  let conversions: CopyConversion[] = [];
  const copies = new Set<number>();
  if ((COPY_CATEGORIES as readonly string[]).includes(file.category)) {
    (file.json.entries as Json[]).forEach((entry, index) => { if (isObject(entry) && typeof entry.variantOf === 'string' && entry.variantOf.trim()) copies.add(index); });
    const result = customizedCopyConversions(file.json, file.category);
    conversions = result.conversions;
    for (const report of result.reports) {
      const where = `entries "${report.name}" (${report.id})`;
      if (report.status === 'converted') findings.push({ owner, where, status: 'converted', reason: 'Customize copy rewritten as v2 (as task Q2)' });
      else {
        const diagnostics = report.diagnostics?.map(message);
        const owners = report.status === 'held' ? ['L2'] : [...new Set([...(report.reason ?? '').matchAll(/owning tasks: ([^)]*)/g)]
          .flatMap(match => match[1].split(', ')))].sort();
        findings.push({ owner, where, status: 'stays-v1', reason: `Customize copy stays v1: ${report.reason}`,
          owners: owners.length ? owners : ['M'], ...diagnostics?.length && { diagnostics } });
      }
    }
  }
  const index = new Map((file.json.entries as Json[]).map((entry, i) => [isObject(entry) ? entry.id : undefined, i]));
  const others = catalogEntryConversions(file, shipped, owner, copies);
  findings.push(...others.findings);
  return { plan: { file: file.path, before: file.text, findings },
    replacements: [...conversions.map(conversion => ({ pointer: `/entries/${index.get(conversion.id)}/automation`, automation: conversion.automation })),
      ...others.replacements] };
}

// ------------------------------------------------------------------------------------------------------------- characters

interface SheetFile { path: string; campaign: string; actor: string; name: string; text: string; json: Row }

function readSheets(campaigns: string): { sheets: SheetFile[]; blockers: string[] } {
  const sheets: SheetFile[] = [];
  const blockers: string[] = [];
  if (!existsSync(campaigns)) return { sheets, blockers: [`Campaigns folder not found: ${campaigns}`] };
  for (const campaign of readdirSync(campaigns).sort()) {
    const folder = join(campaigns, campaign);
    if (!statSync(folder).isDirectory()) continue;
    if (!existsSync(join(folder, 'campaign.json'))) {
      const orphans = existsSync(join(folder, 'sheets')) ? readdirSync(join(folder, 'sheets')).filter(item => item.endsWith('.json')) : [];
      if (orphans.length) blockers.push(`Campaign ${campaign} has ${orphans.length} character sheet(s) but no campaign.json: restore the file or move the folder away, then run the migration again`);
      continue;
    }
    if (existsSync(join(folder, 'sheet-transfer.json')))
      blockers.push(`Campaign ${campaign} has an unfinished sheet transaction (sheet-transfer.json): open the campaign in the app once, close the app, then run the migration again`);
    let names: Record<string, string> = {};
    try {
      const saved = JSON.parse(readFileSync(join(folder, 'campaign.json'), 'utf8')) as Row;
      // The app compares the system case-insensitively (a saved campaign says "Daggerheart").
      if (typeof saved.system === 'string' && saved.system.toLowerCase() !== 'daggerheart') continue;
      names = Object.fromEntries((Array.isArray(saved.actors) ? saved.actors : []).filter(isObject)
        .map((actor: Row) => [String(actor.id), String(actor.name ?? actor.id)]));
    } catch (error) {
      blockers.push(`Campaign ${campaign}: campaign.json cannot be read (${(error as Error).message})`);
      continue;
    }
    const sheetFolder = join(folder, 'sheets');
    if (!existsSync(sheetFolder)) continue;
    for (const name of readdirSync(sheetFolder).filter(item => item.endsWith('.json')).sort()) {
      const path = join(sheetFolder, name);
      const text = readFileSync(path, 'utf8');
      const actor = name.slice(0, -5);
      try {
        const json = JSON.parse(text) as Row;
        if (!isObject(json)) throw new Error('not an object');
        sheets.push({ path, campaign, actor, name: names[actor] ?? (typeof json.name === 'string' ? json.name : actor), text, json });
      } catch (error) {
        blockers.push(`Sheet ${campaign}/${name} cannot be read (${(error as Error).message})`);
      }
    }
  }
  return { sheets, blockers };
}

/**
 * A learned feature the GM removed from its catalog entry leaves the character, as on the host (`RemovedFeatures.drop`): the row,
 * its saved state under its instance key (and the keys below it), and, when no other feature or heritage row has its name, its
 * uses (`usage` under `feat:<name>`) and v1 pools (`resources` under `<name>/`).
 */
export function dropRemovedFeature(sheet: Row, list: string, row: Row): void {
  if (Array.isArray(sheet[list])) sheet[list] = (sheet[list] as Json[]).filter(item => item !== row);
  const sources = isObject(sheet.automationState) ? sheet.automationState.sources : undefined;
  if (isInstanceId(row.instanceId) && isObject(sources))
    for (const key of Object.keys(sources)) if (key === row.instanceId || key.startsWith(`${row.instanceId}/`)) delete sources[key];
  const name = typeof row.name === 'string' ? row.name : '';
  if (!name || ['features', 'heritage'].some(other => rowsOf(sheet, other).some(item => item.name === name))) return;
  const usage = `feat:${name}`;
  if (isObject(sheet.usage))
    for (const key of Object.keys(sheet.usage))
      if (key === usage || key.startsWith(`${usage}:`) || key.startsWith(`${usage}/`)) delete sheet.usage[key];
  if (isObject(sheet.resources))
    for (const key of Object.keys(sheet.resources)) if (key.startsWith(`${name}/`)) delete sheet.resources[key];
}

/**
 * Storage-only references resolved as the host does before it sends a sheet (`SheetReferences.resolve`). Throws when a whole
 * catalog entry is missing; a learned feature its entry no longer has leaves the character (`dropRemovedFeature`). Returns the
 * names of the features removed so.
 */
export function resolveReferences(sheet: Row, catalogs: readonly CatalogFile[]): string[] {
  const dropped: Array<[string, Row]> = [];
  for (const list of ['features', 'heritage', 'loadout', 'vault']) for (const row of rowsOf(sheet, list)) {
    const link = row.catalog;
    if (!isObject(link) || !Array.isArray(link._storedFields) && !Array.isArray(link._storedBaselines)) continue;
    const definition = linkedDefinition(catalogs, link);
    if (!definition && (list === 'features' || list === 'heritage') && (link.featureId !== undefined || link.feature !== undefined)
      && linkedDefinition(catalogs, { category: link.category, id: link.id })) {
      dropped.push([list, row]);
      continue;
    }
    if (!definition) throw new Error(`Missing catalog reference ${String(link.category)}/${String(link.id)} for ${String(row.name)}`);
    const values: Row = isObject(link.values) ? link.values : (link.values = {});
    for (const [fields, replace] of [[link._storedFields, true], [link._storedBaselines, false]] as const)
      for (const field of Array.isArray(fields) ? fields : []) {
        if (definition[field] !== undefined) {
          if (replace) row[field] = structuredClone(definition[field]);
          values[field] = structuredClone(definition[field]);
        } else {
          if (replace) delete row[field];
          delete values[field];
        }
      }
    delete link._storedFields;
    delete link._storedBaselines;
  }
  for (const [list, row] of dropped) dropRemovedFeature(sheet, list, row);
  return dropped.map(([, row]) => String(row.name));
}

/** A row's display location in findings. */
const at = (list: string, row: Row) => `${list} "${String(row.name)}"`;

interface SheetContext {
  owner: string;
  catalogs: readonly CatalogFile[];
  files: readonly CompendiumFile[];
  names: ReadonlySet<string>;
  /** The holder's actor ID and every sheet of the same campaign (already converted rows), by actor ID. */
  actor: string;
  campaign: ReadonlyMap<string, Row>;
}

/** Rows linked to or named by a catalog entry (Q1 leaves them): they follow a v2 catalog copy when that is lossless. */
function followCatalog(sheet: Row, ctx: SheetContext, findings: Finding[]): void {
  for (const { list, category, nested } of LISTS) for (const row of rowsOf(sheet, list)) {
    if (!rowHasV1(row)) continue;
    const linked = isObject(row.catalog);
    if (!linked && !ctx.names.has(String(row.name)) && !spellsOf(row).some(spell => ctx.names.has(String(spell.name)))) continue;
    if (!linked && ['custom', 'generated', 'attachments', 'attachmentBase', 'pairedItem', 'pairedWeapon', 'witchTalisman', 'linkedItem', 'borrowedCard']
      .some(key => row[key] !== undefined && row[key] !== false)) continue;
    const definition = linked ? linkedDefinition(ctx.catalogs, row.catalog) : namedDefinition(ctx.catalogs, category(row), String(row.name));
    if (!definition) {
      findings.push({ owner: ctx.owner, where: at(list, row), status: 'stays-v1', owners: ['M'], reason: linked
        ? `Linked to ${String(row.catalog.category)}/${String(row.catalog.id)}, which the catalogs no longer hold: restore the entry or remove the row`
        : 'A catalog names this row but no single catalog object matches it: relink or rename the row' });
      continue;
    }
    if (entryHasV1(definition)) {
      findings.push({ owner: ctx.owner, where: at(list, row), status: 'catalog-v1',
        reason: `Follows its catalog entry "${String(definition.name)}", which is still v1; it switches when the entry is rewritten`,
        owners: owningTasks([...inspectAutomation(definition.automation), ...spellsOf(definition).flatMap(spell => inspectAutomation(spell.automation))]) });
      continue;
    }
    const values: Row | undefined = linked && isObject(row.catalog.values) ? row.catalog.values : undefined;
    // CatalogSheets' rule: an unchanged copy (equal to the catalog values it was last refreshed from) takes the catalog's copy.
    const unchanged = values !== undefined && (['automation', 'spells'] as const).every(field => row[field] === undefined || same(row[field], values[field]));
    let reason: string | undefined;
    if (unchanged) reason = 'Unchanged linked copy takes the catalog\'s v2 copy (as the host\'s hydration does)';
    else {
      const holder = holderEntry(ctx.catalogs, definition);
      const converted = convertRow(category(row), nested, row, holder && { entry: holder, source: definition });
      if ('reason' in converted || !same(converted.automation, definition.automation)
        || !same(converted.spells ?? [], spellsOf(definition).map(spell => spell.automation))) {
        findings.push({ owner: ctx.owner, where: at(list, row), status: 'stays-v1', owners: ['M'],
          reason: EQUIPMENT_LISTS.has(list) ? 'Equipment override of a v2 catalog entry: its own v1 copy differs from the catalog copy (G3g/R3 rule); edit it or relink it to the entry'
            : 'Its stored v1 copy differs from the catalog\'s v2 copy; the app reads the catalog copy for it' });
        continue;
      }
      reason = 'Stale v1 copy of the catalog entry: converts exactly to the catalog\'s v2 copy';
    }
    if (row.automation !== undefined) row.automation = structuredClone(definition.automation);
    // An unchanged copy takes the whole catalog field, as CatalogSheets does; a stale copy only its spells' automation.
    if (Array.isArray(row.spells)) {
      if (unchanged) row.spells = structuredClone(definition.spells);
      else spellsOf(row).forEach((spell, i) => { if (spell.automation !== undefined) spell.automation = structuredClone(spellsOf(definition)[i].automation); });
    }
    if (values) for (const field of ['automation', 'spells'] as const) if (values[field] !== undefined) values[field] = structuredClone(definition[field]);
    findings.push({ owner: ctx.owner, where: at(list, row), status: 'followed-catalog', reason });
  }
}

/**
 * Task M2: paired gear (a weapon generated from an item, such as the Torch, and its item), which `followCatalog` and task Q1 leave
 * alone because the browser's paired-equipment sync keeps it in step with its catalog pair. An unlinked paired row whose own v1 copy
 * only repeats the light of its v2 catalog definition takes that catalog copy, as the sync does (`carriesOnlyCatalogLight`); any
 * other v1 copy converts as a whole like a row no catalog names. A copy that cannot convert is reported and left as it is.
 */
function convertPairedGear(sheet: Row, ctx: SheetContext, findings: Finding[]): void {
  const entries = (category: string): Row[] => ctx.catalogs.filter(file => file.category === category)
    .flatMap(file => (file.json.entries as Json[]).filter(isObject));
  for (const { list, category, nested } of LISTS) for (const row of rowsOf(sheet, list)) {
    if (!rowHasV1(row) || isObject(row.catalog)) continue;
    const weapon = typeof row.pairedItem === 'string', item = typeof row.pairedWeapon === 'string';
    if (!weapon && !item) continue;
    const definitions = weapon ? entries('weapons').filter(entry => entry.pairedItem === row.pairedItem && entry.name === row.name)
      : entries(category(row)).filter(entry => entry.pairedWeapon === row.pairedWeapon && entry.name === row.name);
    const definition = definitions.length === 1 ? definitions[0] : undefined;
    if (definition && hasRules(definition.automation) && carriesOnlyCatalogLight(row.automation, definition.automation)) {
      row.automation = structuredClone(definition.automation);
      findings.push({ owner: ctx.owner, where: at(list, row), status: 'followed-catalog',
        reason: 'Paired gear: its v1 copy only repeats the catalog\'s light, so it takes the catalog\'s v2 copy (as the paired-equipment sync does)' });
      continue;
    }
    const converted = convertRow(category(row), nested, row);
    if ('reason' in converted) {
      findings.push({ owner: ctx.owner, where: at(list, row), status: 'stays-v1', reason: `Paired gear: ${converted.reason}`, owners: converted.owners,
        ...converted.diagnostics.length && { diagnostics: converted.diagnostics } });
      continue;
    }
    if (row.automation !== undefined) row.automation = converted.automation;
    spellsOf(row).forEach((spell, i) => { if (spell.automation !== undefined) spell.automation = converted.spells![i]; });
    findings.push({ owner: ctx.owner, where: at(list, row), status: 'converted', reason: 'Paired gear: its own v1 copy converted (task M2)' });
  }
}

/** Task Q1's conversion of rows no catalog names, reported. */
function convertUnnamedRows(sheet: Row, ctx: SheetContext, findings: Finding[]): void {
  const silent = console.warn;
  console.warn = () => undefined;
  let reports;
  try { reports = convertStoredCopies(sheet as unknown as CharacterSheet, ctx.files); } finally { console.warn = silent; }
  for (const report of reports) {
    const where = `${report.list} "${report.name}"`;
    if (report.status === 'converted') findings.push({ owner: ctx.owner, where, status: 'converted', reason: 'Row no catalog names (as task Q1)' });
    else {
      const owners = report.status === 'held' ? ['L2'] : [...new Set([...(report.reason ?? '').matchAll(/owning tasks: ([^)]*)/g)]
        .flatMap(match => match[1].split(', ')))].sort();
      findings.push({ owner: ctx.owner, where, status: 'stays-v1', reason: report.reason, owners: owners.length ? owners : ['M'],
        ...report.diagnostics?.length && { diagnostics: report.diagnostics.map(message) } });
    }
  }
}

/** The v2 instance key of a v1 source key on an actor's sheet (rows must already carry instance IDs). */
function instanceKey(sheet: Row | undefined, v1Key: string): string | undefined {
  if (!sheet) return undefined;
  const matches = sourceInstances(sheet as unknown as CharacterSheet).filter(instance => instance.legacyKey === v1Key);
  return matches.length === 1 ? matches[0].key : undefined;
}

/** Every automation block of the sheet's rows (and grimoire spells) with its name, for the effect checks below. */
function sheetSourcesByName(sheet: Row): Array<{ name: string; automation: Json }> {
  return LISTS.flatMap(({ list }) => rowsOf(sheet, list).flatMap(row => [{ name: String(row.name), automation: row.automation },
    ...spellsOf(row).map(spell => ({ name: String(spell.name), automation: spell.automation }))]));
}

/**
 * Task RD3 (the J5 follow-up): a sheet that already holds a v2 feature with a party downtime grant (Martial Preparation) gets the
 * grant effect now, since the host applies it only when the feature is gained (its watch rule fires on the enter edge). The effect is
 * stored as the host's watch rule stores it (the definition without `duration`, plus id, until, source, sourceActorId, sourceKey and
 * empty params), so the host's party-link reconciliation and the exit rule find it by the feature's instance key. A sheet that already
 * holds the grant (a dismissed one is not re-applied by the rule either, but a held one is not doubled) is left alone.
 */
function addPartyGrants(sheet: Row, ctx: SheetContext, findings: Finding[]): string[] {
  const added: string[] = [];
  const effects: Json[] = Array.isArray(sheet.effects) ? sheet.effects : [];
  for (const { list } of LISTS) for (const row of rowsOf(sheet, list)) {
    const automation = row.automation;
    if (!hasRules(automation) || !Array.isArray((automation as Row).rules)) continue;
    const rule = ((automation as Row).rules as Json[]).find(item => isObject(item) && item.id === 'party-downtime-grant');
    const step = isObject(rule) && Array.isArray(rule.steps) ? rule.steps.find(item => isObject(item) && item.type === 'applyEffect') : undefined;
    const definition = isObject(step) && isObject(step.effect) ? step.effect : undefined;
    if (!definition || typeof definition.key !== 'string') continue;
    const where = `${list} "${String(row.name)}" (party grant)`;
    const key = instanceKey(sheet, `feat:${String(row.name)}`) ?? (typeof row.instanceId === 'string' ? row.instanceId : undefined);
    if (!key) {
      findings.push({ owner: ctx.owner, where, status: 'stays-v1', reason: 'The feature has no instance ID, so its party grant cannot be recorded; it is applied when the feature is next gained', owners: [] });
      continue;
    }
    if (effects.some(effect => isObject(effect) && effect.key === definition.key && effect.sourceKey === key)) continue;
    const { duration, ...rest } = structuredClone(definition) as Row;
    const id = `watch-${randomId()}`;
    added.push(id);
    effects.push({ ...rest, id, until: duration, source: String(row.name), sourceActorId: ctx.actor, sourceKey: key, params: {} } as Json);
    findings.push({ owner: ctx.owner, where, status: 'converted', reason: 'Party downtime grant recorded for the held feature (task RD3)' });
  }
  if (effects.length && !Array.isArray(sheet.effects)) sheet.effects = effects;
  return added;
}

/**
 * Task Z5: an active v1 Zone of Protection ends with the migration. v1's host kept the zone's rising Protection value (1 to 6) in the
 * caster's pool `protection`, marked the cast with a "Zone of Protection source" effect (`protectionZoneSource`) and gave each ally a
 * zone effect (`protectionZone`) that only v1's host advances. The converted card reads that pool as the zone's remaining steps, so the
 * zone is ended instead of reinterpreted: the caster's marker goes, its pool returns to 0 (no zone, as after v1's long rest) and every
 * v1 zone effect is removed; the caster casts it again with its v2 card. Returns the removed effect IDs and the pool's value before its reset, if it was reset
 * (expected changes of the verification).
 */
function endProtectionZones(sheet: Row, ctx: SheetContext, findings: Finding[]): { effects: string[]; pool?: number } {
  const removed: string[] = [];
  let pool: number | undefined;
  if (!Array.isArray(sheet.effects)) return { effects: removed, pool };
  const v1 = (effect: Json, field: string) => isObject(effect) && effect.key === undefined && effect[field] === true;
  const caster = sheet.effects.some((effect: Json) => v1(effect, 'protectionZoneSource'));
  sheet.effects = sheet.effects.filter((effect: Json) => {
    const marker = v1(effect, 'protectionZoneSource'), zone = v1(effect, 'protectionZone');
    if (!marker && !zone) return true;
    const row = effect as Row;
    removed.push(String(row.id));
    findings.push({ owner: ctx.owner, where: `effects "${String(row.name)}" (${String(row.id)})`, status: 'converted',
      reason: marker ? 'Active v1 Zone of Protection ended (its caster casts it again with the converted card)'
        : 'v1 Zone of Protection effect removed: the zone of its caster ends with the migration' });
    return false;
  });
  const resources = isObject(sheet.resources) ? sheet.resources : undefined;
  if (caster && resources && typeof resources.protection === 'number' && resources.protection !== 0) {
    findings.push({ owner: ctx.owner, where: 'pool protection', status: 'converted',
      reason: `Zone of Protection's Protection value ${String(resources.protection)} reset to 0 with the ended zone (the converted card counts remaining steps)` });
    pool = resources.protection;
    resources.protection = 0;
  }
  return { effects: removed, pool };
}

/** Stored effect instances: DM effects, Vitality and every other instance (task Q3). */
function convertEffects(sheet: Row, ctx: SheetContext, findings: Finding[]): void {
  if (!Array.isArray(sheet.effects)) return;
  const sources = sheetSourcesByName(sheet);
  sheet.effects = sheet.effects.map((effect: Json) => {
    if (!isObject(effect) || effect.key !== undefined || hasRules(effect.automation)) return effect;
    const where = `effects "${String(effect.name)}" (${String(effect.id)})`;
    const keep = (reason: string, owners: string[], diagnostics?: string[]) => {
      findings.push({ owner: ctx.owner, where, status: 'stays-v1', reason, owners, ...diagnostics?.length && { diagnostics } });
      return effect;
    };
    const special = effect.dmManaged !== undefined || effect.vitality !== undefined;
    if (!special) {
      // An effect a v1 source applied, or one a v1 source of the holder names, is read by v1 through its v1 fields (a counter it
      // advances, a stance it shifts, a pool it rolls): it converts once that source does. Until then it runs as before.
      // The applier is identified as sourceKey identifies it: by its v1 key when exactly one source of that sheet has it, else by name,
      // and then any v1 source of that name keeps the effect v1. A key that identifies no single source cannot convert below (the
      // effect stays v1 and is reported), so the two never disagree.
      const applying = typeof effect.sourceActorId === 'string' && effect.sourceActorId !== ctx.actor ? ctx.campaign.get(effect.sourceActorId) : sheet;
      const byKey = typeof effect.sourceKey === 'string' && applying
        ? sourceInstances(applying as unknown as CharacterSheet).filter(instance => instance.legacyKey === effect.sourceKey) : [];
      const appliers = byKey.length === 1 ? byKey : typeof effect.source === 'string' && applying
        ? sheetSourcesByName(applying).filter(source => source.name === effect.source && source.automation !== undefined) : [];
      const applier = appliers.find(source => isV1(source.automation));
      if (applier)
        return keep(`Applied by "${String(effect.source)}", which is still v1; it converts with that source, or ends at its duration (${String(effect.until ?? 'manual')})`,
          owningTasks(inspectAutomation(applier.automation)).filter(owner => owner !== 'A2'));
      const quoted = JSON.stringify(String(effect.name));
      const reader = sources.find(source => isV1(source.automation) && source.name !== effect.source && JSON.stringify(source.automation).includes(quoted));
      if (reader)
        return keep(`The v1 source "${reader.name}" names this effect and reads it by its v1 fields; it converts with that source, or ends at its duration (${String(effect.until ?? 'manual')})`,
          owningTasks(inspectAutomation(reader.automation)).filter(owner => owner !== 'A2'));
    }
    try {
      const converted = convertV1EffectInstance(effect, {
        sourceKey: (v1Key, sourceActorId) => v1Key.startsWith('effect:') && (sourceActorId === undefined || sourceActorId === ctx.actor)
          ? v1Key : instanceKey(sourceActorId === undefined || sourceActorId === ctx.actor ? sheet : ctx.campaign.get(sourceActorId), v1Key),
      });
      findings.push({ owner: ctx.owner, where, status: 'converted', reason: effect.dmManaged !== undefined ? 'DM effect (as task K6/Q2)'
        : effect.vitality !== undefined ? 'Vitality effect (as task I5)' : 'Effect instance (task Q3)' });
      return converted;
    } catch (error) {
      if (!(error instanceof CatalogValidationError)) throw error;
      const { id: _id, until: _until, source: _source, sourceActorId: _actor, sourceKey: _key, manualChanges: _changes, ...definition } = effect;
      const fieldOwners = owningTasks(inspectAutomation(definition, 'EffectDef'));
      const owners = error.diagnostics.some(d => /\/(sourceKey|manualChanges)$/.test(d.path)) ? ['Q'] : fieldOwners.length ? fieldOwners : ['M'];
      return keep('This effect instance cannot convert', owners, error.diagnostics.map(message));
    }
  });
}

/**
 * Task TX4: what the app still read from shown text gets its structured field. A class or heritage row without an `origin` gets the
 * one its stored source text names (`legacyFeatureOrigin`, as a load does); an effect named Vulnerable that is neither a token
 * condition nor the host's full-Stress effect is marked `vulnerable: true` (OnlineTokenConditions.markLegacyVulnerable, as the host's
 * load does). Rows whose source names no origin (written by hand) are left as they are.
 */
function structureShownTexts(sheet: Row, ctx: SheetContext, findings: Finding[]): void {
  for (const list of ['features', 'heritage']) for (const row of rowsOf(sheet, list)) {
    if (row.origin !== undefined) continue;
    const origin = legacyFeatureOrigin(row.source);
    if (!origin) continue;
    row.origin = origin;
    findings.push({ owner: ctx.owner, where: at(list, row), status: 'converted',
      reason: `Origin ${JSON.stringify(origin)} from its source "${String(row.source)}" (task TX4)` });
  }
  for (const effect of Array.isArray(sheet.effects) ? sheet.effects : []) {
    if (!isObject(effect) || effect.vulnerable !== undefined || isObject(effect.onlineCondition) || effect.appliedByFullStress === true
      || effect.id === 'full-stress:vulnerable' || typeof effect.name !== 'string' || effect.name.trim().toLowerCase() !== 'vulnerable') continue;
    effect.vulnerable = true;
    findings.push({ owner: ctx.owner, where: `effects "${effect.name}" (${String(effect.id)})`, status: 'converted',
      reason: 'Marked vulnerable: true, so full Stress keeps it as the character\'s Vulnerable (task TX4)' });
  }
}

/** Any v1 automation still on the sheet that no step above handles, by JSON Pointer. */
function residualV1(sheet: Row, ctx: SheetContext, findings: Finding[], reported: ReadonlySet<string>): void {
  const walk = (value: unknown, path: string, label: string): void => {
    if (Array.isArray(value)) { value.forEach((item, i) => walk(item, `${path}/${i}`, label)); return; }
    if (!isObject(value)) return;
    if (path === '/effects' || path.startsWith('/effects/')) return;
    for (const [key, item] of Object.entries(value)) {
      if (key === 'catalog') continue;
      const name = typeof value.name === 'string' ? value.name : label;
      if (key === 'automation' && isV1(item)) {
        if (!reported.has(name)) findings.push({ owner: ctx.owner, where: `${path}/automation ("${name}")`, status: 'stays-v1', owners: ['M'],
          reason: path.includes('attachmentBase') ? 'Pre-attachment copy of attached gear, restored when the attachment is removed'
            : 'v1 automation in a place the migration does not convert (custom, generated, paired, attached or borrowed gear)' });
      } else walk(item, `${path}/${key}`, name);
    }
  };
  walk(sheet, '', '');
}

// ----------------------------------------------------------------------------------------------------------- verification

export interface Observation {
  stats: Record<string, number>;
  state: Record<string, string>;
  problems: string[];
}

/** An effect's counter: v1 `counter.value`, or the v2 effect's `counter` state (saved, else its declared initial value). */
function effectCounter(c: CharacterSheet, effect: CharacterSheet['effects'][number]): unknown {
  const automation = (effect as { automation?: unknown }).automation;
  if (!hasRules(automation)) return effect.counter?.value;
  const saved = c.automationState?.sources[`effect:${effect.id}`]?.state?.counter;
  if (saved !== undefined) return saved;
  const declaration = (automation as { rules: Array<{ trigger: { type: string }; steps: Array<Record<string, unknown>> }> }).rules
    .flatMap(rule => rule.trigger.type === 'passive' ? rule.steps : []).find(step => step.type === 'state' && step.id === 'counter');
  return declaration?.initial;
}

/**
 * The saved uses, resources and state of a source that is still v1, as the browser mirrored them before task M2c (the retired
 * `automation-state.ts` v1 mirror, frozen here for the before-observation): `usage` counters under the IDs the v1 converter
 * declares, the v1 resource definitions' values in `resources`, and the reserved state slots its v1 shape owns. A v2 source
 * reads the same fields through its declarations (`syncAutomationState`), so the before and after observations compare equal.
 */
function v1Mirror(c: CharacterSheet, instances: readonly SourceInstance[], instance: SourceInstance)
  : { counters: Record<string, CounterState>; resources: Record<string, number>; state: Record<string, StateValue> } {
  const out = { counters: {} as Record<string, CounterState>, resources: {} as Record<string, number>, state: {} as Record<string, StateValue> };
  const local = (id: string) => /^[A-Za-z0-9_-]{1,128}$/.test(id) && !['__proto__', 'prototype', 'constructor'].includes(id);
  const finite = (value: unknown): value is number => typeof value === 'number' && Number.isFinite(value);
  const auto = isObject(instance.automation) ? instance.automation as Row : {};
  const effect = instance.effect as Row | undefined;
  const ids = (...groups: unknown[]) => new Set(groups.flatMap(group => Array.isArray(group) ? group : [])
    .flatMap(entry => isObject(entry) && typeof entry.id === 'string' ? [entry.id] : []));
  const actions = ids(auto.actions, auto.conditionalActions, effect?.actions);
  const triggers = ids(auto.rollTriggers, auto.conditionalRollTriggers, effect?.rollTriggers);
  const keys = new Set(instances.map(item => item.legacyKey));
  for (const [key, value] of Object.entries(isObject(c.usage) ? c.usage : {})) {
    if (!isObject(value) || !Number.isSafeInteger(value.used) || (value.used as number) < 0
      || !['rest', 'shortRest', 'longRest', 'scene', 'session'].includes(value.per as string)) continue;
    const counter = { used: value.used, per: value.per } as CounterState;
    let counterIds: string[];
    if (key === instance.legacyKey) counterIds = ['source'];
    else {
      const match = /^(.*):(action|roll|mitigation):([^:]*)$/.exec(key);
      if (!match || match[1] !== instance.legacyKey || !keys.has(match[1])) continue;
      const [, , kind, id] = match;
      counterIds = kind === 'roll' ? [`option-${id}`] : kind === 'mitigation' ? [`mitigation-${id}`] : [
        ...actions.has(id) || !triggers.has(id) ? [`action-${id}`] : [], ...triggers.has(id) ? [`trigger-${id}`] : []];
    }
    for (const id of counterIds) if (local(id) && !Object.hasOwn(out.counters, id)) out.counters[id] = { ...counter };
  }
  const strip = (id: string) => instance.prefix && id.startsWith(instance.prefix) ? id.slice(instance.prefix.length) : id;
  const resources = isObject(c.resources) ? c.resources as Row : {};
  for (const def of Array.isArray(effect ? effect.resources : auto.resources) ? (effect ? effect.resources : auto.resources) as unknown[] : []) {
    if (!isObject(def) || typeof def.id !== 'string') continue;
    const value = Object.hasOwn(resources, def.id) ? resources[def.id] : undefined;
    if (finite(value) && local(strip(def.id))) out.resources[strip(def.id)] = value;
  }
  const sheet = c as unknown as Row;
  const strings = (value: unknown) => Array.isArray(value) && value.every(item => typeof item === 'string') ? [...value as string[]] : undefined;
  const slots: Array<[string, unknown]> = [];
  if (Array.isArray(auto.stances)) slots.push(['knownStances', strings(sheet.knownStances)]);
  if (isObject(auto.unarmedWeapon)) slots.push(['unarmedTrait', typeof sheet.brawlerTrait === 'string' ? sheet.brawlerTrait : undefined]);
  if (Array.isArray(auto.elementChoice)) slots.push(['element', typeof sheet.element === 'string' ? sheet.element : undefined]);
  if (Array.isArray(auto.actions) && auto.actions.some(action => isObject(action) && action.specialAction === 'vitality'))
    slots.push(['vitalityBenefits', strings(sheet.vitalityBenefits)],
      ['vitalityEffectRemoved', typeof sheet.vitalityEffectRemoved === 'boolean' ? sheet.vitalityEffectRemoved : undefined]);
  if (instance.banishDifficulty !== undefined) slots.push(['banishDifficulty', finite(instance.banishDifficulty) ? instance.banishDifficulty : undefined]);
  for (const [id, value] of slots) if (value !== undefined) out.state[id] = value as StateValue;
  return out;
}

/**
 * The sheet loaded as the browser loads it (references resolved, compendium refresh, state sync), then observed. The derived
 * values come from the frozen v1-capable reference (migration-v1-reference.ts), so saved v1 data is read as v1 read it.
 */
export function observe(raw: Row, catalogs: readonly CatalogFile[], name: string): Observation {
  const sheet = structuredClone(raw);
  resolveReferences(sheet, catalogs);
  const c = normalizeSheet(sheet as unknown as CharacterSheet, name);
  const files = compendiumFiles(catalogs);
  updateCharacterAutomation(c, files);
  const problem = syncAutomationState(c);
  referenceSyncDerived(c);
  const d = referenceDerivedStats(c);
  const stats: Record<string, number> = { evasion: d.evasion, armorScore: d.armorSlots, majorThreshold: d.major, severeThreshold: d.severe,
    proficiency: d.proficiency, loadoutMax: d.loadoutMax, hpSlots: c.hp.slots, hpTotal: c.hp.total, stressSlots: c.stress.slots,
    stressTotal: c.stress.total, hopeSlots: c.hope.slots, armorSlots: c.armorTrack.slots };
  for (const trait of c.traits) stats[`trait.${trait.name}`] = referenceTraitTotal(c, trait.name);
  const state: Record<string, string> = {};
  // A source that is still v1 has no record of its own: its saved fields as the retired v1 mirror read them (v1Mirror).
  const records = { ...c.automationState?.sources };
  const instances = sourceInstances(c);
  for (const instance of instances) {
    if (records[instance.key] || automationKind(instance.automation) !== 'v1') continue;
    const mirror = v1Mirror(c, instances, instance);
    if (Object.keys(mirror.counters).length || Object.keys(mirror.resources).length || Object.keys(mirror.state).length)
      records[instance.key] = { source: { kind: instance.kind, name: instance.name }, ...mirror };
  }
  for (const [key, record] of Object.entries(records)) {
    const counters = Object.values(record.counters ?? {}).map(counter => `${counter.used}/${counter.per}`).sort();
    const resources = Object.values(record.resources ?? {}).map(String).sort();
    // An effect's state is its counter (v1 mirrors `counter.value`; a v2 effect reads its declared initial value until it first
    // changes): compared with the effects below, by value.
    // Task Z3: a v1 pool's dice are compared as effects (v1Mirror leaves them out; a v2 pool has no such state).
    const values = key.startsWith('effect:') ? [] : Object.entries(record.state ?? {})
      .map(([, value]) => JSON.stringify(value)).sort();
    if (counters.length || resources.length || values.length)
      state[`source ${record.source.name} (${key})`] = `uses ${counters.join(', ') || '-'}; resources ${resources.join(', ') || '-'}; state ${values.join(', ') || '-'}`;
  }
  for (const [pool, value] of Object.entries(c.resources ?? {})) state[`pool ${pool}`] = JSON.stringify(value);
  // Effects: none lost, same lifetime (I5's permanent Vitality is v1's edit-mode-only manual effect), same DM uses and counter.
  for (const effect of c.effects) {
    const until = effect.vitality && (effect.until as string) === 'permanent' ? 'manual' : effect.until ?? 'manual';
    const dm = dmEffectUses(c, effect);
    // Task Z3: a pool die's face (a v1 `dicePool` die's `counter.value`, a converted die's saved binding) instead of an effect counter.
    const face = effect.dicePool !== undefined ? effect.counter?.value : poolDieFace(c, effect);
    const counter = face === undefined ? effectCounter(c, effect) : undefined;
    state[`effect ${effect.name} (${effect.id})`] = [`until ${until}`, ...dm ? [`DM uses ${dm.remaining}/${dm.max}`] : [],
      ...face !== undefined ? [`die ${face}`] : [], ...counter !== undefined ? [`counter ${counter}`] : []].join('; ');
  }
  const problems = [...problem ? [problem] : [], ...sheetSources(c).problems.map(item => `${item.source}: ${item.message}`)];
  return { stats, state, problems };
}

/** The differences between two observations, one line each. */
export function differences(before: Observation, after: Observation): string[] {
  const out: string[] = [];
  for (const key of new Set([...Object.keys(before.stats), ...Object.keys(after.stats)]))
    if (before.stats[key] !== after.stats[key]) out.push(`${key}: ${before.stats[key]} before, ${after.stats[key]} after`);
  for (const key of new Set([...Object.keys(before.state), ...Object.keys(after.state)]))
    if (before.state[key] !== after.state[key]) out.push(`${key}: ${before.state[key] ?? 'none'} before, ${after.state[key] ?? 'none'} after`);
  for (const problem of after.problems) if (!before.problems.includes(problem)) out.push(`new problem: ${problem}`);
  return out;
}

// ------------------------------------------------------------------------------------------------------------------ plan

const serializeSheet = (json: Row, original: string): string => {
  const eol = original.includes('\r\n') ? '\r\n' : '\n';
  const pretty = /^\{\s*\n/.test(original);
  const text = pretty ? JSON.stringify(json, null, 2).replace(/\n/g, eol) : JSON.stringify(json);
  return original.endsWith('\n') ? `${text}${eol}` : text;
};

/** Reads everything, converts it in memory and verifies every character. Writes nothing. */
export function planMigration(options: MigrationOptions): MigrationPlan {
  const blockers: string[] = [];
  const catalogsBefore = readCatalogs(options.catalogs);
  if (!catalogsBefore.length) blockers.push(`No catalog files found in ${options.catalogs}`);
  const shippedFolder = resolve(options.shipped ?? CATALOG_DIRECTORY);
  const sameFolder = shippedFolder === resolve(options.catalogs);
  const shipped = sameFolder ? catalogsBefore : readCatalogs(shippedFolder);

  // Catalogs first: the converted Customize copies and entries are what linked sheet rows follow.
  const catalogs: CatalogPlan[] = [];
  const catalogsAfter: CatalogFile[] = catalogsBefore.map(file => {
    const { plan, replacements } = planCatalog(file, shipped);
    catalogs.push(plan);
    if (!replacements.length) return file;
    const seen = new Set<unknown>();
    let duplicated = false;
    for (const entry of file.json.entries as Json[]) {
      const id = isObject(entry) ? entry.id : undefined;
      if (seen.has(id)) { duplicated = true; blockers.push(`Catalog ${file.name}: the entry id "${String(id)}" appears more than once; fix the file by hand, then run the migration again`); }
      seen.add(id);
    }
    if (duplicated) return file;
    const text = replaceAutomationTexts(file.text, replacements);
    const json = JSON.parse(text) as Row;
    plan.after = text;
    if (file.folder) plan.changes = changesFromCombinedText(file.folder, text);
    return { ...file, text, json };
  });

  const { sheets, blockers: sheetBlockers } = readSheets(options.campaigns);
  blockers.push(...sheetBlockers);
  if (!sheets.length && !sheetBlockers.length) blockers.push(`No characters found in ${options.campaigns}: check the data folder (or --campaigns)`);
  const filesAfter = compendiumFiles(catalogsAfter);
  const names = catalogNameSet(catalogsAfter);
  const characters: CharacterPlan[] = [];
  const byCampaign = new Map<string, Map<string, Row>>();
  for (const sheet of sheets) {
    const campaign = byCampaign.get(sheet.campaign) ?? new Map<string, Row>();
    campaign.set(sheet.actor, sheet.json);
    byCampaign.set(sheet.campaign, campaign);
  }
  // Rows convert first on every sheet of a campaign, so an effect's applying source is judged by its converted form.
  const converted = new Map<SheetFile, { json: Row; findings: Finding[] }>();
  for (const sheet of sheets) {
    const owner = `character ${sheet.campaign}/${sheet.actor} (${sheet.name})`;
    const json = structuredClone(sheet.json);
    const ctx: SheetContext = { owner, catalogs: catalogsAfter, files: filesAfter, names, actor: sheet.actor, campaign: new Map() };
    const findings: Finding[] = [];
    followCatalog(json, ctx, findings);
    convertPairedGear(json, ctx, findings);
    convertUnnamedRows(json, ctx, findings);
    converted.set(sheet, { json, findings });
  }
  const rowsDone = new Map<string, Map<string, Row>>();
  for (const [sheet, { json }] of converted) {
    const campaign = rowsDone.get(sheet.campaign) ?? new Map<string, Row>();
    campaign.set(sheet.actor, json);
    rowsDone.set(sheet.campaign, campaign);
  }
  for (const [sheet, { json, findings }] of converted) {
    const owner = `character ${sheet.campaign}/${sheet.actor} (${sheet.name})`;
    const ctx: SheetContext = { owner, catalogs: catalogsAfter, files: filesAfter, names, actor: sheet.actor, campaign: rowsDone.get(sheet.campaign)! };
    const zones = endProtectionZones(json, ctx, findings);
    convertEffects(json, ctx, findings);
    const granted = [...addPartyGrants(json, ctx, findings), ...zones.effects];
    const reported = new Set(findings.filter(finding => finding.status !== 'converted' && finding.status !== 'followed-catalog')
      .map(finding => /"(.*)"/.exec(finding.where)?.[1] ?? ''));
    residualV1(json, ctx, findings, reported);
    structureShownTexts(json, ctx, findings);
    const changed = !same(json, sheet.json);
    const plan: CharacterPlan = { file: sheet.path, campaign: sheet.campaign, actor: sheet.actor, name: sheet.name, before: sheet.text,
      findings, differences: [], verified: true };
    if (changed) plan.after = serializeSheet(json, sheet.text);
    // Verification: the stored sheet with the catalogs as they were, against the converted sheet with the converted catalogs.
    try {
      const before = observe(sheet.json, catalogsBefore, sheet.name);
      const after = observe(json, catalogsAfter, sheet.name);
      // The grants this migration records are expected changes of the effect list, not a verification failure.
      // So is an ended v1 Zone of Protection (its effects and its caster's pool, task Z5).
      plan.differences = differences(before, after).filter(line => !granted.some(id => line.includes(`(${id}):`))
        && !(zones.pool !== undefined && (line.startsWith('pool protection:')
          || line.endsWith(`: uses -; resources ${zones.pool}; state - before, none after`))));
      if (plan.differences.length) {
        // Tell the sheet's own conversion apart from the catalogs': the unchanged sheet against the converted catalogs.
        const catalogOnly = differences(before, observe(sheet.json, catalogsAfter, sheet.name));
        if (catalogOnly.length)
          blockers.push(`${owner}: the catalog conversion alone changes this character (${catalogOnly.join('; ')}); nothing is written`);
        plan.verified = false;
        findings.push({ owner, where: 'whole sheet', status: 'verification',
          reason: `Derived values or state differ after the conversion; ${options.force ? 'written anyway (--force)' : 'the character is left unchanged'}`,
          diagnostics: plan.differences });
        if (!options.force) delete plan.after;
      }
    } catch (error) {
      plan.verified = false;
      plan.differences = [`cannot verify: ${(error as Error).message}`];
      findings.push({ owner, where: 'whole sheet', status: 'verification', reason: `Cannot be verified (${(error as Error).message}); the character is left unchanged`,
        diagnostics: plan.differences });
      delete plan.after;
      blockers.push(`${owner}: cannot be verified (${(error as Error).message}); nothing is written`);
    }
    characters.push(plan);
  }
  return { characters, catalogs, blockers };
}

// ---------------------------------------------------------------------------------------------------------- report, write

const STATUS_TEXT: Record<Finding['status'], string> = {
  converted: 'converted', 'followed-catalog': 'follows catalog', 'stays-v1': 'NOT CONVERTED', 'catalog-v1': 'catalog entry still v1',
  verification: 'VERIFICATION',
};

/** The human-readable report: per character and catalog, what changes and what stays, with reasons and owners. */
export function renderReport(plan: MigrationPlan, mode: 'dry run' | 'migration', extra: string[] = []): string {
  const lines: string[] = [`Automation v2 data migration (${mode})`, ''];
  if (plan.blockers.length) lines.push('Stopped; nothing is written:', ...plan.blockers.map(item => `  - ${item}`), '');
  const section = (title: string, findings: Finding[], changes: boolean) => {
    lines.push(`${title}: ${changes ? 'changes' : 'no change'}`);
    for (const finding of findings) {
      lines.push(`  [${STATUS_TEXT[finding.status]}] ${finding.where}${finding.reason ? ` - ${finding.reason}` : ''}${finding.owners?.length
        ? ` (owner: ${finding.owners.join(', ')})` : ''}`);
      for (const diagnostic of (finding.diagnostics ?? []).slice(0, 8)) lines.push(`      ${diagnostic}`);
    }
  };
  for (const catalog of plan.catalogs) if (catalog.findings.length || catalog.after) section(`Catalog ${basename(catalog.file)}`, catalog.findings, !!catalog.after);
  for (const character of plan.characters) {
    section(`Character ${character.name} (campaign ${character.campaign}, ${character.actor}.json)`, character.findings, !!character.after);
    lines.push(`  verification: ${character.verified ? 'derived values, uses, pools and state equal before and after' : character.differences.join('; ')}`);
  }
  const all = [...plan.catalogs, ...plan.characters].flatMap(item => item.findings);
  const count = (status: Finding['status']) => all.filter(finding => finding.status === status).length;
  lines.push('', `Summary: ${count('converted')} converted, ${count('followed-catalog')} follow their catalog copy, ${count('stays-v1')} not converted, `
    + `${count('catalog-v1')} follow a catalog entry that is still v1, ${count('verification')} verification problem(s); `
    + `${[...plan.catalogs, ...plan.characters].filter(item => item.after).length} file(s) to change.`, ...extra);
  return `${lines.join('\n')}\n`;
}

const stamp = (now: Date) => now.toISOString().replace(/[:.]/g, '-');

interface Manifest { created: string; files: Array<{ target: string; backup: string; before: string; after: string }> }

/** Plans, then (unless dry run) backs up every file to change, writes the converted files and checks what was written. */
export function migrate(options: MigrationOptions): MigrationResult {
  const plan = planMigration(options);
  // A category folder changes entry file by entry file (task C1); everything else is one file.
  const changes = [...plan.catalogs, ...plan.characters].filter(item => item.after !== undefined && item.after !== item.before)
    .flatMap((item): Array<{ file: string; before: string; after?: string }> => 'changes' in item && item.changes
      ? item.changes.map(change => ({ file: change.path, before: change.before!, after: change.after })) : [item]);
  if (options.dryRun || plan.blockers.length || !changes.length) {
    const note = options.dryRun ? ['Dry run: nothing was written.'] : plan.blockers.length ? ['Nothing was written.'] : ['Nothing to change.'];
    return { ...plan, written: [], report: renderReport(plan, options.dryRun ? 'dry run' : 'migration', note) };
  }
  const folder = join(options.backups, `automation-v2-${stamp(options.now ?? new Date())}`);
  mkdirSync(folder, { recursive: true });
  const manifest: Manifest = { created: (options.now ?? new Date()).toISOString(), files: [] };
  // Back up everything first; a file that changed since it was read stops the migration before anything is written.
  for (const change of changes) {
    const current = readFileSync(change.file, 'utf8');
    if (current !== change.before) throw new Error(`${change.file} changed while the migration ran; nothing was written. Close the app and run again.`);
    const backup = join(folder, `${manifest.files.length}-${basename(change.file)}`);
    copyFileSync(change.file, backup);
    if (readFileSync(backup, 'utf8') !== change.before) throw new Error(`Backup of ${change.file} could not be verified; nothing was written.`);
    manifest.files.push({ target: resolve(change.file), backup: relative(folder, backup), before: sha256(change.before), after: sha256(change.after!) });
  }
  writeFileSync(join(folder, 'manifest.json'), `${JSON.stringify(manifest, null, 2)}\n`);
  const written: string[] = [];
  for (const change of changes) {
    const temp = `${change.file}.migration.tmp`;
    try {
      writeFileSync(temp, change.after!);
      if (readFileSync(change.file, 'utf8') !== change.before) throw new Error(`${change.file} changed while the migration ran`);
      renameSync(temp, change.file);
      if (readFileSync(change.file, 'utf8') !== change.after) throw new Error(`${change.file} was not written as planned`);
    } catch (error) {
      try { rmSync(temp, { force: true }); } catch { /* a leftover that is not a file: leave it */ }
      throw new Error(`${(error as Error).message}. ${written.length} of ${changes.length} file(s) were already written. The backup is in ${folder}; `
        + `put everything back with: npm run automation:migrate-data -- --restore "${folder}"`);
    }
    written.push(change.file);
  }
  const report = renderReport(plan, 'migration', [`Backup: ${folder}`, `Restore with: npm run automation:migrate-data -- --restore "${folder}"`]);
  writeFileSync(join(folder, 'report.txt'), report);
  return { ...plan, written, backup: folder, report };
}

/** Puts back every file of a backup folder. A file changed since the migration is skipped unless `force`. */
export function restore(folder: string, force = false): { restored: string[]; skipped: string[] } {
  const manifest = JSON.parse(readFileSync(join(folder, 'manifest.json'), 'utf8')) as Manifest;
  const restored: string[] = [];
  const skipped: string[] = [];
  // Every backup file must still be what the migration saved (its `before` hash): refuse before anything is written.
  for (const file of manifest.files) {
    const saved = join(folder, file.backup);
    if (!existsSync(saved) || sha256(readFileSync(saved, 'utf8')) !== file.before)
      throw new Error(`Backup file ${saved} is missing or does not match the manifest; nothing was restored`);
  }
  for (const file of manifest.files) {
    const current = existsSync(file.target) ? sha256(readFileSync(file.target, 'utf8')) : undefined;
    if (current !== file.after && current !== file.before && !force) { skipped.push(file.target); continue; }
    mkdirSync(dirname(file.target), { recursive: true });
    const temp = `${file.target}.migration.tmp`;
    copyFileSync(join(folder, file.backup), temp);
    renameSync(temp, file.target);
    restored.push(file.target);
  }
  return { restored, skipped };
}

const USAGE = `Usage (from the web folder):
  npm run automation:migrate-data -- <data folder> [--dry-run] [--campaigns <dir>] [--catalogs <dir>] [--backups <dir>] [--force]
  npm run automation:migrate-data -- --restore <backup folder> [--force]
<data folder> holds dmmap-campaigns and dmmap-daggerheart (the folder of the settings file).`;

export function main(argv: string[], log: (text: string) => void = text => process.stdout.write(text)): number {
  const flags = new Map<string, string | true>();
  const positional: string[] = [];
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--') continue;
    if (['--dry-run', '--force'].includes(arg)) flags.set(arg, true);
    else if (['--campaigns', '--catalogs', '--backups', '--restore', '--shipped'].includes(arg) && argv[i + 1] !== undefined) flags.set(arg, argv[++i]);
    else if (arg.startsWith('--')) { log(`Unknown option ${arg}\n${USAGE}\n`); return 2; }
    else positional.push(arg);
  }
  try {
    if (flags.has('--restore')) {
      const { restored, skipped } = restore(String(flags.get('--restore')), flags.has('--force'));
      log(`Restored ${restored.length} file(s).\n${restored.map(file => `  ${file}\n`).join('')}`);
      if (skipped.length) log(`Skipped ${skipped.length} file(s) changed since the migration (use --force to overwrite):\n${skipped.map(file => `  ${file}\n`).join('')}`);
      return skipped.length ? 1 : 0;
    }
    const data = positional[0];
    const campaigns = flags.get('--campaigns') ?? (data ? join(data, 'dmmap-campaigns') : undefined);
    const catalogs = flags.get('--catalogs') ?? (data ? join(data, 'dmmap-daggerheart') : undefined);
    if (typeof campaigns !== 'string' || typeof catalogs !== 'string') { log(`${USAGE}\n`); return 2; }
    const backups = flags.get('--backups') ?? join(data ?? dirname(resolve(campaigns)), 'automation-v2-migration-backups');
    const result = migrate({ campaigns, catalogs, backups: String(backups), dryRun: flags.has('--dry-run'), force: flags.has('--force'),
      ...typeof flags.get('--shipped') === 'string' && { shipped: flags.get('--shipped') as string } });
    log(result.report);
    return result.blockers.length ? 1 : 0;
  } catch (error) {
    log(`Migration failed: ${(error as Error).message}\n`);
    return 1;
  }
}
