// After-roll triggers of automation: the chat-card buttons of optional triggers, the automatic triggers of the sheet's
// own rolls, roll reward bonuses, and posting a roll again (`dualityDice repeat`) before the run commits.
import { actionPreview } from '../../chat';
import { confirmDialog, noticeDialog } from '../../dialogs';
import { el } from '../../core/dom';
import type { RollMessage, RollSource, UsedRollOption } from '../../protocol';
import { sheetSources } from '../automation/dispatch';
import { unavailableCommit, type DamagePending } from '../automation/interactions';
import { CANCELLED, cryptoDice, replayDice, runRule, type ChatRollRequest, type RolledDice, type Interactions, type Operation, type RuntimeContext, type RuntimeSource, type WorkflowState } from '../../automation/runtime';
import { commitRun, isPostedRollChange, needsCommit, postedRollChange, rollTriggerViews, rollVotes, ruleBlocker, ruleCost, ruleRollTitle, runAndCommit, rollRewardBonus, type RollRewardBonus, type RollRuleView, type SurfaceLabels, type SheetCommit, type CommitRequest, type CommitRun } from '../automation/surfaces';
import { type Rule, type Step } from '../../automation/schema';
import { isInsteadRewardRule } from '../../automation/validate';
import { walkSteps } from '../../automation/step-tree';
import { inlineMessage, rollTriggerButton } from '../automation/widgets';
import { ruleText } from '../../automation/required-texts';
import { sharedJoin, sharedText } from '../text-catalog';
import { sourceInstances } from '../automation-state';
import type { CharacterSheet } from '../data';
import type { RerollSpec } from '../rollbuttons';
import type { ChatRollAction } from './sheet-bus';
import { usedOption, usedOptionCosts } from '../automation/used-options';
import { chatReport, interactionsFor, logReport, runtimeContext, sourceLabels, automationRollSource, type AutomationSheetOptions } from './automation-context';
import { postedRoll, type PostedRoll } from './posted-roll';
import { claimKey, claimTracker } from './claim-tracker';

const isRepeat = (op: Operation) => op.type === 'dualityDice' && op.operation === 'repeat';

/**
 * A rule that repeats the roll needs the sheet's roll owner to post the new roll. A repeat with advantage or
 * disadvantage of another character's roll needs that character's sheet; this sheet only knows its own.
 */
function repeatBlocker(opts: AutomationSheetOptions, operations: readonly Operation[], label: string, posted?: PostedRoll): string | undefined {
  if (!opts.repeatRoll && operations.some(isRepeat))
    return `${label} posts this roll again, which needs the character's open sheet. Nothing was applied.`;
  return posted && posted.meta.actor !== 'self' && operations.some(op => isRepeat(op) && (op.withAdvantage === true || op.withDisadvantage === true))
    ? sharedText('v2sheet.rerollSheetUnavailable') : undefined;
}

/**
 * Advantage and disadvantage die sizes that sources add to a repeat of `m`: the advantage die of
 * the options selected on the roll (by their `option:` tag) and the disadvantage die of automatic, unconditional before-roll rules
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

/** What posting a request's repeats did: whether any is in chat, and the message to show when one could not be sent. */
interface RepeatPosts { posted: boolean; unsent?: string }

/**
 * A commit that first posts the repeats the request's after-roll runs folded (`dualityDice repeat`), in order, and
 * commits the runs (with their per-roll claims) only after them: nothing host-bound comes before a visible roll. A
 * repeat that could not be sent commits nothing; a commit the host rejects after a repeat was posted leaves the repeat in chat
 * with the "roll was sent" notice (`rollSent`). The repeats' own automatic triggers wait for the commit. `posts` records the outcome.
 */
/** The title of a roll a rule reposts (a repeat): its required `texts.roll` (a reposting rule always has one). */
const repeatTitle = (source: RuntimeSource, rule: Rule, labels: SurfaceLabels): string =>
  ruleRollTitle(source, rule, labels) ?? ruleText(rule, 'roll');

function commitAfterRepeats(c: CharacterSheet, opts: AutomationSheetOptions, posted: PostedRoll, title: (run: CommitRun) => string,
  posts: RepeatPosts): SheetCommit {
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
 * The rolls an after-roll rule posts itself (follow-up damage, host-rolled damage and chat rolls). Its damage
 * dialog is titled by the rule and enforces the rule's cost and blocker while open, and it sends the roll first: the run then goes
 * on and commits (with its per-roll claims) after the send. Chat rolls are posted when the run completes, right before its commit,
 * so a run cancelled or failing before then posts none. Either is the first thing of the run in chat, so nothing host-bound comes
 * before it; `posts.posted` records that a roll is in chat, and the commit is then marked `rollSent`.
 */
function afterRollRolls(c: CharacterSheet, opts: AutomationSheetOptions, posted: PostedRoll, source: RuntimeSource, rule: Rule, text: string,
  posts: RepeatPosts): { interactions: Interactions; commit: (inner: SheetCommit) => SheetCommit; done(): void } {
  const label = ruleText(rule, 'label');
  const rollSource = automationRollSource(c, source);
  const event = { roll: posted.roll };
  const amounts = new Map<string, number>();
  const pending: DamagePending = { check: async () => {
    const current = sheetSources(c).sources;
    const now = current.find(item => item.key === source.key);
    const latest = now?.automation.rules.find(item => item.id === rule.id);
    if (!now || !latest) return { cost: [], blocker: sharedText('rollButtons.trigger.changed', { option: text }) };
    const ctx = runtimeContext(c, opts, current);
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
    // The weapon damage of an attack goes to the attack's recipient.
    const recipient = request.weapon !== undefined && posted.message.toId ? { recipient: posted.message.toId } : {};
    Promise.resolve(provided.requestDamage!({ ...request, ...recipient }, nested)).then(answer => { if (!sent) resolve(answer); },
      error => { if (!sent) reject(error); });
  }) } };
  const commit = (inner: SheetCommit): SheetCommit => async request => {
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


/**
 * Unclaimed after-roll rules of this sheet that react to the roll: `self` rules on the sheet's own roll, `ally` rules on another
 * character's roll and `any` rules on both (`rollMatches` compares the roller with this sheet's actor).
 */
async function triggerViews(c: CharacterSheet, opts: AutomationSheetOptions, posted: PostedRoll): Promise<RollRuleView[]> {
  const sources = sheetSources(c).sources;
  if (!sources.length || opts.readOnly?.()) return [];
  const views = await rollTriggerViews(runtimeContext(c, opts, sources), sources, posted.roll, posted.meta, source => sourceLabels(c, source));
  // A trigger this sheet is still running keeps its control (its claims are taken locally at the click).
  const tracker = claimTracker(opts);
  return views.filter(view => !tracker.isClaimed(posted, view) || tracker.isRunning(claimKey(posted, view)));
}

/**
 * The roll reward bonuses of this sheet that apply to its own posted roll (`rollRewardBonus`). The roll reward claim
 * adds their amounts and names their rules, so the roll keeps one claim.
 */
export function sourceRollRewardBonus(c: CharacterSheet, opts: AutomationSheetOptions, posted: PostedRoll): RollRewardBonus {
  const sources = sheetSources(c).sources;
  if (!sources.length) return { hope: 0, stress: 0, rules: [] };
  return rollRewardBonus(runtimeContext(c, opts, sources), sources, posted.roll, posted.meta);
}

/**
 * Buttons for the optional after-roll triggers of a roll in chat: the sheet's own roll (`self` and `any` rules) or another
 * character's roll (`ally` and `any` rules). Changes of the posted roll go through the single commit call with the roll they
 * change, for the host to apply and claim; a repeat of the roll is posted before that commit. A clicked button takes the
 * rule's claims on that roll on this sheet at once (released when nothing was posted or applied) and is removed once used, unless
 * its trigger is repeatable; a claim the host recorded (also before a reconnect) hides the button.
 */
/** The card's record of an after-roll option used on it: named by its source, except a roll reward taken instead of Hope. */
function afterRollUsed(ctx: RuntimeContext, source: RuntimeSource, rule: Rule, run: CommitRun, rollSource?: RollSource): UsedRollOption[] {
  return isInsteadRewardRule(rule) ? [] : [usedOption(rollSource?.name ?? source.name, usedOptionCosts(ctx, source, run.result.operations), rollSource)];
}

export async function rollTriggerActions(c: CharacterSheet, opts: AutomationSheetOptions, posted: PostedRoll): Promise<ChatRollAction[]> {
  // An alternative roll reward (`rollReward {instead}`) is offered while the roll's one reward claim is open: a Hope (or
  // non-critical) result of a duality roll that is not a reaction, whose reward nobody claimed yet. A critical is excluded because
  // the host's `claimInstead` refuses it.
  const claimable = posted.message.rewardClaimed === false && posted.roll.hasDuality && !posted.roll.tags.includes('reaction')
    && !posted.roll.critical && posted.roll.outcome === 'hope';
  const views = (await triggerViews(c, opts, posted)).filter(view => view.activation !== 'automatic'
    && (claimable || !isInsteadRewardRule(view.rule)));
  const tracker = claimTracker(opts);
  return views.map(view => {
    const key = claimKey(posted, view);
    // A control built for another result of the roll (a Tag Team roll before its team's pick) runs with that result: rebuilt.
    const actionKey = posted.result ? `${key}|${posted.result}` : key;
    const existing = tracker.manualAction(actionKey);
    if (existing) return existing;
    const wrapper = el('span', { class: 'row' });
    const message = inlineMessage('');
    message.hidden = true;
    const show = (text: string) => { message.textContent = text; message.hidden = !text; };
    const button = rollTriggerButton(view, async () => {
      // A click while this trigger runs does nothing (its own claims are taken locally, which must not hide it).
      if (tracker.isRunning(key)) return;
      show('');
      if (tracker.isClaimed(posted, view)) { wrapper.remove(); return; }
      tracker.startRun(key);
      // Taken on this sheet at the click, so a second click (or another rule of its claim group) cannot use it again while the
      // repeat is posted and the claim commits; released again when nothing was posted or applied.
      tracker.take(posted, view);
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
        if (!source || !rule) { show(sharedText('rollButtons.trigger.changed', { option: view.text })); return; }
        const labels = sourceLabels(c, source);
        rolls = afterRollRolls(c, opts, posted, source, rule, view.text, posts);
        // A rule whose own roll is its record (presentation.noReport, such as follow-up damage) reports nothing.
        const silent = rule.presentation?.noReport === true;
        const ctx = runtimeContext(c, opts, current, rolls.interactions);
        const rollSource = automationRollSource(c, source);
        const outcome = await runAndCommit(ctx,
          current, source, rule, labels, rolls.commit(commitAfterRepeats(c, opts, posted, () => repeatTitle(source, rule, labels), posts)),
          { event: { roll: posted.roll }, phase: 'after',
            roll: posted.ref, confirm: text => confirmDialog(text, view.text),
            check: result => postedRollChange(result.operations, view.text) ?? repeatBlocker(opts, result.operations, view.text, posted),
            reports: run => silent || run.report.silent ? [] : [chatReport(c, run.report, rollSource, { source, rule, maxClaims: run.result.inviteMaxClaims })],
            used: run => afterRollUsed(ctx, source, rule, run, rollSource) });
        applied = outcome.status === 'applied';
        if (outcome.status === 'applied') {
          if (tracker.ruleClaims(view).length) wrapper.remove();
          if (!silent) logReport(c, opts, outcome.request.runs[0].report, automationRollSource(c, source), outcome.request);
        } else if (outcome.status === 'failed' || outcome.status === 'skipped' || outcome.status === 'blocked') show(outcome.message);
        else if (outcome.status === 'notApplied' && posts.unsent) await noticeDialog(posts.unsent, view.text);
        // A repeat in chat whose commit the host rejected was explained by the commit callback ("The roll was sent, ...").
        else if (outcome.status === 'notApplied' && !posts.posted) show(sharedText('v2sheet.notApplied', { label: view.text }));
        else if (outcome.status === 'cancelled' && posts.posted) await noticeDialog(sharedText('v2sheet.stoppedAfterPost', { label: view.text }), view.text);
        if (posts.posted && tracker.ruleClaims(view).length) wrapper.remove();
      } catch (error) {
        // A failure after this rule's damage or chat roll was posted leaves that roll in chat, which the player must know.
        if (!posts.posted) throw error;
        await noticeDialog(sharedText('v2sheet.couldNotUseAfter', { label: view.text, problem: (error as Error).message, after: sharedText('v2sheet.rollPosted') }), view.text);
      } finally {
        rolls?.done();
        if (!applied && !posts.posted) tracker.release(posted, view);
        tracker.endRun(key);
      }
    });
    // The source hover of every chat action button (the rule's source card or feature).
    wrapper.append(actionPreview(button, automationRollSource(c, view.source)), message);
    // A rule that rolls damage names its button, which the Tag Team Roll panel offers for the roll's damage.
    const action = { section: view.section, element: wrapper,
      ...[...walkSteps(view.rule.steps)].some(step => step.type === 'requestDamage') && { damage: button } };
    tracker.rememberManualAction(actionKey, action);
    return action;
  });
}

/**
 * Runs the automatic `self` after-roll triggers of the sheet's own roll once per roll, in sheet order on chained
 * state, and commits their state changes in one request. Runs that would change the posted roll, or fail, are
 * left out and reported in one notice.
 */
export async function automaticRollTriggers(c: CharacterSheet, opts: AutomationSheetOptions, posted: PostedRoll,
  /** Rebuilds the posted roll from its updated message (with the sheet's saved request), for the rules that run after a change. */
  rebuild?: (m: RollMessage) => PostedRoll | undefined): Promise<void> {
  if (!claimTracker(opts).startAutomatic(posted)) return;
  const problems: string[] = [];
  try {
    // Rules that change the posted roll (an extra Duality die, rerolls, dice edits, an outcome) apply first, and the other
    // rules see the roll as the host changed it, so nothing reads the outcome before those changes. The wait
    // for the changed roll comes after the roll is in chat.
    const done = new Set<string>();
    const taken = new Set<string>();
    // The dice each rule's run threw, so a rule the first pass ran and left out replays them in the second pass.
    const dice = new Map<string, RolledDice[]>();
    const first = await automaticPass(c, opts, posted, problems, done, taken, dice, 'changes');
    if (!first.committed) {
      if (!first.ran) await automaticPass(c, opts, posted, problems, done, taken, dice, 'all');
      return;
    }
    const updated = first.updated ? await first.updated : undefined;
    const next = updated ? rebuild?.(updated) ?? postedRoll(c, updated) : undefined;
    // Without a roll update (no host connection to report it), the remaining rules read the roll as it was posted.
    await automaticPass(c, opts, next ?? posted, problems, done, taken, dice, 'all');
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
async function automaticPass(c: CharacterSheet, opts: AutomationSheetOptions, posted: PostedRoll, problems: string[], done: Set<string>,
  taken: Set<string>, dice: Map<string, RolledDice[]>, mode: 'changes' | 'all'): Promise<{ ran: boolean; committed: boolean; updated?: Promise<RollMessage | undefined> }> {
  {
    const views = (await triggerViews(c, opts, posted)).filter(view => view.activation === 'automatic' && !done.has(claimKey(posted, view)));
    if (!views.length) return { ran: false, committed: false };
    const tracker = claimTracker(opts);
    const sources = sheetSources(c).sources;
    const event = { roll: posted.roll };
    const runs: CommitRun[] = [];
    const ran: RollRuleView[] = [];
    let state: WorkflowState | undefined;
    for (const view of views) {
      const source = sources.find(item => item.key === view.source.key);
      const rule = source?.automation.rules.find(item => item.id === view.rule.id);
      // A rule whose claim group an earlier automatic rule of this roll took no longer applies (one claim per group).
      const claims = tracker.ruleClaims(view);
      if (!source || !rule || view.blocker || tracker.isClaimed(posted, view) || claims.some(claim => taken.has(claim))) continue;
      const labels = sourceLabels(c, source);
      const ctx = runtimeContext(c, opts, sources, interactionsFor(opts, view.text, ruleRollTitle(source, rule, labels), automationRollSource(c, source)));
      if (state) ctx.state = state;
      const ruleKey = `${source.key}
${rule.id}`;
      const record = dice.get(ruleKey) ?? [];
      dice.set(ruleKey, record);
      ctx.rollDice = replayDice(record, ctx.rollDice ?? cryptoDice);
      const result = await runRule(ctx, source, rule.id, event);
      // The first pass keeps only runs that change the posted roll; every other rule waits for the changed roll.
      // Every change of the posted roll goes in this first batch (one batch per roll reference).
      if (mode === 'changes' && (result.status !== 'completed' || !result.operations.some(op => isPostedRollChange(op)))) continue;
      done.add(claimKey(posted, view));
      if (result.status === 'cancelled' || result.status === 'skipped') continue;
      if (result.status === 'failed') { problems.push(sharedText('v2sheet.couldNotUse', { label: view.text, problem: result.diagnostics[0]?.message ?? sharedText('v2sheet.unknownError') })); continue; }
      // A repeatable rule takes no claim, so a run that staged nothing has nothing to commit or report (an option's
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
    // one every rule commits together on the posted roll.
    if (mode === 'changes' && !runs.some(run => run.result.operations.some(op => isPostedRollChange(op) && op.type !== 'rollModifier'))) {
      for (const view of ran) {
        done.delete(claimKey(posted, view));
        tracker.ruleClaims(view).forEach(claim => taken.delete(claim));
      }
      return { ran: false, committed: false };
    }
    if (!runs.length) return { ran: false, committed: false };
    // A rule without a report (presentation.noReport), or a run whose chat roll is its only record, posts none.
    const reported = runs.filter(run => !run.report.silent && !run.source.automation.rules.find(item => item.id === run.rule)?.presentation?.noReport);
    const request: CommitRequest = { actor: runtimeContext(c, opts, sources).actor, sources, label: runs.map(run => run.label).join(', '), runs,
      reports: reported.map(run => chatReport(c, run.report, automationRollSource(c, run.source),
        { source: run.source, rule: run.source.automation.rules.find(item => item.id === run.rule), maxClaims: run.result.inviteMaxClaims })) };
    // Armed before the commit: the host broadcasts the changed roll before it answers the commit.
    const updated = mode === 'changes' ? opts.rollUpdated?.(posted.message) : undefined;
    // Taken on this sheet before the repeats are posted; released when nothing was posted or applied.
    for (const view of ran) tracker.take(posted, view);
    const posts: RepeatPosts = { posted: false };
    const title = (run: CommitRun) => {
      const rule = run.source.automation.rules.find(item => item.id === run.rule);
      return rule ? repeatTitle(run.source, rule, sourceLabels(c, run.source)) : run.label;
    };
    let committed = false;
    try {
      committed = !needsCommit(request) || await commitAfterRepeats(c, opts, posted, title, posts)(request);
    } finally {
      // Nothing applied and no repeat in chat (a false or thrown commit): the claims are released again.
      if (!committed && !posts.posted) for (const view of ran) tracker.release(posted, view);
    }
    if (!committed) {
      if (posts.unsent) problems.push(posts.unsent);
      return { ran: true, committed: false };
    }
    for (const run of reported) logReport(c, opts, run.report, automationRollSource(c, run.source), request);
    return { ran: true, committed: true, ...updated && { updated } };
  }
}
