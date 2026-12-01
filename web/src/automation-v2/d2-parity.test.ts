import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it, vi } from 'vitest';
import { emptyCharacter } from '../daggerheart/data';
import {
  actionBlocker, actionCost, addEffect, availableRollOptions, commitRollOptions, configuredRollOption, selectionBlocker, effectCounterMax, effectCounterText, experienceModifier, experienceRefundResult, experienceResource,
  rollOptionDice, rollOptionQuantityMax, runActionDetailed, withSelectedAmount,
  selectedRollBonus, type Automation as V1Automation, type RollBonus, type RollOption,
} from '../daggerheart/engine';
import { convertV1Catalog, convertV1Effect, withOptionTables } from './convert-v1';
import { validateCatalog } from './validate';
import { CatalogValidationError } from './diagnostics';
import { sheetContext } from './dispatch';
import { actionReport, costText, ruleBlocker, ruleCost, runAndCommit, sourceView } from './surfaces';
import { sourceRow } from './widgets';
import { CANCELLED, collectPassive, runRule, type RuntimeSource } from './runtime';
import type { Category } from './schema';
import { requestedRollTrait } from '../daggerheart/v2-sheet';
import { rollEventContext } from './roll-event';
import { installFakeDom } from './test-dom';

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
  it.each([
    ['Cruel Precision', automation(namedCatalogEntry('domain-cards.json', 'Cruel Precision')), 'traitChoices'],
    ['Versatile Fighter', automation(namedCatalogEntry('domain-cards.json', 'Versatile Fighter')), 'chooseTrait'],
    ['Another Trait Choice', { rollOptions: [{ id: 'choice', label: 'Choice', roll: 'damage',
      traitChoices: ['Strength', 'Presence'] }] }, 'traitChoices'],
    ['Another Weapon Trait', { rollOptions: [{ id: 'choice', label: 'Choice', roll: 'attack', chooseTrait: true }] }, 'chooseTrait'],
  ])('rejects %s at the trait field until v2 passive traits reach the sheet', (name, raw, field) => {
    try {
      convertedSource('trait-choice', name, 'domain-cards', raw);
      throw new Error('Expected trait selection to be rejected');
    } catch (error) {
      expect(error).toBeInstanceOf(CatalogValidationError);
      expect((error as CatalogValidationError).diagnostics).toContainEqual(expect.objectContaining({
        path: `/entries/0/automation/rollOptions/0/${field}`,
        code: 'v1-unsupported', message: expect.stringMatching(/passive trait modifiers.*sheet totals/),
      }));
    }
  });

  it.each([
    ['dieSizes', { dieSizes: [6, 8] }],
    ['input', { input: { label: 'Amount', min: 0, max: 5, default: 1 } }],
    ['experience', { experience: { resource: 'stress', multiplier: 2 } }],
  ])('rejects %s alongside passive stat modifiers at the original option path', (field, selection) => {
    for (const modifierField of ['modifiers', 'conditionalModifiers']) {
      const auto = { [modifierField]: [{ stat: 'trait.Agility', value: 4 }],
        rollOptions: [{ id: 'alternative', label: 'Alternative', roll: 'action', ...selection }] };
      try {
        convertedSource('passive-option', 'Another Passive Option', 'classes', auto);
        throw new Error('Expected the composed option to be rejected');
      } catch (error) {
        expect(error).toBeInstanceOf(CatalogValidationError);
        expect((error as CatalogValidationError).diagnostics).toContainEqual(expect.objectContaining({
          path: `/entries/0/automation/rollOptions/0/${field}`, code: 'v1-unsupported',
          message: expect.stringMatching(/passive stat modifiers.*sheet totals/),
        }));
      }
    }
  });

  it('rejects an Experience refund alongside passive stat modifiers at its original path', () => {
    const auto = { modifiers: [{ stat: 'trait.Agility', value: 4 }], experienceRefund: { dice: '1d6', min: 5 } };
    try {
      convertedSource('passive-refund', 'Another Passive Refund', 'classes', auto);
      throw new Error('Expected the composed refund to be rejected');
    } catch (error) {
      expect(error).toBeInstanceOf(CatalogValidationError);
      expect((error as CatalogValidationError).diagnostics).toContainEqual(expect.objectContaining({
        path: '/entries/0/automation/experienceRefund', code: 'v1-unsupported',
        message: expect.stringMatching(/passive stat modifiers.*sheet totals/),
      }));
    }
  });

  it.each([
    ['Adept', automation(namedCatalogEntry('classes.json', 'Adept'))],
    ['Another Specialist', { rollOptions: [{ id: 'alternative', label: 'Alternative', roll: 'duality',
      experience: { resource: 'stress', multiplier: 3 } }] }],
  ])('preserves Experience replacement as a generic before-roll operation: %s', async (name, raw) => {
    const source = convertedSource('specialist', name, 'classes', raw);
    const c = emptyCharacter('Parity');
    const event = { roll: rollEventContext({ kind: 'action', tags: ['action'] }) };
    const rule = source.automation.rules.find(rule => rule.trigger.type === 'roll')!;
    const result = completed(await runRule(sheetContext(c), source, rule.id, event));
    const operation = result.operations.find(item => item.type === 'experienceCost')!;
    const legacy = (raw as unknown as V1Automation).rollOptions![0].experience!;
    expect(operation).toMatchObject({ type: 'experienceCost', source: source.key, ...legacy });
    expect(experienceResource([], [legacy])).toBe('stress');
    expect(experienceModifier(2, [], [legacy])).toBe(2 * legacy.multiplier);
  });

  it.each([
    ['Honed Expertise', automation(namedCatalogEntry('classes.json', 'Honed Expertise'))],
    ['Another Refund', { experienceRefund: { dice: '2d4', min: 6 } }],
  ])('preserves a reusable Experience refund without rolling it passively: %s', async (name, raw) => {
    const source = convertedSource('refund', name, 'classes', raw);
    const c = emptyCharacter('Parity');
    const roll = vi.fn(() => 6);
    const passive = await collectPassive({ ...sheetContext(c), rollDie: roll }, [source]);
    expect(passive.diagnostics).toEqual([]);
    const legacy = (raw as unknown as V1Automation).experienceRefund!;
    expect(passive.operations).toContainEqual(expect.objectContaining({
      type: 'experienceRefund', source: source.key, diceText: legacy.dice, min: legacy.min,
    }));
    expect(roll).not.toHaveBeenCalled();
    expect(experienceRefundResult(name, legacy, [], () => legacy.min).refunded).toBe(true);
    expect(experienceRefundResult(name, legacy, [], () => legacy.min - 1).refunded).toBe(false);
  });

  it('matches reusable inline die choice, input and quantity precedence through the runtime', async () => {
    const option: RollOption = { id: 'select', label: 'Select', roll: 'action', value: 9, dice: '2d6+1',
      diceConditions: [{ markedHp: 1, dice: '3d8' }], dieSizes: [4, 10, 20],
      quantity: { resource: 'hope', label: 'Tokens' },
      input: { label: 'Amount', min: 0, max: 8, default: 3 }, cost: { hope: 1 } };
    const c = emptyCharacter('Parity');
    c.hope.on = 6;
    c.hp.on = 1;
    c.traits.find(trait => trait.name === 'Finesse')!.mod = 2;
    c.traits.find(trait => trait.name === 'Agility')!.mod = 4;
    c.features.push({ source: 'Class', name: 'Another Selector', text: '', automation: { rollOptions: [option] } });
    const legacy = availableRollOptions(c, ['action'])[0];
    const configured = configuredRollOption(c, legacy, 3);
    const base: RollBonus = { value: 0, dice: [], applied: [], names: [], contributions: [] };
    const expected = selectedRollBonus(c, base, [{ ...configured, option: { ...configured.option,
      dice: '1d10', diceByLevel: undefined, diceByFeature: undefined, diceConditions: undefined } }]);
    const source = convertedSource('another-selector', 'Another Selector', 'classes', { rollOptions: [option] });
    const event = { roll: rollEventContext({ kind: 'action', tags: ['action'] }) };
    const ctx = { ...sheetContext(c), interactions: {
      requestAmount: () => 3,
      choose: () => ['10'],
    } };
    const result = completed(await runRule(ctx, source, 'option-select', event));
    expect(result.operations).toContainEqual(expect.objectContaining({ type: 'rollModifier', value: expected.value,
      dice: { count: 1, sides: 10 } }));
    expect(result.operations).toContainEqual(expect.objectContaining({ type: 'spend', amount: 3 }));
    expect((await runRule({ ...ctx, interactions: { ...ctx.interactions, choose: () => ['invalid'] } },
      source, 'option-select', event)).status).toBe('failed');
    expect((await runRule({ ...ctx, interactions: { ...ctx.interactions, choose: () => CANCELLED } },
      source, 'option-select', event)).status).toBe('cancelled');
    expect((await runRule({ ...ctx, interactions: { ...ctx.interactions, requestAmount: () => 9 } },
      source, 'option-select', event)).status).toBe('failed');
  });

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
    expect(requests).toEqual([{ trait: 'Instinct', attack: true, reaction: true, difficulty: 12,
      origin: { source: source.key, rule: 'action-check', action: 'check' } }]);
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
    expect(await ruleBlocker(noHopeContext, source, rule)).toBe('Not enough hope');
    expect((await runRule({ ...noHopeContext, interactions: { requestAmount: () => CANCELLED } },
      source, 'action-use')).status).toBe('failed');
    expect((await runRule({ ...sheetContext(c), interactions: { requestAmount: () => CANCELLED } },
      source, 'action-use')).status).toBe('cancelled');
    expect(() => convertedSource('unsupported-amount', 'Unsupported amount', 'items', { actions: [{
      id: 'use', label: 'Use', selectAmount: { resource: 'hope', label: 'Hope', store: true },
    }] })).toThrow(/store/);
  });

  it('selects the amount before confirmation and applies nothing when either is cancelled', async () => {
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
    expect(order).toEqual(['amount', 'confirm']);
    expect(outcome.status).toBe('applied');
    expect(commit).toHaveBeenCalledOnce();

    order.length = 0;
    const declined = await runAndCommit({ ...sheetContext(c), interactions: {
      requestAmount: () => { order.push('amount'); return 1; },
    } }, [source], source, rule, { actor: c.name }, commit, {
      confirm: async () => { order.push('confirm'); return false; },
    });
    expect(declined.status).toBe('cancelled');
    expect(order).toEqual(['amount', 'confirm']);
    expect(commit).toHaveBeenCalledOnce();
    order.length = 0;
    expect((await runAndCommit({ ...sheetContext(c), interactions: {
      requestAmount: () => { order.push('amount'); return CANCELLED; },
    } }, [source], source, rule, { actor: c.name }, commit, {
      confirm: async () => { order.push('confirm'); return true; },
    })).status).toBe('cancelled');
    expect(order).toEqual(['amount']);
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
    expect(await ruleBlocker(emptyContext, source, rule, event)).toBe('Not enough Hope');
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

  it('preserves conditional dice without a base, ordered replacements and die-size-only conditions', async () => {
    const variants: Partial<RollOption>[] = [
      { diceByFeature: { Gift: '1d8' } },
      { diceConditions: [{ markedHp: 1, dice: '1d8' }] },
      { diceByFeature: { Gift: '1d8', Later: '2d6+3' },
        diceConditions: [{ markedHp: 1, dieSize: 10 }, { markedHp: 2, dice: '3d4', dieSize: 12 }] },
      { diceConditions: [{ markedHp: 1, dieSize: 8 }] },
    ];
    for (const option of variants) for (const marked of [0, 1, 2]) for (const features of [[], ['Gift'], ['Gift', 'Later']]) {
      const legacy: RollOption = { id: 'bonus', label: 'Bonus', roll: 'action', ...option };
      const source = convertedSource('conditional', 'Conditional', 'classes', { rollOptions: [legacy] });
      const c = emptyCharacter('Parity');
      c.hp.on = marked;
      c.features.push(...features.map(name => ({ source: 'Class', name, text: '' })));
      const expected = rollOptionDice(c, legacy);
      const result = completed(await runRule(sheetContext(c), source, 'option-bonus',
        { roll: rollEventContext({ kind: 'action', tags: ['action'] }) }));
      const actual = result.operations.find(op => op.type === 'rollModifier')?.dice;
      if (!expected) expect(actual).toMatchObject({ count: 0 });
      else {
        const match = /^(\d+)d(\d+)([+-]\d+)?$/.exec(expected)!;
        expect(actual).toMatchObject({ count: Number(match[1]), sides: Number(match[2]) });
        expect(record(actual).bonus ?? 0).toBe(Number(match[3] ?? 0));
      }
    }
    expect(() => convertedSource('invalid', 'Invalid', 'classes', {
      rollOptions: [{ id: 'bonus', label: 'Bonus', roll: 'action', diceByFeature: { Gift: 'invalid' } }],
    })).toThrow(/dice/);
  });

  it('preserves quantity bonus precedence without scaling alternative sources', async () => {
    const base: RollBonus = { value: 0, dice: [], applied: [], names: [], contributions: [] };
    for (const fields of [
      { value: 4 }, { traitValue: 'Strength' as const }, { derivedProficiency: true },
      { resourceMultiplier: { resource: 'tide', value: 2 } },
      { value: 4, traitValue: 'Strength' as const, derivedProficiency: true },
      { value: 4, derivedProficiency: true, resourceMultiplier: { resource: 'tide', value: 2 } },
      { value: 4, traitValue: 'Strength' as const, resourceMultiplier: { resource: 'tide', value: 2 } },
    ]) for (const quantity of [1, 2, 3]) {
      const option: RollOption = { id: 'bonus', label: 'Bonus', roll: 'action', ...fields,
        quantity: { resource: 'hope', label: 'Hope' }, cost: { hope: 1 }, dice: '1d8+2' };
      const auto: V1Automation = { resources: [{ id: 'tide', label: 'Tide', initial: 3 }], rollOptions: [option] };
      const c = emptyCharacter('Parity');
      c.hope.on = 6;
      c.resources = { tide: 3 };
      c.traits.find(trait => trait.name === 'Strength')!.mod = 3;
      c.features.push({ source: 'Class', name: 'Bonus', text: '', automation: auto });
      const selection = configuredRollOption(c, availableRollOptions(c, ['action'])[0], quantity);
      const expected = selectedRollBonus(c, base, [selection]);
      const source = convertedSource('quantity', 'Bonus', 'classes', auto as Record<string, unknown>);
      const result = completed(await runRule({ ...sheetContext(c), interactions: { requestAmount: () => quantity } },
        source, 'option-bonus', { roll: rollEventContext({ kind: 'action', tags: ['action'] }) }));
      const modifier = result.operations.find(op => op.type === 'rollModifier')!;
      expect(modifier.value).toBe(expected.value);
      expect(modifier.dice).toEqual({ count: quantity, sides: 8, bonus: 2 });
      expect(result.operations.find(op => op.type === 'spend')?.amount).toBe(quantity);
    }
  });

  it('merges conditional costs in order using the pre-payment sheet, not a progression lifecycle', async () => {
    const action = { id: 'use', label: 'Use', cost: { hope: 2, stress: 1 },
      costConditions: [{ markedHp: 1, cost: { hope: 1 } }, { feature: 'Gift', cost: { stress: 0 } },
        { stressFull: true, cost: { hope: 0 } }] };
    const source = convertedSource('costs', 'Costs', 'classes', { actions: [action] });
    for (const marked of [0, 1]) for (const gift of [false, true]) for (const full of [false, true]) {
      const c = emptyCharacter('Parity');
      c.hope.on = 4;
      c.hp.on = marked;
      c.stress.slots = 4;
      c.stress.on = full ? 4 : 0;
      if (gift) c.features.push({ source: 'Class', name: 'Gift', text: '' });
      const expected = actionCost(c, action)!;
      const result = await runRule(sheetContext(c), source, 'action-use');
      if (full && !gift) expect(result.status).toBe('failed');
      else {
        const spends = completed(result).operations.filter(op => op.type === 'spend');
        expect(spends.map(op => op.amount)).toEqual([expected.hope, expected.stress]);
      }
    }
  });

  it('matches Crimson Rite conditional HP cost and snapshots all predicates before any payment', async () => {
    const raw = automation(namedCatalogEntry('classes.json', 'Crimson Rite'));
    const action = record((raw.actions as unknown[])[0]);
    const legacy = { id: 'use', label: 'Use', cost: action.cost, costConditions: action.costConditions };
    const source = convertedSource('crimson-cost', 'Crimson Rite', 'classes', { actions: [legacy] });
    for (const unmarked of [1, 3, 4]) for (const gift of [false, true]) {
      const c = emptyCharacter('Parity');
      c.hp.slots = 6;
      c.hp.on = 6 - unmarked;
      if (gift) c.features.push({ source: 'Class', name: 'Chasing Death', text: '' });
      const expected = actionCost(c, legacy as Parameters<typeof actionCost>[1])!;
      const result = completed(await runRule(sheetContext(c), source, 'action-use'));
      expect(result.operations.find(op => op.type === 'spend')?.amount).toBe(expected.hp);
    }
    const c = emptyCharacter('Parity');
    c.hope.on = 3;
    c.stress.slots = 1;
    const snapshot = convertedSource('snapshot', 'Snapshot', 'classes', { actions: [{
      id: 'use', label: 'Use', cost: { stress: 1, hope: 2 },
      costConditions: [{ stressFull: true, cost: { hope: 0 } }],
    }] });
    expect(completed(await runRule(sheetContext(c), snapshot, 'action-use')).operations.filter(op => op.type === 'spend')
      .map(op => op.amount)).toEqual([1, 2]);
  });

  describe('roll option table, conditioned cost and inherited action fields', () => {
    const optionEvent = { roll: rollEventContext({ kind: 'action', tags: ['action'] }) };

    it('scales only the base option cost by quantity, lets a matched condition replace it unscaled and previews the base', async () => {
      const option = { id: 'boost', label: 'Boost', roll: 'action', value: 2, quantity: { resource: 'hope', label: 'Hope' },
        cost: { hope: 1, stress: 1 },
        costConditions: [{ markedHp: 1, cost: { hope: 5 } }, { feature: 'Gift', cost: { stress: 0, armor: 1 } }] };
      const auto = { rollOptions: [option] } as unknown as V1Automation;
      const source = convertedSource('boost', 'Boost', 'classes', auto as unknown as Record<string, unknown>);
      for (const marked of [0, 1]) for (const gift of [false, true]) for (const quantity of [1, 3]) {
        const c = emptyCharacter('Parity');
        c.hope.on = 9;
        c.stress.slots = 9;
        c.armorTrack.slots = 3;
        c.hp.on = marked;
        if (gift) c.features.push({ source: 'Class', name: 'Gift', text: '' });
        c.features.push({ source: 'Class', name: 'Boost', text: '', automation: auto });
        const selection = configuredRollOption(c, availableRollOptions(c, ['action']).find(item => item.option.id === 'boost')!, quantity);
        const expected = actionCost(c, selection.option) as Record<string, number>;
        const result = completed(await runRule({ ...sheetContext(c), interactions: { requestAmount: () => quantity } },
          source, 'option-boost', optionEvent));
        const spends = result.operations.filter(op => op.type === 'spend').map(op => op.amount);
        expect(spends, JSON.stringify({ marked, gift, quantity })).toEqual(['hope', 'stress', 'armor']
          .map(key => expected[key] ?? 0));
        const rule = source.automation.rules.find(item => item.id === 'option-boost')!;
        expect(costText(await ruleCost(sheetContext(c), source, rule, optionEvent, [], 'preview'))).toBe('1 Hope, 1 Stress');
      }
    });

    it('previews the unconditioned base cost and blocks on the conditioned payment, like the v1 roll row', async () => {
      const option = { id: 'pay', label: 'Pay', roll: 'action', cost: { hope: 1 }, costConditions: [{ markedHp: 1, cost: { hope: 3 } }] };
      const auto = { rollOptions: [option] } as unknown as V1Automation;
      const source = convertedSource('pay', 'Pay', 'classes', auto as unknown as Record<string, unknown>);
      const rule = source.automation.rules.find(item => item.id === 'option-pay')!;
      const c = emptyCharacter('Parity');
      c.hope.on = 2;
      c.hp.on = 1;
      c.features.push({ source: 'Class', name: 'Pay', text: '', automation: auto });
      const [selection] = availableRollOptions(c, ['action']);
      expect(costText(await ruleCost(sheetContext(c), source, rule, optionEvent, [], 'preview'))).toBe('1 Hope');
      expect(costText(await ruleCost(sheetContext(c), source, rule, optionEvent))).toBe('3 Hope');
      expect(selectionBlocker(c, [selection])).toBe('Not enough Hope');
      expect(await ruleBlocker(sheetContext(c), source, rule, optionEvent)).toBe('Not enough Hope');
      c.hp.on = 0;
      expect(selectionBlocker(c, [selection])).toBeNull();
      expect(await ruleBlocker(sheetContext(c), source, rule, optionEvent)).toBeUndefined();
    });

    it.each([1, 2])('rolls an option table when the option is applied and runs its steps (roll %i)', async total => {
      const option = { id: 'omen', label: 'Omen', roll: 'action', table: { dice: '1d2', outcomes: [
        { min: 1, text: 'Calm', steps: [{ op: 'gain', resource: 'hope', amount: 1 }] },
        { min: 2, text: 'Storm', steps: [{ op: 'mark', resource: 'stress', amount: 2 }] }] },
      steps: [{ op: 'gain', resource: 'hope', amount: 1 }] };
      const auto = { rollOptions: [option] } as unknown as V1Automation;
      const legacy = emptyCharacter('Parity');
      legacy.hope.slots = 6;
      legacy.stress.slots = 6;
      legacy.features.push({ source: 'Class', name: 'Omen', text: '', automation: auto });
      const [hope0, stress0] = [legacy.hope.on, legacy.stress.on];
      vi.spyOn(Math, 'random').mockReturnValue(total === 1 ? 0 : 0.9);
      commitRollOptions(legacy, availableRollOptions(legacy, ['action']));
      vi.restoreAllMocks();
      const c = emptyCharacter('Parity');
      c.hope.slots = 6;
      c.stress.slots = 6;
      const source = withOptionTables(() => convertedSource('omen', 'Omen', 'classes', auto as unknown as Record<string, unknown>));
      const result = completed(await runRule({ ...sheetContext(c), rollDie: () => total }, source, 'option-omen', optionEvent));
      const changes = result.operations.filter(op => op.type === 'change');
      expect(changes.map(op => [((op.resource as { resource: { track: string } }).resource).track, op.amount])).toEqual(total === 1
        ? [['hope', 1], ['hope', 1]] : [['hope', 1], ['stress', 2]]);
      expect(legacy.hope.on - hope0).toBe(total === 1 ? 2 : 1);
      expect(legacy.stress.on - stress0).toBe(total === 1 ? 0 : 2);
      const rule = source.automation.rules.find(item => item.id === 'option-omen')!;
      expect(actionReport(sheetContext(c), source, rule, result, { actor: 'Parity' }).lines.join(' ')).toContain(`rolled 1d2 = ${total}:`);
    });

    it('keeps chatOnly and an action timing as no-ops that v1 ignores on options and triggers', async () => {
      const options = [{ id: 'quiet', label: 'Quiet', roll: 'action', value: 1, chatOnly: true, timing: 'action' }];
      const triggers = [{ id: 'after', label: 'After', on: 'action', chatOnly: true, timing: 'action' }];
      const c = emptyCharacter('Parity');
      c.features.push({ source: 'Class', name: 'Quiet', text: '',
        automation: { rollOptions: options, rollTriggers: triggers } as unknown as V1Automation });
      expect(availableRollOptions(c, ['action']).map(item => item.option.id)).toEqual(['quiet']);
      expect(selectionBlocker(c, availableRollOptions(c, ['action']))).toBeNull();
      const converted = convertedSource('quiet', 'Quiet', 'classes', { rollOptions: options, rollTriggers: triggers });
      expect(converted.automation.rules.map(rule => [rule.id, rule.trigger.type, 'visibility' in rule.trigger, 'timing' in rule.trigger]))
        .toEqual([['option-quiet', 'roll', false, false], ['trigger-after', 'roll', false, false]]);
      expect(completed(await runRule(sheetContext(c), converted, 'option-quiet', optionEvent)).operations
        .map(op => op.type)).toEqual(['rollModifier']);
    });

    it.each([
      ['an option', 'rollOptions', { id: 'late', label: 'Late', roll: 'action', value: 1, timing: 'rest' }],
      ['an option', 'rollOptions', { id: 'late', label: 'Late', roll: 'action', value: 1, timing: 'downtime' }],
      ['a trigger', 'rollTriggers', { id: 'late', label: 'Late', on: 'action', timing: 'rest' }],
    ] as const)('rejects rest and downtime timing on %s because v1 blocks it', (_name, key, entry) => {
      const c = emptyCharacter('Parity');
      const auto = { [key]: [entry] } as unknown as V1Automation;
      c.features.push({ source: 'Class', name: 'Late', text: '', automation: auto });
      if (key === 'rollOptions')
        expect(selectionBlocker(c, availableRollOptions(c, ['action']))).toBe('Choose this move in the rest dialog');
      else expect(actionBlocker(c, 'k', auto, auto.rollTriggers![0] as never)).toBe('Choose this move in the rest dialog');
      expect(() => convertedSource('late', 'Late', 'classes', { [key]: [entry] })).toThrow(CatalogValidationError);
      try { convertedSource('late', 'Late', 'classes', { [key]: [entry] }); } catch (error) {
        expect((error as CatalogValidationError).diagnostics[0].path).toMatch(/\/timing$/);
      }
    });

    it('converts the inert selectAmount (min 0), confirm and non-Spellcast actionRoll on options as proven v1 no-ops', async () => {
      const inert = { selectAmount: { resource: 'hope', label: 'Hope', min: 0 }, confirm: 'Really?',
        actionRoll: { trait: 'Instinct', attack: true } };
      const plain = { id: 'inert', label: 'Inert', roll: 'action', value: 2 };
      for (const hope of [0, 3]) {
        const withFields = { rollOptions: [{ ...plain, ...inert }] } as unknown as V1Automation;
        const without = { rollOptions: [plain] } as unknown as V1Automation;
        const sheet = (auto: V1Automation) => {
          const c = emptyCharacter('Parity');
          c.hope.on = hope;
          c.features.push({ source: 'Class', name: 'Inert', text: '', automation: auto });
          return c;
        };
        const [a] = availableRollOptions(sheet(withFields), ['action']);
        const [b] = availableRollOptions(sheet(without), ['action']);
        const c = sheet(withFields);
        expect({ ...a.option, selectAmount: undefined, confirm: undefined, actionRoll: undefined })
          .toEqual({ ...b.option, selectAmount: undefined, confirm: undefined, actionRoll: undefined });
        expect(selectionBlocker(c, [a])).toBeNull();
        expect(actionBlocker(c, 'k', withFields, a.option)).toBeNull();
        commitRollOptions(c, [a]);
        expect(c.hope.on).toBe(hope);
        const converted = convertedSource('inert', 'Inert', 'classes', withFields as unknown as Record<string, unknown>);
        const reference = convertedSource('inert', 'Inert', 'classes', without as unknown as Record<string, unknown>);
        expect(converted.automation).toEqual(reference.automation);
        const events: string[] = [];
        const result = completed(await runRule({ ...sheetContext(c), interactions: {
          requestAmount: () => { events.push('amount'); return CANCELLED; },
          confirm: async () => { events.push('confirm'); return true; },
          requestRoll: () => { events.push('roll'); return CANCELLED; },
        } as never }, converted, 'option-inert', optionEvent));
        expect(events).toEqual([]);
        expect(result.operations.map(op => op.type)).toEqual(['rollModifier']);
      }
    });

    it.each([
      ['selectAmount above zero', { selectAmount: { resource: 'hope', label: 'Hope' } }, 'Not enough hope', /selectAmount\/min/],
      ['a Spellcast actionRoll', { actionRoll: { trait: 'spellcast' } }, 'No Spellcast trait is available', /actionRoll\/trait/],
    ])('rejects %s because v1 disables the option row', (_name, fields, blocker, message) => {
      const c = emptyCharacter('Parity');
      c.hope.on = 0;
      const auto = { rollOptions: [{ id: 'blocked', label: 'Blocked', roll: 'action', value: 1, ...fields }] } as unknown as V1Automation;
      c.features.push({ source: 'Class', name: 'Blocked', text: '', automation: auto });
      expect(actionBlocker(c, 'k', auto, auto.rollOptions![0])).toBe(blocker);
      try { convertedSource('blocked', 'Blocked', 'classes', auto as unknown as Record<string, unknown>); expect.unreachable(); } catch (error) {
        expect((error as CatalogValidationError).diagnostics[0].path).toMatch(message);
      }
    });

    it('honors spend.preview only on top-level before-roll option spends and never previews a negative cost', async () => {
      const catalogWith = (auto: Record<string, unknown>) => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1,
        category: 'classes', label: 'classes', entries: [{ id: 'p', name: 'P', automation: auto }] });
      const action = catalogWith({ actions: [{ id: 'use', label: 'Use', cost: { hope: 1 } }] });
      const rules = (action.entries[0].automation as { rules: Array<{ steps: Array<Record<string, unknown>> }> }).rules;
      rules[0].steps.find(step => step.type === 'spend')!.preview = 2;
      try { validateCatalog(action); expect.unreachable(); } catch (error) {
        expect((error as CatalogValidationError).diagnostics[0]).toMatchObject({ code: 'preview', path: expect.stringMatching(/\/preview$/) });
      }
      const option = catalogWith({ rollOptions: [{ id: 'o', label: 'O', roll: 'action', cost: { hope: 1 },
        costConditions: [{ markedHp: 1, cost: { hope: 2 } }] }] });
      expect(() => validateCatalog(option)).not.toThrow();
      const source = convertedSource('neg', 'Neg', 'classes', { rollOptions: [{ id: 'o', label: 'O', roll: 'action', cost: { hope: 1 },
        costConditions: [{ markedHp: 1, cost: { hope: 2 } }] }] });
      const rule = structuredClone(source.automation.rules[0]);
      for (const step of rule.steps) if (step.type === 'spend') step.preview = -4;
      const c = emptyCharacter('Parity');
      expect(costText(await ruleCost(sheetContext(c), source, rule, optionEvent, [], 'preview'))).toBe('');
    });

    it('rejects a roll option table until the post-send commit path (F1) exists', () => {
      const option = { id: 'omen', label: 'Omen', roll: 'action', table: { dice: '1d2', outcomes: [{ min: 1, max: 2, text: 'Calm' }] } };
      try { convertedSource('omen', 'Omen', 'classes', { rollOptions: [option] }); expect.unreachable(); } catch (error) {
        expect((error as CatalogValidationError).diagnostics[0]).toMatchObject({ path: expect.stringMatching(/\/table$/),
          message: expect.stringContaining('F1') });
      }
      expect(() => withOptionTables(() => convertedSource('omen', 'Omen', 'classes', { rollOptions: [option] }))).not.toThrow();
    });

    it('leaves the G2-owned roll trigger action fields unconverted', () => {
      for (const field of ['table', 'costConditions', 'selectAmount', 'confirm', 'actionRoll', 'keepItem'])
        expect(() => convertedSource('after', 'After', 'classes', { rollTriggers: [{ id: 'after', label: 'After', on: 'action',
          [field]: field === 'confirm' ? 'Sure' : field === 'keepItem' ? true : {} }] }), field).toThrow(CatalogValidationError);
    });
  });
});

describe('D2 effect options, counters and layout conversion', () => {
  const effectAction = (effect: Record<string, unknown>) => ({ actions: [{ id: 'apply', label: 'Apply', steps: [{ op: 'effect', effect }] }] });
  const rejection = (build: () => unknown) => {
    try { build(); } catch (error) {
      if (error instanceof CatalogValidationError) return error.diagnostics[0];
      throw error;
    }
    throw new Error('Expected a conversion diagnostic');
  };

  it.each([
    [1, 4], [4, 4], [5, 6], [9, 6], [10, 8],
  ])('derives the counter maximum like v1 effectCounterMax at level %i', async (level, max) => {
    const counter = { value: 2, max: 4, maxByLevel: { 5: 6, 10: 8 } };
    const source = convertedSource('surge', 'Surge', 'classes', { effectCounters: [{ label: 'Surge Die', effect: 'Surge' }],
      ...effectAction({ name: 'Surge', kind: 'buff', counter }) });
    const c = emptyCharacter('Counter');
    c.level = level;
    const apply = completed(await runRule(sheetContext(c), source, 'action-apply'));
    const effect = apply.operations.find(operation => operation.type === 'applyEffect')!.effect as {
      automation: { rules: { steps: { type: string; initial?: number; max?: unknown }[] }[] } };
    expect(effect.automation.rules[0].steps[0]).toMatchObject({ type: 'state', initial: 2 });
    const v1 = { name: 'Surge', kind: 'buff' as const, counter, id: 'e' };
    c.effects.push(v1);
    expect(effectCounterMax(c, v1)).toBe(max);
    expect(effectCounterText(c, 'Surge')).toBe(`2 / d${max}`);
  });

  it('keeps the maximum off saved state and rejects a counter display for an effect the source does not define', () => {
    const source = convertedSource('surge', 'Surge', 'classes', effectAction({ name: 'Surge', kind: 'buff', counter: { value: 1, max: 4 } }));
    expect(JSON.stringify(source.automation)).toContain('"max":4');
    expect(rejection(() => convertedSource('other', 'Other', 'classes',
      { effectCounters: [{ label: 'Die', effect: 'Missing' }], ...effectAction({ name: 'Surge', kind: 'buff', counter: { value: 1, max: 4 } }) })))
      .toMatchObject({ path: '/entries/0/automation/effectCounters/0/effect', code: 'v1-reference' });
    expect(rejection(() => convertedSource('other', 'Other', 'classes',
      effectAction({ name: 'Surge', kind: 'buff', counter: { value: 1, max: 4, maxByLevel: { 11: 5 } } }))))
      .toMatchObject({ code: 'v1-level' });
  });

  it('rejects effectValue where v1 never reads it and where v1 ignores it', () => {
    expect(rejection(() => convertedSource('inert', 'Inert', 'classes',
      { rollOptions: [{ id: 'o', label: 'O', roll: 'damage', effectValue: true }] })))
      .toMatchObject({ path: '/entries/0/automation/rollOptions/0/effectValue', code: 'v1-ambiguous' });
    expect(rejection(() => convertedSource('ignored', 'Ignored', 'classes', effectAction({ name: 'Surge', kind: 'buff',
      counter: { value: 1, max: 4 }, rollOptions: [{ id: 'o', label: 'O', roll: 'damage', effectValue: true, traitValue: 'Strength' }] }))))
      .toMatchObject({ code: 'v1-ambiguous' });
  });

  it('adds counter value 0 for an effectValue option on an effect without a counter, as v1 does', async () => {
    const effect = { name: 'Plain', kind: 'buff' as const, rollOptions: [{ id: 'o', label: 'O', roll: 'damage', effectValue: true }] };
    const c = emptyCharacter('Plain');
    c.effects.push({ ...effect, id: 'e' });
    expect(availableRollOptions(c, ['damage'])[0].option.value).toBe(0);
    const source = convertedSource('plain', 'Plain', 'classes', effectAction(effect));
    const applied = completed(await runRule(sheetContext(c), source, 'action-apply'));
    const rules = (applied.operations.find(operation => operation.type === 'applyEffect')!.effect as {
      automation: { rules: { steps: { type: string; value?: unknown }[] }[] } }).automation.rules;
    expect(rules[0].steps[0]).toEqual({ type: 'rollModifier', value: 0 });
  });

  it.each([
    [1, [], 6], [4, [], 6], [5, [], 8], [7, ['Epic Poetry'], 10], [1, ['Epic Poetry'], 10],
  ])('binds the Rally-style die for the applying actor at level %i with features %j', async (level, features, sides) => {
    const die = { dice: '1d6', diceByLevel: { 5: '1d8' }, diceByFeature: { 'Epic Poetry': '1d10' } };
    const source = convertedSource('rally', 'Rally', 'classes', effectAction({ name: 'Rally Die', kind: 'buff', unique: true, die,
      rollOptions: [{ id: 'action', label: 'Spend', roll: 'action', dice: '@die' }],
      actions: [{ id: 'stress', label: 'Clear', steps: [{ op: 'clear', resource: 'stress', amount: '@die' }] }] }));
    const c = emptyCharacter('Bard');
    c.level = level;
    c.features = features.map(name => ({ source: 'Subclass', name, text: '' }));
    const applied = completed(await runRule(sheetContext(c), source, 'action-apply'));
    const operation = applied.operations.find(item => item.type === 'applyEffect')!;
    expect(operation.params).toEqual({ dieCount: 1, dieSides: sides, dieBonus: 0 });
    expect((operation.effect as { stacking: string }).stacking).toBe('replaceKey');
    // The recipient reads the saved parameters, whoever applied the effect.
    const recipient = emptyCharacter('Fighter');
    recipient.level = 1;
    const effectSource: RuntimeSource = { key: 'effect:1', kind: 'effect', id: 'Rally Die', name: 'Rally Die', category: 'classes',
      automation: (operation.effect as unknown as { automation: RuntimeSource['automation'] }).automation,
      params: operation.params as Record<string, number> };
    const clear = completed(await runRule({ ...sheetContext(recipient, { sources: [effectSource] }), rollDie: () => 3 },
      effectSource, 'action-stress'));
    expect(clear.operations).toContainEqual(expect.objectContaining({ type: 'roll' }));
  });

  it('rejects a die without dice and "@die" outside an effect that declares one', () => {
    expect(rejection(() => convertedSource('die', 'Die', 'classes', effectAction({ name: 'Die', kind: 'buff', die: { diceByLevel: { 5: '1d8' } } }))))
      .toMatchObject({ path: '/entries/0/automation/actions/0/steps/0/effect/die/dice' });
    expect(rejection(() => convertedSource('die', 'Die', 'classes',
      effectAction({ name: 'Die', kind: 'buff', rollOptions: [{ id: 'o', label: 'O', roll: 'action', dice: '@die' }] }))))
      .toMatchObject({ code: 'v1-dice' });
  });

  it.each([
    [['action'], ['first']], [['reaction'], []], [['damage'], ['third']], [['action', 'damage'], ['first']],
    [['trait:Agility', 'action'], ['first']],
  ])('offers v1\'s first matching option of a unique effect for roll targets %j', async (targets, shown) => {
    const rollOptions = [{ id: 'first', label: 'First', roll: 'action', value: 1 }, { id: 'second', label: 'Second', roll: 'action', value: 2 },
      { id: 'third', label: 'Third', roll: 'damage', value: 3 }, { id: 'fourth', label: 'Fourth', roll: 'damage', value: 4 }];
    const effect = { name: 'Boon', kind: 'buff' as const, unique: true, rollOptions };
    const c = emptyCharacter('Unique');
    c.effects.push({ ...effect, id: 'e' });
    expect(availableRollOptions(c, targets).map(item => item.option.id)).toEqual(shown);
    const source = convertedSource('boon', 'Boon', 'classes', effectAction(effect));
    const applied = completed(await runRule(sheetContext(c), source, 'action-apply'));
    const operation = applied.operations.find(item => item.type === 'applyEffect')!;
    const instance: RuntimeSource = { key: 'effect:e', kind: 'effect', id: 'Boon', name: 'Boon', category: 'classes',
      automation: (operation.effect as unknown as { automation: RuntimeSource['automation'] }).automation };
    const roll = { ...rollEventContext({ kind: targets.includes('damage') ? 'damage' : 'action', tags: targets }) };
    const ids: string[] = [];
    for (const rule of instance.automation.rules) {
      const result = await runRule(sheetContext(c, { sources: [instance] }), instance, rule.id, { roll });
      if (result.status === 'completed') ids.push(rule.id.replace('option-', ''));
    }
    expect(ids).toEqual(shown);
  });

  it('converts classResourceOnly to a card resource layout and shows the effect counter on the card', async () => {
    const source = convertedSource('class', 'Class', 'classes', { classResourceOnly: true,
      resources: [{ id: 'circle', label: 'Circle', initial: 0 }],
      effectCounters: [{ label: 'Die', effect: 'Surge', cardOnly: true }], ...effectAction({ name: 'Surge', kind: 'buff', counter: { value: 1, max: 4 } }) });
    expect(source.automation.presentation).toEqual({ resourceLayout: 'card', effectCounters: [{ label: 'Die', effect: 'Surge', cardOnly: true }] });
    const c = emptyCharacter('Card');
    installFakeDom();
    const view = await sourceView(sheetContext(c, { sources: [source] }), source, { actor: 'Card' });
    expect(view.effectCounters).toEqual([{ label: 'Die', text: 'Inactive', cardOnly: true }]);
    expect(view.resourceLayout).toBe('card');
    expect((sourceRow(view, 'Class', async () => undefined, undefined, 'resources') as unknown as { text(): string }).text()).toContain('Circle');
    expect((sourceRow(view, 'Class', async () => undefined, undefined, 'actions') as unknown as { text(): string }).text()).not.toContain('Circle');
    expect(rejection(() => convertedSource('x', 'X', 'classes', { classResourceOnly: 'yes' }))).toMatchObject({ code: 'v1-shape' });
  });
});

describe('D2 effect stacking follows the v1 path that applies the effect', () => {
  const boon = (extra: Record<string, unknown> = {}) => ({ name: 'Boon', kind: 'buff' as const, ...extra });
  /** A source whose only rule applies the converted effect, as a converted action step would. */
  const applier = (key: string, effect: ReturnType<typeof convertV1Effect>): RuntimeSource => ({
    key, kind: 'feature', id: key, name: key, category: 'classes',
    automation: { rules: [{ id: 'apply', trigger: { type: 'action' }, label: 'Apply', steps: [{ type: 'applyEffect', effect }] }] } });
  const removed = async (c: ReturnType<typeof emptyCharacter>, source: RuntimeSource) => {
    const result = completed(await runRule(sheetContext(c, { sources: [source] }), source, 'apply'));
    return result.operations.filter(operation => operation.type === 'removeEffect').map(operation => operation.id);
  };

  it.each([[{}], [{ unique: true }]])('maps browser self actions to replaceKey whatever unique is (%j)', extra => {
    expect(convertV1Effect(boon(extra), false).stacking).toBe('replaceKey');
  });

  it('maps host-run actions to replaceKey only for unique effects', () => {
    expect(convertV1Effect(boon({ unique: true }), true).stacking).toBe('replaceKey');
    expect(convertV1Effect(boon(), true).stacking).toBe('replaceSource');
  });

  it('keeps host-run action shapes on the host rules in a converted source', () => {
    const effect = (id: string, extra: Record<string, unknown>) => ({ id, label: id, ...extra,
      steps: [{ op: 'effect', effect: boon() }] });
    const stacking = (action: Record<string, unknown>) => {
      const source = convertedSource('host', 'Host', 'classes', { actions: [action] });
      const step = source.automation.rules[0].steps.find(item => item.type === 'applyEffect');
      return (step as { effect: { stacking: string } }).effect.stacking;
    };
    expect(stacking(effect('self', {}))).toBe('replaceKey');
    for (const shape of [{ target: 'allActors' }, { chatBenefits: [] }, { check: {} }])
      expect(() => stacking(effect('host', shape))).toThrow(CatalogValidationError);
  });

  it('replaces a same-named effect from another source for a browser self action, as addEffect does', async () => {
    const c = emptyCharacter('Browser');
    c.effects.push({ id: 'old', name: 'Boon', kind: 'buff', source: 'Other source' });
    const legacy = emptyCharacter('Legacy');
    addEffect(legacy, { name: 'Boon', kind: 'buff' }, 'Other source');
    addEffect(legacy, { name: 'Boon', kind: 'buff' }, 'This source');
    expect(legacy.effects.map(effect => effect.source)).toEqual(['This source']);
    expect(await removed(c, applier('this', convertV1Effect(boon(), false)))).toEqual(['old']);
  });

  it('keeps another source\'s same-named effect for a host-run action unless the effect is unique', async () => {
    const c = emptyCharacter('Host');
    c.effects.push({ id: 'theirs', name: 'Boon', kind: 'buff', sourceKey: 'other' }, { id: 'mine', name: 'Boon', kind: 'buff', sourceKey: 'this' });
    expect(await removed(c, applier('this', convertV1Effect(boon(), true)))).toEqual(['mine']);
    expect((await removed(c, applier('this', convertV1Effect(boon({ unique: true }), true)))).sort()).toEqual(['mine', 'theirs']);
  });

  it('never replaces a DM-managed effect, on either path', async () => {
    const legacy = emptyCharacter('Legacy');
    legacy.effects.push({ id: 'dm', name: 'Boon', kind: 'buff', dmManaged: true });
    addEffect(legacy, { name: 'Boon', kind: 'buff' }, 'Feature');
    expect(legacy.effects.map(effect => effect.id).includes('dm')).toBe(true);
    expect(legacy.effects).toHaveLength(2);
    for (const hostRun of [false, true]) {
      const c = emptyCharacter('Managed');
      c.effects.push({ id: 'dm', name: 'Boon', kind: 'buff', dmManaged: true, sourceKey: 'this' });
      expect(await removed(c, applier('this', convertV1Effect(boon({ unique: true }), hostRun)))).toEqual([]);
    }
  });
});
