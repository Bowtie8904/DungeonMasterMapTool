// Generic source-namespaced automation state (automation v2 backlog task B).
// Legacy feature fields stay authoritative for v1 sources and are mirrored here on every normalize/save.
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Persisted automation state".

import type { Reset, Step } from '../automation-v2/schema';
import type { CharacterSheet } from './data';
import { companionDeclaration } from './companion';

export const AUTOMATION_STATE_VERSION = 1;
/** Bound for every map, array and entity list in the persisted state. */
export const MAX_STATE_ITEMS = 1000;
export const MAX_STATE_SOURCES = 5000;
export const MAX_ENTITY_STATS = 64;
export const MAX_STATE_STRING = 1024;
export const MAX_SOURCE_KEY = 300;

export type SourceKind = 'feature' | 'heritage' | 'card' | 'spell' | 'borrowed' | 'weapon' | 'armor' | 'item'
  | 'training' | 'effect' | 'effectFeature';
export type StateScalar = number | boolean | string;
export type StateValue = StateScalar | number[] | boolean[] | string[];

export interface CounterState { used: number; per: Reset }
export interface EntityState { id: string; kind: string; name: string; stats: Record<string, number> }
export interface ModeState { mode: string; effect?: string }

/** State owned by one source instance. Core tracks (HP, Stress, Hope, Armor) are never stored here. */
export interface SourceState {
  /** Informational descriptor refreshed from the sheet; the record key is the identity. */
  source: { kind: SourceKind; name: string };
  /** Rebuilt from legacy sheet fields on every sync; never authoritative. */
  legacy?: true;
  resources?: Record<string, number>;
  counters?: Record<string, CounterState>;
  state?: Record<string, StateValue>;
  entities?: EntityState[];
  modes?: Record<string, ModeState>;
}

export interface AutomationState {
  version: typeof AUTOMATION_STATE_VERSION;
  /** Keyed by source instance key (see `sourceInstances`). */
  sources: Record<string, SourceState>;
}

export class AutomationStateError extends Error {
  constructor(readonly path: string, readonly detail: string) {
    super(`${path || '/'}: ${detail}`);
    this.name = 'AutomationStateError';
  }
}

const LOCAL_ID = /^[A-Za-z0-9_-]{1,128}$/;
const INSTANCE_ID = /^[A-Za-z0-9_-]{1,64}$/;
const STAT_KEY = /^[A-Za-z_][A-Za-z0-9_]{0,127}$/;
const RESERVED = new Set(['__proto__', 'prototype', 'constructor']);
const RESETS: ReadonlySet<string> = new Set(['rest', 'shortRest', 'longRest', 'scene', 'session']);
const KINDS: ReadonlySet<string> = new Set(['feature', 'heritage', 'card', 'spell', 'borrowed', 'weapon', 'armor',
  'item', 'training', 'effect', 'effectFeature']);
const RECORD_KEYS = ['source', 'legacy', 'resources', 'counters', 'state', 'entities', 'modes'] as const;
/** Legacy usage-key suffixes; the v2 counter IDs they map to follow the v1 converter (see `counterIds`). */
const LEGACY_COUNTER = /^(.*):(action|roll|mitigation):([^:]*)$/;
/** Copycat's borrowed-card keys and resource/pool IDs use this fixed prefix (copycat.ts). */
const BORROWED_PREFIX = 'Copycat';

type Json = Record<string, unknown>;
const isRecord = (value: unknown): value is Json => value !== null && typeof value === 'object' && !Array.isArray(value);
const list = (value: unknown): unknown[] => Array.isArray(value) ? value : [];
const finite = (value: unknown): value is number => typeof value === 'number' && Number.isFinite(value);

export function isLocalId(value: unknown): value is string {
  return typeof value === 'string' && LOCAL_ID.test(value) && !RESERVED.has(value);
}

export function isInstanceId(value: unknown): value is string {
  return typeof value === 'string' && INSTANCE_ID.test(value) && !RESERVED.has(value);
}

function pointer(path: string, key: string | number): string {
  return `${path}/${String(key).replace(/~/g, '~0').replace(/\//g, '~1')}`;
}

function fail(path: string, detail: string): never {
  throw new AutomationStateError(path, detail);
}

function closed(value: unknown, path: string, required: readonly string[], optional: readonly string[]): Json {
  if (!isRecord(value)) fail(path, 'must be an object');
  for (const key of Object.keys(value))
    if (!required.includes(key) && !optional.includes(key)) fail(pointer(path, key), 'is not a supported field');
  for (const key of required) if (!Object.hasOwn(value, key)) fail(pointer(path, key), 'is required');
  return value;
}

function idMap(value: unknown, path: string, item: (entry: unknown, at: string) => void): void {
  if (!isRecord(value)) fail(path, 'must be an object');
  const keys = Object.keys(value);
  if (keys.length > MAX_STATE_ITEMS) fail(path, `must have at most ${MAX_STATE_ITEMS} entries`);
  for (const key of keys) {
    if (!isLocalId(key)) fail(pointer(path, key), 'must be a local ID (letters, digits, "_" or "-", at most 128)');
    item(value[key], pointer(path, key));
  }
}

function scalarType(value: unknown): 'number' | 'boolean' | 'string' | undefined {
  if (finite(value)) return 'number';
  if (typeof value === 'boolean') return 'boolean';
  if (typeof value === 'string' && value.length <= MAX_STATE_STRING) return 'string';
  return undefined;
}

function validateStateValue(value: unknown, path: string): void {
  if (!Array.isArray(value)) {
    if (!scalarType(value)) fail(path, `must be a finite number, boolean, string of at most ${MAX_STATE_STRING} characters or an array of one of them`);
    return;
  }
  if (value.length > MAX_STATE_ITEMS) fail(path, `must have at most ${MAX_STATE_ITEMS} items`);
  const type = value.length ? scalarType(value[0]) : undefined;
  value.forEach((item, i) => {
    if (!scalarType(item) || scalarType(item) !== type) fail(pointer(path, i), 'array items must be finite numbers, booleans or strings of one type');
  });
}

function validateSource(value: unknown, path: string): void {
  const record = closed(value, path, ['source'], RECORD_KEYS.slice(1));
  const source = closed(record.source, `${path}/source`, ['kind', 'name'], []);
  if (typeof source.kind !== 'string' || !KINDS.has(source.kind)) fail(`${path}/source/kind`, 'is not a supported source kind');
  if (typeof source.name !== 'string' || source.name.length > MAX_STATE_STRING)
    fail(`${path}/source/name`, `must be a string of at most ${MAX_STATE_STRING} characters`);
  if (Object.hasOwn(record, 'legacy') && record.legacy !== true) fail(`${path}/legacy`, 'must be true when present');
  if (Object.hasOwn(record, 'resources'))
    idMap(record.resources, `${path}/resources`, (entry, at) => { if (!finite(entry)) fail(at, 'must be a finite number'); });
  if (Object.hasOwn(record, 'counters'))
    idMap(record.counters, `${path}/counters`, (entry, at) => {
      const counter = closed(entry, at, ['used', 'per'], []);
      if (!Number.isSafeInteger(counter.used) || (counter.used as number) < 0) fail(`${at}/used`, 'must be a non-negative integer');
      if (typeof counter.per !== 'string' || !RESETS.has(counter.per)) fail(`${at}/per`, 'must be rest, shortRest, longRest, scene or session');
    });
  if (Object.hasOwn(record, 'state')) idMap(record.state, `${path}/state`, validateStateValue);
  if (Object.hasOwn(record, 'entities')) {
    const entities = record.entities;
    if (!Array.isArray(entities)) fail(`${path}/entities`, 'must be an array');
    if (entities.length > MAX_STATE_ITEMS) fail(`${path}/entities`, `must have at most ${MAX_STATE_ITEMS} entities`);
    const ids = new Set<string>();
    entities.forEach((item, i) => {
      const at = pointer(`${path}/entities`, i);
      const entity = closed(item, at, ['id', 'kind', 'name', 'stats'], []);
      if (!isLocalId(entity.id)) fail(`${at}/id`, 'must be a local ID');
      if (ids.has(entity.id)) fail(`${at}/id`, `duplicates entity "${entity.id}"`);
      ids.add(entity.id);
      if (!isLocalId(entity.kind)) fail(`${at}/kind`, 'must be a local ID');
      if (typeof entity.name !== 'string' || !entity.name.trim() || entity.name.length > 240)
        fail(`${at}/name`, 'must be a non-blank label of at most 240 characters');
      if (!isRecord(entity.stats)) fail(`${at}/stats`, 'must be an object');
      const stats = Object.keys(entity.stats);
      if (stats.length > MAX_ENTITY_STATS) fail(`${at}/stats`, `must have at most ${MAX_ENTITY_STATS} stats`);
      for (const key of stats) {
        if (!STAT_KEY.test(key) || RESERVED.has(key)) fail(pointer(`${at}/stats`, key), 'must be a binding name');
        if (!finite(entity.stats[key])) fail(pointer(`${at}/stats`, key), 'must be a finite number');
      }
    });
  }
  if (Object.hasOwn(record, 'modes'))
    idMap(record.modes, `${path}/modes`, (entry, at) => {
      const mode = closed(entry, at, ['mode'], ['effect']);
      if (!isLocalId(mode.mode)) fail(`${at}/mode`, 'must be a local ID');
      if (Object.hasOwn(mode, 'effect') && (typeof mode.effect !== 'string' || !mode.effect || mode.effect.length > MAX_SOURCE_KEY))
        fail(`${at}/effect`, `must be an effect ID of 1-${MAX_SOURCE_KEY} characters`);
    });
}

/** Strictly validates a persisted value without coercion; throws `AutomationStateError` with a JSON Pointer. */
export function validateAutomationState(value: unknown): AutomationState {
  const state = closed(value, '', ['version', 'sources'], []);
  if (state.version !== AUTOMATION_STATE_VERSION) fail('/version', `unsupported version ${JSON.stringify(state.version)}; expected ${AUTOMATION_STATE_VERSION}`);
  if (!isRecord(state.sources)) fail('/sources', 'must be an object');
  const keys = Object.keys(state.sources);
  if (keys.length > MAX_STATE_SOURCES) fail('/sources', `must have at most ${MAX_STATE_SOURCES} sources`);
  for (const key of keys) {
    if (!key || key.length > MAX_SOURCE_KEY || RESERVED.has(key)) fail(pointer('/sources', key), `must be a source instance key of 1-${MAX_SOURCE_KEY} characters`);
    validateSource(state.sources[key], pointer('/sources', key));
  }
  return value as AutomationState;
}

/** The saved generic state, or undefined when it is absent, invalid or from a newer version. */
export function readAutomationState(c: Pick<CharacterSheet, 'automationState'>): AutomationState | undefined {
  try { return c.automationState === undefined ? undefined : validateAutomationState(c.automationState); }
  catch { return undefined; }
}

/** An actionable message when saved generic state cannot be used; such state is preserved unchanged. */
export function automationStateProblem(c: Pick<CharacterSheet, 'automationState'>): string | undefined {
  const value: unknown = c.automationState;
  if (value === undefined) return undefined;
  if (isRecord(value) && Number.isSafeInteger(value.version) && (value.version as number) > AUTOMATION_STATE_VERSION)
    return `Saved automation state uses version ${value.version}, but this app supports version ${AUTOMATION_STATE_VERSION}. `
      + 'It is kept unchanged and is not updated; update the app to use it.';
  try {
    validateAutomationState(value);
    return undefined;
  } catch (e) {
    if (!(e instanceof AutomationStateError)) throw e;
    return `Saved automation state is invalid at ${e.path || '/'}: ${e.detail}. It is kept unchanged and is not updated; `
      + 'repair or remove that value in the saved character, then reload the sheet.';
  }
}

// ---------------------------------------------------------------------------------------------------------
// Source instance identity

const ROW_FIELDS = [['features', 'feat'], ['heritage', 'heritage'], ['loadout', 'card'], ['vault', 'card'],
  ['activeWeapons', 'weapon'], ['carriedWeapons', 'weapon'], ['activeArmor', 'armor'], ['carriedArmor', 'armor'],
  ['inventory', 'item']] as const;
type RowField = typeof ROW_FIELDS[number][0];
const ROW_PREFIXES: ReadonlySet<string> = new Set(ROW_FIELDS.map(([, prefix]) => prefix));
const SEQUENCE_ID = /^([a-z]+)-(\d{1,15})$/;
const MAX_SEQUENCE = 1e15;

function sequenceNumber(id: string): number {
  const match = SEQUENCE_ID.exec(id);
  return match && ROW_PREFIXES.has(match[1]) ? Number(match[2]) : 0;
}

/** Instance IDs that saved state records are keyed by; read even when the state is otherwise invalid or newer. */
function stateInstanceIds(value: unknown): string[] {
  return isRecord(value) && isRecord(value.sources) ? Object.keys(value.sources).map(key => key.split('/')[0]) : [];
}

/**
 * Whether a top-level row holding a v2 source (its own automation or a spell's) has no valid `instanceId` yet: the
 * v2 dispatch skips such a source until `assignInstanceIds` runs (task R3: a row just added from the compendium).
 */
export function hasUnassignedV2Row(c: CharacterSheet): boolean {
  const sheet = c as unknown as Record<RowField, unknown>;
  const holdsV2 = (card: unknown): boolean => isRecord(card)
    && (isV2(card.automation) || list(card.spells).some(spell => isRecord(spell) && isV2(spell.automation)));
  // A Copycat card's borrowed card is a source of its own, keyed by the Copycat row's ID.
  return ROW_FIELDS.some(([field]) => (field === 'activeArmor' ? [sheet.activeArmor] : list(sheet[field])).some(row =>
    isRecord(row) && !isInstanceId(row.instanceId)
      && (holdsV2(row) || isRecord(row.borrowedCard) && holdsV2(row.borrowedCard.card))));
}

/**
 * Gives every top-level owned row a per-sheet `instanceId` and replaces invalid or duplicate IDs; the first
 * occurrence in canonical row order keeps a shared ID. New IDs are `<prefix>-<n>`, numbered from the sheet's
 * `nextInstanceId` and above every number held by a row or a saved state key, so a reacquired row never inherits
 * a removed row's state. Allocation depends only on the sheet, so every client normalizing the same saved sheet
 * assigns the same IDs. `copyRows` replaces changed rows and their arrays instead of mutating rows that may be
 * shared with the stored input.
 */
export function assignInstanceIds(c: CharacterSheet, copyRows = false): void {
  const sheet = c as unknown as Record<RowField, unknown>;
  const slots: Array<{ field: RowField; index: number; row: Json; prefix: string }> = [];
  for (const [field, prefix] of ROW_FIELDS) {
    const value = sheet[field];
    if (field === 'activeArmor') { if (isRecord(value)) slots.push({ field, index: -1, row: value, prefix }); }
    else list(value).forEach((row, index) => { if (isRecord(row)) slots.push({ field, index, row, prefix }); });
  }
  const used = new Set<string>();
  const pending = slots.filter(slot => {
    const id = slot.row.instanceId;
    if (!isInstanceId(id) || used.has(id)) return true;
    used.add(id);
    return false;
  });
  if (!pending.length) return;
  const reserved = new Set([...used, ...stateInstanceIds(c.automationState)]);
  const stored = c.nextInstanceId;
  let next = Number.isSafeInteger(stored) && stored! >= 1 && stored! <= MAX_SEQUENCE ? stored! : 1;
  for (const id of reserved) next = Math.max(next, sequenceNumber(id) + 1);
  const copies = new Map<RowField, unknown[]>();
  for (const slot of pending) {
    let id: string;
    do id = `${slot.prefix}-${next++}`; while (reserved.has(id));
    reserved.add(id);
    if (!copyRows) { slot.row.instanceId = id; continue; }
    const row = { ...slot.row, instanceId: id };
    if (slot.index < 0) { sheet.activeArmor = row; continue; }
    let rows = copies.get(slot.field);
    if (!rows) {
      rows = [...list(sheet[slot.field])];
      copies.set(slot.field, rows);
      sheet[slot.field] = rows;
    }
    rows[slot.index] = row;
  }
  c.nextInstanceId = next;
}

/**
 * Gives rebuilt rows without an ID the ID of a replaced row with the same name, so a source that a rebuild retains
 * (Brawler's generated weapon, a reapplied testing build, a kept ancestry feature) keeps its saved state.
 */
export function carryInstanceIds(previous: ReadonlyArray<{ name: string; instanceId?: string }>,
                                 next: Array<{ name: string; instanceId?: string }>): void {
  const taken = new Set(next.flatMap(row => isInstanceId(row.instanceId) ? [row.instanceId] : []));
  for (const row of next) {
    if (isInstanceId(row.instanceId)) continue;
    const match = previous.find(old => old.name === row.name && isInstanceId(old.instanceId) && !taken.has(old.instanceId));
    if (!match) continue;
    row.instanceId = match.instanceId;
    taken.add(match.instanceId!);
  }
}

/** A persisted-state owner on the sheet, in canonical order. */
export interface SourceInstance {
  key: string;
  kind: SourceKind;
  name: string;
  /** Legacy `usage` key of the same source (`feat:<name>`, `card:<name>`, `effect:<id>`...). */
  legacyKey: string;
  automation: unknown;
  /** Legacy custom-resource/pool ID prefix of a borrowed Copycat card. */
  prefix: string;
  /** v1 resource definitions (top-level `automation.resources` or an effect's `resources`). */
  resourceDefs: unknown;
  banishDifficulty?: unknown;
  effect?: Json;
  /** The row's own description, for the chat source of a source `rollSourceFor` cannot resolve (an effect's feature). */
  text?: string;
}

/** Enumerates source instances. Rows without a valid `instanceId` are skipped; call `assignInstanceIds` first. */
export function sourceInstances(c: CharacterSheet): SourceInstance[] {
  const sheet = c as unknown as Json;
  const out: SourceInstance[] = [];
  const keys = new Set<string>();
  const nameOf = (row: Json) => typeof row.name === 'string' ? row.name : '';
  const push = (instance: Omit<SourceInstance, 'prefix' | 'resourceDefs'> & Partial<SourceInstance>) => {
    if (!instance.key || instance.key.length > MAX_SOURCE_KEY || keys.has(instance.key)) return;
    keys.add(instance.key);
    const auto = isRecord(instance.automation) ? instance.automation : undefined;
    out.push({ prefix: '', resourceDefs: auto?.resources, ...instance });
  };
  const rows = (field: RowField): Json[] => (field === 'activeArmor' ? [sheet.activeArmor] : list(sheet[field]))
    .filter((row): row is Json => isRecord(row) && isInstanceId(row.instanceId));
  const spells = (owner: Json, key: string, legacyCard: string, prefix: string) =>
    list(owner.spells).forEach(spell => {
      if (isRecord(spell)) push({ key: `${key}/spell:${nameOf(spell)}`, kind: 'spell', name: nameOf(spell),
        legacyKey: `${legacyCard}/${nameOf(spell)}`, automation: spell.automation, prefix });
    });

  for (const [field, kind] of [['features', 'feature'], ['heritage', 'heritage']] as const)
    for (const row of rows(field))
      push({ key: row.instanceId as string, kind, name: nameOf(row), legacyKey: `feat:${nameOf(row)}`, automation: row.automation });
  for (const card of [...rows('loadout'), ...rows('vault')]) {
    const key = card.instanceId as string;
    push({ key, kind: 'card', name: nameOf(card), legacyKey: `card:${nameOf(card)}`, automation: card.automation,
      banishDifficulty: card.banishDifficulty });
    spells(card, key, `card:${nameOf(card)}`, '');
    const borrowed = isRecord(card.borrowedCard) && isRecord(card.borrowedCard.card) ? card.borrowedCard.card : undefined;
    if (borrowed) {
      const prefix = `${BORROWED_PREFIX}/${nameOf(borrowed)}`;
      push({ key: `${key}/borrowed`, kind: 'borrowed', name: nameOf(borrowed), legacyKey: `card:${prefix}`,
        automation: borrowed.automation, prefix: `${prefix}/`, banishDifficulty: borrowed.banishDifficulty });
      spells(borrowed, `${key}/borrowed`, `card:${prefix}`, `${prefix}/`);
    }
  }
  for (const [fields, kind, tag] of [[['activeWeapons', 'carriedWeapons'], 'weapon', 'weapon'],
    [['activeArmor', 'carriedArmor'], 'armor', 'armor'], [['inventory'], 'item', 'item']] as const)
    for (const row of fields.flatMap(field => rows(field)))
      push({ key: row.instanceId as string, kind, name: nameOf(row), legacyKey: `${tag}:${nameOf(row)}`, automation: row.automation });

  // Task J2: the first feature row declaring a companion (v1 `companion` or a v2 `companion` step); its trained options' sources.
  const owner = rows('features').find(f => isRecord(f.automation) && companionDeclaration(f.automation));
  const declared = owner && companionDeclaration(owner.automation) as unknown;
  const rules = isRecord(declared) ? declared : undefined;
  const trained = new Set<string>();
  for (const training of list(isRecord(sheet.companion) ? sheet.companion.training : undefined)) {
    if (!rules || !isRecord(training) || typeof training.id !== 'string' || trained.has(training.id)) continue;
    trained.add(training.id);
    const option = list(rules.options).find((o): o is Json => isRecord(o) && o.id === training.id);
    if (option) push({ key: `${owner!.instanceId as string}/training:${training.id}`, kind: 'training', name: nameOf(option),
      legacyKey: `feat:${nameOf(option)}`, automation: option.automation, ...typeof option.text === 'string' && { text: option.text } });
  }

  for (const effect of list(sheet.effects)) {
    if (!isRecord(effect) || typeof effect.id !== 'string' || !effect.id) continue;
    const key = `effect:${effect.id}`;
    if (keys.has(key)) continue;
    push({ key, kind: 'effect', name: nameOf(effect), legacyKey: key, automation: effect.automation,
      resourceDefs: effect.resources, effect });
    list(effect.features).forEach((feature, i) => {
      if (isRecord(feature)) push({ key: `${key}/feature:${i}`, kind: 'effectFeature', name: nameOf(feature),
        legacyKey: `feat:${nameOf(feature)}`, automation: feature.automation, ...typeof feature.text === 'string' && { text: feature.text } });
    });
  }
  return out;
}

// ---------------------------------------------------------------------------------------------------------
// Legacy mirror

/** Discriminator shared with `automationKind` in automation-v2/catalog.ts: an own `rules` property is v2. */
function isV2(automation: unknown): automation is Json {
  return isRecord(automation) && Object.hasOwn(automation, 'rules');
}

/**
 * Declared slots. `pools` maps each shared resource's local ID to its pool ID: shared pools live in the sheet's
 * character-level `resources` map (task N1), so they are not slots of the source record.
 */
interface Declared { resources: Set<string>; pools: Map<string, string>; counters: Set<string>; state: Set<string>; modes: Set<string> }

function declarations(automation: Json): Declared {
  const declared: Declared = { resources: new Set(), pools: new Map(), counters: new Set(), state: new Set(), modes: new Set() };
  const walk = (steps: unknown, top: boolean): void => {
    for (const value of list(steps)) {
      if (!isRecord(value)) continue;
      const step = value as Step;
      if (top && step.type === 'resource' && isLocalId(step.id)) {
        if (isLocalId(step.pool)) declared.pools.set(step.id, step.pool);
        else declared.resources.add(step.id);
      }
      else if (top && (step.type === 'counter' || step.type === 'state') && isLocalId(step.id))
        declared[step.type === 'counter' ? 'counters' : 'state'].add(step.id);
      else if (step.type === 'setMode' && isLocalId(step.group)) declared.modes.add(step.group);
      else if (step.type === 'branch') { walk(step.then, false); walk(step.else, false); }
      else if (step.type === 'forEach') walk(step.steps, false);
      else if (step.type === 'table') list(step.outcomes).forEach(outcome => { if (isRecord(outcome)) walk(outcome.steps, false); });
    }
  };
  for (const rule of list(automation.rules)) if (isRecord(rule)) walk(rule.steps, true);
  return declared;
}

interface Slots {
  resources: Record<string, number>;
  counters: Record<string, CounterState>;
  state: Record<string, StateValue>;
  modes: Record<string, ModeState>;
}

type LegacyCounterKind = 'source' | 'action' | 'roll' | 'mitigation';
interface LegacyCounter { kind: LegacyCounterKind; id: string; counter: CounterState }

function ruleIds(...groups: unknown[]): Set<string> {
  return new Set(groups.flatMap(group => list(group))
    .flatMap(entry => isRecord(entry) && typeof entry.id === 'string' ? [entry.id] : []));
}

/**
 * Counter IDs a legacy usage entry maps to; they match the IDs `convertV1Automation` declares. v1 actions and roll
 * triggers share the `:action:<id>` usage suffix but convert to `action-<id>` and `trigger-<id>`: a v1 source resolves
 * the ID by its shape, a v2 source keeps whichever of the two it declares.
 */
function counterIds(entry: LegacyCounter, instance: SourceInstance, v2: boolean): string[] {
  if (entry.kind === 'source') return ['source'];
  if (entry.kind === 'roll') return [`option-${entry.id}`];
  if (entry.kind === 'mitigation') return [`mitigation-${entry.id}`];
  if (v2) return [`action-${entry.id}`, `trigger-${entry.id}`];
  const auto = isRecord(instance.automation) ? instance.automation : {};
  const actions = ruleIds(auto.actions, auto.conditionalActions, instance.effect?.actions);
  const triggers = ruleIds(auto.rollTriggers, auto.conditionalRollTriggers, instance.effect?.rollTriggers);
  return [
    ...(actions.has(entry.id) || !triggers.has(entry.id) ? [`action-${entry.id}`] : []),
    ...(triggers.has(entry.id) ? [`trigger-${entry.id}`] : []),
  ];
}

class LegacyView {
  private readonly counters = new Map<string, LegacyCounter[]>();
  private readonly resources: Json;
  private readonly effects: Json[];

  constructor(private readonly c: CharacterSheet, instances: SourceInstance[]) {
    const legacyKeys = new Set(instances.map(instance => instance.legacyKey));
    const sheet = c as unknown as Json;
    this.resources = isRecord(sheet.resources) ? sheet.resources : {};
    this.effects = list(sheet.effects).filter(isRecord);
    const usage = isRecord(sheet.usage) ? sheet.usage : {};
    for (const [key, value] of Object.entries(usage)) {
      if (!isRecord(value) || !Number.isSafeInteger(value.used) || (value.used as number) < 0
        || typeof value.per !== 'string' || !RESETS.has(value.per)) continue;
      let base = key;
      let entry: LegacyCounter = { kind: 'source', id: '', counter: { used: value.used as number, per: value.per as Reset } };
      if (!legacyKeys.has(key)) {
        const match = LEGACY_COUNTER.exec(key);
        if (!match || !legacyKeys.has(match[1])) continue;
        base = match[1];
        entry = { ...entry, kind: match[2] as LegacyCounterKind, id: match[3] };
      }
      let counters = this.counters.get(base);
      if (!counters) this.counters.set(base, counters = []);
      counters.push(entry);
    }
  }

  counterMap(instance: SourceInstance, v2: boolean): Map<string, CounterState> {
    const out = new Map<string, CounterState>();
    for (const entry of this.counters.get(instance.legacyKey) ?? [])
      for (const id of counterIds(entry, instance, v2))
        if (isLocalId(id) && !out.has(id)) out.set(id, { ...entry.counter });
    return out;
  }

  resource(id: string): number | undefined {
    const value = Object.hasOwn(this.resources, id) ? this.resources[id] : undefined;
    return finite(value) ? value : undefined;
  }

  /**
   * The saved legacy value of `id` when it is present but neither a finite number nor `null` (it can never be read).
   * `null` counts as absent, as v1 reads it (`?? initial`); a NaN saves as `null`.
   */
  invalidResource(id: string): { value: unknown } | undefined {
    if (!Object.hasOwn(this.resources, id)) return undefined;
    const value = this.resources[id];
    return finite(value) || value === null ? undefined : { value };
  }

  /** Legacy value of a reserved state slot for this instance; see the mapping table in the schema reference. */
  state(instance: SourceInstance, id: string): StateValue | undefined {
    const sheet = this.c as unknown as Json;
    switch (id) {
      case 'knownStances': return stringArray(sheet.knownStances);
      case 'unarmedTrait': return stringValue(sheet.brawlerTrait);
      case 'element': return stringValue(sheet.element);
      case 'vitalityBenefits': return stringArray(sheet.vitalityBenefits);
      case 'vitalityEffectRemoved': return typeof sheet.vitalityEffectRemoved === 'boolean' ? sheet.vitalityEffectRemoved : undefined;
      case 'banishDifficulty': return finite(instance.banishDifficulty) ? instance.banishDifficulty : undefined;
      case 'counter': {
        const effect = instance.effect;
        if (!effect || effect.dicePool !== undefined || !isRecord(effect.counter)) return undefined;
        return finite(effect.counter.value) ? effect.counter.value : undefined;
      }
    }
    if (id.startsWith('pool-')) {
      const pool = `${instance.prefix}${id.slice('pool-'.length)}`;
      const faces = this.effects.filter(e => e.dicePool === pool)
        .flatMap(e => isRecord(e.counter) && finite(e.counter.value) ? [e.counter.value] : []);
      return faces.length <= MAX_STATE_ITEMS ? faces : undefined;
    }
    return undefined;
  }

  mode(group: string): ModeState | undefined {
    if (group !== 'stance') return undefined;
    const effect = this.effects.find(e => e.stance === true);
    if (!effect || !isLocalId(effect.name)) return undefined;
    return typeof effect.id === 'string' && effect.id && effect.id.length <= MAX_SOURCE_KEY
      ? { mode: effect.name, effect: effect.id } : { mode: effect.name };
  }
}

function stringValue(value: unknown): string | undefined {
  return typeof value === 'string' && value.length <= MAX_STATE_STRING ? value : undefined;
}

function stringArray(value: unknown): string[] | undefined {
  return Array.isArray(value) && value.length <= MAX_STATE_ITEMS && value.every(item => stringValue(item) !== undefined)
    ? [...value as string[]] : undefined;
}

function strip(prefix: string, id: string): string {
  return prefix && id.startsWith(prefix) ? id.slice(prefix.length) : id;
}

/** Every slot a v1 source owns, identified by its legacy shape. */
function v1Slots(view: LegacyView, instance: SourceInstance): Slots {
  const slots: Slots = { resources: {}, counters: {}, state: {}, modes: {} };
  for (const [id, counter] of view.counterMap(instance, false)) slots.counters[id] = counter;
  for (const def of list(instance.resourceDefs)) {
    if (!isRecord(def) || typeof def.id !== 'string') continue;
    const value = view.resource(def.id);
    const local = strip(instance.prefix, def.id);
    if (value !== undefined && isLocalId(local)) slots.resources[local] = value;
  }
  const auto = isRecord(instance.automation) ? instance.automation : {};
  const states: string[] = [];
  if (Array.isArray(auto.stances)) {
    states.push('knownStances');
    const stance = view.mode('stance');
    if (stance) slots.modes.stance = stance;
  }
  if (isRecord(auto.unarmedWeapon)) states.push('unarmedTrait');
  if (Array.isArray(auto.elementChoice)) states.push('element');
  if (list(auto.actions).some(action => isRecord(action) && action.specialAction === 'vitality'))
    states.push('vitalityBenefits', 'vitalityEffectRemoved');
  if (instance.banishDifficulty !== undefined) states.push('banishDifficulty');
  if (isRecord(auto.dicePool) && typeof auto.dicePool.id === 'string') states.push(`pool-${strip(instance.prefix, auto.dicePool.id)}`);
  if (instance.effect) states.push('counter');
  for (const id of states) {
    const value = isLocalId(id) ? view.state(instance, id) : undefined;
    if (value !== undefined) slots.state[id] = value;
  }
  return slots;
}

/** Only the slots a v2 source declares, read from the same legacy fields. */
function v2Slots(view: LegacyView, instance: SourceInstance, declared: Declared): Slots {
  const slots: Slots = { resources: {}, counters: {}, state: {}, modes: {} };
  const counters = view.counterMap(instance, true);
  for (const id of declared.counters) { const counter = counters.get(id); if (counter) slots.counters[id] = counter; }
  for (const id of declared.resources) { const value = view.resource(`${instance.prefix}${id}`); if (value !== undefined) slots.resources[id] = value; }
  for (const id of declared.state) { const value = view.state(instance, id); if (value !== undefined) slots.state[id] = value; }
  for (const group of declared.modes) { const mode = view.mode(group); if (mode) slots.modes[group] = mode; }
  return slots;
}

/** Reports a per-source map that would need more than `MAX_STATE_ITEMS` entries (`section`, `count`). */
type Overflow = (section: string, count: number) => void;

function sorted<T>(map: Record<string, T>, section: string, overflow: Overflow): Record<string, T> | undefined {
  const keys = Object.keys(map).sort();
  if (keys.length > MAX_STATE_ITEMS) overflow(section, keys.length);
  return keys.length ? Object.fromEntries(keys.map(key => [key, map[key]])) : undefined;
}

function ordered(record: Partial<SourceState>): SourceState {
  const out: Json = {};
  for (const key of RECORD_KEYS) if (record[key] !== undefined) out[key] = record[key];
  return out as unknown as SourceState;
}

function descriptor(instance: SourceInstance): SourceState['source'] {
  return { kind: instance.kind, name: instance.name.slice(0, MAX_STATE_STRING) };
}

function legacyRecord(instance: SourceInstance, slots: Slots, overflow: Overflow): SourceState | undefined {
  const record: Partial<SourceState> = { source: descriptor(instance), legacy: true, resources: sorted(slots.resources, 'resources', overflow),
    counters: sorted(slots.counters, 'counters', overflow), state: sorted(slots.state, 'state', overflow), modes: sorted(slots.modes, 'modes', overflow) };
  return record.resources || record.counters || record.state || record.modes ? ordered(record) : undefined;
}

/** Adds absent declared slots to a non-legacy record; existing values are never overwritten. */
function seededRecord(instance: SourceInstance, slots: Slots, base: SourceState | undefined, overflow: Overflow): SourceState | undefined {
  const record: Partial<SourceState> = { ...base, source: descriptor(instance) };
  let added = false;
  for (const section of ['resources', 'counters', 'state', 'modes'] as const) {
    const current = { ...(base?.[section] ?? {}) } as Record<string, unknown>;
    const absent = Object.entries(sorted(slots[section] as Record<string, unknown>, section, overflow) ?? {})
      .filter(([id]) => !Object.hasOwn(current, id));
    if (Object.keys(current).length + absent.length > MAX_STATE_ITEMS) overflow(section, Object.keys(current).length + absent.length);
    for (const [id, value] of absent) { current[id] = value; added = true; }
    if (base?.[section] !== undefined || Object.keys(current).length) (record as Json)[section] = current;
  }
  return base || added ? ordered(record) : undefined;
}

// ---------------------------------------------------------------------------------------------------------
// Period resets

/** A moment at which limited uses refresh: a short or long rest, the DM's scene end or a new session. */
export type ResetEvent = 'shortRest' | 'longRest' | 'scene' | 'session';

/**
 * The reset periods `event` refreshes, as v1 refreshes `usage`: a rest refreshes `rest`, `shortRest` and `scene` limits and a
 * long rest also `longRest` ones (`applyRest`); a scene end refreshes `scene` limits and a new session `scene` and `session`
 * ones (the host's `resetPeriod`).
 */
export function resetPeriods(event: ResetEvent): ReadonlySet<Reset> {
  switch (event) {
    case 'shortRest': return new Set<Reset>(['rest', 'shortRest', 'scene']);
    case 'longRest': return new Set<Reset>(['rest', 'shortRest', 'longRest', 'scene']);
    case 'scene': return new Set<Reset>(['scene']);
    case 'session': return new Set<Reset>(['scene', 'session']);
  }
}

/**
 * Refreshes every saved v2 counter whose reset period is in `periods`, driven by the `per` each counter records: the counter
 * is removed, as v1 removes its `usage` entry, so the source reads it as unused. Legacy mirror records are left to the
 * following `syncAutomationState`, which rebuilds them from `usage`. Invalid or newer saved state is left unchanged. Returns
 * the number of counters refreshed.
 */
export function resetAutomationCounters(c: Pick<CharacterSheet, 'automationState'>, periods: ReadonlySet<Reset>): number {
  const state = readAutomationState(c);
  if (!state) return 0;
  let refreshed = 0;
  for (const record of Object.values(state.sources)) {
    if (record.legacy || !record.counters) continue;
    for (const [id, counter] of Object.entries(record.counters)) {
      if (!periods.has(counter.per)) continue;
      delete record.counters[id];
      if (counter.used > 0) refreshed++;
    }
    if (!Object.keys(record.counters).length) delete record.counters;
  }
  return refreshed;
}

/** A v2 source whose saved `resources` value cannot be used. */
export interface MigrationProblem { source: string; name: string; message: string }

/**
 * v2 sources whose value in the sheet's `resources` map is present but neither a finite number nor `null` (task N1):
 * a shared pool, which lives in that map, or a local resource whose record does not hold the value yet and would be
 * seeded from it. The value is kept unchanged; callers report these and do not run the source until the saved value is
 * repaired, rather than run it from its initial value. Call after `syncAutomationState`.
 */
export function automationMigrationProblems(c: CharacterSheet): MigrationProblem[] {
  const state = readAutomationState(c);
  if (c.automationState !== undefined && !state) return [];
  const instances = sourceInstances(c);
  const view = new LegacyView(c, instances);
  const problems: MigrationProblem[] = [];
  for (const instance of instances) {
    if (!isV2(instance.automation)) continue;
    const record = state?.sources[instance.key];
    const declared = declarations(instance.automation);
    const slots: Array<[string, string]> = [...[...declared.resources].map((id): [string, string] => [id, id]), ...declared.pools];
    for (const [id, legacy] of slots) {
      if (!declared.pools.has(id) && record && !record.legacy && record.resources && Object.hasOwn(record.resources, id)) continue;
      const key = `${instance.prefix}${legacy}`;
      const invalid = view.invalidResource(key);
      if (!invalid) continue;
      problems.push({ source: instance.key, name: instance.name, message: `The saved value of "${key}" (${describeLegacy(invalid.value)}) `
        + `is not a number, so its resource "${id}" cannot use it. The saved value is kept unchanged; repair or remove it `
        + 'in the saved character, then reload the sheet.' });
    }
  }
  return problems;
}

function describeLegacy(value: unknown): string {
  const text = value === undefined ? 'undefined' : JSON.stringify(value) ?? String(value);
  return text.length > 40 ? `${text.slice(0, 40)}...` : text;
}

/**
 * Assigns row instance IDs and refreshes the generic state from legacy fields (task B eager mirror).
 * v1 sources get a rebuilt `legacy` record; v2 sources keep their records and receive absent declared slots once.
 * Invalid or newer stored state is left untouched, and so is the whole state when the refresh would need more than
 * `MAX_STATE_SOURCES` records; both return an actionable problem for the caller to show. `copyRows` must be set
 * when rows may be shared with stored input.
 */
/**
 * Task J1: whether an effect-feature instance is a feature of a transformation form whose family declares a feature of its name: the
 * form effect carries `transformation` and `group`, and a `form` of that group a v2 source of the sheet declares has the feature.
 */
function formFeatureOf(c: CharacterSheet, instances: readonly SourceInstance[], instance: SourceInstance): boolean {
  const id = /^effect:([^/]+)\/feature:\d+$/.exec(instance.key)?.[1];
  const effect = c.effects.find(item => item.id === id) as unknown as Json | undefined;
  if (!effect || !isRecord(effect.transformation) || typeof effect.group !== 'string') return false;
  const group = effect.group;
  return instances.some(source => isV2(source.automation) && list(source.automation.rules).some(rule => isRecord(rule)
    && list(rule.steps).some(step => isRecord(step) && step.type === 'form' && step.group === group
      && list(step.features).some(feature => isRecord(feature) && feature.name === instance.name))));
}

/** Task J1: a carried record keeps only the resources, counters, state and modes the receiving feature declares. */
function declaredOnly(record: SourceState, declared: Declared): SourceState {
  const pick = <T>(map: Record<string, T> | undefined, ids: Set<string>) => {
    const kept = Object.fromEntries(Object.entries(map ?? {}).filter(([id]) => ids.has(id)));
    return Object.keys(kept).length ? kept : undefined;
  };
  return ordered({ source: record.source, resources: pick(record.resources, declared.resources),
    counters: pick(record.counters, declared.counters), state: pick(record.state, declared.state), modes: pick(record.modes, declared.modes) });
}

export function syncAutomationState(c: CharacterSheet, options: { copyRows?: boolean } = {}): string | undefined {
  assignInstanceIds(c, options.copyRows === true);
  let previous: Record<string, SourceState> = {};
  if (c.automationState !== undefined) {
    const problem = automationStateProblem(c);
    if (problem) return problem;
    previous = structuredClone((c.automationState as AutomationState).sources);
  }
  const instances = sourceInstances(c);
  const view = new LegacyView(c, instances);
  const sources: Record<string, SourceState> = {};
  let count = 0;
  let overflowed: string | undefined;
  const add = (key: string, record: SourceState | undefined) => {
    if (record) { sources[key] = record; count++; }
  };
  // Task J1: v1 keys a Beastform feature's usage by its name (`feat:<name>`), so it survives the form: the saved record of a feature of
  // an effect that is gone moves to the next feature of that name of a transformation form (`Effect.transformation`) whose family
  // (`group`) declares a feature of that name (a form's once-per-rest action stays spent when the character transforms again). An
  // effect that is not a form never takes such a record, and the record keeps only the slots the new feature declares.
  const present = new Set(instances.map(instance => instance.key));
  const orphans = new Map<string, string>();
  for (const [key, record] of Object.entries(previous))
    if (!present.has(key) && !record.legacy && record.source.kind === 'effectFeature' && !orphans.has(record.source.name))
      orphans.set(record.source.name, key);
  const moved = new Set<string>();
  for (const instance of instances) {
    let existing = Object.hasOwn(previous, instance.key) ? previous[instance.key] : undefined;
    const orphan = !existing && instance.kind === 'effectFeature' && isV2(instance.automation) && formFeatureOf(c, instances, instance)
      ? orphans.get(instance.name.slice(0, MAX_STATE_STRING)) : undefined;
    if (orphan !== undefined && !moved.has(orphan)) {
      existing = declaredOnly(previous[orphan], declarations(instance.automation as Json));
      moved.add(orphan);
    }
    const kept = existing && !existing.legacy ? existing : undefined;
    const overflow: Overflow = (section, needed) => {
      overflowed ??= `Automation state was not updated: ${instance.name.slice(0, 80)} would need ${needed} saved ${section} entries, more than the limit of `
        + `${MAX_STATE_ITEMS}. The previously saved state is kept unchanged; remove unused resources, counters or state from that source, then save again.`;
    };
    add(instance.key, isV2(instance.automation) ? seededRecord(instance, v2Slots(view, instance, declarations(instance.automation)), kept, overflow)
      : kept ?? legacyRecord(instance, v1Slots(view, instance), overflow));
  }
  for (const [key, record] of Object.entries(previous))
    if (!present.has(key) && !record.legacy && !moved.has(key)) add(key, record);
  if (overflowed) return overflowed;
  if (count > MAX_STATE_SOURCES)
    return `Automation state was not updated: ${count} sources need saved state, more than the limit of ${MAX_STATE_SOURCES}. `
      + 'The previously saved state is kept unchanged; remove unused features, cards, equipment, items or effects, then save again.';
  if (count) c.automationState = { version: AUTOMATION_STATE_VERSION, sources };
  else delete c.automationState;
  return undefined;
}
