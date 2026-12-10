// Shared parts of automation on the character sheet: the sheet's options, the runtime context its rules run in,
// the interactions they use, roll tags of requested rolls and options, and the chat reports of runs.
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Sheet UI surfaces".
import { loadedAncestryCatalog } from '../ancestry-catalog';
import type { RollMessage, RollSource } from '../../protocol';
import { sheetContext } from '../automation/dispatch';
import type { ActorSnapshot, RollData } from '../../automation/evaluate';
import { dialogInteractions, type DamagePending, type RollGate } from '../automation/interactions';
import { type ChatRollRequest, type DamageRequest, type Interactions, type BorrowChoice, type BorrowRequest, type PartyMember, type RollRequest as V2RollRequest, type RuntimeContext, type RuntimeSource } from '../../automation/runtime';
import { needsCommit, type SurfaceLabels, type SheetCommit, type CommitRequest, type ActionReport } from '../automation/surfaces';
import { type Automation, type Rule, type SpentUse } from '../../automation/schema';
import { formatActionReport, parseActionReport } from '../action-summary';
import { sharedText } from '../text-catalog';
import { sourceInstances } from '../automation-state';
import { deathActionBlocker } from '../death';
import { canCastDomain, catalogFormSteps, domainCastBlocker } from '../druid';
import { fetchCompendiumCategory } from '../compendium';
import type { CharacterSheet, TraitName } from '../data';
import { TRAIT_ORDER } from '../data';
import { activeWeapons, featureRollOrigin, traitTotal } from '../engine';
import { rollSourceFor } from '../roll-source';
import { rollFaces } from '../../dice3d/physical-roll';
import type { RerollSpec } from '../rollbuttons';
import type { CharacterIdentities } from '../game-choice';

export interface AutomationSheetOptions {
  /** Posts an action report to the shared chat. */
  onLog?: (text: string, rollSource?: RollSource) => void;
  /** Current GM Fear, read by `gm.fear`. */
  gmFear?: () => number;
  /** Applies staged results. Defaults to an in-app notice that applying is not available yet. */
  commit?: SheetCommit;
  /**
   * The commit callback posts each request's `reports` itself, atomically with the commit (the host batch does). The sheet then
   * logs a report only for a run it applied without calling the callback.
   */
  commitReports?: boolean;
  /** The party `selectTargets` offers beside the acting character. */
  party?: () => readonly PartyMember[];
  /** Snapshots of the party members a workflow can act on (host-linked copies), by actor ID. */
  actors?: () => Record<string, ActorSnapshot>;
  /** The portrait, player colour and ownership of an actor by ID, which the target pickers show. */
  identities?: CharacterIdentities;
  /** The character's own spent limited uses as its host-linked copy lists them (`restoreUse`). */
  selfUses?: () => readonly SpentUse[];
  /** Interaction providers for a run titled `title`. Defaults to themed in-app dialogs. */
  interactions?: (title: string, rollTitle?: string, rollSource?: RollSource) => Interactions;
  /**
   * Makes a rule's requested roll titled `title` through the roll dialog and resolves the roll as posted, or
   * undefined when the player cancels. Roll options selected in the dialog join the requesting run through `nested`.
   * Without it, requested rolls show a notice and cancel the run.
   */
  performRoll?: (request: V2RollRequest, title: string, rollSource?: RollSource, nested?: RollGate) => Promise<RollData | undefined>;
  /**
   * Posts a rule's plain chat roll for the roll owner and resolves whether it was sent; `sourceLabel` is the source's row
   * label. The run's cost commits only after a successful post, so a failed post spent nothing more; `prefixPaid` says the
   * run's costs up to an earlier requested roll were already paid, which the not-sent message then says. Without it, such
   * rolls show a notice and cancel the run.
   */
  performChatRoll?: (request: ChatRollRequest, rollSource?: RollSource, sourceLabel?: string, prefixPaid?: boolean) => Promise<boolean>;
  /**
   * Opens the damage dialog of a rule's damage request and resolves whether the roll was sent; `pending` gives the rule's current cost
   * and blocker, the run its options join and the hook the dialog calls once the roll was sent. Without it, such requests show a
   * notice and cancel the run.
   */
  performDamage?: (request: DamageRequest, rollSource: RollSource | undefined, sourceLabel: string | undefined, pending: DamagePending) => Promise<boolean>;
  /**
   * Lets the player choose the card a `borrowCard` step borrows (Copycat's card picker, from the host's list of the other
   * characters' eligible cards) and resolves it, or undefined when the player cancels. Without it, such steps show a notice.
   */
  performBorrow?: (request: BorrowRequest, title: string) => Promise<BorrowChoice | undefined>;
  /** Why the sheet cannot post a roll right now (it is logged as a refused roll). Checked when a run asks for a chat roll. */
  rollBlocker?: () => string | undefined;
  /**
   * Holds the automatic after-roll triggers of rolls this sheet posts until `until` settles: a roll is sent before the
   * costs that go with it commit, and its triggers must start from the committed sheet so neither batch stales the other.
   */
  holdRollTriggers?: (until: Promise<unknown>) => void;
  /** Settles once the holds `holdRollTriggers` registered so far settled; a clicked after-roll trigger waits for it. */
  rollTriggersReady?: () => Promise<void>;
  /** Read-only sheets render controls disabled and never run them. */
  readOnly?: () => boolean;
  /**
   * Posts a roll trigger's repeat of the roll in chat `m` (`dualityDice repeat`), before the run commits, and resolves
   * whether it was sent. Without it, rules that repeat a roll are blocked.
   */
  repeatRoll?: (m: RollMessage, repeat: RerollSpec) => Promise<boolean>;
  /**
   * The sheet's Online Play character ID. After-roll claims are keyed by it, and a roll in chat by another character is read
   * from its message and host-derived identity for ally and any rules. Without it every roll is read as the sheet's own.
   */
  actorId?: string;
  /**
   * Resolves with the message of the roll in chat `m` after the host's next update of it (the automatic rules that do
   * not change a roll wait for the rules that do), or undefined when it does not arrive. Armed before the commit that changes it.
   */
  rollUpdated?: (m: RollMessage) => Promise<RollMessage | undefined>;
  /**
   * Opens the core Help an Ally dialog with the help rule `rule` of the source `source` selected. Without it, a help rule's button tells the player that Help an Ally is unavailable here.
   */
  helpAlly?: (choice: { source: string; rule: string }) => void;
  /**
   * Opens the core death-move dialog with `move` chosen. Without it, a death-move
   * action's button tells the player that death moves are unavailable here.
   */
  deathMove?: (move: string) => void;
}

/** Legacy source keys whose roll options the roll owner tags `option:<key>[:roll:<id>]:<id>` on the roll. */
const OPTION_TAG_KEYS = /^(?:card|effect|item):/;

/** Whether a rule of the source reads the `option:` tag of its option `optionId` (`optionTag("<id>")`). */
function readsOptionTag(automation: Automation, optionId: string): boolean {
  return JSON.stringify(automation.rules).includes(`optionTag(${JSON.stringify(JSON.stringify(optionId)).slice(1, -1)})`);
}

/**
 * The `option:` roll tag the roll owner writes for the before-roll option `optionId` of the source with instance key
 * `sourceKey` (the selector of `optionTag`); undefined when the source has no such option or writes no tag for it.
 * Options of cards, items and effects are tagged; an option of another source (a feature) only when a rule of the source
 * reads its tag, so no other roll carries extra tags.
 */
export function rollOptionTag(c: CharacterSheet, source: Pick<RuntimeSource, 'key' | 'automation'>, optionId: string): string | undefined {
  const key = sourceInstances(c).find(instance => instance.key === source.key)?.legacyKey;
  const rule = source.automation.rules.find(item => item.trigger.type === 'roll' && item.trigger.phase === 'before'
    && item.presentation?.optionId === optionId);
  if (!key || !rule || !OPTION_TAG_KEYS.test(key) && !readsOptionTag(source.automation, optionId)) return undefined;
  return `option:${key}${rule.presentation?.optionOwnUses ? `:roll:${optionId}` : ''}:${optionId}`;
}

/** The option tag an option's roll contribution carries: only an option whose tag a rule of its source reads. */
export function contributionOptionTag(c: CharacterSheet, source: Pick<RuntimeSource, 'key' | 'automation'>, optionId: string | undefined): string | undefined {
  return optionId && readsOptionTag(source.automation, optionId) ? rollOptionTag(c, source, optionId) : undefined;
}

export function runtimeContext(c: CharacterSheet, opts: AutomationSheetOptions, sources: readonly RuntimeSource[], interactions?: Interactions,
  actors?: Record<string, ActorSnapshot>): RuntimeContext {
  // The linked party members, beside any actor the caller stages (a claim's inviting character, as its report posted it).
  const linked = opts.actors?.();
  const all = linked || actors ? { ...linked, ...actors } : undefined;
  const ancestries = loadedAncestryCatalog();
  const selfUses = opts.selfUses?.();
  return { ...sheetContext(c, { sources, fear: { value: opts.gmFear?.() ?? 0, max: 12 }, interactions, party: opts.party?.(), ...all && { actors: all },
    ...selfUses?.length && { selfUses },
    ...ancestries && { ancestries } }),
    ...opts.actorId && { ownActor: opts.actorId },
    // The sheet's runs throw their dice physically (one throw per step); probes and re-runs replace or replay this roller.
    rollDice: sides => rollFaces(sides),
    optionTag: (source, optionId) => rollOptionTag(c, source, optionId),
    // An item's fixed form reads the served class catalog.
    catalogForms: async group => catalogFormSteps(await fetchCompendiumCategory('classes'), group),
    rollAvailability: request => {
      const instance = sourceInstances(c).find(source => source.key === request.origin?.source);
      if (request.trait === 'spellcast' && instance?.legacyKey.startsWith('card:') && !canCastDomain(c))
        return domainCastBlocker(c)!;
      try { requestedRollTrait(c, request.trait); return undefined; }
      catch (error) { return (error as Error).message; }
    },
    // A death-move action is offered while the character can take a death move.
    deathMoveAvailability: () => deathActionBlocker(c) };
}

export const interactionsFor = (opts: AutomationSheetOptions, title: string, rollTitle?: string, rollSource?: RollSource, sourceLabel?: string, pending?: DamagePending) =>
  opts.interactions?.(title, rollTitle, rollSource) ?? dialogInteractions({ title, rollTitle, rollSource, sourceLabel, pending,
    performRoll: opts.performRoll, performChatRoll: opts.performChatRoll, performDamage: opts.performDamage, performBorrow: opts.performBorrow,
    ...opts.identities && { identities: opts.identities } });

/** Resolves the action-roll trait aliases using the active sheet and Beastform weapon. */
export function requestedRollTrait(c: CharacterSheet, requested?: string): TraitName | undefined {
  if (requested === undefined) return undefined;
  const explicit = TRAIT_ORDER.find(name => name === requested);
  if (explicit) return explicit;
  if (requested === 'spellcast') {
    const trait = c.traits.find(item => item.spellcast)?.name;
    if (!trait) throw new Error(sharedText('v2sheet.error.noSpellcastTrait'));
    return trait;
  }

  if (requested === 'highest')
    return TRAIT_ORDER.reduce((best, name) => traitTotal(c, name) > traitTotal(c, best) ? name : best);
  if (requested === 'beastform') {
    const trait = activeWeapons(c)[0]?.trait;
    if (!trait) throw new Error(sharedText('v2sheet.error.noBeastformWeapon'));
    return trait;
  }
  throw new Error(`${requested} is not a trait`);
}

/** Source/action tags must survive both sending and reconstruction of a requested roll. */
export function requestedRollTags(c: CharacterSheet, request: V2RollRequest): string[] {
  const trait = requestedRollTrait(c, request.trait);
  const key = sourceInstances(c).find(source => source.key === request.origin?.source)?.legacyKey;
  const action = request.origin?.action ?? request.origin?.rule;
  return [request.reaction ? 'reaction' : 'action',
    ...(key?.startsWith('card:') && action ? [`featureAction:${key}:${action}`] : []),
    ...(trait ? [`trait:${trait}`] : []), ...(request.attack ? ['attack'] : []),
    ...(request.trait === 'spellcast' ? ['spellcast'] : []),
    ...(key && (key.startsWith('card:') || key.startsWith('feat:')) ? [key] : []),
    // The roll's records (`requestRoll.record`), which after-roll rules read with `rollRecord`.
    ...Object.entries(request.record ?? {}).map(([name, value]) => `v2record:${name}:${value}`)];
}

/** Text variables of a source: the character name and, for class and heritage features, their origin. */
export function sourceLabels(c: CharacterSheet, source: Pick<RuntimeSource, 'key'>): SurfaceLabels {
  const row = [...c.features, ...c.heritage].find(feature => feature.instanceId === source.key);
  return { actor: c.name, ...row && { origin: featureRollOrigin(c, row) } };
}

/** The chat roll source of a source: its card, feature or effect as the sheet's roll sources describe it. */
export function automationRollSource(c: CharacterSheet, source: Pick<RuntimeSource, 'key'>): RollSource | undefined {
  const instances = sourceInstances(c);
  const instance = instances.find(item => item.key === source.key);
  // An effect without text of its own is described by the source that applied it (its sheet instance key, `sourceKey`).
  const effect = instance?.kind === 'effect' ? c.effects.find(item => `effect:${item.id}` === instance.key) : undefined;
  const origin = effect && !effect.text?.trim() ? instances.find(item => item.key === effect.sourceKey && item.kind !== 'effect') : undefined;
  if (origin) {
    const described = rollSourceFor(c, origin.legacyKey);
    if (described?.text.trim()) return described;
  }
  const resolved = instance ? rollSourceFor(c, instance.legacyKey) : undefined;
  // A nested source (an effect's feature, a trained option) that the sheet's key lookup cannot reach describes itself.
  return resolved ?? (instance?.text?.trim() ? { name: instance.name, text: instance.text, source: instance.kind === 'training' ? 'Companion training' : 'Effect feature' } : undefined);
}

/** A run's chat report for this character, with the "ACTION USED" length limit applied as the chat shows it. */
export function chatReport(c: CharacterSheet, report: { title: string; lines: string[] }, rollSource?: RollSource,
  run?: { source: Pick<RuntimeSource, 'key'>; rule?: Pick<Rule, 'followUp' | 'invite' | 'id' | 'label'>; maxClaims?: number }): ActionReport {
  const parsed = parseActionReport(formatActionReport({ ...report, character: c.name }));
  const lines = parsed?.lines ?? report.lines;
  // An action that offers benefits without other lines is reported as "Used <label>.".
  const used = run?.rule?.invite && !lines.length && run.rule.label ? [sharedText('report.usedLabel', { label: run.rule.label })] : lines;
  return { title: parsed?.title ?? report.title, lines: used, ...rollSource && { rollSource },
    // The rule's chat follow-up, named with the run's source: the host resolves it against that run.
    ...run?.rule?.followUp && { followUp: { rule: run.rule.followUp, source: run.source.key } },
    // The claims the rule invites: the host attaches them to the report as `actionBenefits`.
    ...run?.rule?.invite && run.rule.id && { invite: { rule: run.rule.id, source: run.source.key,
      // The run's claim limit (an expression-valued invite.maxClaims).
      ...run.maxClaims !== undefined && { maxClaims: run.maxClaims } } } };
}

/** Logs a run's report, unless the commit callback already posted it with the commit (`commitReports`). */
/**
 * Whether a sheet action's run posts no report: its rule has none (`presentation.noReport`), its rule reports only its
 * own lines (`presentation.explicitReport`) and this run had none, or the run posted a chat roll and has no line of its
 * own (`report.silent`), so its chat roll is its record.
 */
export function silentRun(rule: Rule, report: { lines: string[]; silent?: true }): boolean {
  return rule.presentation?.noReport === true || report.silent === true
    || rule.presentation?.explicitReport === true && report.lines.length === 0;
}

export function logReport(c: CharacterSheet, opts: AutomationSheetOptions, report: { title: string; lines: string[] }, rollSource: RollSource | undefined,
  request: CommitRequest): void {
  if (opts.commitReports && needsCommit(request)) return;
  opts.onLog?.(formatActionReport({ ...report, character: c.name }), rollSource);
}

/** What a requested roll's paid prefix left behind, for messages about a later failure of the same run. */
export const PREFIX_PAID_PARTIAL = () => sharedText('v2sheet.prefixPaidPartial');
export const PREFIX_PAID = () => sharedText('v2sheet.prefixPaid');
