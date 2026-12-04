// Task I5: the v1 special card actions (`specialAction`) and Vitality's stored effect. Mass Disguise and Night Terror convert onto
// generic steps (a new `startCountdown`, `requestChatRoll.values`); Vitality's card action stays v1 for its card vaulting (J4), and
// its stored effect converts to a `permanent` effect whose `permanentGrants` edit mode reverses exactly as v1's removeVitality.
import { describe, expect, it } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
import { mockCharacter, normalizeSheet, type CharacterSheet } from '../daggerheart/data';
import type { ActiveEffect } from '../daggerheart/engine';
import { removePermanentEffect } from '../daggerheart/permanent-effect';
import { migrateVitality, removeVitality } from '../daggerheart/vitality';
import { buildBatch } from './batch';
import { loadCatalogSources } from './catalog';
import { convertV1Automation, convertV1VitalityEffect } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { runRule, type Operation, type RuntimeSource } from './runtime';
import type { Automation, Rule } from './schema';
import { actionReport } from './surfaces';
import type { Automation as V1Automation } from './v1-types';

import { withTexts } from './test-texts';
type Entry = { id: string; name: string; automation?: V1Automation };
const domainCards = JSON.parse(v1CatalogText('domain-cards.json')) as { entries: Entry[] } & Record<string, unknown>;
const entry = (id: string): Entry => structuredClone(domainCards.entries.find(item => item.id === id)!);

function sheet(card?: Entry): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.loadout = [];
  c.hp.on = 0; c.stress.on = 0;
  if (card) c.loadout.push({ name: card.name, domain: 'Midnight', level: 1, recall: 0, cardType: 'Spell', text: '', instanceId: 'c1',
    automation: convertV1Automation(structuredClone(card.automation), 'domain-cards', '/automation', new Map(), card.name, card.name,
      { source: card.name }) } as never);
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

describe('I5 conversion of specialAction', () => {
  it('converts the maintained Vitality, Mass Disguise and Night Terror (Vitality since J4)', () => {
    const { legacy } = loadCatalogSources({ ...domainCards, entries: ['mass-disguise', 'night-terror', 'vitality'].map(entry) });
    expect(legacy).toEqual([]);
  });

  it('rejects fields v1\'s host ignores beside the kind', () => {
    const reject = (action: Record<string, unknown>) => {
      try { convertV1Automation({ actions: [{ id: 'use', label: 'Use', ...action }] }, 'domain-cards', '/automation'); }
      catch (error) { return (error as CatalogValidationError).diagnostics[0].path; }
      throw new Error('converted');
    };
    expect(reject({ specialAction: 'nightTerror', cost: { hope: 1 } })).toBe('/automation/actions/0/cost');
    expect(reject({ specialAction: 'massDisguise', cost: { stress: 2 } })).toBe('/automation/actions/0/cost');
    expect(reject({ specialAction: 'massDisguise', steps: [] })).toBe('/automation/actions/0/steps');
    expect(reject({ specialAction: 'massDisguise', uses: { max: 1, per: 'rest' } })).toBe('/automation/actions/0/uses');
  });
});

describe('I5 parity with v1 (SpecialCardActions.apply)', () => {
  it('Mass Disguise marks one Stress and starts "Mass Disguise — <character>" at 8, as v1', async () => {
    const c = sheet(entry('mass-disguise'));
    c.name = 'Ana';
    const { result, src, ctx } = await run(c, 'Mass Disguise', 0);
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    expect(result.operations.filter(op => op.type !== 'report').map(({ type, ...rest }) => ({ type, ...rest }))).toEqual([
      expect.objectContaining({ type: 'spend', amount: 1, before: 0, after: 1 }),
      { type: 'startCountdown', source: src.key, name: 'Mass Disguise — Ana', start: 8 },
    ]);
    const rule = src.automation.rules.find(item => item.id === 'action-use')!;
    expect(actionReport(ctx, src, rule, result, { origin: 'sheet' } as never).lines).toEqual(['spent 1 Stress',
      'started the countdown Mass Disguise — Ana (8)', 'The GM ticks it down as a consequence; the disguises drop when it triggers.']);
    const batch = buildBatch(ctx.state, result, { actor: 'self', actors: { self: 'hero' }, source: src, rule: 'action-use' });
    expect(batch.operations.find(op => op.type === 'startCountdown')).toEqual({ type: 'startCountdown', source: src.key, name: 'Mass Disguise — Ana', start: 8 });
  });

  it('Night Terror steals Fear and has the host post its d6 damage roll with the commit, in one request', async () => {
    const c = sheet(entry('night-terror'));
    const { result, rolls, src, ctx } = await run(c, 'Night Terror', 3, { amount: 2 });
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    // Nothing is posted by the sheet before the commit: the host rolls and posts it in the batch's transaction.
    expect(rolls).toEqual([]);
    expect(result.operations.map(op => op.type)).toEqual(['use', 'changeFear', 'hostRoll']);
    expect(result.operations.find(op => op.type === 'changeFear')).toEqual(
      { type: 'changeFear', operation: 'clear', requested: 2, before: 3, after: 1 });
    // `{result}` (the total) and `{fear}` (the Fear the commit left) are the host's; the Java test compares them with v1's lines.
    const hostRoll = { type: 'hostRoll', source: src.key, label: 'Night Terror damage', count: 2, sides: 6, damage: 'physical',
      consequence: 'Stole and discarded 2 GM Fear (remaining: {fear}). Damage to each Horrified target: {result}.' };
    expect(result.operations.find(op => op.type === 'hostRoll')).toEqual(hostRoll);
    const batch = buildBatch(ctx.state, result, { actor: 'self', actors: { self: 'hero' }, source: src, rule: 'action-use' });
    expect(batch.operations.find(op => op.type === 'hostRoll')).toEqual(hostRoll);
  });

  it('Night Terror with no Fear stolen posts v1\'s two lines and rolls nothing', async () => {
    const c = sheet(entry('night-terror'));
    const { result, rolls, src, ctx } = await run(c, 'Night Terror', 2, { amount: 0 });
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    expect(rolls).toEqual([]);
    const rule = src.automation.rules.find(item => item.id === 'action-use') as Rule;
    expect(actionReport(ctx, src, rule, result, { origin: 'sheet' } as never).lines)
      .toEqual(['Stole and discarded 0 GM Fear (remaining: 2).', 'Damage to each Horrified target: 0 (no Fear stolen).']);
  });

  it('a Night Terror run with a roll reports nothing of its own (the roll card is the record)', async () => {
    const c = sheet(entry('night-terror'));
    const { result, src, ctx } = await run(c, 'Night Terror', 3, { amount: 1 });
    if (result.status !== 'completed') throw new Error(result.status);
    const rule = src.automation.rules.find(item => item.id === 'action-use') as Rule;
    expect(actionReport(ctx, src, rule, result, { origin: 'sheet' } as never).lines).toEqual([]);
  });
});

describe('I5 reuse under another source (criterion 3)', () => {
  const automation: Automation = { rules: [{ id: 'action-use', label: 'Keep watch', trigger: { type: 'action' }, steps: [
    { type: 'applyEffect', effect: { key: 'Ward', name: 'Ward', kind: 'buff', duration: 'permanent', stacking: 'stack' }, as: 'ward' },
    { type: 'grant', stat: 'stress', amount: 2, lifetime: 'permanent', record: { expr: 'results.ward' } },
    { type: 'startCountdown', name: 'Watch of {who}', values: { who: { expr: 'actor.name' } }, start: { expr: '3 + 1' } },
  ] }] };
  // Task TX2b: with its required texts, as the row "Sentinel" shows them.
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

describe('I5 Vitality effect: convertV1VitalityEffect and edit-mode removal parity with v1', () => {
  for (const [label, totals, benefits] of [['totals at their slots', { hp: 6, stress: 6 }, ['hp', 'stress', 'thresholds']],
    ['totals above their slots', { hp: 12, stress: 12 }, ['stress', 'hp']], ['one track', { hp: 12, stress: 6 }, ['stress', 'thresholds']]] as const) {
    it(`reverses the grants exactly as removeVitality (${label})`, () => {
      // The sheet after v1's Vitality action: the slots already gained, the effect recorded by migrateVitality.
      const v1 = sheet();
      v1.vitalityBenefits = [...benefits];
      for (const stat of ['hp', 'stress'] as const) {
        const gained = (benefits as readonly string[]).includes(stat) ? 1 : 0;
        v1[stat].slots = 6 + gained; v1[stat].total = Math.max(6 + gained, totals[stat]); v1[stat].on = 6 + gained;
      }
      const v2 = structuredClone(v1);
      // The effect v1's migrateVitality recorded (task M2: migrateVitality now records the converted v2 instance itself).
      const manualChanges: { hp?: number; stress?: number } = {};
      const vitalityTotalChanges: { hp?: number; stress?: number } = {};
      for (const stat of ['hp', 'stress'] as const) if ((benefits as readonly string[]).includes(stat)) {
        manualChanges[stat] = 1;
        if (v1[stat].total === v1[stat].slots) vitalityTotalChanges[stat] = 1;
      }
      const legacy = { id: 'vitality-permanent', name: 'Vitality', kind: 'buff', until: 'manual', source: 'Vitality', vitality: true,
        manualChanges, vitalityTotalChanges, text: 'Vitality',
        modifiers: (benefits as readonly string[]).includes('thresholds') ? [{ stat: 'thresholds', value: 2 }] : [] } as unknown as ActiveEffect;
      v1.effects = [legacy];
      const converted = convertV1VitalityEffect(legacy);
      const migrated = structuredClone(v2);
      migrateVitality(migrated);
      expect({ ...migrated.effects[0], text: 'Vitality' }).toEqual({ ...converted, text: 'Vitality' });
      expect(converted).toMatchObject({ id: legacy.id, key: 'Vitality', name: 'Vitality', until: 'permanent', stacking: 'stack', vitality: true });
      expect(converted.automation?.rules.flatMap(rule => rule.steps))
        .toEqual((benefits as readonly string[]).includes('thresholds') ? [{ type: 'modify', stat: 'thresholds', value: 2 }] : []);
      v2.effects = [converted as unknown as ActiveEffect];
      // Reloading the converted sheet (normalizeSheet runs migrateVitality) keeps exactly the one converted effect.
      const reloaded = normalizeSheet(structuredClone(v2), v2.name);
      expect(reloaded.effects.map(effect => effect.until)).toEqual(['permanent']);
      expect(reloaded.vitalityBenefits).toEqual(v1.vitalityBenefits);
      removeVitality(v1, v1.effects[0], true);
      expect(removePermanentEffect(v2, v2.effects[0], false)).toBe(false);
      expect(removePermanentEffect(v2, v2.effects[0], true)).toBe(true);
      for (const stat of ['hp', 'stress'] as const) expect(v2[stat], stat).toEqual(v1[stat]);
      expect(v2.effects).toEqual([]);
      // The same markers as v1's removal, so a reload re-creates nothing and the host's save check sees an explicit removal.
      expect([v2.vitalityBenefits, v2.vitalityEffectRemoved, v2.vitalityRemoval?.editMode])
        .toEqual([v1.vitalityBenefits, v1.vitalityEffectRemoved, v1.vitalityRemoval?.editMode]);
      const afterRemoval = normalizeSheet(structuredClone(v2), v2.name);
      expect(afterRemoval.effects).toEqual([]);
      for (const stat of ['hp', 'stress'] as const) expect(afterRemoval[stat], stat).toEqual(v1[stat]);
    });
  }

  it('rejects an authored vitality effect and inconsistent records', () => {
    const path = (fn: () => unknown) => { try { fn(); } catch (error) { return (error as CatalogValidationError).diagnostics[0].path; } throw new Error('converted'); };
    expect(path(() => convertV1Automation({ actions: [{ id: 'a', label: 'A', steps: [{ op: 'effect',
      effect: { name: 'Vitality', kind: 'buff', vitality: true } }] }] } as never, 'domain-cards', '/automation'))).toMatch(/vitality$/);
    expect(path(() => convertV1VitalityEffect({ id: 'v', name: 'Vitality', kind: 'buff', vitality: true, manualChanges: { hp: 1 },
      vitalityTotalChanges: { stress: 1 } }))).toBe('/effect/vitalityTotalChanges/stress');
    expect(path(() => convertV1VitalityEffect({ id: 'v', name: 'Vitality', kind: 'buff' }))).toBe('/effect/vitality');
  });
});
