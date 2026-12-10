// Dice pools (the Seraph's Prayer Dice) as automation. The test class "Test Dice Pool Class" has the pool feature "Test Aid Dice": its
// action rolls the pool (`highest`, a `forEach` with `index`) and applies one die effect per kept face, whose name and rule labels
// are filled from its bindings and whose rules end only the die itself (`removeEffect self`): the ally roll trigger, the mitigation
// option and the pool display's controls (spend for Hope, remove). Its subclass feature "Test Extra Die" rolls one more die (the
// Seraph's Devout). Each behaviour is checked against the expected result on the same sheet and dice (`expectedRoll`): the roll,
// the roll trigger on another character's roll, the Hope spend and removal, the mitigation and the session duration.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { sheetContext, sheetSources } from './automation/dispatch';
import { runRule, type Operation, dieByDie } from '../automation/runtime';
import type { CommitRequest } from './automation/surfaces';
import { ruleBlocker } from './automation/surfaces';
import { FakeElement, installFakeDom, settle } from '../test-support/fake-dom';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { applyDamage, availableMitigations, computeDamage, type DamageInput } from './damage';
import { emptyCharacter, normalizeSheet, type CharacterSheet } from './data';
import { dicePoolEffectKeys, dicePoolViews, isPoolDie } from './dice-pool-views';
import { evalValue } from './engine';
import { rollTriggerActions } from './sheet/roll-triggers';
import { renderSheetView, SheetBus } from './view';

import type { Automation, Rule, Step } from '../automation/schema';
import { runSourceAction } from './sheet/sheet-actions';
import { postedRoll } from './sheet/posted-roll';
import { sharedText } from './text-catalog';

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

type Entry = { id: string; name: string; features: { name: string; text: string; automation?: Automation }[] };
const POOL_CLASS = testEntry<Entry>('classes', 'test-dice-pool-class');
/** The pool feature's name: its dice, its report title and its display are named after it. */
const PRAYER = POOL_CLASS.features[0].name;
/** The subclass feature that adds a die (the Seraph's Devout). */
const DEVOUT = testEntry<Entry>('classes', 'test-dice-pool-class-extra-die-path-foundation').features[0].name;
/** The rules of a die effect as the pool feature declares them (its `forEach` applies the effect). */
const DIE_RULES: Rule[] = (() => {
  const roll = POOL_CLASS.features[0].automation!.rules.find(rule => rule.id === 'action-roll')!;
  const each = roll.steps.find(step => step.type === 'forEach') as Extract<Step, { type: 'forEach' }>;
  const apply = each.steps.find(step => step.type === 'applyEffect') as Extract<Step, { type: 'applyEffect' }>;
  return (apply.effect as { automation: Automation }).automation.rules;
})();
const dieRule = (id: string) => DIE_RULES.find(rule => rule.id === id)!;
/** A die rule's label or description for a face. */
const forFace = (template: string | undefined, value: number) => template!.replaceAll('{value}', String(value));

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

function seraph(entry: Entry, spellcast: number, devout: boolean): CharacterSheet {
  const c = emptyCharacter('Seraph');
  c.mancer = { done: true };
  c.className = 'Test Dice Pool Class';
  c.hope.slots = 6; c.hope.on = 2;
  c.traits = c.traits.map(trait => trait.name === 'Strength' ? { ...trait, mod: spellcast, spellcast: true } : trait);
  c.features = entry.features.map(feature => ({ source: 'Class feature - Test Dice Pool Class', name: feature.name, text: feature.text,
    ...feature.automation && { automation: structuredClone(feature.automation) } }));
  if (devout) c.features.push({ source: 'Subclass Foundation - Extra Die Path', name: DEVOUT, text: '' });
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/**
 * The expected roll of the pool on the same sheet and faces: the dice it keeps, highest first, its two report lines (as the test
 * entry's report steps word them), and the die effects it applies (with their roll trigger and mitigation option). The pool rolls
 * Spellcast d4s, one more with the extra-die feature.
 */
const POOL = { label: PRAYER, count: '@spellcast', sides: 4, extraByFeature: { [DEVOUT]: 1 } as Record<string, number> };
function expectedRoll(c: CharacterSheet, faces: number[]) {
  const count = Math.max(0, Math.floor(evalValue(POOL.count, c)));
  const extra = Object.entries(POOL.extraByFeature).reduce((n, [name, amount]) => n + (c.features.some(f => f.name === name) ? amount : 0), 0);
  const rolled = count > 0 ? faces.slice(0, count + extra) : [];
  const kept = [...rolled].sort((a, b) => b - a).slice(0, count);
  const lines = count <= 0 ? ['Test rolled no dice.', 'Test available: none.']
    : [extra ? `Test rolled ${count + extra}, kept ${count}: ${rolled.join(', ')}.` : `Test rolled ${count}: ${rolled.join(', ')}.`,
      `Test available: ${kept.join(', ')}.`];
  const effects = kept.map((value, index) => {
    const name = `${POOL.label} ${index + 1} (${value})`;
    const trigger = dieRule('trigger-spend');
    return { name, until: 'session', counter: { value, max: POOL.sides },
      rollTriggers: [{ label: forFace(trigger.label, value), on: trigger.trigger.type === 'roll' ? trigger.trigger.on : '', audience: 'any' }],
      mitigation: [{ label: forFace(dieRule('mitigation-spend').label, value), reduce: value }] };
  });
  return { lines, effects };
}

/** Applies a run's operations as the host batch stores them (AutomationBatch.apply) on the parts of the sheet these tests read. */
function applyOperations(c: CharacterSheet, operations: readonly Operation[]): void {
  for (const op of operations) {
    if (op.type === 'applyEffect') {
      const { duration, ...definition } = op.effect as Record<string, unknown>;
      c.effects.push({ ...definition, id: op.id, until: duration, source: PRAYER, sourceKey: op.source, params: op.params } as never);
    } else if (op.type === 'removeEffect') c.effects = c.effects.filter(effect => effect.id !== op.id);
    else if (op.type === 'change' && (op.resource as { resource?: { track?: string } }).resource?.track === 'hope') c.hope.on = op.after as number;
    else if (op.type === 'use') {
      const record = (c.automationState ??= { version: 1, sources: {} }).sources[op.source as string] ??= { source: { kind: 'feature', name: PRAYER } };
      record.counters = { ...record.counters, [op.counter as string]: { used: op.used as number, per: (op.per ?? 'session') as never } };
    }
  }
}

/** Rolls the pool on the sheet with the given faces; returns the run's report lines. */
async function rollV2(c: CharacterSheet, faces: number[]): Promise<{ lines: string[]; operations: Operation[] }> {
  const sources = sheetSources(c).sources;
  const source = sources.find(item => item.name === PRAYER)!;
  let i = 0;
  const result = await runRule({ ...sheetContext(c, { sources }), rollDice: dieByDie(() => faces[i++]) }, source, 'action-roll');
  expect(result.status, JSON.stringify(result)).toBe('completed');
  if (result.status !== 'completed') throw new Error('not completed');
  applyOperations(c, result.operations);
  return { lines: result.reports, operations: result.operations };
}

/** The dice a sheet holds, as the pool display shows them: name, face, duration. */
const held = (c: { effects: readonly object[] }) =>
  (c.effects as ReadonlyArray<{ name: string; until: unknown; counter?: { value: number }; params?: { value?: number } }>)
    .map(effect => ({ name: effect.name, until: effect.until, face: effect.counter?.value ?? effect.params?.value }));
const die = (n: number, face: number) => ({ name: `${PRAYER} ${n} (${face})`, until: 'session', face });

describe('a dice pool: rolling the pool', () => {
  it('rolls, keeps the highest dice, replaces earlier dice and reports', async () => {
    for (const spellcast of [-1, 0, 1, 2, 3, 4]) for (const devout of [false, true]) for (let seed = 1; seed <= 12; seed++) {
      const next = random(seed * 97 + spellcast * 13 + (devout ? 5 : 0));
      const v2 = seraph(POOL_CLASS, spellcast, devout);
      const label = `spellcast ${spellcast} devout ${devout} seed ${seed}`;
      // Earlier dice of the pool (from an earlier roll) end when the pool is rolled again.
      const earlier = Array.from({ length: 8 }, () => 1 + next(4));
      await rollV2(v2, earlier);
      delete v2.automationState!.sources[sheetSources(v2).sources.find(item => item.name === PRAYER)!.key].counters;
      const faces = Array.from({ length: 8 }, () => 1 + next(4));
      const expected = expectedRoll(v2, faces);
      const { lines } = await rollV2(v2, faces);
      expect(lines, label).toEqual(expected.lines);
      expect(held(v2), label).toEqual(held({ effects: expected.effects }));
      expect(v2.effects.every(effect => isPoolDie(effect, dicePoolEffectKeys(v2)))).toBe(true);
      // The pool rolls once per session.
      const source = sheetSources(v2).sources.find(item => item.name === PRAYER)!;
      const rule = source.automation.rules.find(item => item.id === 'action-roll')!;
      expect(await ruleBlocker(sheetContext(v2, { sources: sheetSources(v2).sources }), source, rule), label).toBe(sharedText('blocked.noUses.session'));
    }
  });

  it('applies dice that are runnable v2 sources with their face and position as typed bindings', async () => {
    const c = seraph(POOL_CLASS, 3, true);
    await rollV2(c, [2, 4, 4, 1]);
    expect(held(c)).toEqual([die(1, 4), die(2, 4), die(3, 2)]);
    const { sources, problems } = sheetSources(c);
    expect(problems).toEqual([]);
    const dice = sources.filter(source => source.kind === 'effect');
    expect(dice.map(source => source.params)).toEqual([{ n: 1, value: 4 }, { n: 2, value: 4 }, { n: 3, value: 2 }]);
    expect(dice[2].automation.rules.map(rule => rule.label)).toEqual(DIE_RULES.map(rule => forFace(rule.label, 2)));
  });
});

let nextMessage = 1;
function allyRoll(total: number): RollMessage {
  const id = 9100 + nextMessage++;
  return { id, ts: id * 10, fromId: 'player', from: 'Ally', kind: 'plain', label: 'Roll', expression: '1d20', rolls: [total], total,
    source: 'action', actorId: 'ally' } as RollMessage;
}

describe('a dice pool: spending a die on a roll', () => {
  it('offers each die on another character\'s roll, adds its face and ends only that die', async () => {
    const { body } = installFakeDom();
    const c = seraph(POOL_CLASS, 3, false);
    await rollV2(c, [3, 3, 1]);
    const expected = expectedRoll(c, [3, 3, 1]);
    const commit = vi.fn(async (request: CommitRequest) => { applyOperations(c, request.runs.flatMap(run => run.result.operations)); return true; });
    const opts = { commit, actorId: 'seraph' };
    const posted = postedRoll(c, allyRoll(11), undefined, 'seraph', 'player')!;
    const actions = await rollTriggerActions(c, opts, posted);
    // Each die offers its own trigger (audience any) with the label of its face.
    const labels = expected.effects.flatMap(effect => effect.rollTriggers.map(trigger => [trigger.label, trigger.audience, trigger.on]));
    expect(labels).toEqual([3, 3, 1].map(face => [forFace(dieRule('trigger-spend').label, face), 'any', 'any']));
    const buttons = actions.map(action => (action.element as unknown as FakeElement).querySelector('button')!);
    expect(buttons.map(button => button.text())).toEqual(labels.map(([label]) => label));
    body.append(...actions.map(action => action.element as unknown as FakeElement));
    const first = c.effects[0].id;
    await buttons[0].click();
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    const operations = commit.mock.calls[0][0].runs.flatMap(run => run.result.operations);
    // The run removes the die (each name is unique) and adds its face to the roll.
    expect(operations.map(op => op.type)).toEqual(['removeEffect', 'rollModifier']);
    expect(operations[0]).toMatchObject({ holder: 'self', id: first, key: PRAYER, reason: 'removed' });
    expect(operations[1]).toMatchObject({ value: 3 });
    expect(commit.mock.calls[0][0].runs[0].source.key).toBe(`effect:${first}`);
    // The card of the roll lists the used die by its source, with no cost (the die is not a spent resource).
    expect(commit.mock.calls[0][0].usedOptions).toEqual([{ name: expect.any(String), rollSource: expect.objectContaining({ name: expect.any(String) }) }]);
    // The other die of the same face stays.
    expect(held(c)).toEqual([die(2, 3), die(3, 1)]);
  });
});

describe('a dice pool: the pool display', () => {
  it('shows the dice in the header and quick-access card, hides their effects and spends a die for Hope', async () => {
    const spendRule = dieRule('action-hope'), removeRule = dieRule('action-remove');
    for (const hope of [0, 3, 5, 6]) {
      const { body } = installFakeDom();
      const c = seraph(POOL_CLASS, 2, false);
      await rollV2(c, [4, 2]);
      c.hope.on = hope;
      const commit = vi.fn(async (request: CommitRequest) => { applyOperations(c, request.runs.flatMap(run => run.result.operations)); return true; });
      const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onCommit: commit, commitPostsReports: true }) as unknown as FakeElement;
      body.append(root);
      await settle();
      const box = root.querySelector('.dh-dice-pool')!;
      expect(box.ariaLabel).toBe(PRAYER);
      const dice = box.querySelectorAll('.dh-pool-die');
      expect(dice.map(item => item.querySelector('strong')!.text())).toEqual(['4', '2']);
      const [spend, remove] = dice[0].querySelectorAll('button');
      // The spend control (disabled at full Hope, keeping its text with the blocker as tooltip and description) and the
      // remove control: the rules' buttons, descriptions and labels.
      expect([spend.text(), spend.ariaLabel, spend.disabled]).toEqual([spendRule.texts!.button, forFace(spendRule.label, 4), hope >= 6]);
      if (hope >= 6) expect([spend.title, spend.getAttribute('aria-description')]).toEqual([expect.stringContaining('Hope is full'), spend.title]);
      else expect(spend.title).toBe(forFace(spendRule.description, 4));
      expect([remove.text(), remove.title, remove.ariaLabel, remove.disabled])
        .toEqual([removeRule.texts!.button, forFace(removeRule.description, 4), forFace(removeRule.label, 4), false]);
      // The effects tab does not count the dice.
      expect(root.buttons().some(button => button.text() === sharedText('sheet.tab.effects'))).toBe(true);
      if (hope >= 6) continue;
      await spend.click();
      await settle();
      const gained = Math.min(4, 6 - hope);
      expect(c.hope.on).toBe(hope + gained);
      expect(held(c)).toEqual([die(2, 2)]);
      // The chat line (the rule's report step) under the pool's label.
      expect(commit.mock.calls[0][0].reports).toEqual([expect.objectContaining({ title: PRAYER, lines: [`Test spent die 4: gained ${gained} Hope.`] })]);
    }
  });

  it('removes a die without a report and shows the empty pool text without dice, in the quick-access card too', async () => {
    installFakeDom();
    const c = seraph(POOL_CLASS, 1, false);
    expect((await dicePoolViews(c, c.features.find(feature => feature.name === PRAYER)!.automation))[0]).toEqual({ label: PRAYER, dice: [] });
    await rollV2(c, [3]);
    const commit = vi.fn(async (request: CommitRequest) => { applyOperations(c, request.runs.flatMap(run => run.result.operations)); return true; });
    const key = `effect:${c.effects[0].id}`;
    expect(await runSourceAction(c, { commit, commitReports: true }, { sourceKey: key, ruleId: 'action-remove', changed: 'Remove', rowLabel: PRAYER })).toBe('');
    expect(c.effects).toEqual([]);
    expect(commit.mock.calls[0][0].reports ?? []).toEqual([]);
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onCommit: commit }) as unknown as FakeElement;
    await settle();
    expect(root.querySelector('.dh-dice-pool')!.text()).toBe(sharedText('sheet.dicePool.empty'));
  });
});

describe('a dice pool: mitigation', () => {
  it('reduces incoming damage by the die and ends only that die', async () => {
    for (let seed = 1; seed <= 30; seed++) {
      const next = random(seed);
      const faces = [1 + next(4), 1 + next(4), 1 + next(4)];
      const v2 = seraph(POOL_CLASS, 3, false);
      // The options: one per die, from its own effect.
      const expected = expectedRoll(v2, faces);
      await rollV2(v2, faces);
      v2.hp.slots = 8; v2.hp.on = 0; v2.armorTrack.slots = 0; v2.armorTrack.on = 0;
      const o2 = availableMitigations(v2);
      expect(o2.map(m => [m.source, m.option.label]), `seed ${seed}`).toEqual(expected.effects.map(e => [e.name, e.mitigation[0].label]));
      const pick = next(o2.length);
      const base = { damage: 1 + next(20), type: 'physical' as const, armor: false, armorCount: 1 };
      const i2: DamageInput = { ...base, selected: new Set([o2[pick].id]), rolls: {} };
      const r2 = computeDamage(v2, o2, i2, () => 1);
      // The die reduces the incoming damage by its face before the thresholds, and ends only that die.
      const reduced = computeDamage(v2, o2, { ...base, damage: Math.max(0, base.damage - expected.effects[pick].counter.value), selected: new Set(), rolls: {} }, () => 1);
      expect([r2.final, r2.hp, r2.error], `seed ${seed}`).toEqual([reduced.final, reduced.hp, reduced.error]);
      applyDamage(v2, r2, base.type, () => 1);
      expect(v2.hp.on, `seed ${seed}`).toBe(reduced.hp);
      expect(held(v2), `seed ${seed}`).toEqual(held({ effects: expected.effects.filter((_, i) => i !== pick) }));
    }
  });
});

describe('a dice pool: saved sheets', () => {
  it('keeps v2 dice through a save and load, as session effects the next session ends', async () => {
    const c = seraph(POOL_CLASS, 2, false);
    await rollV2(c, [1, 3]);
    const loaded = normalizeSheet(JSON.parse(JSON.stringify(c)) as Partial<CharacterSheet>, 'Seraph');
    expect(syncAutomationState(loaded)).toBeUndefined();
    expect(held(loaded)).toEqual([die(1, 3), die(2, 1)]);
    expect(sheetSources(loaded).sources.filter(source => source.kind === 'effect').map(source => source.params)).toEqual([{ n: 1, value: 3 }, { n: 2, value: 1 }]);
    // The dice last the session (until: "session"); the host's new session removes both (OnlineSessionServerTest).
    expect(held({ effects: expectedRoll(c, [1, 3]).effects })).toEqual(held(loaded));
  });
});
