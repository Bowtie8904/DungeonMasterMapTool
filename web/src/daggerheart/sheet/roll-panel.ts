// The roll options of a roll dialog: the rows of a roll's before-roll rules, their preview, costs and blockers, and
// staging and committing the selected options once the roll was sent.
import { walkSteps } from '../../automation/step-tree';
import { confirmDialog, noticeDialog } from '../../dialogs';
import { el } from '../../core/dom';
import type { RollContribution, UsedRollOption } from '../../protocol';
import { usedOption, usedOptionCosts } from '../automation/used-options';
import { sheetSources } from '../automation/dispatch';
import type { JsonValue } from '../../automation/evaluate';
import { unavailableCommit } from '../automation/interactions';
import { collectPassive, cryptoDice, poolDeclarations, replayDice, type RolledDice, resolvePool, runRule, type Interactions, type NestedRuns, type RuntimeContext, type RuntimeSource, type WorkflowState } from '../../automation/runtime';
import { commitRun, emptyBeforeRollFold, foldBeforeRoll, needsCommit, passiveDamagePools, passiveDamageTypeChoice, rollModifierParts, rollModifierValues, outgoingDamageSettings, probe, resourceViews, ruleAppliedLabel, rollOptionViews, rollPreview, rollVotes, ruleCost, ruleRollTitle, type BeforeRollFold, type CostPart, type OutgoingDamageSetting, type RollRuleView, type RollVotes, type SurfaceLabels, type CommitRequest, type CommitRun } from '../automation/surfaces';
import { type Rule, type Step } from '../../automation/schema';
import { NESTED_OPTION_TABLE } from '../../automation/validate';
import { inlineMessage, ROLL_TOGGLE_MAX, rollOptionRow } from '../automation/widgets';
import type { ChoiceControl } from '../../core/choice';
import { gameChoice } from '../game-choice';
import { ruleText } from '../../automation/required-texts';
import { sharedText } from '../text-catalog';
import { sourceInstances } from '../automation-state';
import type { CharacterSheet } from '../data';
import { rollOptionSourceIndex, type ExperienceCost, type ExtraDamagePool } from '../engine';
import { sheetRollEvent, type SheetRollInput } from '../sheet-roll-event';
import { interactionsFor, runtimeContext, sourceLabels, contributionOptionTag, automationRollSource, type AutomationSheetOptions } from './automation-context';

export interface RollPanel {
  /** Option rows, appended to the roll dialog's option fieldset. */
  element: HTMLElement;
  /** Settles once the rows are rendered. */
  ready: Promise<void>;
  /** Number of rendered rows, including an error row. Hidden rules have no row. */
  count(): number;
  /** Advantage suggestion of the selected options and the hidden rules that apply. */
  votes(): RollVotes;
  blocker(groups?: readonly string[]): string | undefined;
  preview(): { value: number; dice: string[]; parts: RollContribution[]; records: ModifierPart[] };
  costs(): CostPart[];
  offersExperience(): boolean;
  experiences(): ExperienceReplacement[];
  refunds(): ExperienceRefund[];
  /** The trait the selected options make the roll use instead of its own (`rollTrait`); the first selected option wins. */
  rollTrait(): { trait: string; rank: number } | undefined;
  /** `outgoingDamage` settings of the selected options: applied to a damage roll, or carried from an attack to its damage. */
  outgoing(): OutgoingDamageSetting[];
  /** Refills the Damage die controls of options that maximize a die with the dice of the damage expression being built. */
  refreshMaximizable(dice: ReadonlyArray<{ index: number; sides: number }>): void;
  /** Extra damage pools of passive `damageRules` for a damage roll; empty for other rolls. */
  damagePools(): ExtraDamagePool[];
  /** True when an active passive `damageRules typeChoice` offers the physical/magic damage type choice. */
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
  stage(): Promise<RollStage | string>;
  /**
   * Commits every run of a stage in one request, and only when it has state changes. Resolves null once applied, `""`
   * when the commit callback did not apply it (and told the player), and otherwise the problem to show; a failed or
   * declined commit applies nothing. Inside a requested roll the runs join the requesting workflow instead, which
   * commits them with its own changes.
   *
   * The roll owner calls it only after the roll was sent: nothing host-bound comes
   * before the roll, so a commit the host rejects leaves the roll in chat, unpaid.
   */
  commit(stage: RollStage): Promise<string | null>;
  /**
   * Holds the automatic after-roll triggers of the roll about to be sent until `until` settles. The roll owner calls it right
   * before the send, with the stage's commit to come, so the triggers start from the committed sheet.
   */
  holdTriggers(until: Promise<unknown>): void;
  /** True when a stage would join a requesting workflow that waits for this roll (a local step, no host round trip). */
  joins(): boolean;
  /**
   * Runs the stage's post-send options (those that roll a table) once the roll was sent, and commits them
   * (or joins the requesting workflow). Their table faces are the ones staging drew, so nothing is revealed before the
   * send and a retry never rolls again. A declined or failed commit can be retried with the same result. Resolves once
   * settled; problems are shown to the player, since the roll is already in chat.
   */
  afterSend(stage: RollStage): Promise<void>;
}

export interface ExperienceReplacement extends ExperienceCost { source: string; rule: string }
export interface ExperienceRefund { source: RuntimeSource; dice: string; min: number }
export interface ModifierPart { source: RuntimeSource; rule: string; contribution: RollContribution; dice: string[] }
export interface SelectedOption { source: RuntimeSource; rule: string; optionId: string; ownUses: boolean }

/** Staged before-roll runs and the roll changes they fold into the outgoing roll. */
export interface RollStage {
  /** Difficulty, advantage and Duality-die changes of every run. */
  fold: BeforeRollFold;
  /** Roll modifier contributions in run order, with their chat roll sources. */
  parts: RollContribution[];
  /** Concrete modifier values for the combined roll expression. */
  modifier: { value: number; merged: ModifierPart[]; separate: RollContribution[] };
  experiences: ExperienceReplacement[];
  options: SelectedOption[];
  /** The options to list on the roll's card (shown rows, in selection order): name, what they cost, and their source. */
  used: UsedRollOption[];
  /** Linked damage of the staged options (`outgoingDamage.linkedDamage`), carried by a duality roll as its `linkedDamage:N` tag. */
  linkedDamage?: number;
  /**
   * The sheet key (`card:<name>`, a borrowed `card:Copycat/<name>`) of the first staged option that added linked damage, carried as
   * the roll's `linkedDamageSource:<key>` tag so the damage roll names that source.
   */
  linkedDamageSource?: string;
  /**
   * The largest `outgoingDamage.rerollBelow` of the staged options, which a weapon damage roll carries as
   * `damageRules.rerollBelow`.
   */
  rerollBelow?: number;
  /** The shown name of the option whose `rerollBelow` is the largest, which labels the host's reroll note. */
  rerollBelowLabel?: string;
  /** One run per applied rule, before the send. */
  request: CommitRequest;
  /** Selected options that roll a table: run after a successful send (`afterSend`), in selection order. */
  postSend: PostSendOption[];
  /** The pre-payment roll snapshot the options' modifiers read. */
  rollSnapshot: WorkflowState;
}

/**
 * A selected option that runs after the send, with the inline answers it was staged with. `split`: only its steps from the
 * table onward run after the send (the steps before were committed with the stage), seeing `results` that those bound.
 */
export interface PostSendOption { source: string; rule: string; text: string; amount?: { binding: string; value: number }; choices: [string, string][];
  split?: boolean; results?: Record<string, JsonValue> }

/** Options that roll a table run (from the table onward) after the send, so a table is rolled only once the roll was sent. */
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
 * Roll options for a roll about to be made, or undefined when the sheet has no automation sources. `nested` is the workflow that
 * requested the roll: options are previewed and staged from its staged state and join it instead of committing separately.
 */
export function buildRollPanel(c: CharacterSheet, opts: AutomationSheetOptions, input: SheetRollInput, nested?: NestedRuns): RollPanel | undefined {
  if (!sheetSources(c).sources.length) return undefined;
  /**
   * A context on the state the options start from: the requesting workflow's staged state while it waits for this roll, otherwise
   * the sheet's (a damage dialog's workflow commits before the roll is posted, so its post-send options start from the sheet).
   */
  const context = (sheet: CharacterSheet, options: AutomationSheetOptions, sources: readonly RuntimeSource[], interactions?: Interactions) => {
    const ctx = runtimeContext(sheet, options, sources, interactions);
    if (nested?.pending()) ctx.state = nested.state();
    return ctx;
  };
  const event = sheetRollEvent(c, input);
  const duality = event.roll.kind === 'action' || event.roll.kind === 'reaction';
  const element = el('div', { class: 'v2-roll-options' });
  const rows: { view: RollRuleView; input?: HTMLInputElement; amount?: HTMLInputElement;
    choices?: Map<string, ChoiceControl>; cost?: CostPart[]; maximize?: ChoiceControl;
    preview?: { value: number; dice: string[] }; trait?: string; rank?: number }[] = [];
  const listeners: ((advantage: boolean) => void)[] = [];
  let pools: ExtraDamagePool[] = [];
  let typeChoice = false;
  let refunds: ExperienceRefund[] = [];
  let resourceValues = new Map<string, number>();
  let committed: RollStage | undefined;
  let joined = false;
  /**
   * Dice rolled by staged option runs, per row and in roll order. A table is rolled
   * while staging, so every re-stage in this dialog (a declined or failed commit, a retried send) replays the first faces and a
   * retry can never produce a different outcome.
   */
  const stagedDice = new Map<string, RolledDice[]>();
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
    // Shared pools are character-level: their cost parts name the pool key, whatever source pays them.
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
          ? gameChoice({ label: sharedText('v2sheet.maximizeAria'), options: [], toggleMax: ROLL_TOGGLE_MAX, class: 'choice-compact',
            onChange: () => listeners.forEach(listener => listener(false)) }) : undefined;
        if (maximize) option.row.append(el('div', { class: 'dh-roll-option-control' }, maximize.element));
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
          const rollSource = automationRollSource(c, source);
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
        // A weapon is one unit (its consumeItem removes it).
        const weapon = [...c.activeWeapons, ...c.carriedWeapons].some(entry => entry.instanceId === key);
        if (total.amount > (item?.qty ?? (weapon ? 1 : 0))) return sharedText('blocked.notEnoughItems', { item: total.name });
      }
    }
    return undefined;
  };
  /**
   * Runs one selected option on `state` (or the starting state) with its inline answers. Its dice replay the faces this dialog
   * drew for it first, so a re-stage, a retried send or the post-send run never gets a new result. Resolves the error to show,
   * or "" when the player cancelled.
   */
  const runOption = async (sources: readonly RuntimeSource[], option: PostSendOption, state: WorkflowState | undefined,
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
    const ctx = context(c, opts, sources, interactionsFor(opts, option.text, ruleRollTitle(source, rule, labels), automationRollSource(c, source)));
    ctx.rollSnapshot = rollSnapshot;
    const key = `${source.key}\n${rule.id}\n${part}`;
    const record = stagedDice.get(key) ?? [];
    stagedDice.set(key, record);
    ctx.rollDice = replayDice(record, ctx.rollDice ?? cryptoDice);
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
    preview: () => selected().reduce<{ value: number; dice: string[]; parts: RollContribution[]; records: ModifierPart[] }>((result, row) => {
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
      // The option's tag, when a rule of its source reads it, marks the weapon damage roll and the dice it scales.
      const tag = contributionOptionTag(c, row.view.source, row.view.rule.presentation?.optionId);
      return setting ? [{ ...setting, source: row.view.source.key, rule: row.view.rule.id,
        ...row.maximize && { maximize: Number(row.maximize.value) }, ...tag && { tag } }] : [];
    }),
    refreshMaximizable: dice => {
      for (const { maximize: picker } of rows) {
        if (!picker) continue;
        const previous = picker.value;
        picker.setOptions(dice.map(die => ({ id: String(die.index), label: sharedText('v2sheet.maximizeOption', { number: die.index + 1, sides: die.sides }) })),
          dice.some(die => String(die.index) === previous) ? [previous] : dice.length ? [String(dice[0].index)] : []);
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
      const runs: CommitRun[] = [];
      const parts: RollContribution[] = [];
      const modifier = { value: 0, merged: [] as ModifierPart[], separate: [] as RollContribution[] };
      const experiences: ExperienceReplacement[] = [];
      const options: SelectedOption[] = [];
      const used: UsedRollOption[] = [];
      let linkedDamage: number | undefined;
      let linkedDamageSource: string | undefined;
      let rerollBelow: number | undefined;
      let rerollBelowLabel: string | undefined;
      const selectionProblem = blocker();
      if (selectionProblem) return selectionProblem;
      let state: WorkflowState | undefined;
      const rollSnapshot = context(c, opts, sources).state;
      const postSend: PostSendOption[] = [];
      for (const { view, amount, choices } of selected()) {
        const option: PostSendOption = { source: view.source.key, rule: view.rule.id, text: view.text,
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
          if (operation.type === 'outgoingDamage' && typeof operation.linkedDamage === 'number') {
            linkedDamage = (linkedDamage ?? 0) + operation.linkedDamage;
            linkedDamageSource ??= sourceInstances(c).find(instance => instance.key === source.key)?.legacyKey;
          }
        for (const operation of result.operations)
          if (operation.type === 'outgoingDamage' && typeof operation.rerollBelow === 'number' && operation.rerollBelow > (rerollBelow ?? -1)) {
            rerollBelow = Math.max(rerollBelow ?? 0, operation.rerollBelow);
            // The host's reroll note names the option that set the value (its shown name, `texts.name`).
            rerollBelowLabel = view.name;
          }
        for (const operation of result.operations)
          if (operation.type === 'experienceCost') {
            if (operation.resource !== 'stress' || typeof operation.multiplier !== 'number' || !Number.isFinite(operation.multiplier))
              return sharedText('rollDialog.blocked.experienceReplacementInvalid', { option: view.text });
            experiences.push({ source: source.key, rule: rule.id, resource: operation.resource, multiplier: operation.multiplier });
          }
        // The table part runs again after the send with the same faces.
        if (afterSend) postSend.push({ ...option, split });
        if (!afterSend || split)
          runs.push(commitRun(ctx, source, rule, staged, labels, { label: view.text, event: { roll: event.roll }, phase: 'before' }));
        const rollSource = automationRollSource(c, source);
        if (!view.hidden) used.push(usedOption(view.name || view.text, usedOptionCosts(ctx, source, result.operations), rollSource));
        // The option's own roll tag on its contribution, which the host keeps on the breakdown entry (RollDie.option).
        const optionTag = contributionOptionTag(c, source, rule.presentation?.optionId);
        // A combo or matching-dice option always sends exactly one marked contribution of its own, where the host puts its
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
      // Options post no report of their own: the roll's breakdown is their record.
      return { fold, parts, modifier, experiences, options, used, ...linkedDamage !== undefined && { linkedDamage }, ...linkedDamageSource !== undefined && { linkedDamageSource },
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
        const runs: CommitRun[] = [];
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
        const request: CommitRequest = { actor: context(c, opts, sources).actor, sources, label: title, runs, reports: [] };
        if (!needsCommit(request)) return;
        // Inside a requested roll the workflow still waits for the roll, so the options join it; once it went on they commit
        // on their own, after the send.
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
