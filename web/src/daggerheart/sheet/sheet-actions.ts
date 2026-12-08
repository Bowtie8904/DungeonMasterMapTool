// Sheet actions of automation: the automation rows of the sheet's sources, running an action rule (with its requested
// rolls and damage) and committing it, resource and state edits, watch rules, chat follow-ups, claims of chat benefits,
// Help an Ally and rest-report rerolls. Staged results go to the sheet's commit callback; without one, nothing is applied.
import type { HelpChoice } from '../help-ally';
import { walkSteps } from '../../automation/step-tree';
import { loadAncestryCatalog, readsAncestryCatalog } from '../ancestry-catalog';
import { confirmDialog, noticeDialog } from '../../dialogs';
import { el } from '../../core/dom';
import type { ActionBenefitSourceActor, RollSource } from '../../protocol';
import { CatalogValidationError } from '../../automation/diagnostics';
import { sheetSources } from '../automation/dispatch';
import type { ActorSnapshot } from '../../automation/evaluate';
import { unavailableCommit, type DamagePending, type RollGate } from '../automation/interactions';
import { watchRuns } from '../automation/lifecycle';
import { CANCELLED, collectPassive, type ChatRollRequest, type Interactions, type NestedRuns, type RuntimeSource } from '../../automation/runtime';
import { costText, FOLDED_OPERATIONS, needsCommit, resourceAdjustment, ruleChatButtonText, ruleBlocker, ruleCost, ruleRollTitle, runAndCommit, STATE_FIELD_RULE, stateFieldEdit, type StateFieldView, sourceView, type SheetCommit, type CommitRequest, type CommitRun } from '../automation/surfaces';
import { CATEGORIES, type Automation, type Category, type Rule, type Step } from '../../automation/schema';
import { validateCatalog } from '../../automation/validate';
import { inlineMessage, sourceRow } from '../automation/widgets';
import { formatActionReport } from '../action-summary';
import { fillRuleTexts, ruleText } from '../../automation/required-texts';
import { sharedText } from '../text-catalog';
import { sourceInstances } from '../automation-state';
import type { CharacterSheet } from '../data';
import type { ClaimButton, ClaimMessage, FollowUpButton, RestReportDie, RestReroll } from './sheet-bus';
import { chatReport, interactionsFor, logReport, PREFIX_PAID, PREFIX_PAID_PARTIAL, runtimeContext, silentRun, sourceLabels, automationRollSource, type AutomationSheetOptions } from './automation-context';

/**
 * Sets a resource of a source by hand: one commit of the clamped value, with no chat
 * report. Resolves true once applied; explains any other outcome to the player.
 */
export async function adjustSourceResource(c: CharacterSheet, opts: AutomationSheetOptions, sourceKey: string, id: string, value: number): Promise<boolean> {
  if (opts.readOnly?.()) return false;
  const sources = sheetSources(c).sources;
  const source = sources.find(item => item.key === sourceKey);
  if (!source) { await noticeDialog(sharedText('v2sheet.sourceChanged'), sharedText('v2sheet.resourceTitle')); return false; }
  const run = await resourceAdjustment(runtimeContext(c, opts, sources), source, id, value, sourceLabels(c, source));
  if (run === undefined) return true;
  if (typeof run === 'string') { await noticeDialog(run, source.name); return false; }
  const request: CommitRequest = { actor: runtimeContext(c, opts, sources).actor, sources, label: run.label, runs: [run], reports: [] };
  return !needsCommit(request) || await (opts.commit ?? unavailableCommit)(request);
}

/**
 * Sets a declared state of the source whose automation is `automation`, like a sheet field (the trait choice of a
 * source-granted weapon): one silent `setState` run through the commit path, as a state field edit commits. Resolves undefined once
 * applied, else the message to show.
 */
export async function setSourceState(c: CharacterSheet, opts: AutomationSheetOptions, automation: object, state: string, value: string): Promise<string | undefined> {
  if (opts.readOnly?.()) return undefined;
  const all = sheetSources(c).sources;
  const current = all.find(item => item.automation === automation);
  if (!current) return sharedText('v2sheet.sourceChanged');
  const rule: Rule = { id: STATE_FIELD_RULE, label: current.name, trigger: { type: 'action', visibility: 'chat' }, presentation: { noReport: true },
    steps: [{ type: 'setState', state, value }] };
  fillRuleTexts(rule, { source: current.name });
  const source = { ...current, automation: { ...current.automation, rules: [...current.automation.rules.filter(item => item.id !== STATE_FIELD_RULE), rule] } };
  const sources = all.map(item => item.key === current.key ? source : item);
  const outcome = await runAndCommit(runtimeContext(c, opts, sources), sources, source, rule, sourceLabels(c, current),
    opts.commit ?? unavailableCommit, { reports: () => [] });
  // A commit that applied nothing (notApplied) was already explained by the commit callback.
  return outcome.status === 'failed' || outcome.status === 'blocked' || outcome.status === 'skipped' ? outcome.message : undefined;
}

/**
 * Runs the browser-run watch rules (`watchRuns`) whose edge the sheet's change from `before` (the sheet as it was last
 * saved) to its current state crossed, one at a time on the current sheet without interactions, each committed through the host
 * batch (`opts.commit`) as its own request with its report. A read-only sheet or one without a commit path runs nothing. Problems
 * and runs that fail are logged to the console, as the lifecycle's settling reports its problems.
 */
export async function runWatchRules(c: CharacterSheet, opts: AutomationSheetOptions, before: CharacterSheet): Promise<void> {
  if (opts.readOnly?.() || !opts.commit) return;
  const { runs, problems } = watchRuns(before, c);
  for (const problem of problems) console.warn(`${problem.name}: ${problem.message}`);
  for (const { source, rule } of runs) {
    const sources = sheetSources(c).sources;
    const current = sources.find(item => item.key === source.key) ?? source;
    const all = sources.some(item => item.key === current.key) ? sources : [...sources, current];
    const labels = sourceLabels(c, current);
    const outcome = await runAndCommit(runtimeContext(c, opts, all, {}), all, current, rule, labels, opts.commit,
      { reports: run => [chatReport(c, run.report, automationRollSource(c, current), { source: current, rule, maxClaims: run.result.inviteMaxClaims })] });
    if (outcome.status === 'failed' || outcome.status === 'blocked') console.warn(`${current.name}: ${outcome.message}`);
  }
}

export interface SourceRowView {
  element: HTMLElement;
  /** Settles once the row reflects the current sheet. */
  ready: Promise<void>;
}

/**
 * The sheet row of an automation source. The row fills asynchronously and stays hidden when
 * there is nothing to show. Invalid sources show their problem instead of disappearing.
 */
export function automationSourceRow(c: CharacterSheet, opts: AutomationSheetOptions, input: { automation: unknown; label: string;
  rollSource?: RollSource; register?: (refresh: () => void) => void;
  /** `resources` shows only the resources; `actions` leaves them out of a `resourceLayout: 'card'` source. Default: everything. */
  part?: 'resources' | 'actions';
  /** Called after a resource was set by hand, so the rest of the sheet shows the new value. */
  onAdjusted?: () => void }): SourceRowView | null {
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
    const view = await sourceView(runtimeContext(c, opts, all), source, sourceLabels(c, source));
    if (mine !== generation) return;
    const filled = sourceRow(view, input.label, action => run(action.rule), row,
      input.part ?? (view.resourceLayout === 'card' ? 'actions' : 'all'), editState, opts.commit && !opts.readOnly?.() ? async (resource, value) => {
        if (await adjustSourceResource(c, opts, source.key, resource.id, value)) input.onAdjusted?.();
        await refresh();
      } : undefined);
    if (!filled) row.replaceChildren();
    if (opts.readOnly?.()) row.querySelectorAll<HTMLButtonElement | HTMLInputElement | HTMLSelectElement>('button, input, select').forEach(control => { control.disabled = true; });
    if (!message.hidden) row.append(message);
    row.hidden = !filled && message.hidden;
  };
  const refresh = () => fill().catch((error: Error) => show(sharedText('v2sheet.unavailable.actions', { problem: error.message })));
  // A state field edit commits a one-step setState rule through the same commit path as an action.
  const editState = async (field: StateFieldView, value: number | string | undefined): Promise<string | undefined> => {
    if (opts.readOnly?.()) return undefined;
    const all = sheetSources(c).sources;
    const current = all.find(item => item.key === initial.key);
    if (!current) return `${field.label} changed. Try again.`;
    const edit = stateFieldEdit(current, field, value);
    const sources = all.map(item => item.key === current.key ? edit.source : item);
    // A state-field edit is silent (presentation.noReport): the host batch posts no "Workflow completed" message.
    const outcome = await runAndCommit(runtimeContext(c, opts, sources), sources, edit.source, edit.rule, sourceLabels(c, current),
      opts.commit ?? unavailableCommit, { reports: run => edit.rule.presentation?.noReport ? []
        : [chatReport(c, run.report, automationRollSource(c, current))] });
    await refresh();
    return outcome.status === 'failed' || outcome.status === 'blocked' ? outcome.message : undefined;
  };
  const run = async (rule: Rule): Promise<void> => {
    if (opts.readOnly?.()) return;
    show('');
    // A help rule runs from the core Help an Ally dialog, which picks the ally.
    if (helpStep(rule)) {
      if (opts.helpAlly) opts.helpAlly({ source: initial.key, rule: rule.id });
      else show(sharedText('v2sheet.helpNotHere'));
      return;
    }
    // A death-move action opens the core death-move dialog with its move chosen.
    const death = deathMoveStep(rule);
    if (death) {
      if (opts.deathMove) opts.deathMove(death.move!);
      else show(sharedText('v2sheet.deathMovesNotHere'));
      return;
    }
    const message = await runSourceAction(c, opts, { sourceKey: initial.key, ruleId: rule.id, changed: ruleText(rule, 'label'),
      rowLabel: input.label, ...input.rollSource && { rollSource: input.rollSource } });
    if (message) show(message);
    await refresh();
  };
  input.register?.(() => { void refresh(); });
  return { element: row, ready: refresh() };
}

/**
 * The damage rule a requested attack carried as its weapon (`requestRoll.weapon`). With `weapon` (the roll's
 * `v2weapon:` tag) it is exactly that source instance's rule, if it still has it; without (a roll made before the tag existed) it
 * is the first source named like the weapon whose requested roll names a damage rule.
 */
export function weaponDamageRule(c: CharacterSheet, name: string, weapon?: { source: string; rule: string; effect?: string }): { sourceKey: string; ruleId: string } | undefined {
  const sources = sheetSources(c).sources;
  const names = (rule: Rule) => rule.steps.some(step => step.type === 'requestRoll' && step.weapon !== undefined);
  if (weapon?.effect !== undefined) {
    // The rule of the effect the attack's action applied, run on the applied effect (the newest one that source applied).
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


/**
 * The chat follow-up `ruleId` of the source with instance key `sourceKey`: a chat
 * action rule, offered with its blocker (actionBlocker). Undefined when the source or rule is gone.
 */
export async function followUpButton(c: CharacterSheet, opts: AutomationSheetOptions, sourceKey: string, ruleId: string): Promise<FollowUpButton | undefined> {
  const sources = sheetSources(c).sources;
  const source = sources.find(item => item.key === sourceKey);
  const rule = source?.automation.rules.find(item => item.id === ruleId);
  if (!source || !rule || rule.trigger.type !== 'action' || (rule.trigger.visibility ?? 'sheet') === 'sheet') return undefined;
  const labels = sourceLabels(c, source);
  const blocker = opts.readOnly?.() ? sharedText('blocked.readOnly') : await ruleBlocker(runtimeContext(c, opts, sources), source, rule);
  const rollSource = automationRollSource(c, source);
  const style = rule.presentation?.chatButton;
  return { text: ruleChatButtonText(source, rule, labels), ...blocker && { blocker }, ...rollSource && { rollSource }, ...style && { style },
    run: () => runSourceAction(c, opts, { sourceKey, ruleId, changed: ruleText(rule, 'label'), rowLabel: source.name }) };
}

/**
 * The actions of this character's active sources offered on another character's incoming-damage report (trigger
 * `offer: "allyDamage"`), each titled by its chat button text, disabled by its blocker, and
 * run as from its row.
 */
export async function allyDamageReactionButtons(c: CharacterSheet, opts: AutomationSheetOptions): Promise<Array<FollowUpButton & { key: string }>> {
  const sources = sheetSources(c).sources;
  const out: Array<FollowUpButton & { key: string }> = [];
  for (const source of sources) {
    if (source.inactive) continue;
    for (const rule of source.automation.rules) {
      if (rule.trigger.type !== 'action' || rule.trigger.offer !== 'allyDamage') continue;
      const labels = sourceLabels(c, source);
      const blocker = opts.readOnly?.() ? sharedText('blocked.readOnly') : await ruleBlocker(runtimeContext(c, opts, sources), source, rule);
      const rollSource = automationRollSource(c, source);
      const style = rule.presentation?.chatButton;
      out.push({ key: `${source.key}/${rule.id}`, text: ruleChatButtonText(source, rule, labels), ...blocker && { blocker }, ...rollSource && { rollSource },
        ...style && { style },
        run: () => runSourceAction(c, opts, { sourceKey: source.key, ruleId: rule.id, changed: ruleText(rule, 'label'), rowLabel: source.name }) });
    }
  }
  return out;
}

/**
 * The inviting character of a claim as the report posted it: what a claim rule reads as `event.claim.source`. Only its
 * identity and core tracks are known; every other stat reads as 0, and the host applies the claim's change to its live sheet.
 */
function claimSourceSnapshot(source: ActionBenefitSourceActor): ActorSnapshot {
  const traits = { Agility: 0, Strength: 0, Finesse: 0, Instinct: 0, Presence: 0, Knowledge: 0 };
  return { id: source.id, name: source.name, level: 1, tier: 1, base: { proficiency: 0, spellcast: 0, traits },
    stats: { proficiency: 0, spellcast: 0, evasion: 0, armorScore: 0, majorThreshold: 0, severeThreshold: 0, traits },
    tracks: structuredClone(source.tracks), effects: [] };
}



/**
 * The action a claim opens: the sheet's newest instance of the effect `opens.effect` has the
 * feature `opens.feature` as a nested source; its action rule runs as if its row's button was pressed. A sheet that does not hold
 * it yet (the host's answer is still on its way) is told to open the effect.
 */
async function openClaimed(c: CharacterSheet, opts: AutomationSheetOptions, opens: { effect: string; feature: number; rule: string }): Promise<string> {
  const instance = sourceInstances(c).filter(item => item.kind === 'effect' && (item.effect as { key?: unknown } | undefined)?.key === opens.effect).pop();
  const source = instance && sheetSources(c).sources.find(item => item.key === `${instance.key}/feature:${opens.feature}`);
  const rule = source?.automation.rules.find(item => item.id === opens.rule);
  if (!source || !rule) return sharedText('sheet.action.effectReady', { effect: opens.effect });
  return await runSourceAction(c, opts, { sourceKey: source.key, ruleId: rule.id, changed: ruleText(rule, 'label'), rowLabel: source.name });
}

/**
 * The benefit `optionId` of a chat report, claimed by this sheet's character: the claim rule of the inviting
 * character's source that the report carries (`actionBenefits.sources`), run for this character. The claimant pays and receives
 * it; the commit carries the claim, which the host checks (eligibility, one claim per player, exclusive and `maxClaims`) and records
 * in the same transaction. Undefined when the option is not a claim the report can run.
 */
export async function claimButton(c: CharacterSheet, opts: AutomationSheetOptions, message: ClaimMessage, optionId: string): Promise<ClaimButton | undefined> {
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
  // source never shares a key with this sheet's own sources, and its effects stack per inviting character.
  const withSource = () => [...sheetSources(c).sources, source];
  // The inviting character's tracks as the report posted them, read by a rule as `event.claim.source`.
  const inviter = message.claims.sourceActor;
  const actors = inviter ? { [inviter.id]: claimSourceSnapshot(inviter) } : undefined;
  const event = inviter ? { source: inviter.id } : undefined;
  const blocker = opts.readOnly?.() ? sharedText('blocked.readOnly') : await ruleBlocker(runtimeContext(c, opts, withSource(), undefined, actors), source, rule, event);
  const style = rule.presentation?.chatButton;
  return { ...blocker && { blocker }, ...style && { style }, run: async () => {
    if (opts.readOnly?.()) return { claimed: false, message: sharedText('blocked.readOnly') };
    const sources = withSource();
    const ctx = runtimeContext(c, opts, sources, undefined, actors);
    const commit = opts.commit ?? unavailableCommit;
    const claim = { message: { id: message.id, ts: message.ts }, benefit: option.id };
    // The claim report is titled with the benefit's label; the inviting report's source text (when it carries one) gives it its hover.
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

/** The `deathMove {move}` step of a death-move action (directly in an action rule), if the rule is one. */
export function deathMoveStep(rule: Rule): Extract<Step, { type: 'deathMove' }> | undefined {
  return rule.trigger.type === 'action'
    ? rule.steps.find((step): step is Extract<Step, { type: 'deathMove' }> => step.type === 'deathMove' && step.move !== undefined) : undefined;
}

/** The `helpAlly` step of a help rule (directly in an action rule), if the rule is one. */
export function helpStep(rule: Rule): Extract<Step, { type: 'helpAlly' }> | undefined {
  return rule.trigger.type === 'action' ? rule.steps.find((step): step is Extract<Step, { type: 'helpAlly' }> => step.type === 'helpAlly') : undefined;
}

/**
 * The help rules of the sheet's active sources (action rules with a `helpAlly` step), in sheet order, with their cost and
 * why they cannot run now, for the core Help an Ally dialog.
 */
export async function helpChoices(c: CharacterSheet, opts: AutomationSheetOptions): Promise<HelpChoice[]> {
  const all = sheetSources(c).sources;
  const ctx = runtimeContext(c, opts, all);
  const out: HelpChoice[] = [];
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
 * The largest helper die the sheet's active sources declare (`helpDie` of a passive rule whose condition holds), or 0. The
 * host reads the same declarations when it gives the help.
 */
export async function largestHelpDie(c: CharacterSheet, opts: AutomationSheetOptions): Promise<number> {
  const all = sheetSources(c).sources;
  const sources = all.filter(source => !source.inactive && source.automation.rules.some(rule => rule.trigger.type === 'passive'
    && [...walkSteps(rule.steps)].some(step => step.type === 'helpDie')));
  if (!sources.length) return 0;
  const result = await collectPassive(runtimeContext(c, opts, all), sources);
  return Math.max(0, ...result.operations.flatMap(op => op.type === 'helpDie' && typeof op.die === 'number' ? [op.die] : []));
}

/**
 * Helps the ally `ally` (an Online Play character ID) with the help rule `input`: runs the rule (its costs and uses) and commits
 * it with the ally named on its `helpAlly` operation. The host gives the ally the help effect and posts the Help an Ally announcement,
 * so the commit carries no report of its own. Resolves undefined once applied, else the message to show.
 */
export async function runHelpAlly(c: CharacterSheet, opts: AutomationSheetOptions, input: { source: string; rule: string }, ally: string): Promise<string | undefined> {
  if (opts.readOnly?.()) return sharedText('blocked.readOnly');
  const all = sheetSources(c).sources;
  const source = all.find(item => item.key === input.source);
  const rule = source?.automation.rules.find(item => item.id === input.rule);
  if (!source || !rule || !helpStep(rule)) return sharedText('help.blocked.gone');
  const label = ruleText(rule, 'label');
  const commit = opts.commit ?? unavailableCommit;
  const outcome = await runAndCommit({ ...runtimeContext(c, opts, all), interactions: interactionsFor(opts, label) }, all, source, rule,
    sourceLabels(c, source), request => commit({ ...request, runs: request.runs.map(run => ({ ...run, result: { ...run.result,
      operations: run.result.operations.map(op => op.type === 'helpAlly' ? { ...op, ally } : op) } })) }), { reports: () => [] });
  if (outcome.status === 'applied' || outcome.status === 'cancelled') return undefined;
  // The commit callback already told the player why nothing was applied.
  if (outcome.status === 'notApplied') return sharedText('v2sheet.allyNotHelped');
  return outcome.message;
}



/**
 * The `rest.reported` rules of the sheet's active sources for a die of the rest report `message` (every
 * character holding the source is offered each die of a public short-rest report). A run rolls the die on the sheet and commits it
 * through the batch, its `rerollRestDie` operation naming the report; the host applies the kept value to the report and to the
 * resting character's track (see "Cross-actor rest operations, casts and rerolls" in docs/AUTOMATION_V2_SCHEMA.md).
 */
export async function restRerollButtons(c: CharacterSheet, opts: AutomationSheetOptions, message: { id: string | number; ts: number },
  die: RestReportDie): Promise<RestReroll[]> {
  const all = sheetSources(c).sources.filter(source => !source.inactive);
  const event = { rest: { kind: 'short', die: { index: die.index, expression: die.expression, value: die.value } } };
  const out: RestReroll[] = [];
  for (const source of all) for (const rule of source.automation.rules) {
    if (rule.trigger.type !== 'event' || rule.trigger.event !== 'rest.reported') continue;
    const blocker = opts.readOnly?.() ? sharedText('blocked.readOnly') : await ruleBlocker(runtimeContext(c, opts, all), source, rule, event);
    const style = rule.presentation?.chatButton;
    out.push({ source: source.key, rule: rule.id, name: source.name, ...blocker && { blocker }, ...style && { style }, run: async () => {
      if (opts.readOnly?.()) return sharedText('blocked.readOnly');
      const sources = sheetSources(c).sources;
      const now = sources.find(item => item.key === source.key);
      const latest = now?.automation.rules.find(item => item.id === rule.id);
      if (!now || !latest) return `${source.name} changed. Try again.`;
      const label = ruleText(latest, 'label');
      const rollSource = automationRollSource(c, now);
      const commit = opts.commit ?? unavailableCommit;
      const outcome = await runAndCommit({ ...runtimeContext(c, opts, sources), interactions: interactionsFor(opts, label) }, sources, now, latest,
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

/** A sheet action of a source to run (`runSourceAction`). */
export interface ActionRunInput {
  sourceKey: string;
  ruleId: string;
  /** The rule's name in the "changed" message when the source or rule is gone. */
  changed: string;
  /** Display name of the source's sheet row, used in its chat rolls' breakdowns and as a damage weapon's name. */
  rowLabel: string;
  /** The chat roll source of the run's report, when it differs from the source's own. */
  rollSource?: RollSource;
  /**
   * The attack whose damage this rule rolls (`requestRoll.weapon`): its damage dialog opens as that attack's critical,
   * with its Fear die.
   */
  damage?: { critical: boolean; attackFear?: number };
}

/**
 * Runs a sheet action and commits it (from its source row, or from a chat card's Damage button). Resolves the message to show
 * beside the action, or "" when there is none; failures after a roll was posted are told in a notice instead.
 */
export async function runSourceAction(c: CharacterSheet, opts: AutomationSheetOptions, input: ActionRunInput): Promise<string> {
  {
    const all = sheetSources(c).sources;
    const source = all.find(item => item.key === input.sourceKey);
    const latest = source?.automation.rules.find(item => item.id === input.ruleId);
    if (!source || !latest) return `${input.changed} changed. Try again.`;
    // A help rule needs the ally the Help an Ally dialog picks (`runHelpAlly`).
    if (helpStep(latest)) return sharedText('v2sheet.useHelpDialog');
    // A death-move action is resolved by the core death-move dialog.
    if (deathMoveStep(latest)) return sharedText('v2sheet.useDeathDialog');
    // A rule that reads the ancestry catalog (`replaceAncestry`, `ancestries()`) runs with the served catalog loaded.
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
      const ctx = runtimeContext(c, opts, current);
      // The amount the player selected before the dialog opened scales the cost.
      const lets: Step[] = [...amounts].map(([as, value]) => ({ type: 'let', as, value }));
      return { cost: await ruleCost(ctx, now, rule, undefined, lets), blocker: await ruleBlocker(ctx, now, rule) };
    } };
    const amounts = new Map<string, number>();
    const rollSource = automationRollSource(c, source);
    const provided = interactionsFor(opts, label, ruleRollTitle(source, latest, labels), rollSource, input.rowLabel, pending);
    // Rolls the run asks for are sent first, and nothing host-bound comes before them: the run's costs commit
    // after the send, in the background. A commit the host rejects leaves the roll in chat, unpaid, with a notice.
    const commit = opts.commit ?? unavailableCommit;
    const ctx = runtimeContext(c, opts, all);
    // A requested Duality roll must be posted before the run can go on with its result. Once it was sent (and the roll dialog's
    // options joined), the run's staged prefix (its operations so far) commits while the run goes on; the rest of the run
    // commits when it completes, after that prefix and from its staged state. A later cancel or failure leaves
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
          const run: CommitRun = { source, rule: latest.id, label, before: prefix.state, folded: [], report: { title: label, lines: [] },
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
    const commitRest: SheetCommit = async request => {
      // A prefix the host did not apply was reported with the roll already in chat; the rest is not applied (or posted) on its own.
      if (!await postChatRolls()) return false;
      if (!prefix.count) return commit(rollPosted ? { ...request, rollSent: true } : request);
      const [whole] = request.runs;
      const rest: CommitRun = { ...whole, before: prefix.state,
        result: { ...whole.result, operations: whole.result.operations.slice(prefix.count) } };
      const remainder: CommitRequest = { ...request, runs: [rest], partial: PREFIX_PAID_PARTIAL(), rollSent: true };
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
      // The damage of an attack in chat opens as that attack's critical, with its Fear die (`requestRoll.weapon`).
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
