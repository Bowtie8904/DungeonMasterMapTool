// Task CE7: linked item and weapon (docs/DAGGERHEART_DATA.md, "Items can declare `pairedWeapon`"). An item's `pairedWeapon` names a
// weapon entry and that weapon's `pairedItem` names the item back; characters (compendium.ts `syncPairedEquipment`, the host's
// PairedEquipment) only use a pair whose two sides agree, and refuse to load a sheet while an item's link is one-way. A weapon
// pairs with one item and an item with one weapon. Consumables are not paired (only items get the weapon).
// The Basics tab edits one side; after Save the editor writes the other entries (CE3 endpoints) so both sides agree again.

import { CATEGORY_KIND, LINK_WORDS, words } from './editor-words';
import { listEntries, loadEntry, saveEntry, type EditorHttp, type EntryItem } from './host-api';
import type { Check } from './checks';
import type { EntryModel } from './model';

export interface PairSide {
  /** This entry's link field. */
  field: string;
  /** The category it links into, and that entry's field pointing back. */
  other: string;
  back: string;
}

export const PAIRS: Readonly<Record<string, PairSide>> = {
  items: { field: 'pairedWeapon', other: 'weapons', back: 'pairedItem' },
  weapons: { field: 'pairedItem', other: 'items', back: 'pairedWeapon' },
};

/** The link field's pointers (checks on them go to the Basics tab). */
export const LINK_POINTERS: ReadonlySet<string> = new Set(Object.values(PAIRS).map(side => `/${side.field}`));

export function linkOf(entry: Record<string, unknown>, field: string): string | undefined {
  const value = entry[field];
  return typeof value === 'string' ? value : undefined;
}

export interface LinkReport { ok: boolean; text: string }

const kindOf = (category: string) => CATEGORY_KIND[category] ?? category;

/**
 * Makes the other entries agree with entry `id` of `category`, whose link was `before` and is now `after` (both as saved): the
 * previously linked entry stops pointing back, entries of this category that linked to the new one are unlinked (one to one), and
 * the new one points back. Each write loads the entry fresh (its revision) and only writes when something changes, so running it
 * again ("Try again") finishes what failed and repeats nothing.
 */
export async function reconcileLink(http: EditorHttp, category: string, id: string, before: string | undefined,
  after: string | undefined): Promise<LinkReport[]> {
  const side = PAIRS[category];
  if (!side) return [];
  const reports: LinkReport[] = [];
  const kind = kindOf(side.other), self = kindOf(category);
  let others: EntryItem[], mine: EntryItem[];
  try {
    others = await listEntries(http, side.other);
    mine = after === undefined ? [] : await listEntries(http, category);
  } catch (error) {
    return [{ ok: false, text: words(LINK_WORDS.listFailed, { kind, message: (error as Error).message }) }];
  }
  const write = async (target: string, item: EntryItem, change: (entry: Record<string, unknown>) => boolean, done: string) => {
    try {
      const loaded = await loadEntry(http, target, item.id);
      if (!change(loaded.entry)) return;
      const result = await saveEntry(http, target, item.id, loaded.revision, loaded.entry);
      if (result.status === 'saved') { reports.push({ ok: true, text: done }); return; }
      const message = result.status === 'conflict' ? LINK_WORDS.conflict : result.message;
      reports.push({ ok: false, text: words(LINK_WORDS.failed, { name: item.name, kind: kindOf(target), message }) });
    } catch (error) {
      reports.push({ ok: false, text: words(LINK_WORDS.failed, { name: item.name, kind: kindOf(target), message: (error as Error).message }) });
    }
  };
  const drop = (field: string, value: string) => (entry: Record<string, unknown>) => {
    if (entry[field] !== value) return false;
    delete entry[field];
    return true;
  };
  const previous = before !== undefined && before !== after ? others.find(item => item.id === before) : undefined;
  if (previous) await write(side.other, previous, drop(side.back, id), words(LINK_WORDS.unlinkedOld, { name: previous.name, kind }));
  if (after === undefined) return reports;
  const linked = others.find(item => item.id === after);
  if (!linked) return [...reports, { ok: false, text: words(LINK_WORDS.gone, { kind }) }];
  for (const item of mine.filter(item => item.id !== id && item.raw[side.field] === after))
    await write(category, item, drop(side.field, after), words(LINK_WORDS.unlinkedOther, { name: item.name, self, target: linked.name }));
  await write(side.other, linked, entry => {
    if (entry[side.back] === id) return false;
    entry[side.back] = id;
    return true;
  }, words(LINK_WORDS.linkedBack, { name: linked.name, kind, self }));
  return reports;
}

/**
 * The opened entry's saved link, checked against the other category's entries (`others`, undefined while not loaded): a link to an
 * entry that no longer exists, or to one that does not link back. A link changed and not saved yet is not checked (Save sets it).
 */
export function linkChecks(model: EntryModel, others: readonly EntryItem[] | undefined, label: string, linkBack: () => unknown): Check[] {
  const side = PAIRS[model.category];
  if (!side || !others) return [];
  const link = linkOf(model.entry, side.field);
  if (link === undefined || link !== linkOf(model.original, side.field)) return [];
  const pointer = `/${side.field}`;
  const kind = kindOf(side.other);
  const clear = { label: LINK_WORDS.clear, pointer, value: undefined };
  const target = others.find(item => item.id === link);
  if (!target) return [{ severity: 'warning', pointer, place: label, message: words(LINK_WORDS.missing, { kind }), fix: clear }];
  if (target.raw[side.back] === model.id) return [];
  return [{ severity: 'warning', pointer, place: label, message: words(LINK_WORDS.oneWay, { name: target.name, kind, self: kindOf(model.category) }),
    fix: clear, action: { label: LINK_WORDS.linkBack, run: linkBack } }];
}
