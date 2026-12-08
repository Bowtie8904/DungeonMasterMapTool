// Special card actions on generic steps (a test card's `startCountdown`, another's host roll) and Vitality's permanent effect,
// whose recorded `permanentGrants` sheet edit mode reverses.
import { describe, expect, it } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { sharedText } from '../daggerheart/text-catalog';
import { mockCharacter, normalizeSheet, type CharacterSheet } from '../daggerheart/data';
import type { ActiveEffect } from '../daggerheart/engine';
import { removePermanentEffect } from '../daggerheart/permanent-effect';
import { migrateVitality, removeVitality } from '../daggerheart/vitality';
import { buildBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { runRule, type Operation, type RuntimeSource } from './runtime';
import type { Automation, Effect, Rule } from './schema';
import { actionReport, costText } from '../daggerheart/automation/surfaces';
import { withTexts } from '../test-support/automation-texts';

type Entry = { id: string; name: string; automation?: Automation };
const entry = (id: string): Entry => testEntry<Entry>('domain-cards', id);
type AnyStep = Record<string, unknown> & { type: string };
/** The steps of a card's action, depth first (branches included). */
const stepsOf = (card: Entry): AnyStep[] => {
  const out: AnyStep[] = [];
  const walk = (steps: unknown[]) => steps.forEach(step => {
    out.push(step as AnyStep);
    for (const key of ['then', 'else'] as const) if (Array.isArray((step as AnyStep)[key])) walk((step as AnyStep)[key] as unknown[]);
  });
  walk(card.automation!.rules.find(rule => rule.id === 'action-use')!.steps);
  return out;
};
const step = (card: Entry, type: string) => stepsOf(card).find(item => item.type === type)!;
const COUNTDOWN = entry('test-countdown-card');
const HOST_ROLL = entry('test-host-roll-card');

function sheet(card?: Entry): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.loadout = [];
  c.hp.on = 0; c.stress.on = 0;
  if (card) c.loadout.push({ name: card.name, domain: 'Midnight', level: 1, recall: 0, cardType: 'Spell', text: '', instanceId: 'c1',
    automation: structuredClone(card.automation) } as never);
  return c;
}

const source = (c: CharacterSheet, name: string): RuntimeSource => sheetSources(c).sources.find(item => item.name === name)!;

async function run(c: CharacterSheet, name: string, fear: number, answers: { amount?: number } = {}) {
  const rolls: unknown[] = [];
  const ctx = { ...sheetContext(c, { sources: sheetSources(c).sources, fear: { value: fear, max: 12 } }),
    interactions: { requestAmount: () => answers.amount ?? 0, requestChatRoll: (request: unknown) => { rolls.push(request); return true; } } };
  const src = source(c, name);
  const result = await runRule(ctx, src, 'action-use');
  return { result, rolls, src, ctx };
}

describe('special card actions', () => {
  it('a countdown card marks one Stress and starts its countdown, named with the character', async () => {
    const c = sheet(COUNTDOWN);
    c.name = 'Ana';
    const declared = step(COUNTDOWN, 'startCountdown') as unknown as { name: string; start: number };
    const name = declared.name.replace('{actor}', 'Ana');
    const { result, src, ctx } = await run(c, COUNTDOWN.name, 0);
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    expect(result.operations.filter(op => op.type !== 'report').map(({ type, ...rest }) => ({ type, ...rest }))).toEqual([
      expect.objectContaining({ type: 'spend', amount: 1, before: 0, after: 1 }),
      { type: 'startCountdown', source: src.key, name, start: declared.start },
    ]);
    const rule = src.automation.rules.find(item => item.id === 'action-use')!;
    const lines = actionReport(ctx, src, rule, result, { origin: 'sheet' } as never).lines;
    expect(lines).toEqual([sharedText('report.spent', { cost: costText([{ pool: { track: 'stress' }, amount: 1 }] as never) }),
      sharedText('report.countdown', { name, amount: declared.start }), step(COUNTDOWN, 'report').text]);
    const batch = buildBatch(ctx.state, result, { actor: 'self', actors: { self: 'hero' }, source: src, rule: 'action-use' });
    expect(batch.operations.find(op => op.type === 'startCountdown')).toEqual({ type: 'startCountdown', source: src.key, name, start: declared.start });
  });

  it('a host-roll card takes Fear and has the host post its damage roll with the commit, in one request', async () => {
    const c = sheet(HOST_ROLL);
    const { result, rolls, src, ctx } = await run(c, HOST_ROLL.name, 3, { amount: 2 });
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    // Nothing is posted by the sheet before the commit: the host rolls and posts it in the batch's transaction.
    expect(rolls).toEqual([]);
    expect(result.operations.map(op => op.type)).toEqual(['use', 'changeFear', 'hostRoll']);
    expect(result.operations.find(op => op.type === 'changeFear')).toEqual(
      { type: 'changeFear', operation: 'clear', requested: 2, before: 3, after: 1 });
    // `{result}` (the total) and `{fear}` (the Fear the commit left) are filled by the host.
    const declared = step(HOST_ROLL, 'requestChatRoll') as unknown as { label: string; sides: number; damage: string; consequence: string };
    const hostRoll = { type: 'hostRoll', source: src.key, label: declared.label, count: 2, sides: declared.sides, damage: declared.damage,
      consequence: declared.consequence.replace('{taken}', '2') };
    expect(result.operations.find(op => op.type === 'hostRoll')).toEqual(hostRoll);
    const batch = buildBatch(ctx.state, result, { actor: 'self', actors: { self: 'hero' }, source: src, rule: 'action-use' });
    expect(batch.operations.find(op => op.type === 'hostRoll')).toEqual(hostRoll);
  });

  it('a host-roll card with no Fear taken posts its two lines and rolls nothing', async () => {
    const c = sheet(HOST_ROLL);
    const { result, rolls, src, ctx } = await run(c, HOST_ROLL.name, 2, { amount: 0 });
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    expect(rolls).toEqual([]);
    const rule = src.automation.rules.find(item => item.id === 'action-use') as Rule;
    expect(actionReport(ctx, src, rule, result, { origin: 'sheet' } as never).lines)
      .toEqual(stepsOf(HOST_ROLL).filter(item => item.type === 'report').map(item => String(item.text).replace('{remaining}', '2')));
  });

  it('a host-roll run with a roll reports nothing of its own (the roll card is the record)', async () => {
    const c = sheet(HOST_ROLL);
    const { result, src, ctx } = await run(c, HOST_ROLL.name, 3, { amount: 1 });
    if (result.status !== 'completed') throw new Error(result.status);
    const rule = src.automation.rules.find(item => item.id === 'action-use') as Rule;
    expect(actionReport(ctx, src, rule, result, { origin: 'sheet' } as never).lines).toEqual([]);
  });
});

describe('a chat roll as the only record', () => {
  const card = (steps: unknown[]): Entry => ({ id: 'chat-roll-card', name: 'Chat Roll Card', automation: { rules: [{ id: 'action-use',
    label: 'Roll', trigger: { type: 'action' }, steps, texts: { button: 'Roll', reportTitle: 'Chat Roll Card - Roll', roll: 'Roll' } }] } as never });
  const report = async (steps: unknown[]) => {
    const c = sheet(card(steps));
    c.hope.on = 3;
    const { result, src, ctx } = await run(c, 'Chat Roll Card', 0);
    if (result.status !== 'completed') throw new Error(result.status);
    return actionReport(ctx, src, src.automation.rules[0] as Rule, result, { origin: 'sheet' } as never);
  };
  const roll = { type: 'requestChatRoll', label: 'Roll', count: 1, sides: 6 };

  it('posts no action report when the chat roll is all the run did', async () => {
    expect(await report([roll])).toMatchObject({ lines: [], silent: true });
  });

  it('still reports what the run spent alongside its chat roll', async () => {
    const spent = await report([roll, { type: 'spend', resource: { track: 'hope' }, amount: 1 }]);
    expect(spent.silent).toBeUndefined();
    expect(spent.lines.length).toBeGreaterThan(0);
  });
});

describe('the same steps under another source', () => {
  const automation: Automation = { rules: [{ id: 'action-use', label: 'Keep watch', trigger: { type: 'action' }, steps: [
    { type: 'applyEffect', effect: { key: 'Ward', name: 'Ward', kind: 'buff', duration: 'permanent', stacking: 'stack' }, as: 'ward' },
    { type: 'grant', stat: 'stress', amount: 2, lifetime: 'permanent', record: { expr: 'results.ward' } },
    { type: 'startCountdown', name: 'Watch of {who}', values: { who: { expr: 'actor.name' } }, start: { expr: '3 + 1' } },
  ] }] };
  // With its required texts, as the row "Sentinel" shows them.
  withTexts(automation, 'Sentinel');

  it('runs a permanent recorded grant and a countdown with other names and values', async () => {
    const c = sheet();
    c.name = 'Bo';
    c.features = [{ name: 'Sentinel', text: '', automation, instanceId: 'f1' } as never];
    const src = source(c, 'Sentinel');
    const ctx = { ...sheetContext(c, { sources: sheetSources(c).sources }), createId: () => 'ward-1' };
    const result = await runRule(ctx, src, 'action-use');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.operations.find(op => op.type === 'grant')).toEqual(
      { type: 'grant', source: src.key, stat: 'stress', lifetime: 'permanent', amount: 2, holder: 'self', effect: 'ward-1' });
    expect(result.operations.find(op => op.type === 'startCountdown')).toMatchObject({ name: 'Watch of Bo', start: 4 });
    const batch = buildBatch(ctx.state, result, { actor: 'self', actors: { self: 'hero' }, source: src, rule: 'action-use' });
    expect(batch.operations.find(op => op.type === 'grant')).toMatchObject({ holder: 'hero', effect: 'ward-1' });
  });

  it('never removes a permanent effect through a rule', async () => {
    const c = sheet();
    c.effects = [{ id: 'p1', name: 'Ward', key: 'Ward', kind: 'buff', until: 'permanent' } as unknown as ActiveEffect];
    c.features = [{ name: 'Sentinel', text: '', instanceId: 'f1',
      automation: withTexts({ rules: [{ id: 'action-use', label: 'End', trigger: { type: 'action' }, steps: [{ type: 'removeEffect', key: 'Ward' }] }] }, 'Sentinel') } as never];
    const src = source(c, 'Sentinel');
    const result = await runRule(sheetContext(c, { sources: sheetSources(c).sources }), src, 'action-use');
    if (result.status !== 'completed') throw new Error(result.status);
    expect(result.operations.filter((op: Operation) => op.type === 'removeEffect')).toEqual([]);
  });
});

describe('Vitality permanent effect: edit-mode removal', () => {
  for (const [label, totals, benefits] of [['totals at their slots', { hp: 6, stress: 6 }, ['hp', 'stress', 'thresholds']],
    ['totals above their slots', { hp: 12, stress: 12 }, ['stress', 'hp']], ['one track', { hp: 12, stress: 6 }, ['stress', 'thresholds']]] as const) {
    it(`records the instance and reverses its grants in edit mode (${label})`, () => {
      // The sheet after the Vitality action: the slots already gained, the benefits listed and no effect recorded yet.
      const c = sheet();
      c.vitalityBenefits = [...benefits];
      for (const stat of ['hp', 'stress'] as const) {
        const gained = (benefits as readonly string[]).includes(stat) ? 1 : 0;
        c[stat].slots = 6 + gained; c[stat].total = Math.max(6 + gained, totals[stat]); c[stat].on = 6 + gained;
      }
      // The tracks before the action: the removal takes back the slot and the total the grant raised.
      const before = { hp: { slots: 6, total: totals.hp, on: 6 }, stress: { slots: 6, total: totals.stress, on: 6 } };
      migrateVitality(c);
      expect(c.effects).toHaveLength(1);
      expect(c.effects[0]).toMatchObject({ id: 'vitality-permanent', key: 'Vitality', name: 'Vitality', until: 'permanent', stacking: 'stack', vitality: true });
      expect((c.effects[0] as unknown as Effect).automation?.rules.flatMap(rule => rule.steps))
        .toEqual((benefits as readonly string[]).includes('thresholds') ? [{ type: 'modify', stat: 'thresholds', value: 2 }] : []);
      // Reloading the sheet (normalizeSheet runs migrateVitality) keeps exactly the one instance.
      const reloaded = normalizeSheet(structuredClone(c), c.name);
      expect(reloaded.effects.map(effect => effect.until)).toEqual(['permanent']);
      expect(reloaded.vitalityBenefits).toEqual([...benefits]);
      expect(removePermanentEffect(c, c.effects[0], false)).toBe(false);
      removeVitality(c, c.effects[0], true);
      for (const stat of ['hp', 'stress'] as const) expect(c[stat], stat).toEqual(before[stat]);
      expect(c.effects).toEqual([]);
      // The removal markers, so a reload re-creates nothing and the host's save check sees an explicit removal.
      expect([c.vitalityBenefits, c.vitalityEffectRemoved, c.vitalityRemoval?.editMode]).toEqual([[...benefits], true, true]);
      const afterRemoval = normalizeSheet(structuredClone(c), c.name);
      expect(afterRemoval.effects).toEqual([]);
      for (const stat of ['hp', 'stress'] as const) expect(afterRemoval[stat], stat).toEqual(before[stat]);
    });
  }
});
