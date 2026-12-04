// Runs in the "Test it" sandbox (docs/CATALOG_EDITOR.md, "Test it"): action buttons, rolls with their options, and after-roll
// buttons, through the real runtime and sheet surfaces: `sheetSources`/`sheetContext` (dispatch.ts), `ruleBlocker`, `runRule`,
// `commitRuns`/`actionReport`, `rollModifierParts`, `foldBeforeRoll` (surfaces.ts), `postedRoll` (sheet/posted-roll.ts) and
// `chatReport` (sheet/automation-context.ts).
// Nothing goes to the host: what a run would commit stays in the sandbox (the next run starts from it until the test is reset), its
// chat report and rolls become chat entries for `renderLogEntry`, and the dice are the GM's fixed faces ("roll as") or local random
// ones. What only the host does during play (applying a change to a roll in chat, event rules, claims) is said in a note instead of
// being imitated.

import { sharedText } from '../daggerheart/text-catalog';
import { sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { activeWeapons, damageContributions, highestTrait, rollBonus, traitContributions } from '../daggerheart/engine';
import { formatActionReport } from '../daggerheart/action-summary';
import { TRAIT_ORDER, type CharacterSheet, type TraitName, type Weapon } from '../daggerheart/data';
import { chatReport, requestedRollTrait, silentRun, sourceLabels, automationRollSource } from '../daggerheart/sheet/automation-context';
import { deathMoveStep, helpStep } from '../daggerheart/sheet/sheet-actions';
import { postedRoll, type PostedRoll } from '../daggerheart/sheet/posted-roll';
import type { RollContextData } from '../automation/evaluate';
import { dialogInteractions } from '../daggerheart/automation/interactions';
import {
  CANCELLED, runRule, type Interactions, type Operation, type RollMeta, type RuntimeContext,
} from '../automation/runtime';
import {
  commitRuns, emptyBeforeRollFold, foldBeforeRoll, isPostedRollChange, passiveDamagePools, rollModifierParts, rollOptionViews,
  ruleBlocker, ruleRollTitle, type Completed, type RollRuleView,
} from '../daggerheart/automation/surfaces';
import { ruleText } from '../automation/required-texts';
import { formatText } from '../core/util/text-template';
import { signed } from '../core/util/format';
import type { Rule } from '../automation/schema';
import type { LogEntry } from '../chat';
import type { ChatMessage, RollContribution, RollDetail, RollMessage, RollSource } from '../protocol';
import { randomId } from '../random-id';
import { SITUATIONS, TEST_WORDS, words, type SituationId } from './editor-words';
import { SAMPLE_IDS } from './test-samples';
import {
  clone, labelsOf, rollerOf, sandboxContext, TestDice, type OwnSource, type Roller, type Sandbox, type TestSettings,
} from './test-sandbox';
import {
  afterRollReasons, afterRollViews, conditionTrace, diceTrace, failure, operationTrace, type RunResult, type TraceEntry,
} from './test-results';

const TERM = /([+-]?)\s*(?:(\d*)d(\d+)(?:k([hl])(\d+))?|(\d+))/gi;

/** Rolls a contribution's expression ("2d6+1", "-1d4", "3") with the sandbox dice. */
function rollExpression(expression: string, dice: TestDice): { rolls: number[]; total: number } {
  const rolls: number[] = [];
  let total = 0;
  for (const term of expression.matchAll(TERM)) {
    const sign = term[1] === '-' ? -1 : 1;
    if (term[6] !== undefined) { total += sign * Number(term[6]); continue; }
    const faces = Array.from({ length: Math.min(100, Number(term[2] || 1)) }, () => dice.roll(Number(term[3])));
    rolls.push(...faces);
    const keep = term[5] === undefined ? faces.length : Number(term[5]);
    const kept = [...faces].sort((a, b) => term[4] === 'l' ? a - b : b - a).slice(0, keep);
    total += sign * kept.reduce((sum, face) => sum + face, 0);
  }
  return { rolls, total };
}

// ------------------------------------------------------------------------------------------------------------ interactions

/** Collects what a run asks, rolls and posts. */
interface RunEnv {
  box: Sandbox;
  dice: TestDice;
  trace: TraceEntry[];
  chat: LogEntry[];
  /** The title of the run's rolls (its `texts.roll`), the run's source and rule. */
  rollTitle?: string;
  rollSource?: RollSource;
  posted?: PostedRoll;
  /** The roll in chat as the run's after-roll changes left it (`RunResult.rollUpdate`). */
  rollUpdate?: RollMessage;
}

const firstIds = <T>(items: readonly T[], min: number, max: number, id: (item: T) => string) =>
  items.slice(0, Math.max(1, Math.min(max, Math.max(min, 1)))).map(id);

/** The sample's chat message stub (who posts it and when). */
function sender(box: Sandbox) {
  return { id: randomId(), ts: Date.now(), fromId: SAMPLE_IDS.player, from: box.character.name };
}

/** The ally's: another player's character (`actorId` makes the sample's sheet read it as another character's roll). */
function allySender(box: Sandbox) {
  return { fromId: SAMPLE_IDS.ally, from: box.ally.name, actorId: SAMPLE_IDS.ally };
}

/**
 * A roll in chat as the sample's sheet sees it (`postedRoll`): its own roll, or the ally's roll with the identity the host stores
 * on it, seen by the sample's player (another player than the ally's, so `otherPlayer` behaviours match too).
 */
function seenRoll(box: Sandbox, message: RollMessage): PostedRoll | undefined {
  return postedRoll(box.character, message, undefined, SAMPLE_IDS.player, SAMPLE_IDS.player);
}

/** The host's `rollIdentity` of a roll the ally made with `weapon` (RollIdentity.java): its own weapon. */
function allyIdentity(weapon: Weapon | undefined): RollMessage['rollIdentity'] {
  return weapon ? { weapon: { name: weapon.name, range: weapon.range, damageType: weapon.damageType, own: true,
    slot: weapon.slot === 'Secondary' ? 'secondary' : 'primary' } } : undefined;
}

/** A roll card of contributions, rolled with the sandbox dice, as the roll owner would post it (the host rolls it in play). */
function rollCard(env: RunEnv, contributions: readonly RollContribution[], extra: Partial<RollMessage>): RollMessage {
  const breakdown: RollDetail[] = contributions.map(part => ({ ...part, ...rollExpression(part.expression, env.dice) }));
  const expression = contributions.map(part => part.expression).join('+').replace(/\+-/g, '-').replace(/\+\+/g, '+');
  return { ...sender(env.box), expression, rolls: breakdown.flatMap(detail => detail.rolls),
    total: breakdown.reduce((sum, detail) => sum + detail.total, 0), breakdown, ...extra };
}

function dualityParts(c: CharacterSheet, trait: TraitName | undefined, hopeSides = 12, fearSides = 12): RollContribution[] {
  return [
    { label: sharedText('roll.breakdown.hopeDie'), expression: `1d${hopeSides}` },
    { label: sharedText('roll.breakdown.fearDie'), expression: `1d${fearSides}` },
    ...trait ? traitContributions(c, trait) : [],
  ];
}

/** Fills the chat and the posted roll of a requested Duality roll (`requestRoll`), and returns its roll data. */
function requestedRoll(env: RunEnv, request: import('../automation/runtime').RollRequest) {
  const c = env.box.character;
  let trait: TraitName | undefined;
  try { trait = requestedRollTrait(c, request.trait); } catch { trait = undefined; }
  const tags = [request.reaction ? 'reaction' : 'action', ...trait ? [`trait:${trait}`] : [], ...request.attack ? ['attack'] : [],
    ...request.trait === 'spellcast' ? ['spellcast'] : []];
  const weapon = request.attack ? activeWeapons(c)[0] : undefined;
  const difficulty = request.difficulty ?? difficultyOf(env.box.settings);
  const message = rollCard(env, [...dualityParts(c, trait), ...rollBonus(c, tags, weapon, true, { tags }).contributions], {
    kind: 'duality', source: tags.join(','), ...env.rollTitle && { label: env.rollTitle }, ...difficulty !== undefined && { difficulty },
    ...weapon && { weapon: weapon.name }, ...env.rollSource && { rollSource: env.rollSource } });
  env.chat.push({ kind: 'roll', m: message });
  env.posted = postedRoll(c, message);
  env.trace.push({ text: TEST_WORDS.requestedRollDone, tone: 'info' });
  return env.posted?.roll ?? CANCELLED;
}

/** The interactions of a sandbox run: first answers (`auto`) or the player's own dialogs (`ask`); rolls use the sandbox dice. */
function sandboxInteractions(env: RunEnv, title: string, inline?: { amounts: Map<string, number>; choices: Map<string, string> }): Interactions {
  const asked = (prompt: string, answer: string) => env.trace.push({ text: words(TEST_WORDS.asked, { prompt, answer }), tone: 'ask' });
  const auto: Interactions = {
    choose: request => {
      const inlineAnswer = request.binding ? inline?.choices.get(request.binding) : undefined;
      const ids = inlineAnswer !== undefined ? [inlineAnswer] : firstIds(request.options, request.min, request.max, option => option.id);
      asked(request.prompt, request.options.filter(option => ids.includes(option.id)).map(option => option.label).join(', '));
      return ids;
    },
    selectTargets: request => {
      const ids = firstIds(request.candidates, request.min, request.max, item => item.id);
      asked(request.prompt, request.candidates.filter(item => ids.includes(item.id)).map(item => item.name).join(', '));
      return ids;
    },
    selectEntities: request => {
      const ids = firstIds(request.candidates, request.min, request.max, item => item.id);
      asked(request.prompt, request.candidates.filter(item => ids.includes(item.id)).map(item => item.name).join(', '));
      return ids;
    },
    selectDice: request => {
      const picked = request.dice.slice(0, Math.max(1, request.min));
      asked(request.prompt, picked.map(die => `d${die.sides}: ${die.face}`).join(', '));
      return picked.map(die => die.index);
    },
    requestAmount: request => {
      const inlineAnswer = request.binding ? inline?.amounts.get(request.binding) : request.as ? inline?.amounts.get(request.as) : undefined;
      const value = inlineAnswer ?? Math.min(request.max, Math.max(request.min, 1));
      asked(request.prompt, String(value));
      return value;
    },
    summonEntities: request => {
      const pool = request.pools[0];
      const count = pool ? Math.max(0, Math.min(request.perAction, pool.space, request.room ?? request.perAction)) : 0;
      asked(request.prompt, pool ? `${count} ${pool.name}` : '0');
      return pool && count ? { [pool.id]: count } : {};
    },
    transform: request => {
      const forms = request.forms as unknown as Array<{ name: string; tier?: number; evolved?: unknown; hybrid?: unknown }>;
      const form = forms.find(item => (item.tier ?? 1) <= request.tier && !item.evolved && !item.hybrid) ?? forms[0];
      if (!form) return CANCELLED;
      asked(request.prompt, form.name);
      return { form: form.name, ...request.evolution && { trait: 'Strength' as const } };
    },
  };
  const own: Interactions = {
    borrowCard: () => { env.trace.push({ text: TEST_WORDS.borrowHost, tone: 'stop' }); return CANCELLED; },
    requestRoll: request => requestedRoll(env, request),
    requestChatRoll: request => {
      const contributions: RollContribution[] = [...request.base ? [{ label: request.base.label, expression: String(request.base.value) }] : [],
        { label: request.label, expression: `${request.count}d${request.sides ?? 6}${request.keep !== undefined ? `kh${request.keep}` : ''}` },
        ...request.bonus ? [{ label: request.label, expression: String(request.bonus) }] : []];
      env.chat.push({ kind: 'roll', m: rollCard(env, contributions, { label: request.label, kind: request.damage ? 'damage' : 'dice',
        ...request.damage && { source: 'damage' }, ...env.rollSource && { rollSource: env.rollSource } }) });
      env.trace.push({ text: TEST_WORDS.chatRollHost, tone: 'info' });
      return true;
    },
    requestDamage: request => {
      const c = env.box.character;
      const weapon = request.weapon !== undefined ? activeWeapons(c)[0] : undefined;
      const tags = ['damage', ...request.damageType === 'magic' ? ['magicdamage'] : [], ...request.spell ? ['spelldamage'] : []];
      const parts: RollContribution[] = weapon ? damageContributions(c, weapon, rollBonus(c, tags, weapon, true, { tags }))
        : request.dice ? [{ label: env.rollTitle ?? title, expression: `${request.dice.count}d${request.dice.sides}${request.dice.bonus ? signed(request.dice.bonus) : ''}` }]
        : [];
      if (parts.length) env.chat.push({ kind: 'roll', m: rollCard(env, parts, { kind: 'damage', source: tags.join(','),
        ...env.rollTitle && { label: env.rollTitle }, ...weapon && { weapon: weapon.name }, ...env.rollSource && { rollSource: env.rollSource } }) });
      env.trace.push({ text: TEST_WORDS.damageDialog, tone: 'info' });
      return true;
    },
  };
  if (env.box.settings.answers === 'ask') {
    const dialogs = dialogInteractions({ title });
    return { ...dialogs, ...own, ...inline && { choose: auto.choose, requestAmount: auto.requestAmount } };
  }
  return { ...auto, ...own };
}

function difficultyOf(settings: TestSettings): number | undefined {
  const value = Number(settings.difficulty);
  return settings.difficulty.trim() && Number.isInteger(value) && value > 0 ? value : undefined;
}

// ------------------------------------------------------------------------------------------------------------ runs
/** The chat report of a completed run, as the sheet posts it (`chatReport`, `formatActionReport`). */
function reportEntry(box: Sandbox, own: OwnSource, rule: Rule, result: Completed, runs: ReturnType<typeof commitRuns>): LogEntry | undefined {
  const report = runs[0]?.report;
  if (!report || silentRun(rule, report)) return undefined;
  const rollSource = automationRollSource(box.character, own.source);
  const posted = chatReport(box.character, report, rollSource, { source: own.source, rule, maxClaims: result.inviteMaxClaims });
  const rolls = result.operations.filter(op => ['roll', 'chatRoll', 'damageRoll', 'table', 'editDice', 'requestRoll'].includes(op.type)
    && op.roll !== undefined) as unknown as Array<Record<string, unknown>>;
  const message: ChatMessage = { ...sender(box), text: formatActionReport({ title: posted.title, lines: posted.lines, character: box.character.name }),
    ...posted.rollSource && { rollSource: posted.rollSource }, ...rolls.length && { automationRolls: rolls } };
  return { kind: 'chat', m: message };
}

/**
 * The roll in chat with the new Hope or Fear of an after-roll run's `rollOutcome`, as the host sets it in play (the message's
 * `outcome`; dice and total stay). Undefined when the run does not change the outcome.
 */
function outcomeChanged(posted: PostedRoll, operations: readonly Operation[]): RollMessage | undefined {
  const last = operations.filter(op => op.type === 'rollOutcome').at(-1);
  const outcome = last?.outcome === 'hope' || last?.outcome === 'fear' ? last.outcome : undefined;
  return outcome && posted.message.kind === 'duality' ? { ...posted.message, outcome } : undefined;
}

/** Notes for what the host does with a completed run in play. */
function hostNotes(rule: Rule, operations: readonly Operation[], trace: TraceEntry[], phase?: 'after', shown?: RollMessage): void {
  if (phase === 'after' && operations.some(isPostedRollChange)) {
    const others = operations.some(op => isPostedRollChange(op) && op.type !== 'rollOutcome');
    if (shown && !others) trace.push({ text: words(TEST_WORDS.postedOutcomeShown,
      { outcome: shown.outcome === 'fear' ? TEST_WORDS.outcomeFear : TEST_WORDS.outcomeHope }), tone: 'info' });
    else trace.push({ text: shown ? TEST_WORDS.postedRollPartly : TEST_WORDS.postedRollHost, tone: 'info' });
  }
  if (rule.invite) trace.push({ text: TEST_WORDS.inviteHost, tone: 'info' });
  if (rule.followUp) trace.push({ text: TEST_WORDS.followUpHost, tone: 'info' });
}

/**
 * Presses a button of the entry: the rule runs on the sample as the sheet runs it (blocker, confirmation, `runRule`, the commit
 * runs and their report), with sandbox answers and dice. What it changed becomes the sandbox's state.
 */
export async function runAction(box: Sandbox, own: OwnSource, rule: Rule): Promise<RunResult> {
  const env: RunEnv = { box, dice: new TestDice(box.settings.dice), trace: [], chat: [] };
  const label = ruleText(rule, 'label');
  const labels = sourceLabels(box.character, own.source);
  env.rollTitle = ruleRollTitle(own.source, rule, labels);
  env.rollSource = automationRollSource(box.character, own.source);
  env.trace.push({ text: words(TEST_WORDS.pressed, { label }), tone: 'info' });
  if (helpStep(rule)) { env.trace.push({ text: TEST_WORDS.helpAllyHost, tone: 'stop' }); return { status: 'blocked', trace: env.trace, chat: [] }; }
  if (deathMoveStep(rule)) { env.trace.push({ text: TEST_WORDS.deathMoveHost, tone: 'stop' }); return { status: 'blocked', trace: env.trace, chat: [] }; }
  const ctx = sandboxContext(box, sandboxInteractions(env, label), env.dice);
  return finishRun(env, ctx, own, rule, undefined, undefined);
}

async function finishRun(env: RunEnv, ctx: RuntimeContext, own: OwnSource, rule: Rule,
  event: Record<string, unknown> | undefined, posted: PostedRoll | undefined): Promise<RunResult> {
  const box = env.box;
  const condition = conditionTrace(ctx, own, rule, event);
  if (condition) env.trace.push(condition);
  const blocker = await ruleBlocker(ctx, own.source, rule, event);
  if (blocker) {
    env.trace.push({ text: words(TEST_WORDS.blocked, { reason: blocker }), tone: 'stop' });
    return { status: 'blocked', trace: env.trace, chat: env.chat };
  }
  if (rule.presentation?.confirm) {
    const text = formatText(rule.presentation.confirm, { actor: box.character.name, source: own.source.name, label: rule.label });
    env.trace.push({ text: words(TEST_WORDS.confirmed, { text }), tone: 'ask' });
  }
  const start = env.dice.rolled.length;
  const result = await runRule(ctx, own.source, rule.id, event);
  diceTrace(env.dice, start, env.trace);
  switch (result.status) {
    case 'skipped':
      env.trace.push({ text: TEST_WORDS.skipped, tone: 'stop', technical: result.reason });
      return { status: 'skipped', trace: env.trace, chat: env.chat };
    case 'cancelled':
      env.trace.push({ text: TEST_WORDS.cancelled, tone: 'stop' });
      return { status: 'cancelled', trace: env.trace, chat: env.chat };
    case 'failed':
      env.trace.push(failure(own, rule, result.diagnostics[0]));
      return { status: 'failed', trace: env.trace, chat: env.chat };
  }
  operationTrace(ctx, result.operations, env.trace);
  const runs = commitRuns(ctx, box.sources, own.source, rule, result, sourceLabels(box.character, own.source),
    { ...event && { event }, ...posted && { phase: 'after' as const, roll: posted.ref } });
  const report = reportEntry(box, own, rule, result, runs);
  if (report) env.chat.push(report);
  else env.trace.push({ text: TEST_WORDS.noReport, tone: 'info' });
  const changed = posted && outcomeChanged(posted, result.operations);
  hostNotes(rule, result.operations, env.trace, posted ? 'after' : undefined, changed);
  box.state = clone(result.state);
  if (changed) {
    env.rollUpdate = changed;
    const repost = seenRoll(box, changed);
    if (repost) env.posted = repost;
  }
  env.trace.push({ text: TEST_WORDS.finished, tone: 'ok' });
  return { status: 'completed', trace: env.trace, chat: env.chat, ...env.posted && { posted: env.posted },
    ...env.rollUpdate && { rollUpdate: env.rollUpdate } };
}

// ------------------------------------------------------------------------------------------------------------ rolls

export interface RollSituation {
  roll: RollContextData;
  meta: RollMeta;
  tags: string[];
  weapon?: Weapon;
  trait?: TraitName;
  rollSource?: RollSource;
  /** The entry's roll options for this roll, as the roll dialog shows them. */
  views: RollRuleView[];
  /** What the entry's passive behaviours add to this roll by themselves. */
  passive: RollContribution[];
  /** Who makes the roll (`rollerOf`): on the ally's roll the entry offers no options and adds nothing by itself. */
  roller: Roller;
}

const DUALITY: ReadonlySet<SituationId> = new Set(['action', 'attack', 'spellcast', 'reaction']);

/** The roll of a situation ("an attack roll with the equipped weapon"), and the entry's options for it. */
export async function rollSituation(box: Sandbox, situation: SituationId): Promise<RollSituation> {
  const roller = rollerOf(box);
  if (roller === 'ally') return allySituation(box, situation);
  const c = box.character;
  const { weapon, trait } = rollBasics(c, situation);
  const card = box.category === 'domain-cards' ? [`card:${box.entry.name}`] : [];
  const tags = situation === 'weaponDamage' ? ['damage', ...weapon?.damageType === 'magic' ? ['magicdamage'] : []]
    : situation === 'spellDamage' ? ['damage', 'spelldamage', ...card]
    : [situation === 'reaction' ? 'reaction' : 'action', `trait:${trait}`, ...situation === 'attack' ? ['attack'] : [],
      ...situation === 'spellcast' ? ['spellcast', ...card] : []];
  const rollSource = box.category === 'domain-cards' && (situation === 'spellcast' || situation === 'spellDamage') && box.own[0]
    ? automationRollSource(c, box.own[0].source) : undefined;
  const { roll, meta } = sheetRollEventFor(c, tags, weapon, rollSource, situation === 'weaponDamage' ? 'hope' : undefined);
  const ctx = sandboxContext(box);
  const views = await rollOptionViews(ctx, box.own.map(item => item.source), roll, meta, labelsOf(box));
  const withEntry = rollBonus(c, tags, weapon, true, { tags, ...rollSource && { rollSource } }).contributions;
  const without = new Set(rollBonus(box.without, tags, weapon && activeWeapons(box.without)[0], true, { tags }).contributions
    .map(part => `${part.label}|${part.expression}`));
  return { roll, meta, tags, ...weapon && { weapon }, ...trait && { trait }, ...rollSource && { rollSource }, views,
    passive: withEntry.filter(part => !without.has(`${part.label}|${part.expression}`)), roller };
}

/** The weapon and trait of a situation's roll by `c`. */
function rollBasics(c: CharacterSheet, situation: SituationId): { weapon?: Weapon; trait?: TraitName } {
  const weapon = situation === 'attack' || situation === 'weaponDamage' ? activeWeapons(c)[0] : undefined;
  const spellcast = c.traits.find(trait => trait.spellcast)?.name;
  const trait: TraitName | undefined = !DUALITY.has(situation) ? undefined
    : situation === 'attack' && weapon && TRAIT_ORDER.includes(weapon.trait) ? weapon.trait
    : situation === 'spellcast' ? spellcast ?? highestTrait(c) : highestTrait(c);
  return { ...weapon && { weapon }, ...trait && { trait } };
}

/**
 * The ally's roll of a situation. The ally's roll dialog shows only the ally's own options (the entry is on the sample's sheet),
 * so the entry offers nothing before it; its behaviours for other characters' rolls show on the roll in chat.
 */
function allySituation(box: Sandbox, situation: SituationId): RollSituation {
  const c = box.ally;
  const { weapon, trait } = rollBasics(c, situation);
  const tags = situation === 'weaponDamage' ? ['damage', ...weapon?.damageType === 'magic' ? ['magicdamage'] : []]
    : situation === 'spellDamage' ? ['damage', 'spelldamage']
    : [situation === 'reaction' ? 'reaction' : 'action', `trait:${trait}`, ...situation === 'attack' ? ['attack'] : [],
      ...situation === 'spellcast' ? ['spellcast'] : []];
  const { roll, meta } = sheetRollEventFor(c, tags, weapon, undefined, situation === 'weaponDamage' ? 'hope' : undefined);
  return { roll, meta, tags, ...weapon && { weapon }, ...trait && { trait }, views: [], passive: [], roller: 'ally' };
}

function sheetRollEventFor(c: CharacterSheet, tags: string[], weapon: Weapon | undefined, rollSource: RollSource | undefined,
  attackOutcome: 'hope' | undefined) {
  return sheetRollEvent(c, { tags, ...weapon && { weapon }, ...rollSource && { rollSource }, ...attackOutcome && { attackOutcome } });
}

/** The GM's picks of the roll options: which ones are ticked, and their inline amount and choices. */
export interface OptionPick { view: RollRuleView; checked: boolean; amount?: number; choices?: Record<string, string> }

/**
 * Makes the situation's roll with the picked options, as the roll dialog stages them: each selected (or automatic or required)
 * option runs in order from the state the previous one left, its roll changes are folded into the roll, and the roll is "posted"
 * as a chat card. The entry's automatic after-roll behaviours then run on it, as they do after a roll in play.
 */
export async function makeRoll(box: Sandbox, situation: RollSituation, picks: readonly OptionPick[], id: SituationId): Promise<RunResult> {
  const c = box.character;
  const env: RunEnv = { box, dice: new TestDice(box.settings.dice), trace: [], chat: [] };
  if (situation.roller === 'ally') return allyRoll(env, situation, id);
  env.trace.push({ text: words(TEST_WORDS.rolling, { situation: SITUATIONS[id] }), tone: 'info' });
  for (const part of situation.passive) env.trace.push({ text: words(TEST_WORDS.passivePart, { label: part.label, amount: part.expression }), tone: 'ok' });
  const base = sandboxContext(box);
  const snapshot = clone(base.state);
  let staged = base.state;
  const fold = emptyBeforeRollFold();
  const parts: RollContribution[] = [];
  const duality = DUALITY.has(id);
  for (const pick of picks) {
    const view = pick.view;
    const applies = view.activation === 'optional' ? pick.checked : true;
    if (!applies) { env.trace.push({ text: words(TEST_WORDS.optionOff, { name: view.name }), tone: 'info' }); continue; }
    if (view.blocker) { env.trace.push({ text: words(TEST_WORDS.optionBlocked, { name: view.name, reason: view.blocker }), tone: 'stop' }); continue; }
    const own = box.own.find(item => item.source.key === view.source.key)!;
    env.trace.push({ text: words(view.activation === 'optional' ? TEST_WORDS.optionOn : TEST_WORDS.optionAutomatic, { name: view.name }), tone: 'ok' });
    const inline = { amounts: new Map(view.amount ? [[view.amount.binding, pick.amount ?? view.amount.value]] : []),
      choices: new Map([...(view.choices ?? []).map(choice => [choice.binding, choice.value] as [string, string]),
        ...Object.entries(pick.choices ?? {})]) };
    const ctx = { ...sandboxContext(box, sandboxInteractions(env, view.name, inline), env.dice), state: clone(staged), rollSnapshot: snapshot };
    const condition = conditionTrace(ctx, own, view.rule, { roll: situation.roll });
    if (condition) env.trace.push(condition);
    const start = env.dice.rolled.length;
    const result = await runRule(ctx, own.source, view.rule.id, { roll: situation.roll });
    diceTrace(env.dice, start, env.trace);
    if (result.status !== 'completed') {
      env.trace.push(result.status === 'failed' ? failure(own, view.rule, result.diagnostics[0])
        : { text: result.status === 'skipped' ? TEST_WORDS.skipped : TEST_WORDS.cancelled, tone: 'stop' });
      return { status: result.status, trace: env.trace, chat: env.chat };
    }
    operationTrace(ctx, result.operations, env.trace);
    const labels = sourceLabels(c, own.source);
    const problem = foldBeforeRoll(fold, result.operations, view.name, duality);
    if (problem) {
      env.trace.push({ text: words(TEST_WORDS.blocked, { reason: problem }), tone: 'stop' });
      return { status: 'blocked', trace: env.trace, chat: env.chat };
    }
    const rollSource = automationRollSource(c, own.source);
    parts.push(...rollModifierParts(view, result.operations, labels).map(part => ({ ...part, ...rollSource && { rollSource } })));
    staged = result.state;
  }
  const bonus = rollBonus(c, situation.tags, situation.weapon, true, { tags: situation.tags, ...situation.rollSource && { rollSource: situation.rollSource } });
  let contributions: RollContribution[];
  if (duality) {
    const trait = (fold.trait && TRAIT_ORDER.find(name => name === fold.trait)) || situation.trait;
    contributions = [...dualityParts(c, trait, fold.hopeD20 ? 20 : 12, fold.fearD20 ? 20 : 12), ...bonus.contributions, ...parts];
  } else if (id === 'weaponDamage' && situation.weapon) {
    const pools = await passiveDamagePools(base, box.sources, situation.weapon.instanceId);
    contributions = [...damageContributions(c, situation.weapon, bonus, 0, pools.map(item => item.pool)), ...bonus.contributions, ...parts];
  } else {
    contributions = [...bonus.contributions, ...parts];
    env.trace.push({ text: TEST_WORDS.spellDamageBase, tone: 'info' });
  }
  if (!contributions.length) contributions = [{ label: SITUATIONS[id], expression: '0' }];
  const difficulty = duality ? fold.difficulty ?? difficultyOf(box.settings) : undefined;
  const start = env.dice.rolled.length;
  const message = rollCard(env, contributions, { kind: duality ? 'duality' : 'damage', source: situation.tags.join(','),
    ...difficulty !== undefined && { difficulty }, ...situation.weapon && { weapon: situation.weapon.name },
    ...situation.rollSource && { rollSource: situation.rollSource } });
  diceTrace(env.dice, start, env.trace);
  env.chat.push({ kind: 'roll', m: message });
  box.state = clone(staged);
  const posted = seenRoll(box, message);
  env.trace.push({ text: words(TEST_WORDS.rolled, { total: message.total }), tone: 'ok' });
  return finishRoll(env, posted);
}

/** The ally makes the situation's roll with its own sheet; the entry (on the sample's sheet) reacts to it in chat. */
async function allyRoll(env: RunEnv, situation: RollSituation, id: SituationId): Promise<RunResult> {
  const box = env.box;
  const ally = box.ally;
  env.trace.push({ text: words(TEST_WORDS.allyRolling, { ally: ally.name, name: box.character.name, situation: SITUATIONS[id] }), tone: 'info' });
  env.trace.push({ text: TEST_WORDS.allyOptions, tone: 'info' });
  const duality = DUALITY.has(id);
  const bonus = rollBonus(ally, situation.tags, situation.weapon, true, { tags: situation.tags });
  let contributions: RollContribution[] = duality ? [...dualityParts(ally, situation.trait), ...bonus.contributions]
    : id === 'weaponDamage' && situation.weapon ? [...damageContributions(ally, situation.weapon, bonus), ...bonus.contributions]
    : bonus.contributions;
  if (!contributions.length) contributions = [{ label: SITUATIONS[id], expression: '0' }];
  const difficulty = duality ? difficultyOf(box.settings) : undefined;
  const identity = allyIdentity(situation.weapon);
  const start = env.dice.rolled.length;
  const message = rollCard(env, contributions, { kind: duality ? 'duality' : 'damage', source: situation.tags.join(','),
    ...difficulty !== undefined && { difficulty }, ...situation.weapon && { weapon: situation.weapon.name }, ...allySender(box),
    ...identity && { rollIdentity: identity } });
  diceTrace(env.dice, start, env.trace);
  env.chat.push({ kind: 'roll', m: message });
  env.trace.push({ text: words(TEST_WORDS.rolled, { total: message.total }), tone: 'ok' });
  return finishRoll(env, seenRoll(box, message));
}

/** After a roll is in chat: the entry's automatic after-roll behaviours run, and the trace says what its chat card offers and why. */
async function finishRoll(env: RunEnv, posted: PostedRoll | undefined): Promise<RunResult> {
  if (posted) {
    await automaticAfterRoll(env, posted);
    const update = env.rollUpdate;
    if (update) {
      env.chat = env.chat.map(entry => entry.kind === 'roll' && entry.m.id === update.id ? { kind: 'roll', m: update } : entry);
      posted = env.posted ?? posted;
      env.rollUpdate = undefined;
    }
    env.trace.push(...await afterRollReasons(env.box, posted));
  }
  env.trace.push({ text: TEST_WORDS.finished, tone: 'ok' });
  return { status: 'completed', trace: env.trace, chat: env.chat, ...posted && { posted } };
}

async function automaticAfterRoll(env: RunEnv, posted: PostedRoll): Promise<void> {
  for (const view of await afterRollViews(env.box, posted)) {
    if (view.activation !== 'automatic' || view.blocker) continue;
    const own = env.box.own.find(item => item.source.key === view.source.key)!;
    env.trace.push({ text: words(TEST_WORDS.afterAutomatic, { name: view.name }), tone: 'ok' });
    const ctx = sandboxContext(env.box, sandboxInteractions(env, view.name), env.dice);
    await finishRun(env, ctx, own, view.rule, { roll: posted.roll }, posted);
  }
}

/** Presses an after-roll button of the entry on the roll in chat. */
export async function runAfterRoll(box: Sandbox, posted: PostedRoll, view: RollRuleView): Promise<RunResult> {
  const env: RunEnv = { box, dice: new TestDice(box.settings.dice), trace: [], chat: [] };
  const own = box.own.find(item => item.source.key === view.source.key);
  if (!own) return { status: 'failed', trace: [{ text: TEST_WORDS.changed, tone: 'stop' }], chat: [] };
  env.rollTitle = ruleRollTitle(own.source, view.rule, sourceLabels(box.character, own.source));
  env.rollSource = automationRollSource(box.character, own.source);
  env.trace.push({ text: words(TEST_WORDS.pressed, { label: view.name }), tone: 'info' });
  const ctx = sandboxContext(box, sandboxInteractions(env, view.name), env.dice);
  return finishRun(env, ctx, own, view.rule, { roll: posted.roll }, posted);
}
