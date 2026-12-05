// Reactive armor effects: host-applied watch rules on the armor that apply an effect while (half of / all) the Armor Slots are
// marked, or once when the track becomes full. The host half is K5HostTest.
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { testEntry } from '../test-support/test-catalogs';
import { isHostWatch, watchRuns, withCurrentDefinitions } from '../daggerheart/automation/lifecycle';
import type { Automation } from './schema';

type Entry = { id: string; name: string; feature?: { name: string }; automation?: Automation };
// One armor per watch shape: an effect held while half of the Armor Slots are marked (enter / exit on the same condition), and one
// applied once when the track becomes full and removed when the armor goes (its effect carries a damage.before rule).
const HELD = 'test-armor-held-watch';
const ONCE = 'test-armor-full-once-watch';
const entry = (id: string): Entry => testEntry<Entry>('armor', id);
const v2 = (automation: unknown): Automation => structuredClone(automation) as Automation;

describe('Reactive armor effects (host-applied watch rules)', () => {
  it.each([HELD, ONCE])('reads every watch rule of %s as host-applied', id => {
    const rules = v2(entry(id).automation).rules;
    expect(rules.map(rule => [rule.trigger.type, (rule.trigger as { edge?: string }).edge])).toEqual([['watch', 'enter'], ['watch', 'exit']]);
    expect(rules.every(isHostWatch)).toBe(true);
  });

  it('leaves every rule to the host: the browser producer runs none', () => {
    for (const id of [HELD, ONCE]) {
      const c: CharacterSheet = mockCharacter();
      c.activeArmor = { ...c.activeArmor!, automation: v2(entry(id).automation) as never, catalog: { id: 'a', category: 'armor' } as never };
      syncAutomationState(c);
      const full = structuredClone(c);
      full.armorTrack.on = full.armorTrack.slots;
      expect(watchRuns(c, full).runs, id).toEqual([]);
    }
  });

  it('reads a stored row without an instanceId as the same source as the current row (no enter on the first save after an upgrade)', () => {
    const automation = v2(entry(HELD).automation);
    const base = mockCharacter();
    const previous = structuredClone(base);
    previous.activeArmor = { ...base.activeArmor!, name: 'Test Old Armor', catalog: { id: 'test-old-armor', category: 'armor' } as never, automation: { rules: [] } as never };
    delete (previous.activeArmor as { instanceId?: string }).instanceId;
    const current = structuredClone(previous);
    current.activeArmor = { ...current.activeArmor!, instanceId: 'armor-9', automation: automation as never };
    const merged = withCurrentDefinitions(previous, current);
    expect(merged.activeArmor).toMatchObject({ instanceId: 'armor-9', automation });
    // A row that only the previous sheet holds, or a different one, is not matched.
    current.activeArmor = { ...current.activeArmor!, name: 'Other', catalog: { id: 'other', category: 'armor' } as never };
    expect((withCurrentDefinitions(previous, current).activeArmor as { instanceId?: string }).instanceId).toBeUndefined();
  });
});
