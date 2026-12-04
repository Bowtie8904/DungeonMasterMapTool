// Daggerheart downtime: which moves a rest offers and what choosing them does to the sheet.
import { CharacterSheet, tierOf } from './data';
import { DiceRoll, RestKind, applyRest, armorOverflowHope, rollLocal, syncDerived } from './engine';
import { formatRestReport } from './rest-summary';
import type { CompendiumEntry } from './compendium';
import { hpHealingFloor } from './death';
import { syncAutomationState } from './automation-state';
import { clearCompanionStress, returnCompanion } from './companion';
import { sharedText } from './text-catalog';
import { restStart, rollRestTable, runRestRule, restConditionHolds, downtimeActionRules, restChoices, restRuleId, passiveRestRules, findRestRule,
  type RestAllyRun, type RestRule } from './rest-rules';
import type { ActorSnapshot } from '../automation/evaluate';

export interface RestMove { id: string; label: string; /** the move can be aimed at an ally (chat only) */ ally?: boolean; hint?: string }
export interface RestSlot { label: string; moves: RestMove[] }
export interface RestPick { move: string; ally?: boolean; /** Task J5: the answers to a v2 downtime move's choices (`choose` steps), by the step's `as`. */ choices?: Record<string, string[]> }

/** A passive benefit of the sheet that the player may switch off for this rest (e.g. not using the bedroll). */
export interface RestPassive { id: string; label: string; defaultOn: boolean }
export interface RestOptions {
  /** Overrides per passive id; absent means the passive's default. */
  passives?: Record<string, boolean>;
  ancestries?: CompendiumEntry[];
  /** Task Z2: the characters chosen for a v2 rest choice's prompted `selectTargets` step, by the choice's ID. */
  targets?: Record<string, string[]>;
}

/** Task Z2: what a rest may read beside the sheet: the other characters' host-linked copies, which its v2 rules may act on. */
export interface RestContext { actors?: Readonly<Record<string, ActorSnapshot>> }

export const MAX_SHORT_RESTS_IN_ROW = 3;

// Task TX4: the core downtime moves, labelled from texts.json (read when a dialog asks, after the texts are loaded).
const SHORT_MOVES = (): RestMove[] => [
  { id: 'tend', label: sharedText('rest.move.tend'), ally: true },
  { id: 'stress', label: sharedText('rest.move.stress') },
  { id: 'repair', label: sharedText('rest.move.repair'), ally: true },
];
const PREPARE = (): RestMove[] => [
  { id: 'prepare', label: sharedText('rest.move.prepare') },
  { id: 'prepare-group', label: sharedText('rest.move.prepareGroup') },
];
const LONG_MOVE_IDS = ['tend-all', 'stress-all', 'repair-all', 'project'];
const LONG_MOVES = (): RestMove[] => [
  { id: 'tend-all', label: sharedText('rest.move.tendAll'), ally: true },
  { id: 'stress-all', label: sharedText('rest.move.stressAll') },
  { id: 'repair-all', label: sharedText('rest.move.repairAll'), ally: true },
  { id: 'project', label: sharedText('rest.move.project') },
];

export function shortRestBlocker(c: CharacterSheet, kind: RestKind): string | null {
  return kind === 'short' && (c.shortRestsInRow ?? 0) >= MAX_SHORT_RESTS_IN_ROW
    ? sharedText('rest.blocked.shortRestsInRow', { amount: MAX_SHORT_RESTS_IN_ROW }) : null;
}

export function canTakeLongMovesInShortRest(c: CharacterSheet): boolean {
  return passiveRestRules(c).some(({ config }) => config.longMovesInShort);
}

const LONG_IDS = new Set(LONG_MOVE_IDS);
const moveKey = (id: string): string => (id === 'prepare-group' ? 'prepare' : id);

/** Why `id` cannot be chosen for slot `index` given the other picks, or null. */
export function moveBlocker(kind: RestKind, picks: RestPick[], index: number, id: string): string | null {
  const others = picks.filter((p, i) => i !== index && p.move);
  if (others.some((p) => moveKey(p.move) === moveKey(id))) return sharedText('rest.blocked.alreadyChosen');
  if (kind === 'short' && LONG_IDS.has(id) && others.some((p) => LONG_IDS.has(p.move))) return sharedText('rest.blocked.oneLongMove');
  return null;
}

/** The optional v2 rest choices of the sheet (task RD1); each can be switched off before resting. An automatic one is always on. */
export function restPassives(c: CharacterSheet, kind: RestKind): RestPassive[] {
  return restChoices(c, kind).filter(choice => choice.rule.trigger.type === 'event' && choice.rule.trigger.activation === 'optional')
    .map(choice => ({ id: restRuleId(choice), label: choice.label, defaultOn: choice.rule.trigger.type === 'event' && !!choice.rule.trigger.defaultOn }));
}

/** Task RD1: the v2 rest choices that apply to this rest: the optional ones switched on and the automatic ones. */
function v2Selected(c: CharacterSheet, kind: RestKind, o: RestOptions): RestRule[] {
  return restChoices(c, kind).filter(choice => choice.rule.trigger.type === 'event' && choice.rule.trigger.activation !== 'optional'
    || passiveOn(c, kind, o, restRuleId(choice)));
}
const restEventOf = (choice: RestRule) => choice.rule.trigger.type === 'event' ? choice.rule.trigger.event : undefined;

export function passiveOn(c: CharacterSheet, kind: RestKind, o: RestOptions, id: string): boolean {
  const p = restPassives(c, kind).find((x) => x.id === id);
  return !!p && (o.passives?.[id] ?? p.defaultOn);
}

/** Task RD1: the v2 downtime actions (`timing: "downtime"`). */
function downtimeActions(c: CharacterSheet, kind: RestKind, additional = false): RestMove[] {
  return downtimeActionRules(c, kind, additional).map((move): RestMove => ({ id: `act:${restRuleId(move)}`, label: move.label }));
}

export function availableMoves(c: CharacterSheet, kind: RestKind): RestMove[] {
  const long = kind === 'long' || canTakeLongMovesInShortRest(c);
  return [...(kind === 'short' ? SHORT_MOVES() : []), ...PREPARE(), ...(long ? LONG_MOVES() : []), ...downtimeActions(c, kind)];
}

export function restSlots(c: CharacterSheet, kind: RestKind, o: RestOptions = {}): RestSlot[] {
  const moves = availableMoves(c, kind);
  const slots: RestSlot[] = [{ label: sharedText('rest.slot.move', { number: 1 }), moves }, { label: sharedText('rest.slot.move', { number: 2 }), moves }];
  for (const { source, config } of passiveRestRules(c))
    for (let i = 0; i < (config.extraMoves ?? 0); i++) slots.push({ label: sharedText('rest.slot.extra', { source: source.name }), moves });
  for (const choice of v2Selected(c, kind, o))
    for (let i = 0; i < (choice.config.extraMoves ?? 0); i++) slots.push({ label: sharedText('rest.slot.extra', { source: choice.source.name }), moves });
  for (const move of downtimeActions(c, kind, true)) slots.push({ label: sharedText('rest.slot.additional', { move: move.label }), moves: [move] });
  return slots;
}

export interface RestDie {
  line: number;
  expression: string;
  value: number;
  resource?: 'hp' | 'stress' | 'armor';
  recovery?: number;
  cleared?: number;
  used?: boolean;
  /** Task TX4: the die's report line as data (only on a posted report's dice, `reportedRestDice`). */
  text?: RestDieText;
}

/**
 * Task TX4: a rest die's report line: `template` fills to the line with `values`, where `{roll}` is the die's shown result and
 * `{cleared}` (when the line states it) the amount it cleared. A reroll restates the line from these, never by matching its text.
 */
export interface RestDieText { template: string; values: { roll: string; cleared?: string } }

// Task TX4: while the rest's report lines are composed, a die's shown result and the amount it cleared are marked with private-use
// characters (never shown); `structureRestLines` turns them into each die's `RestDieText` and strips them.
const ROLL_MARK = '\uE000', CLEARED_MARK = '\uE001', END_MARK = '\uE002';
const markRoll = (text: string): string => `${ROLL_MARK}${text}${END_MARK}`;
const markCleared = (amount: number): string => `${CLEARED_MARK}${amount}${END_MARK}`;
const escapeTemplate = (text: string): string => text.replace(/[{}]/g, brace => brace + brace);

/** Task TX4: strips the marks of `lines` (in place) and returns the structured line of each die (null: its line shows no result). */
function structureRestLines(lines: string[], dice: readonly RestDie[]): (RestDieText | null)[] {
  const texts: (RestDieText | null)[] = dice.map(() => null);
  lines.forEach((line, index) => {
    if (!/[\uE000-\uE002]/.test(line)) return;
    const parts: Array<{ kind?: 'roll' | 'cleared'; text: string }> = [];
    for (const match of line.matchAll(/([\uE000\uE001])([^\uE000-\uE002]*)\uE002|[^\uE000-\uE002]+/g))
      parts.push(match[1] ? { kind: match[1] === ROLL_MARK ? 'roll' : 'cleared', text: match[2] } : { text: match[0] });
    lines[index] = parts.map(part => part.text).join('');
    const onLine = dice.flatMap((die, at) => die.line === index ? [at] : []);
    const rolls = parts.filter(part => part.kind === 'roll');
    const cleared = parts.filter(part => part.kind === 'cleared');
    onLine.forEach((at, k) => {
      if (!rolls[k]) return;
      const template = parts.map(part => part === rolls[k] ? '{roll}' : part === cleared[k] ? '{cleared}' : escapeTemplate(part.text)).join('');
      texts[at] = { template, values: { roll: rolls[k].text, ...cleared[k] && { cleared: cleared[k].text } } };
    });
  });
  return texts;
}

/** Task TX4: the dice of a posted rest report, each with its structured line (`RestResult.diceText`). */
export function reportedRestDice(result: RestResult): RestDie[] | undefined {
  return result.dice?.map((die, at) => result.diceText?.[at] ? { ...die, text: result.diceText[at]! } : die);
}
/**
 * `allies` (task Z2): the operations the rest's v2 rules staged on other characters, by rule run; the rest is then committed through
 * the host's rest request, which applies them to those characters' saved sheets in its transaction.
 */
export interface RestResult { lines: string[]; dice?: RestDie[]; allies?: RestAllyRun[];
  /** Task TX4: the structured line of each die (by index), sent with the report's dice (`reportedRestDice`). */
  diceText?: (RestDieText | null)[] }

export function resolveRest(c: CharacterSheet, kind: RestKind, picks: RestPick[], o: RestOptions = {}, roll: DiceRoll = rollLocal,
  context: RestContext = {}): RestResult {
  const next = structuredClone(c);
  const result = resolveRestOnSheet(next, kind, picks, o, roll, context);
  Object.assign(c, next);
  return result;
}

function resolveRestOnSheet(c: CharacterSheet, kind: RestKind, picks: RestPick[], o: RestOptions, roll: DiceRoll, context: RestContext): RestResult {
  const restBlock = shortRestBlocker(c, kind);
  if (restBlock) throw new Error(restBlock);
  // Task RD1: v2 rest rules read the rest's copy through its synced automation state (instance IDs, counters).
  syncAutomationState(c);
  // Locks from the previous brew release before this rest's healing moves.
  c.effects = c.effects.filter(e => !e.lockedHp || e.until !== 'rest');
  syncDerived(c);
  const tier = tierOf(c.level);
  const lines: string[] = [];
  if (kind === 'long') {
    const returned = returnCompanion(c);
    if (returned) lines.push(returned);
  }
  const rolledDice: RestDie[] = [];
  const slots = restSlots(c, kind, o);
  if (picks.length > slots.length) throw new Error(sharedText('rest.error.tooManyMoves'));
  picks.forEach((p, i) => {
    if (!p.move) return;
    if (!slots[i].moves.some((m) => m.id === p.move)) throw new Error(`${slots[i].label}: that move is not available`);
    const block = moveBlocker(kind, picks, i, p.move);
    if (block) throw new Error(`${slots[i].moves.find((m) => m.id === p.move)!.label}: ${block}`);
  });
  const chosen = picks.filter((p) => p.move);
  const previousEffects = new Set(c.effects.map((e) => e.id));
  // Task RD1: the v2 rest choices of this rest, read as it starts (as v1 reads its benefits), and the start every rest event reads.
  const start = restStart(c);
  const v2Choices = v2Selected(c, kind, o);
  // Task Z2: a choice that casts an action before the rest (restConfig cast) is cast by the dialog, which then switches it off.
  const uncast = v2Choices.find(choice => choice.config.cast);
  if (uncast) throw new Error(sharedText('rest.error.uncast', { source: uncast.source.name }));
  const restEvent = (extra: Record<string, unknown> = {}) => ({ rest: { kind, start, ...extra } });
  // Task Z2: the operations of the rest's v2 rules on other characters, staged on copies of their host-linked snapshots.
  const allyRuns: RestAllyRun[] = [];
  const others = (): Readonly<Record<string, ActorSnapshot>> => {
    // Each rule reads the other characters as the earlier rules of this rest left them.
    const staged: Record<string, ActorSnapshot> = structuredClone({ ...context.actors ?? {} }) as Record<string, ActorSnapshot>;
    for (const op of allyRuns.flatMap(run => run.operations)) {
      if (op.type === 'change') {
        const ref = (op.resource as { resource: { actor: string; track: 'hp' | 'stress' | 'armor' | 'hope' } }).resource;
        const actor = staged[ref.actor];
        if (!actor) continue;
        if (ref.track === 'hope') actor.tracks.hope = { ...actor.tracks.hope, current: op.after as number };
        else actor.tracks[ref.track] = { ...actor.tracks[ref.track], marked: op.after as number };
      } else if (op.type === 'removeEffect' && staged[op.holder as string])
        staged[op.holder as string].effects = staged[op.holder as string].effects.filter(effect => effect.id !== op.id);
      else if (op.type === 'applyEffect' && staged[op.holder as string]) {
        const effect = op.effect as { key: string; group?: string };
        staged[op.holder as string].effects = [...staged[op.holder as string].effects, { id: op.id as string, key: effect.key,
          source: op.source as string, ...effect.group !== undefined && { group: effect.group } }];
      }
    }
    return staged;
  };
  const v2Run = (choice: RestRule, event: Record<string, unknown>, skipCondition = false, quiet = false) => {
    const line = runRestRule(c, choice, event, (expression, clearing) => rollDie(expression, clearing).value, { skipCondition, quiet,
      actors: others(), targets: o.targets?.[restRuleId(choice)], allyRuns });
    if (line !== null) lines.push(line);
  };
  const reroll = v2Choices.some(choice => choice.config.reroll);
  const dice = (expr: string): { value: number; text: string } => {
    const first = roll(expr);
    rolledDice.push({ line: lines.length, expression: expr, value: first });
    if (!reroll) return { value: first, text: markRoll(String(first)) };
    const second = roll(expr);
    return { value: Math.max(first, second), text: markRoll(`${first}/${second}, kept ${Math.max(first, second)}`) };
  };
  const floor = (t: typeof c.hp) => t === c.hp ? hpHealingFloor(c) : 0;
  const clear = (t: typeof c.hp, n: number): number => { const k = Math.min(Math.max(0, t.on - floor(t)), Math.max(0, n)); t.on -= k; return k; };
  const recovery = (t: typeof c.hp, resource: RestDie['resource'], n: number): number => {
    const die = rolledDice[rolledDice.length - 1];
    die.resource = resource;
    die.recovery = Math.max(floor(t), t.on - n);
    die.cleared = Math.min(Math.max(0, t.on - floor(t)), Math.max(0, n));
    return clear(t, n);
  };

  /** A rest die: recorded with the line it belongs to and, for a roll whose total clears a track, the recovery it shows. */
  const rollDie = (expression: string, clearingResource?: string): { value: number; text: string } => {
    const r = dice(expression);
    if (clearingResource === 'hp' || clearingResource === 'stress' || clearingResource === 'armor') {
      const track = clearingResource === 'hp' ? c.hp : clearingResource === 'stress' ? c.stress : c.armorTrack;
      const die = rolledDice[rolledDice.length - 1];
      die.resource = clearingResource;
      die.recovery = Math.max(floor(track), track.on - r.value);
      die.cleared = Math.min(Math.max(0, track.on - floor(track)), Math.max(0, r.value));
    }
    return r;
  };
  /** Task RD1: a v2 downtime action: its steps, then its table, craft or forage (v1's order). */
  const runV2Move = (p: RestPick, v2Move: RestRule): void => {
    const line = runRestRule(c, v2Move, undefined, (expression, clearing) => rollDie(expression, clearing).value, { skipCondition: false,
      answers: p.choices, ancestries: o.ancestries, actors: others(), allyRuns });
    if (line === null) throw new Error('Downtime move no longer available');
    lines.push(line);
    if (v2Move.config.craft) lines.push(`${v2Move.source.name}: the host adds the crafted consumable to your inventory.`);
    if (v2Move.config.forage) lines.push(`${v2Move.source.name}: the host rolls for your foraged consumable.`);
    if (v2Move.config.table) rollRestTable(c, v2Move, dice, line => lines.push(line));
  };
  // Task RD1: `rest.started` choices (extra moves, rerolls), before the moves.
  for (const choice of v2Choices.filter(choice => restEventOf(choice) === 'rest.started')) v2Run(choice, restEvent());
  if (kind === 'short' && chosen.some(p => LONG_IDS.has(p.move)))
    c.effects = c.effects.filter(e => !e.consumeLongRestMove);

  for (const p of chosen) {
    const companionStressBefore = c.stress.on;
    // Task RD1: `rest.move` choices of this move (`restConfig.move`; without one, of every move) add their `bonus`.
    // The automatic rules run before the switched ones (task RD2).
    const switched = (choice: RestRule) => choice.rule.trigger.type === 'event' && choice.rule.trigger.activation === 'optional' ? 1 : 0;
    const v2Moves = v2Choices.filter(choice => restEventOf(choice) === 'rest.move' && (choice.config.move === undefined || choice.config.move === p.move))
      .sort((a, b) => switched(a) - switched(b));
    // Task RD2: a rule's condition (a modifier aimed at an ally: `event.rest.ally`) gates its bonus too, read as the move starts.
    const v2Bonuses = v2Moves.filter(choice => choice.config.bonus && (choice.rule.condition === undefined
      || restConditionHolds(c, choice, restEvent({ move: p.move, ally: !!p.ally }))));
    const bonus = v2Bonuses.reduce((n, choice) => n + (choice.config.bonus ?? 0), 0);
    const bonusNames = v2Bonuses.map(choice => choice.source.name);
    const bonusText = bonus ? `, +${bonus} ${bonusNames.join(', ')}` : '';
    switch (p.move) {
      case 'tend': {
        const r = dice(`1d4+${tier}`);
        if (p.ally) {
          lines.push(`Tend to Wounds on an ally: clears ${markCleared(r.value + bonus)} HP (1d4+${tier} = ${r.text}${bonusText})`);
        } else lines.push(`Tend to Wounds on self: clears ${markCleared(recovery(c.hp, 'hp', r.value + bonus))} HP (1d4+${tier} = ${r.text}${bonusText})`);
        break;
      }
      case 'stress': {
        const r = dice(`1d4+${tier}`);
        lines.push(`Clear Stress: clears ${markCleared(recovery(c.stress, 'stress', r.value + bonus))} Stress (1d4+${tier} = ${r.text}${bonusText})`);
        break;
      }
      case 'repair': {
        const r = dice(`1d4+${tier}`);
        if (p.ally) lines.push(`Repair Armor on an ally: clears ${markCleared(r.value + bonus)} Armor Slots (1d4+${tier} = ${r.text}${bonusText})`);
        else {
          const requested = r.value + bonus;
          const cleared = recovery(c.armorTrack, 'armor', requested);
          lines.push(`Repair Armor: clears ${markCleared(cleared)} Armor Slots (1d4+${tier} = ${r.text}${bonusText})`);
          const overflow = armorOverflowHope(c, requested, cleared);
          if (overflow) lines.push(overflow);
        }
        break;
      }
      case 'tend-all': lines.push(p.ally ? 'Tend to All Wounds on an ally' : `Tend to All Wounds: clears ${clear(c.hp, c.hp.on)} HP`); break;
      case 'stress-all': lines.push(`Clear All Stress: clears ${clear(c.stress, c.stress.on)} Stress`); break;
      case 'repair-all': lines.push(p.ally ? 'Repair All Armor on an ally' : `Repair All Armor: clears ${clear(c.armorTrack, c.armorTrack.on)} Armor Slots`); break;
      case 'project': lines.push('Works on a Project'); break;
      case 'prepare': case 'prepare-group': {
        const n = p.move === 'prepare' ? 1 : 2;
        const before = c.hope.on;
        c.hope.on = Math.min(c.hope.slots, c.hope.on + n);
        lines.push(`${p.move === 'prepare' ? 'Prepare (alone)' : 'Prepare (with others)'}: gains ${c.hope.on - before} Hope`);
        break;
      }
      default: {
        // Task RD1: a v2 downtime action: its steps, then its table, craft or forage (v1's order), as v1's downtime action below.
        const v2Move = findRestRule(c, p.move.slice(4));
        if (!v2Move) throw new Error('Downtime move no longer available');
        // Task J5: a move declared `afterRefresh` runs after the rest's own changes (below).
        if (!v2Move.config.afterRefresh) runV2Move(p, v2Move);
      }
    }
    // A move benefit with no steps or cost (a bonus or an item alone) adds no line of its own: quiet when empty.
    for (const choice of v2Moves) v2Run(choice, restEvent({ move: p.move, ally: !!p.ally }), false, true);
    const companionCleared = clearCompanionStress(c, Math.max(0, companionStressBefore - c.stress.on));
    if (companionCleared) lines.push(sharedText('companion.restClear', { companion: c.companion!.name, amount: companionCleared }));
  }

  // Task RD1: `rest.completed` choices, after the moves, before the rest's own loss, expiry and resets.
  for (const choice of v2Choices.filter(choice => restEventOf(choice) === 'rest.completed')) v2Run(choice, restEvent());

  c.shortRestsInRow = kind === 'long' ? 0 : (c.shortRestsInRow ?? 0) + 1;
  if (kind === 'long') c.longRestRevision = (c.longRestRevision ?? 0) + 1;
  const gainedEffects = c.effects.filter((e) => !previousEffects.has(e.id));
  lines.push(...applyRest(c, kind, new Set(gainedEffects.map(effect => effect.id))));
  // Effects created by a downtime move last until the next rest, not this one.
  c.effects.push(...gainedEffects.filter((e) => !c.effects.some((current) => current.id === e.id)));
  // Task RD1: `rest.ended` choices are read after the resets and run after the post-rest moves.
  const ended = v2Choices.filter(choice => restEventOf(choice) === 'rest.ended' && restConditionHolds(c, choice, restEvent()));
  // Task J5: the v2 moves declared `afterRefresh` (a brew's effects and costs are not refreshed by this rest, and its HP cost is no
  // recovery change), in the order they were picked.
  for (const p of chosen) {
    const v2Move = p.move.startsWith('act:') ? findRestRule(c, p.move.slice(4)) : undefined;
    if (v2Move?.config.afterRefresh) runV2Move(p, v2Move);
  }
  for (const choice of ended) v2Run(choice, restEvent(), true);
  syncDerived(c);
  const diceText = structureRestLines(lines, rolledDice);
  return { lines, dice: rolledDice, ...allyRuns.length && { allies: allyRuns }, ...diceText.some(Boolean) && { diceText } };
}

/**
 * Task I6: whether the rest changed the character's ancestry (a Shapeshifter downtime move). Such a rest is committed through the
 * host's rest request, which checks it as a save and refuses it visibly in the dialog (for example for a character that is not a
 * testing character), instead of a background sheet save that would leave the refused change on the open sheet.
 */
export function restChangesAncestry(before: CharacterSheet, after: CharacterSheet): boolean {
  return before.ancestry !== after.ancestry || before.ancestryFeature !== after.ancestryFeature;
}

/** One chat message; the host clips chat text at 1000 characters, so keep it compact. */
export function restSummary(c: CharacterSheet, kind: RestKind, picks: RestPick[], result: RestResult): string {
  const moves = picks.filter((p) => p.move).length;
  return formatRestReport({
    kind,
    subtitle: `${c.name} · ${moves} downtime move${moves === 1 ? '' : 's'}`,
    lines: result.lines.length ? result.lines : ['No downtime moves chosen'],
  });
}
