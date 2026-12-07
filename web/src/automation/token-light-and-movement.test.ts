// Token light and movement: the passive `tokenLight` and `tokenMovement` steps the host reads (ActorEquipmentLights,
// MoveValidator). The cases of the fixture shared with the host tests validate as weapon automation and applied effects.
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { CatalogValidationError } from './diagnostics';
import { validateCatalog } from './validate';

type Case = { name: string; v2: unknown };
const fixture = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/token-light-and-movement.json',
  import.meta.url), 'utf8')) as { lights: Case[]; effects: Case[] };

const catalog = (automation: unknown, category = 'weapons') => ({ format: 'dmmap-daggerheart', version: 2, category, label: 'Fixtures',
  entries: [{ id: 'host', name: 'Host', automation }] });
const problem = (run: () => unknown): { code: string; path: string } => {
  try { run(); } catch (error) {
    if (error instanceof CatalogValidationError) return { code: error.diagnostics[0].code, path: error.diagnostics[0].path };
    throw error;
  }
  throw new Error('Expected a rejection');
};

describe('token light', () => {
  for (const item of fixture.lights) it(`validates the tokenLight step of "${item.name}"`, () => {
    expect(() => validateCatalog(catalog(structuredClone(item.v2)))).not.toThrow();
  });

  it('keeps the marker in an unconditional passive rule only', () => {
    const step = { type: 'tokenLight', preset: 'torch' };
    expect(problem(() => validateCatalog(catalog({ rules: [{ id: 'light', trigger: { type: 'passive' },
      condition: { expr: 'true' }, steps: [step] }] })))).toMatchObject({ code: 'context' });
    expect(problem(() => validateCatalog(catalog({ rules: [{ id: 'light', trigger: { type: 'passive' }, steps: [
      { type: 'branch', condition: { expr: 'true' }, then: [step] }] }] })))).toMatchObject({ code: 'context' });
    expect(problem(() => validateCatalog(catalog({ rules: [{ id: 'light', label: 'Light', trigger: { type: 'action' }, steps: [step] }] }))))
      .toMatchObject({ code: 'context' });
    expect(problem(() => validateCatalog(catalog({ rules: [{ id: 'light', trigger: { type: 'passive' }, steps: [
      { ...step, rangeTiles: 2000 }] }] })))).toMatchObject({ path: expect.stringContaining('/steps/0') });
  });
});

describe('token appearance', () => {
  const marker = (step: object) => ({ rules: [{ id: 'look', trigger: { type: 'passive' }, steps: [{ type: 'tokenAppearance', ...step }] }] });
  const applied = (automation: unknown) => catalog({ rules: [{ id: 'use', label: 'Use', trigger: { type: 'action' },
    texts: { button: 'Use', reportTitle: 'Host - Use' },
    steps: [{ type: 'applyEffect', effect: { key: 'Look', name: 'Look', kind: 'buff', duration: 'scene', stacking: 'replaceKey', automation } }] }] }, 'items');

  it('validates size markers of an applied effect', () => {
    expect(() => validateCatalog(applied(marker({ sizeMultiplier: 2 })))).not.toThrow();
    expect(() => validateCatalog(applied(marker({ sizeMultiplier: 0.5 })))).not.toThrow();
  });

  it('rejects an empty marker, an out-of-range size and a conditional rule', () => {
    expect(problem(() => validateCatalog(applied(marker({}))))).toMatchObject({ code: 'schema' });
    expect(problem(() => validateCatalog(applied(marker({ sizeMultiplier: 5 }))))).toMatchObject({ code: 'schema' });
    expect(problem(() => validateCatalog(applied({ rules: [{ id: 'look', trigger: { type: 'passive' }, condition: { expr: 'true' },
      steps: [{ type: 'tokenAppearance', sizeMultiplier: 2 }] }] })))).toMatchObject({ code: 'context' });
  });

  it('validates a phasing movement marker and rejects an empty one', () => {
    const movement = (step: object) => applied({ rules: [{ id: 'move', trigger: { type: 'passive' }, steps: [{ type: 'tokenMovement', ...step }] }] });
    expect(() => validateCatalog(movement({ phase: true }))).not.toThrow();
    expect(problem(() => validateCatalog(movement({})))).toMatchObject({ code: 'schema' });
  });

  it('validates a light of an applied effect', () => {
    expect(() => validateCatalog(applied({ rules: [{ id: 'light', trigger: { type: 'passive' },
      steps: [{ type: 'tokenLight', preset: 'torch', rangeTiles: 4 }] }] }))).not.toThrow();
  });
});

describe('effect movement block', () => {
  for (const item of fixture.effects) it(`validates the applied effect "${item.name}"`, () => {
    const effect = structuredClone(item.v2);
    expect(() => validateCatalog(catalog({ rules: [{ id: 'use', label: 'Use', trigger: { type: 'action' }, texts: { button: 'Use', reportTitle: 'Host - Use' },
      steps: [{ type: 'applyEffect', effect }] }] }, 'items'))).not.toThrow();
  });
});
