// Automation v2 on the live character sheet (backlog task D1). Renders v2 sources beside v1 sources through
// dispatch, builds `event.roll` from the roll dialog, adds v2 roll options to it, rebuilds a posted roll's
// `event.roll` for after-roll triggers on its chat card, and performs rules' requested rolls through the sheet's
// roll dialog. Staged results go to an injected commit callback; the default one shows an in-app notice and
// applies nothing. Changes to a roll already in chat are blocked until the host can apply them.
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Sheet UI surfaces".

import { keptRolls } from '../chat';
import { confirmDialog, noticeDialog } from '../dialogs';
import { el } from '../login';
import type { RollContribution, RollMessage, RollSource } from '../protocol';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import type { RollContextData, RollData, RollDie } from '../automation-v2/evaluate';
import { dialogInteractions, unavailableCommit } from '../automation-v2/interactions';
import { rollEventContext, rollEventData, rollKind, type SelectedWeapon } from '../automation-v2/roll-event';
import { collectPassive, cryptoDie, runRule, type ChatRollRequest, type Interactions, type RollMeta, type RollRequest as V2RollRequest, type RuntimeContext,
  type RuntimeSource, type WorkflowState } from '../automation-v2/runtime';
import { commitRun, emptyBeforeRollFold, FOLDED_OPERATIONS, foldBeforeRoll, needsCommit, passiveDamagePools, postedRollChange, rollModifierParts, rollModifierValues,
  outgoingDamageSettings, resourceViews, ruleAppliedLabel, rollOptionViews, rollPreview, rollTriggerViews, rollVotes, ruleCost, ruleRollTitle, runAndCommit, sourceView,
  type BeforeRollFold, type CostPart, type OutgoingDamageSetting, type RollRuleView,
  type RollVotes, type SurfaceLabels, type V2Commit, type V2CommitRequest, type V2CommitRun } from '../automation-v2/surfaces';
import type { Rule, Step } from '../automation-v2/schema';
import { inlineMessage, rollOptionRow, rollTriggerButton, sourceRow } from '../automation-v2/widgets';
import { formatActionReport } from './action-summary';
import { sourceInstances } from './automation-state';
import { companionWeapon } from './companion';
import { activeCards } from './copycat';
import { canCastDomain } from './druid';
import type { CharacterSheet, TraitName, Weapon } from './data';
import { TRAIT_ORDER } from './data';
import { activeFeatures, activeWeapons, automationSources, featureRollOrigin, rollOptionSourceIndex, traitTotal, weaponWithProfile, type ExperienceCost, type ExtraDamagePool } from './engine';
import { rollSourceFor } from './roll-source';
import type { RollRequest } from './view';

export interface V2SheetOptions {
  /** Posts an action report to the shared chat. */
  onLog?: (text: string, rollSource?: RollSource) => void;
  /** Current GM Fear, read by `gm.fear`. */
  gmFear?: () => number;
  /** Applies staged results. Defaults to an in-app notice that applying is not available yet. */
  commit?: V2Commit;
  /** Interaction providers for a run titled `title`. Defaults to themed in-app dialogs. */
  interactions?: (title: string, rollTitle?: string, rollSource?: RollSource) => Interactions;
  /**
   * Makes a rule's requested roll titled `title` through the roll dialog and resolves the roll as posted, or
   * undefined when the player cancels. Without it, requested rolls show a notice and cancel the run.
   */
  performRoll?: (request: V2RollRequest, title: string, rollSource?: RollSource) => Promise<RollData | undefined>;
  /**
   * Posts a rule's plain chat roll for the roll owner and resolves whether it was sent; `sourceLabel` is the source's row
   * label. Without it, such rolls show a notice and cancel the run.
   */
  performChatRoll?: (request: ChatRollRequest, rollSource?: RollSource, sourceLabel?: string) => Promise<boolean>;
  /** Read-only sheets render v2 controls disabled and never run them. */
  readOnly?: () => boolean;
}

/** What the roll owner knows about a roll it is about to make. */
export interface SheetRollInput {
  /** Roll tags, as sent with the roll. */
  tags: readonly string[];
  /** Selected weapon after any weapon profile. */
  weapon?: Weapon;
  /** Feature, card, item or weapon that owns the roll. */
  rollSource?: RollSource;
  /** Fear die from the attack that opened a weapon-damage roll. */
  attackFear?: number;
}

const CARD_TAG = /^(?:featureAction:)?card:(?:Copycat\/)?([^/:]+)/;
const NOT_OWN = new Set(['companion', 'feature']);

function context(c: CharacterSheet, opts: V2SheetOptions, sources: readonly RuntimeSource[], interactions?: Interactions): RuntimeContext {
  return { ...sheetContext(c, { sources, fear: { value: opts.gmFear?.() ?? 0, max: 12 }, interactions }),
    rollAvailability: request => {
      const instance = sourceInstances(c).find(source => source.key === request.origin?.source);
      if (request.trait === 'spellcast' && instance?.legacyKey.startsWith('card:') && !canCastDomain(c))
        return 'Cannot cast domain spells in Beastform';
      try { requestedRollTrait(c, request.trait); return undefined; }
      catch (error) { return (error as Error).message; }
    } };
}

const interactionsFor = (opts: V2SheetOptions, title: string, rollTitle?: string, rollSource?: RollSource, sourceLabel?: string) =>
  opts.interactions?.(title, rollTitle, rollSource) ?? dialogInteractions({ title, rollTitle, rollSource, sourceLabel,
    performRoll: opts.performRoll, performChatRoll: opts.performChatRoll });

/** Resolves the v1 action-roll trait aliases using the active sheet and Beastform weapon. */
export function requestedRollTrait(c: CharacterSheet, requested?: string): TraitName | undefined {
  if (requested === undefined) return undefined;
  const explicit = TRAIT_ORDER.find(name => name === requested);
  if (explicit) return explicit;
  if (requested === 'spellcast') {
    const trait = c.traits.find(item => item.spellcast)?.name;
    if (!trait) throw new Error('No Spellcast trait is available');
    return trait;
  }

  if (requested === 'highest')
    return TRAIT_ORDER.reduce((best, name) => traitTotal(c, name) > traitTotal(c, best) ? name : best);
  if (requested === 'beastform') {
    const trait = activeWeapons(c)[0]?.trait;
    if (!trait) throw new Error('No Beastform weapon is available');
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
    ...(key && (key.startsWith('card:') || key.startsWith('feat:')) ? [key] : [])];
}

/** Text variables of a source: the character name and, for class and heritage features, their origin. */
export function sourceLabels(c: CharacterSheet, source: Pick<RuntimeSource, 'key'>): SurfaceLabels {
  const row = [...c.features, ...c.heritage].find(feature => feature.instanceId === source.key);
  return { actor: c.name, ...row && { origin: featureRollOrigin(c, row) } };
}

/** The chat roll source of a v2 source, resolved like its v1 counterpart. */
export function v2RollSource(c: CharacterSheet, source: Pick<RuntimeSource, 'key'>): RollSource | undefined {
  const legacyKey = sourceInstances(c).find(instance => instance.key === source.key)?.legacyKey;
  return legacyKey ? rollSourceFor(c, legacyKey) : undefined;
}

/** The selected weapon as the roll owner reports it. Companion and feature/spell profiles are not own weapons. */
export function selectedWeapon(weapon: Weapon): SelectedWeapon {
  return { name: weapon.name, range: weapon.range, damageType: weapon.damageType, own: !NOT_OWN.has(weapon.generated ?? '') };
}

/** The active domain card whose spellcast or spell damage made this roll, by its card tags or roll source. */
function spellCard(c: CharacterSheet, tags: readonly string[], rollSource?: RollSource): { id: string; domain: string } | undefined {
  if (!tags.includes('spellcast') && !tags.includes('spelldamage')) return undefined;
  const cards = activeCards(c);
  const names = [...tags.flatMap(tag => CARD_TAG.exec(tag)?.[1] ?? []), ...rollSource ? [rollSource.name] : []];
  for (const name of names) {
    const card = cards.find(item => item.name === name) ?? cards.find(item => item.spells?.some(spell => spell.name === name));
    const id = card?.catalog?.id;
    if (card && id && card.domain) return { id, domain: card.domain };
  }
  return undefined;
}

/** Before-roll `event.roll` and trigger metadata for a roll made from this sheet. */
export function sheetRollEvent(c: CharacterSheet, input: SheetRollInput, actor = 'self'): { roll: RollContextData; meta: RollMeta } {
  const tags = [...input.tags];
  const spell = spellCard(c, tags, input.rollSource);
  const selected = input.weapon && selectedWeapon(input.weapon);
  const roll = rollEventContext({ kind: rollKind(tags), tags, ...selected && { weapon: selected },
    ...input.rollSource && { damageSource: input.rollSource.name }, ...spell && { spellCard: spell } });
  const weapon = input.weapon && selected?.own && !tags.includes('spelldamage')
    ? { slot: input.weapon.slot === 'Secondary' ? 'secondary' as const : 'primary' as const,
      ...input.weapon.instanceId && { source: input.weapon.instanceId } } : undefined;
  return { roll, meta: { actor, ...weapon && { weapon } } };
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
  part?: 'resources' | 'actions' }): V2Row | null {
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
      input.part ?? (view.resourceLayout === 'card' ? 'actions' : 'all'));
    if (!filled) row.replaceChildren();
    if (opts.readOnly?.()) row.querySelectorAll<HTMLButtonElement | HTMLInputElement>('button, input').forEach(control => { control.disabled = true; });
    if (!message.hidden) row.append(message);
    row.hidden = !filled && message.hidden;
  };
  const refresh = () => fill().catch((error: Error) => show(`Automation v2 actions are unavailable: ${error.message}`));
  const run = async (rule: Rule): Promise<void> => {
    if (opts.readOnly?.()) return;
    show('');
    const all = sheetSources(c).sources;
    const source = all.find(item => item.key === initial.key);
    const latest = source?.automation.rules.find(item => item.id === rule.id);
    if (!source || !latest) { show(`${rule.label ?? initial.name} changed. Try again.`); return; }
    const label = latest.label ?? source.name;
    const labels = sourceLabels(c, source);
    const outcome = await runAndCommit(context(c, opts, all, interactionsFor(opts, label, ruleRollTitle(source, latest, labels), v2RollSource(c, source), input.label)), all, source, latest, labels,
      opts.commit ?? unavailableCommit, { confirm: text => confirmDialog(text, label) });
    if (outcome.status === 'applied')
      opts.onLog?.(formatActionReport({ ...outcome.request.runs[0].report, character: c.name }), input.rollSource ?? v2RollSource(c, source));
    else if (outcome.status === 'failed' || outcome.status === 'skipped' || outcome.status === 'blocked') show(outcome.message);
    await refresh();
  };
  input.register?.(() => { void refresh(); });
  return { element: row, ready: refresh() };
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
  blocker(groups?: readonly string[], usingExperience?: boolean): string | undefined;
  preview(): { value: number; dice: string[]; parts: RollContribution[]; records: V2ModifierPart[] };
  costs(): CostPart[];
  offersExperience(): boolean;
  experiences(): V2ExperienceReplacement[];
  refunds(): V2ExperienceRefund[];
  /** `outgoingDamage` settings of the selected options: applied to a damage roll, or carried from an attack to its damage. */
  outgoing(): OutgoingDamageSetting[];
  /** Refills the Damage die controls of options that maximize a die with the dice of the damage expression being built. */
  refreshMaximizable(dice: ReadonlyArray<{ index: number; sides: number }>): void;
  /** Extra damage pools of passive v2 `damageRules` for a damage roll; empty for other rolls. */
  damagePools(): ExtraDamagePool[];
  /** Calls `listener` after the player toggles an option; `advantage` is true when the option votes on advantage. */
  onToggle(listener: (advantage: boolean) => void): void;
  /** True once a stage was committed; its rows are locked and later stages reuse it. */
  committed(): boolean;
  /**
   * Runs the selected options and the hidden automatic or required rules in order, each from the previous run's
   * staged state, and folds their roll changes. Commits nothing. Resolves `""` when the player cancelled,
   * otherwise the error to show. Once a stage was committed it resolves that stage again without running.
   */
  stage(usingExperience?: boolean): Promise<V2RollStage | string>;
  /**
   * Commits every run of a stage in one request, and only when it has state changes. Resolves null once applied
   * and otherwise the error to show; a failed or declined commit applies nothing.
   *
   * The roll owner commits before it sends the roll, unlike v1 options that are paid after sending: a roll in
   * chat cannot be withdrawn, while a commit can be declined or fail, so the commit gates the send. A committed
   * stage is kept, so retrying a send that failed reuses it and never spends twice.
   */
  commit(stage: V2RollStage): Promise<string | null>;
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
  /** One run per applied rule. */
  request: V2CommitRequest;
}

const OPTION_CHANGED = 'A selected bonus changed. Reopen this roll dialog.';
const UNFOLDED_STATS = 'This option cannot be used with v2 passive stat modifiers until they are included in sheet totals. Keep the modifier source in v1.';

/** Appends roll modifier contributions to an outgoing roll's expression and breakdown. */
export function addRollParts(request: { expression: string; contributions?: RollContribution[] }, parts: readonly RollContribution[]): void {
  for (const part of parts) request.expression += part.expression.startsWith('-') ? part.expression : `+${part.expression}`;
  if (parts.length) request.contributions = [...request.contributions ?? [], ...parts];
}

/** v2 roll options for a roll about to be made, or undefined when the sheet has no v2 sources. */
export function v2RollPanel(c: CharacterSheet, opts: V2SheetOptions, input: SheetRollInput, requested = false): V2RollPanel | undefined {
  if (!sheetSources(c).sources.length) return undefined;
  const event = sheetRollEvent(c, input);
  const duality = event.roll.kind === 'action' || event.roll.kind === 'reaction';
  const element = el('div', { class: 'v2-roll-options' });
  const rows: { view: RollRuleView; input?: HTMLInputElement; amount?: HTMLInputElement;
    choices?: Map<string, HTMLSelectElement>; cost?: CostPart[]; maximize?: HTMLSelectElement;
    preview?: { value: number; dice: string[] } }[] = [];
  const listeners: ((advantage: boolean) => void)[] = [];
  let pools: ExtraDamagePool[] = [];
  let refunds: V2ExperienceRefund[] = [];
  let resourceValues = new Map<string, number>();
  let committed: V2RollStage | undefined;
  /**
   * Dice rolled by staged option runs, per row and in roll order. v1 rolls an option table once, after the send; v2 rolls it
   * while staging, so every re-stage in this dialog (a declined or failed commit, a retried send) replays the first faces and a
   * retry can never produce a different outcome.
   */
  const stagedDice = new Map<string, Array<[number, number]>>();
  let unavailable: string | undefined;
  let passiveStatsProblem: string | undefined;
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
      const [preview, cost] = await Promise.all([
        rollPreview(ctx, row.view.source, row.view.rule, { roll: event.roll }, lets),
        ruleCost(ctx, row.view.source, row.view.rule, { roll: event.roll }, lets),
      ]);
      return { preview, cost };
    })), Promise.all(all.map(async source => ({ source, resources: await resourceViews(ctx, source) })))]);
    if (mine !== previewGeneration) return;
    rows.forEach((row, i) => { row.preview = previews[i].preview; row.cost = previews[i].cost; });
    resourceValues = new Map(resources.flatMap(({ source, resources }) =>
      resources.map(resource => [JSON.stringify([source.key, resource.id]), resource.value] as const)));
    listeners.forEach(listener => listener(advantage));
  };
  const views = rollOptionViews(context(c, opts, all), all, event.roll, event.meta, source => sourceLabels(c, source),
    { attackFear: input.attackFear })
    .then(async found => {
      const instances = sourceInstances(c);
      found.sort((a, b) => {
        const index = (source: RuntimeSource) => rollOptionSourceIndex(c, input.tags, {
          key: instances.find(item => item.key === source.key)?.legacyKey ?? source.key, automation: source.automation,
        });
        return index(a.source) - index(b.source);
      });
      for (const view of found) {
        if (view.hidden) { rows.push({ view }); continue; }
        const advantage = rollVotes([view.rule]).balance !== 0;
        const option = rollOptionRow(view, (_checked, controlChanged) => {
          if (controlChanged) {
            checking = true;
            const preview = updatePreview(false);
            const generation = previewGeneration;
            pendingPreview = preview.catch((error: Error) =>
              showUnavailable(`Automation v2 preview is unavailable: ${error.message}`)).finally(() => {
              if (generation === previewGeneration) {
                checking = false;
                listeners.forEach(listener => listener(false));
              }
            });
          }
          listeners.forEach(listener => listener(advantage));
        });
        const maximize = event.roll.kind === 'damage' && input.weapon && outgoingDamageSettings(view.rule, '')?.maximizeDie
          ? el('select', { ariaLabel: 'Damage die to maximize' }) : undefined;
        if (maximize) {
          maximize.addEventListener('change', () => listeners.forEach(listener => listener(false)));
          option.row.append(el('label', { class: 'dh-roll-option-control' }, 'Damage die', maximize));
        }
        rows.push({ view, input: option.input, amount: option.amount, choices: option.choices, ...maximize && { maximize } });
        element.append(option.row);
      }
      await updatePreview(false);
    })
    .catch((error: Error) => showUnavailable(`Automation v2 options are unavailable: ${error.message}`));
  const damage = event.roll.kind !== 'damage' ? Promise.resolve()
    : passiveDamagePools(context(c, opts, all), all, input.weapon?.instanceId)
      .then(found => {
        pools = found.map(({ source, pool }) => {
          const rollSource = v2RollSource(c, source);
          return { ...pool, ...rollSource && { rollSource } };
        });
      })
      .catch((error: Error) => showUnavailable(`Automation v2 damage rules are unavailable: ${error.message}`));
  const refundSources = all.filter(source => source.automation.rules.some(rule =>
    rule.trigger.type === 'passive' && rule.steps.some(step => step.type === 'experienceRefund')));
  const refundRules = collectPassive(context(c, opts, all), refundSources).then(result => {
    if (result.diagnostics.length) throw new Error(result.diagnostics[0].message);
    refunds = result.operations.flatMap(operation => {
      if (operation.type !== 'experienceRefund') return [];
      if (typeof operation.source !== 'string' || typeof operation.diceText !== 'string' || typeof operation.min !== 'number')
        throw new Error('Invalid Experience refund operation');
      const source = refundSources.find(item => item.key === operation.source);
      if (!source) throw new Error('Experience refund source is no longer available');
      return [{ source, dice: operation.diceText, min: operation.min }];
    });
  }).catch((error: Error) => showUnavailable(`Automation v2 Experience refund is unavailable: ${error.message}`));
  const checkPassiveStats = async (sources: readonly RuntimeSource[]) => {
    try {
      const active = automationSources(c);
      const result = await collectPassive(context(c, opts, sources),
        sources.filter(source => source.kind === 'effect'
          || active.some(automation => Object.is(automation, source.automation))));
      if (result.diagnostics.length) return `Cannot check v2 passive stats: ${result.diagnostics[0].message}`;
      return result.operations.some(operation => operation.type === 'modify'
        || operation.type === 'grant' && operation.lifetime === 'source') ? UNFOLDED_STATS : undefined;
    } catch (error) {
      return `Cannot check v2 passive stats: ${(error as Error).message}`;
    }
  };
  const passiveStats = checkPassiveStats(all).then(problem => { passiveStatsProblem = problem; });
  const ready = Promise.all([views, damage, refundRules, passiveStats]).then(() => undefined);
  const selected = () => rows.filter(row => row.input ? row.input.checked && !row.view.blocker : row.view.checked);
  const costs = () => committed ? [] : selected().flatMap(row => row.cost ?? row.view.cost);
  const needsFoldedStats = (usingExperience: boolean) => {
    if (selected().some(({ view }) => view.rule.steps.some(step =>
      step.type === 'experienceCost' || step.type === 'requestAmount' && step.inline || step.type === 'choose' && step.inline)))
      return true;
    if (!usingExperience) return false;
    const first = [...activeFeatures(c), ...c.heritage].find(feature =>
      feature.automation?.experienceRefund || refunds.some(item => Object.is(item.source.automation, feature.automation)));
    return !!first && refunds.some(item => Object.is(item.source.automation, first.automation));
  };
  const blocker = (otherGroups: readonly string[] = [], usingExperience = false) => {
    if (unavailable) return unavailable;
    if (checking) return 'Checking automation options...';
    if (passiveStatsProblem && needsFoldedStats(usingExperience)) return passiveStatsProblem;
    for (const { view, choices } of selected()) for (const choice of view.choices ?? []) {
      const current = choices?.get(choice.binding)?.value;
      if (!current || !choice.options.some(option => option.id === current)) return `${choice.label}: choose a valid option`;
    }
    for (const { view, amount } of selected()) {
      if (!view.amount || !amount) continue;
      const { min, max, label } = view.amount;
      if (!Number.isInteger(amount.valueAsNumber) || amount.valueAsNumber < min || amount.valueAsNumber > max)
        return `${label}: choose a whole number from ${min} to ${max}`;
    }
    const groups = [...otherGroups, ...selected().flatMap(row => row.view.rule.presentation?.selectionGroup ?? [])];
    if (new Set(groups).size !== groups.length) return 'Choose only one cost or bonus from each exclusive group';
    if (!committed) {
      const totals = new Map<string, { amount: number; label: string }>();
      const uses = new Map<string, { count: number; left: number; source: string }>();
      const items = new Map<string, { amount: number; name: string }>();
      for (const row of selected()) for (const cost of row.cost ?? row.view.cost) if ('resource' in cost.pool) {
        const key = JSON.stringify([cost.pool.source, cost.pool.resource]);
        const total = totals.get(key) ?? { amount: 0, label: cost.label };
        total.amount += cost.amount;
        totals.set(key, total);
      }
      for (const [key, total] of totals) {
        const available = resourceValues.get(key);
        if (available === undefined) return `Resource unavailable: ${total.label}`;
        if (total.amount > available) return `Not enough ${total.label}`;
      }
      for (const { view } of selected()) if (view.counter) {
        const key = JSON.stringify([view.source.key, view.counter.id]);
        const total = uses.get(key) ?? { count: 0, left: view.counter.left, source: view.source.name };
        total.count += view.rule.steps.filter(step => step.type === 'use' && step.counter === view.counter!.id).length;
        uses.set(key, total);
      }
      for (const total of uses.values())
        if (total.count > total.left) return `${total.source}: not enough uses left`;
      for (const { view } of selected()) if (view.source.inventory) {
        const total = items.get(view.source.key) ?? { amount: 0, name: view.source.name };
        total.amount += view.rule.steps.reduce((sum, step) =>
          sum + (step.type === 'consumeItem' && typeof step.amount === 'number' ? step.amount : 0), 0);
        items.set(view.source.key, total);
      }
      for (const [key, total] of items) {
        const item = c.inventory.find(entry => entry.instanceId === key);
        if (total.amount > (item?.qty ?? 0)) return `${total.name}: not enough inventory`;
      }
    }
    return undefined;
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
        const contribution = { label: row.view.text, expression };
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
    outgoing: () => selected().flatMap(row => {
      const setting = outgoingDamageSettings(row.view.rule, ruleAppliedLabel(row.view, sourceLabels(c, row.view.source)));
      return setting ? [{ ...setting, ...row.maximize && { maximize: Number(row.maximize.value) } }] : [];
    }),
    refreshMaximizable: dice => {
      for (const { maximize: select } of rows) {
        if (!select) continue;
        const previous = select.value;
        select.replaceChildren(...dice.map(die => el('option', { value: String(die.index) }, `Die ${die.index + 1} (d${die.sides})`)));
        if (dice.some(die => String(die.index) === previous)) select.value = previous;
        else if (dice.length) select.value = String(dice[0].index);
      }
    },
    damagePools: () => pools,
    onToggle: listener => { listeners.push(listener); },
    committed: () => !!committed,
    async stage(usingExperience = false) {
      await ready;
      await pendingPreview;
      if (unavailable) return unavailable;
      const sources = sheetSources(c).sources;
      if (needsFoldedStats(usingExperience)) {
        passiveStatsProblem = await checkPassiveStats(sources);
        if (passiveStatsProblem) return passiveStatsProblem;
      }
      if (committed) return committed;
      const fold = emptyBeforeRollFold();
      const runs: V2CommitRun[] = [];
      const parts: RollContribution[] = [];
      const modifier = { value: 0, merged: [] as V2ModifierPart[], separate: [] as RollContribution[] };
      const experiences: V2ExperienceReplacement[] = [];
      const options: V2SelectedOption[] = [];
      const selectionProblem = blocker([], usingExperience);
      if (selectionProblem) return selectionProblem;
      let state: WorkflowState | undefined;
      const rollSnapshot = context(c, opts, sources).state;
      for (const { view, amount, choices } of selected()) {
        const source = sources.find(item => item.key === view.source.key);
        const rule = source?.automation.rules.find(item => item.id === view.rule.id);
        if (!source || !rule) return OPTION_CHANGED;
        if (requested && rule.steps.some(step => step.type === 'table'))
          return `${view.text} changes state inside a requested roll. State-changing roll options are blocked here to avoid a stale outer batch. Nothing was applied.`;
        const labels = sourceLabels(c, source);
        if (rule.presentation?.optionId)
          options.push({ source, rule: rule.id, optionId: rule.presentation.optionId,
            ownUses: !!rule.presentation.optionOwnUses });
        const ctx = context(c, opts, sources, interactionsFor(opts, view.text, ruleRollTitle(source, rule, labels), v2RollSource(c, source)));
        ctx.rollSnapshot = rollSnapshot;
        const faces = stagedDice.get(`${source.key}
${rule.id}`) ?? [];
        stagedDice.set(`${source.key}
${rule.id}`, faces);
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
        if (view.amount && amount || choices?.size) {
          const provider = ctx.interactions;
          ctx.interactions = { ...provider,
            requestAmount: request => view.amount && amount && request.binding === view.amount.binding
              ? amount.valueAsNumber : provider?.requestAmount?.(request) ?? Promise.reject(new Error('Amount interaction is unavailable')),
            choose: request => request.binding && choices?.has(request.binding) ? [choices.get(request.binding)!.value]
              : provider?.choose?.(request) ?? Promise.reject(new Error('Choice interaction is unavailable')) };
        }
        if (state) ctx.state = state;
        const result = await runRule(ctx, source, rule.id, { roll: event.roll });
        if (result.status === 'cancelled') return '';
        if (result.status === 'skipped') return OPTION_CHANGED;
        if (result.status === 'failed') return `Could not use ${view.text}: ${result.diagnostics[0]?.message ?? 'unknown error'}`;
        if (requested && result.operations.some(operation => !FOLDED_OPERATIONS.has(operation.type)))
          return `${view.text} changes state inside a requested roll. State-changing roll options are blocked here to avoid a stale outer batch. Nothing was applied.`;
        const problem = foldBeforeRoll(fold, result.operations, view.text, duality);
        if (problem) return problem;
        for (const operation of result.operations)
          if (operation.type === 'experienceCost') {
            if (operation.resource !== 'stress' || typeof operation.multiplier !== 'number' || !Number.isFinite(operation.multiplier))
              return `${view.text} has an invalid Experience cost replacement.`;
            experiences.push({ source: source.key, rule: rule.id, resource: operation.resource, multiplier: operation.multiplier });
          }
        runs.push(commitRun(ctx, source, rule, result, labels, { label: view.text, event: { roll: event.roll }, phase: 'before' }));
        const rollSource = v2RollSource(c, source);
        const contributions = rollModifierParts({ source, rule }, result.operations, labels)
          .map(part => ({ ...part, ...rollSource && { rollSource } }));
        parts.push(...contributions);
        if (rule.presentation?.mergeRollModifier) {
          const values = rollModifierValues(result.operations);
          modifier.value += values.value;
          let index = 0;
          for (const operation of result.operations) if (operation.type === 'rollModifier')
            modifier.merged.push({ source, rule: rule.id, contribution: contributions[index++],
              dice: rollModifierValues([operation]).dice });
        } else modifier.separate.push(...contributions);
        state = result.state;
      }
      const expected = selected().flatMap(({ view }) => view.rule.steps.flatMap(step => step.type === 'experienceCost'
        ? [{ source: view.source.key, rule: view.rule.id, resource: step.resource, multiplier: step.multiplier }] : []));
      if (JSON.stringify(experiences) !== JSON.stringify(expected)) return OPTION_CHANGED;
      return { fold, parts, modifier, experiences, options,
        request: { actor: context(c, opts, sources).actor, sources, label: runs.map(run => run.label).join(', '), runs } };
    },
    async commit(stage) {
      if (stage === committed || !needsCommit(stage.request)) return null;
      if (!await (opts.commit ?? unavailableCommit)(stage.request)) return `The roll was not sent because ${stage.request.label} was not applied.`;
      committed = stage;
      for (const row of rows) if (row.input) row.input.disabled = true;
      for (const row of rows) if (row.amount) row.amount.disabled = true;
      for (const row of rows) row.choices?.forEach(choice => { choice.disabled = true; });
      return null;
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
}

export interface SentSheetRoll {
  request: RollRequest;
  input: SheetRollInput;
}

const DIE_TERMS = /(\d*)d(\d+)/gi;
const DUALITY_POOLS = new Map([['Hope die', 'hope'], ['Fear die', 'fear']]);

/**
 * Dice of a posted roll from its breakdown. Each dice term of a detail's expression claims its own faces in
 * order, with that term's sides and keep/drop rule (as the chat card shows them). Faces no term accounts for
 * are left out rather than given invented sides.
 */
function postedDice(m: RollMessage, kind: string): RollDie[] {
  return (m.breakdown ?? []).flatMap(detail => {
    const kept = keptRolls(detail.expression, detail.rolls);
    const pool = (m.kind === 'duality' ? DUALITY_POOLS.get(detail.label) : undefined) ?? (kind === 'damage' ? 'damage' : 'dice');
    const dice: RollDie[] = [];
    for (const term of detail.expression.matchAll(DIE_TERMS)) {
      const sides = Number(term[2]);
      const count = Math.min(Number(term[1] || 1), detail.rolls.length - dice.length);
      for (let n = 0; n < count; n++) {
        const i = dice.length;
        dice.push({ face: detail.rolls[i], sides, kept: kept[i], source: detail.label, pool });
      }
    }
    return dice;
  });
}

/**
 * The after-roll `event.roll` of a roll in chat. Saved request details preserve this sheet's identity data;
 * otherwise the message is reconstructed like v1's roll context. The host supplies roll results. Death moves
 * and malformed rolls give undefined.
 */
export function postedRoll(c: CharacterSheet, m: RollMessage, sent?: SentSheetRoll): PostedRoll | undefined {
  if (m.deathMove) return undefined;
  const tags = sent?.request.source?.split(',').filter(Boolean) ?? sent?.input.tags ?? m.source?.split(',').filter(Boolean) ?? [];
  const profile = tags.find(tag => tag.startsWith('weaponProfile:'))?.slice('weaponProfile:'.length);
  const found = sent?.input.weapon ?? (m.weapon ? [...activeWeapons(c), companionWeapon(c)].find(w => w?.name === m.weapon) : undefined);
  const weapon = found && weaponWithProfile(found, profile);
  const rollSource = sent?.input.rollSource ?? sent?.request.rollSource ?? m.rollSource;
  const event = sheetRollEvent(c, { tags, ...weapon && { weapon }, ...rollSource && { rollSource } });
  const values = Array.isArray(m.rolls) ? m.rolls.filter((v): v is number => typeof v === 'number') : [];
  if (m.kind === 'duality' && values.length < 2) return undefined;
  const dice = postedDice(m, event.roll.kind);
  const duality = m.kind === 'duality' ? { hope: values[0], fear: values[1] } : undefined;
  const fallback = duality && !dice.length ? (['hope', 'fear'] as const).map((pool, i) => ({ face: values[i],
    sides: Number(/d(\d+)/.exec(m.expression.split('+')[i] ?? '')?.[1] ?? 12), kept: true,
    source: pool === 'hope' ? 'Hope die' : 'Fear die', pool })) : dice;
  try {
    return { key: `${m.id}:${m.ts}`, meta: event.meta, roll: rollEventData(event.roll, { total: m.total, dice: fallback,
      ...duality && { duality, ...m.difficulty !== undefined && { difficulty: m.difficulty }, ...m.outcome && { outcome: m.outcome } } }) };
  } catch {
    return undefined;
  }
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
const isSelf = (rule: Rule) => rule.trigger.type === 'roll' && (rule.trigger.audience ?? 'self') === 'self';

/** Unclaimed after-roll rules of this sheet that react to its own roll. */
async function ownTriggerViews(c: CharacterSheet, opts: V2SheetOptions, posted: PostedRoll): Promise<RollRuleView[]> {
  const sources = sheetSources(c).sources;
  if (!sources.length || opts.readOnly?.()) return [];
  const views = await rollTriggerViews(context(c, opts, sources), sources, posted.roll, posted.meta, source => sourceLabels(c, source));
  return views.filter(view => isSelf(view.rule) && !claimed.has(claimKey(posted, view)));
}

/**
 * Buttons for the optional `self` after-roll triggers of the sheet's own roll in chat, placed by
 * the roller's client only. A run that would change the posted roll's dice, total, outcome or difficulty is
 * blocked with a message, because only the host can change a roll in chat; ordinary state changes go through
 * the single commit call. An applied button is claimed for that roll and removed.
 */
export async function v2RollTriggers(c: CharacterSheet, opts: V2SheetOptions, posted: PostedRoll): Promise<V2ChatAction[]> {
  const views = (await ownTriggerViews(c, opts, posted)).filter(view => view.activation !== 'automatic');
  return views.map(view => {
    const key = claimKey(posted, view);
    const existing = manualActions.get(key);
    if (existing) return existing;
    const wrapper = el('span', { class: 'row' });
    const message = inlineMessage('');
    message.hidden = true;
    const show = (text: string) => { message.textContent = text; message.hidden = !text; };
    const button = rollTriggerButton(view, async () => {
      show('');
      if (claimed.has(key)) { wrapper.remove(); return; }
      if (running.has(key)) return;
      const current = sheetSources(c).sources;
      const source = current.find(item => item.key === view.source.key);
      const rule = source?.automation.rules.find(item => item.id === view.rule.id);
      if (!source || !rule) { show(`${view.text} changed and cannot be used on this roll.`); return; }
      const labels = sourceLabels(c, source);
      running.add(key);
      try {
        const outcome = await runAndCommit(context(c, opts, current,
          interactionsFor(opts, view.text, ruleRollTitle(source, rule, labels), v2RollSource(c, source))),
          current, source, rule, labels, opts.commit ?? unavailableCommit, { event: { roll: posted.roll }, phase: 'after',
            confirm: text => confirmDialog(text, view.text), check: result => postedRollChange(result.operations, view.text) });
        if (outcome.status === 'applied') {
          remember(claimed, key);
          wrapper.remove();
          opts.onLog?.(formatActionReport({ ...outcome.request.runs[0].report, character: c.name }), v2RollSource(c, source));
        } else if (outcome.status === 'failed' || outcome.status === 'skipped' || outcome.status === 'blocked') show(outcome.message);
        else if (outcome.status === 'notApplied') show(`${view.text} was not applied.`);
      } finally {
        running.delete(key);
      }
    });
    wrapper.append(button, message);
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
export async function v2AutomaticRollTriggers(c: CharacterSheet, opts: V2SheetOptions, posted: PostedRoll): Promise<void> {
  if (automaticRolls.has(posted.key)) return;
  remember(automaticRolls, posted.key);
  const problems: string[] = [];
  try {
    const views = (await ownTriggerViews(c, opts, posted)).filter(view => view.activation === 'automatic');
    if (!views.length) return;
    const sources = sheetSources(c).sources;
    const event = { roll: posted.roll };
    const runs: V2CommitRun[] = [];
    let state: WorkflowState | undefined;
    for (const view of views) {
      const source = sources.find(item => item.key === view.source.key);
      const rule = source?.automation.rules.find(item => item.id === view.rule.id);
      if (!source || !rule || view.blocker) continue;
      const labels = sourceLabels(c, source);
      const ctx = context(c, opts, sources, interactionsFor(opts, view.text, ruleRollTitle(source, rule, labels), v2RollSource(c, source)));
      if (state) ctx.state = state;
      const result = await runRule(ctx, source, rule.id, event);
      if (result.status === 'cancelled' || result.status === 'skipped') continue;
      if (result.status === 'failed') { problems.push(`Could not use ${view.text}: ${result.diagnostics[0]?.message ?? 'unknown error'}`); continue; }
      const blocker = postedRollChange(result.operations, view.text);
      if (blocker) { problems.push(blocker); continue; }
      runs.push(commitRun(ctx, source, rule, result, labels, { label: view.text, event, phase: 'after' }));
      state = result.state;
    }
    if (!runs.length) return;
    const request: V2CommitRequest = { actor: context(c, opts, sources).actor, sources, label: runs.map(run => run.label).join(', '), runs };
    if (needsCommit(request) && !await (opts.commit ?? unavailableCommit)(request)) return;
    for (const run of runs) opts.onLog?.(formatActionReport({ ...run.report, character: c.name }), v2RollSource(c, run.source));
  } catch (error) {
    problems.push(`Automatic roll triggers are unavailable: ${(error as Error).message}`);
  } finally {
    if (problems.length) await noticeDialog(problems.join('\n\n'), 'Automatic roll triggers');
  }
}
