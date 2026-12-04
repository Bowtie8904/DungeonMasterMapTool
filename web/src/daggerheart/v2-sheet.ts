// Automation v2 on the live character sheet (backlog task D1). Renders v2 sources beside v1 sources through
// dispatch, builds `event.roll` from the roll dialog, adds v2 roll options to it, rebuilds a posted roll's
// `event.roll` for after-roll triggers on its chat card, and performs rules' requested rolls through the sheet's
// roll dialog. Staged results go to an injected commit callback; the default one shows an in-app notice and
// applies nothing. Changes to a roll already in chat go to the commit with that roll, for the host to apply (G2a).
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Sheet UI surfaces".

import { walkSteps } from '../automation-v2/step-tree';
import { actionPreview, keptRolls } from '../chat';
import { loadAncestryCatalog, loadedAncestryCatalog, readsAncestryCatalog } from './ancestry-catalog';
import { confirmDialog, noticeDialog } from '../dialogs';
import { el } from '../core/dom';
import type { ActionBenefitSourceActor, ChatMessage, RollContribution, RollDetail, RollMessage, RollSource } from '../protocol';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import type { ActorSnapshot, JsonValue, RollContextData, RollData, RollDie } from '../automation-v2/evaluate';
import { dialogInteractions, unavailableCommit, type DamagePending, type RollGate } from '../automation-v2/interactions';
import { watchRuns } from '../automation-v2/lifecycle';
import { rollEventContext, rollEventData, rollKind } from '../automation-v2/roll-event';
import { CANCELLED, collectPassive, cryptoDie, poolDeclarations, resolvePool, runRule, type ChatRollRequest, type DamageRequest, type Interactions, type NestedRuns, type Operation,
  type BorrowChoice, type BorrowRequest, type PartyMember, type RollMeta, type RollRequest as V2RollRequest, type RuntimeContext, type RuntimeSource, type WorkflowState } from '../automation-v2/runtime';
import { commitRun, costText, DICE_RESOURCE_NOTE, emptyBeforeRollFold, FOLDED_OPERATIONS, foldBeforeRoll, isPostedRollChange, needsCommit, passiveDamagePools, passiveDamageTypeChoice, postedRollChange, resourceAdjustment, rollModifierParts, rollModifierValues,
  outgoingDamageSettings, probe, resourceViews, ruleAppliedLabel, ruleChatButtonText, rollOptionViews, rollPreview, rollTriggerViews, rollVotes, ruleBlocker, ruleCost, ruleRollTitle, runAndCommit, STATE_FIELD_RULE, stateFieldEdit, type StateFieldView, sourceView,
  rollRewardBonus, type RollRewardBonus, type BeforeRollFold, type CostPart, type OutgoingDamageSetting, type RollRuleView,
  type PostedRollRef, type RollVotes, type SurfaceLabels, type V2Commit, type V2CommitRequest, type V2CommitRun, type V2Report } from '../automation-v2/surfaces';
import { CATEGORIES, type Automation, type Category, type Rule, type SpentUse, type Step } from '../automation-v2/schema';
import { isInsteadRewardRule, NESTED_OPTION_TABLE, validateCatalog } from '../automation-v2/validate';
import { inlineMessage, rollOptionRow, rollTriggerButton, sourceRow } from '../automation-v2/widgets';
import { formatActionReport, parseActionReport } from './action-summary';
import { fillRuleTexts, ruleText } from '../automation-v2/required-texts';
import { sharedJoin, sharedText } from './text-catalog';
import { sourceInstances } from './automation-state';
import { companionAvailable, companionWeapon } from './companion';
import { deathActionBlocker } from './death';
import { canCastDomain, catalogFormSteps, domainCastBlocker } from './druid';
import { fetchCompendiumCategory } from './compendium';
import type { CharacterSheet, TraitName } from './data';
import { TRAIT_ORDER } from './data';
import { activeWeapons, featureRollOrigin, rollOptionSourceIndex, traitTotal, weaponWithProfile, type ExperienceCost, type ExtraDamagePool } from './engine';
import { rollSourceFor } from './roll-source';
import type { RerollSpec } from './rollbuttons';
import { selectedWeapon, sheetRollEvent, type SheetRollInput } from './sheet-roll-event';
import type { RollRequest } from './view';
import type { V2HelpChoice } from './help-ally';

export interface V2SheetOptions {
  /** Posts an action report to the shared chat. */
  onLog?: (text: string, rollSource?: RollSource) => void;
  /** Current GM Fear, read by `gm.fear`. */
  gmFear?: () => number;
  /** Applies staged results. Defaults to an in-app notice that applying is not available yet. */
  commit?: V2Commit;
  /**
   * The commit callback posts each request's `reports` itself, atomically with the commit (the host batch does). The sheet then
   * logs a report only for a run it applied without calling the callback.
   */
  commitReports?: boolean;
  /** The party `selectTargets` offers beside the acting character. */
  party?: () => readonly PartyMember[];
  /** Task K7: snapshots of the party members a workflow can act on (host-linked copies), by actor ID. */
  actors?: () => Record<string, ActorSnapshot>;
  /** Task Z5: the character's own spent limited uses as its host-linked copy lists them (`restoreUse`). */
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
   * Lets the player choose the card a `borrowCard` step borrows (task J3: Copycat's card picker, from the host's list of the other
   * characters' eligible cards) and resolves it, or undefined when the player cancels. Without it, such steps show a notice.
   */
  performBorrow?: (request: BorrowRequest, title: string) => Promise<BorrowChoice | undefined>;
  /** Why the sheet cannot post a roll right now (it is logged like v1's refusal). Checked when a run asks for a chat roll. */
  rollBlocker?: () => string | undefined;
  /**
   * Holds the automatic after-roll triggers of rolls this sheet posts until `until` settles: a roll is sent before the
   * costs that go with it commit, and its triggers must start from the committed sheet so neither batch stales the other.
   */
  holdRollTriggers?: (until: Promise<unknown>) => void;
  /** Settles once the holds `holdRollTriggers` registered so far settled; a clicked after-roll trigger waits for it. */
  rollTriggersReady?: () => Promise<void>;
  /** Read-only sheets render v2 controls disabled and never run them. */
  readOnly?: () => boolean;
  /**
   * Posts a roll trigger's repeat of the roll in chat `m` (`dualityDice repeat`, v1 `reroll`), before the run commits, and resolves
   * whether it was sent. Without it, rules that repeat a roll are blocked.
   */
  repeatRoll?: (m: RollMessage, repeat: RerollSpec) => Promise<boolean>;
  /**
   * The sheet's Online Play character ID. After-roll claims (G2b) are keyed by it, and a roll in chat by another character is read
   * from its message and host-derived identity for ally and any rules. Without it every roll is read as the sheet's own.
   */
  actorId?: string;
  /**
   * Resolves with the message of the roll in chat `m` after the host's next update of it (task G2e: the automatic rules that do
   * not change a roll wait for the rules that do), or undefined when it does not arrive. Armed before the commit that changes it.
   */
  rollUpdated?: (m: RollMessage) => Promise<RollMessage | undefined>;
  /**
   * Task K1: opens the core Help an Ally dialog with the help rule `rule` of the source `source` selected, as v1's help action
   * button does. Without it, a help rule's button tells the player that Help an Ally is unavailable here.
   */
  helpAlly?: (choice: { source: string; rule: string }) => void;
  /**
   * Task RD4: opens the core death-move dialog with `move` chosen, as v1's death-move action button does. Without it, a death-move
   * action's button tells the player that death moves are unavailable here.
   */
  deathMove?: (move: string) => void;
}

const sheetRuntimeContext = (c: CharacterSheet, opts: V2SheetOptions, sources: readonly RuntimeSource[], interactions?: Interactions) =>
  context(c, opts, sources, interactions);

/** Legacy source keys whose roll options the roll owner tags `option:<key>[:roll:<id>]:<id>` on the roll, as v1 does. */
const OPTION_TAG_KEYS = /^(?:card|effect|item):/;

/** Whether a rule of the source reads the `option:` tag of its option `optionId` (`optionTag("<id>")`, task G2e). */
function readsOptionTag(automation: Automation, optionId: string): boolean {
  return JSON.stringify(automation.rules).includes(`optionTag(${JSON.stringify(JSON.stringify(optionId)).slice(1, -1)})`);
}

/**
 * The `option:` roll tag the roll owner writes for the v2 before-roll option `optionId` of the source with instance key
 * `sourceKey` (the selector of `optionTag`, task G2e); undefined when the source has no such option or writes no tag for it.
 * As v1, options of cards, items and effects are tagged; an option of another source (a feature) only when a rule of the source
 * reads its tag, so every other roll keeps v1's tags.
 */
export function v2OptionTag(c: CharacterSheet, source: Pick<RuntimeSource, 'key' | 'automation'>, optionId: string): string | undefined {
  const key = sourceInstances(c).find(instance => instance.key === source.key)?.legacyKey;
  const rule = source.automation.rules.find(item => item.trigger.type === 'roll' && item.trigger.phase === 'before'
    && item.presentation?.optionId === optionId);
  if (!key || !rule || !OPTION_TAG_KEYS.test(key) && !readsOptionTag(source.automation, optionId)) return undefined;
  return `option:${key}${rule.presentation?.optionOwnUses ? `:roll:${optionId}` : ''}:${optionId}`;
}

/** The option tag a v2 option's roll contribution carries: only an option whose tag a rule of its source reads (task G2e). */
function contributionOptionTag(c: CharacterSheet, source: Pick<RuntimeSource, 'key' | 'automation'>, optionId: string | undefined): string | undefined {
  return optionId && readsOptionTag(source.automation, optionId) ? v2OptionTag(c, source, optionId) : undefined;
}

function context(c: CharacterSheet, opts: V2SheetOptions, sources: readonly RuntimeSource[], interactions?: Interactions,
  actors?: Record<string, ActorSnapshot>): RuntimeContext {
  // Task K7: the linked party members, beside any actor the caller stages (a claim's inviting character, as its report posted it).
  const linked = opts.actors?.();
  const all = linked || actors ? { ...linked, ...actors } : undefined;
  const ancestries = loadedAncestryCatalog();
  const selfUses = opts.selfUses?.();
  return { ...sheetContext(c, { sources, fear: { value: opts.gmFear?.() ?? 0, max: 12 }, interactions, party: opts.party?.(), ...all && { actors: all },
    ...selfUses?.length && { selfUses },
    ...ancestries && { ancestries } }),
    ...opts.actorId && { ownActor: opts.actorId },
    optionTag: (source, optionId) => v2OptionTag(c, source, optionId),
    // Task J1: an item's fixed form reads the served class catalog (v1 assumeBeastform's catalogBeastforms).
    catalogForms: async group => catalogFormSteps(await fetchCompendiumCategory('classes'), group),
    rollAvailability: request => {
      const instance = sourceInstances(c).find(source => source.key === request.origin?.source);
      if (request.trait === 'spellcast' && instance?.legacyKey.startsWith('card:') && !canCastDomain(c))
        return domainCastBlocker(c)!;
      try { requestedRollTrait(c, request.trait); return undefined; }
      catch (error) { return (error as Error).message; }
    },
    // Task RD4: a death-move action is offered as v1's death-move button is.
    deathMoveAvailability: () => deathActionBlocker(c) };
}

const interactionsFor = (opts: V2SheetOptions, title: string, rollTitle?: string, rollSource?: RollSource, sourceLabel?: string, pending?: DamagePending) =>
  opts.interactions?.(title, rollTitle, rollSource) ?? dialogInteractions({ title, rollTitle, rollSource, sourceLabel, pending,
    performRoll: opts.performRoll, performChatRoll: opts.performChatRoll, performDamage: opts.performDamage, performBorrow: opts.performBorrow });

/** Resolves the v1 action-roll trait aliases using the active sheet and Beastform weapon. */
export { selectedWeapon, sheetRollEvent, type SheetRollInput };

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
    // Task Z4: the roll's records (`requestRoll.record`), which after-roll rules read with `rollRecord`.
    ...Object.entries(request.record ?? {}).map(([name, value]) => `v2record:${name}:${value}`)];
}

/** Text variables of a source: the character name and, for class and heritage features, their origin. */
export function sourceLabels(c: CharacterSheet, source: Pick<RuntimeSource, 'key'>): SurfaceLabels {
  const row = [...c.features, ...c.heritage].find(feature => feature.instanceId === source.key);
  return { actor: c.name, ...row && { origin: featureRollOrigin(c, row) } };
}

/** The chat roll source of a v2 source, resolved like its v1 counterpart. */
export function v2RollSource(c: CharacterSheet, source: Pick<RuntimeSource, 'key'>): RollSource | undefined {
  const instance = sourceInstances(c).find(item => item.key === source.key);
  const resolved = instance ? rollSourceFor(c, instance.legacyKey) : undefined;
  // A nested source (an effect's feature, a trained option) that v1's key lookup cannot reach describes itself.
  return resolved ?? (instance?.text?.trim() ? { name: instance.name, text: instance.text, source: instance.kind === 'training' ? 'Companion training' : 'Effect feature' } : undefined);
}

/** A run's chat report for this character, with the "ACTION USED" length limit applied as the chat shows it. */
export function chatReport(c: CharacterSheet, report: { title: string; lines: string[] }, rollSource?: RollSource,
  run?: { source: Pick<RuntimeSource, 'key'>; rule?: Pick<Rule, 'followUp' | 'invite' | 'id' | 'label'>; maxClaims?: number }): V2Report {
  const parsed = parseActionReport(formatActionReport({ ...report, character: c.name }));
  const lines = parsed?.lines ?? report.lines;
  // v1's host reports an action that offers benefits without other lines as "Used <label>." (task G3b2).
  const used = run?.rule?.invite && !lines.length && run.rule.label ? [sharedText('report.usedLabel', { label: run.rule.label })] : lines;
  return { title: parsed?.title ?? report.title, lines: used, ...rollSource && { rollSource },
    // The rule's chat follow-up (task G2e), named with the run's source: the host resolves it against that run.
    ...run?.rule?.followUp && { followUp: { rule: run.rule.followUp, source: run.source.key } },
    // The claims the rule invites (task G3b2): the host attaches them to the report as `actionBenefits`.
    ...run?.rule?.invite && run.rule.id && { invite: { rule: run.rule.id, source: run.source.key,
      // Task K9: the run's claim limit (an expression-valued invite.maxClaims).
      ...run.maxClaims !== undefined && { maxClaims: run.maxClaims } } } };
}

/** Logs a run's report, unless the commit callback already posted it with the commit (`commitReports`). */
/**
 * Whether a sheet action's run posts no report: its rule has none (`presentation.noReport`), or (task I5) its rule reports only its
 * own lines (`presentation.explicitReport`) and this run had none, so its chat roll is its record.
 */
export function silentRun(rule: Rule, report: { lines: string[] }): boolean {
  return rule.presentation?.noReport === true || rule.presentation?.explicitReport === true && report.lines.length === 0;
}

function logReport(c: CharacterSheet, opts: V2SheetOptions, report: { title: string; lines: string[] }, rollSource: RollSource | undefined,
  request: V2CommitRequest): void {
  if (opts.commitReports && needsCommit(request)) return;
  opts.onLog?.(formatActionReport({ ...report, character: c.name }), rollSource);
}

/** What a requested roll's paid prefix left behind, for messages about a later failure of the same run. */
const PREFIX_PAID_PARTIAL = () => sharedText('v2sheet.prefixPaidPartial');
const PREFIX_PAID = () => sharedText('v2sheet.prefixPaid');

/**
 * Sets a resource of a v2 source by hand, like the v1 sheet's resource input: one commit of the clamped value, with no chat
 * report. Resolves true once applied; explains any other outcome to the player.
 */
export async function v2AdjustResource(c: CharacterSheet, opts: V2SheetOptions, sourceKey: string, id: string, value: number): Promise<boolean> {
  if (opts.readOnly?.()) return false;
  const sources = sheetSources(c).sources;
  const source = sources.find(item => item.key === sourceKey);
  if (!source) { await noticeDialog(sharedText('v2sheet.sourceChanged'), sharedText('v2sheet.resourceTitle')); return false; }
  const run = await resourceAdjustment(context(c, opts, sources), source, id, value, sourceLabels(c, source));
  if (run === undefined) return true;
  if (typeof run === 'string') { await noticeDialog(run, source.name); return false; }
  const request: V2CommitRequest = { actor: context(c, opts, sources).actor, sources, label: run.label, runs: [run], reports: [] };
  return !needsCommit(request) || await (opts.commit ?? unavailableCommit)(request);
}

/**
 * Sets a declared state of the v2 source whose automation is `automation`, like a sheet field (task F4: the trait choice of a
 * source-granted weapon): one silent `setState` run through the commit path, as a state field edit commits. Resolves undefined once
 * applied, else the message to show.
 */
export async function v2SetState(c: CharacterSheet, opts: V2SheetOptions, automation: object, state: string, value: string): Promise<string | undefined> {
  if (opts.readOnly?.()) return undefined;
  const all = sheetSources(c).sources;
  const current = all.find(item => item.automation === automation);
  if (!current) return sharedText('v2sheet.sourceChanged');
  const rule: Rule = { id: STATE_FIELD_RULE, label: current.name, trigger: { type: 'action', visibility: 'chat' }, presentation: { noReport: true },
    steps: [{ type: 'setState', state, value }] };
  fillRuleTexts(rule, { source: current.name });
  const source = { ...current, automation: { ...current.automation, rules: [...current.automation.rules.filter(item => item.id !== STATE_FIELD_RULE), rule] } };
  const sources = all.map(item => item.key === current.key ? source : item);
  const outcome = await runAndCommit(context(c, opts, sources), sources, source, rule, sourceLabels(c, current),
    opts.commit ?? unavailableCommit, { reports: () => [] });
  // A commit that applied nothing (notApplied) was already explained by the commit callback.
  return outcome.status === 'failed' || outcome.status === 'blocked' || outcome.status === 'skipped' ? outcome.message : undefined;
}

/**
 * Task G3h: runs the browser-run watch rules (`watchRuns`) whose edge the sheet's change from `before` (the sheet as it was last
 * saved) to its current state crossed, one at a time on the current sheet without interactions, each committed through the G1
 * batch (`opts.commit`) as its own request with its report. A read-only sheet or one without a commit path runs nothing. Problems
 * and runs that fail are logged to the console, as the lifecycle's settling reports its problems.
 */
export async function v2WatchRules(c: CharacterSheet, opts: V2SheetOptions, before: CharacterSheet): Promise<void> {
  if (opts.readOnly?.() || !opts.commit) return;
  const { runs, problems } = watchRuns(before, c);
  for (const problem of problems) console.warn(`${problem.name}: ${problem.message}`);
  for (const { source, rule } of runs) {
    const sources = sheetSources(c).sources;
    const current = sources.find(item => item.key === source.key) ?? source;
    const all = sources.some(item => item.key === current.key) ? sources : [...sources, current];
    const labels = sourceLabels(c, current);
    const outcome = await runAndCommit(context(c, opts, all, {}), all, current, rule, labels, opts.commit,
      { reports: run => [chatReport(c, run.report, v2RollSource(c, current), { source: current, rule, maxClaims: run.result.inviteMaxClaims })] });
    if (outcome.status === 'failed' || outcome.status === 'blocked') console.warn(`${current.name}: ${outcome.message}`);
  }
}

export interface V2Row {
  element: HTMLElement;
  /** Settles once the row reflects the current sheet. */
  ready: Promise<void>;
}

/**
 * The sheet row of a v2 source, next to its v1 neighbours. The row fills asynchronously and stays hidden when
 * there is nothing to show. Invalid sources show their problem instead of disappearing.
 */
export function v2SourceRow(c: CharacterSheet, opts: V2SheetOptions, input: { automation: unknown; label: string;
  rollSource?: RollSource; register?: (refresh: () => void) => void;
  /** `resources` shows only the resources; `actions` leaves them out of a `resourceLayout: 'card'` source. Default: everything. */
  part?: 'resources' | 'actions';
  /** Called after a resource was set by hand, so the rest of the sheet shows the new value. */
  onAdjusted?: () => void }): V2Row | null {
  const { sources, problems } = sheetSources(c);
  const initial = sources.find(source => source.automation === input.automation);
  if (!initial) {
    const key = sourceInstances(c).find(instance => instance.automation === input.automation)?.key;
    const problem = problems.find(item => item.source === key) ?? problems.find(item => item.name === input.label);
    return problem ? { element: el('div', { class: 'error' }, `${input.label}: ${problem.message}`), ready: Promise.resolve() } : null;
  }
  const row = el('div', { class: 'row actions' });
  row.hidden = true;
  const message = inlineMessage('');
  message.hidden = true;
  const show = (text: string) => {
    message.textContent = text;
    message.hidden = !text;
    if (text) { row.append(message); row.hidden = false; }
  };
  let generation = 0;
  const fill = async (): Promise<void> => {
    const mine = ++generation;
    const all = sheetSources(c).sources;
    const source = all.find(item => item.key === initial.key);
    if (!source) { if (mine === generation) { row.replaceChildren(); row.hidden = true; } return; }
    const view = await sourceView(context(c, opts, all), source, sourceLabels(c, source));
    if (mine !== generation) return;
    const filled = sourceRow(view, input.label, action => run(action.rule), row,
      input.part ?? (view.resourceLayout === 'card' ? 'actions' : 'all'), editState, opts.commit && (async (resource, value) => {
        if (await v2AdjustResource(c, opts, source.key, resource.id, value)) input.onAdjusted?.();
        await refresh();
      }));
    if (!filled) row.replaceChildren();
    if (opts.readOnly?.()) row.querySelectorAll<HTMLButtonElement | HTMLInputElement | HTMLSelectElement>('button, input, select').forEach(control => { control.disabled = true; });
    if (!message.hidden) row.append(message);
    row.hidden = !filled && message.hidden;
  };
  const refresh = () => fill().catch((error: Error) => show(sharedText('v2sheet.unavailable.actions', { problem: error.message })));
  // A state field edit (task N2) commits a one-step setState rule through the same commit path as an action.
  const editState = async (field: StateFieldView, value: number | string | undefined): Promise<string | undefined> => {
    if (opts.readOnly?.()) return undefined;
    const all = sheetSources(c).sources;
    const current = all.find(item => item.key === initial.key);
    if (!current) return `${field.label} changed. Try again.`;
    const edit = stateFieldEdit(current, field, value);
    const sources = all.map(item => item.key === current.key ? edit.source : item);
    // A state-field edit is silent like v1's (presentation.noReport): the host batch posts no "Workflow completed" message.
    const outcome = await runAndCommit(context(c, opts, sources), sources, edit.source, edit.rule, sourceLabels(c, current),
      opts.commit ?? unavailableCommit, { reports: run => edit.rule.presentation?.noReport ? []
        : [chatReport(c, run.report, v2RollSource(c, current))] });
    await refresh();
    return outcome.status === 'failed' || outcome.status === 'blocked' ? outcome.message : undefined;
  };
  const run = async (rule: Rule): Promise<void> => {
    if (opts.readOnly?.()) return;
    show('');
    // Task K1: a help rule runs from the core Help an Ally dialog, which picks the ally (v1's help action button opens it too).
    if (helpStep(rule)) {
      if (opts.helpAlly) opts.helpAlly({ source: initial.key, rule: rule.id });
      else show(sharedText('v2sheet.helpNotHere'));
      return;
    }
    // Task RD4: a death-move action opens the core death-move dialog with its move chosen, as v1's death-move button does.
    const death = deathMoveStep(rule);
    if (death) {
      if (opts.deathMove) opts.deathMove(death.move!);
      else show(sharedText('v2sheet.deathMovesNotHere'));
      return;
    }
    const message = await v2RunAction(c, opts, { sourceKey: initial.key, ruleId: rule.id, changed: ruleText(rule, 'label'),
      rowLabel: input.label, ...input.rollSource && { rollSource: input.rollSource } });
    if (message) show(message);
    await refresh();
  };
  input.register?.(() => { void refresh(); });
  return { element: row, ready: refresh() };
}

/**
 * The v2 damage rule a requested attack carried as its weapon (task G2c, `requestRoll.weapon`). With `weapon` (the roll's
 * `v2weapon:` tag) it is exactly that source instance's rule, if it still has it; without (a roll made before the tag existed) it
 * is the first v2 source named like the weapon whose requested roll names a damage rule.
 */
export function v2DamageRule(c: CharacterSheet, name: string, weapon?: { source: string; rule: string; effect?: string }): { sourceKey: string; ruleId: string } | undefined {
  const sources = sheetSources(c).sources;
  const names = (rule: Rule) => rule.steps.some(step => step.type === 'requestRoll' && step.weapon !== undefined);
  if (weapon?.effect !== undefined) {
    // Task G2e: the rule of the effect the attack's action applied, run on the applied effect (the newest one that source applied,
    // as v1 finds the pending effect by its source's name).
    const applied = sourceInstances(c).filter(instance => instance.kind === 'effect' && instance.effect
      && (instance.effect as { key?: unknown }).key === weapon.effect && (instance.effect as { sourceKey?: unknown }).sourceKey === weapon.source);
    for (const instance of applied.reverse()) {
      const source = sources.find(item => item.key === instance.key);
      if (source?.automation.rules.some(rule => rule.id === weapon.rule)) return { sourceKey: source.key, ruleId: weapon.rule };
    }
    return undefined;
  }
  if (weapon) {
    const source = sources.find(item => item.key === weapon.source);
    const damage = source?.automation.rules.find(rule => rule.id === weapon.rule);
    return source && damage && source.automation.rules.some(rule => rule.steps.some(step => step.type === 'requestRoll' && step.weapon === weapon.rule))
      ? { sourceKey: source.key, ruleId: weapon.rule } : undefined;
  }
  const instances = sourceInstances(c);
  for (const source of sources) {
    if (instances.find(instance => instance.key === source.key)?.name !== name) continue;
    const ruleId = source.automation.rules.filter(names).flatMap(rule => rule.steps)
      .find((step): step is Extract<Step, { type: 'requestRoll' }> => step.type === 'requestRoll' && step.weapon !== undefined)?.weapon;
    if (ruleId !== undefined) return { sourceKey: source.key, ruleId };
  }
  return undefined;
}

/** A v2 chat follow-up button of a report (task G2e): its text, why it is disabled, and the run its click starts. */
export interface V2FollowUp { text: string; blocker?: string; rollSource?: RollSource; run(): Promise<string> }

/**
 * The chat follow-up `ruleId` of the source with instance key `sourceKey` (task G2e, v1 `followUpAction`/`chatDamage`): a chat
 * action rule, offered with its blocker as v1's follow-up button is (actionBlocker). Undefined when the source or rule is gone.
 */
export async function v2FollowUp(c: CharacterSheet, opts: V2SheetOptions, sourceKey: string, ruleId: string): Promise<V2FollowUp | undefined> {
  const sources = sheetSources(c).sources;
  const source = sources.find(item => item.key === sourceKey);
  const rule = source?.automation.rules.find(item => item.id === ruleId);
  if (!source || !rule || rule.trigger.type !== 'action' || (rule.trigger.visibility ?? 'sheet') === 'sheet') return undefined;
  const labels = sourceLabels(c, source);
  const blocker = opts.readOnly?.() ? sharedText('blocked.readOnly') : await ruleBlocker(context(c, opts, sources), source, rule);
  const rollSource = v2RollSource(c, source);
  return { text: ruleChatButtonText(source, rule, labels), ...blocker && { blocker }, ...rollSource && { rollSource },
    run: () => v2RunAction(c, opts, { sourceKey, ruleId, changed: ruleText(rule, 'label'), rowLabel: source.name }) };
}

/**
 * Task Z4: the actions of this character's active v2 sources offered on another character's incoming-damage report (trigger
 * `offer: "allyDamage"`, v1 roll triggers on `incomingDamage`), each titled by its chat button text, disabled by its blocker, and
 * run as from its row (v1 `bus.featureAction`).
 */
export async function v2AllyDamageReactions(c: CharacterSheet, opts: V2SheetOptions): Promise<Array<V2FollowUp & { key: string }>> {
  const sources = sheetSources(c).sources;
  const out: Array<V2FollowUp & { key: string }> = [];
  for (const source of sources) {
    if (source.inactive) continue;
    for (const rule of source.automation.rules) {
      if (rule.trigger.type !== 'action' || rule.trigger.offer !== 'allyDamage') continue;
      const labels = sourceLabels(c, source);
      const blocker = opts.readOnly?.() ? sharedText('blocked.readOnly') : await ruleBlocker(context(c, opts, sources), source, rule);
      const rollSource = v2RollSource(c, source);
      out.push({ key: `${source.key}/${rule.id}`, text: ruleChatButtonText(source, rule, labels), ...blocker && { blocker }, ...rollSource && { rollSource },
        run: () => v2RunAction(c, opts, { sourceKey: source.key, ruleId: rule.id, changed: ruleText(rule, 'label'), rowLabel: source.name }) });
    }
  }
  return out;
}

/**
 * The inviting character of a claim as the report posted it (task G3c): what a claim rule reads as `event.claim.source`. Only its
 * identity and core tracks are known; every other stat reads as 0, and the host applies the claim's change to its live sheet.
 */
function claimSourceSnapshot(source: ActionBenefitSourceActor): ActorSnapshot {
  const traits = { Agility: 0, Strength: 0, Finesse: 0, Instinct: 0, Presence: 0, Knowledge: 0 };
  return { id: source.id, name: source.name, level: 1, tier: 1, base: { proficiency: 0, spellcast: 0, traits },
    stats: { proficiency: 0, spellcast: 0, evasion: 0, armorScore: 0, majorThreshold: 0, severeThreshold: 0, traits },
    tracks: structuredClone(source.tracks), effects: [] };
}

/** A chat report that offers benefits (task G3b2): its message identity and its `actionBenefits`. */
export interface V2ClaimMessage { id: string | number; ts: number; claims: NonNullable<ChatMessage['actionBenefits']>;
  /** The source of the inviting report, which the claim's own report names in chat. */
  rollSource?: RollSource }

/** A v2 claim button of a chat report (task G3b2): why it is disabled, and the claim its click runs. */
export interface V2Claim { blocker?: string;
  /**
   * Runs and commits the claim; `claimed` once the host recorded it, else a message to show (none when the player cancelled).
   * `open` (task G3x, `trigger.opens`) starts the action the claim opens on the sheet once it holds the claimed effect, and
   * resolves the message to show, if any.
   */
  run(): Promise<{ claimed: boolean; message?: string; open?: () => Promise<string> }> }

/**
 * The action a claim opens (task G3x, v1 `featureAction`): the sheet's newest instance of the effect `opens.effect` has the
 * feature `opens.feature` as a nested source; its action rule runs as if its row's button was pressed. A sheet that does not hold
 * it yet (the host's answer is still on its way) is told to open the effect, as v1 tells it.
 */
async function openClaimed(c: CharacterSheet, opts: V2SheetOptions, opens: { effect: string; feature: number; rule: string }): Promise<string> {
  const instance = sourceInstances(c).filter(item => item.kind === 'effect' && (item.effect as { key?: unknown } | undefined)?.key === opens.effect).pop();
  const source = instance && sheetSources(c).sources.find(item => item.key === `${instance.key}/feature:${opens.feature}`);
  const rule = source?.automation.rules.find(item => item.id === opens.rule);
  if (!source || !rule) return `${opens.effect} is ready. Open its effect on your sheet to use its action.`;
  return await v2RunAction(c, opts, { sourceKey: source.key, ruleId: rule.id, changed: ruleText(rule, 'label'), rowLabel: source.name });
}

/**
 * The v2 benefit `optionId` of a chat report, claimed by this sheet's character (task G3b2): the claim rule of the inviting
 * character's source that the report carries (`actionBenefits.sources`), run for this character. The claimant pays and receives
 * it; the commit carries the claim, which the host checks (eligibility, one claim per player, exclusive and `maxClaims`) and records
 * in the same transaction. Undefined when the option is not a v2 claim the report can run.
 */
export async function v2Claim(c: CharacterSheet, opts: V2SheetOptions, message: V2ClaimMessage, optionId: string): Promise<V2Claim | undefined> {
  const option = message.claims.options.find(item => item.id === optionId);
  const meta = option?.source !== undefined ? message.claims.sources?.[option.source] : undefined;
  if (!option?.source || !option.rule || !meta) return undefined;
  const category = (CATEGORIES as readonly string[]).includes(meta.category) ? meta.category as Category : 'classes';
  try {
    validateCatalog({ format: 'dmmap-daggerheart', version: 2, category, entries: [{ id: 'source', name: meta.name || 'source', automation: meta.automation as Automation }] });
  } catch (error) {
    const reason = error instanceof CatalogValidationError ? error.diagnostics[0]?.message ?? 'invalid automation' : (error as Error).message;
    return { blocker: `This benefit cannot be claimed: ${reason}`, run: async () => ({ claimed: false, message: `This benefit cannot be claimed: ${reason}` }) };
  }
  // The inviting character's source, which this sheet does not hold: it runs only the claim rule, for this character.
  const source: RuntimeSource = { key: option.source, kind: meta.kind as RuntimeSource['kind'], id: meta.name, name: meta.name, category,
    automation: meta.automation as Automation, inactive: true };
  const rule = source.automation.rules.find(item => item.id === option.rule && item.trigger.type === 'claim');
  if (!rule) return undefined;
  const label = ruleText(rule, 'label');
  // The host keys the report's sources by the inviting character and its instance key (`claim:<actor>:<key>`), so the claimed
  // source never shares a key with this sheet's own sources, and its effects stack per inviting character, as v1's.
  const withSource = () => [...sheetSources(c).sources, source];
  // Task G3c: the inviting character's tracks as the report posted them, read by a rule as `event.claim.source`.
  const inviter = message.claims.sourceActor;
  const actors = inviter ? { [inviter.id]: claimSourceSnapshot(inviter) } : undefined;
  const event = inviter ? { source: inviter.id } : undefined;
  const blocker = opts.readOnly?.() ? sharedText('blocked.readOnly') : await ruleBlocker(context(c, opts, withSource(), undefined, actors), source, rule, event);
  return { ...blocker && { blocker }, run: async () => {
    if (opts.readOnly?.()) return { claimed: false, message: sharedText('blocked.readOnly') };
    const sources = withSource();
    const ctx = context(c, opts, sources, undefined, actors);
    const commit = opts.commit ?? unavailableCommit;
    const claim = { message: { id: message.id, ts: message.ts }, benefit: option.id };
    // v1 titles the claim report with the benefit's label; the inviting report's source text (when it carries one) gives it its hover.
    const rollSource: RollSource = { name: label, text: message.rollSource?.text ?? '', source: message.rollSource?.source ?? '' };
    const outcome = await runAndCommit({ ...ctx, interactions: interactionsFor(opts, label) }, sources, source, rule, { actor: c.name },
      request => commit({ ...request, claim }), { event, confirm: text => confirmDialog(text, label),
        reports: run => [chatReport(c, run.report, rollSource)] });
    if (outcome.status === 'applied') {
      logReport(c, opts, outcome.request.runs[0].report, rollSource, outcome.request);
      const opens = rule.trigger.type === 'claim' ? rule.trigger.opens : undefined;
      return { claimed: true, ...opens && { open: () => openClaimed(c, opts, opens) } };
    }
    if (outcome.status === 'notApplied' || outcome.status === 'cancelled') return { claimed: false };
    return { claimed: false, message: outcome.message };
  } };
}

/** Task RD4: the `deathMove {move}` step of a death-move action (directly in an action rule), if the rule is one. */
export function deathMoveStep(rule: Rule): Extract<Step, { type: 'deathMove' }> | undefined {
  return rule.trigger.type === 'action'
    ? rule.steps.find((step): step is Extract<Step, { type: 'deathMove' }> => step.type === 'deathMove' && step.move !== undefined) : undefined;
}

/** Task K1: the `helpAlly` step of a help rule (directly in an action rule), if the rule is one. */
export function helpStep(rule: Rule): Extract<Step, { type: 'helpAlly' }> | undefined {
  return rule.trigger.type === 'action' ? rule.steps.find((step): step is Extract<Step, { type: 'helpAlly' }> => step.type === 'helpAlly') : undefined;
}

/**
 * Task K1: the help rules of the sheet's active v2 sources (action rules with a `helpAlly` step), in sheet order, with their cost and
 * why they cannot run now, for the core Help an Ally dialog (v1 lists the active sources' help actions the same way).
 */
export async function v2HelpChoices(c: CharacterSheet, opts: V2SheetOptions): Promise<V2HelpChoice[]> {
  const all = sheetSources(c).sources;
  const ctx = context(c, opts, all);
  const out: V2HelpChoice[] = [];
  for (const source of all) {
    if (source.inactive) continue;
    for (const rule of source.automation.rules) {
      const step = helpStep(rule);
      if (!step) continue;
      const blocker = opts.readOnly?.() ? sharedText('blocked.readOnly') : await ruleBlocker(ctx, source, rule);
      out.push({ source: source.key, rule: rule.id, name: source.name, label: ruleText(rule, 'label'),
        cost: costText(await ruleCost(ctx, source, rule)), die: step.die, spellcastOnly: !!step.spellcastOnly, ...blocker && { blocker } });
    }
  }
  return out;
}

/**
 * Task K1: the largest helper die the sheet's active v2 sources declare (`helpDie` of a passive rule whose condition holds), or 0. The
 * host reads the same declarations when it gives the help.
 */
export async function v2HelpDie(c: CharacterSheet, opts: V2SheetOptions): Promise<number> {
  const all = sheetSources(c).sources;
  const sources = all.filter(source => !source.inactive && source.automation.rules.some(rule => rule.trigger.type === 'passive'
    && [...walkSteps(rule.steps)].some(step => step.type === 'helpDie')));
  if (!sources.length) return 0;
  const result = await collectPassive(context(c, opts, all), sources);
  return Math.max(0, ...result.operations.flatMap(op => op.type === 'helpDie' && typeof op.die === 'number' ? [op.die] : []));
}

/**
 * Task K1: helps the ally `ally` (an Online Play character ID) with the help rule `input`: runs the rule (its costs and uses) and commits
 * it with the ally named on its `helpAlly` operation. The host gives the ally the help effect and posts the Help an Ally announcement,
 * so the commit carries no report of its own. Resolves undefined once applied, else the message to show.
 */
export async function v2HelpAlly(c: CharacterSheet, opts: V2SheetOptions, input: { source: string; rule: string }, ally: string): Promise<string | undefined> {
  if (opts.readOnly?.()) return sharedText('blocked.readOnly');
  const all = sheetSources(c).sources;
  const source = all.find(item => item.key === input.source);
  const rule = source?.automation.rules.find(item => item.id === input.rule);
  if (!source || !rule || !helpStep(rule)) return sharedText('help.blocked.gone');
  const label = ruleText(rule, 'label');
  const commit = opts.commit ?? unavailableCommit;
  const outcome = await runAndCommit({ ...context(c, opts, all), interactions: interactionsFor(opts, label) }, all, source, rule,
    sourceLabels(c, source), request => commit({ ...request, runs: request.runs.map(run => ({ ...run, result: { ...run.result,
      operations: run.result.operations.map(op => op.type === 'helpAlly' ? { ...op, ally } : op) } })) }), { reports: () => [] });
  if (outcome.status === 'applied' || outcome.status === 'cancelled') return undefined;
  // The commit callback already told the player why nothing was applied.
  if (outcome.status === 'notApplied') return sharedText('v2sheet.allyNotHelped');
  return outcome.message;
}

/** Task Z2: a die of a posted rest report (`ChatMessage.restDice`), by its position on the report. */
export interface V2RestDie { index: number; expression: string; value: number }

/** Task Z2: a `rest.reported` rule of the sheet offered on a rest report's die (v1 `restReroll`), with what blocks it now. */
export interface V2RestReroll { source: string; rule: string; name: string; blocker?: string;
  /** Runs and commits the reroll; resolves "" once applied (or cancelled), else the message to show. */
  run(): Promise<string> }

/**
 * Task Z2: the `rest.reported` rules of the sheet's active v2 sources for a die of the rest report `message` (v1 `restReroll`: every
 * character holding the source is offered each die of a public short-rest report). A run rolls the die on the sheet and commits it
 * through the batch, its `rerollRestDie` operation naming the report; the host applies the kept value to the report and to the
 * resting character's track (see "Cross-actor rest operations, casts and rerolls (Z2)" in the schema reference).
 */
export async function v2RestRerolls(c: CharacterSheet, opts: V2SheetOptions, message: { id: string | number; ts: number },
  die: V2RestDie): Promise<V2RestReroll[]> {
  const all = sheetSources(c).sources.filter(source => !source.inactive);
  const event = { rest: { kind: 'short', die: { index: die.index, expression: die.expression, value: die.value } } };
  const out: V2RestReroll[] = [];
  for (const source of all) for (const rule of source.automation.rules) {
    if (rule.trigger.type !== 'event' || rule.trigger.event !== 'rest.reported') continue;
    const blocker = opts.readOnly?.() ? sharedText('blocked.readOnly') : await ruleBlocker(context(c, opts, all), source, rule, event);
    out.push({ source: source.key, rule: rule.id, name: source.name, ...blocker && { blocker }, run: async () => {
      if (opts.readOnly?.()) return sharedText('blocked.readOnly');
      const sources = sheetSources(c).sources;
      const now = sources.find(item => item.key === source.key);
      const latest = now?.automation.rules.find(item => item.id === rule.id);
      if (!now || !latest) return `${source.name} changed. Try again.`;
      const label = ruleText(latest, 'label');
      const rollSource = v2RollSource(c, now);
      const commit = opts.commit ?? unavailableCommit;
      const outcome = await runAndCommit({ ...context(c, opts, sources), interactions: interactionsFor(opts, label) }, sources, now, latest,
        sourceLabels(c, now), request => commit({ ...request, runs: request.runs.map(run => ({ ...run, result: { ...run.result,
          operations: run.result.operations.map(op => op.type === 'rerollRestDie' ? { ...op, message: { id: message.id, ts: message.ts } } : op) } })) }),
        { event, reports: run => [chatReport(c, run.report, rollSource)] });
      if (outcome.status === 'applied') {
        logReport(c, opts, outcome.request.runs[0].report, rollSource, outcome.request);
        return '';
      }
      if (outcome.status === 'cancelled') return '';
      if (outcome.status === 'notApplied') return sharedText('v2sheet.dieNotRerolled');
      return outcome.message;
    } });
  }
  return out;
}

/** A sheet action of a v2 source to run (`v2RunAction`). */
export interface V2ActionRun {
  sourceKey: string;
  ruleId: string;
  /** The rule's name in the "changed" message when the source or rule is gone. */
  changed: string;
  /** Display name of the source's sheet row, used in its chat rolls' breakdowns and as a damage weapon's name. */
  rowLabel: string;
  /** The chat roll source of the run's report, when it differs from the source's own. */
  rollSource?: RollSource;
  /**
   * The attack whose damage this rule rolls (task G2c, `requestRoll.weapon`): its damage dialog opens as that attack's critical,
   * with its Fear die, as v1's chat Damage button opens a feature's damage.
   */
  damage?: { critical: boolean; attackFear?: number };
}

/**
 * Runs a v2 sheet action and commits it (from its source row, or from a chat card's Damage button). Resolves the message to show
 * beside the action, or "" when there is none; failures after a roll was posted are told in a notice instead.
 */
export async function v2RunAction(c: CharacterSheet, opts: V2SheetOptions, input: V2ActionRun): Promise<string> {
  {
    const all = sheetSources(c).sources;
    const source = all.find(item => item.key === input.sourceKey);
    const latest = source?.automation.rules.find(item => item.id === input.ruleId);
    if (!source || !latest) return `${input.changed} changed. Try again.`;
    // Task K1: a help rule needs the ally the Help an Ally dialog picks (`v2HelpAlly`).
    if (helpStep(latest)) return sharedText('v2sheet.useHelpDialog');
    // Task RD4: a death-move action is resolved by the core death-move dialog.
    if (deathMoveStep(latest)) return sharedText('v2sheet.useDeathDialog');
    // Task I6: a rule that reads the ancestry catalog (`replaceAncestry`, `ancestries()`) runs with the served catalog loaded.
    if (readsAncestryCatalog(latest)) {
      try { await loadAncestryCatalog(); } catch (error) { return sharedText('v2sheet.ancestryCatalogFailed', { problem: (error as Error).message }); }
    }
    const label = ruleText(latest, 'label');
    const labels = sourceLabels(c, source);
    // The cost and blocker a damage dialog enforces, read from the sheet as it is when asked.
    const pending: DamagePending = { check: async () => {
      const current = sheetSources(c).sources;
      const now = current.find(item => item.key === source.key);
      const rule = now?.automation.rules.find(item => item.id === latest.id);
      if (!now || !rule) return { cost: [], blocker: `${label} changed. Try again.` };
      const ctx = context(c, opts, current);
      // The amount the player selected before the dialog opened scales the cost, as v1's selected-amount action does.
      const lets: Step[] = [...amounts].map(([as, value]) => ({ type: 'let', as, value }));
      return { cost: await ruleCost(ctx, now, rule, undefined, lets), blocker: await ruleBlocker(ctx, now, rule) };
    } };
    const amounts = new Map<string, number>();
    const rollSource = v2RollSource(c, source);
    const provided = interactionsFor(opts, label, ruleRollTitle(source, latest, labels), rollSource, input.rowLabel, pending);
    // Rolls the run asks for are sent first, as v1 sends them, and nothing host-bound comes before them: the run's costs commit
    // after the send, in the background. A commit the host rejects leaves the roll in chat with a notice, as an unpaid v1 roll.
    const commit = opts.commit ?? unavailableCommit;
    const ctx = context(c, opts, all);
    // A requested Duality roll must be posted before the run can go on with its result. Once it was sent (and the roll dialog's
    // options joined), the run's staged prefix (its operations so far) commits while the run goes on; the rest of the run
    // commits when it completes, after that prefix and from its staged state. A later cancel or failure leaves what v1 leaves:
    // the posted roll and its paid costs.
    let prefix = { count: 0, state: ctx.state };
    let prefixDone: Promise<boolean> = Promise.resolve(true);
    /** A roll of this run is in chat (independent of whether its prefix had anything to pay). */
    let rollPosted = false;
    const afterRoll = async () => await prefixDone && prefix.count ? PREFIX_PAID() : sharedText('v2sheet.rollPosted');
    let settle!: () => void;
    const settled = new Promise<void>(resolve => { settle = resolve; });
    let holding = false;
    /** The automatic triggers of the run's rolls wait until the run committed (or ended); called before a roll is sent. */
    const hold = () => {
      if (holding) return;
      holding = true;
      opts.holdRollTriggers?.(settled);
    };
    /** Starts committing the operations staged so far, after any earlier prefix; the caller does not wait for it. */
    const commitPrefix = (nested: NestedRuns): void => {
      const operations = nested.operations().filter(op => !FOLDED_OPERATIONS.has(op.type));
      const state = nested.state();
      prefixDone = prefixDone.then(async paid => {
        if (!paid) return false;
        const fresh = operations.slice(prefix.count);
        if (fresh.length) {
          const run: V2CommitRun = { source, rule: latest.id, label, before: prefix.state, folded: [], report: { title: label, lines: [] },
            result: { status: 'completed', state, operations: fresh, reports: [], results: {} } };
          try {
            if (!await commit({ actor: ctx.actor, sources: all, label, runs: [run], reports: [], rollSent: true })) return false;
          } catch (error) {
            await noticeDialog(sharedText('v2sheet.costsNotApplied', { problem: (error as Error).message }), label);
            return false;
          }
        }
        prefix = { count: operations.length, state };
        return true;
      });
    };
    const postChatRoll = opts.interactions ? provided.requestChatRoll && ((request: ChatRollRequest) => provided.requestChatRoll!(request))
      : opts.performChatRoll && ((request: ChatRollRequest, prefixPaid: boolean) =>
        opts.performChatRoll!(request, rollSource, input.rowLabel, prefixPaid));
    /** Chat rolls of the run, sent when it completes and before its commit, so a cancelled run posts none. */
    const chatRolls: ChatRollRequest[] = [];
    /**
     * Sends the run's chat rolls once any earlier prefix settled (that wait comes after the requested roll is in chat): a
     * prefix the host rejected was already reported, and the rest of the run, its chat rolls included, is then dropped.
     */
    const postChatRolls = async (): Promise<boolean> => {
      if (!await prefixDone) { chatRolls.length = 0; return false; }
      for (const request of chatRolls.splice(0)) {
        hold();
        // The roller reports an unsent roll (saying what an earlier prefix already paid); nothing more of the run is committed.
        if (await postChatRoll!(request, prefix.count > 0) !== true) { chatRolls.length = 0; return false; }
        rollPosted = true;
      }
      return true;
    };
    /** Commits what the run did after its last committed prefix, with the run's report, once its rolls were sent. */
    const commitRest: V2Commit = async request => {
      // A prefix the host did not apply was reported with the roll already in chat; the rest is not applied (or posted) on its own.
      if (!await postChatRolls()) return false;
      if (!prefix.count) return commit(rollPosted ? { ...request, rollSent: true } : request);
      const [whole] = request.runs;
      const rest: V2CommitRun = { ...whole, before: prefix.state,
        result: { ...whole.result, operations: whole.result.operations.slice(prefix.count) } };
      const remainder: V2CommitRequest = { ...request, runs: [rest], partial: PREFIX_PAID_PARTIAL(), rollSent: true };
      if (needsCommit(remainder)) return commit(remainder);
      // Nothing is left to commit, so no batch carries the report: log it here, as the sheet does for runs without changes.
      if (opts.commitReports) for (const report of request.reports ?? [])
        opts.onLog?.(formatActionReport({ title: report.title, lines: report.lines, character: c.name }), report.rollSource);
      return true;
    };
    const interactions: Interactions = { ...provided, ...provided.requestAmount && { requestAmount: async request => {
      const answer = await provided.requestAmount!(request);
      if (typeof answer === 'number' && request.as) amounts.set(request.as, answer);
      return answer;
    } }, ...provided.requestRoll && { requestRoll: (request, nested) =>
      provided.requestRoll!(request, nested && ({ ...nested, posted: () => { hold(); rollPosted = true; commitPrefix(nested); },
        settled } satisfies RollGate as NestedRuns)) },
    ...postChatRoll && { requestChatRoll: request => {
      const blocked = opts.rollBlocker?.();
      if (blocked) { opts.onLog?.(blocked); return CANCELLED; }
      chatRolls.push(request);
      return true;
    } }, ...provided.requestDamage && { requestDamage: (request, nested) => new Promise((resolve, reject) => {
      let sent = false;
      pending.nested = nested;
      // The damage roll's automatic triggers wait for this run, which commits only after the roll was sent.
      hold();
      // The dialog calls this once the roll was sent and its options joined: the run continues and commits; the dialog does not wait.
      pending.sent = () => {
        if (sent) return;
        sent = true;
        rollPosted = true;
        resolve(true);
      };
      // The damage of an attack in chat opens as that attack's critical, with its Fear die (G2c, `requestRoll.weapon`).
      const attack = input.damage ? { critical: input.damage.critical || request.critical === true,
        ...input.damage.attackFear !== undefined && { attackFear: input.damage.attackFear } } : {};
      Promise.resolve(provided.requestDamage!({ ...request, ...attack }, nested)).then(answer => { if (!sent) resolve(answer); },
        error => { if (!sent) reject(error); });
    }) } };
    let outcome: Awaited<ReturnType<typeof runAndCommit>>;
    try {
      outcome = await runAndCommit({ ...ctx, interactions }, all, source, latest, labels,
        commitRest, { confirm: text => confirmDialog(text, label),
          reports: run => silentRun(latest, run.report) ? [] : [chatReport(c, run.report, input.rollSource ?? rollSource,
            { source, rule: latest, maxClaims: run.result.inviteMaxClaims })] });
    } catch (error) {
      const after = await afterRoll();
      settle();
      if (!rollPosted) throw error;
      // The error is reported here, with what already happened, rather than thrown to a caller that cannot say it.
      await noticeDialog(sharedText('v2sheet.couldNotUseAfter', { label, problem: (error as Error).message, after }), label);
      return '';
    }
    // A run with nothing to commit still sends its chat rolls; one that did not complete sends none.
    if (outcome.status === 'applied') await postChatRolls();
    else chatRolls.length = 0;
    const after = await afterRoll();
    settle();
    if (outcome.status === 'applied' && !silentRun(latest, outcome.request.runs[0].report))
      logReport(c, opts, outcome.request.runs[0].report, input.rollSource ?? rollSource, outcome.request);
    // A run stopped after its roll was posted leaves that roll in chat (and its paid prefix), which the player must know: a
    // notice instead of the row message, since the sheet may redraw the row once the payment arrives.
    else if (outcome.status === 'failed' || outcome.status === 'skipped' || outcome.status === 'blocked') {
      if (!rollPosted) return outcome.message;
      await noticeDialog(`${outcome.message} ${after}`, label);
    } else if (outcome.status === 'cancelled' && rollPosted) await noticeDialog(`${label} was stopped. ${after}`, label);
    return '';
  }
}

export interface V2RollPanel {
  /** Option rows, appended to the roll dialog's option fieldset. */
  element: HTMLElement;
  /** Settles once the rows are rendered. */
  ready: Promise<void>;
  /** Number of rendered rows, including an error row. Hidden rules have no row. */
  count(): number;
  /** Advantage suggestion of the selected options and the hidden rules that apply. */
  votes(): RollVotes;
  blocker(groups?: readonly string[]): string | undefined;
  preview(): { value: number; dice: string[]; parts: RollContribution[]; records: V2ModifierPart[] };
  costs(): CostPart[];
  offersExperience(): boolean;
  experiences(): V2ExperienceReplacement[];
  refunds(): V2ExperienceRefund[];
  /** The trait the selected options make the roll use instead of its own (`rollTrait`); the first selected option wins, as in v1. */
  rollTrait(): { trait: string; rank: number } | undefined;
  /** `outgoingDamage` settings of the selected options: applied to a damage roll, or carried from an attack to its damage. */
  outgoing(): OutgoingDamageSetting[];
  /** Refills the Damage die controls of options that maximize a die with the dice of the damage expression being built. */
  refreshMaximizable(dice: ReadonlyArray<{ index: number; sides: number }>): void;
  /** Extra damage pools of passive v2 `damageRules` for a damage roll; empty for other rolls. */
  damagePools(): ExtraDamagePool[];
  /** True when an active passive v2 `damageRules typeChoice` offers the physical/magic damage type choice (task F2). */
  damageTypeChoice(): boolean;
  /** Calls `listener` after the player toggles an option; `advantage` is true when the option votes on advantage. */
  onToggle(listener: (advantage: boolean) => void): void;
  /** True once a stage was committed (or joined); its rows are locked and later stages reuse it. */
  committed(): boolean;
  /** True when that stage joined the requesting workflow instead of committing: nothing is paid until the workflow commits. */
  joined(): boolean;
  /**
   * Runs the selected options and the hidden automatic or required rules in order, each from the previous run's
   * staged state, and folds their roll changes. Commits nothing. Resolves `""` when the player cancelled,
   * otherwise the error to show. Once a stage was committed it resolves that stage again without running.
   */
  stage(): Promise<V2RollStage | string>;
  /**
   * Commits every run of a stage in one request, and only when it has state changes. Resolves null once applied, `""`
   * when the commit callback did not apply it (and told the player), and otherwise the problem to show; a failed or
   * declined commit applies nothing. Inside a requested roll the runs join the requesting workflow instead, which
   * commits them with its own changes.
   *
   * The roll owner calls it only after the roll was sent, as v1 pays its options after sending: nothing host-bound comes
   * before the roll, so a commit the host rejects leaves the roll in chat, unpaid, as v1 can.
   */
  commit(stage: V2RollStage): Promise<string | null>;
  /**
   * Holds the automatic after-roll triggers of the roll about to be sent until `until` settles. The roll owner calls it right
   * before the send, with the stage's commit to come, so the triggers start from the committed sheet.
   */
  holdTriggers(until: Promise<unknown>): void;
  /** True when a stage would join a requesting workflow that waits for this roll (a local step, no host round trip). */
  joins(): boolean;
  /**
   * Runs the stage's post-send options (those that roll a table) once the roll was sent, as v1 does, and commits them
   * (or joins the requesting workflow). Their table faces are the ones staging drew, so nothing is revealed before the
   * send and a retry never rolls again. A declined or failed commit can be retried with the same result. Resolves once
   * settled; problems are shown to the player, since the roll is already in chat.
   */
  afterSend(stage: V2RollStage): Promise<void>;
}

export interface V2ExperienceReplacement extends ExperienceCost { source: string; rule: string }
export interface V2ExperienceRefund { source: RuntimeSource; dice: string; min: number }
export interface V2ModifierPart { source: RuntimeSource; rule: string; contribution: RollContribution; dice: string[] }
export interface V2SelectedOption { source: RuntimeSource; rule: string; optionId: string; ownUses: boolean }

/** Staged before-roll runs and the roll changes they fold into the outgoing roll. */
export interface V2RollStage {
  /** Difficulty, advantage and Duality-die changes of every run. */
  fold: BeforeRollFold;
  /** Roll modifier contributions in run order, with their chat roll sources. */
  parts: RollContribution[];
  /** Concrete modifier values for the combined roll expression. */
  modifier: { value: number; merged: V2ModifierPart[]; separate: RollContribution[] };
  experiences: V2ExperienceReplacement[];
  options: V2SelectedOption[];
  /** Linked damage of the staged options (`outgoingDamage.linkedDamage`), carried by a duality roll as its `linkedDamage:N` tag. */
  linkedDamage?: number;
  /**
   * Task I4b: the largest `outgoingDamage.rerollBelow` of the staged options, which a weapon damage roll carries as
   * `damageRules.rerollBelow` (v1 sends the largest selected value).
   */
  rerollBelow?: number;
  /** Task TX3c: the shown name of the option whose `rerollBelow` is the largest, which labels the host's reroll note. */
  rerollBelowLabel?: string;
  /** One run per applied rule, before the send. */
  request: V2CommitRequest;
  /** Selected options that roll a table: run after a successful send (`afterSend`), in selection order. */
  postSend: V2PostSendOption[];
  /** The pre-payment roll snapshot the options' modifiers read. */
  rollSnapshot: WorkflowState;
}

/**
 * A selected option that runs after the send, with the inline answers it was staged with. `split`: only its steps from the
 * table onward run after the send (the steps before were committed with the stage), seeing `results` that those bound.
 */
export interface V2PostSendOption { source: string; rule: string; text: string; amount?: { binding: string; value: number }; choices: [string, string][];
  split?: boolean; results?: Record<string, JsonValue> }

/** Options that roll a table run (from the table onward) after the send, like v1 rolls an option table only once the roll was sent. */
const runsAfterSend = (rule: Rule) => [...walkSteps(rule.steps)].some(step => step.type === 'table');

/** A rule cut before its first top-level `table` step; undefined when it has none. */
function splitAtTable(rule: Rule): { prefix: Rule; suffix: Rule } | undefined {
  const index = rule.steps.findIndex(step => step.type === 'table');
  return index < 0 ? undefined : { prefix: { ...rule, steps: rule.steps.slice(0, index) }, suffix: { ...rule, steps: rule.steps.slice(index) } };
}

/**
 * `let` steps that rebind a prefix run's results for the suffix run. Only literal values carry over (numbers, strings,
 * booleans and arrays of them); a handle result is not rebound, so a suffix that reads one fails visibly.
 */
function carriedResults(results: Readonly<Record<string, JsonValue>>): Step[] {
  const literal = (value: JsonValue): boolean => ['number', 'string', 'boolean'].includes(typeof value);
  return Object.entries(results).flatMap(([as, value]) => literal(value) || Array.isArray(value) && value.every(literal)
    ? [{ type: 'let', as, value } as Step] : []);
}

const OPTION_CHANGED = 'A selected bonus changed. Reopen this roll dialog.';

/** Appends roll modifier contributions to an outgoing roll's expression and breakdown. */
export function addRollParts(request: { expression: string; contributions?: RollContribution[] }, parts: readonly RollContribution[]): void {
  for (const part of parts) request.expression += part.expression.startsWith('-') ? part.expression : `+${part.expression}`;
  if (parts.length) request.contributions = [...request.contributions ?? [], ...parts];
}

/**
 * v2 roll options for a roll about to be made, or undefined when the sheet has no v2 sources. `nested` is the workflow that
 * requested the roll: options are previewed and staged from its staged state and join it instead of committing separately.
 */
export function v2RollPanel(c: CharacterSheet, opts: V2SheetOptions, input: SheetRollInput, nested?: NestedRuns): V2RollPanel | undefined {
  if (!sheetSources(c).sources.length) return undefined;
  /**
   * A context on the state the options start from: the requesting workflow's staged state while it waits for this roll, otherwise
   * the sheet's (a damage dialog's workflow commits before the roll is posted, so its post-send options start from the sheet).
   */
  const context = (sheet: CharacterSheet, options: V2SheetOptions, sources: readonly RuntimeSource[], interactions?: Interactions) => {
    const ctx = sheetRuntimeContext(sheet, options, sources, interactions);
    if (nested?.pending()) ctx.state = nested.state();
    return ctx;
  };
  const event = sheetRollEvent(c, input);
  const duality = event.roll.kind === 'action' || event.roll.kind === 'reaction';
  const element = el('div', { class: 'v2-roll-options' });
  const rows: { view: RollRuleView; input?: HTMLInputElement; amount?: HTMLInputElement;
    choices?: Map<string, HTMLSelectElement>; cost?: CostPart[]; maximize?: HTMLSelectElement;
    preview?: { value: number; dice: string[] }; trait?: string; rank?: number }[] = [];
  const listeners: ((advantage: boolean) => void)[] = [];
  let pools: ExtraDamagePool[] = [];
  let typeChoice = false;
  let refunds: V2ExperienceRefund[] = [];
  let resourceValues = new Map<string, number>();
  let committed: V2RollStage | undefined;
  let joined = false;
  /**
   * Dice rolled by staged option runs, per row and in roll order. v1 rolls an option table once, after the send; v2 rolls it
   * while staging, so every re-stage in this dialog (a declined or failed commit, a retried send) replays the first faces and a
   * retry can never produce a different outcome.
   */
  const stagedDice = new Map<string, Array<[number, number]>>();
  let unavailable: string | undefined;
  let checking = false;
  const showUnavailable = (message: string) => {
    unavailable = message;
    element.append(inlineMessage(message));
  };
  const all = sheetSources(c).sources;
  let previewGeneration = 0;
  let pendingPreview = Promise.resolve();
  const updatePreview = async (advantage: boolean) => {
    const mine = ++previewGeneration;
    const ctx = context(c, opts, all);
    const [previews, resources] = await Promise.all([Promise.all(rows.map(async row => {
      const lets: Step[] = [];
      for (const step of row.view.rule.steps) {
        if (step.type === 'requestAmount' && step.inline && row.amount)
          lets.push({ type: 'let', as: step.as, value: Number.isFinite(row.amount.valueAsNumber) ? row.amount.valueAsNumber : 0 });
        else if (step.type === 'choose' && step.inline) {
          const choice = row.choices?.get(step.as);
          if (choice) lets.push({ type: 'let', as: step.as, value: [choice.value] });
        }
      }
      const traitStep = row.view.rule.steps.find((step): step is Extract<Step, { type: 'rollTrait' }> => step.type === 'rollTrait');
      const [preview, cost, trait] = await Promise.all([
        rollPreview(ctx, row.view.source, row.view.rule, { roll: event.roll }, lets),
        ruleCost(ctx, row.view.source, row.view.rule, { roll: event.roll }, lets),
        traitStep ? probe(ctx, row.view.source, traitStep.trait, { trigger: row.view.rule.trigger, event: { roll: event.roll }, lets }) : undefined,
      ]);
      return { preview, cost, trait: typeof trait === 'string' ? trait : undefined };
    })), Promise.all(all.map(async source => ({ source, resources: await resourceViews(ctx, source) })))]);
    if (mine !== previewGeneration) return;
    rows.forEach((row, i) => { row.preview = previews[i].preview; row.cost = previews[i].cost; row.trait = previews[i].trait; });
    resourceValues = new Map(resources.flatMap(({ source, resources }) =>
      resources.map(resource => [JSON.stringify([source.key, resource.id]), resource.value] as const)));
    // Shared pools (task N2) are character-level: their cost parts name the pool key, whatever source pays them.
    for (const source of all) {
      const { shared, bound } = poolDeclarations(source.automation);
      for (const { id, pool } of [...shared, ...bound]) {
        const key = JSON.stringify(['pool', resolvePool(all, source, pool).key]);
        if (resourceValues.has(key)) continue;
        const value = await probe(ctx, source, { expr: `resources[${JSON.stringify(id)}]` }).catch(() => undefined);
        if (typeof value === 'number') resourceValues.set(key, value);
      }
    }
    if (mine !== previewGeneration) return;
    listeners.forEach(listener => listener(advantage));
  };
  const views = rollOptionViews(context(c, opts, all), all, event.roll, event.meta, source => sourceLabels(c, source),
    { attackFear: input.attackFear })
    .then(async found => {
      const instances = sourceInstances(c);
      const index = (source: RuntimeSource) => rollOptionSourceIndex(c, input.tags, {
        key: instances.find(item => item.key === source.key)?.legacyKey ?? source.key, automation: source.automation,
      });
      found.sort((a, b) => index(a.source) - index(b.source));
      for (const view of found) {
        if (view.hidden) { rows.push({ view, rank: index(view.source) }); continue; }
        const advantage = rollVotes([view.rule]).balance !== 0;
        const option = rollOptionRow(view, (_checked, controlChanged) => {
          if (controlChanged) {
            checking = true;
            const preview = updatePreview(false);
            const generation = previewGeneration;
            pendingPreview = preview.catch((error: Error) =>
              showUnavailable(sharedText('v2sheet.unavailable.preview', { problem: error.message }))).finally(() => {
              if (generation === previewGeneration) {
                checking = false;
                listeners.forEach(listener => listener(false));
              }
            });
          }
          listeners.forEach(listener => listener(advantage));
        });
        const maximize = event.roll.kind === 'damage' && input.weapon && outgoingDamageSettings(view.rule, '')?.maximizeDie
          ? el('select', { ariaLabel: sharedText('v2sheet.maximizeAria') }) : undefined;
        if (maximize) {
          maximize.addEventListener('change', () => listeners.forEach(listener => listener(false)));
          option.row.append(el('label', { class: 'dh-roll-option-control' }, sharedText('v2sheet.maximizeLabel'), maximize));
        }
        rows.push({ view, rank: index(view.source), input: option.input, amount: option.amount, choices: option.choices, ...maximize && { maximize } });
        element.append(option.row);
      }
      await updatePreview(false);
    })
    .catch((error: Error) => showUnavailable(sharedText('v2sheet.unavailable.options', { problem: error.message })));
  const damage = event.roll.kind !== 'damage' ? Promise.resolve()
    : Promise.all([passiveDamagePools(context(c, opts, all), all, input.weapon?.instanceId),
      passiveDamageTypeChoice(context(c, opts, all), all, input.weapon?.instanceId)])
      .then(([found, choice]) => {
        pools = found.map(({ source, pool }) => {
          const rollSource = v2RollSource(c, source);
          return { ...pool, ...rollSource && { rollSource } };
        });
        typeChoice = choice;
      })
      .catch((error: Error) => showUnavailable(sharedText('v2sheet.unavailable.damageRules', { problem: error.message })));
  const refundSources = all.filter(source => source.automation.rules.some(rule =>
    rule.trigger.type === 'passive' && rule.steps.some(step => step.type === 'experienceRefund')));
  const refundRules = collectPassive(context(c, opts, all), refundSources).then(result => {
    if (result.diagnostics.length) throw new Error(result.diagnostics[0].message);
    refunds = result.operations.flatMap(operation => {
      if (operation.type !== 'experienceRefund') return [];
      if (typeof operation.source !== 'string' || typeof operation.diceText !== 'string' || typeof operation.min !== 'number')
        throw new Error(sharedText('v2sheet.error.refundOperation'));
      const source = refundSources.find(item => item.key === operation.source);
      if (!source) throw new Error(sharedText('v2sheet.error.refundSource'));
      return [{ source, dice: operation.diceText, min: operation.min }];
    });
  }).catch((error: Error) => showUnavailable(sharedText('v2sheet.unavailable.experienceRefund', { problem: error.message })));
  const ready = Promise.all([views, damage, refundRules]).then(() => undefined);
  const selected = () => rows.filter(row => row.input ? row.input.checked && !row.view.blocker : row.view.checked);
  const costs = () => committed ? [] : selected().flatMap(row => row.cost ?? row.view.cost);
  const blocker = (otherGroups: readonly string[] = []) => {
    if (unavailable) return unavailable;
    if (checking) return sharedText('v2sheet.checking');
    for (const { view, choices } of selected()) for (const choice of view.choices ?? []) {
      const current = choices?.get(choice.binding)?.value;
      if (!current || !choice.options.some(option => option.id === current)) return sharedText('blocked.chooseOption', { label: choice.label });
    }
    for (const { view, amount } of selected()) {
      if (!view.amount || !amount) continue;
      const { min, max, label } = view.amount;
      if (!Number.isInteger(amount.valueAsNumber) || amount.valueAsNumber < min || amount.valueAsNumber > max)
        return sharedText('blocked.chooseAmount', { label, min, max });
    }
    const groups = [...otherGroups, ...selected().flatMap(row => row.view.rule.presentation?.selectionGroup ?? [])];
    if (new Set(groups).size !== groups.length) return sharedText('blocked.exclusiveGroup');
    if (!committed) {
      const totals = new Map<string, { amount: number; label: string }>();
      const uses = new Map<string, { count: number; left: number; source: string }>();
      const items = new Map<string, { amount: number; name: string }>();
      for (const row of selected()) for (const cost of row.cost ?? row.view.cost) if ('resource' in cost.pool || 'pool' in cost.pool) {
        const key = 'pool' in cost.pool ? JSON.stringify(['pool', cost.pool.pool]) : JSON.stringify([cost.pool.source, cost.pool.resource]);
        const total = totals.get(key) ?? { amount: 0, label: cost.label };
        total.amount += cost.amount;
        totals.set(key, total);
      }
      for (const [key, total] of totals) {
        const available = resourceValues.get(key);
        if (available === undefined) return sharedText('blocked.resourceUnavailable', { resource: total.label });
        if (total.amount > available) return sharedText('blocked.notEnough', { resource: total.label });
      }
      for (const { view } of selected()) if (view.counter) {
        const key = JSON.stringify([view.source.key, view.counter.id]);
        const total = uses.get(key) ?? { count: 0, left: view.counter.left, source: view.source.name };
        total.count += view.rule.steps.filter(step => step.type === 'use' && step.counter === view.counter!.id).length;
        uses.set(key, total);
      }
      for (const total of uses.values())
        if (total.count > total.left) return sharedText('blocked.notEnoughUses', { source: total.source });
      for (const { view } of selected()) if (view.source.inventory) {
        const total = items.get(view.source.key) ?? { amount: 0, name: view.source.name };
        total.amount += view.rule.steps.reduce((sum, step) =>
          sum + (step.type === 'consumeItem' && typeof step.amount === 'number' ? step.amount : 0), 0);
        items.set(view.source.key, total);
      }
      for (const [key, total] of items) {
        const item = c.inventory.find(entry => entry.instanceId === key);
        if (total.amount > (item?.qty ?? 0)) return sharedText('blocked.notEnoughItems', { item: total.name });
      }
    }
    return undefined;
  };
  /**
   * Runs one selected option on `state` (or the starting state) with its inline answers. Its dice replay the faces this dialog
   * drew for it first, so a re-stage, a retried send or the post-send run never gets a new result. Resolves the error to show,
   * or "" when the player cancelled.
   */
  const runOption = async (sources: readonly RuntimeSource[], option: V2PostSendOption, state: WorkflowState | undefined,
    rollSnapshot: WorkflowState, part: 'all' | 'prefix' | 'suffix' = 'all'): Promise<string | { source: RuntimeSource; rule: Rule;
      labels: SurfaceLabels; ctx: RuntimeContext; result: Extract<Awaited<ReturnType<typeof runRule>>, { status: 'completed' }> }> => {
    const source = sources.find(item => item.key === option.source);
    const rule = source?.automation.rules.find(item => item.id === option.rule);
    if (!source || !rule) return OPTION_CHANGED;
    const split = part === 'all' ? undefined : splitAtTable(rule);
    if (part !== 'all' && !split) return OPTION_CHANGED;
    // The part after the table sees what the part before it bound, as one run would.
    const ranRule: Rule = !split ? rule : part === 'prefix' ? split.prefix
      : { ...split.suffix, steps: [...carriedResults(option.results ?? {}), ...split.suffix.steps] };
    const ranSource: RuntimeSource = ranRule === rule ? source
      : { ...source, automation: { ...source.automation, rules: source.automation.rules.map(item => item === rule ? ranRule : item) } };
    const labels = sourceLabels(c, source);
    const ctx = context(c, opts, sources, interactionsFor(opts, option.text, ruleRollTitle(source, rule, labels), v2RollSource(c, source)));
    ctx.rollSnapshot = rollSnapshot;
    const key = `${source.key}\n${rule.id}\n${part}`;
    const faces = stagedDice.get(key) ?? [];
    stagedDice.set(key, faces);
    let rolled = 0;
    ctx.rollDie = sides => {
      const known = faces[rolled];
      if (known?.[0] === sides) { rolled++; return known[1]; }
      const face = cryptoDie(sides);
      faces.length = rolled;
      faces.push([sides, face]);
      rolled++;
      return face;
    };
    const choices = new Map(option.choices);
    // An option that runs after the send asks nothing beyond its inline answers: a prompt would reveal its table result first.
    const provider = part === 'suffix' || part === 'all' && runsAfterSend(rule) ? undefined : ctx.interactions;
    if (option.amount || choices.size || !provider) {
      ctx.interactions = { ...provider,
        requestAmount: request => option.amount && request.binding === option.amount.binding ? option.amount.value
          : provider?.requestAmount?.(request) ?? Promise.reject(new Error(sharedText('v2sheet.error.noAmountInteraction'))),
        choose: request => request.binding && choices.has(request.binding) ? [choices.get(request.binding)!]
          : provider?.choose?.(request) ?? Promise.reject(new Error(sharedText('v2sheet.error.noChoiceInteraction'))) };
    }
    if (state) ctx.state = state;
    const result = await runRule(ctx, ranSource, rule.id, { roll: event.roll });
    if (result.status === 'cancelled') return '';
    if (result.status === 'skipped') return OPTION_CHANGED;
    if (result.status === 'failed') return sharedText('v2sheet.couldNotUse', { label: option.text, problem: result.diagnostics[0]?.message ?? sharedText('v2sheet.unknownError') });
    return { source, rule, labels, ctx, result };
  };
  return {
    element,
    ready,
    count: () => element.children.length,
    votes: () => rollVotes(selected().map(row => row.view.rule)),
    blocker,
    preview: () => selected().reduce<{ value: number; dice: string[]; parts: RollContribution[]; records: V2ModifierPart[] }>((result, row) => {
      const value = row.preview?.value ?? row.view.preview?.value ?? row.view.value ?? 0;
      const dice = row.preview?.dice ?? row.view.preview?.dice ?? row.view.dice;
      result.value += value;
      result.dice.push(...dice.map(term => term.replace(/^\+/, '')));
      const expression = [value ? String(value) : '', ...dice].join('').replace(/^\+/, '');
      if (expression) {
        const option = contributionOptionTag(c, row.view.source, row.view.rule.presentation?.optionId);
        const contribution = { label: row.view.text, expression, ...option && { option } };
        result.parts.push(contribution);
        result.records.push({ source: row.view.source, rule: row.view.rule.id, contribution,
          dice: dice.map(term => term.replace(/^\+/, '')) });
      }
      return result;
    }, { value: 0, dice: [], parts: [], records: [] }),
    costs,
    offersExperience: () => rows.some(({ view }) => view.rule.steps.some(step => step.type === 'experienceCost')),
    experiences: () => selected().flatMap(({ view }) => view.rule.steps.flatMap(step => step.type === 'experienceCost'
      ? [{ source: view.source.key, rule: view.rule.id, resource: step.resource, multiplier: step.multiplier }] : [])),
    refunds: () => refunds,
    rollTrait: () => {
      const row = selected().find(item => item.trait !== undefined);
      return row && { trait: row.trait!, rank: row.rank ?? 0 };
    },
    outgoing: () => selected().flatMap(row => {
      const setting = outgoingDamageSettings(row.view.rule, () => ruleAppliedLabel(row.view, sourceLabels(c, row.view.source)));
      // Task H1: the option's tag, when a rule of its source reads it, marks the weapon damage roll and the dice it scales.
      const tag = contributionOptionTag(c, row.view.source, row.view.rule.presentation?.optionId);
      return setting ? [{ ...setting, source: row.view.source.key, rule: row.view.rule.id,
        ...row.maximize && { maximize: Number(row.maximize.value) }, ...tag && { tag } }] : [];
    }),
    refreshMaximizable: dice => {
      for (const { maximize: select } of rows) {
        if (!select) continue;
        const previous = select.value;
        select.replaceChildren(...dice.map(die => el('option', { value: String(die.index) }, sharedText('v2sheet.maximizeOption', { number: die.index + 1, sides: die.sides }))));
        if (dice.some(die => String(die.index) === previous)) select.value = previous;
        else if (dice.length) select.value = String(dice[0].index);
      }
    },
    damagePools: () => pools,
    damageTypeChoice: () => typeChoice,
    onToggle: listener => { listeners.push(listener); },
    committed: () => !!committed,
    joined: () => !!committed && joined,
    holdTriggers: until => { opts.holdRollTriggers?.(until); },
    joins: () => !!nested?.pending(),
    async stage() {
      await ready;
      await pendingPreview;
      if (unavailable) return unavailable;
      const sources = sheetSources(c).sources;
      if (committed) return committed;
      const fold = emptyBeforeRollFold();
      const runs: V2CommitRun[] = [];
      const parts: RollContribution[] = [];
      const modifier = { value: 0, merged: [] as V2ModifierPart[], separate: [] as RollContribution[] };
      const experiences: V2ExperienceReplacement[] = [];
      const options: V2SelectedOption[] = [];
      let linkedDamage: number | undefined;
      let rerollBelow: number | undefined;
      let rerollBelowLabel: string | undefined;
      const selectionProblem = blocker();
      if (selectionProblem) return selectionProblem;
      let state: WorkflowState | undefined;
      const rollSnapshot = context(c, opts, sources).state;
      const postSend: V2PostSendOption[] = [];
      for (const { view, amount, choices } of selected()) {
        const option: V2PostSendOption = { source: view.source.key, rule: view.rule.id, text: view.text,
          ...view.amount && amount && { amount: { binding: view.amount.binding, value: amount.valueAsNumber } },
          choices: [...choices ?? []].map(([binding, select]) => [binding, select.value]) };
        const current = sources.find(item => item.key === option.source)?.automation.rules.find(item => item.id === option.rule);
        const afterSend = !!current && runsAfterSend(current);
        // A table option stages and commits like any option (the steps before its table), and only the table onward runs
        // after the send. Validation requires that table to be a top-level step, so the rule can always be cut there.
        const split = afterSend && !!splitAtTable(current!);
        if (afterSend && !split) return `Could not use ${view.text}: ${NESTED_OPTION_TABLE}.`;
        const ran = await runOption(sources, option, state, rollSnapshot, split ? 'prefix' : 'all');
        if (typeof ran === 'string') return ran;
        let tail: typeof ran | undefined;
        if (split) {
          option.results = ran.result.results;
          const after = await runOption(sources, option, ran.result.state, rollSnapshot, 'suffix');
          if (typeof after === 'string') return after;
          tail = after;
        }
        const { source, rule, labels, ctx } = ran;
        // Roll changes come from the whole option; the part staged before the send is what commits (or joins) with the stage.
        const staged = ran.result;
        const result = tail ? { ...staged, operations: [...staged.operations, ...tail.result.operations] } : staged;
        if (rule.presentation?.optionId)
          options.push({ source, rule: rule.id, optionId: rule.presentation.optionId,
            ownUses: !!rule.presentation.optionOwnUses });
        const problem = foldBeforeRoll(fold, result.operations, view.text, duality);
        if (problem) return problem;
        for (const operation of result.operations)
          if (operation.type === 'outgoingDamage' && typeof operation.linkedDamage === 'number')
            linkedDamage = (linkedDamage ?? 0) + operation.linkedDamage;
        for (const operation of result.operations)
          if (operation.type === 'outgoingDamage' && typeof operation.rerollBelow === 'number' && operation.rerollBelow > (rerollBelow ?? -1)) {
            rerollBelow = Math.max(rerollBelow ?? 0, operation.rerollBelow);
            // Task TX3c: the host's reroll note names the option that set the value (its shown name, `texts.name`).
            rerollBelowLabel = view.name;
          }
        for (const operation of result.operations)
          if (operation.type === 'experienceCost') {
            if (operation.resource !== 'stress' || typeof operation.multiplier !== 'number' || !Number.isFinite(operation.multiplier))
              return `${view.text} has an invalid Experience cost replacement.`;
            experiences.push({ source: source.key, rule: rule.id, resource: operation.resource, multiplier: operation.multiplier });
          }
        // The table part runs again after the send with the same faces.
        if (afterSend) postSend.push({ ...option, split });
        if (!afterSend || split)
          runs.push(commitRun(ctx, source, rule, staged, labels, { label: view.text, event: { roll: event.roll }, phase: 'before' }));
        const rollSource = v2RollSource(c, source);
        // The option's own roll tag on its contribution, which the host keeps on the breakdown entry (task G2e, RollDie.option).
        const optionTag = contributionOptionTag(c, source, rule.presentation?.optionId);
        // Task TX3b: a combo or matching-dice option always sends exactly one marked contribution of its own, where the host puts its
        // extra dice (marked, not named): its first roll modifier (whatever its value), or a zero one when it adds no modifier.
        // (`outgoingDamage` is a top-level step of a before-roll rule, as the validators require and the request's comboDie reads.)
        const outgoing = rule.steps.find((step): step is Extract<Step, { type: 'outgoingDamage' }> => step.type === 'outgoingDamage');
        const marker = { ...outgoing?.combo === true && { combo: ruleText(rule, 'combo') },
          ...outgoing?.matchingDice === true && { matchingDice: true as const } };
        const modifierParts = rollModifierParts({ source, rule }, result.operations, labels);
        const own = Object.keys(marker).length && !modifierParts.length
          ? [{ label: ruleAppliedLabel({ source, rule }, labels), expression: '0' }] : [];
        const contributions = [...modifierParts, ...own]
          .map((part, i) => ({ ...part, ...rollSource && { rollSource }, ...optionTag && { option: optionTag }, ...i === 0 && marker }));
        parts.push(...contributions);
        if (rule.presentation?.mergeRollModifier) {
          const values = rollModifierValues(result.operations);
          modifier.value += values.value;
          let index = 0;
          for (const operation of result.operations) if (operation.type === 'rollModifier')
            modifier.merged.push({ source, rule: rule.id, contribution: contributions[index++],
              dice: rollModifierValues([operation]).dice });
        } else modifier.separate.push(...contributions);
        if (rule.presentation?.mergeRollModifier && own.length) modifier.separate.push(...contributions.slice(modifierParts.length));
        if (!afterSend || split) state = staged.state;
      }
      if (fold.trait !== selected().find(row => row.trait !== undefined)?.trait) return OPTION_CHANGED;
      const expected = selected().flatMap(({ view }) => view.rule.steps.flatMap(step => step.type === 'experienceCost'
        ? [{ source: view.source.key, rule: view.rule.id, resource: step.resource, multiplier: step.multiplier }] : []));
      if (JSON.stringify(experiences) !== JSON.stringify(expected)) return OPTION_CHANGED;
      // v1 options post no report of their own: the roll's breakdown is their record.
      return { fold, parts, modifier, experiences, options, ...linkedDamage !== undefined && { linkedDamage },
        ...rerollBelow !== undefined && { rerollBelow, ...rerollBelowLabel !== undefined && { rerollBelowLabel } }, postSend, rollSnapshot,
        request: { actor: context(c, opts, sources).actor, sources, label: runs.map(run => run.label).join(', '), runs, reports: [] } };
    },
    async commit(stage) {
      if (stage === committed) return null;
      if (nested?.pending()) {
        const last = stage.request.runs.at(-1);
        if (last && needsCommit(stage.request)) {
          try { nested.join(last.result.state, stage.request.runs.flatMap(run => run.result.operations)); }
          catch (error) { return `${stage.request.label} could not join the action: ${(error as Error).message}`; }
          joined = true;
        }
      // The commit callback tells the player itself when the host did not apply the stage.
      } else if (needsCommit(stage.request) && !await (opts.commit ?? unavailableCommit)({ ...stage.request, rollSent: true }))
        return '';
      if (!needsCommit(stage.request)) return null;
      committed = stage;
      for (const row of rows) if (row.input) row.input.disabled = true;
      for (const row of rows) if (row.amount) row.amount.disabled = true;
      for (const row of rows) row.choices?.forEach(choice => { choice.disabled = true; });
      return null;
    },
    async afterSend(stage) {
      if (!stage.postSend.length) return;
      const title = stage.postSend.map(option => option.text).join(', ');
      for (;;) {
        const sources = sheetSources(c).sources;
        const runs: V2CommitRun[] = [];
        let state: WorkflowState | undefined;
        for (const option of stage.postSend) {
          const ran = await runOption(sources, option, state, stage.rollSnapshot, option.split ? 'suffix' : 'all');
          if (typeof ran === 'string') {
            await noticeDialog(`${ran || `${option.text} was cancelled.`} The roll was already sent; ${title} was not applied.`, title);
            return;
          }
          runs.push(commitRun(ran.ctx, ran.source, ran.rule, ran.result, ran.labels, { label: option.text, event: { roll: event.roll }, phase: 'before' }));
          state = ran.result.state;
        }
        const request: V2CommitRequest = { actor: context(c, opts, sources).actor, sources, label: title, runs, reports: [] };
        if (!needsCommit(request)) return;
        // Inside a requested roll the workflow still waits for the roll, so the options join it; once it went on they commit
        // on their own, after the send, as v1 applies them.
        if (nested?.pending()) {
          try { nested.join(runs.at(-1)!.result.state, runs.flatMap(run => run.result.operations)); }
          catch (error) { await noticeDialog(`${title} could not join the action: ${(error as Error).message}`, title); }
          return;
        }
        if (await (opts.commit ?? unavailableCommit)(request)) return;
        if (!await confirmDialog(sharedText('v2sheet.retryConfirm', { title }), title, sharedText('v2sheet.retryButton')))
          return;
      }
    },
  };
}

/** A roll already in chat, as its roller's sheet sees it. */
export interface PostedRoll {
  /** Roll id and time; after-roll claims are per source/rule/roll. */
  key: string;
  /** After-roll `event.roll`. */
  roll: RollData;
  meta: RollMeta;
  /** The message identity, faces and total that host-applied changes of this roll name (`V2CommitRun.roll`). */
  ref: PostedRollRef;
  /** The roll message, which a repeat of the roll posts again. */
  message: RollMessage;
}

export interface SentSheetRoll {
  request: RollRequest;
  input: SheetRollInput;
}

const DIE_TERMS = /([+-]?)(\d*)d(\d+)/gi;
const DUALITY_POOLS = new Map([['Hope die', 'hope'], ['Fear die', 'fear']]);
/** The label prefix of Combo Dice entries in rolls posted before the host marked them (`markedEntries`, task TX3b; stored chat). */
const LEGACY_COMBO_LABEL_PREFIX = 'Combo Strike';
/**
 * Task TX3b: whether a posted breakdown entry holds Combo Dice: its `comboDice` marker in a roll whose entries the host marked
 * (`markedEntries`); in an older roll (stored chat history) the label prefix it had.
 */
const isComboDetail = (m: Pick<RollMessage, 'markedEntries'>, detail: Pick<RollDetail, 'label' | 'comboDice'>): boolean =>
  m.markedEntries === true ? detail.comboDice === true : detail.label.startsWith(LEGACY_COMBO_LABEL_PREFIX);

/**
 * Dice of a posted roll from its breakdown (a plain roll without one is its own single entry). Each dice term of a detail's
 * expression claims its own faces in order, with that term's sides and keep/drop rule (as the chat card shows them). Faces
 * no term accounts for are left out rather than given invented sides. `index` is each die's position among the message's
 * faces (`rolls`), which the host's posted-roll edits address.
 */
function postedDice(m: RollMessage, kind: string): { dice: RollDie[]; index: number[] } {
  const values = Array.isArray(m.rolls) ? m.rolls.filter((v): v is number => typeof v === 'number') : [];
  const details = m.breakdown?.length ? m.breakdown
    : m.kind === 'duality' ? [] : [{ label: m.label ?? 'Roll', expression: m.expression, rolls: values }];
  const out: RollDie[] = [];
  const index: number[] = [];
  let offset = 0;
  let extra = 0;
  for (const detail of details) {
    const kept = keptRolls(detail.expression, detail.rolls);
    // Help Ally stores which of its pooled advantage dice it dropped (HelpAllyRules.refreshPool).
    const dropped = (detail as { dropped?: unknown }).dropped;
    // The option tag the host kept from the contribution (task G2e).
    const option = typeof (detail as { option?: unknown }).option === 'string' ? (detail as { option: string }).option : '';
    // The pool whose dice the contribution rolled: v1's "Dice resource" note, which v2's rollModifier.diceResource writes too (task I4b).
    const notes = (detail as { notes?: unknown }).notes;
    const resource = (Array.isArray(notes) ? notes as { label?: unknown; impact?: unknown }[] : [])
      .find(note => note?.label === DICE_RESOURCE_NOTE && typeof note.impact === 'string')?.impact as string | undefined ?? '';
    const pool = (m.kind === 'duality' ? DUALITY_POOLS.get(detail.label) : undefined)
      ?? (isComboDetail(m, detail) ? 'combo' : kind === 'damage' ? 'damage' : 'dice');
    let claimed = 0;
    for (const term of detail.expression.matchAll(DIE_TERMS)) {
      const sides = Number(term[3]);
      const count = Math.min(Number(term[2] || 1), detail.rolls.length - claimed);
      for (let n = 0; n < count; n++) {
        const i = claimed++;
        out.push({ face: detail.rolls[i], sides, kept: kept[i] && !(Array.isArray(dropped) && dropped.includes(i)), source: detail.label,
          // A subtracted die (a disadvantage die) is not a die the host edits.
          pool: term[1] === '-' ? 'subtracted' : pool, ...option && { option }, ...resource && { resource } });
        index.push(offset + i);
      }
    }
    // Task H1: dice a feature maximized in an option-tagged entry are kept dice at their maximum. They have no face in `rolls`;
    // the host addresses them after the faces, in breakdown order (`RepostedRolls`).
    const maximized = (detail as { maximized?: unknown }).maximized;
    if (option && Array.isArray(maximized)) for (const sides of maximized) {
      if (typeof sides !== 'number' || !Number.isInteger(sides) || sides < 2 || sides > 1000) continue;
      out.push({ face: sides, sides, kept: true, source: detail.label, pool: 'maximized', option });
      index.push(values.length + extra++);
    }
    offset += detail.rolls.length;
  }
  return { dice: out, index };
}

/**
 * The after-roll `event.roll` of a roll in chat. Saved request details preserve this sheet's identity data;
 * otherwise the message is reconstructed like v1's roll context. The host supplies roll results. Death moves
 * and malformed rolls give undefined.
 */
export function postedRoll(c: CharacterSheet, m: RollMessage, sent?: SentSheetRoll, viewer?: string, viewerPlayer?: string): PostedRoll | undefined {
  if (m.deathMove) return undefined;
  if (viewer && m.actorId && m.actorId !== viewer) return foreignRoll(m, viewerPlayer);
  const tags = sent?.request.source?.split(',').filter(Boolean) ?? sent?.input.tags ?? m.source?.split(',').filter(Boolean) ?? [];
  const profile = tags.find(tag => tag.startsWith('weaponProfile:'))?.slice('weaponProfile:'.length);
  // Task L2b: an unavailable companion's attack is no weapon of the roll (v1's criticalMeleeBonus reads the companion only while available).
  const found = sent?.input.weapon ?? (m.weapon ? [...activeWeapons(c), companionAvailable(c) ? companionWeapon(c) : undefined].find(w => w?.name === m.weapon) : undefined);
  const weapon = found && weaponWithProfile(found, profile);
  const rollSource = sent?.input.rollSource ?? sent?.request.rollSource ?? m.rollSource;
  return finishedRoll(m, sheetRollEvent(c, { tags, ...weapon && { weapon }, ...rollSource && { rollSource } }));
}

/**
 * Another character's roll as this sheet sees it (ally and any after-roll triggers, G2b): `event.roll` comes from the message
 * and the roller's sheet-derived identity the host stored on it (`rollIdentity`), never from this sheet. The roller is the
 * workflow actor `roller`, so `self`-audience rules do not match it.
 */
function foreignRoll(m: RollMessage, viewerPlayer?: string): PostedRoll | undefined {
  const tags = m.source?.split(',').filter(Boolean) ?? [];
  const identity = m.rollIdentity;
  const weapon = identity?.weapon;
  const roll = rollEventContext({ kind: rollKind(tags), tags,
    ...weapon && { weapon: { name: weapon.name, range: weapon.range, damageType: weapon.damageType, own: weapon.own } },
    ...m.rollSource && { damageSource: m.rollSource.name }, ...identity?.spellCard && { spellCard: identity.spellCard } });
  // The roller's weapon is never one of this sheet's sources, so `sourceWeapon` does not match (as on the host).
  const meta: RollMeta = { actor: `roller:${m.actorId}`, ...weapon?.slot && { weapon: { slot: weapon.slot } },
    // Task K8: audience `otherPlayer` (v1 otherPlayerOnly): the message was posted by another player than the viewing one.
    ...viewerPlayer && m.fromId && m.fromId !== viewerPlayer && { otherPlayer: true } };
  return finishedRoll(m, { roll, meta });
}

function finishedRoll(m: RollMessage, event: { roll: RollContextData; meta: RollMeta }): PostedRoll | undefined {
  const values = Array.isArray(m.rolls) ? m.rolls.filter((v): v is number => typeof v === 'number') : [];
  if (m.kind === 'duality' && values.length < 2) return undefined;
  const { dice, index } = postedDice(m, event.roll.kind);
  const duality = m.kind === 'duality' ? { hope: values[0], fear: values[1] } : undefined;
  const fallback = duality && !dice.length ? (['hope', 'fear'] as const).map((pool, i) => ({ face: values[i],
    sides: Number(/d(\d+)/.exec(m.expression.split('+')[i] ?? '')?.[1] ?? 12), kept: true,
    source: pool === 'hope' ? 'Hope die' : 'Fear die', pool })) : dice;
  const ref: PostedRollRef = { id: m.id, ts: m.ts, rolls: values, total: m.total, dice: duality && !dice.length ? [0, 1] : index };
  try {
    return { key: `${m.id}:${m.ts}`, meta: event.meta, ref, message: m, roll: rollEventData(event.roll, { total: m.total, dice: fallback, faces: values,
      ...duality && { duality, ...m.difficulty !== undefined && { difficulty: m.difficulty }, ...m.outcome && { outcome: m.outcome } } }) };
  } catch {
    return undefined;
  }
}

const isRepeat = (op: Operation) => op.type === 'dualityDice' && op.operation === 'repeat';

/**
 * A rule that repeats the roll needs the sheet's roll owner to post the new roll, as v1's chat card does. A repeat with advantage or
 * disadvantage of another character's roll needs that character's sheet (v1's message); this sheet only knows its own.
 */
function repeatBlocker(opts: V2SheetOptions, operations: readonly Operation[], label: string, posted?: PostedRoll): string | undefined {
  if (!opts.repeatRoll && operations.some(isRepeat))
    return `${label} posts this roll again, which needs the character's open sheet. Nothing was applied.`;
  return posted && posted.meta.actor !== 'self' && operations.some(op => isRepeat(op) && (op.withAdvantage === true || op.withDisadvantage === true))
    ? sharedText('v2sheet.rerollSheetUnavailable') : undefined;
}

/**
 * Advantage and disadvantage die sizes that v2 sources add to a repeat of `m`, as v1 reads them for its own: the advantage die of
 * the v2 options selected on the roll (by their `option:` tag) and the disadvantage die of automatic, unconditional before-roll rules
 * (an effect's converted `disadvantageDie`).
 */
function repeatDice(c: CharacterSheet, m: RollMessage): Pick<RerollSpec, 'advantageDie' | 'disadvantageDie'> {
  const tags = m.source?.split(',') ?? [];
  const instances = sourceInstances(c);
  const selected: Rule[] = [];
  const automatic: Rule[] = [];
  for (const source of sheetSources(c).sources) {
    const key = instances.find(instance => instance.key === source.key)?.legacyKey;
    for (const rule of source.automation.rules) {
      if (rule.trigger.type !== 'roll' || rule.trigger.phase !== 'before') continue;
      const id = rule.presentation?.optionId;
      if (key && id && tags.some(tag => tag === `option:${key}:${id}` || tag === `option:${key}:roll:${id}:${id}`)) selected.push(rule);
      else if (rule.trigger.activation === 'automatic' && rule.trigger.on === 'any' && rule.condition === undefined) automatic.push(rule);
    }
  }
  const advantageDie = rollVotes(selected).advantageDie;
  const disadvantageDie = rollVotes(automatic).disadvantageDie;
  return { ...advantageDie && { advantageDie }, ...disadvantageDie && { disadvantageDie } };
}

/** What posting a request's repeats did: whether any is in chat, and v1's message when one could not be sent. */
interface RepeatPosts { posted: boolean; unsent?: string }

/**
 * A commit that first posts the repeats the request's after-roll runs folded (`dualityDice repeat`, v1 `reroll`), in order, and
 * commits the runs (with their per-roll claims) only after them (task F1b): nothing host-bound comes before a visible roll. A
 * repeat that could not be sent commits nothing; a commit the host rejects after a repeat was posted leaves the repeat in chat
 * with the "roll was sent" notice (`rollSent`). The repeats' own automatic triggers wait for the commit. `posts` records the outcome.
 */
/** The title of a roll a rule reposts (a repeat): its required `texts.roll` (a reposting rule always has one). */
const repeatTitle = (source: RuntimeSource, rule: Rule, labels: SurfaceLabels): string =>
  ruleRollTitle(source, rule, labels) ?? ruleText(rule, 'roll');

function commitAfterRepeats(c: CharacterSheet, opts: V2SheetOptions, posted: PostedRoll, title: (run: V2CommitRun) => string,
  posts: RepeatPosts): V2Commit {
  const commit = opts.commit ?? unavailableCommit;
  return async request => {
    const repeats = request.runs.flatMap(run => run.folded.filter(isRepeat).map(op => ({ run, op })));
    if (!repeats.length) return commit(request);
    let release!: () => void;
    opts.holdRollTriggers?.(new Promise<void>(resolve => { release = resolve; }));
    try {
      for (const { run, op } of repeats) {
        const sent = await opts.repeatRoll?.(posted.message, { title: title(run), source: run.source.name, die: op.die === 'hope' ? 'hope' : 'duality',
          advantage: op.withAdvantage === true, disadvantage: op.withDisadvantage === true, ...repeatDice(c, posted.message) });
        if (!sent) { posts.unsent = sharedText('v2sheet.rerollNotSent'); return false; }
        posts.posted = true;
      }
      return await commit({ ...request, rollSent: true });
    } finally {
      release();
    }
  };
}

/**
 * The rolls an after-roll rule posts itself (task G2c: v1's chat follow-up damage, host-rolled damage and chat rolls). Its damage
 * dialog is titled by the rule and enforces the rule's cost and blocker while open, and it sends the roll first: the run then goes
 * on and commits (with its per-roll claims) after the send. Chat rolls are posted when the run completes, right before its commit,
 * so a run cancelled or failing before then posts none. Either is the first thing of the run in chat, so nothing host-bound comes
 * before it; `posts.posted` records that a roll is in chat, and the commit is then marked `rollSent`.
 */
function afterRollRolls(c: CharacterSheet, opts: V2SheetOptions, posted: PostedRoll, source: RuntimeSource, rule: Rule, text: string,
  posts: RepeatPosts): { interactions: Interactions; commit: (inner: V2Commit) => V2Commit; done(): void } {
  const label = ruleText(rule, 'label');
  const rollSource = v2RollSource(c, source);
  const event = { roll: posted.roll };
  const amounts = new Map<string, number>();
  const pending: DamagePending = { check: async () => {
    const current = sheetSources(c).sources;
    const now = current.find(item => item.key === source.key);
    const latest = now?.automation.rules.find(item => item.id === rule.id);
    if (!now || !latest) return { cost: [], blocker: `${text} changed and cannot be used on this roll.` };
    const ctx = context(c, opts, current);
    const lets: Step[] = [...amounts].map(([as, value]) => ({ type: 'let', as, value }));
    return { cost: await ruleCost(ctx, now, latest, event, lets), blocker: await ruleBlocker(ctx, now, latest, event) };
  } };
  const provided = interactionsFor(opts, text, ruleRollTitle(source, rule, sourceLabels(c, source)), rollSource, label, pending);
  const chatRolls: ChatRollRequest[] = [];
  let settle!: () => void;
  const settled = new Promise<void>(resolve => { settle = resolve; });
  let holding = false;
  /** The automatic triggers of the rule's own rolls wait until its run committed (or ended). */
  const hold = () => {
    if (holding) return;
    holding = true;
    opts.holdRollTriggers?.(settled);
  };
  const interactions: Interactions = { ...provided, ...provided.requestAmount && { requestAmount: async request => {
    const answer = await provided.requestAmount!(request);
    if (typeof answer === 'number' && request.as) amounts.set(request.as, answer);
    return answer;
  } }, ...(opts.performChatRoll || opts.interactions) && provided.requestChatRoll && { requestChatRoll: request => {
    const blocked = opts.rollBlocker?.();
    if (blocked) { opts.onLog?.(blocked); return CANCELLED; }
    chatRolls.push(request);
    return true;
  } }, ...provided.requestDamage && { requestDamage: (request, nested) => new Promise((resolve, reject) => {
    let sent = false;
    pending.nested = nested;
    hold();
    pending.sent = () => {
      if (sent) return;
      sent = true;
      posts.posted = true;
      resolve(true);
    };
    // The weapon damage of an attack goes to the attack's recipient, as v1's host posted Glancing Blow damage (putRecipient).
    const recipient = request.weapon !== undefined && posted.message.toId ? { recipient: posted.message.toId } : {};
    Promise.resolve(provided.requestDamage!({ ...request, ...recipient }, nested)).then(answer => { if (!sent) resolve(answer); },
      error => { if (!sent) reject(error); });
  }) } };
  const commit = (inner: V2Commit): V2Commit => async request => {
    for (const roll of chatRolls.splice(0)) {
      hold();
      // The roller reports an unsent roll itself; nothing of the run is committed then.
      const sent = opts.interactions ? await provided.requestChatRoll!(roll) === true
        : await opts.performChatRoll!(roll, rollSource, label, false);
      if (!sent) { chatRolls.length = 0; return false; }
      posts.posted = true;
    }
    return await inner(posts.posted ? { ...request, rollSent: true } : request);
  };
  return { interactions, commit, done: () => { chatRolls.length = 0; settle(); } };
}

/** An after-roll control for a roll's chat card, in its section. */
export interface V2ChatAction {
  section: RollRuleView['section'];
  element: HTMLElement;
}

const REMEMBERED = 500;
/** Applied after-roll runs by roll/source/rule, and rolls whose automatic triggers ran. Client-local. */
const claimed = new Set<string>();
const running = new Set<string>();
const automaticRolls = new Set<string>();
const manualActions = new Map<string, V2ChatAction>();
const remember = (set: Set<string>, key: string) => {
  set.add(key);
  if (set.size > REMEMBERED) set.delete(set.values().next().value!);
};
const claimKey = (posted: PostedRoll, view: Pick<RollRuleView, 'source' | 'rule'>) => `${posted.key}:${view.source.key}:${view.rule.id}`;

/**
 * The per-roll claims a rule takes when it is applied (G2b), as the host records them in the roll's `featureUses`: its own claim
 * unless the trigger is `repeatable`, and its claim group (of the source, or of the character with `groupScope: "actor"`).
 */
export function ruleClaims(actor: string, view: Pick<RollRuleView, 'source' | 'rule'>): string[] {
  const trigger = view.rule.trigger;
  if (trigger.type !== 'roll') return [];
  return [...trigger.repeatable ? [] : [`${actor}:v2:${view.source.key}:${view.rule.id}`],
    ...trigger.group === undefined ? [] : [trigger.groupScope === 'actor' ? `${actor}:v2:group:${trigger.group}`
      : `${actor}:v2:${view.source.key}:group:${trigger.group}`]];
}

/** Whether a rule's claim on this roll is taken: by the host (the roll's `featureUses`, also after a reconnect) or by this client. */
function isClaimed(opts: V2SheetOptions, posted: PostedRoll, view: Pick<RollRuleView, 'source' | 'rule'>): boolean {
  const uses = posted.message.featureUses ?? [];
  return ruleClaims(opts.actorId ?? 'self', view).some(claim => uses.includes(claim) || claimed.has(`${posted.key}|${claim}`));
}

function rememberClaims(opts: V2SheetOptions, posted: PostedRoll, view: Pick<RollRuleView, 'source' | 'rule'>): void {
  for (const claim of ruleClaims(opts.actorId ?? 'self', view)) remember(claimed, `${posted.key}|${claim}`);
}

/** Releases claims this sheet took for a rule that then posted and applied nothing, so it can be used again. */
function forgetClaims(opts: V2SheetOptions, posted: PostedRoll, view: Pick<RollRuleView, 'source' | 'rule'>): void {
  for (const claim of ruleClaims(opts.actorId ?? 'self', view)) claimed.delete(`${posted.key}|${claim}`);
}

/**
 * Unclaimed after-roll rules of this sheet that react to the roll: `self` rules on the sheet's own roll, `ally` rules on another
 * character's roll and `any` rules on both (`rollMatches` compares the roller with this sheet's actor).
 */
async function triggerViews(c: CharacterSheet, opts: V2SheetOptions, posted: PostedRoll): Promise<RollRuleView[]> {
  const sources = sheetSources(c).sources;
  if (!sources.length || opts.readOnly?.()) return [];
  const views = await rollTriggerViews(context(c, opts, sources), sources, posted.roll, posted.meta, source => sourceLabels(c, source));
  // A trigger this sheet is still running keeps its control (its claims are taken locally at the click).
  return views.filter(view => !isClaimed(opts, posted, view) || running.has(claimKey(posted, view)));
}

/**
 * Task F4: the v2 roll reward bonuses of this sheet that apply to its own posted roll (`rollRewardBonus`). The roll reward claim
 * adds their amounts and names their rules, so the roll keeps one claim.
 */
export function v2RollRewardBonus(c: CharacterSheet, opts: V2SheetOptions, posted: PostedRoll): RollRewardBonus {
  const sources = sheetSources(c).sources;
  if (!sources.length) return { hope: 0, stress: 0, rules: [] };
  return rollRewardBonus(context(c, opts, sources), sources, posted.roll, posted.meta);
}

/**
 * Buttons for the optional after-roll triggers of a roll in chat: the sheet's own roll (`self` and `any` rules) or another
 * character's roll (`ally` and `any` rules, G2b). Changes of the posted roll go through the single commit call with the roll they
 * change, for the host to apply and claim; a repeat of the roll is posted before that commit (task F1b). A clicked button takes the
 * rule's claims on that roll on this sheet at once (released when nothing was posted or applied) and is removed once used, unless
 * its trigger is repeatable; a claim the host recorded (also before a reconnect) hides the button.
 */
export async function v2RollTriggers(c: CharacterSheet, opts: V2SheetOptions, posted: PostedRoll): Promise<V2ChatAction[]> {
  // Task I8: an alternative roll reward (`rollReward {instead}`) is offered while the roll's one reward claim is open: a Hope (or
  // non-critical) result of a duality roll that is not a reaction, whose reward nobody claimed yet. A critical is excluded because
  // the host's `claimInstead` refuses it (v1's alternative rewards never applied to a critical either).
  const claimable = posted.message.rewardClaimed === false && posted.roll.hasDuality && !posted.roll.tags.includes('reaction')
    && !posted.roll.critical && posted.roll.outcome === 'hope';
  const views = (await triggerViews(c, opts, posted)).filter(view => view.activation !== 'automatic'
    && (claimable || !isInsteadRewardRule(view.rule)));
  return views.map(view => {
    const key = claimKey(posted, view);
    const existing = manualActions.get(key);
    if (existing) return existing;
    const wrapper = el('span', { class: 'row' });
    const message = inlineMessage('');
    message.hidden = true;
    const show = (text: string) => { message.textContent = text; message.hidden = !text; };
    const button = rollTriggerButton(view, async () => {
      // A click while this trigger runs does nothing (its own claims are taken locally, which must not hide it).
      if (running.has(key)) return;
      show('');
      if (isClaimed(opts, posted, view)) { wrapper.remove(); return; }
      running.add(key);
      // Taken on this sheet at the click, so a second click (or another rule of its claim group) cannot use it again while the
      // repeat is posted and the claim commits; released again when nothing was posted or applied.
      rememberClaims(opts, posted, view);
      const posts: RepeatPosts = { posted: false };
      let applied = false;
      let rolls: ReturnType<typeof afterRollRolls> | undefined;
      try {
        // Commits still in flight for rolls this sheet sent (a requesting run's prefix and rest) settle first, as for the
        // automatic triggers, so the batch builds on the committed sheet; the button stays busy meanwhile.
        await opts.rollTriggersReady?.();
        const current = sheetSources(c).sources;
        const source = current.find(item => item.key === view.source.key);
        const rule = source?.automation.rules.find(item => item.id === view.rule.id);
        if (!source || !rule) { show(`${view.text} changed and cannot be used on this roll.`); return; }
        const labels = sourceLabels(c, source);
        rolls = afterRollRolls(c, opts, posted, source, rule, view.text, posts);
        // A rule whose own roll is its record (presentation.noReport, v1's follow-up damage) reports nothing.
        const silent = rule.presentation?.noReport === true;
        const outcome = await runAndCommit(context(c, opts, current, rolls.interactions),
          current, source, rule, labels, rolls.commit(commitAfterRepeats(c, opts, posted, () => repeatTitle(source, rule, labels), posts)),
          { event: { roll: posted.roll }, phase: 'after',
            roll: posted.ref, confirm: text => confirmDialog(text, view.text),
            check: result => postedRollChange(result.operations, view.text) ?? repeatBlocker(opts, result.operations, view.text, posted),
            reports: run => silent ? [] : [chatReport(c, run.report, v2RollSource(c, source), { source, rule, maxClaims: run.result.inviteMaxClaims })] });
        applied = outcome.status === 'applied';
        if (outcome.status === 'applied') {
          if (ruleClaims(opts.actorId ?? 'self', view).length) wrapper.remove();
          if (!silent) logReport(c, opts, outcome.request.runs[0].report, v2RollSource(c, source), outcome.request);
        } else if (outcome.status === 'failed' || outcome.status === 'skipped' || outcome.status === 'blocked') show(outcome.message);
        else if (outcome.status === 'notApplied' && posts.unsent) await noticeDialog(posts.unsent, view.text);
        // A repeat in chat whose commit the host rejected was explained by the commit callback ("The roll was sent, ...").
        else if (outcome.status === 'notApplied' && !posts.posted) show(sharedText('v2sheet.notApplied', { label: view.text }));
        else if (outcome.status === 'cancelled' && posts.posted) await noticeDialog(sharedText('v2sheet.stoppedAfterPost', { label: view.text }), view.text);
        if (posts.posted && ruleClaims(opts.actorId ?? 'self', view).length) wrapper.remove();
      } catch (error) {
        // A failure after this rule's damage or chat roll was posted leaves that roll in chat, which the player must know.
        if (!posts.posted) throw error;
        await noticeDialog(sharedText('v2sheet.couldNotUseAfter', { label: view.text, problem: (error as Error).message, after: sharedText('v2sheet.rollPosted') }), view.text);
      } finally {
        rolls?.done();
        if (!applied && !posts.posted) forgetClaims(opts, posted, view);
        running.delete(key);
      }
    });
    // The source hover every v1 chat action button has (the rule's source card or feature).
    wrapper.append(actionPreview(button, v2RollSource(c, view.source)), message);
    const action = { section: view.section, element: wrapper };
    manualActions.set(key, action);
    if (manualActions.size > REMEMBERED) manualActions.delete(manualActions.keys().next().value!);
    return action;
  });
}

/**
 * Runs the automatic `self` after-roll triggers of the sheet's own roll once per roll, in sheet order on chained
 * state, and commits their state changes in one request. Runs that would change the posted roll, or fail, are
 * left out and reported in one notice.
 */
export async function v2AutomaticRollTriggers(c: CharacterSheet, opts: V2SheetOptions, posted: PostedRoll,
  /** Rebuilds the posted roll from its updated message (with the sheet's saved request), for the rules that run after a change. */
  rebuild?: (m: RollMessage) => PostedRoll | undefined): Promise<void> {
  if (automaticRolls.has(posted.key)) return;
  remember(automaticRolls, posted.key);
  const problems: string[] = [];
  try {
    // Task G2e: rules that change the posted roll (an extra Duality die, rerolls, dice edits, an outcome) apply first, and the other
    // rules see the roll as the host changed it, as v1's host applies its roll changes before anything reads the outcome. The wait
    // for the changed roll comes after the roll is in chat.
    const done = new Set<string>();
    const taken = new Set<string>();
    const first = await automaticPass(c, opts, posted, problems, done, taken, 'changes');
    if (!first.committed) {
      if (!first.ran) await automaticPass(c, opts, posted, problems, done, taken, 'all');
      return;
    }
    const updated = first.updated ? await first.updated : undefined;
    const next = updated ? rebuild?.(updated) ?? postedRoll(c, updated) : undefined;
    // Without a roll update (no host connection to report it), the remaining rules read the roll as it was posted.
    await automaticPass(c, opts, next ?? posted, problems, done, taken, 'all');
  } catch (error) {
    problems.push(sharedText('v2sheet.unavailable.rollTriggers', { problem: (error as Error).message }));
  } finally {
    if (problems.length) await noticeDialog(problems.join(sharedJoin('v2sheet.problemsJoin')), sharedText('v2sheet.rollTriggersTitle'));
  }
}

/**
 * One commit of automatic after-roll rules of a roll: with `changes`, only the rules whose runs change the posted roll; with `all`,
 * every rule not run yet (`done`). Rules run in sheet order on chained state. `updated` resolves with the roll's message after the
 * host's next update of it (armed before the commit), when the sheet can observe it.
 */
async function automaticPass(c: CharacterSheet, opts: V2SheetOptions, posted: PostedRoll, problems: string[], done: Set<string>,
  taken: Set<string>, mode: 'changes' | 'all'): Promise<{ ran: boolean; committed: boolean; updated?: Promise<RollMessage | undefined> }> {
  {
    const views = (await triggerViews(c, opts, posted)).filter(view => view.activation === 'automatic' && !done.has(claimKey(posted, view)));
    if (!views.length) return { ran: false, committed: false };
    const sources = sheetSources(c).sources;
    const event = { roll: posted.roll };
    const runs: V2CommitRun[] = [];
    const ran: RollRuleView[] = [];
    let state: WorkflowState | undefined;
    for (const view of views) {
      const source = sources.find(item => item.key === view.source.key);
      const rule = source?.automation.rules.find(item => item.id === view.rule.id);
      // A rule whose claim group an earlier automatic rule of this roll took no longer applies (one claim per group).
      const claims = ruleClaims(opts.actorId ?? 'self', view);
      if (!source || !rule || view.blocker || isClaimed(opts, posted, view) || claims.some(claim => taken.has(claim))) continue;
      const labels = sourceLabels(c, source);
      const ctx = context(c, opts, sources, interactionsFor(opts, view.text, ruleRollTitle(source, rule, labels), v2RollSource(c, source)));
      if (state) ctx.state = state;
      const result = await runRule(ctx, source, rule.id, event);
      // The first pass keeps only runs that change the posted roll; every other rule waits for the changed roll.
      // Every change of the posted roll goes in this first batch (one batch per roll reference, G2a).
      if (mode === 'changes' && (result.status !== 'completed' || !result.operations.some(op => isPostedRollChange(op)))) continue;
      done.add(claimKey(posted, view));
      if (result.status === 'cancelled' || result.status === 'skipped') continue;
      if (result.status === 'failed') { problems.push(sharedText('v2sheet.couldNotUse', { label: view.text, problem: result.diagnostics[0]?.message ?? sharedText('v2sheet.unknownError') })); continue; }
      // A repeatable rule takes no claim, so a run that staged nothing has nothing to commit or report (task G2e: an option's
      // expend check whose die did not show the face).
      if (!result.operations.length && rule.trigger.type === 'roll' && rule.trigger.repeatable) continue;
      const blocker = postedRollChange(result.operations, view.text) ?? repeatBlocker(opts, result.operations, view.text);
      if (blocker) { problems.push(blocker); continue; }
      runs.push(commitRun(ctx, source, rule, result, labels, { label: view.text, event, phase: 'after', roll: posted.ref }));
      claims.forEach(claim => taken.add(claim));
      ran.push(view);
      state = result.state;
    }
    // Only a change of the roll's dice or outcome makes the other rules wait; flat modifiers change only the total, so without
    // one every rule commits together on the posted roll, as before.
    if (mode === 'changes' && !runs.some(run => run.result.operations.some(op => isPostedRollChange(op) && op.type !== 'rollModifier'))) {
      for (const view of ran) {
        done.delete(claimKey(posted, view));
        ruleClaims(opts.actorId ?? 'self', view).forEach(claim => taken.delete(claim));
      }
      return { ran: false, committed: false };
    }
    if (!runs.length) return { ran: false, committed: false };
    // A rule without a report (presentation.noReport, v1's silent host-applied spell success steps) posts none.
    const reported = runs.filter(run => !run.source.automation.rules.find(item => item.id === run.rule)?.presentation?.noReport);
    const request: V2CommitRequest = { actor: context(c, opts, sources).actor, sources, label: runs.map(run => run.label).join(', '), runs,
      reports: reported.map(run => chatReport(c, run.report, v2RollSource(c, run.source),
        { source: run.source, rule: run.source.automation.rules.find(item => item.id === run.rule), maxClaims: run.result.inviteMaxClaims })) };
    // Armed before the commit: the host broadcasts the changed roll before it answers the commit.
    const updated = mode === 'changes' ? opts.rollUpdated?.(posted.message) : undefined;
    // Taken on this sheet before the repeats are posted; released when nothing was posted or applied.
    for (const view of ran) rememberClaims(opts, posted, view);
    const posts: RepeatPosts = { posted: false };
    const title = (run: V2CommitRun) => {
      const rule = run.source.automation.rules.find(item => item.id === run.rule);
      return rule ? repeatTitle(run.source, rule, sourceLabels(c, run.source)) : run.label;
    };
    let committed = false;
    try {
      committed = !needsCommit(request) || await commitAfterRepeats(c, opts, posted, title, posts)(request);
    } finally {
      // Nothing applied and no repeat in chat (a false or thrown commit): the claims are released again.
      if (!committed && !posts.posted) for (const view of ran) forgetClaims(opts, posted, view);
    }
    if (!committed) {
      if (posts.unsent) problems.push(posts.unsent);
      return { ran: true, committed: false };
    }
    for (const run of reported) logReport(c, opts, run.report, v2RollSource(c, run.source), request);
    return { ran: true, committed: true, ...updated && { updated } };
  }
}
