// Task K5: v1 `armorHalfEffect`, `armorFullHeldEffect` and `armorFullEffect` -> host-applied watch rules (the G3h producer).
// `overflowHope` converts since task Z4 (z4-remaining.test.ts); `zeroHopeClearArmor` since task K9 (k9-witch-linked.test.ts).
// The host half is K5HostTest.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import type { Automation as V1Automation } from './v1-types';
import { v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { isHostWatch, watchRuns, withCurrentDefinitions } from './lifecycle';
import type { Automation } from './schema';

type Entry = { id: string; name: string; feature?: { name: string }; automation?: V1Automation };
// The v1 originals (R3 rewrote the converting armor entries as v2).
const armor: Entry[] = JSON.parse(v1CatalogText('armor')).entries;
const entry = (feature: string): Entry => structuredClone(armor.find(item => item.feature?.name === feature)!);
// Last Bastion's effect also carries a v1 `mitigation` (EffectDef.mitigation, converted since task L2c); the pinned K5 host fixture
// keeps the armorFullEffect rules of the effect without it.
const bastion = (): unknown => {
  const automation = entry('Last Bastion').automation as unknown as { armorFullEffect: Record<string, unknown> };
  delete automation.armorFullEffect.mitigation;
  return automation;
};
const FIXTURE =fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/k5-conversions.json', import.meta.url));
// `name` names the converted texts (task TX3a), as the armor row the sheet holds it on.
const v2 = (automation: unknown, category: Parameters<typeof convertV1Automation>[1] = 'armor', name?: string) =>
  convertV1Automation(structuredClone(automation), category, '/automation', new Map(), name, name,
    name === undefined ? undefined : { source: name }) as unknown as Automation;

const FULL = 'actor.tracks.armor.max > 0 && actor.tracks.armor.marked >= actor.tracks.armor.max';
const HALF = 'actor.tracks.armor.max > 0 && actor.tracks.armor.marked * 2 >= actor.tracks.armor.max';

describe('K5 reactive armor effects -> host-applied watch rules', () => {
  it('Beacon of Despair keeps its effect while at least half of the Armor Slots are marked', () => {
    const rules = v2(entry('Beacon of Despair').automation).rules;
    expect(rules.map(rule => rule.id)).toEqual(['armor-half-enter', 'armor-half-exit']);
    const when = { expr: `equipped("armor", source.id) && ${HALF}` };
    expect(rules[0].trigger).toEqual({ type: 'watch', condition: when, edge: 'enter' });
    expect(rules[1].trigger).toEqual({ type: 'watch', condition: when, edge: 'exit' });
    expect(rules[0].condition).toEqual({ expr: '!hasEffect("Beacon of Despair")' });
    expect(rules[0].steps).toMatchObject([{ type: 'applyEffect', effect: { name: 'Beacon of Despair', stacking: 'stack' } }]);
    expect(rules[1].steps).toEqual([{ type: 'removeEffect', key: 'Beacon of Despair', fromSource: true }]);
    expect(rules.every(isHostWatch)).toBe(true);
  });

  it('Reinforced keeps its effect while every Armor Slot is marked', () => {
    const rules = v2(entry('Reinforced').automation).rules;
    expect(rules.map(rule => rule.id)).toEqual(['armor-full-held-enter', 'armor-full-held-exit']);
    const when = { expr: `equipped("armor", source.id) && ${FULL}` };
    expect(rules[0].trigger).toEqual({ type: 'watch', condition: when, edge: 'enter' });
    expect(rules[1].trigger).toEqual({ type: 'watch', condition: when, edge: 'exit' });
    expect(rules.every(isHostWatch)).toBe(true);
  });

  it('Last Bastion applies once when the track becomes full and goes with the armor', () => {
    const rules = v2(bastion()).rules;
    expect(rules.map(rule => rule.id)).toEqual(['armor-full-enter', 'armor-full-exit']);
    expect(rules[0].trigger).toEqual({ type: 'watch', condition: { expr: `equipped("armor", source.id) && ${FULL}` }, edge: 'enter' });
    expect(rules[0].condition).toEqual({ expr: '!hasEffect("Last Bastion")' });
    expect(rules[1].trigger).toEqual({ type: 'watch', condition: { expr: 'equipped("armor", source.id)' }, edge: 'exit' });
    expect(rules[1].steps).toEqual([{ type: 'removeEffect', key: 'Last Bastion', fromSource: true }]);
    expect(rules.every(isHostWatch)).toBe(true);
  });

  it('is armor only, as v1 reads these from the equipped armor', () => {
    for (const field of ['armorHalfEffect', 'armorFullHeldEffect', 'armorFullEffect']) {
      try { v2({ [field]: { name: 'X', kind: 'buff', until: 'manual', text: 'x' } }, 'weapons'); throw new Error('converted'); } catch (error) {
        expect(error).toBeInstanceOf(CatalogValidationError);
        expect((error as CatalogValidationError).diagnostics[0].code).toBe('v1-ambiguous');
      }
    }
  });

  it('leaves every rule to the host: the browser producer runs none', () => {
    for (const feature of ['Beacon of Despair', 'Reinforced', 'Last Bastion']) {
      const c: CharacterSheet = mockCharacter();
      c.activeArmor = { ...c.activeArmor!, automation: v2(feature === 'Last Bastion' ? bastion() : entry(feature).automation) as never, catalog: { id: 'a', category: 'armor' } as never };
      syncAutomationState(c);
      const full = structuredClone(c);
      full.armorTrack.on = full.armorTrack.slots;
      expect(watchRuns(c, full).runs, feature).toEqual([]);
    }
  });

  it('reads a stored row without an instanceId as the same source as the current row (no enter on the first save after an upgrade)', () => {
    const automation = v2(entry('Reinforced').automation);
    const base = mockCharacter();
    const previous = structuredClone(base);
    previous.activeArmor = { ...base.activeArmor!, name: 'Irontree', catalog: { id: 'irontree', category: 'armor' } as never, automation: { modifiers: [] } as never };
    delete (previous.activeArmor as { instanceId?: string }).instanceId;
    const current = structuredClone(previous);
    current.activeArmor = { ...current.activeArmor!, instanceId: 'armor-9', automation: automation as never };
    const merged = withCurrentDefinitions(previous, current);
    expect(merged.activeArmor).toMatchObject({ instanceId: 'armor-9', automation });
    // A row that only the previous sheet holds, or a different one, is not matched.
    current.activeArmor = { ...current.activeArmor!, name: 'Other', catalog: { id: 'other', category: 'armor' } as never };
    expect((withCurrentDefinitions(previous, current).activeArmor as { instanceId?: string }).instanceId).toBeUndefined();
  });

  it('converts the Last Bastion entry with its effect mitigation (task L2c) as the effect\'s damage.before rule', () => {
    const converted = JSON.stringify(v2(entry('Last Bastion').automation));
    expect(converted).toContain('"mitigation-bastion"');
    expect(converted).toContain('"damage.before"');
  });

  it('converts overflowHope since task Z4 (an armor.cleared rule; z4-remaining.test.ts) and only on armor', () => {
    expect(v2({ overflowHope: 1 }).rules.map(rule => rule.trigger)).toEqual([{ type: 'event', event: 'armor.cleared' }]);
    expect(() => v2({ overflowHope: 1 }, 'domain-cards')).toThrow(CatalogValidationError);
  });

  it('pins the converted entries the host tests read (k5-conversions.json)', () => {
    const converted = Object.fromEntries(['Beacon of Despair', 'Reinforced', 'Last Bastion'].map(feature => [feature, v2(feature === 'Last Bastion' ? bastion() : entry(feature).automation, 'armor', feature)]));
    if (process.env.UPDATE_K5_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(converted, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(converted)));
  });
});
