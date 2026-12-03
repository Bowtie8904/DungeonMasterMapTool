// Compendium data (dmmap-daggerheart files served by the host) and helpers that move entries onto a sheet.

import { Armor, CharacterSheet, DomainCard, InventoryItem, Spell, Weapon } from './data';
import type { Automation } from './engine';
import { formatText } from './texts';
import { creationGrant } from './creation-declarations';
import { dmSheetAuthorization, hostFetch } from '../api';
import { LIVE_ON_LOAD_CONVERSION, loadCompendiumFile, type CatalogProblem } from './catalog-loader';

export interface CompendiumFeature {
  name: string;
  text: string;
  type?: string;
  automation?: Automation;
}

export interface CompendiumEntry {
  pairedWeapon?: string;
  pairedItem?: string;
  image?: string;
  id: string;
  name: string;
  tier?: number;
  rarity?: string;
  text?: string;
  automation?: Automation;
  feature?: { name: string; text: string };
  features?: CompendiumFeature[];
  armor?: { score: number; major: number; severe: number };
  weapon?: {
    slot: 'primary' | 'secondary';
    trait: string;
    range: string;
    damage: { dice: string; bonus: number; type: 'physical' | 'magic' };
    burden: string;
  };
  cardType?: string;
  /** Grimoires: the individual spells */
  spells?: Spell[];
  domain?: string;
  level?: number;
  recall?: number;
  kind?: string;
  parent?: string;
  stage?: string;
  domains?: string[];
  startingHp?: number;
  startingEvasion?: number;
  /** Optional narrative fields added to the shared character background fields. */
  backgroundFields?: string[];
  spellcastTrait?: string;
  /** Basic gear offered at character creation (weapons and armor). */
  starter?: boolean;
  /** Other spellings of the name the Demiplane import also accepts for equipment (matched after the exact name). */
  aliases?: string[];
}

export interface CompendiumFile {
  format: string;
  version: number;
  category: string;
  label: string;
  entries: CompendiumEntry[];
}

export interface CompendiumIndexItem {
  category: string;
  label: string;
  count: number;
  revision?: string;
}

export type CompendiumFetch = (url: string) => Promise<Response>;
const compendiumFetch: CompendiumFetch = url => hostFetch(url, { credentials: 'same-origin', cache: 'no-cache' });
let catalogGeneration = 0;
interface CatalogCache {
  entries: Map<string, { generation: number; revision?: string; pending: Promise<unknown>; value?: unknown }>;
  revisions: Map<string, string>;
}
const catalogs = new WeakMap<CompendiumFetch, Map<string, CatalogCache>>();

const CATEGORY_URL = '/api/compendium/';

/**
 * Every category file goes through the mixed loader once per download (task R1): v2 sources are validated and run in the
 * v2 runtime, v1 sources stay verbatim on the v1 engine. An invalid source runs in neither and never fails the rest of the
 * category: the sheet reports it on that source (v2 dispatch), and its attributed diagnostics (category, entry and JSON
 * Pointer) are logged once per download and kept in `compendiumProblems`.
 */
const problems = new Map<string, CatalogProblem[]>();
function loadedCategory(category: string, body: unknown): CompendiumFile {
  const loaded = loadCompendiumFile(body, category, { convert: LIVE_ON_LOAD_CONVERSION });
  if (loaded.problems.length) {
    problems.set(category, loaded.problems);
    console.warn(`Compendium category "${category}": ${loaded.problems.length} automation source(s) cannot run:\n`
      + loaded.problems.map(item => item.message).join('\n'));
  } else problems.delete(category);
  return loaded.file;
}

/** Invalid automation of the last download of each category (see `loadedCategory`). */
export function compendiumProblems(category: string): readonly CatalogProblem[] { return problems.get(category) ?? []; }

/** Reconnects and catalog edits invalidate parsed data, including requests still in flight. */
export function invalidateCompendium(): void { catalogGeneration++; }

async function catalog<T>(url: string, request: CompendiumFetch): Promise<T> {
  const identity = request === compendiumFetch ? globalThis.fetch as CompendiumFetch : request;
  let scopes = catalogs.get(identity);
  if (!scopes) catalogs.set(identity, scopes = new Map());
  const authorization = dmSheetAuthorization() ?? '';
  let cache = scopes.get(authorization);
  if (!cache) {
    if (scopes.size >= 8) scopes.clear();
    scopes.set(authorization, cache = { entries: new Map(), revisions: new Map() });
  }
  const generation = catalogGeneration;
  let entry = cache.entries.get(url);
  if (entry && entry.generation !== generation && url !== '/api/compendium') {
    await catalog('/api/compendium', request);
    if (entry.revision && entry.revision === cache.revisions.get(url)) entry.generation = generation;
  }
  if (!entry || entry.generation !== generation) {
    const pending = (async () => {
      const res = await request(url);
      if (!res.ok) throw new Error(`Compendium unavailable (${res.status})`);
      const body = await res.json();
      if (url.startsWith(CATEGORY_URL)) return loadedCategory(decodeURIComponent(url.slice(CATEGORY_URL.length)), body);
      if (url === '/api/compendium' && generation === catalogGeneration) {
        const index: CompendiumIndexItem[] = Array.isArray(body) ? body : body.categories ?? [];
        cache!.revisions.clear();
        for (const item of index) if (item.revision)
          cache!.revisions.set(`/api/compendium/${encodeURIComponent(item.category)}`, item.revision);
      }
      return body;
    })();
    entry = { generation, revision: cache.revisions.get(url), pending };
    cache.entries.set(url, entry);
    void pending.catch(() => { if (cache!.entries.get(url)?.pending === pending) cache!.entries.delete(url); });
  }
  const value = await entry.pending;
  if (generation !== catalogGeneration || authorization !== (dmSheetAuthorization() ?? '')) return catalog(url, request);
  entry.value = value;
  // Sheet automation is editable. Never let a consumer mutate another actor's cached rules.
  return structuredClone(value) as T;
}

export async function fetchCompendiumIndex(request: CompendiumFetch = compendiumFetch): Promise<CompendiumIndexItem[]> {
  const body = await catalog<{ categories?: CompendiumIndexItem[] } | CompendiumIndexItem[]>('/api/compendium', request);
  return Array.isArray(body) ? body : body.categories ?? [];
}

export async function fetchCompendiumCategory(category: string, request: CompendiumFetch = compendiumFetch): Promise<CompendiumFile> {
  return catalog(`/api/compendium/${encodeURIComponent(category)}`, request);
}

function inventoryCategory(item: InventoryItem): 'items' | 'consumables' {
  return item.type === 'consumable' ? 'consumables' : 'items';
}

function currentInventoryCache(): CatalogCache | undefined {
  return catalogs.get(globalThis.fetch as CompendiumFetch)?.get(dmSheetAuthorization() ?? '');
}

function currentCategories(cache: CatalogCache | undefined): CompendiumIndexItem[] | undefined {
  const index = cache?.entries.get('/api/compendium');
  if (index?.generation !== catalogGeneration) return undefined;
  const body = index.value as { categories?: CompendiumIndexItem[] } | CompendiumIndexItem[] | undefined;
  return Array.isArray(body) ? body : body?.categories;
}

/** Avoid repeated downloads when an item arrives after an initially empty sheet was opened. */
export function needsInventoryRarityCatalogs(inventory: readonly InventoryItem[]): boolean {
  const cache = currentInventoryCache();
  const categories = currentCategories(cache);
  return inventory.some(item => {
    if (item.custom) return false;
    const category = inventoryCategory(item);
    const file = cache?.entries.get(`/api/compendium/${category}`)?.value as CompendiumFile | undefined;
    if (file && Array.isArray(file.entries)) return false;
    return !Array.isArray(categories) || categories.some(entry => entry.category === category);
  });
}

/** Rarity is presentation metadata, not part of a sheet or transfer identity. */
export function cachedInventoryRarity(item: InventoryItem): string | undefined {
  if (item.custom) return undefined;
  const category = inventoryCategory(item);
  const cache = currentInventoryCache();
  const cached = cache?.entries.get(`/api/compendium/${category}`);
  const file = cached?.value as CompendiumFile | undefined;
  if (!cached || !file || !Array.isArray(file.entries)) return undefined;
  const categories = currentCategories(cache);
  if (cached.generation !== catalogGeneration && Array.isArray(categories)
      && !categories.some(entry => entry.category === category)) return undefined;
  const link = item.catalog;
  if (link && (link.category !== category || !link.id)) return undefined;
  const matches = file.entries.filter(entry => link ? entry.id === link.id : entry.name === item.name);
  return matches.length === 1 && typeof matches[0].rarity === 'string' ? matches[0].rarity : undefined;
}

/** Revalidate only the inventory categories the host actually advertises. */
export async function refreshInventoryRarities(): Promise<void> {
  const index = await fetchCompendiumIndex();
  const categories = index.filter(entry => entry.category === 'items' || entry.category === 'consumables');
  const results = await Promise.allSettled(categories.map(entry => fetchCompendiumCategory(entry.category)));
  const failures = results.flatMap((result, i) => result.status === 'rejected'
    ? [`${categories[i].label || categories[i].category}: ${result.reason instanceof Error ? result.reason.message : String(result.reason)}`]
    : []);
  if (failures.length) throw new Error(failures.join('; '));
}

/** Entries that can be put on a character sheet, with the label of the target list. */
export const ADDABLE: Record<string, string> = {
  armor: 'Add to carried armor',
  weapons: 'Add to carried weapons',
  consumables: 'Add to inventory',
  items: 'Add to inventory',
  'domain-cards': 'Add to vault',
};

export function matchesSearch(e: CompendiumEntry, query: string): boolean {
  const q = query.trim().toLowerCase();
  if (!q) return true;
  const hay = [e.name, e.domain, e.parent, e.rarity, e.cardType, e.text, ...(e.features ?? []).map((f) => f.name)].join(' ').toLowerCase();
  return q.split(/\s+/).every((w) => hay.includes(w));
}

function damageText(w: NonNullable<CompendiumEntry['weapon']>): string {
  const b = w.damage.bonus;
  return `${w.damage.dice}${b ? (b > 0 ? `+${b}` : `${b}`) : ''}`;
}

export function armorFrom(e: CompendiumEntry): Armor {
  const a = e.armor!;
  return { name: e.name, image: e.image, score: a.score, major: a.major, severe: a.severe, tier: e.tier ?? 1, feature: e.feature, automation: e.automation };
}

export function weaponFrom(e: CompendiumEntry): Weapon {
  const w = e.weapon!;
  const weapon: Weapon = {
    ...(e.pairedItem ? { pairedItem: e.pairedItem } : {}),
    name: e.name, image: e.image, slot: w.slot === 'secondary' ? 'Secondary' : 'Primary', damageType: w.damage.type === 'magic' ? 'magic' : 'phys',
    trait: w.trait as Weapon['trait'], range: w.range, damage: damageText(w), hands: /two/i.test(w.burden) ? 2 : 1, tier: e.tier ?? 1,
    feature: e.feature, automation: e.automation,
  };
  if (e.pairedItem) weapon.catalog = { category: 'weapons', id: e.id, values: { ...structuredClone(weapon) } };
  return weapon;
}

export function cardFrom(e: CompendiumEntry, c: CharacterSheet): DomainCard {
  const spell = e.cardType === 'Spell' || e.cardType === 'Grimoire';
  return {
    level: e.level ?? 1, domain: e.domain ?? '', type: (e.cardType as DomainCard['type']) ?? 'Ability', name: e.name, text: e.text ?? '',
    recall: e.recall ?? 0, spellcast: spell ? c.traits.find((t) => t.spellcast)?.name : undefined, automation: e.automation,
    ...(e.spells?.length ? { spells: structuredClone(e.spells) } : {}),
  };
}

/** Copies a compendium entry onto the sheet. Returns a short description of where it went, or null when not addable. */
export function addToSheet(c: CharacterSheet, category: string, e: CompendiumEntry): string | null {
  if (category === 'armor' && e.armor) {
    c.carriedArmor.push(armorFrom(e));
    return 'carried armor';
  }
  if (category === 'weapons' && e.weapon) {
    const before = e.pairedItem ? structuredClone({ inventory: c.inventory, activeWeapons: c.activeWeapons, carriedWeapons: c.carriedWeapons }) : undefined;
    c.carriedWeapons.push(weaponFrom(e));
    if (before) syncPairedEquipment(c, before);
    return 'carried weapons';
  }
  if (category === 'consumables' || category === 'items') {
    const before = e.pairedWeapon ? structuredClone({ inventory: c.inventory, activeWeapons: c.activeWeapons, carriedWeapons: c.carriedWeapons }) : undefined;
    const consumable = category === 'consumables';
    const existing = c.inventory.find((i) => !i.custom && i.name === e.name && i.type === (consumable ? 'consumable' : 'gear'));
    if (existing) existing.qty = Math.min(consumable ? 5 : 99, existing.qty + 1);
    else {
      const item: InventoryItem = { name: e.name, image: e.image, note: e.text, type: consumable ? 'consumable' : 'gear', qty: 1, capped: consumable, automation: e.automation };
      if (e.pairedWeapon) item.pairedWeapon = e.pairedWeapon;
      c.inventory.push(item);
    }
    if (before) syncPairedEquipment(c, before);
    return 'inventory';
  }
  if (category === 'domain-cards' && e.domain) {
    if (c.testingCharacter) {
      if (!c.domains.includes(e.domain)) return null;
      if (!c.loadout.some((card) => card.name === e.name)) c.loadout.push(cardFrom(e, c));
      return 'testing loadout (always active)';
    }
    c.vault.push(cardFrom(e, c));
    return 'domain card vault';
  }
  return null;
}

/**
 * Task G3g: whether a sheet weapon's v1 automation holds nothing the v2 catalog automation does not already say, so replacing it
 * loses no data: it is absent or empty, or holds only the v1 light keys that the catalog's tokenLight step repeats (an explicit
 * override that differs from the step stays, as v1 kept it).
 */
function carriesOnlyCatalogLight(row: Automation | undefined, catalog: Automation): boolean {
  // Not an object (absent, a string, a list): nothing a v1 row could mean, as on the host.
  if (!row || typeof row !== 'object' || Array.isArray(row)) return true;
  const keys = Object.keys(row);
  if (!keys.length) return true;
  if (keys.some(key => key !== 'tokenLight' && key !== 'tokenLightSettings')) return false;
  const rules = (catalog as unknown as { rules: Array<{ trigger?: { type?: string }; steps?: Array<Record<string, unknown>> }> }).rules;
  const light = rules.filter(rule => rule.trigger?.type === 'passive').flatMap(rule => rule.steps ?? []).find(step => step.type === 'tokenLight');
  if (!light) return false;
  if (row.tokenLight !== undefined && row.tokenLight !== light.preset) return false;
  return Object.entries(row.tokenLightSettings ?? {}).every(([key, value]) => JSON.stringify(light[key]) === JSON.stringify(value));
}

/** Each inventory unit has one weapon; compare both surfaces before repairing a legacy sheet. */
export function syncPairedEquipment(c: CharacterSheet, previous?: Pick<CharacterSheet, 'inventory' | 'activeWeapons' | 'carriedWeapons'>, files?: CompendiumFile[]): void {
  const cache = currentInventoryCache();
  const entries = (category: string) => files?.find(file => file.category === category)?.entries
    ?? (cache?.entries.get(`/api/compendium/${category}`)?.value as CompendiumFile | undefined)?.entries ?? [];
  for (const itemEntry of entries('items').filter(entry => entry.pairedWeapon)) {
    const weaponEntry = entries('weapons').find(entry => entry.id === itemEntry.pairedWeapon && entry.pairedItem === itemEntry.id);
    if (!weaponEntry?.weapon) throw new Error(`Missing paired weapon for ${itemEntry.name}. Restore its compendium entry.`);
    const itemMatches = (item: InventoryItem) => !item.custom
      && (item.catalog ? item.catalog.category === 'items' && item.catalog.id === itemEntry.id : item.name === itemEntry.name);
    const weaponMatches = (weapon: Weapon) => !weapon.generated
      && (weapon.catalog ? weapon.catalog.category === 'weapons' && weapon.catalog.id === weaponEntry.id : weapon.name === weaponEntry.name);
    const items = (sheet: Pick<CharacterSheet, 'inventory'>) => sheet.inventory.filter(itemMatches);
    const weapons = (sheet: Pick<CharacterSheet, 'activeWeapons' | 'carriedWeapons'>) => [...sheet.activeWeapons, ...sheet.carriedWeapons].filter(weaponMatches);
    const itemCount = (sheet: Pick<CharacterSheet, 'inventory'>) => items(sheet).reduce((sum, item) => sum + Math.max(0, item.qty), 0);
    const count = itemCount(c), held = weapons(c).length;
    const target = previous && count !== itemCount(previous) ? count
      : previous && held !== weapons(previous).length ? held : Math.max(count, held);
    let left = count - target;
    for (const item of [...items(c)].reverse()) {
      item.pairedWeapon = weaponEntry.id;
      const take = Math.min(Math.max(0, left), Math.max(0, item.qty));
      item.qty -= take; left -= take;
      if (take > 0 && item.qty === 0) c.inventory.splice(c.inventory.indexOf(item), 1);
    }
    if (count < target) {
      const item = items(c)[0];
      if (item) item.qty = Math.max(0, item.qty) + target - count;
      else c.inventory.push({ name: itemEntry.name, image: itemEntry.image, note: itemEntry.text, type: 'gear',
        qty: target - count, pairedWeapon: weaponEntry.id, automation: structuredClone(itemEntry.automation) });
    }
    for (const weapon of weapons(c)) {
      weapon.pairedItem = itemEntry.id;
      // The v1 keys belong only in a v1 row: a v2 row keeps its own rules (a top-level key would invalidate it).
      if (weapon.automation && Object.hasOwn(weapon.automation, "rules")) continue;
      // Task G3g: a v2 catalog weapon carries its own rules (including the tokenLight rule), never the v1 keys.
      if (weaponEntry.automation && Object.hasOwn(weaponEntry.automation, "rules")) {
        if (carriesOnlyCatalogLight(weapon.automation, weaponEntry.automation)) weapon.automation = structuredClone(weaponEntry.automation);
        continue;
      }
      if (weaponEntry.automation?.tokenLight && !weapon.automation?.tokenLight) {
        weapon.automation ??= {};
        weapon.automation.tokenLight = weaponEntry.automation.tokenLight;
      }
      if (weaponEntry.automation?.tokenLightSettings && !weapon.automation?.tokenLightSettings) {
        weapon.automation ??= {};
        weapon.automation.tokenLightSettings = structuredClone(weaponEntry.automation.tokenLightSettings);
      }
    }
    left = held - target;
    for (const list of [c.carriedWeapons, c.activeWeapons]) {
      for (let index = list.length - 1; index >= 0 && left > 0; index--) {
        if (weaponMatches(list[index])) { list.splice(index, 1); left--; }
      }
    }
    for (let index = held; index < target; index++) c.carriedWeapons.push(weaponFrom(structuredClone(weaponEntry)));
  }
}

/** One line per automated behaviour, for the compendium detail view. */
export function describeAutomation(a?: Automation): string[] {
  if (!a) return [];
  const out: string[] = [];
  if (a.tokenLight) out.push(`Equipped token light: ${a.tokenLight}`);
  for (const m of a.modifiers ?? []) {
    const v = typeof m.value === 'number' ? (m.value >= 0 ? `+${m.value}` : `${m.value}`) : m.dice ? `+${m.dice}` : String(m.value);
    if (m.stat) out.push(`${m.stat} ${v}${m.hopeMin === undefined ? '' : ` (while at ${m.hopeMin}+ Hope)`}`);
    else if (m.roll) out.push(`${m.roll} rolls ${v}${m.consume ? ' (next roll only)' : ''}`);
  }
  if (a.uses) out.push(`${a.uses.max} use(s) per ${a.uses.per}`);
  if (a.restReroll) out.push('Chat: reroll a short-rest downtime die and keep the higher result');
  if (a.experienceRefund) out.push(`Experience: roll ${a.experienceRefund.dice}; on ${a.experienceRefund.min}+ refund its Hope or Stress cost`);
  for (const ac of a.actions ?? []) out.push(`Button: ${ac.label}`);
  for (const resource of a.resources ?? []) out.push(`${resource.label}: starts at ${resource.initial}${resource.max !== undefined ? `, maximum ${resource.max}` : ''}${resource.session ? ', resets when the GM starts a new session' : ''}`);
  const creation = creationGrant(a);
  if (creation) {
    for (const stat of ['hp', 'stress', 'evasion', 'domainCards'] as const) {
      const value = creation[stat];
      if (value) out.push(`At creation: ${stat === 'domainCards' ? 'domain cards' : stat.toUpperCase()} ${value > 0 ? '+' : ''}${value}`);
    }
    if (creation.domains?.length) out.push(`At creation: additional domains ${creation.domains.join(', ')}`);
  }
  for (const option of a.rollOptions ?? []) {
    if (option.experience) out.push(`Experience required: ${option.label} costs 1 Stress instead of Hope and multiplies its modifier by ${option.experience.multiplier}`);
    const cost = Object.entries(option.cost ?? {}).map(([resource, amount]) => `${amount} ${resource}`).join(', ');
    out.push(`Optional ${option.roll} bonus: ${option.texts?.option ? formatText(option.texts.option, { label: option.label }) : option.label}${cost ? ` (cost: ${cost}${option.quantity ? ' per token' : ''})` : ''}${option.hopeDie ? `; Hope d${option.hopeDie}` : ''}${option.input ? `; ${option.input.label} (default +${option.input.default})` : ''}${option.quantity ? '; choose how many tokens to spend' : ''}`);
  }
  if (a.damage) out.push(`Weapon damage: ${a.damage.extraDice} extra dice, discard ${a.damage.dropLowest} lowest`);
  return out;
}

/** Features of a class/ancestry/community entry as sheet features. */
export function featuresOf(e: CompendiumEntry, source: string): Array<{ source: string; name: string; text: string; automation?: Automation }> {
  return (e.features ?? []).map((f) => ({ source, name: f.name, text: f.text, automation: f.automation }));
}
