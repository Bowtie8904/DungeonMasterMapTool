// Loads and saves a character sheet on the host (one JSON file per actor).

import { recordTiming } from '../client-timings';
import { transformationKeepsOneAncestryFeature } from './ancestry-swap';
import { featureOrigin } from './feature-origin';
import { isObject } from '../core/util/json';
import { acceptSheetVersion, getSheet, InventoryConflict, saveSheet, sheetVersion, useFeature, type CommittedSheetState, type FeatureRequest } from '../api';
import { CharacterSheet, emptyCharacter, multiclassesOf, normalizeSheet } from './data';
import { CompendiumFile, fetchCompendiumCategory, fetchCompendiumIndex, syncPairedEquipment } from './compendium';
import { syncResources } from './engine';
import { applyTestingBuild, defaultTestingBuild } from './testing';
import { loadRulesData } from './rules';
import { prepareBorrowedCard } from './copycat';
import { syncBackgroundDetails } from './background';
import { syncAutomationState } from './automation-state';
import { companionDeclaration } from './companion';
import { stanceCatalog } from './creation-declarations';
import { grantedFeatures } from './feature-groups';

/** Refresh copied rule metadata without rebuilding a character or resetting spent resources/advancements. */
export function updateCharacterAutomation(c: CharacterSheet, files: CompendiumFile[]): void {
  syncPairedEquipment(c, undefined, files);
  const entries = (category: string) => files.find((f) => f.category === category)?.entries ?? [];
  if (files.some(file => file.category === 'classes')) syncBackgroundDetails(entries('classes'), c);
  const equipment = (category: string, items: Array<{ name: string; automation?: import('../automation/schema').Automation }>) => {
    for (const item of items) {
      const entry = entries(category).find((e) => e.name === item.name);
      if (entry && !('catalog' in item)) item.automation = entry.automation;
    }
  };
  // Class, heritage, transformation and domain card rules are shared content and follow the compendium on every load.
  // Equipment keeps its own (GM-authored) mechanics; only a missing image is taken from the compendium.
  const restMetadata = (category: string, items: Array<{ name: string; image?: string; automation?: import('../automation/schema').Automation }>) => {
    for (const item of items) {
      if ('catalog' in item) continue;
      const entry = entries(category).find((e) => e.name === item.name);
      if (entry?.image && !item.image) item.image = entry.image;
    }
  };
  restMetadata('weapons', [...c.activeWeapons, ...c.carriedWeapons]);
  restMetadata('armor', [...c.carriedArmor, ...(c.activeArmor ? [c.activeArmor] : [])]);
  restMetadata('items', c.inventory.filter((i) => !i.custom && i.type !== 'consumable'));
  restMetadata('consumables', c.inventory.filter((i) => !i.custom && i.type === 'consumable'));
  equipment('domain-cards', [...c.loadout, ...c.vault]);
  for (const card of [...c.loadout, ...c.vault]) {
    if (!card.borrowedCard) continue;
    const entry = entries('domain-cards').find(entry => entry.name === card.borrowedCard!.card.name);
    if (entry) card.borrowedCard.card = prepareBorrowedCard({ ...card.borrowedCard.card, automation: entry.automation, spells: entry.spells });
  }
  for (const card of [...c.loadout, ...c.vault]) {
    if (card.catalog) continue;
    const entry = entries('domain-cards').find((e) => e.name === card.name && e.spells?.length);
    if (entry) { card.text = entry.text ?? card.text; card.spells = structuredClone(entry.spells); }
  }
  const classes = new Set([c.className, ...multiclassesOf(c).map((m) => m.className)]);
  const subclasses = new Set([c.subclass, ...multiclassesOf(c).map((m) => m.subclass.replace(/^[^:]+:\s*/, ''))]);
  // Rows are matched to their entries by their origins, never by their shown source text.
  for (const f of [...c.features, ...c.heritage]) {
    if (f.catalog) continue;
    const origin = featureOrigin(f);
    const stage = origin?.kind === 'subclass' || origin?.kind === 'multiclass' ? origin.stage : undefined;
    const heritage = origin?.kind === 'ancestry' || origin?.kind === 'community' || origin?.kind === 'transformation' ? origin.name : undefined;
    const candidates = [
      ...entries('classes').filter((e) => stage
        ? e.kind === 'subclass' && e.stage === stage && classes.has(e.parent ?? '') && subclasses.has(e.name.replace(/^[^:]+:\s*/, ''))
        : e.kind === 'class' && classes.has(e.name)),
      ...['ancestries', 'communities', 'transformations'].flatMap(entries).filter((e) => heritage !== undefined && heritage === e.name),
    ];
    const feature = candidates.flatMap((e) => e.features ?? []).find((a) => a.name === f.name);
    if (feature) {
      f.automation = feature.automation;
      if (stanceCatalog(feature.automation).length || grantedFeatures(feature.automation).names.length || companionDeclaration(feature.automation)) f.text = feature.text;
      for (const name of grantedFeatures(feature.automation).names) {
        const granted = candidates.flatMap(e => e.features ?? []).find(item => item.name === name);
        if (!granted) continue;
        const existing = c.features.find(item => item.name === name);
        if (existing) existing.text = granted.text;
        else { const origin = featureOrigin(f); c.features.push({ ...structuredClone(granted), source: f.source, ...origin && { origin: structuredClone(origin) } }); }
      }
    } else {
      const entry = candidates.find((e) => e.name === f.name);
      if (entry) f.automation = entry.automation;
    }
  }
  syncResources(c);
}

export interface FeatureSheetState {
  actorId: string;
  featureRevision: number;
  hp?: CharacterSheet['hp'];
  stress?: CharacterSheet['stress'];
  hope?: CharacterSheet['hope'];
  scars?: number;
  permanentHp?: number;
  longRestRevision?: number;
  vitalityBenefits?: CharacterSheet['vitalityBenefits'];
  vitalityEffectRemoved?: boolean;
  spectralBlocked?: boolean;
  deathNarrative?: string;
  pendingDeathRoll?: CharacterSheet['pendingDeathRoll'] | null;
  inventoryRevision?: number;
  compendiumRevision?: number;
  inventory?: CharacterSheet['inventory'];
  loadout?: CharacterSheet['loadout'];
  vault?: CharacterSheet['vault'];
  armorTrack?: CharacterSheet['armorTrack'];
  effects?: CharacterSheet['effects'];
  usage?: CharacterSheet['usage'];
  resources?: CharacterSheet['resources'];
  /** Automation sources' saved state (their use counters among it), host-authoritative like `usage`. */
  automationState?: CharacterSheet['automationState'];
}

export function applyFeatureState(c: CharacterSheet, update: FeatureSheetState): boolean {
  if (update.featureRevision <= ((c as CharacterSheet & { featureRevision?: number }).featureRevision ?? 0)) return false;
  applyInventory(c, update, true);
  (c as CharacterSheet & { featureRevision?: number }).featureRevision = update.featureRevision;
  if (update.hp) c.hp = structuredClone(update.hp);
  if (update.stress) c.stress = structuredClone(update.stress);
  if (update.hope) c.hope = structuredClone(update.hope);
  if (update.scars !== undefined) c.scars = update.scars;
  if (update.permanentHp !== undefined) c.permanentHp = update.permanentHp;
  if (update.longRestRevision !== undefined) c.longRestRevision = update.longRestRevision;
  if (update.vitalityBenefits !== undefined) c.vitalityBenefits = [...update.vitalityBenefits];
  if (update.vitalityEffectRemoved !== undefined) c.vitalityEffectRemoved = update.vitalityEffectRemoved;
  if (update.spectralBlocked !== undefined) c.spectralBlocked = update.spectralBlocked;
  if (update.deathNarrative !== undefined) c.deathNarrative = update.deathNarrative;
  if (update.pendingDeathRoll !== undefined) c.pendingDeathRoll = update.pendingDeathRoll ?? undefined;
  if (update.armorTrack) c.armorTrack = structuredClone(update.armorTrack);
  if (update.effects) c.effects = structuredClone(update.effects);
  if (update.usage) c.usage = structuredClone(update.usage);
  if (update.resources) c.resources = structuredClone(update.resources);
  if (update.automationState) c.automationState = structuredClone(update.automationState);
  return true;
}

export async function refreshCharacterAutomation(c: CharacterSheet): Promise<void> {
  const index = await fetchCompendiumIndex();
  const files = await Promise.all(index.map((entry) => fetchCompendiumCategory(entry.category)));
  updateCharacterAutomation(c, files);
}

export async function loadCharacter(actorId: string, actorName: string, onWarning?: (message: string) => void): Promise<CharacterSheet> {
  const res = await getSheet(actorId);
  acceptSheetVersion(actorId, res.version, res.sheet);
  const c = res.sheet ? normalizeSheet(res.sheet, actorName) : emptyCharacter(actorName);
  c.testingCharacter = res.testingCharacter === true;
  if (!c.testingCharacter) delete c.testingBuild;
  if (c.testingCharacter) {
    if (c.testingBuild && c.mancer?.done === true) await refreshCharacterAutomation(c);
    else {
      const data = await loadRulesData();
      const build = c.testingBuild ?? defaultTestingBuild(data);
      if (!transformationKeepsOneAncestryFeature(data.transformations, build.transformation) || build.ancestryFeature) applyTestingBuild(data, c, build);
    }
  } else if (res.sheet) {
    try { await refreshCharacterAutomation(c); }
    catch (e) {
      if (!onWarning) throw e;
      onWarning(`Could not refresh compendium rules; using saved rules: ${(e as Error).message}`);
    }
  }
  syncLoadedAutomationState(c, onWarning);
  rememberLoadedCharacter(c, res.sheet);
  return c;
}

const reportedStateProblems = new WeakMap<CharacterSheet, string>();

/**
 * Refreshes a freshly loaded sheet's generic automation state and reports invalid, newer or over-limit saved state
 * through the load warning path; autosave then repeats a problem only after it changes.
 */
export function syncLoadedAutomationState(c: CharacterSheet, onWarning?: (message: string) => void): string | undefined {
  const problem = syncAutomationState(c);
  if (problem) {
    reportedStateProblems.set(c, problem);
    const message = `${c.name}: ${problem}`;
    if (onWarning) onWarning(message);
    else console.warn(message);
  } else reportedStateProblems.delete(c);
  return problem;
}

const loadedBaselines = new WeakMap<CharacterSheet, string>();
const initialSaves = new WeakSet<CharacterSheet>();
function canonical(value: unknown): string {
  return JSON.stringify(value, (_key, item) => item && typeof item === 'object' && !Array.isArray(item)
    ? Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]])) : item);
}

const hostAuthoritativeFields = new Set([
  'name', 'testingCharacter', 'gold', 'hp', 'stress', 'hope', 'armorTrack', 'effects', 'usage', 'resources',
  'companion', 'featureRevision', 'inventoryRevision', 'compendiumRevision', 'longRestRevision',
  'shortRestsInRow', 'permanentHp', 'pendingDeathRoll', 'deathNarrative', 'spectralBlocked', 'scars',
  'vitalityBenefits', 'vitalityEffectRemoved', 'transferClaims', 'automationState',
]);

function sameValue(a: unknown, b: unknown): boolean { return canonical(a) === canonical(b); }
function sheetItemKey(value: unknown): string | undefined {
  if (!isObject(value)) return undefined;
  if (typeof value.id === 'string') return `id:${value.id}`;
  if (isObject(value.catalog) && typeof value.catalog.id === 'string') return `catalog:${value.catalog.id}`;
  if (typeof value.name === 'string') {
    return `name:${value.name}\u0000${typeof value.source === 'string' ? value.source : ''}\u0000${typeof value.type === 'string' ? value.type : ''}\u0000${value.custom === true}`;
  }
  return undefined;
}
function keyedArray(value: unknown): value is Record<string, unknown>[] {
  return Array.isArray(value) && value.every(isObject) && value.every(item => sheetItemKey(item) !== undefined)
    && new Set(value.map(sheetItemKey)).size === value.length;
}
function mergeSheetValue(base: unknown, local: unknown, host: unknown, preferHost: boolean): unknown {
  if (sameValue(local, base)) return host;
  if (sameValue(host, base)) return local;
  if (sameValue(local, host)) return local;
  if (isObject(base) && isObject(local) && isObject(host)) {
    const merged: Record<string, unknown> = {};
    for (const key of new Set([...Object.keys(base), ...Object.keys(local), ...Object.keys(host)])) {
      const value = mergeSheetValue(base[key], local[key], host[key], preferHost || hostAuthoritativeFields.has(key));
      if (value !== undefined) merged[key] = value;
    }
    return merged;
  }
  if (keyedArray(base) && keyedArray(local) && keyedArray(host)) {
    const baseItems = new Map(base.map(item => [sheetItemKey(item)!, item]));
    const localItems = new Map(local.map(item => [sheetItemKey(item)!, item]));
    const hostItems = new Map(host.map(item => [sheetItemKey(item)!, item]));
    const order = [...hostItems.keys(), ...[...localItems.keys()].filter(key => !hostItems.has(key))];
    return order.flatMap(key => {
      const value = mergeSheetValue(baseItems.get(key), localItems.get(key), hostItems.get(key), preferHost);
      return value === undefined ? [] : [value];
    });
  }
  return preferHost ? host : local;
}

/** Only truly unchanged stored sheets start saved; normalization and rule migrations still need persistence. */
export function rememberLoadedCharacter(c: CharacterSheet, stored?: Partial<CharacterSheet> | null): void {
  if (stored && canonical({ ...stored, testingCharacter: c.testingCharacter }) === canonical(c))
    loadedBaselines.set(c, JSON.stringify(c));
  else initialSaves.add(c);
}

/** Returns a function to call after every possible change; it saves (debounced) only when the sheet really differs from the last save. */
export function applyInventory(c: CharacterSheet, incoming: Partial<Omit<CharacterSheet, 'pendingDeathRoll'>>, preserveMissing = false): boolean {
  let changed = false;
  if ((incoming.inventoryRevision ?? 0) > (c.inventoryRevision ?? 0)) {
    changed = true;
    c.inventoryRevision = incoming.inventoryRevision;
    if (incoming.inventory || !preserveMissing) c.inventory = incoming.inventory ?? [];
    if (incoming.activeWeapons || !preserveMissing) c.activeWeapons = incoming.activeWeapons ?? [];
    if (incoming.carriedWeapons || !preserveMissing) c.carriedWeapons = incoming.carriedWeapons ?? [];
    if (incoming.carriedArmor || !preserveMissing) c.carriedArmor = incoming.carriedArmor ?? [];
    if ('activeArmor' in incoming || !preserveMissing) c.activeArmor = incoming.activeArmor;
    if (typeof incoming.gold === 'number') c.gold = incoming.gold;
  }
  if ((incoming.compendiumRevision ?? 0) > (c.compendiumRevision ?? 0)) {
    changed = true;
    c.compendiumRevision = incoming.compendiumRevision;
    if (incoming.loadout) c.loadout = incoming.loadout;
    if (incoming.vault) c.vault = incoming.vault;
  }
  return changed;
}

export type SheetSave = (() => void) & {
  flush: (options?: { mergeConflicts?: boolean }) => Promise<void>;
  refresh: (version?: string) => Promise<void>;
  accept: (state: CommittedSheetState) => boolean;
  action: (request: FeatureRequest, rebase?: (sheet: CharacterSheet) => FeatureRequest) => Promise<void>;
  /**
   * Sets the one listener called after each successful save of a local change with the sheet as it was last saved or
   * accepted from the host (the browser's watch rule producer compares it with the current sheet). Undefined clears it.
   */
  onSaved?: (listener: ((previous: CharacterSheet) => void) | undefined) => void;
};

/** Replaces only an uncreated sheet and never rolls a conflict's newer representation back. */
export async function saveImportedCharacter(c: CharacterSheet, imported: CharacterSheet, save: SheetSave,
                                            canWrite: () => boolean = () => true): Promise<void> {
  if (!canWrite()) throw new Error('The actor is read-only. Nothing was imported.');
  await save.flush();
  if (!canWrite()) throw new Error('The actor is read-only. Nothing was imported.');
  if (c.mancer?.done !== false || c.className) throw new Error('This actor already has a character. Nothing was imported.');
  const before = structuredClone(c);
  const replacement = { ...before, ...imported };
  for (const field of ['testingCharacter', 'inventoryRevision', 'compendiumRevision', 'featureRevision'] as const) {
    if (field in before) Reflect.set(replacement, field, Reflect.get(before, field));
  }
  Object.keys(c).forEach(key => Reflect.deleteProperty(c, key));
  Object.assign(c, replacement);
  syncAutomationState(c);
  const pending = JSON.stringify(c);
  try {
    await save.flush({ mergeConflicts: false });
    if (!canWrite()) throw new Error('Import save could not be confirmed because the actor became read-only. Reload the sheet before retrying.');
  } catch (error) {
    if (JSON.stringify(c) === pending) {
      Object.keys(c).forEach(key => Reflect.deleteProperty(c, key));
      Object.assign(c, before);
    }
    throw error;
  }
}

/** All feature callers use the synchronizer; legacy sheet handles/hosts retain their GET fallback. */
export async function useSheetAction(save: { action?: SheetSave['action']; refresh?: () => Promise<void> }, request: FeatureRequest,
                                     rebase?: (sheet: CharacterSheet) => FeatureRequest): Promise<void> {
  if (save.action) return save.action(request, rebase);
  await useFeature(request);
  await save.refresh?.();
}

export function autosave(actorId: string, c: CharacterSheet, onError: (message: string) => void, delayMs = 700,
                         readOnly: () => boolean = () => false): SheetSave {
  let last = loadedBaselines.get(c) ?? '';
  const baseline = JSON.stringify(c);
  const dirty = () => !last && initialSaves.has(c) || JSON.stringify(c) !== (last || baseline);
  let timer: number | undefined;
  let saving: Promise<void> | undefined;
  let refreshPending = false;
  let refreshing: Promise<void> | undefined;
  let revision = 0;
  let actionPending = 0;
  let actionTail: Promise<void> = Promise.resolve();
  let currentVersion = sheetVersion(actorId);
  let requestedVersion: string | undefined;
  let savedListener: ((previous: CharacterSheet) => void) | undefined;
  // Since when a host change waits to be shown, and why (client timings): a refresh is put off while the sheet saves, runs
  // an action or has unsaved local changes.
  let waitingSince: number | undefined;
  let waitingReason = '';
  const waitFor = (reason: string) => {
    if (waitingSince !== undefined) return;
    waitingSince = performance.now();
    waitingReason = reason;
    recordTiming(`sheet refresh put off (${reason})`, 0);
  };
  const shown = () => {
    if (waitingSince === undefined) return;
    recordTiming(`sheet refresh waited (${waitingReason})`, performance.now() - waitingSince);
    waitingSince = undefined;
  };
  const busyReason = () => saving ? 'saving' : actionPending ? 'action' : dirty() ? 'local changes' : undefined;
  const syncState = () => {
    const problem = syncAutomationState(c);
    if (problem === reportedStateProblems.get(c)) return;
    if (problem) { reportedStateProblems.set(c, problem); onError(problem); }
    else reportedStateProblems.delete(c);
  };
  const replace = (sheet: Partial<CharacterSheet>, version?: string, acceptedSheet: Partial<CharacterSheet> = sheet) => {
    const normalized = normalizeSheet(sheet, c.name);
    normalized.testingCharacter = c.testingCharacter;
    const accepted = normalizeSheet(acceptedSheet, c.name);
    accepted.testingCharacter = c.testingCharacter;
    for (const key of Object.keys(c)) Reflect.deleteProperty(c, key);
    Object.assign(c, normalized);
    acceptSheetVersion(actorId, version, acceptedSheet);
    currentVersion = version;
    revision++;
    last = JSON.stringify(accepted);
    shown();
    document.dispatchEvent(new CustomEvent('dmmt-inventory-refreshed', { detail: actorId }));
    document.dispatchEvent(new CustomEvent('dmmt-feature-refreshed', { detail: actorId }));
  };
  const mergeConflict = (conflict: InventoryConflict) => {
    const host = normalizeSheet(conflict.sheet, c.name);
    host.testingCharacter = c.testingCharacter;
    const base = JSON.parse(last || baseline) as CharacterSheet;
    const merged = mergeSheetValue(base, structuredClone(c), host, false) as CharacterSheet;
    replace(merged, conflict.version, host);
  };
  const accept = (state: CommittedSheetState): boolean => {
    if (state.actorId !== actorId || !state.version || !state.sheet) return false;
    if (saving || dirty()) {
      waitFor(saving ? 'saving' : 'local changes');
      return false;
    }
    if (currentVersion !== state.version) replace(state.sheet, state.version);
    else shown();
    if (!requestedVersion || requestedVersion === state.version) refreshPending = false;
    return true;
  };
  const refreshFull = async (version?: string) => {
    if (version && version === currentVersion) { shown(); return; }
    requestedVersion = version;
    refreshPending = true;
    const busy = busyReason();
    if (busy) { waitFor(busy); return; }
    if (refreshing) { await refreshing; return; }
    // Merge notifications delivered in the same turn before requesting a full representation.
    refreshing = (async () => {
      await Promise.resolve();
      do {
        refreshPending = false;
        const startedAt = revision;
        const data = await getSheet(actorId);
        if (startedAt !== revision) continue;
        const busyNow = busyReason();
        if (busyNow) { refreshPending = true; waitFor(busyNow); break; }
        if (data.version && data.sheet) {
          const normalized = normalizeSheet(data.sheet, c.name);
          normalized.testingCharacter = c.testingCharacter;
          if (JSON.stringify(normalized) !== JSON.stringify(c))
            replace(data.sheet, data.version);
          else { acceptSheetVersion(actorId, data.version, data.sheet); currentVersion = data.version; last = JSON.stringify(c); shown(); }
        } else if (data.version && !data.sheet && data.name) {
          if (c.name !== data.name || c.description.Name !== data.name)
            replace({ ...c, name: data.name, description: { ...c.description, Name: data.name } }, data.version);
          else { acceptSheetVersion(actorId, data.version); currentVersion = data.version; }
        } else {
          if (data.sheet && applyInventory(c, data.sheet))
            document.dispatchEvent(new CustomEvent('dmmt-inventory-refreshed', { detail: actorId }));
          if (data.sheet && applyFeatureState(c, { ...data.sheet, actorId,
            featureRevision: (data.sheet as { featureRevision?: number }).featureRevision ?? 0 }))
            document.dispatchEvent(new CustomEvent('dmmt-feature-refreshed', { detail: actorId }));
          syncState();
          last = JSON.stringify(c);
        }
        if (requestedVersion === currentVersion) refreshPending = false;
      } while (refreshPending && !saving && !actionPending && !dirty());
    })();
    try { await refreshing; } finally { refreshing = undefined; }
  };
  const flush = async (options: { mergeConflicts?: boolean } = {}) => {
    if (timer !== undefined) window.clearTimeout(timer);
    timer = undefined;
    if (readOnly()) return;
    while (saving) await saving;
    if (readOnly()) return;
    // Keep saved mirrors current without a later save that would differ only in derived state.
    syncState();
    const initial = JSON.stringify(c);
    if (initial === last) return;
    // The state the saved change starts from, for the browser's watch rules; a merged conflict moves it to the host's
    // sheet the change was merged onto, so an edge the host already saw is not crossed twice.
    let previous = last || baseline;
    const operation = async () => {
      let json = initial;
      let retries = 0;
      while (true) {
        try {
          const result = await saveSheet(actorId, c, json);
          if (result?.version) currentVersion = result.version;
          if (result?.version && result.sheet && JSON.stringify(c) === json) {
            const normalized = normalizeSheet(result.sheet, c.name);
            normalized.testingCharacter = c.testingCharacter;
            if (JSON.stringify(normalized) !== json) replace(result.sheet, result.version);
            else last = json;
          } else last = json;
          break;
        } catch (e) {
          if (e instanceof InventoryConflict && e.version && options.mergeConflicts !== false && retries < 3) {
            mergeConflict(e);
            previous = last;
            json = JSON.stringify(c);
            retries++;
            if (json === last) break;
            continue;
          }
          if (e instanceof InventoryConflict) {
            if (e.version) replace(e.sheet, e.version);
            else {
              applyInventory(c, e.sheet);
              applyFeatureState(c, { actorId, featureRevision: (e.sheet as { featureRevision?: number }).featureRevision ?? 0,
                hp: e.sheet.hp, stress: e.sheet.stress, hope: e.sheet.hope, scars: e.sheet.scars, armorTrack: e.sheet.armorTrack,
                effects: e.sheet.effects, usage: e.sheet.usage, resources: e.sheet.resources, automationState: e.sheet.automationState,
                permanentHp: e.sheet.permanentHp, longRestRevision: e.sheet.longRestRevision, spectralBlocked: e.sheet.spectralBlocked, deathNarrative: e.sheet.deathNarrative, pendingDeathRoll: e.sheet.pendingDeathRoll ?? null });
              document.dispatchEvent(new CustomEvent('dmmt-inventory-refreshed', { detail: actorId }));
            }
          }
          onError(`Could not save the character sheet: ${(e as Error).message}`);
          throw e;
        }
      }
    };
    saving = operation();
    try { await saving; } finally { saving = undefined; }
    // The browser's watch rules see the saved change (the listener runs them and commits through the host). They run
    // in a later task, after this flush resolved, so nothing awaiting the flush (a roll) waits for them.
    const listener = savedListener;
    const saved = last;
    if (listener && previous !== saved) {
      const from = previous;
      window.setTimeout(() => {
        try { listener(JSON.parse(from) as CharacterSheet); } catch (error) { console.warn('Watch rules:', error); }
      }, 0);
    }
    if (refreshPending) {
      if (requestedVersion && requestedVersion === currentVersion) { refreshPending = false; shown(); }
      else await refreshFull(requestedVersion);
    }
  };
  const backgroundFlush = () => { void flush().catch(() => { /* reported by flush */ }); };
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'hidden') backgroundFlush(); });
  const changed = () => {
    if (timer !== undefined) window.clearTimeout(timer);
    timer = undefined;
    if (readOnly()) return;
    timer = window.setTimeout(backgroundFlush, delayMs);
  };
  return Object.assign(changed, {
    flush,
    refresh: refreshFull,
    accept,
    onSaved: (listener: ((previous: CharacterSheet) => void) | undefined) => { savedListener = listener; },
    action: (request: FeatureRequest, rebase?: (sheet: CharacterSheet) => FeatureRequest) => {
      const operation = actionTail.then(async () => {
        await flush();
        actionPending++;
        let applied = false;
        let currentRequest = request;
        let retries = 0;
        try {
          while (true) {
            try {
              const result = await useFeature(currentRequest);
              applied = !!result?.sheetState && accept(result.sheetState);
              break;
            } catch (e) {
              if (!(e instanceof InventoryConflict) || !e.version || !rebase || retries >= 3
                || !(currentRequest.rest || currentRequest.incomingDamage)) throw e;
              mergeConflict(e);
              await flush();
              currentRequest = rebase(c);
              retries++;
            }
          }
        } finally { actionPending--; }
        if (!applied || refreshPending) await refreshFull(requestedVersion);
      });
      actionTail = operation.catch(() => { /* An explicit later action may proceed; failed spending is never replayed. */ });
      return operation;
    },
  });
}
