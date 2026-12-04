// G2d: converter shapes of the roll-option fields `effect`, `keepItem`, `matchingDice` and `requiresRollOutcome`, and the
// documented rejections of the combinations v1 would apply differently.
import { describe, expect, it } from 'vitest';
import { convertV1Catalog } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import type { Automation, Category, Rule } from './schema';

function convert(automation: Record<string, unknown>, category: Category = 'classes'): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, label: category,
    entries: [{ id: 'host', name: 'Host', automation }] }).entries[0].automation as unknown as Automation;
}
const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;
const expr = (value: unknown) => (value as { expr: string }).expr;
const effect = { name: 'Glow', kind: 'buff', until: 'scene', text: 'Shines.' };
const option = (extra: Record<string, unknown>) => Object.fromEntries(Object.entries(
  { id: 'glow', label: 'Glow', roll: 'damage', dice: '1d6', cost: { stress: 1 }, effect, ...extra }).filter(([, value]) => value !== undefined));

describe('G2d RollOption.effect conversion', () => {
  it('converts to the option, gated on the effect being absent, and a free active variant, gated on it', () => {
    const converted = convert({ rollOptions: [option({})] });
    const start = rule(converted, 'option-glow');
    const active = rule(converted, 'option-glow-active');
    expect(expr(start.condition)).toBe('(!hasEffect("Glow"))');
    expect(start.steps.map(step => step.type)).toEqual(['rollModifier', 'spend', 'applyEffect']);
    // Task TX3a: beside the filled required texts (name, option, applied), the converted note.
    expect(start.texts?.optionNote).toBe('then stays active for the scene');
    expect(expr(active.condition)).toBe('(hasEffect("Glow"))');
    expect(active.steps.map(step => step.type)).toEqual(['rollModifier']);
    expect(active.trigger).toMatchObject({ type: 'roll', phase: 'before', defaultOn: true });
    expect(active.texts?.optionNote).toBe('active - no cost');
    expect(active.presentation).toMatchObject({ optionId: 'glow' });
  });

  it('keeps v1 wording: a free option has no "then stays active" note and a non-scene effect says "as an effect"', () => {
    expect(rule(convert({ rollOptions: [option({ cost: undefined })] }), 'option-glow').texts?.optionNote).toBeUndefined();
    expect(rule(convert({ rollOptions: [option({ effect: { ...effect, until: 'rest' } })] }), 'option-glow').texts?.optionNote)
      .toBe('then stays active as an effect');
    expect(rule(convert({ rollOptions: [option({ texts: { optionNote: 'Mine' } })] }), 'option-glow').texts?.optionNote).toBe('Mine');
  });

  it('drops the cost, item, steps and effect from the active variant and keeps the roll contributions and gates', () => {
    const converted = convert({ rollOptions: [option({ roll: 'attack', dice: undefined, value: 1, cost: { hope: 1 }, minimumHope: 1,
      requiresResource: 'charge', steps: [{ op: 'mark', resource: 'stress', amount: 1 }], advantage: 'advantage' })],
    resources: [{ id: 'charge', label: 'Charge', initial: 1 }] });
    const active = rule(converted, 'option-glow-active');
    expect(active.steps.map(step => step.type)).toEqual(['rollModifier', 'dualityDice']);
    expect(expr(active.condition)).toContain('hasEffect("Glow")');
    expect(expr(active.condition)).toContain('resources["charge"] > 0');
  });

  it('keeps the item of an effect option with the first selection only', () => {
    const converted = convert({ rollOptions: [option({ cost: undefined, consumeItem: true })] }, 'consumables');
    expect(rule(converted, 'option-glow').steps.map(step => step.type)).toEqual(['rollModifier', 'applyEffect', 'consumeItem']);
    expect(rule(converted, 'option-glow-active').steps.map(step => step.type)).toEqual(['rollModifier']);
  });

  it.each(['quantity', 'input', 'selectAmount', 'uses', 'usesSource', 'costConditions', 'timing', 'report', 'table', 'check', 'damage'])(
    'rejects an effect option beside %s, which v1 treats differently for an active selection', field => {
      const value = field === 'usesSource' ? false : field === 'timing' ? 'rest' : {};
      expect(() => convert({ rollOptions: [option({ [field]: value })] })).toThrow(CatalogValidationError);
    });

  it('rejects a cost beside consumeItem, whose notes v2 cannot order like v1', () => {
    expect(() => convert({ rollOptions: [option({ consumeItem: true })] }, 'consumables')).toThrow(/effect note/);
  });
});

describe('G2d other option fields', () => {
  it('accepts keepItem on an option without adding or removing an item step', () => {
    const plain = convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', value: 1, consumeItem: true }] }, 'consumables');
    const kept = convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', value: 1, consumeItem: true, keepItem: true }] }, 'consumables');
    expect(kept).toEqual(plain);
    expect(rule(convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', value: 1, keepItem: true }] }, 'consumables'), 'option-a')
      .steps.map(step => step.type)).toEqual(['rollModifier']);
  });

  it('converts matchingDice to the outgoingDamage setting', () => {
    const converted = convert({ rollOptions: [{ id: 'm', label: 'M', roll: 'damage', matchingDice: true }] });
    expect(rule(converted, 'option-m').steps).toContainEqual({ type: 'outgoingDamage', matchingDice: true });
    expect(() => convert({ rollOptions: [{ id: 'm', label: 'M', roll: 'damage', matchingDice: 'yes' }] })).toThrow(CatalogValidationError);
  });

  it('converts requiresRollOutcome to a condition on the attack outcome of the damage roll', () => {
    const converted = convert({ rollOptions: [{ id: 'p', label: 'P', roll: 'damage', dice: '1d6', requiresRollOutcome: 'hopeOrCritical' }] });
    expect(expr(rule(converted, 'option-p').condition)).toBe('(event.roll.attackOutcome == "hope" || event.roll.attackOutcome == "critical")');
    expect(() => convert({ rollOptions: [{ id: 'p', label: 'P', roll: 'damage', requiresRollOutcome: 'fear' }] })).toThrow(CatalogValidationError);
  });
});
