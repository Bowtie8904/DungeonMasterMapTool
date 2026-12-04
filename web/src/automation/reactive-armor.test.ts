/// Reactive armor effects: host-applied watch rules on the armor that apply an effect while (half of / all) the Armor Slots are
// marked, or once when the track becomes full. The host half is K5HostTest.
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { liveCatalogText } from '../test-support/catalog-fixtures';
import { isHostWatch, watchRuns, withCurrentDefinitions } from '../daggerheart/automation/lifecycle';
import type { Automation } from './schema';

type Entry = { id: string; name: string; feature?: { name: string }; automation?: Automation };
const armor: Entry[] = JSON.parse(liveCatalogText('armor')).entries;
const entry = (feature: string): Entry => structuredClone(armor.find(item => item.feature?.name === feature)!);
const v2 = (automation: unknown): Automation => structuredClone(automation) as Automation;
// Last Bastion's effect also carries a damage.before mitigation rule (last test).
const bastion = (): unknown => entry('Last Bastion').automation;

const FULL = 'actor.tracks.armor.max > 0 && actor.tracks.armor.marked >= actor.tracks.armor.max';
const HALF = 'actor.tracks.armor.max > 0 && actor.tracks.armor.marked * 2 >= actor.tracks.armor.max';

describe('Reactive armor effects (host-applied watch rules)', () => {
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
    previous.activeArmor = { ...base.activeArmor!, name: 'Irontree', catalog: { id: 'irontree', category: 'armor' } as never, automation: { rules: [] } as never };
    delete (previous.activeArmor as { instanceId?: string }).instanceId;
    const current = structuredClone(previous);
    current.activeArmor = { ...current.activeArmor!, instanceId: 'armor-9', automation: automation as never };
    const merged = withCurrentDefinitions(previous, current);
    expect(merged.activeArmor).toMatchObject({ instanceId: 'armor-9', automation });
    // A row that only the previous sheet holds, or a different one, is not matched.
    current.activeArmor = { ...current.activeArmor!, name: 'Other', catalog: { id: 'other', category: 'armor' } as never };
    expect((withCurrentDefinitions(previous, current).activeArmor as { instanceId?: string }).instanceId).toBeUndefined();
  });

  it('holds the Last Bastion effect\'s mitigation as the effect\'s damage.before rule', () => {
    const converted = JSON.stringify(v2(entry('Last Bastion').automation));
    expect(converted).toContain('"mitigation-bastion"');
    expect(converted).toContain('"damage.before"');
  });
});
