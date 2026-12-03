// Task Z3: dice pools (the Seraph's Prayer Dice) as automation v2. The live Seraph class entry is v2: its Prayer Dice action rolls
// the pool (`highest`, a `forEach` with `index`) and applies one die effect per kept face, whose name and rule labels are filled from
// its bindings and whose rules end only the die itself (`removeEffect self`): v1's ally roll trigger, its mitigation option and the
// pool display's controls (spend for Hope, remove). Each behaviour is compared with v1's on the same sheet and dice: the roll
// (engine.ts `rollDicePool`, retired in task M2 and restated here as `v1Roll`), the roll trigger on another character's roll, the
// Hope spend and removal (view.ts `dicePoolControls`), the mitigation, the session duration, and a sheet hydrated from v1 and saved.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { convertV1Catalog, convertV1EffectInstance } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { runRule, type Operation } from '../automation-v2/runtime';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { ruleBlocker } from '../automation-v2/surfaces';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { RollMessage } from '../protocol';
import { readAutomationState, syncAutomationState } from './automation-state';
import type { CompendiumFile } from './compendium';
import { applyDamage, availableMitigations, computeDamage, type DamageInput } from './damage';
import { emptyCharacter, normalizeSheet, type CharacterSheet } from './data';
import { dicePoolEffectKeys, dicePoolViews, isPoolDie } from './dice-pool-v2';
import { evalValue, type ActiveEffect } from './engine';
import { updateCharacterAutomation } from './persist';
import { postedRoll, v2RollTriggers, v2RunAction } from './v2-sheet';
import { renderSheetView, SheetBus } from './view';
import type { Automation } from '../automation-v2/v1-types';

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

type Entry = { id: string; name: string; features: { name: string; text: string; automation?: Automation }[] };
const seraphOf = (text: string): Entry => (JSON.parse(text) as { entries: Entry[] }).entries.find(entry => entry.id === 'seraph')!;
const V1 = seraphOf(v1CatalogText('classes.json'));
const LIVE = seraphOf(liveCatalogText('classes.json'));
const PRAYER = 'Prayer Dice';

function random(seed: number) {
  let state = seed >>> 0;
  return (n: number) => { state = (state * 1664525 + 1013904223) >>> 0; return state % n; };
}

function seraph(entry: Entry, spellcast: number, devout: boolean): CharacterSheet {
  const c = emptyCharacter('Seraph');
  c.mancer = { done: true };
  c.className = 'Seraph';
  c.hope.slots = 6; c.hope.on = 2;
  c.traits = c.traits.map(trait => trait.name === 'Strength' ? { ...trait, mod: spellcast, spellcast: true } : trait);
  c.features = entry.features.map(feature => ({ source: 'Class feature - Seraph', name: feature.name, text: feature.text,
    ...feature.automation && { automation: structuredClone(feature.automation) } }));
  if (devout) c.features.push({ source: 'Subclass Foundation - Divine Wielder', name: 'Devout', text: '' });
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/**
 * v1's roll of the pool (engine.ts `rollDicePool`, retired in task M2) on the same sheet and faces: the dice it kept, highest first,
 * its two report lines, and the die effects it applied (with their v1 roll trigger and mitigation).
 */
const V1_POOL = V1.features.find(feature => feature.name === PRAYER)!.automation!.dicePool!;
function v1Roll(c: CharacterSheet, faces: number[]) {
  const count = Math.max(0, Math.floor(evalValue(V1_POOL.count, c)));
  const extra = Object.entries(V1_POOL.extraByFeature ?? {}).reduce((n, [name, amount]) => n + (c.features.some(f => f.name === name) ? amount : 0), 0);
  const rolled = count > 0 ? faces.slice(0, count + extra) : [];
  const kept = [...rolled].sort((a, b) => b - a).slice(0, count);
  const lines = [`Rolled ${count + (count > 0 ? extra : 0)}d${V1_POOL.sides}${extra && count > 0 ? `, keep highest ${count}` : ''}: ${rolled.join(', ') || 'no dice (Spellcast trait is 0 or lower)'}.`,
    `Available ${V1_POOL.label}: ${kept.join(', ') || 'none'}.`];
  const effects = kept.map((value, index) => {
    const name = `${V1_POOL.label} ${index + 1} (${value})`;
    return { id: `pool-${V1_POOL.id}-1-${index}`, name, dicePool: V1_POOL.id, kind: 'buff', until: 'session', counter: { value, max: V1_POOL.sides },
      rollTriggers: [{ id: 'spend', label: `Prayer die: +${value}`, on: 'any', audience: 'any', addDice: String(value), endEffect: name,
        usesSource: false, description: 'Spend this die to aid yourself or an ally within Far range.' }],
      mitigation: [{ id: 'spend', label: `Prayer die: reduce by ${value}`, reduce: value, requiresEffect: name, endEffect: name }] } as ActiveEffect;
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

/** Rolls the pool on the v2 sheet with the given faces; returns the run's report lines. */
async function rollV2(c: CharacterSheet, faces: number[]): Promise<{ lines: string[]; operations: Operation[] }> {
  const sources = sheetSources(c).sources;
  const source = sources.find(item => item.name === PRAYER)!;
  let i = 0;
  const result = await runRule({ ...sheetContext(c, { sources }), rollDie: () => faces[i++] }, source, 'action-roll');
  expect(result.status, JSON.stringify(result)).toBe('completed');
  if (result.status !== 'completed') throw new Error('not completed');
  applyOperations(c, result.operations);
  return { lines: result.reports, operations: result.operations };
}

/** The dice a sheet holds, as the pool display shows them: name, face, duration. */
const held = (c: CharacterSheet) => c.effects.map(effect => ({ name: effect.name, until: effect.until,
  face: effect.counter?.value ?? (effect as { params?: { value?: number } }).params?.value }));

describe('Z3 Prayer Dice: conversion', () => {
  it('ships the Seraph class entry as the converter writes it', () => {
    const converted = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'classes', entries: [structuredClone(V1)] });
    expect(converted.entries[0].features).toEqual(LIVE.features);
    const automation = LIVE.features.find(feature => feature.name === PRAYER)!.automation as unknown as { presentation: unknown };
    expect(automation.presentation).toEqual({ dicePools: [{ label: PRAYER, effect: PRAYER, face: 'value' }] });
  });
});

describe('Z3 Prayer Dice: rolling the pool', () => {
  it('rolls, keeps the highest dice, replaces earlier dice and reports like v1', async () => {
    for (const spellcast of [-1, 0, 1, 2, 3, 4]) for (const devout of [false, true]) for (let seed = 1; seed <= 12; seed++) {
      const next = random(seed * 97 + spellcast * 13 + (devout ? 5 : 0));
      const v2 = seraph(LIVE, spellcast, devout);
      const label = `spellcast ${spellcast} devout ${devout} seed ${seed}`;
      // Earlier dice of the pool (from an earlier roll) end when the pool is rolled again.
      const earlier = Array.from({ length: 8 }, () => 1 + next(4));
      await rollV2(v2, earlier);
      delete v2.automationState!.sources[sheetSources(v2).sources.find(item => item.name === PRAYER)!.key].counters;
      const faces = Array.from({ length: 8 }, () => 1 + next(4));
      const v1 = v1Roll(v2, faces);
      const { lines } = await rollV2(v2, faces);
      expect(lines, label).toEqual(v1.lines);
      expect(held(v2), label).toEqual(held({ effects: v1.effects } as CharacterSheet));
      expect(v2.effects.every(effect => isPoolDie(effect, dicePoolEffectKeys(v2)))).toBe(true);
      // The pool rolls once per session, as v1's uses.
      const source = sheetSources(v2).sources.find(item => item.name === PRAYER)!;
      const rule = source.automation.rules.find(item => item.id === 'action-roll')!;
      expect(await ruleBlocker(sheetContext(v2, { sources: sheetSources(v2).sources }), source, rule), label).toBe('No uses left this session');
    }
  });

  it('applies dice that are runnable v2 sources with their face and position as typed bindings', async () => {
    const c = seraph(LIVE, 3, true);
    await rollV2(c, [2, 4, 4, 1]);
    expect(c.effects.map(effect => effect.name)).toEqual(['Prayer Dice 1 (4)', 'Prayer Dice 2 (4)', 'Prayer Dice 3 (2)']);
    const { sources, problems } = sheetSources(c);
    expect(problems).toEqual([]);
    const dice = sources.filter(source => source.kind === 'effect');
    expect(dice.map(source => source.params)).toEqual([{ n: 1, value: 4 }, { n: 2, value: 4 }, { n: 3, value: 2 }]);
    expect(dice[2].automation.rules.map(rule => rule.label)).toEqual(['Prayer die: +2', 'Prayer die: reduce by 2',
      'Spend Prayer Dice die to gain 2 Hope', 'Remove Prayer Dice die showing 2']);
  });
});

let nextMessage = 1;
function allyRoll(total: number): RollMessage {
  const id = 9100 + nextMessage++;
  return { id, ts: id * 10, fromId: 'player', from: 'Ally', kind: 'plain', label: 'Roll', expression: '1d20', rolls: [total], total,
    source: 'action', actorId: 'ally' } as RollMessage;
}

describe('Z3 Prayer Dice: spending a die on a roll', () => {
  it('offers each die on another character\'s roll, adds its face and ends only that die, as v1\'s trigger and host', async () => {
    const { body } = installFakeDom();
    const c = seraph(LIVE, 3, false);
    await rollV2(c, [3, 3, 1]);
    const v1 = v1Roll(c, [3, 3, 1]);
    const commit = vi.fn(async (request: V2CommitRequest) => { applyOperations(c, request.runs.flatMap(run => run.result.operations)); return true; });
    const opts = { commit, actorId: 'seraph' };
    const posted = postedRoll(c, allyRoll(11), undefined, 'seraph', 'player')!;
    const actions = await v2RollTriggers(c, opts, posted);
    // v1 offers each die's own trigger (audience any) with the label of its face.
    const v1Labels = v1.effects.flatMap(effect => effect.rollTriggers!.map(trigger => [trigger.label, trigger.audience, trigger.on]));
    expect(v1Labels).toEqual([['Prayer die: +3', 'any', 'any'], ['Prayer die: +3', 'any', 'any'], ['Prayer die: +1', 'any', 'any']]);
    const buttons = actions.map(action => (action.element as unknown as FakeElement).querySelector('button')!);
    expect(buttons.map(button => button.text())).toEqual(v1Labels.map(([label]) => label));
    body.append(...actions.map(action => action.element as unknown as FakeElement));
    const first = c.effects[0].id;
    await buttons[0].click();
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    const operations = commit.mock.calls[0][0].runs.flatMap(run => run.result.operations);
    // v1's host removes the die by its name (each name is unique) and adds its face to the roll.
    expect(operations.map(op => op.type)).toEqual(['removeEffect', 'rollModifier']);
    expect(operations[0]).toMatchObject({ holder: 'self', id: first, key: PRAYER, reason: 'removed' });
    expect(operations[1]).toMatchObject({ value: 3 });
    expect(commit.mock.calls[0][0].runs[0].source.key).toBe(`effect:${first}`);
    // The other die of the same face stays.
    expect(held(c)).toEqual([{ name: 'Prayer Dice 2 (3)', until: 'session', face: 3 }, { name: 'Prayer Dice 3 (1)', until: 'session', face: 1 }]);
  });
});

describe('Z3 Prayer Dice: the pool display', () => {
  it('shows the dice in the header and quick-access card, hides their effects and spends a die for Hope like v1', async () => {
    for (const hope of [0, 3, 5, 6]) {
      const { body } = installFakeDom();
      const c = seraph(LIVE, 2, false);
      await rollV2(c, [4, 2]);
      c.hope.on = hope;
      const commit = vi.fn(async (request: V2CommitRequest) => { applyOperations(c, request.runs.flatMap(run => run.result.operations)); return true; });
      const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onV2Commit: commit, v2CommitReports: true }) as unknown as FakeElement;
      body.append(root);
      await settle();
      const box = root.querySelector('.dh-dice-pool')!;
      expect(box.ariaLabel).toBe(PRAYER);
      const dice = box.querySelectorAll('.dh-pool-die');
      expect(dice.map(die => die.querySelector('strong')!.text())).toEqual(['4', '2']);
      const [spend, remove] = dice[0].querySelectorAll('button');
      // v1: "+" titled "Spend this die to gain 4 Hope" (disabled at full Hope) and "×" titled "Remove die showing 4 (manual use)".
      expect([spend.text(), spend.title, spend.ariaLabel, spend.disabled]).toEqual(['+', 'Spend this die to gain 4 Hope', 'Spend Prayer Dice die to gain 4 Hope', hope >= 6]);
      expect([remove.text(), remove.title, remove.ariaLabel, remove.disabled]).toEqual(['×', 'Remove die showing 4 (manual use)', 'Remove Prayer Dice die showing 4', false]);
      // The effects tab does not count the dice.
      expect(root.buttons().some(button => button.text() === 'Effects')).toBe(true);
      if (hope >= 6) continue;
      await spend.click();
      await settle();
      const gained = Math.min(4, 6 - hope);
      expect(c.hope.on).toBe(hope + gained);
      expect(held(c)).toEqual([{ name: 'Prayer Dice 2 (2)', until: 'session', face: 2 }]);
      // v1's chat line: "Spent die 4: gained N Hope." under the pool's label.
      expect(commit.mock.calls[0][0].reports).toEqual([expect.objectContaining({ title: PRAYER, lines: [`Spent die 4: gained ${gained} Hope.`] })]);
    }
  });

  it('removes a die without a report and shows "No dice rolled" without dice, in the quick-access card too', async () => {
    installFakeDom();
    const c = seraph(LIVE, 1, false);
    expect((await dicePoolViews(c, c.features.find(feature => feature.name === PRAYER)!.automation))[0]).toEqual({ label: PRAYER, dice: [] });
    await rollV2(c, [3]);
    const commit = vi.fn(async (request: V2CommitRequest) => { applyOperations(c, request.runs.flatMap(run => run.result.operations)); return true; });
    const key = `effect:${c.effects[0].id}`;
    expect(await v2RunAction(c, { commit, commitReports: true }, { sourceKey: key, ruleId: 'action-remove', changed: 'Remove', rowLabel: PRAYER })).toBe('');
    expect(c.effects).toEqual([]);
    expect(commit.mock.calls[0][0].reports ?? []).toEqual([]);
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onV2Commit: commit }) as unknown as FakeElement;
    await settle();
    expect(root.querySelector('.dh-dice-pool')!.text()).toBe('No dice rolled');
  });
});

describe('Z3 Prayer Dice: mitigation', () => {
  it('reduces incoming damage by the die and ends only that die, as v1', async () => {
    for (let seed = 1; seed <= 30; seed++) {
      const next = random(seed);
      const faces = [1 + next(4), 1 + next(4), 1 + next(4)];
      const v2 = seraph(LIVE, 3, false);
      // v1's options: one per die, from its own effect (v1's mitigation was retired in task M2).
      const v1 = v1Roll(v2, faces);
      await rollV2(v2, faces);
      v2.hp.slots = 8; v2.hp.on = 0; v2.armorTrack.slots = 0; v2.armorTrack.on = 0;
      const o2 = availableMitigations(v2);
      expect(o2.map(m => [m.source, m.option.label]), `seed ${seed}`).toEqual(v1.effects.map(e => [e.name, e.mitigation![0].label]));
      const pick = next(o2.length);
      const base = { damage: 1 + next(20), type: 'physical' as const, armor: false, armorCount: 1 };
      const i2: DamageInput = { ...base, selected: new Set([o2[pick].id]), rolls: {} };
      const r2 = computeDamage(v2, o2, i2, () => 1);
      // v1 reduced the incoming damage by the die's face before the thresholds, and ended only that die.
      const reduced = computeDamage(v2, o2, { ...base, damage: Math.max(0, base.damage - v1.effects[pick].counter!.value), selected: new Set(), rolls: {} }, () => 1);
      expect([r2.final, r2.hp, r2.error], `seed ${seed}`).toEqual([reduced.final, reduced.hp, reduced.error]);
      applyDamage(v2, r2, base.type, () => 1);
      expect(v2.hp.on, `seed ${seed}`).toBe(reduced.hp);
      expect(held(v2), `seed ${seed}`).toEqual(held({ effects: v1.effects.filter((_, i) => i !== pick) } as CharacterSheet));
    }
  });
});

describe('Z3 Prayer Dice: saved sheets', () => {
  it('keeps v2 dice through a save and load, as session effects the next session ends', async () => {
    const c = seraph(LIVE, 2, false);
    await rollV2(c, [1, 3]);
    const loaded = normalizeSheet(JSON.parse(JSON.stringify(c)) as Partial<CharacterSheet>, 'Seraph');
    expect(syncAutomationState(loaded)).toBeUndefined();
    expect(held(loaded)).toEqual([{ name: 'Prayer Dice 1 (3)', until: 'session', face: 3 }, { name: 'Prayer Dice 2 (1)', until: 'session', face: 1 }]);
    expect(sheetSources(loaded).sources.filter(source => source.kind === 'effect').map(source => source.params)).toEqual([{ n: 1, value: 3 }, { n: 2, value: 1 }]);
    // v1's dice last the session too (until: "session"); the host's new session removes both (OnlineSessionServerTest).
    expect(held({ effects: v1Roll(c, [1, 3]).effects } as CharacterSheet)).toEqual(held(loaded));
  });

  it('hydrates a v1 Seraph with held dice: the feature becomes v2, the dice migrate to the v2 die effects, nothing mirrors pool state', async () => {
    const c = seraph(V1, 2, false);
    c.effects.push(...v1Roll(c, [4, 2]).effects);
    expect(syncAutomationState(c)).toBeUndefined();
    // A v1 source has no record (task M2c: no v1 mirror).
    expect(readAutomationState(c)?.sources[c.features.find(feature => feature.name === PRAYER)!.instanceId!]).toBeUndefined();
    const live = JSON.parse(liveCatalogText('classes.json')) as CompendiumFile;
    updateCharacterAutomation(c, [live]);
    const saved = normalizeSheet(JSON.parse(JSON.stringify(c)) as Partial<CharacterSheet>, 'Seraph');
    expect(syncAutomationState(saved)).toBeUndefined();
    const feature = saved.features.find(item => item.name === PRAYER)!;
    expect(feature.automation).toEqual(LIVE.features.find(item => item.name === PRAYER)!.automation);
    // A v2 source declares no pool state: the legacy mirror record of the feature is gone.
    expect(readAutomationState(saved)?.sources[feature.instanceId!]?.state).toBeUndefined();
    // A held v1 die is no pool die of the sheet (task M2c): the one-time data migration converted saved dice.
    expect(saved.effects.map(effect => isPoolDie(effect, dicePoolEffectKeys(saved)))).toEqual([false, false]);
    // The one-time data migration converts each held v1 die to the die effect the v2 roll applies.
    const migrated = saved.effects.map(effect => convertV1EffectInstance(effect));
    const fresh = seraph(LIVE, 2, false);
    await rollV2(fresh, [4, 2]);
    const shape = (effect: Record<string, unknown>) => { const { id: _id, source: _source, sourceKey: _key, ...rest } = effect; return rest; };
    expect(migrated.map(effect => shape(effect as never))).toEqual(fresh.effects.map(effect => shape(effect as never)));
    expect(migrated.map(effect => effect.id)).toEqual(saved.effects.map(effect => effect.id));
    saved.effects = migrated as never;
    expect(syncAutomationState(saved)).toBeUndefined();
    expect(sheetSources(saved).problems).toEqual([]);
    expect(held(saved)).toEqual([{ name: 'Prayer Dice 1 (4)', until: 'session', face: 4 }, { name: 'Prayer Dice 2 (2)', until: 'session', face: 2 }]);
  });
});
