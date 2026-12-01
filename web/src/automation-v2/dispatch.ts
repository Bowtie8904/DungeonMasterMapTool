// Minimal v2 dispatch for character sheets (backlog task C). v1 sources stay on the v1 engine; v2 sources are
// enumerated, validated, and run through runtime.ts against a workflow state built from the sheet. Their passive
// stat operations fold into the v1 engine's derived values through `passiveStatValues` (task O1).
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Runtime".

import { readAutomationState, sourceInstances, type SourceInstance } from '../daggerheart/automation-state';
import { tierOf, type CharacterSheet, type TraitName } from '../daggerheart/data';
import { derivedStat, derivedStats, gmFearValue, hasFeature, traitTotal } from '../daggerheart/engine';
import { automationKind } from './catalog';
import { CatalogValidationError } from './diagnostics';
import { EvaluationError, type ActorSnapshot } from './evaluate';
import { availableActions, collectPassiveStats, runRule, type RegisteredHandler, type RuntimeContext, type RuntimeDiagnostic,
  type RuntimeResult, type RuntimeSource, type WorkflowState } from './runtime';
import { CATEGORIES, TRAITS, type Automation, type Category, type Rule, type Template } from './schema';
import { validateCatalog } from './validate';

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

const validated = new WeakMap<object, string | true>();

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

/** Validates one source's automation as a single-entry catalog; the result is cached per automation object. */
function validationProblem(automation: object, category: Category, name: string, options: DispatchOptions): string | undefined {
  const cached = options.templates || options.handlers ? undefined : validated.get(automation);
  if (cached !== undefined) return cached === true ? undefined : cached;
  let result: string | true = true;
  try {
    validateCatalog({ format: 'dmmap-daggerheart', version: 2, category, entries: [{ id: 'source', name: name || 'source', automation }] }, {
      templates: options.templates,
      handlers: Object.fromEntries(Object.entries(options.handlers ?? {}).map(([id, handler]) => [id, handler.signature])),
    });
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    result = error.diagnostics.slice(0, 5).map(d => `${d.path.replace(/^\/entries\/0\/automation/, '') || '/'}: ${d.message}`).join('; ')
      + (error.diagnostics.length > 5 ? ` (and ${error.diagnostics.length - 5} more)` : '');
  }
  if (!options.templates && !options.handlers) validated.set(automation, result);
  return result === true ? undefined : result;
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
  for (const instance of sourceInstances(c)) {
    if (automationKind(instance.automation) !== 'v2') continue;
    const row = rows.get(instance.key);
    const category = categoryOf(instance, row);
    if (stateProblem) {
      problems.push({ source: instance.key, name: instance.name,
        message: 'Saved automation state is invalid or from a newer version, so v2 sources cannot run' });
      continue;
    }
    const problem = validationProblem(instance.automation as object, category, instance.name, options);
    if (problem) {
      problems.push({ source: instance.key, name: instance.name, message: `Invalid v2 automation: ${problem}` });
      continue;
    }
    const id = typeof row?.catalog?.id === 'string' && row.catalog.id ? row.catalog.id : instance.name;
    sources.push({ key: instance.key, kind: instance.kind, id, name: instance.name, category,
      automation: instance.automation as Automation, inventory: category === 'items' || category === 'consumables' });
  }
  return { sources, problems };
}

const traitValues = (pick: (name: TraitName) => number) =>
  Object.fromEntries(TRAITS.map(name => [name, pick(name)])) as Record<TraitName, number>;

/** Read model of a sheet's character. `stats` are the derived totals, including v1 and v2 passive modifiers. */
export function sheetActor(c: CharacterSheet, id: string): ActorSnapshot {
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

function actorSnapshot(c: CharacterSheet, id: string, stats: ActorSnapshot['stats']): ActorSnapshot {
  const spellcast = c.traits.find(trait => trait.spellcast)?.name;
  const base = (name: TraitName) => c.traits.find(trait => trait.name === name)?.mod ?? 0;
  return {
    id,
    name: c.name,
    level: c.level,
    tier: tierOf(c.level),
    base: { proficiency: c.proficiency.on, spellcast: spellcast ? base(spellcast) : 0, traits: traitValues(base) },
    stats,
    tracks: {
      hp: { marked: c.hp.on, max: c.hp.slots },
      stress: { marked: c.stress.on, max: c.stress.slots },
      armor: { marked: c.armorTrack.on, max: c.armorTrack.slots },
      hope: { current: c.hope.on, max: c.hope.slots },
    },
    effects: c.effects.map(effect => {
      const key = (effect as { key?: unknown }).key;
      return { id: effect.id, key: typeof key === 'string' && key ? key : effect.name,
        ...(typeof effect.sourceKey === 'string' ? { source: effect.sourceKey }
          : effect.source !== undefined ? { source: effect.source } : {}) };
    }),
  };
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
} = {}): RuntimeContext {
  const actor = options.actor ?? 'self';
  return contextFor(c, sheetActor(c, actor), options);
}

function contextFor(c: CharacterSheet, self: ActorSnapshot, options: Parameters<typeof sheetContext>[1] & object): RuntimeContext {
  const actor = self.id;
  const quantities: Record<string, number> = {};
  for (const item of c.inventory) if (typeof item.instanceId === 'string') quantities[item.instanceId] = item.qty;
  const state: WorkflowState = {
    actors: { ...options.actors, [actor]: self },
    fear: options.fear ?? { value: 0, max: 12 },
    sources: structuredClone(readAutomationState(c)?.sources ?? {}),
    quantities,
  };
  const cards = () => [...c.loadout, ...c.vault];
  return {
    actor,
    character: { class: c.className, subclass: c.subclass, ancestries: c.ancestry.split(' / ').filter(Boolean),
      community: c.community },
    queries: {
      hasFeature: name => hasFeature(c, name),
      hasCard: id => cards().some(card => catalogId(card) === id),
      inLoadout: id => c.loadout.some(card => catalogId(card) === id),
      equipped: (kind, id) => kind === 'weapons' ? c.activeWeapons.some(weapon => id === undefined || catalogId(weapon) === id)
        : kind === 'armor' ? !!c.activeArmor && (id === undefined || catalogId(c.activeArmor) === id)
        : c.inventory.some(item => item.qty > 0 && (id === undefined || catalogId(item) === id)),
      loadoutCount: domain => c.loadout.filter(card => sameDomain(card.domain, domain)).length,
      cardCount: domain => cards().filter(card => sameDomain(card.domain, domain)).length,
    },
    state,
    sources: Object.fromEntries((options.sources ?? []).map(source => [source.key, source])),
    templates: options.templates,
    handlers: options.handlers,
    interactions: options.interactions,
    rollDie: options.rollDie,
    createId: options.createId,
  };
}

/** A v2 source's folded passive contribution to some stats; `problem` is set when it could not be evaluated. */
export interface PassiveStatValue { value: number; problem?: string }

/** Stats whose v2 passive values are being folded per sheet, to report a modifier that reads its own total. */
const folding = new WeakMap<CharacterSheet, Set<string>>();

/**
 * Folds the passive `modify` and source-lifetime `grant` operations for `stats` (v2 stat names) of the given
 * active v2 automation blocks of a sheet, keyed by automation object. The caller (the v1 engine's derived values)
 * decides which sources are active, so v1 and v2 sources share one activity, ordering and labelling model.
 * Values read derived stats lazily; a stat that depends on its own total fails that rule with a `cycle` problem.
 * A source that cannot run (no instance ID, invalid automation or saved state) contributes nothing and reports why.
 */
export function passiveStatValues(c: CharacterSheet, automations: readonly object[], stats: readonly string[]):
  Map<object, PassiveStatValue> {
  const key = [...new Set(stats)].sort().join(',');
  let active = folding.get(c);
  if (!active) { active = new Set(); folding.set(c, active); }
  if (active.has(key))
    throw new EvaluationError('cycle', `A v2 passive modifier of ${stats.join('/')} depends on its own total`);
  active.add(key);
  try {
    const out = new Map<object, PassiveStatValue>();
    const { sources, problems } = sheetSources(c);
    const byAutomation = new Map<object, RuntimeSource>(sources.map(source => [source.automation, source]));
    const instances = new Map<unknown, string>(sourceInstances(c).map(instance => [instance.automation, instance.key]));
    const runnable = automations.flatMap(automation => byAutomation.get(automation) ?? []);
    const ctx = runnable.length ? contextFor(c, lazyActor(c, 'self'), { sources, fear: { value: gmFearValue(), max: 12 } }) : undefined;
    for (const automation of automations) {
      if (out.has(automation)) continue;
      const source = byAutomation.get(automation);
      if (!source) {
        const instance = instances.get(automation);
        const problem = instance === undefined ? undefined : problems.find(item => item.source === instance)?.message;
        out.set(automation, { value: 0, problem: problem
          ?? 'This v2 source has no instance ID yet; sync the sheet automation state before its passive modifiers apply' });
        continue;
      }
      const result = collectPassiveStats(ctx!, [source], stats);
      const value = result.operations.reduce((sum, operation) =>
        sum + (operation.type === 'modify' ? Number(operation.value) : operation.type === 'grant' ? Number(operation.amount) : 0), 0);
      const diagnostic = result.diagnostics[0];
      out.set(automation, diagnostic
        ? { value, problem: `Passive modifier at ${diagnostic.path || '/'} could not be evaluated: ${diagnostic.message}`
          + (result.diagnostics.length > 1 ? ` (and ${result.diagnostics.length - 1} more)` : '') }
        : { value });
    }
    return out;
  } finally {
    active.delete(key);
  }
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
