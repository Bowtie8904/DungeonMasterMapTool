// Minimal v2 dispatch for character sheets (backlog task C). v1 sources stay on the v1 engine; v2 sources are
// enumerated, validated, and run through runtime.ts against a workflow state built from the sheet. Their passive
// stat operations fold into the v1 engine's derived values through `passiveStatValues` (task O1).
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Runtime".

import { AUTOMATION_STATE_VERSION, automationMigrationProblems, MAX_STATE_ITEMS, MAX_STATE_STRING, readAutomationState, sourceInstances,
  type SourceInstance } from '../daggerheart/automation-state';
import { activeCardSources } from '../daggerheart/copycat';
import { companionAvailable, companionRules } from '../daggerheart/companion';
import { ancestryFeatureNames, type AncestryCatalogEntry } from '../daggerheart/ancestry-catalog';
import { activeGeneratedWeapon, tierOf, type CharacterSheet, type TraitName } from '../daggerheart/data';
import { activeWeapons, automationSources, derivedStat, derivedStats, evalValue, gmFearValue, hasFeature, traitTotal, withDerivedValues, type ResourceDef } from '../daggerheart/engine';
import { automationKind } from './catalog';
import { CatalogValidationError, isObject } from './diagnostics';
import { effectTags, type ActorSnapshot, type RollContextData } from './evaluate';
import { availableActions, collectPassiveRollModifiers, collectPassiveStats, counterUses, groupMembers, isPassiveRollModifier, periodResourceResets, poolDeclarations, runRule, sharedPoolInitials, type RegisteredHandler, type RollMeta, type RuntimeContext, type RuntimeDiagnostic,
  type LegacyResource, type RuntimeResult, type RuntimeSource, type WorkflowState } from './runtime';
import { CATEGORIES, TRAITS, type Automation, type Category, type Reset, type Rule, type Template } from './schema';
import { validateCatalog } from './validate';
import { V1_FORM_GROUP } from './transform';
import type { LinkedActor } from '../protocol';

export interface DispatchOptions {
  /** Acting actor ID used in the workflow state; defaults to `"self"`. */
  actor?: string;
  templates?: readonly Template[];
  handlers?: Readonly<Record<string, RegisteredHandler>>;
}

export interface SourceProblem {
  /** Source instance key, or the row location when the row has no instance ID. */
  source: string;
  name: string;
  message: string;
}

export interface SheetSources {
  /** Valid v2 sources in canonical sheet order. */
  sources: RuntimeSource[];
  /** v2 sources that cannot run, with the reason. They are reported, never silently skipped. */
  problems: SourceProblem[];
}

type Row = { name?: unknown; instanceId?: unknown; automation?: unknown; catalog?: { id?: unknown; category?: unknown }; qty?: unknown };

const ROW_FIELDS = ['features', 'heritage', 'loadout', 'vault', 'activeWeapons', 'carriedWeapons', 'activeArmor',
  'carriedArmor', 'inventory'] as const;

const KIND_CATEGORY: Record<SourceInstance['kind'], Category> = {
  feature: 'classes', heritage: 'ancestries', card: 'domain-cards', spell: 'domain-cards', borrowed: 'domain-cards',
  weapon: 'weapons', armor: 'armor', item: 'items', training: 'classes', effect: 'classes', effectFeature: 'classes',
};

const validated = new WeakMap<object, { signature: string; result: string | true }>();

function rowsOf(c: CharacterSheet, field: typeof ROW_FIELDS[number]): Row[] {
  const value = (c as unknown as Record<string, unknown>)[field];
  return (field === 'activeArmor' ? [value] : Array.isArray(value) ? value : [])
    .filter((row): row is Row => typeof row === 'object' && row !== null);
}

function categoryOf(instance: SourceInstance, row: Row | undefined): Category {
  const linked = row?.catalog?.category;
  return typeof linked === 'string' && (CATEGORIES as readonly string[]).includes(linked) ? linked as Category
    : KIND_CATEGORY[instance.kind];
}

/**
 * Validates one source's automation as a single-entry catalog; the result is cached per automation object. Task L3: a held effect
 * instance's automation reads its saved bindings as `params`, typed from their values (`effectParams`).
 */
function validationProblem(automation: object, category: Category, name: string, options: DispatchOptions,
  params: Readonly<Record<string, number | boolean | string>> = {}): string | undefined {
  const types = Object.fromEntries(Object.entries(params).map(([key, value]) => [key, typeof value as 'number' | 'boolean' | 'string']));
  const signature = JSON.stringify(types);
  const cached = options.templates || options.handlers ? undefined : validated.get(automation);
  if (cached !== undefined && cached.signature === signature) return cached.result === true ? undefined : cached.result;
  let result: string | true = true;
  try {
    validateCatalog({ format: 'dmmap-daggerheart', version: 2, category, entries: [{ id: 'source', name: name || 'source', automation }] }, {
      ...Object.keys(types).length && { params: types },
      templates: options.templates,
      handlers: Object.fromEntries(Object.entries(options.handlers ?? {}).map(([id, handler]) => [id, handler.signature])),
    });
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    result = error.diagnostics.slice(0, 5).map(d => `${d.path.replace(/^\/entries\/0\/automation/, '') || '/'}: ${d.message}`).join('; ')
      + (error.diagnostics.length > 5 ? ` (and ${error.diagnostics.length - 5} more)` : '');
  }
  if (!options.templates && !options.handlers) validated.set(automation, { signature, result });
  return result === true ? undefined : result;
}

/** The application-time bindings a v2 effect instance saved (its `params`); anything but plain scalars is ignored. */
function effectParams(effect: Record<string, unknown> | undefined): { params?: Record<string, number | boolean | string> } {
  const saved = effect?.params;
  if (typeof saved !== 'object' || saved === null || Array.isArray(saved)) return {};
  const params: Record<string, number | boolean | string> = {};
  for (const [key, value] of Object.entries(saved))
    if (typeof value === 'number' && Number.isFinite(value) || typeof value === 'boolean' || typeof value === 'string') params[key] = value;
  return Object.keys(params).length ? { params } : {};
}

/** v2 sources of a sheet. Call `syncAutomationState` first so rows carry instance IDs. */
export function sheetSources(c: CharacterSheet, options: DispatchOptions = {}): SheetSources {
  const sources: RuntimeSource[] = [];
  const problems: SourceProblem[] = [];
  const rows = new Map<string, Row>();
  for (const field of ROW_FIELDS)
    rowsOf(c, field).forEach((row, i) => {
      if (typeof row.instanceId === 'string') rows.set(row.instanceId, row);
      else if (automationKind(row.automation) === 'v2')
        problems.push({ source: field === 'activeArmor' ? field : `${field}/${i}`, name: String(row.name ?? ''),
          message: 'This v2 source has no instance ID yet; sync the sheet automation state before running it' });
    });
  const stateProblem = c.automationState !== undefined && !readAutomationState(c);
  const active = activeAutomations(c);
  const migration = new Map<string, string>();
  for (const problem of automationMigrationProblems(c)) if (!migration.has(problem.source)) migration.set(problem.source, problem.message);
  for (const instance of sourceInstances(c)) {
    if (automationKind(instance.automation) !== 'v2') continue;
    const row = rows.get(instance.key);
    const category = categoryOf(instance, row);
    if (stateProblem) {
      problems.push({ source: instance.key, name: instance.name,
        message: 'Saved automation state is invalid or from a newer version, so v2 sources cannot run' });
      continue;
    }
    const problem = validationProblem(instance.automation as object, category, instance.name, options, effectParams(instance.effect).params);
    if (problem) {
      problems.push({ source: instance.key, name: instance.name, message: `Invalid v2 automation: ${problem}` });
      continue;
    }
    const unmigrated = migration.get(instance.key);
    if (unmigrated) {
      problems.push({ source: instance.key, name: instance.name, message: unmigrated });
      continue;
    }
    const id = typeof row?.catalog?.id === 'string' && row.catalog.id ? row.catalog.id : instance.name;
    const feature = (row as { feature?: { name?: unknown } } | undefined)?.feature?.name;
    sources.push({ key: instance.key, kind: instance.kind, id, name: instance.name, category,
      ...(instance.kind === 'armor' || instance.kind === 'weapon') && typeof feature === 'string' && feature && { label: feature },
      automation: instance.automation as Automation, inventory: category === 'items' || category === 'consumables', legacyKey: instance.legacyKey,
      ...effectParams(instance.effect), ...instance.prefix && { poolScope: instance.prefix },
      // Task Z1: an effect instance's applier, whose pool its `bindPool {actor: "source"}` bindings mirror.
      ...instance.kind === 'effect' && typeof instance.effect?.sourceActorId === 'string' && instance.effect.sourceActorId
        && { applier: instance.effect.sourceActorId },
      ...active.has(instance.automation) ? { poolOrder: active.get(instance.automation) } : { inactive: true } });
  }
  return { sources, problems };
}

/**
 * The automation objects of the sheet's active sources with their position in v1's `resourceDefinitions` order, which
 * decides the last (defining) source of a shared pool: equipped armor, weapons, features (with companion training and
 * effect features), heritage, loadout cards and an available borrowed card, items with quantity, then the borrowed
 * card and its spells again (v1's `copied`), then effects. A source listed twice takes its last position. Spells of
 * owned cards are not active here, as v1 reads no resources from them.
 */
function activeAutomations(c: CharacterSheet): Map<unknown, number> {
  const order = new Map<unknown, number>();
  const copied = activeCardSources(c).filter(source => source.key.startsWith('card:Copycat/')).map(source => source.auto);
  const effects = c.effects.map(effect => (effect as { automation?: unknown }).automation);
  [...automationSources(c), ...copied, ...effects].forEach((automation, i) => { if (automation !== undefined) order.set(automation, i); });
  return order;
}

/**
 * The v1-defined custom resources (v1 `resourceDefinitions`: active sources, the borrowed card again, then effects), each
 * key once at the rank where it was first declared, with its last definition's group, maximum and `groupMax` evaluated as
 * v1 evaluates them (task N2). They share the resources map with v2 pools, so group rooms and re-clamping count them.
 */
function legacyResources(c: CharacterSheet): LegacyResource[] {
  const copied = activeCardSources(c).filter(source => source.key.startsWith('card:Copycat/')).map(source => source.auto);
  const out = new Map<string, LegacyResource>();
  [...automationSources(c), ...copied, ...c.effects].forEach((automation, i) => {
    if (!automation || typeof automation !== 'object' || Object.hasOwn(automation, 'rules')) return;
    ((automation as { resources?: ResourceDef[] }).resources ?? []).forEach((resource, j) => {
      if (!resource || typeof resource.id !== 'string') return;
      const rank = out.get(resource.id)?.rank ?? i * MAX_STATE_ITEMS + j;
      out.set(resource.id, { key: resource.id, rank, ...resource.group !== undefined && { group: resource.group },
        ...resource.groupMax !== undefined && { groupMax: evalValue(resource.groupMax, c) },
        ...resource.max !== undefined && { max: Math.max(0, evalValue(resource.max, c)) } });
    });
  });
  return [...out.values()];
}

/**
 * Task G3h: the v1 `usesOverrides` of the sheet's active v1 sources (v1 `automationSources`, the sources `usesMax` reads), the
 * highest per usage key, for a v2 source's `source` counter (`counterOverride`).
 */
function legacyUsesOverrides(c: CharacterSheet): Record<string, number> {
  const out: Record<string, number> = {};
  for (const automation of automationSources(c)) {
    if (!automation || typeof automation !== 'object' || Object.hasOwn(automation, 'rules')) continue;
    for (const [key, value] of Object.entries(automation.usesOverrides ?? {}))
      if (typeof value === 'number' && Number.isFinite(value)) out[key] = Math.max(out[key] ?? 0, value);
  }
  return out;
}

/** The sheet's shared pool values (its character-level `resources` map) that the runtime can read: finite numbers only. */
function poolValues(c: CharacterSheet): Record<string, number> {
  const out: Record<string, number> = {};
  const saved: unknown = c.resources;
  if (saved && typeof saved === 'object' && !Array.isArray(saved))
    for (const [key, value] of Object.entries(saved)) if (typeof value === 'number' && Number.isFinite(value)) out[key] = value;
  return out;
}

let materializing = false;

/**
 * Stores the initial value of every shared pool that an active v2 source defines and the sheet does not hold yet, as
 * v1's `syncResources` stores its resources' initial values, so v1 readers (`@<pool>`, `requiresResource`...) see the
 * value v2 reads. As v1 clamps its own resources there, every defined pool is also re-clamped to 0 and its current
 * maximum, then to its group's remaining `groupMax` room in v1's resource order (task N2), so a lowered maximum lowers
 * the stored value. A pool whose values cannot be evaluated is left as it is; v2 runs report it.
 */
export function materializeSharedPools(c: CharacterSheet): void {
  if (materializing) return;
  const all = sheetSources(c);
  if (!all.sources.some(source => poolDeclarations(source.automation).shared.length)) return;
  materializing = true;
  try {
    const ctx = contextFor(c, lazyActor(c, 'self'), { sources: all.sources }, false);
    for (const [key, value] of sharedPoolInitials(ctx)) if (typeof value === 'number') (c.resources ??= {})[key] = value;
  } finally { materializing = false; }
}

/**
 * Applies a reset event's v2 resource resets to the sheet (`periodResourceResets`, v1's rest rules for `resetOn` and
 * `longRestLoss`): shared pools in the character-level `resources` map, local resources in their source's saved record.
 * Does nothing while the saved automation state is invalid or newer (no v2 source can run then).
 */
export function applyPeriodResourceResets(c: CharacterSheet, periods: ReadonlySet<Reset>, longRest: boolean): void {
  const all = sheetSources(c);
  const state = readAutomationState(c);
  if (!all.sources.length || c.automationState !== undefined && !state) return;
  const wasMaterializing = materializing;
  materializing = true;
  let result: ReturnType<typeof periodResourceResets>;
  try {
    result = periodResourceResets(contextFor(c, lazyActor(c, 'self'), { sources: all.sources }, false), periods, longRest);
  } finally { materializing = wasMaterializing; }
  for (const [key, value] of result.pools) (c.resources ??= {})[key] = value;
  if (!result.resources.size) return;
  const saved = state ?? (c.automationState = { version: AUTOMATION_STATE_VERSION, sources: {} });
  const byKey = new Map(all.sources.map(source => [source.key, source]));
  for (const [key, values] of result.resources) {
    const source = byKey.get(key)!;
    const record = saved.sources[key] ??= { source: { kind: source.kind, name: source.name.slice(0, MAX_STATE_STRING) } };
    if (record.legacy) continue;
    const resources = record.resources ??= {};
    for (const [id, value] of values) resources[id] = value;
  }
}

/**
 * Task RD3 (`presentation.spellcastCounter`, v1 `automaticRestUse`): whether the v2 source `automation` of the sheet declares a
 * Spellcast roll counter that has no use left, so the card's prose Spellcast roll button is blocked. False for a v1 source, a
 * source without the field or a counter that cannot be read.
 */
export function spellcastCounterSpent(c: CharacterSheet, automation: object | undefined): boolean {
  // Only a source that declares the counter pays for the source lookup (the sheet asks this once per Spellcast button it renders).
  if (!automation || typeof (automation as { presentation?: { spellcastCounter?: unknown } }).presentation?.spellcastCounter !== 'string') return false;
  const all = sheetSources(c);
  const source = all.sources.find(item => item.automation === automation);
  const counter = source?.automation.presentation?.spellcastCounter;
  if (!source || counter === undefined) return false;
  const uses = counterUses(contextFor(c, lazyActor(c, 'self'), { sources: all.sources }, false), source, counter);
  return uses.ok && uses.used >= uses.max;
}

const traitValues = (pick:(name: TraitName) => number) =>
  Object.fromEntries(TRAITS.map(name => [name, pick(name)])) as Record<TraitName, number>;

/** Read model of a sheet's character. `stats` are the derived totals, including v1 and v2 passive modifiers. */
export function sheetActor(c: CharacterSheet, id: string): ActorSnapshot {
  return withDerivedValues(c, () => eagerActor(c, id));
}

function eagerActor(c: CharacterSheet, id: string): ActorSnapshot {
  const derived = derivedStats(c);
  const spellcast = c.traits.find(trait => trait.spellcast)?.name;
  return actorSnapshot(c, id, { proficiency: derived.proficiency, spellcast: spellcast ? traitTotal(c, spellcast) : 0,
    evasion: derived.evasion, armorScore: derived.armorSlots, majorThreshold: derived.major, severeThreshold: derived.severe,
    traits: traitValues(name => traitTotal(c, name)) });
}

/**
 * The same read model with stats computed on access, one value at a time, for evaluating passive modifiers:
 * a modifier may read another derived stat without computing (and depending on) every stat.
 */
function lazyActor(c: CharacterSheet, id: string): ActorSnapshot {
  const lazy = <T extends object>(fields: Record<string, () => number | object>): T => {
    const out = {} as T;
    for (const [key, get] of Object.entries(fields)) Object.defineProperty(out, key, { enumerable: true, get });
    return out;
  };
  const spellcast = c.traits.find(trait => trait.spellcast)?.name;
  return actorSnapshot(c, id, lazy<ActorSnapshot['stats']>({
    proficiency: () => derivedStat(c, 'proficiency'),
    spellcast: () => spellcast ? traitTotal(c, spellcast) : 0,
    evasion: () => derivedStat(c, 'evasion'),
    armorScore: () => derivedStat(c, 'armorSlots'),
    majorThreshold: () => derivedStat(c, 'major'),
    severeThreshold: () => derivedStat(c, 'severe'),
    traits: () => lazy<Record<TraitName, number>>(Object.fromEntries(TRAITS.map(name => [name, () => traitTotal(c, name)]))),
  }));
}

/** The Hope total scars count against: a saved whole number, else 6, as the host's `DeathMoves.hopeTotal`. */
function hopeTotal(c: CharacterSheet): number {
  const total: unknown = c.hope?.total;
  return typeof total === 'number' && Number.isFinite(total) ? Math.max(0, Math.trunc(total)) : 6;
}

/** An optional saved count: absent or null is 0; any other non-number is unusable (undefined). */
function savedCount(value: unknown): number | undefined {
  if (value === undefined || value === null) return 0;
  return typeof value === 'number' ? value : undefined;
}

/** Task J2: the companion's Stress track (marked, slots) while a source declares a companion and the companion exists. */
function companionStress(c: CharacterSheet): { marked: number; max: number } | undefined {
  const stress = c.companion?.stress;
  return companionRules(c) && stress ? { marked: stress.on, max: stress.slots } : undefined;
}

/** Task I7: the active weapon of a slot, as `weaponDie` finds it (an effect's replacement weapon counts). */
function slotWeapon(c: CharacterSheet, slot: 'primary' | 'secondary') {
  return activeWeapons(c).find(weapon => weapon.slot.toLowerCase() === slot);
}

function actorSnapshot(c: CharacterSheet, id: string, stats: ActorSnapshot['stats']): ActorSnapshot {
  const spellcast = c.traits.find(trait => trait.spellcast)?.name;
  const base = (name: TraitName) => c.traits.find(trait => trait.name === name)?.mod ?? 0;
  return {
    id,
    name: c.name,
    level: c.level,
    tier: tierOf(c.level),
    hasSpellcast: spellcast !== undefined,
    lockedHp: c.effects.reduce((sum, effect) => sum + Math.max(0, effect.lockedHp ?? 0), 0),
    base: { proficiency: c.proficiency.on, spellcast: spellcast ? base(spellcast) : 0, traits: traitValues(base) },
    stats,
    tracks: {
      hp: { marked: c.hp.on, max: c.hp.slots },
      stress: { marked: c.stress.on, max: c.stress.slots },
      armor: { marked: c.armorTrack.on, max: c.armorTrack.slots },
      hope: { current: c.hope.on, max: c.hope.slots },
      // Ownerless core pools (task N1); absent saved values read as 0, as everywhere in the sheet code. A saved value
      // that is not a number leaves the track out, so reading it fails visibly (as on the host).
      ...savedCount(c.scars) !== undefined && { scars: { marked: savedCount(c.scars)!, max: hopeTotal(c) } },
      ...savedCount(c.permanentHp) !== undefined && { permanentHp: { marked: savedCount(c.permanentHp)!, max: c.hp.slots } },
      // Gold (task N2): the character's coins, an amount without a maximum.
      ...savedCount(c.gold) !== undefined && { gold: { current: savedCount(c.gold)! } },
      // Task J2: the companion's Stress while an active source declares a companion and the companion exists.
      ...companionStress(c) && { companionStress: companionStress(c)! },
    },
    effects: c.effects.map(effect => {
      const key = (effect as { key?: unknown }).key;
      return { id: effect.id, key: typeof key === 'string' && key ? key : effect.name,
        // A DM-managed effect, and (task I5) a permanent one that only sheet edit mode removes, is never replaced or removed by a rule.
        ...(effect.dmManaged || (effect.until as string | undefined) === 'permanent') && { protected: true },
        ...typeof effect.group === 'string' && effect.group && { group: effect.group },
        // Task I7: the tags `hasEffectTag` reads in a run, through the same derivation as the committed sheet (`effectTags`).
        ...effectTags(effect).length && { tags: effectTags(effect) },
        // Task L3: the saved bindings `effectParam` reads.
        ...effectParams(effect as unknown as Record<string, unknown>),
        ...(typeof effect.sourceKey === 'string' ? { source: effect.sourceKey }
          : effect.source !== undefined ? { source: effect.source } : {}) };
    }),
  };
}

/**
 * Task K7: the read model of another party member from its host-linked copy (`linkedActors`): identity, level, core tracks, the
 * HP floor (permanently marked and locked HP) and effects. Every derived stat and trait reads 0, as a claim's inviting character
 * does; the host applies a change of it to the live sheet and refuses one staged from a stale copy.
 */
/**
 * Task K9 (`effectState` on a sheet; the host's SheetQueries.effectState): the number state `state` of the first effect of `key`
 * (a v1 effect by its name) the sheet holds: the saved value (`automationState.sources["effect:<id>"].state`), else the literal
 * number `initial` of the effect's own passive `state` declaration; for a v1 effect, `counter.value` as its `counter` (v1 Lunar
 * Phases). Undefined otherwise.
 */
export function effectStateOf(c: Pick<CharacterSheet, 'effects' | 'automationState'>, key: string, state: string): number | undefined {
  const effect = (c.effects as unknown as Record<string, unknown>[]).find(item => isObject(item)
    && (typeof item.key === 'string' && item.key ? item.key === key : item.name === key));
  if (!effect) return undefined;
  if (typeof effect.key !== 'string' || !effect.key) {
    const value = state === 'counter' && isObject(effect.counter) ? effect.counter.value : undefined;
    return typeof value === 'number' && Number.isFinite(value) ? value : undefined;
  }
  const saved = (c.automationState as { sources?: Record<string, { state?: Record<string, unknown> }> } | undefined)
    ?.sources?.[`effect:${String(effect.id)}`]?.state?.[state];
  if (typeof saved === 'number' && Number.isFinite(saved)) return saved;
  const rules = isObject(effect.automation) && Array.isArray(effect.automation.rules) ? effect.automation.rules as unknown[] : [];
  for (const rule of rules) {
    if (!isObject(rule) || !isObject(rule.trigger) || rule.trigger.type !== 'passive' || rule.condition !== undefined || !Array.isArray(rule.steps)) continue;
    for (const step of rule.steps as unknown[])
      if (isObject(step) && step.type === 'state' && step.id === state && step.valueType === 'number')
        return typeof step.initial === 'number' && Number.isFinite(step.initial) ? step.initial : undefined;
  }
  return undefined;
}

export function linkedActorSnapshot(linked: LinkedActor): ActorSnapshot {
  const traits = traitValues(() => 0);
  return { id: linked.id, name: linked.name, level: linked.level, tier: tierOf(linked.level), lockedHp: linked.lockedHp,
    base: { proficiency: 0, spellcast: 0, traits },
    stats: { proficiency: 0, spellcast: 0, evasion: 0, armorScore: 0, majorThreshold: 0, severeThreshold: 0, traits },
    tracks: { hp: { marked: linked.hp.on, max: linked.hp.slots }, stress: { marked: linked.stress.on, max: linked.stress.slots },
      armor: { marked: linked.armorTrack.on, max: linked.armorTrack.slots }, hope: { current: linked.hope.on, max: linked.hope.slots },
      permanentHp: { marked: linked.permanentHp, max: linked.hp.slots } },
    effects: linked.effects.map(effect => ({ id: effect.id, key: effect.key, ...effect.source !== undefined && { source: effect.source },
      ...effect.protected && { protected: true }, ...effect.group !== undefined && { group: effect.group } })),
    // Task Z5: the spent limited uses the host lists (`restoreUse`).
    ...Array.isArray(linked.spentUses) && { spentUses: linked.spentUses } };
}

const catalogId = (row: { catalog?: { id?: unknown } } | undefined) => typeof row?.catalog?.id === 'string' ? row.catalog.id : undefined;
const sameDomain = (a: string, b: string) => a.toLowerCase() === b.toLowerCase();

/** A runtime context for the sheet's character. `fear` and other actors come from the caller when known. */
export function sheetContext(c: CharacterSheet, options: DispatchOptions & {
  sources?: readonly RuntimeSource[];
  fear?: { value: number; max: number };
  actors?: Record<string, ActorSnapshot>;
  interactions?: RuntimeContext['interactions'];
  rollDie?: RuntimeContext['rollDie'];
  createId?: RuntimeContext['createId'];
  /** The party `selectTargets` offers; members also given in `actors` are offered with their snapshot. */
  party?: RuntimeContext['party'];
  /** Task I6: the served ancestry catalog, for `ancestries()`, `ancestryFeatures()` and `replaceAncestry`. */
  ancestries?: readonly AncestryCatalogEntry[];
  /** Task Z5: the character's own spent limited uses as its host-linked copy lists them (`restoreUse`). */
  selfUses?: readonly import('./schema').SpentUse[];
} = {}): RuntimeContext {
  const actor = options.actor ?? 'self';
  return contextFor(c, sheetActor(c, actor), options);
}

/** `copyState: false` shares the sheet's saved state; only for read-only passive evaluation. */
function contextFor(c: CharacterSheet, self: ActorSnapshot, options: Parameters<typeof sheetContext>[1] & object,
  copyState = true): RuntimeContext {
  const actor = self.id;
  const quantities: Record<string, number> = {};
  for (const item of c.inventory) if (typeof item.instanceId === 'string') quantities[item.instanceId] = item.qty;
  const state: WorkflowState = {
    actors: { ...options.actors, [actor]: options.selfUses?.length ? { ...self, spentUses: options.selfUses } : self },
    fear: options.fear ?? { value: 0, max: 12 },
    sources: (() => { const sources = readAutomationState(c)?.sources ?? {}; return copyState ? structuredClone(sources) : sources; })(),
    quantities,
    pools: poolValues(c),
  };
  const cards = () => [...c.loadout, ...c.vault];
  let legacy: LegacyResource[] | undefined;
  return {
    actor,
    character: { class: c.className, subclass: c.subclass, ancestries: c.ancestry.split(' / ').filter(Boolean),
      community: c.community, ancestry: c.ancestry, ...c.ancestryFeature !== undefined && { ancestryFeature: c.ancestryFeature } },
    queries: {
      hasFeature: name => hasFeature(c, name),
      hasSheetFeature: name => c.features.some(feature => feature.name === name),
      hasCard: id => cards().some(card => catalogId(card) === id),
      inLoadout: id => c.loadout.some(card => catalogId(card) === id),
      equipped: (kind, id) => kind === 'weapons' ? c.activeWeapons.some(weapon => id === undefined || catalogId(weapon) === id)
        : kind === 'armor' ? !!c.activeArmor && (id === undefined || catalogId(c.activeArmor) === id)
        : c.inventory.some(item => item.qty > 0 && (id === undefined || catalogId(item) === id)),
      weaponDie: slot => Number(/\d*d(\d+)/i.exec(slotWeapon(c, slot)?.damage ?? '')?.[1] ?? 0),
      // Task I7: the weapon's name and saved range text (absent for an empty slot).
      weaponName: slot => slotWeapon(c, slot)?.name,
      weaponRange: slot => slotWeapon(c, slot)?.range,
      hasEffectTag: tag => c.effects.some(effect => effectTags(effect).includes(tag)),
      effectState: (key, state) => effectStateOf(c, key, state),
      // Task J4: the card source's own row is the one holding its instance ID (a spell's or borrowed card's key extends it).
      cards: source => {
        const rowKey = source.key.split('/')[0];
        const view = (card: CharacterSheet['loadout'][number]) => ({ name: card.name, level: Number.isInteger(card.level) ? card.level : 0,
          domain: card.domain, permanent: card.permanentlyVaulted === true, own: card.instanceId === rowKey });
        return { loadout: c.loadout.map(view), vault: c.vault.map(view), fixed: c.testingCharacter === true };
      },
      // Task J2: the companion lifecycle's availability and training picks (v1 companionAvailable, hasCompanionTraining).
      companionAvailable: () => companionAvailable(c),
      // Task I6: the ancestry catalog collections, where the caller supplies the served catalog.
      ...options.ancestries && {
        ancestries: () => options.ancestries!.map(entry => entry.name),
        ancestryFeatures: (ancestry: string) => ancestryFeatureNames(options.ancestries!, ancestry),
      },
      effectParam: (key, name) => {
        // The first held effect with the key (its name without one), as hasEffect reads it.
        const held = c.effects.find(effect => {
          const own = (effect as { key?: unknown }).key;
          return (typeof own === 'string' && own ? own : effect.name) === key;
        });
        const params = effectParams(held as unknown as Record<string, unknown> | undefined).params;
        return params && Object.hasOwn(params, name) ? params[name] : undefined;
      },
      companionTraining: id => companionRules(c) && c.companion ? c.companion.training.filter(training => training.id === id).length : 0,
      loadoutCount: domain => c.loadout.filter(card => sameDomain(card.domain, domain)).length,
      cardCount: domain => cards().filter(card => sameDomain(card.domain, domain)).length,
      // Task G3h: a v1 resource definition or an active v2 shared pool (the keys group rooms count, `groupMembers`).
      hasPool: id => groupMembers(options.sources ?? sheetSources(c).sources, legacy ??= legacyResources(c)).has(id),
    },
    state,
    sources: Object.fromEntries((options.sources ?? []).map(source => [source.key, source])),
    // Read only by group rooms and re-clamping (task N2), so it is built on first read.
    get legacyResources() { return legacy ??= legacyResources(c); },
    get legacyUsesOverrides() { return legacyUsesOverrides(c); },
    // Task J1: v1 beastformFree of inventory items with quantity, which a v2 transform reads after the v2 waivers (a mixed sheet).
    get legacyFormWaivers() {
      return c.inventory.filter(item => item.qty > 0 && automationKind(item.automation) === 'v1' && Array.isArray(item.automation?.beastformFree))
        .map(item => ({ name: item.name, group: V1_FORM_GROUP, forms: [...item.automation!.beastformFree!] }));
    },
    templates: options.templates,
    handlers: options.handlers,
    interactions: options.interactions,
    rollDie: options.rollDie,
    createId: options.createId,
    ...options.party && { party: options.party },
    ...activeGeneratedWeapon(c) !== undefined && { generatedWeapon: activeGeneratedWeapon(c) },
  };
}

/** A v2 source's folded passive contribution to some stats; `problem` is set when it could not be evaluated. */
export interface PassiveStatValue { value: number; problem?: string }

/**
 * A derived value that depends on its own total. It propagates (it is not an evaluation error, so no rule catches
 * it) to the fold that started the cycle, which reports the cycle on its participating source.
 */
class CycleError extends Error {
  constructor(readonly root: string, readonly path: readonly string[]) {
    super(`A v2 passive modifier depends on its own total: ${path.join(' -> ')}`);
  }
}

interface FoldFrame { key: string; taint: Set<string> }
interface FoldResult { values: Map<object, PassiveStatValue>; taint: ReadonlySet<string> }

/**
 * Folds v2 passive stat operations for one unchanged sheet. Results are memoized per stat set, so a session must
 * end before the sheet changes; the v1 engine opens one per outermost derived-value computation.
 *
 * Cycle handling is order-independent: a fold re-entered while it is running fails the source that led back to it,
 * which contributes nothing. A cached result that caught a cycle remembers the cycle's stats (`taint`, inherited by
 * every fold that reads it), so reading it from inside one of those stats reports the cycle there too.
 */
export interface PassiveFoldSession {
  /** `stats` are v2 stat names; `automations` are the active v2 automation blocks, keyed in the result by object. */
  values(automations: readonly object[], stats: readonly string[]): Map<object, PassiveStatValue>;
  /**
   * Passive roll modifiers (see `isPassiveRollModifier`) of the active v2 automation blocks that apply to one roll,
   * keyed in the result by object. Roll modifiers are not stats, so they take no part in cycle detection; they read
   * derived stats lazily through the same actor as the stat fold.
   */
  rollModifiers(automations: readonly object[], roll: RollContextData, meta: RollMeta): Map<object, PassiveRollValue>;
}

/** A passive roll modifier contribution: a whole flat value and/or dice text such as `1d4`. */
export interface PassiveRollTerm { value: number; dice?: string }

/** A v2 source's passive roll modifiers for one roll; `problem` is set when they could not be evaluated (no terms). */
export interface PassiveRollValue { terms: PassiveRollTerm[]; problem?: string }

/** Task M3b: subtracted dice (a penalty die) lead with a minus, as v1's `-1d6`, which the roll writes as a negative dice term. */
const diceString = (dice: { count: number; sides: number; bonus?: number; subtract?: true }): string =>
  `${dice.subtract ? '-' : ''}${dice.count}d${dice.sides}${dice.bonus ? `${dice.bonus > 0 ? '+' : ''}${dice.bonus}` : ''}`;

/** Dice of a roll modifier must be a positive whole count of dice with at least one side, like every v1 dice term. */
const validDice = (dice: { count: number; sides: number; bonus?: number }): boolean =>
  Number.isSafeInteger(dice.count) && dice.count >= 1 && Number.isSafeInteger(dice.sides) && dice.sides >= 1
  && (dice.bonus === undefined || Number.isSafeInteger(dice.bonus));

export function passiveFoldSession(c: CharacterSheet): PassiveFoldSession {
  const stack: FoldFrame[] = [];
  const memo = new Map<string, FoldResult>();
  let setup: { byAutomation: Map<object, RuntimeSource>; problems: SourceProblem[]; instances: Map<unknown, string>;
    ctx: RuntimeContext } | undefined;
  const prepare = () => {
    if (setup) return setup;
    const { sources, problems } = sheetSources(c);
    setup = {
      byAutomation: new Map<object, RuntimeSource>(sources.map(source => [source.automation, source])),
      problems,
      instances: new Map<unknown, string>(sourceInstances(c).map(instance => [instance.automation, instance.key])),
      ctx: contextFor(c, lazyActor(c, 'self'), { sources, fear: { value: gmFearValue(), max: 12 } }, false),
    };
    return setup;
  };
  /** Records that the running folds read a value whose cycle involves `taint`, failing if one of them is running. */
  const consume = (key: string, taint: ReadonlySet<string>) => {
    const at = stack.findIndex(frame => taint.has(frame.key));
    if (at >= 0) throw new CycleError(stack[at].key, [...stack.slice(at).map(frame => frame.key), key, stack[at].key]);
    taint.forEach(key => stack.at(-1)?.taint.add(key));
  };
  const unrunnable = (automation: object): string => {
    if (c.effects.some(effect => effect.weapon?.automation === automation))
      return 'A replacement weapon granted by an effect has no source instance, so its v2 passive modifiers cannot apply';
    const { instances, problems } = prepare();
    const instance = instances.get(automation);
    return (instance === undefined ? undefined : problems.find(item => item.source === instance)?.message)
      ?? 'This v2 source has no instance ID yet; sync the sheet automation state before its passive modifiers apply';
  };
  const fold = (source: RuntimeSource, stats: readonly string[], key: string, frame: FoldFrame): PassiveStatValue => {
    let result: ReturnType<typeof collectPassiveStats>;
    try {
      result = collectPassiveStats(prepare().ctx, [source], stats);
    } catch (error) {
      if (!(error instanceof CycleError) || error.root !== key) throw error;
      error.path.forEach(item => frame.taint.add(item));
      return { value: 0, problem: error.message };
    }
    const diagnostic = result.diagnostics[0];
    if (diagnostic)
      return { value: 0, problem: `Passive modifier at ${diagnostic.path || '/'} could not be evaluated: ${diagnostic.message}`
        + (result.diagnostics.length > 1 ? ` (and ${result.diagnostics.length - 1} more)` : '') };
    let value = 0;
    for (const operation of result.operations) {
      const amount = operation.type === 'modify' ? operation.value : operation.type === 'grant' ? operation.amount : 0;
      // v1 modifiers only produce whole numbers (fractions need an explicit divisor and rounding); keep that.
      if (typeof amount !== 'number' || !Number.isSafeInteger(amount))
        return { value: 0, problem: `Passive ${String(operation.type)} of ${String(operation.stat)} must be a whole number, got ${String(amount)}; `
          + 'round it explicitly with floor() or ceil()' };
      value += amount;
    }
    return { value };
  };
  const rollMemo = new Map<string, Map<object, PassiveRollValue>>();
  const hasPassiveRoll = (automation: object): boolean => {
    const rules = (automation as { rules?: unknown }).rules;
    return Array.isArray(rules) && rules.some(rule => typeof rule === 'object' && rule !== null && isPassiveRollModifier(rule as Rule));
  };
  return {
    rollModifiers(automations, roll, meta) {
      const key = JSON.stringify([roll, meta]);
      const cached = rollMemo.get(key);
      if (cached && automations.every(automation => cached.has(automation))) return cached;
      const values = new Map<object, PassiveRollValue>(cached);
      for (const automation of automations) {
        if (values.has(automation)) continue;
        if (!hasPassiveRoll(automation)) { values.set(automation, { terms: [] }); continue; }
        const source = prepare().byAutomation.get(automation);
        if (!source) { values.set(automation, { terms: [], problem: unrunnable(automation) }); continue; }
        const { modifiers, diagnostics } = collectPassiveRollModifiers(prepare().ctx, [source], roll, meta);
        const diagnostic = diagnostics[0];
        const fraction = modifiers.find(item => !Number.isSafeInteger(item.value));
        const badDice = modifiers.find(item => item.dice && !validDice(item.dice));
        values.set(automation, diagnostic
          ? { terms: [], problem: `Passive roll modifier at ${diagnostic.path || '/'} could not be evaluated: ${diagnostic.message}`
            + (diagnostics.length > 1 ? ` (and ${diagnostics.length - 1} more)` : '') }
          // v1 modifier values are whole numbers; fractions need an explicit floor() or ceil(), as for stats.
          : fraction ? { terms: [], problem: `Passive roll modifier must be a whole number, got ${String(fraction.value)}; `
            + 'round it explicitly with floor() or ceil()' }
          : badDice?.dice ? { terms: [], problem: `Passive roll modifier dice must be a whole number of dice with sides, got ${diceString(badDice.dice)}` }
          : { terms: modifiers.map(item => ({ value: item.value, ...item.dice && { dice: diceString(item.dice) } })) });
      }
      rollMemo.set(key, values);
      return values;
    },
    values(automations, stats) {
      const key = [...new Set(stats)].sort().join(',');
      const cached = memo.get(key);
      if (cached && automations.every(automation => cached.values.has(automation))) {
        consume(key, cached.taint);
        return cached.values;
      }
      const running = stack.findIndex(frame => frame.key === key);
      if (running >= 0) throw new CycleError(key, [...stack.slice(running).map(frame => frame.key), key]);
      const frame: FoldFrame = { key, taint: new Set() };
      stack.push(frame);
      try {
        const values = new Map<object, PassiveStatValue>();
        for (const automation of automations) {
          if (values.has(automation)) continue;
          const source = prepare().byAutomation.get(automation);
          values.set(automation, source ? fold(source, stats, key, frame) : { value: 0, problem: unrunnable(automation) });
        }
        memo.set(key, { values, taint: frame.taint });
        return values;
      } finally {
        stack.pop();
        frame.taint.forEach(item => stack.at(-1)?.taint.add(item));
      }
    },
  };
}

/**
 * Folds the passive `modify` and source-lifetime `grant` operations for `stats` (v2 stat names) of the given
 * active v2 automation blocks of a sheet, keyed by automation object. The caller (the v1 engine's derived values)
 * decides which sources are active, so v1 and v2 sources share one activity, ordering and labelling model.
 * Values read derived stats lazily. A source that cannot be evaluated (a cycle, an evaluation failure, a
 * non-integer value, no instance ID, invalid automation or saved state) contributes nothing and reports why.
 */
export function passiveStatValues(c: CharacterSheet, automations: readonly object[], stats: readonly string[]):
  Map<object, PassiveStatValue> {
  return withDerivedValues(c, scope => (scope.fold ??= passiveFoldSession(c)).values(automations, stats));
}

/**
 * The passive roll modifiers of the given active v2 automation blocks that apply to a roll, keyed by automation
 * object (task O2). The v1 engine's `rollBonus` folds them beside its own roll modifiers, so both share one
 * activity, ordering and labelling model. A source that cannot be evaluated contributes nothing and reports why.
 */
export function passiveRollModifierValues(c: CharacterSheet, automations: readonly object[], roll: RollContextData, meta: RollMeta):
  Map<object, PassiveRollValue> {
  return withDerivedValues(c, scope => (scope.fold ??= passiveFoldSession(c)).rollModifiers(automations, roll, meta));
}

export interface SheetAction { source: RuntimeSource; rule: Rule }

/** Runnable v2 actions beside the sheet's v1 actions; condition failures are returned as diagnostics. */
export function v2Actions(c: CharacterSheet, options: DispatchOptions = {}):
  { actions: SheetAction[]; problems: SourceProblem[]; diagnostics: RuntimeDiagnostic[] } {
  const { sources, problems } = sheetSources(c, options);
  const ctx = sheetContext(c, { ...options, sources });
  const actions: SheetAction[] = [];
  const diagnostics: RuntimeDiagnostic[] = [];
  for (const source of sources) {
    const result = availableActions(ctx, source);
    actions.push(...result.rules.map(rule => ({ source, rule })));
    diagnostics.push(...result.diagnostics);
  }
  return { actions, problems, diagnostics };
}

/** Runs one v2 rule of a sheet source. The sheet is not modified; the caller commits a completed result. */
export async function runSheetRule(c: CharacterSheet, sourceKey: string, ruleId: string,
  options: Parameters<typeof sheetContext>[1] & { event?: Record<string, unknown> } = {}): Promise<RuntimeResult> {
  const { sources, problems } = sheetSources(c, options);
  const source = sources.find(item => item.key === sourceKey);
  if (!source) {
    const problem = problems.find(item => item.source === sourceKey);
    return { status: 'failed', diagnostics: [{ path: '', code: 'source', source: sourceKey,
      message: problem?.message ?? `No runnable v2 source "${sourceKey}" on this sheet` }] };
  }
  return runRule(sheetContext(c, { ...options, sources }), source, ruleId, options.event);
}
