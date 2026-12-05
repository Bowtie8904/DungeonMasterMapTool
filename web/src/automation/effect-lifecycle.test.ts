// The effect lifecycle: end conditions, token pools, required effects, resource while conditions and prepared modifiers of
// test catalog entries, run through the browser lifecycle (damage application, state settling) and the roll dialog.
import { testCatalog } from '../test-support/test-catalogs';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { applyDamage, availableMitigations, computeDamage } from '../daggerheart/damage';
import { mockCharacter, type CharacterSheet, type InventoryItem } from '../daggerheart/data';
import { syncEffectDependencies, syncResources, type ActiveEffect } from '../daggerheart/engine';
import { sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { endEffects, settleEffects } from '../daggerheart/automation/lifecycle';
import { runRule, type Operation, type RuntimeSource } from './runtime';
import type { Automation, Effect } from './schema';
import { rollOptionViews } from '../daggerheart/automation/surfaces';

type Entry = { id: string; name: string; automation?: Automation; features?: Array<{ name: string; automation: Automation }> };
const catalog = (file: string): Entry[] => testCatalog<{ entries: Entry[] }>(file).entries;
const entry = (file: string, id: string): Entry => structuredClone(catalog(file).find(item => item.id === id)!);

function sheet(): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.hp.on = 0; c.stress.on = 0; c.hope.on = 4; c.armorTrack.on = 0; c.scars = 0; c.permanentHp = 0;
  return c;
}

/** Test effect definitions: one ending on Severe damage, one on two HP marked by one hit, and a chain of required effects. */
const ENDS_ON_SEVERE = { key: 'Test Glyph', name: 'Test Glyph', kind: 'buff', duration: 'manual', stacking: 'replaceKey',
  ends: [{ event: 'damage.after', when: { expr: 'event.damage.amount > 0 && event.damage.severity >= 3' } }] };
const ENDS_ON_TWO_HP = { key: 'Test Two Hit Ward', name: 'Test Two Hit Ward', kind: 'buff', duration: 'manual', stacking: 'replaceKey',
  ends: [{ event: 'hp.marked', when: { expr: 'event.marked.damage && event.marked.count >= 2' } }] };
const requiring = (name: string, required?: string) => ({ key: name, name, kind: 'buff', duration: 'manual', stacking: 'replaceKey',
  ...required && { while: { expr: `hasEffect("${required}")` } } });

/** A stored effect instance of an effect definition. */
const stored = (effect: unknown, id: string, extra: Record<string, unknown> = {}): ActiveEffect => {
  const { duration, ...definition } = effect as Effect;
  return { ...definition, id, until: duration, ...extra } as unknown as ActiveEffect;
};

function carry(c: CharacterSheet, item: Entry): InventoryItem {
  const row: InventoryItem = { name: item.name, type: 'consumable', qty: 2, automation: item.automation };
  c.inventory.push(row);
  syncResources(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return row;
}

function source(c: CharacterSheet, name: string): RuntimeSource {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  // An effect is named like the card that applies it; prefer the effect's own source.
  return sources.find(item => item.name === name && item.kind === 'effect') ?? sources.find(item => item.name === name)!;
}

/** Applies a completed run to the sheet the way the host's batch commit stores it (AutomationBatch.apply). */
function commit(c: CharacterSheet, src: RuntimeSource, operations: readonly Operation[], state: { pools?: Record<string, number>;
  actors: Record<string, { tracks: { hp: { marked: number }; stress: { marked: number }; hope: { current: number } } }> }): void {
  c.resources = { ...c.resources, ...state.pools };
  const self = state.actors.self.tracks;
  c.hp.on = self.hp.marked; c.stress.on = self.stress.marked; c.hope.on = self.hope.current;
  for (const op of operations) {
    if (op.type === 'applyEffect') {
      const { duration, ...definition } = op.effect as unknown as Effect;
      c.effects.push({ ...definition, id: op.id as string, until: duration, source: src.name, sourceKey: op.source as string,
        sourceActorId: 'self', params: op.params } as unknown as ActiveEffect);
    } else if (op.type === 'removeEffect') c.effects = c.effects.filter(effect => effect.id !== op.id);
    else if (op.type === 'consumeItem') {
      const item = c.inventory.find(row => row.instanceId === op.source);
      if (item) item.qty -= Number(op.amount);
    }
  }
  expect(syncAutomationState(c)).toBeUndefined();
}

async function run(c: CharacterSheet, name: string, rule: string, event?: Record<string, unknown>) {
  const src = source(c, name);
  let n = 0;
  const ctx = { ...sheetContext(c, { sources: sheetSources(c).sources }), createId: () => `v2-effect-${++n}` };
  const result = await runRule(ctx, src, rule, event);
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  commit(c, src, result.operations, result.state);
  return result;
}

function damage(c: CharacterSheet, amount: number, type: 'physical' | 'magic' = 'physical'): void {
  const result = computeDamage(c, availableMitigations(c), { damage: amount, type, armor: false, selected: new Set() });
  expect(applyDamage(c, result, type)).not.toBeNull();
}

const names = (c: CharacterSheet) => c.effects.map(effect => effect.name);

describe('damage.after and hp.marked end conditions (browser damage application)', () => {
  async function applied(file: string, id: string, rule: string, hit: (c: CharacterSheet) => void, effect: string) {
    const item = entry(file, id);
    const c2 = sheet();
    carry(c2, item);
    await run(c2, item.name, rule);
    expect(names(c2)).toContain(effect);
    hit(c2);
    return names(c2).includes(effect);
  }

  const DRAUGHT = 'test-ending-effects-draught';

  it.each([
    ['marking HP ends it', 3, false],
    ['no damage keeps it', 0, true],
  ])('an effect ending on hp.marked: %s', async (_name, amount, kept) => {
    expect(await applied('consumables', DRAUGHT, 'action-ward', c => { if (amount) damage(c, amount); }, 'Test Ward')).toBe(kept);
  });

  it.each([
    ['Minor damage keeps it', 1, true],
    ['Severe damage ends it', 30, false],
  ])('an effect ending on any damage, and one ending on Severe damage (the glyph): %s', async (_name, amount, keptGlyph) => {
    // The guard ends on any damage taken; the glyph only on Severe damage.
    expect(await applied('consumables', DRAUGHT, 'action-guard', c => damage(c, amount), 'Test Guard')).toBe(false);
    const glyph = entry('domain-cards', 'test-plain-card');
    const c2 = sheet();
    c2.loadout = [{ name: glyph.name, domain: 'Blood', level: 1, recall: 0, type: 'Spell', text: '', automation: glyph.automation } as never];
    expect(syncAutomationState(c2)).toBeUndefined();
    c2.effects.push(stored(ENDS_ON_SEVERE, 'glyph', { source: glyph.name }));
    damage(c2, amount);
    expect(names(c2).includes('Test Glyph')).toBe(keptGlyph);
  });

  it('counts the HP of one hit for endOnMarkedHpCount and reports a negated hit as no damage', () => {
    for (const [hp, kept] of [[3, true], [10, false]] as const) {
      const c2 = sheet();
      c2.effects.push(stored(ENDS_ON_TWO_HP, 'ward'));
      damage(c2, hp);
      expect(names(c2).includes('Test Two Hit Ward')).toBe(kept);
    }
    const c = sheet();
    c.effects.push(stored(ENDS_ON_SEVERE, 'glyph'));
    expect(endEffects(c, { event: 'damage.after', data: { damage: { amount: 0, severity: 0, markedHp: 0, type: 'physical', armorMarked: 0 } } }).ended).toEqual([]);
    expect(endEffects(c, { event: 'damage.after', data: { damage: { amount: 20, severity: 3, markedHp: 3, type: 'physical', armorMarked: 0 } } }).ended)
      .toEqual([{ id: 'glyph', key: 'Test Glyph', name: 'Test Glyph' }]);
  });

  it('runs the end conditions of a stance: Severe damage or marking the last HP drops the stance', () => {
    const stance = () => {
      const c = sheet();
      c.hp = { slots: 6, total: 12, on: 0 };
      const ends = [{ event: 'damage.after', when: { expr: 'event.damage.amount > 0 && event.damage.severity >= 3' } },
        { event: 'hp.marked', when: { expr: 'event.marked.damage && actor.tracks.hp.marked >= actor.tracks.hp.max' } }];
      c.effects.push({ id: 's', key: 'Test Stance', name: 'Test Stance', kind: 'buff', until: 'scene', stacking: 'replaceKey', ends } as unknown as ActiveEffect);
      return c;
    };
    for (const [amount, kept] of [[3, true], [30, false]] as const) {
      const c2 = stance();
      damage(c2, amount);
      expect(names(c2).includes('Test Stance')).toBe(kept);
    }
    // Marking the last HP ends it too.
    const c2 = stance();
    c2.hp.on = 5;
    damage(c2, 3);
    expect(names(c2)).toEqual([]);
  });

  it('keeps an effect whose condition cannot be evaluated and says so', () => {
    const c = sheet();
    c.effects.push({ id: 'x', key: 'Broken', name: 'Broken', kind: 'buff', until: 'manual', stacking: 'stack',
      ends: [{ event: 'hp.marked', when: { expr: 'event.marked.count >= 1' } }], params: {} } as unknown as ActiveEffect);
    const result = endEffects(c, { event: 'hp.marked', data: {} });
    expect(result.ended).toEqual([]);
    expect(result.problems[0]).toMatchObject({ source: 'effect:x', name: 'Broken' });
    expect(names(c)).toEqual(['Broken']);
  });

  it('counts events toward an end condition count and keeps the progress on the effect', () => {
    const c = sheet();
    c.effects.push({ id: 'x', key: 'Fading', name: 'Fading', kind: 'buff', until: 'manual', stacking: 'stack',
      ends: [{ event: 'attack.made', count: 2 }] } as unknown as ActiveEffect);
    const attack = { event: 'attack.made' as const, data: { roll: { kind: 'action', tags: ['action', 'attack'], total: 12, dice: [], faces: [] } } };
    expect(endEffects(c, attack).ended).toEqual([]);
    expect((c.effects[0] as unknown as { endProgress: unknown }).endProgress).toEqual({ 0: 1 });
    expect(endEffects(c, attack).ended.map(e => e.name)).toEqual(['Fading']);
  });
});

describe('state settling (token pools, required effects, resource while conditions)', () => {
  it('a token effect ends after its last token is spent', async () => {
    const card = entry('domain-cards', 'test-token-effect-card');
    const c2 = sheet();
    c2.traits.find(t => t.spellcast)!.mod = 1;
    c2.loadout = [{ name: card.name, domain: 'Midnight', level: 1, recall: 0, type: 'Spell', text: '', automation: card.automation } as never];
    syncResources(c2);
    expect(syncAutomationState(c2)).toBeUndefined();
    await run(c2, card.name, 'action-cast');
    expect(names(c2)).toEqual(['Test Token Effect']);
    syncEffectDependencies(c2);
    expect(names(c2)).toEqual(['Test Token Effect']);
    // Spend the tokens through the effect's option; the effect lasts until the last one.
    const tokens = c2.resources!['test-tokens'];
    expect(tokens).toBeGreaterThan(0);
    for (let i = 0; i < tokens; i++) {
      const event = sheetRollEvent(c2, { tags: ['action'] });
      await run(c2, 'Test Token Effect', 'option-act', { roll: event.roll });
      syncEffectDependencies(c2);
      expect([c2.resources!['test-tokens'], names(c2)]).toEqual([tokens - i - 1, i < tokens - 1 ? ['Test Token Effect'] : []]);
    }
  });

  it('ends an effect that requires another when that one ends, in turn', () => {
    // Aura requires Channel and Echo requires Aura: all three stay, then Aura and Echo end with Channel.
    const v2sheet = sheet();
    v2sheet.effects.push(stored(requiring('Channel'), 'a'), stored(requiring('Aura', 'Channel'), 'b'), stored(requiring('Echo', 'Aura'), 'c'));
    syncEffectDependencies(v2sheet);
    expect(names(v2sheet)).toEqual(['Channel', 'Aura', 'Echo']);
    v2sheet.effects = v2sheet.effects.filter(e => e.name !== 'Channel');
    const settled = settleEffects(v2sheet);
    expect(names(v2sheet)).toEqual([]);
    expect(settled).toMatchObject({ problems: [] });
  });

  it('a source\'s tokens read 0 while its effect is absent (resource while)', async () => {
    const card = entry('domain-cards', 'test-resource-while-card');
    const c2 = sheet();
    c2.loadout = [{ name: card.name, domain: 'Valor', level: 1, recall: 0, type: 'Spell', text: '', automation: card.automation } as never];
    c2.resources = { 'test-walk': 3 };
    expect(syncAutomationState(c2)).toBeUndefined();
    syncEffectDependencies(c2);
    expect(c2.resources!['test-walk']).toBe(0);
    // With the effect active and tokens on the card, it keeps them; spending the last token ends the effect.
    c2.resources!['test-walk'] = 1;
    c2.effects.push(stored({ key: 'Test Walk', name: 'Test Walk', kind: 'buff', duration: 'scene', stacking: 'replaceKey',
      while: { expr: 'resources["test-walk"] > 0' }, automation: { rules: [{ id: 'pool-bindings', trigger: { type: 'passive' },
        steps: [{ type: 'bindPool', id: 'test-walk', pool: 'test-walk', access: 'read' }] }] } }, 'w'));
    syncEffectDependencies(c2);
    expect([c2.resources!['test-walk'], names(c2)]).toEqual([1, ['Test Walk']]);
    c2.resources!['test-walk'] = 0;
    syncEffectDependencies(c2);
    expect(names(c2)).toEqual([]);
  });
});

/**
 * Mirrored by HostEffectLifecycleTest.resourceWhileSettlesOnlyActiveSharedPools: the same sheet settles the same pools in
 * the browser and on the host (active sources' declared shared pools only; a vault card is inactive).
 */
const RESOURCE_WHILE_CASE = {
  card: (name: string, pool: string, condition: string) => ({ name, domain: 'Sage', level: 1, recall: 0, type: 'Spell', text: '',
    instanceId: `card-${pool}`, automation: { rules: [{ id: 'pools', trigger: { type: 'passive' }, steps: [
      { type: 'resource', id: pool, label: 'Tokens', initial: 0, pool, while: { expr: condition } }] }] } }),
  resources: { walk: 2, kept: 3, vaulted: 4 },
  expected: { walk: 0, kept: 3, vaulted: 4 },
};

describe('resource while conditions (mirrored on the host)', () => {
  it('zeroes only the active sources\' shared pools whose while is false', () => {
    const c = sheet();
    c.loadout = [RESOURCE_WHILE_CASE.card('Walk', 'walk', 'hasEffect("Walk")'), RESOURCE_WHILE_CASE.card('Kept', 'kept', 'true')] as never;
    c.vault = [RESOURCE_WHILE_CASE.card('Vaulted', 'vaulted', 'false')] as never;
    c.resources = { ...RESOURCE_WHILE_CASE.resources };
    expect(syncAutomationState(c)).toBeUndefined();
    const result = settleEffects(c);
    expect(result).toMatchObject({ zeroed: ['walk'], problems: [] });
    expect(c.resources).toEqual(RESOURCE_WHILE_CASE.expected);
  });
});

describe('prepared modifiers', () => {
  it('a drunk potion is a ticked free "prepared" row that the roll uses up', async () => {
    const potion = entry('consumables', 'test-prepared-draught');
    const c2 = sheet();
    carry(c2, potion);
    await run(c2, potion.name, 'action-use');
    expect(names(c2)).toEqual(['Test Prepared Bonus']);
    const ctx = sheetContext(c2, { sources: sheetSources(c2).sources });
    const event = sheetRollEvent(c2, { tags: ['action', 'trait:Agility'] });
    const views = await rollOptionViews(ctx, sheetSources(c2).sources, event.roll, event.meta, () => ({ actor: c2.name }));
    const row = views.find(view => view.rule.id === 'prepared-0')!;
    expect([row.name, row.text, row.checked, row.costText]).toEqual(['Test Prepared Bonus', 'prepared', true, '']);
    expect(row.detail).toMatch(/^Ready - already used up/);
    expect(row.value).toBe(1);
    // Not offered on other rolls.
    const other = sheetRollEvent(c2, { tags: ['action', 'trait:Strength'] });
    expect((await rollOptionViews(ctx, sheetSources(c2).sources, other.roll, other.meta, () => ({ actor: c2.name })))
      .some(view => view.rule.id === 'prepared-0')).toBe(false);

    await run(c2, 'Test Prepared Bonus', 'prepared-0', { roll: event.roll });
    expect(names(c2)).toEqual([]);
  });
});
