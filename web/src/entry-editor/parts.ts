// Task CE7: an entry's parts in the Basics tab: the features of a class, subclass, ancestry, community or transformation, the
// spells of a grimoire and the single feature of an armor or weapon. The GM adds, renames, moves and removes them here.
//
// Characters link a learned class or heritage feature by its identity (CatalogFiles.featureId): its `_catalogFeatureId` when it has
// one, else a hash of the entry id, its position and its name. A saved character sheet stores such a feature as a reference to that
// identity (SheetReferences), so a feature whose position or name changes without a `_catalogFeatureId` would no longer be found
// and characters would lose it. Before a saved feature is renamed or moved, the editor writes down its current identity
// as its `_catalogFeatureId` (the field the host already honours), so every character keeps it. A saved feature can be removed
// after a confirmation that says what characters lose: the host drops a learned feature whose entry no longer has it, with its
// uses and saved state, the next time the sheet loads (RemovedFeatures). One added since the last save is removed with a lighter
// note, since no character has it yet. A new feature gets its own `_catalogFeatureId` (`randomId`) right away. Spells and an equipment feature are copied whole onto the sheet: removing one only
// changes the copies that still match the catalog.

import { isObject } from '../automation-v2/diagnostics';
import { randomId } from '../random-id';
import { automationSources, getAt, splitPointer, type EntryModel } from './model';

export type PartList = 'features' | 'spells';

/** The categories whose entries hold a list of features. */
export const FEATURE_CATEGORIES: ReadonlySet<string> = new Set(['classes', 'ancestries', 'communities', 'transformations']);
/** The categories whose entries hold one feature (`feature {name, text}`). */
export const SINGLE_FEATURE_CATEGORIES: ReadonlySet<string> = new Set(['armor', 'weapons']);

/** The part lists an entry can hold: features for the feature categories, spells for a grimoire (or a card that has spells). */
export function partLists(category: string, entry: Record<string, unknown>): PartList[] {
  if (FEATURE_CATEGORIES.has(category)) return ['features'];
  if (category === 'domain-cards' && (entry.cardType === 'Grimoire' || Array.isArray(entry.spells))) return ['spells'];
  return [];
}

/** Whether the entry can hold a single feature. */
export const hasSingleFeature = (category: string): boolean => SINGLE_FEATURE_CATEGORIES.has(category);

// ------------------------------------------------------------------------------------------------------------ identity

/** MD5 of UTF-8 bytes (RFC 1321). */
function md5(bytes: Uint8Array): Uint8Array {
  const shifts = [7, 12, 17, 22, 5, 9, 14, 20, 4, 11, 16, 23, 6, 10, 15, 21];
  const k = Array.from({ length: 64 }, (_, i) => Math.floor(Math.abs(Math.sin(i + 1)) * 2 ** 32) >>> 0);
  const length = ((bytes.length + 8) >>> 6) + 1 << 6;
  const data = new Uint8Array(length);
  data.set(bytes);
  data[bytes.length] = 0x80;
  const bits = bytes.length * 8;
  const view = new DataView(data.buffer);
  view.setUint32(length - 8, bits >>> 0, true);
  view.setUint32(length - 4, Math.floor(bits / 2 ** 32), true);
  let [a0, b0, c0, d0] = [0x67452301, 0xefcdab89, 0x98badcfe, 0x10325476];
  for (let offset = 0; offset < length; offset += 64) {
    let [a, b, c, d] = [a0, b0, c0, d0];
    for (let i = 0; i < 64; i++) {
      let f: number, g: number;
      if (i < 16) { f = b & c | ~b & d; g = i; }
      else if (i < 32) { f = d & b | ~d & c; g = (5 * i + 1) % 16; }
      else if (i < 48) { f = b ^ c ^ d; g = (3 * i + 5) % 16; }
      else { f = c ^ (b | ~d); g = 7 * i % 16; }
      const sum = (a + f + k[i] + view.getUint32(offset + g * 4, true)) >>> 0;
      const shift = shifts[(i >>> 4) * 4 + i % 4];
      [a, d, c] = [d, c, b];
      b = (b + (sum << shift | sum >>> 32 - shift)) >>> 0;
    }
    a0 = (a0 + a) >>> 0; b0 = (b0 + b) >>> 0; c0 = (c0 + c) >>> 0; d0 = (d0 + d) >>> 0;
  }
  const out = new Uint8Array(16);
  const result = new DataView(out.buffer);
  [a0, b0, c0, d0].forEach((word, i) => result.setUint32(i * 4, word, true));
  return out;
}

/** Java's `UUID.nameUUIDFromBytes` (MD5, version 3). */
function nameUuid(text: string): string {
  const bytes = md5(new TextEncoder().encode(text));
  bytes[6] = bytes[6] & 0x0f | 0x30;
  bytes[8] = bytes[8] & 0x3f | 0x80;
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

const asText = (value: unknown): string => typeof value === 'string' ? value : typeof value === 'number' || typeof value === 'boolean' ? String(value) : '';

/** The identity characters link a feature by (`CatalogFiles.featureId`). */
export function featureIdentity(entryId: unknown, feature: Record<string, unknown>, index: number): string {
  const own = asText(feature._catalogFeatureId);
  return own.trim() ? own : nameUuid(`${asText(entryId)}:features:${index}:${asText(feature.name)}`);
}

/** The identities of the features as the entry was loaded or last saved: the ones characters can have. */
function savedIdentities(model: EntryModel): Set<string> {
  const original = model.original;
  const list = Array.isArray(original.features) ? original.features : [];
  return new Set(list.flatMap((item, i) => isObject(item) ? [featureIdentity(original.id, item, i)] : []));
}

/**
 * Writes down a saved feature's identity before its name or position changes, so characters keep it (nothing for a feature that
 * already carries one, or one added since the last save).
 */
export function keepIdentity(model: EntryModel, index: number): void {
  const feature = model.get(`/features/${index}`);
  if (!isObject(feature) || asText(feature._catalogFeatureId).trim()) return;
  const id = featureIdentity(model.original.id, feature, index);
  if (savedIdentities(model).has(id)) model.set(`/features/${index}/_catalogFeatureId`, id);
}

/** The parts the GM added in this editing session (until they are saved). */
const added = new WeakSet<object>();

/** Whether a part may be removed: any spell or feature. */
export function removable(model: EntryModel, list: PartList, index: number): boolean {
  return isObject(model.get(`/${list}/${index}`));
}

/** Whether characters can have this feature: it was in the entry as loaded or last saved (not added since). */
export function savedFeature(model: EntryModel, index: number): boolean {
  const feature = model.get(`/features/${index}`);
  if (!isObject(feature)) return false;
  return !added.has(feature) || savedIdentities(model).has(featureIdentity(model.original.id, feature, index));
}

/**
 * A new part: the name and text the GM fills in (both required, never prefilled), a class feature's kind, and a new feature's own
 * identity, so renaming or moving it later never detaches it from characters.
 */
function newPart(model: EntryModel, list: PartList): Record<string, unknown> {
  const part: Record<string, unknown> = { name: '', text: '' };
  if (list === 'features' && model.category === 'classes') part.type = model.entry.kind === 'subclass' ? 'subclass' : 'class';
  if (list === 'features') part._catalogFeatureId = randomId();
  return part;
}

/** Adds a part at the end of its list; returns its index. */
export function addPart(model: EntryModel, list: PartList): number {
  const index = model.insert(`/${list}`, newPart(model, list));
  const part = model.get(`/${list}/${index}`);
  if (isObject(part)) added.add(part);
  return index;
}

/** Renames a part (a saved feature keeps its identity). */
export function renamePart(model: EntryModel, list: PartList, index: number, name: string): void {
  if (list === 'features') keepIdentity(model, index);
  model.set(`/${list}/${index}/name`, name);
}

/** Moves a part one place up (-1) or down (+1). */
export function movePart(model: EntryModel, list: PartList, index: number, by: -1 | 1): void {
  const items = model.get(`/${list}`);
  const to = index + by;
  if (!Array.isArray(items) || to < 0 || to >= items.length) return;
  if (list === 'features') { keepIdentity(model, index); keepIdentity(model, to); }
  model.move(`/${list}`, index, to);
}

/** Removes a part (when `removable`); the saved features after it keep their identities. */
export function removePart(model: EntryModel, list: PartList, index: number): void {
  const items = model.get(`/${list}`);
  if (!Array.isArray(items) || !removable(model, list, index)) return;
  if (list === 'features') for (let i = index + 1; i < items.length; i++) keepIdentity(model, i);
  model.remove(`/${list}/${index}`);
}

/** Gives an armor or weapon its feature (a name and text the GM fills in). */
export function addSingleFeature(model: EntryModel): void {
  if (model.get('/feature') !== undefined) return;
  model.set('/feature', { name: '', text: '' }, true);
}

export function removeSingleFeature(model: EntryModel): void {
  model.remove('/feature');
}

// ------------------------------------------------------------------------------------------------------------ checks

/** A part's missing name or text (players see both): `[pointer, which]`. */
export function partProblems(category: string, entry: Record<string, unknown>): Array<{ pointer: string; part: string; field: 'name' | 'text'; list: PartList | 'feature'; index: number }> {
  const found: Array<{ pointer: string; part: string; field: 'name' | 'text'; list: PartList | 'feature'; index: number }> = [];
  const check = (part: unknown, at: string, list: PartList | 'feature', index: number) => {
    if (!isObject(part)) return;
    for (const field of ['name', 'text'] as const) {
      const value = part[field];
      if (typeof value !== 'string' || !value.trim()) found.push({ pointer: `${at}/${field}`, part: at, field, list, index });
    }
  };
  for (const list of ['features', 'spells'] as const) {
    const items = entry[list];
    if (Array.isArray(items)) items.forEach((item, i) => check(item, `/${list}/${i}`, list, i));
  }
  if (hasSingleFeature(category) || entry.feature !== undefined) check(entry.feature, '/feature', 'feature', 0);
  return found;
}

// ------------------------------------------------------------------------------------------------------------ automation source

/**
 * The pointer the chosen automation source has now: it follows its feature or spell when parts are added or moved, and goes back to
 * the first source when its part was removed. When the whole entry was replaced (discarded, or edited as JSON), the place is kept.
 */
export function followSource(entry: Record<string, unknown>, pointer: string, owner: unknown, sameEntry: boolean): string {
  const sources = automationSources(entry);
  if (sameEntry) {
    const found = sources.find(source => (source.owner ? getAt(entry, source.owner) : entry) === owner);
    if (found) return found.pointer;
  } else if (sources.some(source => source.pointer === pointer)) return pointer;
  return sources[0]?.pointer ?? '/automation';
}

/** The object holding an automation source (the entry, a feature, a spell). */
export function sourceOwner(entry: Record<string, unknown>, pointer: string): unknown {
  const owner = splitPointer(pointer)[0];
  return owner ? getAt(entry, owner) : entry;
}
