// Task G3f: token light and movement. Field fixtures for v1 `tokenLight`/`tokenLightSettings` (weapon automation) and
// `EffectDef.blocksMovement`, converted to the passive `tokenLight` and `tokenMovement` steps the host reads
// (ActorEquipmentLights, MoveValidator). The shared fixture holds the v1 and v2 forms; the host tests run both.
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation, convertV1Catalog, convertV1Effect } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { validateCatalog } from './validate';

type Case = { name: string; v1: Record<string, unknown>; v2: unknown };
const fixture = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/g3f-token-parity.json',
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

describe('G3f token light', () => {
  for (const item of fixture.lights) it(`converts "${item.name}" to a tokenLight step that validates`, () => {
    const converted = convertV1Automation(structuredClone(item.v1), 'weapons', '/automation');
    expect(converted).toEqual(item.v2);
    expect(() => validateCatalog(catalog(converted))).not.toThrow();
  });

  it('converts the maintained Torch weapon', () => {
    const torch = (JSON.parse(v1CatalogText('weapons')).entries as
      Array<{ id: string; automation?: Record<string, unknown> }>).find(entry => entry.automation?.tokenLight)!;
    const converted = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'weapons', label: 'Weapons', entries: [structuredClone(torch)] });
    expect(JSON.stringify(converted.entries[0].automation)).toContain('"type":"tokenLight"');
    const settings = torch.automation!.tokenLightSettings as Record<string, unknown>;
    expect(converted.entries[0].automation?.rules[0].steps[0]).toMatchObject({ type: 'tokenLight', preset: 'torch', ...settings });
  });

  it('rejects what v1 rejects or ignores', () => {
    const convert = (automation: Record<string, unknown>) => () => convertV1Automation(automation, 'weapons', '/automation');
    expect(problem(convert({ tokenLight: 'lantern' }))).toEqual({ code: 'v1-shape', path: '/automation/tokenLight' });
    expect(problem(convert({ tokenLightSettings: { rangeTiles: 6 } }))).toMatchObject({ code: 'v1-ambiguous' });
    expect(problem(convert({ tokenLight: 'torch', tokenLightSettings: { radius: 6 } })))
      .toMatchObject({ path: '/automation/tokenLightSettings/radius' });
    expect(problem(convert({ tokenLight: 'torch', tokenLightSettings: { rangeTiles: 0.4 } })))
      .toEqual({ code: 'v1-bounds', path: '/automation/tokenLightSettings/rangeTiles' });
    expect(problem(convert({ tokenLight: 'torch', tokenLightSettings: { brightness: 1.5 } }))).toMatchObject({ code: 'v1-bounds' });
    expect(problem(convert({ tokenLight: 'torch', tokenLightSettings: { flickerSpeed: 21 } }))).toMatchObject({ code: 'v1-bounds' });
    expect(problem(convert({ tokenLight: 'torch', tokenLightSettings: { color: 'orange' } }))).toMatchObject({ code: 'v1-bounds' });
    expect(problem(convert({ tokenLight: 'torch', tokenLightSettings: { revealMode: 'ALWAYS' } }))).toMatchObject({ code: 'v1-shape' });
    expect(problem(convert({ tokenLight: 'torch', tokenLightSettings: { castsShadows: 'yes' } }))).toMatchObject({ code: 'v1-shape' });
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

describe('G3f effect movement block', () => {
  for (const item of fixture.effects) it(`converts "${item.name}"`, () => {
    const converted = convertV1Effect(structuredClone(item.v1), false);
    expect(converted).toEqual(item.v2);
    expect(() => validateCatalog(catalog({ rules: [{ id: 'use', label: 'Use', trigger: { type: 'action' }, texts: { button: 'Use', reportTitle: 'Host - Use' },
      steps: [{ type: 'applyEffect', effect: converted }] }] }, 'items'))).not.toThrow();
  });

  it('adds the marker to the rules the effect already converts to', () => {
    const converted = convertV1Effect({ name: 'Stone', kind: 'debuff', blocksMovement: true,
      modifiers: [{ stat: 'evasion', value: -1 }] }, false);
    expect(converted.automation?.rules.map(rule => rule.id)).toEqual(['modifiers-0', 'blocks-movement']);
  });

  it('rejects a non-boolean field', () => {
    expect(problem(() => convertV1Effect({ name: 'Stone', kind: 'debuff', blocksMovement: 'yes' }, false)))
      .toEqual({ code: 'v1-shape', path: '/effect/blocksMovement' });
  });
});
