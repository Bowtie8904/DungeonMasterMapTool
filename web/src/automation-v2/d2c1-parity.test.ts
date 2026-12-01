// D2-c1: converter, validator and runtime behavior of the outgoing damage configuration (mechanical parity).
import { describe, expect, it } from 'vitest';
import { CatalogValidationError } from './diagnostics';
import { convertV1Automation, convertV1Catalog } from './convert-v1';
import { emptyBeforeRollFold, foldBeforeRoll, outgoingDamageSettings } from './surfaces';
import type { Automation, Rule, Step } from './schema';
import { validateCatalog } from './validate';

const convert = (automation: unknown, category: 'classes' | 'weapons' = 'classes'): Automation =>
  convertV1Automation(automation, category, '/automation');

const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;

function reason(fn: () => unknown): string {
  try { fn(); } catch (error) {
    if (error instanceof CatalogValidationError) return error.diagnostics.map(item => `${item.path}: ${item.message}`).join('\n');
    throw error;
  }
  return '';
}

describe('D2-c1 outgoing damage conversion', () => {
  it('converts every damage-side option field into one outgoingDamage step beside its roll modifier', () => {
    const option = rule(convert({ rollOptions: [{ id: 'all', label: 'All', roll: 'damage', proficiency: 2, damageDie: 20, multiplier: 2,
      magicDamage: true, value: 3 }] }), 'option-all');
    expect(option.steps).toEqual([{ type: 'rollModifier', value: 3 },
      { type: 'outgoingDamage', proficiency: 2, damageDie: 20, multiplier: 2, magic: true }]);
  });

  it('adds no step when v1 had nothing to apply (magicDamage false)', () => {
    expect(rule(convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', magicDamage: false, value: 1 }] }), 'option-a').steps)
      .toEqual([{ type: 'rollModifier', value: 1 }]);
  });

  it.each([
    ['proficiency', 0], ['proficiency', 1.5], ['proficiency', -1], ['proficiency', 101],
    ['damageDie', 1], ['damageDie', 20.5], ['damageDie', 1001], ['multiplier', 3], ['multiplier', 1],
  ])('rejects %s %s because v1 applied it differently', (field, value) => {
    expect(reason(() => convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', [field]: value }] }))).toContain(`/rollOptions/0/${field}`);
  });

  it.each(['maximizeDie', 'secondaryWeaponDie'])('rejects %s with its blocker and never approximates it', field => {
    const message = reason(() => convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', [field]: true }] }));
    expect(message).toContain(`/rollOptions/0/${field}`);
  });

  it('gates magicOnly options and triggers on event.roll.magic, and rejects the forms v1 reads differently', () => {
    const converted = convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', magicOnly: true, value: 1 }],
      rollTriggers: [{ id: 'b', label: 'B', on: 'damage', magicOnly: true }] });
    expect(rule(converted, 'option-a').condition).toEqual({ expr: '(event.roll.magic)' });
    expect(rule(converted, 'trigger-b').condition).toEqual({ expr: '(event.roll.magic)' });
    expect(reason(() => convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'attack', magicOnly: true }] }))).toContain('/rollOptions/0/magicOnly');
    expect(reason(() => convert({ actions: [{ id: 'a', label: 'A', magicOnly: true }] }))).toContain('/actions/0/magicOnly');
  });

  it('combines magicOnly with the other gates of the same row', () => {
    const converted = convert({ rollOptions: [{ id: 'a', label: 'A', roll: 'damage', magicOnly: true, requiresEffect: 'Charged', value: 10 }] });
    expect(rule(converted, 'option-a').condition).toEqual({ expr: '(hasEffect("Charged")) && (event.roll.magic)' });
  });
});

describe('D2-c1 outgoingDamage validation and folding', () => {
  const catalogWith = (step: Record<string, unknown>, trigger: Record<string, unknown> = { type: 'roll', phase: 'before', on: 'damage', activation: 'optional' }) => ({
    format: 'dmmap-daggerheart', version: 2, category: 'classes',
    entries: [{ id: 'x', name: 'X', automation: { rules: [{ id: 'r', label: 'R', trigger, steps: [step] }] } }] });

  it('accepts a before-roll step and rejects empty, doubled, out-of-range and misplaced forms', () => {
    expect(() => validateCatalog(catalogWith({ type: 'outgoingDamage', proficiency: 1 }))).not.toThrow();
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage' })))).toContain('rules/0/steps/0');
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage', multiplier: 3 })))).toContain('multiplier');
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage', proficiency: 0 })))).toContain('proficiency');
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage', damageDie: 1 })))).toContain('damageDie');
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage', magic: false })))).toContain('magic');
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage', proficiency: 1 },
      { type: 'roll', phase: 'after', on: 'damage', activation: 'optional' })))).toContain('before-roll');
    expect(reason(() => validateCatalog(catalogWith({ type: 'outgoingDamage', proficiency: 1 }, { type: 'passive' })))).toContain('outgoingDamage');
  });

  it('reads the constant settings of a rule and folds them from a run in selection order', () => {
    const steps: Step[] = [{ type: 'rollModifier', value: 0 }, { type: 'outgoingDamage', proficiency: 1, multiplier: 2 }];
    const view = { id: 'option-a', label: 'A', trigger: { type: 'roll' as const, phase: 'before' as const, on: 'damage' as const,
      activation: 'optional' as const }, steps };
    expect(outgoingDamageSettings(view, 'Label')).toEqual({ label: 'Label', proficiency: 1, multiplier: 2 });
    expect(outgoingDamageSettings({ ...view, steps: [] }, 'Label')).toBeUndefined();
    const fold = emptyBeforeRollFold();
    expect(foldBeforeRoll(fold, [{ type: 'outgoingDamage', source: 's', proficiency: 1 }, { type: 'outgoingDamage', source: 't', damageDie: 20, magic: true }],
      'Label', false)).toBeUndefined();
    expect(fold.outgoing).toEqual([{ label: 'Label', proficiency: 1 }, { label: 'Label', damageDie: 20, magic: true }]);
  });

  it('converts a whole catalog through the public converter', () => {
    const catalog = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'classes', entries: [{ id: 'x', name: 'X',
      automation: { rollOptions: [{ id: 'a', label: 'A', roll: 'damage', multiplier: 2 }] } }] });
    expect(rule(catalog.entries[0].automation as Automation, 'option-a').steps).toContainEqual({ type: 'outgoingDamage', multiplier: 2 });
  });
});
