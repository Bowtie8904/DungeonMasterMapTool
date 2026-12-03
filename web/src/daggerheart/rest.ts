// Daggerheart downtime: which moves a rest offers and what choosing them does to the sheet.
import { CharacterSheet, TraitName, TRAIT_ORDER, tierOf } from './data';
import {
  ActionDef, Automation, DiceRoll, RestBenefit, RestKind, actionBlocker, addEffect, applyRest, armorOverflowHope, evalValue, hasFeature, rollLocal, runAction, syncDerived,
} from './engine';
import { formatRestReport } from './rest-summary';
import { formatText } from './texts';
import type { CompendiumEntry } from './compendium';
import type { AncestryChoice } from './ancestry-choice';
import { replaceAncestry } from './rules';
import { hpHealingFloor } from './death';
import { syncAutomationState } from './automation-state';
import { clearCompanionStress, companionFeatures, returnCompanion } from './companion';
import { restStart, rollRestTable, runV2RestRule, v2ConditionHolds, v2DowntimeActions, v2RestChoices, v2RestId, v2RestPassives, v2RestRule,
  type RestAllyRun, type V2RestRule } from './rest-v2';
import type { ActorSnapshot } from '../automation-v2/evaluate';

export interface RestMove { id: string; label: string; /** the move can be aimed at an ally (chat only) */ ally?: boolean; hint?: string; ancestryChoice?: ActionDef['ancestryChoice']; mutagens?: ActionDef['mutagens'] }
export interface RestSlot { label: string; moves: RestMove[] }
export interface MutagenPick { increase: TraitName; decrease: TraitName; benefits: string[] }
export interface RestPick { move: string; ally?: boolean; ancestry?: AncestryChoice; mutagens?: MutagenPick; /** Task J5: the answers to a v2 downtime move's choices (`choose` steps), by the step's `as`. */ choices?: Record<string, string[]> }

export function mutagenChoices(c: CharacterSheet, definition: NonNullable<ActionDef['mutagens']>) {
  let traitBonus = definition.traitBonus;
  let maxBenefits = 1;
  for (const [feature, value] of Object.entries(definition.traitBonusByFeature ?? {})) if (hasFeature(c, feature)) traitBonus = value;
  for (const [feature, value] of Object.entries(definition.maxBenefitsByFeature ?? {})) if (hasFeature(c, feature)) maxBenefits = value;
  return { traitBonus, maxBenefits, benefits: definition.benefits.filter(b => !b.requiresFeature || hasFeature(c, b.requiresFeature)) };
}

function brewMutagens(c: CharacterSheet, source: Source, action: ActionDef, pick?: MutagenPick): string {
  const definition = action.mutagens!;
  const options = mutagenChoices(c, definition);
  if (!pick || !TRAIT_ORDER.includes(pick.increase) || !TRAIT_ORDER.includes(pick.decrease) || pick.increase === pick.decrease)
    throw new Error('Mutagens: choose two different traits to increase and decrease.');
  if (!pick.benefits.length || pick.benefits.length > options.maxBenefits || new Set(pick.benefits).size !== pick.benefits.length
      || pick.benefits.some(id => !options.benefits.some(b => b.id === id)))
    throw new Error(`Mutagens: choose 1-${options.maxBenefits} distinct available benefits.`);
  const cost = pick.benefits.length > 1 ? definition.extraBenefitCost : undefined;
  const result = runAction(c, source.key, source.automation, { ...action, cost }, source.name, rollLocal, 'rest');
  if (result === null) throw new Error(actionBlocker(c, source.key, source.automation, { ...action, cost }, 'rest') ?? 'Mutagens could not be brewed.');
  addEffect(c, { name: 'Mutagens', kind: 'buff', until: 'rest',
    text: `+${options.traitBonus} ${pick.increase}, -${options.traitBonus} ${pick.decrease}.`,
    modifiers: [{ stat: `trait.${pick.increase}`, value: options.traitBonus }, { stat: `trait.${pick.decrease}`, value: -options.traitBonus }],
  }, source.name);
  for (const id of pick.benefits) addEffect(c, structuredClone(options.benefits.find(b => b.id === id)!.effect), source.name);
  const hpCost = evalValue(cost?.hp, c);
  if (hpCost > 0) addEffect(c, { name: 'Volatile Toxins', kind: 'debuff', until: 'rest', lockedHp: hpCost,
    text: c.features.find(f => f.name === 'Volatile Toxins')?.text ?? 'This marked HP cannot be cleared until your next rest.' }, 'Volatile Toxins');
  return `${result}; +${options.traitBonus} ${pick.increase}, -${options.traitBonus} ${pick.decrease}; ${pick.benefits.map(id => options.benefits.find(b => b.id === id)!.effect.name).join(', ')}`;
}

/** A passive benefit of the sheet that the player may switch off for this rest (e.g. not using the bedroll). */
export interface RestPassive { id: string; label: string; defaultOn: boolean }
export interface RestOptions {
  allies?: Record<string, string>;
  /** Overrides per passive id; absent means the passive's default. */
  passives?: Record<string, boolean>;
  ancestries?: CompendiumEntry[];
  /** Task Z2: the characters chosen for a v2 rest choice's prompted `selectTargets` step, by the choice's ID. */
  targets?: Record<string, string[]>;
}

/** Task Z2: what a rest may read beside the sheet: the other characters' host-linked copies, which its v2 rules may act on. */
export interface RestContext { actors?: Readonly<Record<string, ActorSnapshot>> }

export const MAX_SHORT_RESTS_IN_ROW = 3;

const SHORT_MOVES: RestMove[] = [
  { id: 'tend', label: 'Tend to Wounds (1d4+Tier HP)', ally: true },
  { id: 'stress', label: 'Clear Stress (1d4+Tier)' },
  { id: 'repair', label: 'Repair Armor (1d4+Tier Armor Slots)', ally: true },
];
const PREPARE: RestMove[] = [
  { id: 'prepare', label: 'Prepare (alone): gain 1 Hope' },
  { id: 'prepare-group', label: 'Prepare (with others): gain 2 Hope' },
];
const LONG_MOVES: RestMove[] = [
  { id: 'tend-all', label: 'Tend to All Wounds (clear all HP)', ally: true },
  { id: 'stress-all', label: 'Clear All Stress' },
  { id: 'repair-all', label: 'Repair All Armor', ally: true },
  { id: 'project', label: 'Work on a Project' },
];

import { activeCardSources, actorAutomationAvailable } from './copycat';

interface Source { key: string; name: string; automation: Automation; item?: CharacterSheet['inventory'][number] }
function sources(c: CharacterSheet): Source[] {
  const out: Source[] = [];
  const add = (key: string, name: string, automation: Automation | undefined, item?: Source['item']) => {
    if (automation) out.push({ key, name, automation, item });
  };
  for (const f of [...c.features, ...companionFeatures(c), ...c.heritage]) add(`feat:${f.name}`, f.name, f.automation);
  for (const effect of c.effects) {
    if (!actorAutomationAvailable(effect.sourceActorId)) continue;
    if (effect.actions?.length || effect.rest) add(`effect:${effect.id}`, effect.name, { actions: effect.actions, rest: effect.rest });
  }
  for (const source of activeCardSources(c)) add(source.key, source.name, source.auto);
  for (const i of c.inventory.filter((i) => i.qty > 0)) add(`item:${i.name}`, i.name, i.automation, i);
  for (const w of c.activeWeapons) add(`weapon:${w.name}`, w.name, w.automation);
  if (c.activeArmor) add(`armor:${c.activeArmor.name}`, c.activeArmor.name, c.activeArmor.automation);
  return out;
}

function consume(s: Source): void {
  if (!s.item || s.item.qty <= 0) throw new Error(`${s.name}: no item left to consume`);
  s.item.qty--;
}

export function shortRestBlocker(c: CharacterSheet, kind: RestKind): string | null {
  return kind === 'short' && (c.shortRestsInRow ?? 0) >= MAX_SHORT_RESTS_IN_ROW
    ? `The party has taken ${MAX_SHORT_RESTS_IN_ROW} short rests in a row and must take a long rest next.` : null;
}

export function canTakeLongMovesInShortRest(c: CharacterSheet): boolean {
  return sources(c).some((s) => s.automation.rest?.longMovesInShort) || v2RestPassives(c).some(({ config }) => config.longMovesInShort);
}

const LONG_IDS = new Set(LONG_MOVES.map((m) => m.id));
const moveKey = (id: string): string => (id === 'prepare-group' ? 'prepare' : id);

/** Why `id` cannot be chosen for slot `index` given the other picks, or null. */
export function moveBlocker(kind: RestKind, picks: RestPick[], index: number, id: string): string | null {
  const others = picks.filter((p, i) => i !== index && p.move);
  if (others.some((p) => moveKey(p.move) === moveKey(id))) return 'already chosen';
  if (kind === 'short' && LONG_IDS.has(id) && others.some((p) => LONG_IDS.has(p.move))) return 'only one long-rest move per short rest';
  return null;
}

/** Passive benefits and optional extras of the sheet; each can be switched off before resting. */
export function restPassives(c: CharacterSheet, kind: RestKind): RestPassive[] {
  return [...benefits(c, kind).map(({ s, b, id }) => ({ id, label: `${s.name}: ${b.texts?.button ? formatText(b.texts.button, { source: s.name, label: b.label }) : b.label}`, defaultOn: b.defaultOn })),
    // Task RD1: the optional v2 rest choices; an automatic one is always on and is not offered.
    ...v2RestChoices(c, kind).filter(choice => choice.rule.trigger.type === 'event' && choice.rule.trigger.activation === 'optional')
      .map(choice => ({ id: v2RestId(choice), label: choice.label, defaultOn: choice.rule.trigger.type === 'event' && !!choice.rule.trigger.defaultOn }))];
}

/** Task RD1: the v2 rest choices that apply to this rest: the optional ones switched on and the automatic ones. */
function v2Selected(c: CharacterSheet, kind: RestKind, o: RestOptions): V2RestRule[] {
  return v2RestChoices(c, kind).filter(choice => choice.rule.trigger.type === 'event' && choice.rule.trigger.activation !== 'optional'
    || passiveOn(c, kind, o, v2RestId(choice)));
}
const restEventOf = (choice: V2RestRule) => choice.rule.trigger.type === 'event' ? choice.rule.trigger.event : undefined;

function benefits(c: CharacterSheet, kind: RestKind): Array<{ s: Source; b: RestBenefit; id: string }> {
  return sources(c).flatMap((s) => (s.automation.rest?.passives ?? [])
    .filter((b) => (!b.rest || b.rest === kind) && !actionBlocker(c, s.key, s.automation, b, 'rest'))
    .map((b) => ({ s, b, id: `${s.key}|${b.id}` })));
}
export function passiveOn(c: CharacterSheet, kind: RestKind, o: RestOptions, id: string): boolean {
  const p = restPassives(c, kind).find((x) => x.id === id);
  return !!p && (o.passives?.[id] ?? p.defaultOn);
}

function downtimeActions(c: CharacterSheet, kind: RestKind, additional = false): RestMove[] {
  return sources(c).flatMap((s): RestMove[] => (s.automation.actions ?? [])
    .filter((a) => a.timing === 'downtime' && !!a.downtime?.additional === additional
      && (!a.downtime?.rest || a.downtime.rest === kind) && !actionBlocker(c, s.key, s.automation, a, 'rest'))
    .map((a) => ({ id: `act:${s.key}|${a.id}`, label: `${s.name}: ${a.texts?.button ? formatText(a.texts.button, { source: s.name, label: a.label }) : a.label}`, ancestryChoice: a.ancestryChoice, mutagens: a.mutagens })))
    // Task RD1: v2 downtime actions (`timing: "downtime"`).
    .concat(v2DowntimeActions(c, kind, additional).map((move): RestMove => ({ id: `act:${v2RestId(move)}`, label: move.label })));
}

export function availableMoves(c: CharacterSheet, kind: RestKind): RestMove[] {
  const long = kind === 'long' || canTakeLongMovesInShortRest(c);
  return [...(kind === 'short' ? SHORT_MOVES : []), ...PREPARE, ...(long ? LONG_MOVES : []), ...downtimeActions(c, kind)];
}

export function restSlots(c: CharacterSheet, kind: RestKind, o: RestOptions = {}): RestSlot[] {
  const moves = availableMoves(c, kind);
  const slots: RestSlot[] = [{ label: 'Move 1', moves }, { label: 'Move 2', moves }];
  for (const s of sources(c)) {
    for (let i = 0; i < (s.automation.rest?.extraMoves ?? 0); i++) slots.push({ label: `Extra move (${s.name})`, moves });
  }
  for (const { source, config } of v2RestPassives(c))
    for (let i = 0; i < (config.extraMoves ?? 0); i++) slots.push({ label: `Extra move (${source.name})`, moves });
  for (const { s, b, id } of benefits(c, kind)) {
    if (passiveOn(c, kind, o, id)) {
      for (let i = 0; i < (b.extraMoves ?? 0); i++) slots.push({ label: `Extra move (${s.name})`, moves });
    }
  }
  for (const choice of v2Selected(c, kind, o))
    for (let i = 0; i < (choice.config.extraMoves ?? 0); i++) slots.push({ label: `Extra move (${choice.source.name})`, moves });
  for (const move of downtimeActions(c, kind, true)) slots.push({ label: `Additional move (${move.label})`, moves: [move] });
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
}
/**
 * `allies` (task Z2): the operations the rest's v2 rules staged on other characters, by rule run; the rest is then committed through
 * the host's rest request, which applies them to those characters' saved sheets in its transaction.
 */
export interface RestResult { lines: string[]; dice?: RestDie[]; allies?: RestAllyRun[] }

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
  const hpBefore = c.hp.on;
  const stressBefore = c.stress.on;
  const armorBefore = c.armorTrack.on;
  const hopeBefore = c.hope.on;
  const slots = restSlots(c, kind, o);
  if (picks.length > slots.length) throw new Error('Too many downtime moves chosen');
  picks.forEach((p, i) => {
    if (!p.move) return;
    if (!slots[i].moves.some((m) => m.id === p.move)) throw new Error(`${slots[i].label}: that move is not available`);
    const block = moveBlocker(kind, picks, i, p.move);
    if (block) throw new Error(`${slots[i].moves.find((m) => m.id === p.move)!.label}: ${block}`);
  });
  const chosen = picks.filter((p) => p.move);
  const previousEffects = new Set(c.effects.map((e) => e.id));
  const selected = benefits(c, kind).filter(({ id }) => passiveOn(c, kind, o, id));
  for (const { b, id } of selected) if (b.chooseAlly && !o.allies?.[id]) throw new Error('Recovery: choose an ally.');
  if (selected.some(({ b }) => b.castBeforeRest)) throw new Error('Cast the selected Safe Haven before resolving downtime.');
  // Task RD1: the v2 rest choices of this rest, read as it starts (as v1 reads its benefits), and the start every rest event reads.
  const start = restStart(c);
  const v2Choices = v2Selected(c, kind, o);
  // Task Z2: a choice that casts an action before the rest (restConfig cast) is cast by the dialog, which then switches it off.
  const uncast = v2Choices.find(choice => choice.config.cast);
  if (uncast) throw new Error(`Cast the selected ${uncast.source.name} before resolving downtime.`);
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
  const v2Run = (choice: V2RestRule, event: Record<string, unknown>, skipCondition = false, quiet = false) => {
    const line = runV2RestRule(c, choice, event, (expression, clearing) => rollDie(expression, clearing).value, { skipCondition, quiet,
      actors: others(), targets: o.targets?.[v2RestId(choice)], allyRuns });
    if (line !== null) lines.push(line);
  };
  const reroll = selected.some(({ b }) => b.reroll) || v2Choices.some(choice => choice.config.reroll);
  const dice = (expr: string): { value: number; text: string } => {
    const first = roll(expr);
    rolledDice.push({ line: lines.length, expression: expr, value: first });
    if (!reroll) return { value: first, text: String(first) };
    const second = roll(expr);
    return { value: Math.max(first, second), text: `${first}/${second}, kept ${Math.max(first, second)}` };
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
  const execute = (s: Source, action: ActionDef): void => {
    if (action.hostOwned) return;
    const rolls: string[] = [];
    const result = runAction(c, s.key, s.automation, action, `${s.name}: ${action.label}`, (expression, clearingResource) => {
      const r = rollDie(expression, clearingResource);
      rolls.push(`${expression} = ${r.text}`);
      return r.value;
    }, 'rest');
    if (result === null) throw new Error(`${s.name}: ${actionBlocker(c, s.key, s.automation, action, 'rest') ?? 'move could not be used'}`);
    lines.push(`${result}${rolls.length ? ` (${rolls.join('; ')})` : ''}`);
  };
  /** Task RD1: a v2 downtime action: its steps, then its table, craft or forage (v1's order). */
  const runV2Move = (p: RestPick, v2Move: V2RestRule): void => {
    const line = runV2RestRule(c, v2Move, undefined, (expression, clearing) => rollDie(expression, clearing).value, { skipCondition: false,
      answers: p.choices, ancestries: o.ancestries, actors: others(), allyRuns });
    if (line === null) throw new Error('Downtime move no longer available');
    lines.push(line);
    if (v2Move.config.craft) lines.push(`${v2Move.source.name}: the host adds the crafted consumable to your inventory.`);
    if (v2Move.config.forage) lines.push(`${v2Move.source.name}: the host rolls for your foraged consumable.`);
    if (v2Move.config.table) rollRestTable(c, v2Move, dice, line => lines.push(line));
  };
  for (const { s, b } of selected.filter(({ b }) => b.extraMoves)) {
    execute(s, b);
    if (b.consumeItem) consume(s);
  }
  // Task RD1: `rest.started` choices (extra moves, rerolls), after v1's extra-move benefits and before the moves.
  for (const choice of v2Choices.filter(choice => restEventOf(choice) === 'rest.started')) v2Run(choice, restEvent());
  const modifiers = sources(c).flatMap((s) => (s.automation.rest?.modifiers ?? []).map((m) => ({ s, m })));
  if (kind === 'short' && chosen.some(p => LONG_IDS.has(p.move)))
    c.effects = c.effects.filter(e => !e.consumeLongRestMove);

  for (const p of chosen) {
    const companionStressBefore = c.stress.on;
    const applicable = modifiers.filter(({ m }) => m.move === p.move
      && (!m.rest || m.rest === kind) && (!m.target || (m.target === 'ally' && p.ally)));
    const moveBenefits = selected.filter(({ b }) => b.move === p.move);
    // Task RD1: `rest.move` choices of this move (`restConfig.move`; without one, of every move) add their `bonus` like v1's.
    // v1 runs its always-on modifiers before the switched benefits of the move: the automatic rules run first (task RD2).
    const switched = (choice: V2RestRule) => choice.rule.trigger.type === 'event' && choice.rule.trigger.activation === 'optional' ? 1 : 0;
    const v2Moves = v2Choices.filter(choice => restEventOf(choice) === 'rest.move' && (choice.config.move === undefined || choice.config.move === p.move))
      .sort((a, b) => switched(a) - switched(b));
    // Task RD2: a rule's condition (a modifier aimed at an ally: `event.rest.ally`) gates its bonus too, read as the move starts.
    const v2Bonuses = v2Moves.filter(choice => choice.config.bonus && (choice.rule.condition === undefined
      || v2ConditionHolds(c, choice, restEvent({ move: p.move, ally: !!p.ally }))));
    const bonus = applicable.reduce((n, { m }) => n + (m.bonus ?? 0), 0)
      + moveBenefits.reduce((n, { b }) => n + (b.bonus ?? 0), 0) + v2Bonuses.reduce((n, choice) => n + (choice.config.bonus ?? 0), 0);
    const bonusNames = [...applicable.filter(({ m }) => m.bonus).map(({ s }) => s.name),
      ...moveBenefits.filter(({ b }) => b.bonus).map(({ s }) => s.name), ...v2Bonuses.map(choice => choice.source.name)];
    const bonusText = bonus ? `, +${bonus} ${bonusNames.join(', ')}` : '';
    switch (p.move) {
      case 'tend': {
        const r = dice(`1d4+${tier}`);
        if (p.ally) {
          lines.push(`Tend to Wounds on an ally: clears ${r.value + bonus} HP (1d4+${tier} = ${r.text}${bonusText})`);
        } else lines.push(`Tend to Wounds on self: clears ${recovery(c.hp, 'hp', r.value + bonus)} HP (1d4+${tier} = ${r.text}${bonusText})`);
        break;
      }
      case 'stress': {
        const r = dice(`1d4+${tier}`);
        lines.push(`Clear Stress: clears ${recovery(c.stress, 'stress', r.value + bonus)} Stress (1d4+${tier} = ${r.text}${bonusText})`);
        break;
      }
      case 'repair': {
        const r = dice(`1d4+${tier}`);
        if (p.ally) lines.push(`Repair Armor on an ally: clears ${r.value + bonus} Armor Slots (1d4+${tier} = ${r.text}${bonusText})`);
        else {
          const requested = r.value + bonus;
          const cleared = recovery(c.armorTrack, 'armor', requested);
          lines.push(`Repair Armor: clears ${cleared} Armor Slots (1d4+${tier} = ${r.text}${bonusText})`);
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
        const v2Move = v2RestRule(c, p.move.slice(4));
        if (v2Move) {
          // Task J5: a move declared `afterRefresh` runs after the rest's own changes (below), as v1 brews its mutagens after them.
          if (!v2Move.config.afterRefresh) runV2Move(p, v2Move);
          break;
        }
        const [key, actionId] = p.move.slice(4).split('|');
        const s = sources(c).find((x) => x.key === key);
        const a = s?.automation.actions?.find((x) => x.id === actionId);
        if (!s || !a) throw new Error('Downtime move no longer available');
        if (a.mutagens) break; // Brew after refreshing this rest, so new effects/costs survive.
        if (a.ancestryChoice) {
          if (!p.ancestry || !o.ancestries) throw new Error('Choose an ancestry feature for this downtime move.');
          if (a.ancestryChoice === 'feature' && p.ancestry.ancestry !== c.ancestry) throw new Error('Only Skin Deep must choose a feature of your current ancestry.');
          if (a.ancestryChoice === 'feature' && p.ancestry.feature === c.ancestryFeature) throw new Error('Choose a different ancestry feature.');
          replaceAncestry(o.ancestries, c, p.ancestry.ancestry, p.ancestry.feature);
          lines.push(`${s.name}: ${c.ancestry} - ${c.ancestryFeature}`);
        }
        execute(s, a);
        const table = a.downtime?.table;
        if (a.downtime?.craft) lines.push(`${s.name}: the host adds the crafted consumable to your inventory.`);
        if (table?.forage) lines.push(`${s.name}: the host rolls for your foraged consumable.`);
        else if (table) {
          const evaluate = (expression: string) => expression.replace(/@[a-z]+/gi, (value) => String(evalValue(value, c)));
          const countRoll = table.repeat ? dice(evaluate(table.repeat)) : null;
          const count = countRoll ? Math.max(0, Math.floor(countRoll.value)) : 1;
          if (count > 100) throw new Error('Downtime table exceeds 100 results');
          if (countRoll) lines.push(`${s.name}: ${table.repeat} = ${countRoll.text}; ${count} results`);
          for (let i = 0; i < count; i++) {
            const r = dice(evaluate(table.expression));
            const outcome = table.outcomes[Math.max(0, Math.min(table.outcomes.length - 1, r.value - 1))];
            if (!outcome) throw new Error(`${s.name}: empty downtime roll table`);
            lines.push(`${s.name}: ${table.expression} = ${r.text}: ${outcome}`);
          }
        }
        if (a.downtime?.consumeItem || s.item?.type === 'consumable') consume(s);
      }
    }
    for (const { s, m } of applicable) {
      if (m.steps?.length) execute(s, { id: `modifier:${p.move}`, label: 'Rest move benefit', steps: m.steps });
      if (m.note) lines.push(`${s.name}: ${m.note}`);
    }
    for (const { s, b } of moveBenefits) {
      if (b.steps?.length || b.cost) execute(s, b);
      if (b.consumeItem) consume(s);
    }
    // v1 runs a move benefit only when it has steps or a cost (a bonus or an item alone adds no line of its own): quiet when empty.
    for (const choice of v2Moves) v2Run(choice, restEvent({ move: p.move, ally: !!p.ally }), false, true);
    const companionCleared = clearCompanionStress(c, Math.max(0, companionStressBefore - c.stress.on));
    if (companionCleared) lines.push(`${c.companion!.name}: clears ${companionCleared} Stress with your downtime move.`);
  }

  for (const { s, b } of selected.filter(({ b }) => !b.extraMoves && !b.move && !b.reroll && b.condition !== 'noRecovery')) {
    if (b.chooseAlly) continue; // The host pays and grants cross-character benefits atomically.
    if (b.condition === 'armorMarked' && c.armorTrack.on === 0) continue;
    if (b.condition === 'noArmorMarked' && armorBefore > 0) continue;
    if (b.minHope && hopeBefore < b.minHope) { lines.push(`${s.name}: requires ${b.minHope} Hope; skipped.`); continue; }
    execute(s, b);
    if (b.consumeItem) consume(s);
  }
  // Task RD1: `rest.completed` choices, after the moves and v1's other benefits, before the rest's own loss, expiry and resets.
  for (const choice of v2Choices.filter(choice => restEventOf(choice) === 'rest.completed')) v2Run(choice, restEvent());

  c.shortRestsInRow = kind === 'long' ? 0 : (c.shortRestsInRow ?? 0) + 1;
  if (kind === 'long') c.longRestRevision = (c.longRestRevision ?? 0) + 1;
  const gainedEffects = c.effects.filter((e) => !previousEffects.has(e.id));
  if (c.effects.some(e => e.surgeResource)) lines.push('Wild Surge ends at rest: mark an additional Stress.');
  lines.push(...applyRest(c, kind, new Set(gainedEffects.map(effect => effect.id))));
  // Effects created by a downtime move last until the next rest, not this one.
  c.effects.push(...gainedEffects.filter((e) => !c.effects.some((current) => current.id === e.id)));
  const noRecovery = c.hp.on === hpBefore && c.stress.on === stressBefore;
  // Task RD1: `rest.ended` choices are read after the resets (where v1 reads noRecovery) and run after the post-rest brews, as v1's.
  const ended = v2Choices.filter(choice => restEventOf(choice) === 'rest.ended' && v2ConditionHolds(c, choice, restEvent()));
  for (const p of chosen) {
    const move = slots.flatMap(slot => slot.moves).find(m => m.id === p.move);
    if (!move?.mutagens) continue;
    const [key, actionId] = p.move.slice(4).split('|');
    const source = sources(c).find(s => s.key === key)!;
    const action = source.automation.actions!.find(a => a.id === actionId)!;
    lines.push(brewMutagens(c, source, action, p.mutagens));
  }
  // Task J5: the v2 moves declared `afterRefresh` (a brew's effects and costs are not refreshed by this rest, and its HP cost is no
  // recovery change), in the order they were picked.
  for (const p of chosen) {
    const v2Move = p.move.startsWith('act:') ? v2RestRule(c, p.move.slice(4)) : undefined;
    if (v2Move?.config.afterRefresh) runV2Move(p, v2Move);
  }
  if (noRecovery) {
    for (const { s, b } of selected.filter(({ b }) => b.condition === 'noRecovery')) execute(s, b);
  }
  for (const choice of ended) v2Run(choice, restEvent(), true);
  syncDerived(c);
  return { lines, dice: rolledDice, ...allyRuns.length && { allies: allyRuns } };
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
