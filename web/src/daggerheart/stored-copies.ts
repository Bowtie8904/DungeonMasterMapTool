// Automation v2 task Q1: on-load conversion of v1 automation stored on a character sheet that no catalog entry refreshes.
// Contract: docs/AUTOMATION_V2.md (task Q), docs/AUTOMATION_V2_SCHEMA.md "Stored copies (Q1)".
//
// A sheet row normally follows the compendium: the browser's refresh (persist.ts) and the host's hydration
// (CatalogSheets, OnlineSessionServer.preferCatalogCopies) give it the catalog copy, which task R3 rewrote as v2 where it
// converts. A row that no catalog entry names (a card, feature or piece of equipment from a removed, renamed or external
// catalog, or a hand-made sheet) keeps its own stored copy, and the host reads that stored copy in every scope: its stat
// totals read the row, and its action-scope lookup (`HostCatalog.Snapshot.automation`) falls back to the row because no
// catalog indexes the name. Such a row is converted here, as a whole (its own automation and every spell's convert, or
// none do: the loader's conversion mode), and the converted copy is saved with the sheet by the load's own save. The host
// then reads the same v2 copy through the P4 accessor, so one source is never v1 in one runtime and v2 in the other.
//
// Every other stored copy is left alone, because the host reads a different copy or protects it (see the schema
// reference): rows linked to a catalog entry or whose name a catalog indexes, Copycat's borrowed card (host-owned and
// rebuilt from the catalog), custom and generated rows, gear with attachments or a paired row, stored effect instances
// (host-protected DM effects are converted by the host on hydration, DmCustomEffects.migrateStored, task Q2; other
// campaign effects carry effect-instance data, task Q3) and Customize-copy catalog entries (the DM compendium converts them
// and the host rewrites its catalog file, customized-copies.ts, task Q2).

import { automationKind } from '../automation-v2/catalog';
import { holdBackRuleReason } from '../automation-v2/hold-back';
import { isObject, type Diagnostic } from '../automation-v2/diagnostics';
import type { Automation } from '../automation-v2/v1-types';
import type { CharacterSheet, Feature } from './data';
import { featureRollOrigin } from './engine';
import { loadCompendiumFile } from './catalog-loader';
import type { CompendiumFile } from './compendium';

/** What happened to one stored copy on load. */
export interface StoredCopyReport {
  /** The sheet list (`features`, `loadout`, `activeArmor`, ...) and the row's name. */
  list: string;
  name: string;
  /** `converted`: now v2; `legacy`: a source cannot convert, the whole row stays v1; `held`: converts, but a live path reads only v1. */
  status: 'converted' | 'legacy' | 'held';
  /** Why the row stays v1 (`legacy` and `held`). */
  reason?: string;
  diagnostics?: readonly Diagnostic[];
}

interface Conversion {
  /** The row's converted automation, then each spell's, in order (`undefined` where the row or spell had none). */
  automations?: Array<unknown>;
  status: StoredCopyReport['status'];
  reason?: string;
  diagnostics?: readonly Diagnostic[];
}

type Row = { name?: unknown; automation?: Automation; spells?: Array<{ name?: unknown; automation?: Automation }>; [key: string]: unknown };

/**
 * Converted results by row content (category and the row's sources), so the conversion runs once per distinct stored copy,
 * not on every load, save or render, and a copy that stays v1 is diagnosed once. Bounded; the oldest result goes first.
 */
const cache = new Map<string, Conversion>();
const CACHE_LIMIT = 256;
const reports = new WeakMap<CharacterSheet, StoredCopyReport[]>();

/** The reports of the sheet's last stored-copy conversion (rows that converted or stay v1); empty when none applied. */
export function storedCopyReports(c: CharacterSheet): readonly StoredCopyReport[] {
  return reports.get(c) ?? [];
}

/**
 * Every name any catalog object carries (entries, features, spells, nested effects, `_editorOriginal` snapshots). The host
 * indexes catalog automation by the name of every object that has one, in every file; any named object is a superset of that,
 * so a row is converted only when the host cannot be reading a catalog copy of it.
 */
export function catalogNames(files: readonly CompendiumFile[]): Set<string> {
  const names = new Set<string>();
  const walk = (value: unknown): void => {
    if (Array.isArray(value)) value.forEach(walk);
    else if (isObject(value)) {
      if (typeof value.name === 'string') names.add(value.name);
      Object.values(value).forEach(walk);
    }
  };
  files.forEach(walk);
  return names;
}

const hasV1 = (automation: unknown) => automation !== undefined && automationKind(automation) === 'v1';

/** The category whose converter rules a row follows, and whether its automation is an entry's (cards, equipment) or a feature's. */
const LISTS: ReadonlyArray<{ list: keyof CharacterSheet; category: (row: Row) => string; nested: boolean }> = [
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

/** Whether the host reads this row only through its stored copy, so a converted copy reaches both runtimes alike. */
function eligible(row: Row, names: ReadonlySet<string>): boolean {
  if (typeof row.name !== 'string' || !/\S/.test(row.name) || names.has(row.name)) return false;
  // Linked rows follow their catalog entry (CatalogSheets); custom rows are player-authored; generated weapons are rebuilt
  // by code; attached gear and paired rows are kept in step with another row; Copycat's borrowed card is host-owned.
  for (const key of ['catalog', 'custom', 'generated', 'attachments', 'attachmentBase', 'pairedItem', 'pairedWeapon', 'witchTalisman', 'linkedItem', 'borrowedCard'])
    if (row[key] !== undefined && row[key] !== false) return false;
  const spells = Array.isArray(row.spells) ? row.spells : [];
  if (spells.some(spell => !isObject(spell) || typeof spell.name !== 'string' || names.has(spell.name))) return false;
  return hasV1(row.automation) || spells.some(spell => hasV1(spell.automation));
}

/**
 * `origin` (task TX3a) is the origin the sheet shows a class or heritage feature row with (`featureRollOrigin`): the conversion
 * writes the row's texts with it, as the sheet titled them.
 */
function convert(category: string, nested: boolean, row: Row, origin?: string): Conversion {
  const spells = Array.isArray(row.spells) ? row.spells : [];
  const sources = { name: row.name, ...row.automation !== undefined && { automation: row.automation },
    ...spells.length && { spells: spells.map(spell => ({ name: spell.name, ...spell.automation !== undefined && { automation: spell.automation } })) } };
  const key = `${category}\u0000${nested}\u0000${origin ?? ''}\u0000${JSON.stringify(sources)}`;
  const cached = cache.get(key);
  if (cached) return cached;
  let result: Conversion;
  const held = holdBackRuleReason(sources);
  if (held) result = { status: 'held', reason: held };
  else {
    // A nested row is a feature of its origin (without one, of an entry of its own name, which names no origin).
    const entry = nested ? { id: 'stored-copy', name: origin || row.name, features: [sources] } : { id: 'stored-copy', ...sources };
    const load = loadCompendiumFile({ format: 'dmmap-daggerheart', version: 1, category, label: category, entries: [entry] }, category, { convert: true });
    const blocked = load.sources.filter(source => source.status !== 'converted' && source.status !== 'v2');
    if (blocked.length) {
      const diagnostics = [...load.legacy.flatMap(source => source.diagnostics), ...load.problems.flatMap(problem => problem.diagnostics)];
      const owners = [...new Set(load.legacy.flatMap(source => source.owners))].sort();
      result = { status: 'legacy', diagnostics,
        reason: `${blocked.length} of ${load.sources.length} automation source(s) cannot convert${owners.length ? ` (owning tasks: ${owners.join(', ')})` : ''}` };
    } else {
      const converted = (nested ? load.file.entries[0].features![0] : load.file.entries[0]) as unknown as Row;
      result = { status: 'converted', automations: [converted.automation, ...(converted.spells ?? []).map(spell => spell.automation)] };
    }
  }
  if (cache.size >= CACHE_LIMIT) cache.delete(cache.keys().next().value!);
  cache.set(key, result);
  if (result.status !== 'converted')
    console.warn(`Stored automation of "${String(row.name)}" stays v1: ${result.reason}${result.diagnostics?.length
      ? `\n${result.diagnostics.slice(0, 5).map(d => `${d.path}: ${d.message}`).join('\n')}` : ''}`);
  return result;
}

/**
 * Task M2: converts one stored row's own v1 copy in place (as a whole: its automation and its spells' convert, or nothing changes),
 * for rows the sheet keeps in step with a catalog pair (paired gear). Returns the conversion's status.
 */
export function convertStoredRow(row: Row, category: string, nested = false): StoredCopyReport['status'] | undefined {
  if (!isObject(row) || !(hasV1(row.automation) || (row.spells ?? []).some(spell => hasV1(spell?.automation)))) return undefined;
  const result = convert(category, nested, row);
  if (result.status !== 'converted') return result.status;
  const [own, ...spells] = structuredClone(result.automations!);
  if (own !== undefined) row.automation = own as Automation;
  (row.spells ?? []).forEach((spell, i) => { if (spells[i] !== undefined) spell.automation = spells[i] as Automation; });
  return 'converted';
}

/**
 * Converts, in place, every v1 stored copy on the sheet that only the stored copy defines (see the file comment). `files` must be
 * every compendium category the host serves (`refreshCharacterAutomation` reads the whole index), since a row is converted only
 * when no catalog names it. Each row converts as a whole or stays v1 unchanged. Rows keep their `instanceId`, and their saved
 * state (`usage`, `resources`, effects) is left to the following `syncAutomationState`, which seeds the v2 source's counters and
 * state from it (task B). Returns, and remembers for `storedCopyReports`, what happened to each eligible row.
 */
export function convertStoredCopies(c: CharacterSheet, files: readonly CompendiumFile[]): StoredCopyReport[] {
  const out: StoredCopyReport[] = [];
  // Without a served catalog (no compendium folder) nothing says which copy the host reads; every row stays as saved.
  if (!files.length) { reports.set(c, out); return out; }
  const names = catalogNames(files);
  for (const { list, category, nested } of LISTS) {
    const value = c[list] as unknown;
    const rows = (Array.isArray(value) ? value : isObject(value) ? [value] : []) as Row[];
    for (const row of rows) {
      if (!isObject(row) || !eligible(row, names)) continue;
      const result = convert(category(row), nested, row, nested && typeof row.source === 'string' ? featureRollOrigin(c, row as unknown as Feature) : undefined);
      out.push({ list, name: row.name as string, status: result.status, ...result.reason !== undefined && { reason: result.reason },
        ...result.diagnostics !== undefined && { diagnostics: result.diagnostics } });
      if (result.status !== 'converted') continue;
      const [own, ...spells] = structuredClone(result.automations!);
      if (own !== undefined) row.automation = own as Automation;
      (row.spells ?? []).forEach((spell, i) => { if (spells[i] !== undefined) spell.automation = spells[i] as Automation; });
    }
  }
  reports.set(c, out);
  return out;
}
