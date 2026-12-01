import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it, vi } from 'vitest';
import { emptyCharacter } from '../daggerheart/data';
import {
  actionCost, availableRollOptions, configuredRollOption, rollOptionDice, rollOptionQuantityMax, runActionDetailed, withSelectedAmount,
  selectedRollBonus, type Automation as V1Automation, type RollBonus, type RollOption,
} from '../daggerheart/engine';
import { convertV1Catalog } from './convert-v1';
import { sheetContext } from './dispatch';
import { actionReport, ruleBlocker, runAndCommit } from './surfaces';
import { CANCELLED, runRule, type RuntimeSource } from './runtime';
import type { Category } from './schema';
import { requestedRollTrait } from '../daggerheart/v2-sheet';
import { rollEventContext } from './roll-event';

const catalogDirectory = fileURLToPath(new URL('../../../dmmap-daggerheart/', import.meta.url));

function record(value: unknown): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) throw new Error('Expected catalog object');
  return value as Record<string, unknown>;
}

function namedCatalogEntry(file: string, name: string): Record<string, unknown> {
  const catalog = record(JSON.parse(readFileSync(`${catalogDirectory}${file}`, 'utf8')));
  const visit = (value: unknown): Record<string, unknown> | undefined => {
    if (Array.isArray(value)) {
      for (const item of value) { const found = visit(item); if (found) return found; }
    } else if (typeof value === 'object' && value !== null) {
      const object = value as Record<string, unknown>;
      if (object.name === name && object.automation) return object;
      for (const child of Object.values(object)) { const found = visit(child); if (found) return found; }
    }
    return undefined;
  };
  const found = visit(catalog.entries);
  if (!found) throw new Error(`Missing ${name} in ${file}`);
  return found;
}

function automation(value: Record<string, unknown>): Record<string, unknown> {
  return record(value.automation);
}

function findObject(value: unknown, matches: (candidate: Record<string, unknown>) => boolean): Record<string, unknown> | undefined {
  if (Array.isArray(value)) {
    for (const item of value) { const found = findObject(item, matches); if (found) return found; }
  } else if (typeof value === 'object' && value !== null) {
    const candidate = value as Record<string, unknown>;
    if (matches(candidate)) return candidate;
    for (const child of Object.values(candidate)) { const found = findObject(child, matches); if (found) return found; }
  }
  return undefined;
}

function convertedSource(id: string, name: string, category: Category, auto: Record<string, unknown>,
  kind: RuntimeSource['kind'] = 'feature'): RuntimeSource {
  const converted = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, label: category,
    entries: [{ id, name, automation: auto }] }).entries[0].automation;
  if (!converted) throw new Error(`No converted automation for ${id}`);
  return { key: `d2:${id}`, kind, id, name, category, automation: converted, ...(kind === 'item' && { inventory: true }) };
}

function completed(result: Awaited<ReturnType<typeof runRule>>) {
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  return result;
}

function dualityRoll(total = 14) {
  return { kind: 'action', tags: ['trait:Instinct', 'attack', 'action'], weapon: false, magic: false,
    total, hasDuality: true, hope: 8, fear: 4, critical: false, outcome: 'hope', successKnown: true,
    success: true, difficulty: 12, dice: [{ face: 8, sides: 12, kept: true, source: 'Duality', pool: 'hope' }] };
}

describe('D2 conversion parity', () => {
  it('converts an action roll and preserves its trait, attack, reaction and difficulty request', async () => {
    const raw = { actions: [{ id: 'check', label: 'Check the ward', actionRoll: {
      trait: 'Instinct', attack: true, reaction: true, difficulty: 12,
    }, cost: { hope: 1 }, steps: [{ op: 'mark', resource: 'stress', amount: 1 }] }] };
    const source = convertedSource('requested-roll', 'Requested Roll', 'classes', raw);
    const c = emptyCharacter('Parity');
    c.hope.on = 2;
    const requests: unknown[] = [];
    const result = completed(await runRule({ ...sheetContext(c), interactions: {
      requestRoll: request => { requests.push(request); return dualityRoll(); },
    } }, source, 'action-check'));
    expect(requests).toEqual([{ trait: 'Instinct', attack: true, reaction: true, difficulty: 12 }]);
    expect(result.operations).toEqual(expect.arrayContaining([
      expect.objectContaining({ type: 'spend', resource: { resource: { actor: 'self', track: 'hope' } }, amount: 1 }),
      expect.objectContaining({ type: 'change', operation: 'mark', resource: { resource: { actor: 'self', track: 'stress' } }, amount: 1 }),
    ]));
    const cancelled = await runRule({ ...sheetContext(c), interactions: { requestRoll: () => CANCELLED } },
      source, 'action-check');
    expect(cancelled.status).toBe('cancelled');
  });

  it('resolves v1 requested-roll aliases and blocks missing Spellcast/Beastform traits', () => {
    const c = emptyCharacter('Parity');
    c.traits.find(trait => trait.name === 'Knowledge')!.mod = 3;
    c.traits.find(trait => trait.name === 'Instinct')!.spellcast = true;
    expect(requestedRollTrait(c, 'spellcast')).toBe('Instinct');
    expect(requestedRollTrait(c, 'highest')).toBe('Knowledge');
    c.activeWeapons.push({ name: 'Beast Claw', slot: 'Primary', damageType: 'phys', trait: 'Strength',
      range: 'Melee', damage: '1d8', hands: 1, tier: 1 });
    expect(requestedRollTrait(c, 'beastform')).toBe('Strength');
    c.traits.forEach(trait => { trait.spellcast = false; });
    expect(() => requestedRollTrait(c, 'spellcast')).toThrow('No Spellcast trait is available');
    c.activeWeapons = [];
    expect(() => requestedRollTrait(c, 'beastform')).toThrow('No Beastform weapon is available');
  });

  it('converts explicit and inferred Spellcast prose suppression', () => {
    for (const raw of [
      { hideSpellcast: true, actions: [{ id: 'hide', label: 'Hide', actionRoll: { trait: 'Instinct' } }] },
      { actions: [{ id: 'cast', label: 'Cast', actionRoll: { trait: 'spellcast' } }] },
    ]) {
      const source = convertedSource('hide-spellcast', 'Spell', 'domain-cards', raw, 'card');
      expect(source.automation.presentation).toEqual({ hideProseControls: true });
    }
    const ordinary = convertedSource('show-spellcast', 'Ordinary', 'domain-cards', {
      actions: [{ id: 'check', label: 'Check', actionRoll: { trait: 'Instinct' } }],
    }, 'card');
    expect(ordinary.automation.presentation).toBeUndefined();
  });

  it('preserves amount selection, cost substitution, resource changes, range blockers and cancellation', async () => {
    const entry = namedCatalogEntry('consumables.json', 'Armor Stitcher');
    const raw = automation(entry);
    const source = convertedSource('armor-stitcher', String(entry.name), 'consumables', { actions: raw.actions as unknown[] }, 'item');
    const c = emptyCharacter('Parity');
    c.hope.on = 3;
    c.armorTrack.slots = 3;
    c.armorTrack.on = 2;
    c.inventory.push({ instanceId: source.key, name: source.name, type: 'consumable', qty: 1 });
    const legacy = { actions: raw.actions } as unknown as V1Automation;
    const legacyAction = legacy.actions![0];
    expect(actionCost(c, withSelectedAmount(legacyAction, 2))).toEqual({ hope: '2' });
    const result = completed(await runRule({ ...sheetContext(c), interactions: {
      requestAmount: request => request.min === 1 && request.max === 3 ? 2 : CANCELLED,
    } }, source, 'action-use'));
    expect(result.operations).toEqual(expect.arrayContaining([
      expect.objectContaining({ type: 'spend', resource: { resource: { actor: 'self', track: 'hope' } }, amount: 2 }),
      expect.objectContaining({ type: 'change', operation: 'clear', resource: { resource: { actor: 'self', track: 'armor' } }, amount: 2 }),
    ]));

    const noHope = emptyCharacter('Parity');
    noHope.hope.on = 0;
    noHope.armorTrack.slots = 3;
    noHope.armorTrack.on = 2;
    noHope.inventory.push({ instanceId: source.key, name: source.name, type: 'consumable', qty: 1 });
    const noHopeContext = sheetContext(noHope);
    const rule = source.automation.rules.find(item => item.id === 'action-use')!;
    expect(await runRule(noHopeContext, source, 'action-use')).toMatchObject({ status: 'failed' });
    expect(await ruleBlocker(noHopeContext, source, rule)).toBe('Hope to spend: not enough available');
    expect((await runRule({ ...noHopeContext, interactions: { requestAmount: () => CANCELLED } },
      source, 'action-use')).status).toBe('failed');
    expect((await runRule({ ...sheetContext(c), interactions: { requestAmount: () => CANCELLED } },
      source, 'action-use')).status).toBe('cancelled');
    expect(() => convertedSource('unsupported-amount', 'Unsupported amount', 'items', { actions: [{
      id: 'use', label: 'Use', selectAmount: { resource: 'hope', label: 'Hope', store: true },
    }] })).toThrow(/store/);
  });

  it('confirms before amount prompts and applies nothing when confirmation is declined', async () => {
    const source = convertedSource('confirm', 'Confirm', 'items', { actions: [{
      id: 'use', label: 'Use', confirm: 'Spend now?', selectAmount: { resource: 'hope', label: 'Hope', min: 1 },
      cost: { hope: '@amount' },
    }] }, 'item');
    const rule = source.automation.rules.find(item => item.id === 'action-use')!;
    const c = emptyCharacter('Parity');
    c.hope.on = 2;
    const order: string[] = [];
    const commit = vi.fn(async () => true);
    const outcome = await runAndCommit({ ...sheetContext(c), interactions: {
      requestAmount: () => { order.push('amount'); return 1; },
    } }, [source], source, rule, { actor: c.name }, commit, {
      confirm: async () => { order.push('confirm'); return true; },
    });
    expect(order).toEqual(['confirm', 'amount']);
    expect(outcome.status).toBe('applied');
    expect(commit).toHaveBeenCalledOnce();

    order.length = 0;
    const declined = await runAndCommit({ ...sheetContext(c), interactions: {
      requestAmount: () => { order.push('amount'); return 1; },
    } }, [source], source, rule, { actor: c.name }, commit, {
      confirm: async () => { order.push('confirm'); return false; },
    });
    expect(declined.status).toBe('cancelled');
    expect(order).toEqual(['confirm']);
    expect(commit).toHaveBeenCalledOnce();
  });

  it('matches maintained table outcomes and reports the rolled pool before their effects', async () => {
    for (const [file, category, id, total] of [
      ['items.json', 'items', 'box-of-many-goods', 1],
      ['items.json', 'items', 'eclipse-coin', 1],
    ] as const) {
      const entry = namedCatalogEntry(file, id === 'box-of-many-goods' ? 'Box of Many Goods' : 'Eclipse Coin');
      const raw = automation(entry);
      const source = convertedSource(id, String(entry.name), category, { actions: raw.actions as unknown[] }, 'item');
      const legacy = { actions: raw.actions } as unknown as V1Automation;
      const legacyAction = legacy.actions![0];
      const c = emptyCharacter('Parity');
      const log = runActionDetailed(c, `item:${entry.name}`, legacy, legacyAction, String(entry.name), () => total);
      expect(log?.[0]).toContain(`rolled ${legacyAction.table!.dice} = ${total}:`);

      const result = completed(await runRule({ ...sheetContext(emptyCharacter('Parity')), rollDie: () => total },
        source, `action-${legacyAction.id}`));
      const report = actionReport(sheetContext(emptyCharacter('Parity')), source,
        source.automation.rules.find(rule => rule.id === `action-${legacyAction.id}`)!, result, { actor: 'Parity' });
      expect(report.lines[0]).toBe(log?.[0]);
      if (id === 'eclipse-coin')
        expect(result.operations).toContainEqual(expect.objectContaining({ type: 'applyEffect' }));
    }
  });

  it('rejects action tables that leave a possible total uncovered', () => {
    expect(() => convertedSource('bad-table', 'Bad table', 'items', { actions: [{
      id: 'roll', label: 'Roll', table: { dice: '1d4', outcomes: [
        { min: 1, max: 2, text: 'Low' }, { min: 4, text: 'High' },
      ] },
    }] }, 'item')).toThrow(/cover every possible total/);
  });

  it('matches quantity selection and scaled spending for the maintained Surrounded option', async () => {
    const entry = namedCatalogEntry('classes.json', 'Surrounded');
    const raw = automation(entry);
    const options = raw.rollOptions;
    if (!Array.isArray(options)) throw new Error('Surrounded has no roll option');
    const option = record(options[0]) as unknown as RollOption;
    const c = emptyCharacter('Parity');
    c.hope.on = 3;
    c.features.push({ source: 'Class feature', name: 'Surrounded', text: '',
      automation: { rollOptions: [option] } as V1Automation });
    const weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee',
      damage: '1d8', hands: 1, tier: 1 } as const;
    c.activeWeapons.push(weapon);
    const selected = availableRollOptions(c, ['attack'], c.activeWeapons[0]).find(item => item.option.id === option.id);
    if (!selected) throw new Error('Surrounded option is not available');
    expect(configuredRollOption(c, selected, 2).option.cost).toEqual({ hope: 2 });
    const source = convertedSource('surrounded', 'Surrounded', 'classes', { rollOptions: [option] });
    const event = { roll: rollEventContext({ kind: 'action', tags: ['attack'], weapon: {
      name: weapon.name, range: weapon.range, damageType: weapon.damageType, own: true,
    } }) };
    const result = completed(await runRule({ ...sheetContext(c), interactions: { requestAmount: () => 2 } },
      source, `option-${option.id}`, event));
    expect(result.operations).toContainEqual(expect.objectContaining({
      type: 'spend', resource: { resource: { actor: 'self', track: 'hope' } }, amount: 2,
    }));
    expect((await runRule({ ...sheetContext(c), interactions: { requestAmount: () => CANCELLED } },
      source, `option-${option.id}`, event)).status).toBe('cancelled');

    const empty = emptyCharacter('Parity');
    empty.hope.on = 0;
    empty.activeWeapons.push(weapon);
    empty.features.push({ source: 'Class feature', name: 'Surrounded', text: '',
      automation: { rollOptions: [option] } as V1Automation });
    const unavailable = availableRollOptions(empty, ['attack'], empty.activeWeapons[0])
      .find(item => item.option.id === option.id);
    expect(unavailable).toBeDefined();
    expect(rollOptionQuantityMax(empty, unavailable!.option)).toBe(0);
    expect(() => configuredRollOption(empty, unavailable!, 1)).toThrow();
    const emptyContext = sheetContext(empty);
    const rule = source.automation.rules.find(item => item.id === `option-${option.id}`)!;
    expect(await runRule({ ...emptyContext, interactions: { requestAmount: () => 1 } }, source, rule.id, event))
      .toMatchObject({ status: 'failed', diagnostics: [expect.objectContaining({ code: 'range' })] });
    expect(await ruleBlocker(emptyContext, source, rule, event)).toBe(`${option.quantity!.label}: not enough available`);
  });

  it('matches resource-multiplier roll bonuses and excludes empty pools', async () => {
    const raw = { resources: [{ id: 'tide', label: 'Tide', initial: 3 }],
      rollOptions: [{ id: 'tide-bonus', label: 'Spend Tide', roll: 'action',
        resourceMultiplier: { resource: 'tide', value: 2 } }] };
    const source = convertedSource('resource-multiplier', 'Resource multiplier', 'classes', raw);
    const c = emptyCharacter('Parity');
    c.resources = { tide: 3 };
    c.features.push({ source: 'Class feature', name: 'Resource multiplier', text: '',
      automation: raw as unknown as V1Automation });
    const selection = availableRollOptions(c, ['action'])[0];
    const base: RollBonus = { value: 0, dice: [], applied: [], names: [], contributions: [] };
    expect(selectedRollBonus(c, base, [selection]).value).toBe(6);
    const event = { roll: rollEventContext({ kind: 'action', tags: ['action'] }) };
    const result = completed(await runRule(sheetContext(c), source, 'option-tide-bonus', event));
    expect(result.operations).toContainEqual(expect.objectContaining({ type: 'rollModifier', value: 6 }));

    c.resources.tide = 0;
    expect(availableRollOptions(c, ['action'])).toEqual([]);
    const emptyPool = sheetContext(c);
    emptyPool.state.sources[source.key] = { source: { kind: source.kind, name: source.name }, resources: { tide: 0 } };
    expect((await runRule(emptyPool, source, 'option-tide-bonus', event)).status).toBe('skipped');
  });

  it('matches feature- and sheet-condition dice variants in both positive and negative cases', async () => {
    const fearEntry = namedCatalogEntry('classes.json', 'Face Your Fear');
    const fearAuto = automation(fearEntry);
    const fearOption = record((fearAuto.rollOptions as unknown[])[0]) as unknown as RollOption;
    const fearSource = convertedSource('face-your-fear', 'Face Your Fear', 'classes', { rollOptions: [fearOption] });
    const fearSheet = emptyCharacter('Parity');
    fearSheet.features.push({ source: 'Class feature', name: 'Face Your Fear', text: '',
      automation: fearAuto as V1Automation });
    fearSheet.features.push({ source: 'Class feature', name: 'Fueled by Fear', text: '' });
    expect(rollOptionDice(fearSheet, availableRollOptions(fearSheet, ['damage'])[0].option)).toBe('2d10');
    const fearResult = completed(await runRule(sheetContext(fearSheet), fearSource, `option-${fearOption.id}`,
      { roll: rollEventContext({ kind: 'damage', tags: ['damage'] }) }));
    expect(fearResult.operations).toContainEqual(expect.objectContaining({
      type: 'rollModifier', dice: { count: 2, sides: 10 },
    }));
    const noFeature = emptyCharacter('Parity');
    noFeature.features.push({ source: 'Class feature', name: 'Face Your Fear', text: '',
      automation: fearAuto as V1Automation });
    expect(rollOptionDice(noFeature, availableRollOptions(noFeature, ['damage'])[0].option)).toBe('1d10');
    const noFeatureResult = completed(await runRule(sheetContext(noFeature), fearSource, `option-${fearOption.id}`,
      { roll: rollEventContext({ kind: 'damage', tags: ['damage'] }) }));
    expect(noFeatureResult.operations).toContainEqual(expect.objectContaining({
      type: 'rollModifier', dice: { count: 1, sides: 10 },
    }));

    const crimson = namedCatalogEntry('classes.json', 'Crimson Rite');
    const crimsonAuto = automation(crimson);
    const conditionalOption = findObject(crimsonAuto, candidate => candidate.id === 'damage' && 'diceConditions' in candidate);
    if (!conditionalOption) throw new Error('Crimson Rite has no conditional-dice option');
    const condition = conditionalOption as unknown as RollOption;
    const conditionSource = convertedSource('crimson-dice', 'Crimson Rite', 'classes', { rollOptions: [condition] });
    const marked = emptyCharacter('Parity');
    marked.hp.slots = 6;
    marked.hp.on = 5;
    marked.features.push({ source: 'Class feature', name: 'Crimson Rite', text: '',
      automation: { rollOptions: [condition] } as V1Automation });
    marked.features.push({ source: 'Class feature', name: 'Chasing Death', text: '' });
    expect(rollOptionDice(marked, availableRollOptions(marked, ['damage'])[0].option)).toBe('1d8');
    const markedResult = completed(await runRule(sheetContext(marked), conditionSource, `option-${condition.id}`,
      { roll: rollEventContext({ kind: 'damage', tags: ['damage'] }) }));
    expect(markedResult.operations).toContainEqual(expect.objectContaining({
      type: 'rollModifier', dice: { count: 1, sides: 8 },
    }));
    marked.hp.on = 4;
    marked.features = marked.features.filter(feature => feature.name !== 'Chasing Death');
    expect(rollOptionDice(marked, availableRollOptions(marked, ['damage'])[0].option)).toBe('1d6');
    const unmarkedResult = completed(await runRule(sheetContext(marked), conditionSource, `option-${condition.id}`,
      { roll: rollEventContext({ kind: 'damage', tags: ['damage'] }) }));
    expect(unmarkedResult.operations).toContainEqual(expect.objectContaining({
      type: 'rollModifier', dice: { count: 1, sides: 6 },
    }));
  });
});
