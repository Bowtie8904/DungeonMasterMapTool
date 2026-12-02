// Task G3a: the effect lifecycle. Field-level conversion fixtures for the v1 effect end and lifetime fields, prepared
// modifiers, effect resources and token conditions, and v1/v2 parity of the converted catalog entries run through the
// browser lifecycle (damage application, state settling) and the roll dialog.
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { applyDamage, availableMitigations, computeDamage } from '../daggerheart/damage';
import { mockCharacter, type CharacterSheet, type InventoryItem } from '../daggerheart/data';
import {
  availableRollOptions, commitRollOptions, runActionDetailed, syncEffectDependencies, syncResources,
  type ActionDef, type ActiveEffect, type Automation as V1Automation,
} from '../daggerheart/engine';
import { sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { convertV1Automation, convertV1Effect } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { endEffects, settleEffects } from './lifecycle';
import { runRule, type Operation, type RuntimeSource } from './runtime';
import type { Effect } from './schema';
import { rollOptionViews } from './surfaces';

type Entry = { id: string; name: string; automation?: V1Automation; features?: Array<{ name: string; automation: V1Automation }> };
const catalog = (file: string): Entry[] =>
  JSON.parse(readFileSync(new URL(`../../../dmmap-daggerheart/${file}.json`, import.meta.url), 'utf8')).entries;
const entry = (file: string, id: string): Entry => structuredClone(catalog(file).find(item => item.id === id)!);

function sheet(): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.hp.on = 0; c.stress.on = 0; c.hope.on = 4; c.armorTrack.on = 0; c.scars = 0; c.permanentHp = 0;
  return c;
}

const v2 = (automation: V1Automation, category: Parameters<typeof convertV1Automation>[1] = 'consumables') =>
  convertV1Automation(structuredClone(automation), category, '/automation') as unknown as V1Automation;

function carry(c: CharacterSheet, item: Entry, version: 1 | 2): InventoryItem {
  const row: InventoryItem = { name: item.name, type: 'consumable', qty: 2, automation: version === 1 ? item.automation! : v2(item.automation!) };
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

function useV1(c: CharacterSheet, item: InventoryItem, id = 'use'): void {
  const action = item.automation!.actions!.find((a: ActionDef) => a.id === id)!;
  runActionDetailed(c, `item:${item.name}`, item.automation!, action, item.name);
}

function damage(c: CharacterSheet, amount: number, type: 'physical' | 'magic' = 'physical'): void {
  const result = computeDamage(c, availableMitigations(c), { damage: amount, type, armor: false, selected: new Set() });
  expect(applyDamage(c, result, type)).not.toBeNull();
}

const names = (c: CharacterSheet) => c.effects.map(effect => effect.name);

describe('G3a conversion of v1 effect lifecycle fields', () => {
  const convert = (effect: Record<string, unknown>) => convertV1Effect({ name: 'Ward', kind: 'buff', ...effect }, false);

  it('maps the damage, HP, roll and action end fields to end conditions', () => {
    expect(convert({ endOnDamage: 2 }).ends).toEqual([{ event: 'damage.after', when: { expr: 'event.damage.amount > 0 && event.damage.severity >= 2' } }]);
    expect(convert({ endAfterIncomingDamage: true }).ends).toEqual([{ event: 'damage.after', when: { expr: 'event.damage.amount > 0' } }]);
    expect(convert({ endOnMarkedHp: true }).ends).toEqual([{ event: 'hp.marked', when: { expr: 'event.marked.damage || event.marked.stress == 0' } }]);
    expect(convert({ endOnMarkedHpCount: 2 }).ends).toEqual([{ event: 'hp.marked', when: { expr: 'event.marked.damage && event.marked.count >= 2' } }]);
    expect(convert({ endOnDealtDamage: true }).ends).toEqual([{ event: 'damage.dealt' }]);
    expect(convert({ endOnAttack: true }).ends).toEqual([{ event: 'attack.made' }]);
    expect(convert({ endOnAction: true }).ends).toEqual([{ event: 'action.used' }]);
    // false flags are inert
    expect(convert({ endOnAttack: false, endOnMarkedHp: false }).ends).toBeUndefined();
  });

  it('keeps an effect by its own option: maintainOnAction and a preserving damage option become unlessOption', () => {
    const maintain = convert({ maintainOnAction: 'keep', rollOptions: [{ id: 'keep', label: 'Keep', roll: 'action', cost: { hope: 1 } }] });
    expect(maintain.ends).toEqual([{ event: 'action.used', unlessOption: 'keep' }]);
    expect(maintain.automation!.rules.find(rule => rule.id === 'option-keep')!.presentation!.optionId).toBe('keep');
    const glamour = convert({ name: 'Glamour', endOnDealtDamage: true,
      rollOptions: [{ id: 'maintain', label: 'Maintain', roll: 'damage', cost: { stress: 1 }, preserveEffect: 'Glamour' }] });
    expect(glamour.ends).toEqual([{ event: 'damage.dealt', unlessOption: 'maintain' }]);
    expect(glamour.automation!.rules[0].steps).toContainEqual({ type: 'spend', resource: { track: 'stress' }, amount: 1 });
  });

  it('rejects preservation it cannot reproduce', () => {
    const fails = (effect: Record<string, unknown>, path: string) => {
      try { convert(effect); } catch (error) {
        expect(error).toBeInstanceOf(CatalogValidationError);
        expect((error as CatalogValidationError).diagnostics[0].path).toBe(path);
        return;
      }
      throw new Error('converted');
    };
    fails({ endOnDealtDamage: true, rollOptions: [{ id: 'm', label: 'M', roll: 'damage', preserveEffect: 'Other' }] }, '/effect/rollOptions/0/preserveEffect');
    fails({ rollOptions: [{ id: 'm', label: 'M', roll: 'damage', preserveEffect: 'Ward' }] }, '/effect/rollOptions/0/preserveEffect');
    fails({ endOnDealtDamage: true, rollOptions: [{ id: 'a', label: 'A', roll: 'damage', preserveEffect: 'Ward' },
      { id: 'b', label: 'B', roll: 'damage', preserveEffect: 'Ward' }] }, '/effect/rollOptions/1/preserveEffect');
    fails({ maintainOnAction: 'missing' }, '/effect/maintainOnAction');
    fails({ modifiers: [{ roll: 'attack', value: 1, consume: true }, { roll: 'damage', value: 1, consume: true }] }, '/effect/modifiers/0/consume');
    fails({ modifiers: [{ roll: 'attack', value: 1, consume: true, requiresEffect: 'X' }] }, '/effect/modifiers/0/requiresEffect');
    // Task G3h converts surgeResource (g3h-extensions.test.ts); a core track is still rejected.
    fails({ surgeResource: 'stress' }, '/effect/surgeResource');
  });

  it('maps token pools, required effects and resource bindings to while conditions', () => {
    expect(convert({ requiresEffect: 'Channel' }).while).toEqual({ expr: 'hasEffect("Channel")' });
    const tokens = convert({ tokenResource: 'tokens' });
    expect(tokens.while).toEqual({ expr: 'resources["tokens"] > 0' });
    // A pool the effect does not declare is read through a binding of its own scope.
    expect(tokens.automation!.rules).toEqual([{ id: 'pool-bindings', trigger: { type: 'passive' },
      steps: [{ type: 'bindPool', id: 'tokens', pool: 'tokens', access: 'read' }] }]);
    const owned = convert({ tokenResource: 'tokens', requiresEffect: 'Channel', resources: [{ id: 'tokens', label: 'Tokens', initial: 0 }] });
    expect(owned.while).toEqual({ expr: '(resources["tokens"] > 0) && (hasEffect("Channel"))' });
    expect(owned.automation!.rules).toEqual([{ id: 'resources', trigger: { type: 'passive' },
      steps: [{ type: 'resource', id: 'tokens', label: 'Tokens', initial: 0, pool: 'tokens' }] }]);
    const circle = convertV1Automation({ resources: [{ id: 'circle', label: 'Tokens', initial: 0, whileEffect: 'Circle' }] }, 'classes', '/a');
    expect(circle.rules[0].steps[0]).toEqual({ type: 'resource', id: 'circle', label: 'Tokens', initial: 0, pool: 'circle',
      while: { expr: 'hasEffect("Circle")' } });
  });

  it('maps a token condition and a prepared roll modifier', () => {
    expect(convert({ name: 'Hidden', onlineCondition: { id: 'hidden', iconId: 'cond_invisible' } }).onlineCondition)
      .toEqual({ id: 'hidden', iconId: 'cond_invisible' });
    const prepared = convert({ modifiers: [{ roll: 'trait:Agility', value: 1, consume: true }] });
    expect(prepared.automation!.rules).toEqual([{ id: 'prepared-0', label: 'prepared',
      trigger: { type: 'roll', phase: 'before', on: 'trait:Agility', activation: 'optional', defaultOn: true },
      texts: { optionNote: 'ready - already used up' }, presentation: { mergeRollModifier: true, optionId: 'prepared-0' },
      steps: [{ type: 'rollModifier', value: 1 }, { type: 'removeEffect', key: 'Ward' }] }]);
    expect(convert({ modifiers: [{ roll: 'action', dice: '1d8', consume: true }] }).automation!.rules[0].steps[0])
      .toEqual({ type: 'rollModifier', value: 0, dice: { count: 1, sides: 8 } });
  });
});

describe('G3a damage.after and hp.marked parity (browser damage application)', () => {
  async function both(file: string, id: string, rule: string, hit: (c: CharacterSheet) => void, effect: string) {
    const item = entry(file, id);
    const c1 = sheet();
    useV1(c1, carry(c1, item, 1));
    const c2 = sheet();
    carry(c2, item, 2);
    await run(c2, item.name, rule);
    expect(names(c1)).toContain(effect);
    expect(names(c2)).toContain(effect);
    hit(c1);
    hit(c2);
    return [names(c1).includes(effect), names(c2).includes(effect)];
  }

  it.each([
    ['marking HP ends it', 3, false],
    ['no damage keeps it', 0, true],
  ])('Potion of Vigilance (endOnMarkedHp): %s', async (_name, amount, kept) => {
    expect(await both('consumables', 'potion-of-vigilance', 'action-use', c => { if (amount) damage(c, amount); }, 'Potion of Vigilance'))
      .toEqual([kept, kept]);
  });

  it.each([
    ['Minor damage keeps it', 1, true],
    ['Severe damage ends it', 30, false],
  ])('Winter Wolf Cloak (endAfterIncomingDamage) and Glyph (endOnDamage 3): %s', async (_name, amount, keptGlyph) => {
    // The cloak ends on any damage taken; the glyph only on Severe damage.
    expect(await both('items', 'winter-wolf-cloak', 'action-use', c => damage(c, amount), 'Winter Wolf Cloak')).toEqual([false, false]);
    const glyph = entry('domain-cards', 'glyph-of-hemorrhaging');
    const c1 = sheet();
    c1.loadout = [{ name: glyph.name, domain: 'Blood', level: 1, recall: 0, type: 'Spell', text: '', automation: glyph.automation } as never];
    const c2 = sheet();
    c2.loadout = [{ name: glyph.name, domain: 'Blood', level: 1, recall: 0, type: 'Spell', text: '', automation: v2(glyph.automation!, 'domain-cards') } as never];
    expect(syncAutomationState(c2)).toBeUndefined();
    const definition = glyph.automation!.conditionalRollTriggers!.find(t => t.id === 'cast')!.steps![0].effect!;
    c1.effects.push({ ...structuredClone(definition), id: 'glyph' } as ActiveEffect);
    const converted = convertV1Effect(definition, false);
    const { duration, ...stored } = converted;
    c2.effects.push({ ...stored, id: 'glyph', until: duration, source: glyph.name } as unknown as ActiveEffect);
    damage(c1, amount);
    damage(c2, amount);
    expect([names(c1).includes('Glyph of Hemorrhaging'), names(c2).includes('Glyph of Hemorrhaging')]).toEqual([keptGlyph, keptGlyph]);
  });

  it('counts the HP of one hit for endOnMarkedHpCount and reports a negated hit as no damage', () => {
    const effect = { name: 'Vital Ward', kind: 'buff', until: 'manual', endOnMarkedHpCount: 2 } as const;
    for (const [hp, kept] of [[3, true], [10, false]] as const) {
      const c1 = sheet();
      c1.effects.push({ ...effect, id: 'ward' } as ActiveEffect);
      const c2 = sheet();
      const { duration, ...stored } = convertV1Effect(effect, false);
      c2.effects.push({ ...stored, id: 'ward', until: duration } as unknown as ActiveEffect);
      damage(c1, hp);
      damage(c2, hp);
      expect([names(c1).includes('Vital Ward'), names(c2).includes('Vital Ward')]).toEqual([kept, kept]);
    }
    const c = sheet();
    const { duration, ...stored } = convertV1Effect({ name: 'Glyph', kind: 'buff', endOnDamage: 3 }, false);
    c.effects.push({ ...stored, id: 'glyph', until: duration } as unknown as ActiveEffect);
    expect(endEffects(c, { event: 'damage.after', data: { damage: { amount: 0, severity: 0, markedHp: 0, type: 'physical' } } }).ended).toEqual([]);
    expect(endEffects(c, { event: 'damage.after', data: { damage: { amount: 20, severity: 3, markedHp: 3, type: 'physical' } } }).ended)
      .toEqual([{ id: 'glyph', key: 'Glyph', name: 'Glyph' }]);
  });

  it('runs the converted Brawler stance end conditions (F2) like v1\'s stance drop rule', () => {
    const stance = (version: 1 | 2) => {
      const c = sheet();
      c.hp = { slots: 6, total: 12, on: 0 };
      const ends = [{ event: 'damage.after', when: { expr: 'event.damage.amount > 0 && event.damage.severity >= 3' } },
        { event: 'hp.marked', when: { expr: 'event.marked.damage && actor.tracks.hp.marked >= actor.tracks.hp.max' } }];
      c.effects.push((version === 1 ? { id: 's', name: 'Reliable', kind: 'buff', until: 'scene', stance: true }
        : { id: 's', key: 'Reliable', name: 'Reliable', kind: 'buff', until: 'scene', stacking: 'replaceKey', ends }) as unknown as ActiveEffect);
      return c;
    };
    for (const [amount, kept] of [[3, true], [30, false]] as const) {
      const c1 = stance(1);
      const c2 = stance(2);
      damage(c1, amount);
      damage(c2, amount);
      expect([names(c1).includes('Reliable'), names(c2).includes('Reliable')]).toEqual([kept, kept]);
    }
    // Marking the last HP ends it too.
    const c1 = stance(1);
    c1.hp.on = 5;
    const c2 = stance(2);
    c2.hp.on = 5;
    damage(c1, 3);
    damage(c2, 3);
    expect([names(c1), names(c2)]).toEqual([[], []]);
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

describe('G3a state settling parity (tokenResource, requiresEffect, whileEffect)', () => {
  it('Uncanny Disguise ends after its last token is spent, as v1', async () => {
    const card = entry('domain-cards', 'uncanny-disguise');
    const setup = (version: 1 | 2) => {
      const c = sheet();
      c.traits.find(t => t.spellcast)!.mod = 1;
      c.loadout = [{ name: card.name, domain: 'Midnight', level: 1, recall: 0, type: 'Spell', text: '',
        automation: version === 1 ? card.automation : v2(card.automation!, 'domain-cards') } as never];
      syncResources(c);
      expect(syncAutomationState(c)).toBeUndefined();
      return c;
    };
    const c1 = setup(1);
    runActionDetailed(c1, `card:${card.name}`, card.automation!, card.automation!.actions![0], card.name);
    const c2 = setup(2);
    await run(c2, card.name, 'action-cast');
    expect(c1.resources!.disguise).toBe(c2.resources!.disguise);
    expect(names(c2)).toEqual(['Uncanny Disguise']);
    syncEffectDependencies(c2);
    expect(names(c2)).toEqual(['Uncanny Disguise']);
    // Spend the tokens: v1 through its option, v2 through the effect's converted option.
    const tokens = c1.resources!.disguise;
    for (let i = 0; i < tokens; i++) {
      commitRollOptions(c1, availableRollOptions(c1, ['action']).filter(option => option.option.id === 'act'), false, ['action']);
      const event = sheetRollEvent(c2, { tags: ['action'] });
      await run(c2, 'Uncanny Disguise', 'option-act', { roll: event.roll });
      syncEffectDependencies(c2);
      expect([c1.resources!.disguise, names(c1)]).toEqual([c2.resources!.disguise, names(c2)]);
    }
    expect(names(c2)).toEqual([]);
  });

  it('ends an effect that requires another when that one ends, in turn', () => {
    const v1 = sheet();
    v1.effects.push({ id: 'a', name: 'Channel', kind: 'buff' }, { id: 'b', name: 'Aura', kind: 'buff', requiresEffect: 'Channel' },
      { id: 'c', name: 'Echo', kind: 'buff', requiresEffect: 'Aura' } as ActiveEffect);
    const v2sheet = sheet();
    for (const [id, effect] of [['a', { name: 'Channel', kind: 'buff' }], ['b', { name: 'Aura', kind: 'buff', requiresEffect: 'Channel' }],
      ['c', { name: 'Echo', kind: 'buff', requiresEffect: 'Aura' }]] as const) {
      const { duration, ...stored } = convertV1Effect(effect, false);
      v2sheet.effects.push({ ...stored, id, until: duration } as unknown as ActiveEffect);
    }
    syncEffectDependencies(v1);
    syncEffectDependencies(v2sheet);
    expect(names(v2sheet)).toEqual(names(v1));
    v1.effects = v1.effects.filter(e => e.name !== 'Channel');
    v2sheet.effects = v2sheet.effects.filter(e => e.name !== 'Channel');
    syncEffectDependencies(v1);
    const settled = settleEffects(v2sheet);
    expect(names(v2sheet)).toEqual(names(v1));
    expect(names(v2sheet)).toEqual([]);
    expect(settled).toMatchObject({ problems: [] });
  });

  it('Walk Between Worlds tokens read 0 while its effect is absent, as v1 (whileEffect)', async () => {
    const hedge = entry('classes', 'witch-hedge-specialization');
    const setup = (version: 1 | 2) => {
      const c = sheet();
      c.features = hedge.features!.map(feature => ({ source: 'Subclass', name: feature.name, text: '',
        automation: version === 1 ? feature.automation : v2(feature.automation, 'classes') }));
      c.resources = { 'walk-between-worlds': 3 };
      expect(syncAutomationState(c)).toBeUndefined();
      return c;
    };
    const c1 = setup(1);
    const c2 = setup(2);
    syncResources(c1);
    syncEffectDependencies(c2);
    expect([c1.resources!['walk-between-worlds'], c2.resources!['walk-between-worlds']]).toEqual([0, 0]);
    // With the effect active and tokens on the card, both keep them; spending the last token ends the effect.
    for (const c of [c1, c2]) {
      c.resources!['walk-between-worlds'] = 1;
      c.effects.push((c === c1 ? { id: 'w', name: 'Walk Between Worlds', kind: 'buff', until: 'scene', tokenResource: 'walk-between-worlds' }
        : (() => { const { duration, ...stored } = convertV1Effect({ name: 'Walk Between Worlds', kind: 'buff', until: 'scene', tokenResource: 'walk-between-worlds' }, false);
          return { ...stored, id: 'w', until: duration }; })()) as unknown as ActiveEffect);
    }
    syncResources(c1);
    syncEffectDependencies(c2);
    expect([c1.resources!['walk-between-worlds'], c2.resources!['walk-between-worlds'], names(c1), names(c2)])
      .toEqual([1, 1, ['Walk Between Worlds'], ['Walk Between Worlds']]);
    c1.resources!['walk-between-worlds'] = 0;
    c2.resources!['walk-between-worlds'] = 0;
    syncEffectDependencies(c1);
    syncEffectDependencies(c2);
    expect([names(c1), names(c2)]).toEqual([[], []]);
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

describe('G3a resource while conditions (mirrored on the host)', () => {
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

describe('G3a prepared modifiers (Modifier.consume)', () => {
  it('Stride Potion: the drunk potion is a ticked free "prepared" row that the roll uses up, as v1', async () => {
    const potion = entry('consumables', 'stride-potion');
    const c1 = sheet();
    const item1 = carry(c1, potion, 1);
    useV1(c1, item1);
    const prepared = availableRollOptions(c1, ['action', 'trait:Agility']).filter(option => option.prepared);
    expect(prepared.map(option => [option.source, option.option.label, option.active])).toEqual([['Next Agility Roll +1', 'prepared', true]]);

    const c2 = sheet();
    carry(c2, potion, 2);
    await run(c2, potion.name, 'action-use');
    expect(names(c2)).toEqual(['Next Agility Roll +1']);
    const ctx = sheetContext(c2, { sources: sheetSources(c2).sources });
    const event = sheetRollEvent(c2, { tags: ['action', 'trait:Agility'] });
    const views = await rollOptionViews(ctx, sheetSources(c2).sources, event.roll, event.meta, () => ({ actor: c2.name }));
    const row = views.find(view => view.rule.id === 'prepared-0')!;
    expect([row.name, row.text, row.checked, row.costText]).toEqual(['Next Agility Roll +1', 'prepared', true, '']);
    expect(row.detail).toMatch(/^Ready - already used up/);
    expect(row.value).toBe(1);
    // Not offered on other rolls.
    const other = sheetRollEvent(c2, { tags: ['action', 'trait:Strength'] });
    expect((await rollOptionViews(ctx, sheetSources(c2).sources, other.roll, other.meta, () => ({ actor: c2.name })))
      .some(view => view.rule.id === 'prepared-0')).toBe(false);

    commitRollOptions(c1, prepared, false, ['action', 'trait:Agility']);
    await run(c2, 'Next Agility Roll +1', 'prepared-0', { roll: event.roll });
    expect([names(c1), names(c2)]).toEqual([[], []]);
  });
});
