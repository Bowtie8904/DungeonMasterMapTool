import { describe, expect, it, vi } from 'vitest';
import type { ActorSnapshot, RollData } from '../../automation/evaluate';
import { rollEventContext, rollEventData } from '../../automation/roll-event';
import { evaluateExpression, runRule, type Operation, type RuntimeContext, type RuntimeSource, type WorkflowState } from '../../automation/runtime';
import type { Automation, Category, Rule, Step } from '../../automation/schema';
import {
  actionReport, applyAfterRoll, commitRun, emptyBeforeRollFold, foldAfterRoll, foldBeforeRoll, FOLDED_OPERATIONS,
  isPostedRollChange, needsCommit, passiveDamagePools, postedRollChange, resourceViews, rollOptionViews, rollTriggerViews, rollVotes, ruleRollTitle,
  probe, runAndCommit, type Completed, type CommitRequest,
} from './surfaces';
import { validateCatalog } from '../../automation/validate';
import { withTexts } from '../../test-support/automation-texts';
import { sharedText } from '../text-catalog';
import { trackCountText } from '../texts';

const traits = { Agility: 2, Strength: 1, Finesse: 0, Instinct: 1, Presence: 0, Knowledge: 3 };
const actor = (id: string): ActorSnapshot => ({
  id, name: id[0].toUpperCase() + id.slice(1), level: 3, tier: 2,
  base: { proficiency: 2, spellcast: 3, traits },
  stats: { proficiency: 2, spellcast: 3, evasion: 10, armorScore: 3, majorThreshold: 8, severeThreshold: 15, traits },
  tracks: { hp: { marked: 1, max: 6 }, stress: { marked: 0, max: 6 }, armor: { marked: 0, max: 3 }, hope: { current: 3, max: 6 } },
  effects: [],
});

const state = (): WorkflowState => ({ actors: { hero: actor('hero') }, fear: { value: 2, max: 12 }, sources: {}, quantities: {} });

function context(extra: Partial<RuntimeContext> = {}): RuntimeContext {
  let ids = 0;
  return {
    actor: 'hero', character: { class: 'Guardian', subclass: 'Stalwart', ancestries: ['Human'], community: 'Highborne' },
    queries: { hasFeature: () => false, hasSheetFeature: () => false, hasCard: () => false, inLoadout: () => false, equipped: () => false,
      loadoutCount: () => 0, cardCount: () => 0, weaponDie: () => 0 },
    state: state(), createId: () => `effect-${++ids}`, ...extra,
  };
}

function source(automation: Automation, options: { key?: string; name?: string; category?: Category; raw?: boolean } = {}): RuntimeSource {
  const category = options.category ?? 'classes';
  // The rules carry their required texts, as the source shows them.
  withTexts(automation, options.name ?? 'Source');
  if (!options.raw)
    validateCatalog({ format: 'dmmap-daggerheart', version: 2, category, entries: [{ id: 'src', name: 'Source', automation }] });
  return { key: options.key ?? 'src-1', kind: category === 'weapons' ? 'weapon' : 'feature', id: 'src',
    name: options.name ?? 'Source', category, automation };
}

const labels = { actor: 'Hero' };
const passive = (steps: Step[], extra: Partial<Rule> = {}): Rule => ({ id: 'setup', trigger: { type: 'passive' }, steps, ...extra });
const before = (id: string, steps: Step[], extra: Partial<Rule> = {}, activation: 'optional' | 'required' | 'automatic' = 'optional'): Rule =>
  ({ id, label: id, trigger: { type: 'roll', phase: 'before', on: 'any', activation }, steps, ...extra });
const after = (id: string, steps: Step[], extra: Partial<Rule> = {}): Rule =>
  ({ id, label: id, trigger: { type: 'roll', phase: 'after', on: 'any', activation: 'optional' }, steps, ...extra });
const spendHope: Step = { type: 'spend', resource: { track: 'hope' }, amount: 1 };
const op = (type: string, fields: Record<string, unknown> = {}) => ({ type, source: 'src-1', ...fields }) as Operation;
const duality = (operation: string, fields: Record<string, unknown> = {}) => op('dualityDice', { operation, ...fields });
const actionRoll = () => rollEventContext({ kind: 'action', tags: ['trait:Agility', 'action'] });
const damageRoll = () => rollEventContext({ kind: 'damage', tags: ['damage'] });
const meta = { actor: 'hero' };

async function completed(ctx: RuntimeContext, src: RuntimeSource, rule: string, event?: Record<string, unknown>): Promise<Completed> {
  const result = await runRule(ctx, src, rule, event);
  if (result.status !== 'completed') throw new Error(`Expected completion, got ${JSON.stringify(result)}`);
  return result;
}

describe('v2 surfaces: commit runs', () => {
  it('moves every folded roll operation out of the committed result and keeps the full report', async () => {
    expect([...FOLDED_OPERATIONS].sort()).toEqual(['damageRules', 'dualityDice', 'experienceCost', 'outgoingDamage', 'requestChatRoll', 'requestDamage', 'rollDifficulty', 'rollModifier', 'rollOutcome', 'rollTrait', 'summonEntities']);
    const rule = before('boost', [spendHope, { type: 'rollModifier', value: 2 }, { type: 'rollDifficulty', value: 14 },
      { type: 'dualityDice', operation: 'advantage' }]);
    const src = source({ rules: [rule] });
    const ctx = context();
    const event = { roll: actionRoll() };
    const result = await completed(ctx, src, 'boost', event);
    const run = commitRun(ctx, src, rule, result, labels, { label: 'Boost', event, phase: 'before' });
    expect([run.rule, run.label, run.phase, run.event, run.before]).toEqual(['boost', 'Boost', 'before', event, ctx.state]);
    expect(run.result.operations.map(item => item.type)).toEqual(['spend']);
    expect(run.folded.map(item => item.type)).toEqual(['rollModifier', 'rollDifficulty', 'dualityDice']);
    expect(run.report.lines).toEqual([sharedText('report.spent', { cost: trackCountText('hope', 1) }), sharedText('report.rollModifier', { amount: '+2' })]);
    expect(result.operations).toHaveLength(4);
  });

  it('needs a commit only when some run has state changes', async () => {
    const rule = before('boost', [{ type: 'rollModifier', value: 1 }]);
    const paid = before('paid', [spendHope]);
    const src = source({ rules: [rule, paid] });
    const ctx = context();
    const event = { roll: actionRoll() };
    const free = commitRun(ctx, src, rule, await completed(ctx, src, 'boost', event), labels);
    const cost = commitRun(ctx, src, paid, await completed(ctx, src, 'paid', event), labels);
    const request = (...runs: typeof free[]): CommitRequest => ({ actor: 'hero', sources: [src], label: 'x', runs });
    expect(needsCommit(request())).toBe(false);
    expect(needsCommit(request(free))).toBe(false);
    expect(needsCommit(request(free, cost))).toBe(true);
    expect(free.label).toBe('boost');
  });
});

describe('v2 surfaces: runAndCommit', () => {
  const rules = [
    { id: 'act', label: 'Act', trigger: { type: 'action' }, steps: [spendHope] } satisfies Rule,
    before('fold', [{ type: 'rollModifier', value: 1 }]),
  ];

  it('blocks a completed result through check without committing', async () => {
    const src = source({ rules });
    const commit = vi.fn(async () => true);
    const check = vi.fn(() => 'Not here.');
    expect(await runAndCommit(context(), [src], src, rules[0], labels, commit, { check }))
      .toEqual({ status: 'blocked', message: 'Not here.' });
    expect(check).toHaveBeenCalledWith(expect.objectContaining({ status: 'completed' }));
    expect(commit).not.toHaveBeenCalled();
  });

  it('applies a result with only folded operations without calling commit', async () => {
    const src = source({ rules });
    const commit = vi.fn(async () => true);
    const outcome = await runAndCommit(context(), [src], src, rules[1], labels, commit,
      { event: { roll: actionRoll() }, phase: 'before', check: () => undefined });
    expect(outcome.status).toBe('applied');
    expect(commit).not.toHaveBeenCalled();
  });

  it('commits one run and reports a declined commit', async () => {
    const src = source({ rules });
    const commit = vi.fn(async (_request: CommitRequest) => false);
    const outcome = await runAndCommit(context(), [src], src, rules[0], labels, commit);
    expect(outcome.status).toBe('notApplied');
    const request = commit.mock.calls[0][0];
    expect([request.actor, request.label, request.runs.length, request.runs[0].rule]).toEqual(['hero', 'Act', 1, 'act']);
  });
});

describe('v2 surfaces: foldBeforeRoll', () => {
  const fold = (operations: Operation[], isDuality = true) => {
    const target = emptyBeforeRollFold();
    return { problem: foldBeforeRoll(target, operations, 'Opt', isDuality), fold: target };
  };

  it('folds difficulty on Duality rolls only, the last one winning', () => {
    expect(fold([op('rollDifficulty', { value: 12 }), op('rollDifficulty', { value: 15 })]).fold.difficulty).toBe(15);
    expect(fold([op('rollDifficulty', { value: 12 })], false)).toEqual({ problem: undefined, fold: emptyBeforeRollFold() });
  });

  it('leaves advantage and disadvantage to the dialog and roll modifiers to rollModifierParts', () => {
    expect(fold([duality('advantage'), duality('disadvantage'), op('rollModifier', { value: 2 })]))
      .toEqual({ problem: undefined, fold: emptyBeforeRollFold() });
  });

  it('collects ignored disadvantage by label and keeps the largest advantage die sizes', () => {
    const { problem, fold: result } = fold([duality('ignoreDisadvantage'), duality('advantageDie', { size: 8 }),
      duality('advantageDie', { size: 6 }), duality('disadvantageDie', { size: 10 })]);
    expect(problem).toBeUndefined();
    expect(result).toEqual({ ...emptyBeforeRollFold(), ignoreDisadvantage: ['Opt'], advantageDie: 8, disadvantageDie: 10 });
  });

  it('blocks advantage die sizes the dialog cannot roll', () => {
    expect(fold([duality('advantageDie', { size: 7 })]).problem)
      .toBe('Opt changes this roll in a way the roll dialog cannot apply yet (d7 advantage die). The roll was not sent.');
    expect(fold([duality('disadvantageDie')]).problem).toContain('(dundefined disadvantage die)');
  });

  it('replaces Duality dice with a d20 and treats a d12 as unchanged', () => {
    expect(fold([duality('replaceDie', { die: 'hope', size: 20 })]).fold).toMatchObject({ hopeD20: true, fearD20: false });
    expect(fold([duality('replaceDie', { die: 'fear', size: 20 })]).fold).toMatchObject({ hopeD20: false, fearD20: true });
    expect(fold([duality('replaceDie', { die: 'hope', size: 12 })])).toEqual({ problem: undefined, fold: emptyBeforeRollFold() });
    expect(fold([duality('replaceDie', { die: 'fear', size: 8 })]).problem).toContain('(d8 Fear die)');
  });

  it.each(['extraDie', 'bonus', 'swap', 'reroll'])('blocks the %s Duality dice operation', operation => {
    expect(fold([duality(operation)]).problem).toContain(`(Duality dice: ${operation})`);
  });

  it('ignores Duality dice changes on other rolls', () => {
    expect(fold([duality('replaceDie', { size: 8 }), duality('ignoreDisadvantage')], false))
      .toEqual({ problem: undefined, fold: emptyBeforeRollFold() });
  });

  it('blocks damage adjustments, outcomes and non-passive damage dice rules on every roll', () => {
    expect(fold([op('adjustDamage', { operation: 'halve' })], false).problem)
      .toBe('Opt adjusts damage, which belongs to the damage pipeline and is not available yet. Nothing was applied.');
    expect(fold([op('rollOutcome', { outcome: 'hope' })]).problem).toContain('(outcome before the roll)');
    expect(fold([op('damageRules', { extraDice: 1 })], false).problem).toContain('(damage dice rules outside a passive rule)');
  });

  it('stops at the first blocker', () => {
    const { problem, fold: result } = fold([op('rollOutcome', { outcome: 'fear' }), op('rollDifficulty', { value: 9 })]);
    expect(problem).toContain('outcome before the roll');
    expect(result.difficulty).toBeUndefined();
  });
});

describe('v2 surfaces: rollVotes', () => {
  it('counts advantage votes and the largest literal die sizes, including nested steps', () => {
    expect(rollVotes([])).toEqual({ balance: 0 });
    expect(rollVotes([
      before('a', [{ type: 'dualityDice', operation: 'advantage' }, { type: 'dualityDice', operation: 'advantageDie', size: 8 }]),
      before('b', [{ type: 'branch', condition: true, then: [{ type: 'dualityDice', operation: 'advantage' }],
        else: [{ type: 'dualityDice', operation: 'advantageDie', size: 10 }] }]),
      before('c', [{ type: 'dualityDice', operation: 'disadvantage' }, { type: 'dualityDice', operation: 'disadvantageDie', size: 7 },
        { type: 'dualityDice', operation: 'disadvantageDie', size: 4 }, { type: 'rollModifier', value: 1 }]),
    ])).toEqual({ balance: 1, advantageDie: 10, disadvantageDie: 4 });
    expect(rollVotes([before('d', [{ type: 'dualityDice', operation: 'disadvantage' }])]).balance).toBe(-1);
  });
});

describe('v2 surfaces: after-roll fold', () => {
  const roll = (): RollData => rollEventData(actionRoll(), { total: 11, duality: { hope: 7, fear: 4 }, difficulty: 12 });

  it('folds flat modifiers, the outcome and the last event-roll dice edit', () => {
    const edited = { ...roll(), total: 13 };
    const result = foldAfterRoll([op('rollModifier', { value: 2 }), op('rollModifier', { value: -1 }), op('rollOutcome', { outcome: 'fear' }),
      op('editDice', { from: 'event-roll', roll: { id: 'event-roll', roll: { ...roll(), total: 9 } } }),
      op('editDice', { from: 'event-roll', roll: { id: 'event-roll', roll: edited } }),
      op('editDice', { from: 'r1', roll: { id: 'r1', roll: { ...roll(), total: 1 } } }), op('spend', { amount: 1 })], 'Opt');
    expect(result).toEqual({ fold: { bonus: 1, outcome: 'fear', edited } });
  });

  it.each([
    [op('rollModifier', { dice: { count: 1, sides: 6 } }), '(dice added after the roll)'],
    [duality('reroll'), '(Duality dice: reroll)'],
    [op('rollDifficulty', { value: 10 }), '(rollDifficulty)'],
    [op('damageRules', { extraDice: 1 }), '(damageRules)'],
  ])('blocks %o', (operation, text) => {
    const result = foldAfterRoll([operation], 'Opt');
    expect('blocker' in result && result.blocker).toBe(`Opt changes this roll in a way its chat card cannot show yet ${text}. Nothing was applied.`);
  });

  it('blocks damage adjustments', () => {
    expect(foldAfterRoll([op('adjustDamage', { operation: 'double' })], 'Opt'))
      .toEqual({ blocker: 'Opt adjusts damage, which belongs to the damage pipeline and is not available yet. Nothing was applied.' });
  });

  it('applies edited dice, then the bonus, then the outcome, and recomputes success', () => {
    const original = roll();
    expect([original.success, original.outcome]).toEqual([false, 'hope']);
    const edited = { ...original, total: 10, dice: original.dice.map(die => ({ ...die })) };
    const applied = applyAfterRoll(original, { edited, bonus: 2, outcome: 'fear' });
    expect([applied.total, applied.outcome, applied.success]).toEqual([12, 'fear', true]);
    expect(applied.dice).not.toBe(edited.dice);
    expect(original.total).toBe(11);
    expect(applyAfterRoll(original, { bonus: 0 })).toEqual(original);
  });

  it('keeps the outcome of rolls without Duality dice', () => {
    const damage = rollEventData(damageRoll(), { total: 7 });
    const applied = applyAfterRoll(damage, { bonus: 3, outcome: 'hope' });
    expect([applied.total, applied.outcome, applied.success]).toEqual([10, damage.outcome, false]);
  });

  it.each([
    [op('rollDifficulty', { value: 10 }), 'difficulty'],
    [op('damageRules', { extraDice: 1 }), 'damage dice rules'],
  ])('blocks changing a posted roll with %o', (operation, what) => {
    expect(postedRollChange([op('spend', { amount: 1 }), operation], 'Opt'))
      .toBe(`Opt changes a roll that is already in chat (${what}), which the host cannot apply. Nothing was applied.`);
  });

  it('lets the host apply modifiers, outcomes, Duality dice changes and dice edits of the posted roll', () => {
    const posted = [op('rollModifier', { value: 2 }), op('rollModifier', { dice: { count: 1, sides: 6 } }), op('rollOutcome', { outcome: 'fear' }),
      duality('reroll'), duality('swap'), duality('bonus'), op('editDice', { from: 'event-roll', operation: 'reroll', dice: [2] })];
    expect(postedRollChange([op('spend', { amount: 1 }), ...posted], 'Opt')).toBeUndefined();
    expect(posted.every(isPostedRollChange)).toBe(true);
    expect([duality('repeat'), op('editDice', { from: 'r1', roll: { id: 'r1', roll: roll() } }), op('spend', { amount: 1 })]
      .some(isPostedRollChange)).toBe(false);
  });

  it('keeps posted-roll changes in an after-roll commit run with the roll they change, and folds a repeat', () => {
    const rule: Rule = { id: 'r', label: 'R', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional' }, steps: [] };
    const operations = [op('spend', { amount: 1 }), duality('swap'), duality('repeat')];
    const ctx = context();
    const result = { status: 'completed' as const, state: ctx.state, operations, reports: [], results: {} };
    const ref = { id: 1, ts: 2, rolls: [7, 4], total: 11, dice: [0, 1] };
    const after = commitRun(ctx, source({ rules: [rule] }), rule, result, labels, { phase: 'after', roll: ref });
    expect(after.result.operations.map(item => item.type)).toEqual(['spend', 'dualityDice']);
    expect(after.folded).toEqual([duality('repeat')]);
    expect(after.roll).toEqual(ref);
    const before = commitRun(ctx, source({ rules: [rule] }), rule, result, labels, { phase: 'before', roll: ref });
    expect(before.result.operations.map(item => item.type)).toEqual(['spend']);
    expect(before.roll).toBeUndefined();
    // Every after-roll run names its roll so that the host records the rule's per-roll claim, even with nothing to change.
    const plain = commitRun(ctx, source({ rules: [rule] }), rule, { ...result, operations: [op('spend', { amount: 1 })] }, labels, { phase: 'after', roll: ref });
    expect(plain.roll).toEqual(ref);
    const empty = commitRun(ctx, source({ rules: [rule] }), rule, { ...result, operations: [duality('repeat')] }, labels, { phase: 'after', roll: ref });
    expect(empty.result.operations).toEqual([]);
    expect(needsCommit({ actor: 'self', sources: [], label: 'R', runs: [empty] })).toBe(true);
    expect(needsCommit({ actor: 'self', sources: [], label: 'R', runs: [{ ...before, result: { ...before.result, operations: [] } }] })).toBe(false);
  });

  it('allows ordinary state changes and edits of rolls made by the run itself after a posted roll', () => {
    expect(postedRollChange([op('spend', { amount: 1 }), op('editDice', { from: 'r1', roll: { id: 'r1', roll: roll() } })], 'Opt')).toBeUndefined();
    expect(postedRollChange([op('adjustDamage', { operation: 'double' })], 'Opt')).toContain('adjusts damage');
  });
});

describe('v2 surfaces: titles and report lines', () => {
  it('titles rule rolls with texts.roll, required on a rule that rolls, with no default', () => {
    const src = source({ rules: [] }, { name: 'Lantern' });
    const rolls: Step[] = [{ type: 'requestRoll', trait: 'Agility', as: 'roll' }];
    const rule = (extra: Partial<Rule>): Rule => ({ id: 'r', trigger: { type: 'action' }, steps: [], ...extra });
    expect(ruleRollTitle(src, rule({ label: 'Shine', texts: { roll: '{actor}: {source} ({label})' } }), labels)).toBe('Hero: Lantern (Shine)');
    expect(ruleRollTitle(src, rule({ label: 'Shine' }), labels)).toBeUndefined();
    expect(() => ruleRollTitle(src, rule({ label: 'Shine', steps: rolls }), labels)).toThrow('Rule "r" has no texts.roll');
  });

  it('reports damage rolls, requested rolls, dice edits, outcome changes and roll modifiers', () => {
    const src = source({ rules: [] });
    const rule: Rule = { id: 'r', label: 'Rule', trigger: { type: 'action' }, steps: [], texts: { reportTitle: 'Rule' } };
    const ctx = context();
    const total = (value: number) => ({ id: 'r1', roll: { total: value } });
    const result = { status: 'completed', state: ctx.state, reports: [], results: {}, operations: [
      op('table', { roll: { roll: { total: 9, dice: [{ face: 8, sides: 12, kept: true, source: 'd', pool: 'dice' }] } }, text: 'A trinket.' }),
      op('damageRoll', { damageType: 'magic', roll: total(9) }), op('damageRoll', { roll: total(4) }),
      op('requestRoll', { roll: total(15) }), op('editDice', { from: 'r1', roll: total(6) }),
      op('rollOutcome', { outcome: 'fear' }), op('rollOutcome', { outcome: 'hope' }),
      op('rollModifier', { value: 2, dice: { count: 1, sides: 6 } }), op('rollModifier', { value: -1 }),
      op('rollModifier', { dice: { count: 2, sides: 4 } }), op('rollModifier', {}),
    ] } as Completed;
    expect(actionReport(ctx, src, rule, result, labels).lines).toEqual([
      sharedText('report.tableDice', { dice: '1d12+1', result: 9, text: 'A trinket.' }),
      sharedText('report.damageRollTyped', { damageType: 'magic', result: 9 }), sharedText('report.damageRoll', { result: 4 }),
      sharedText('report.editDice', { result: 6 }), sharedText('report.rollOutcome.fear'), sharedText('report.rollOutcome.hope'),
      ...['+2+1d6', '-1', '+2d4'].map(amount => sharedText('report.rollModifier', { amount })),
    ]);
  });
});

describe('v2 surfaces: roll views', () => {
  it('returns hidden automatic and required before-roll rules marked hidden, and skips hidden optional ones', async () => {
    const src = source({ rules: [
      before('shown', [{ type: 'rollModifier', value: 1 }]),
      before('auto', [{ type: 'rollModifier', value: 1 }], { presentation: { hidden: true } }, 'automatic'),
      before('must', [{ type: 'rollModifier', value: 1 }], { presentation: { hidden: true } }, 'required'),
      before('opt', [{ type: 'rollModifier', value: 1 }], { presentation: { hidden: true } }),
    ] });
    const views = await rollOptionViews(context(), [src], actionRoll(), meta, () => labels);
    expect(views.map(view => [view.rule.id, view.hidden ?? false, view.checked])).toEqual([
      ['shown', false, false], ['auto', true, true], ['must', true, true]]);
  });

  it('returns hidden automatic after-roll rules for programmatic execution, but not hidden optional rules', async () => {
    const src = source({ rules: [after('shown', [spendHope]),
      { ...after('hiddenAuto', [spendHope], { presentation: { hidden: true } }), trigger: { type: 'roll', phase: 'after', on: 'any', activation: 'automatic' } },
      after('hiddenOptional', [spendHope], { presentation: { hidden: true } })] });
    const roll = rollEventData(actionRoll(), { total: 9, duality: { hope: 3, fear: 6 } });
    expect((await rollTriggerViews(context(), [src], roll, meta, () => labels)).map(view => view.rule.id)).toEqual(['shown', 'hiddenAuto']);
  });

  it('skips rules that only change Duality dice or difficulty on other rolls', async () => {
    const src = source({ rules: [
      before('adv', [{ type: 'dualityDice', operation: 'advantage' }]),
      before('dc', [{ type: 'rollDifficulty', value: 12 }, { type: 'dualityDice', operation: 'replaceDie', die: 'hope', size: 20 }]),
      before('mixed', [{ type: 'dualityDice', operation: 'advantage' }, { type: 'rollModifier', value: 1 }]),
    ] });
    const ids = async (roll: ReturnType<typeof actionRoll>) =>
      (await rollOptionViews(context(), [src], roll, meta, () => labels)).map(view => view.rule.id);
    expect(await ids(actionRoll())).toEqual(['adv', 'dc', 'mixed']);
    expect(await ids(damageRoll())).toEqual(['mixed']);
  });

  it('uses only texts.chatButton for after-roll buttons, like v1 roll buttons', async () => {
    const src = source({ rules: [
      after('chat', [spendHope], { label: 'Chat', texts: { chatButton: 'Use {label}', button: 'Sheet {label}' } }),
      after('sheet', [spendHope], { label: 'Sheet', texts: { button: 'Sheet only {label}' } }),
    ] });
    const roll = rollEventData(actionRoll(), { total: 9, duality: { hope: 3, fear: 6 } });
    const views = await rollTriggerViews(context(), [src], roll, meta, () => labels);
    expect(views.map(view => view.button)).toEqual(['Use Chat', 'Sheet'].map(text => sharedText('cost.withCost', { text, cost: trackCountText('hope', 1) })));
  });
});

describe('v2 surfaces: resources and passive damage pools', () => {
  it('reads resources of unconditional passive rules with their group and card-only flags', async () => {
    // Catalog validation rejects conditional declarations; the raw source checks that views ignore them anyway.
    const src = source({ rules: [
      passive([{ type: 'resource', id: 'a', label: 'A', initial: 1, max: 3, group: 'pair' },
        { type: 'resource', id: 'b', label: 'B', initial: 2, cardOnly: true }]),
      passive([{ type: 'resource', id: 'c', label: 'C', initial: 0 }], { id: 'hidden', presentation: { cardOnly: true } }),
      passive([{ type: 'resource', id: 'd', label: 'D', initial: 0 }], { id: 'conditional', condition: true }),
    ] }, { raw: true });
    expect(await resourceViews(context(), src)).toEqual([
      { id: 'a', label: 'A', value: 1, max: 3, group: 'pair' },
      { id: 'b', label: 'B', value: 2, cardOnly: true },
      { id: 'c', label: 'C', value: 0, cardOnly: true },
    ]);
  });

  it('collects passive damage dice rules as labelled pools, weapon rules only for that weapon', async () => {
    const feature = source({ rules: [passive([{ type: 'damageRules', extraDice: 1, maximumOnes: true, label: 'Brutal' }]),
      passive([{ type: 'damageRules', dropLowest: 1 }], { id: 'off', condition: false })] }, { name: 'Feature' });
    const weapon = source({ rules: [passive([{ type: 'damageRules', onesAs: 2, explode: 'once', proficiencyOnly: true }])] },
      { key: 'weapon-1', name: 'Axe', category: 'weapons' });
    const pools = async (key?: string) => (await passiveDamagePools(context(), [feature, weapon], key))
      .map(({ source: owner, pool }) => [owner.key, pool]);
    expect(await pools()).toEqual([['src-1', { extraDice: 1, dropLowest: 0, maximumOnes: true, label: 'Brutal' }]]);
    expect(await pools('weapon-1')).toEqual([
      ['src-1', { extraDice: 1, dropLowest: 0, maximumOnes: true, label: 'Brutal' }],
      ['weapon-1', { extraDice: 0, dropLowest: 0, proficiencyOnly: true, onesAs: 2, explode: 'once', label: 'Axe' }],
    ]);
  });
});

describe('runtime expression evaluation API', () => {
  const src = () => source({ rules: [passive([{ type: 'resource', id: 'charge', label: 'Charge', initial: 2, max: 4 }])] });

  it('evaluates expressions, literals and records against the actor and source scope without changing the state', () => {
    const ctx = context();
    const frozen = JSON.stringify(ctx.state);
    expect(evaluateExpression(ctx, src(), { expr: 'actor.level + 2' })).toEqual({ ok: true, value: 5 });
    expect(evaluateExpression(ctx, src(), { expr: 'resources.charge' })).toEqual({ ok: true, value: 2 });
    expect(evaluateExpression(ctx, src(), { count: 2, sides: { expr: 'actor.tier + 4' } } as never)).toEqual({ ok: true, value: { count: 2, sides: 6 } });
    expect(evaluateExpression(ctx, src(), 'text')).toEqual({ ok: true, value: 'text' });
    expect(JSON.stringify(ctx.state)).toBe(frozen);
  });

  it('reads the results of earlier let steps and the event of the given trigger', () => {
    const lets: Step[] = [{ type: 'let', as: 'extra', value: 3 }, { type: 'let', as: 'more', value: { expr: 'results.extra * 2' } }];
    expect(evaluateExpression(context(), src(), { expr: 'results.more + 1' }, { lets })).toEqual({ ok: true, value: 7 });
    const trigger = { type: 'roll', phase: 'before', on: 'any', activation: 'optional' } as const;
    expect(evaluateExpression(context(), src(), { expr: 'event.roll.kind' }, { trigger, event: { roll: actionRoll() } })).toEqual({ ok: true, value: 'action' });
  });

  it('returns the diagnostic instead of throwing when a value cannot be evaluated', () => {
    const result = evaluateExpression(context(), src(), { expr: 'results.missing + 1' });
    expect(result.ok).toBe(false);
    if (!result.ok) expect(result.diagnostic.source).toBe('src-1');
    expect(evaluateExpression(context(), src(), { expr: 'actor.level +' }).ok).toBe(false);
  });

  it('is what the surfaces probe uses: a value or undefined', async () => {
    expect(await probe(context(), src(), { expr: 'resources.charge' })).toBe(2);
    expect(await probe(context(), src(), { expr: 'results.missing' })).toBeUndefined();
  });
});
