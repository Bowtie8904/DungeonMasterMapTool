import { v1CatalogText } from '../catalog-fixtures';
// Task N2: group caps (groupMax) on the Summoner's real circle pools: v2's re-clamping (materializeSharedPools) and its runtime
// capacity, from the real catalog, against the values v1 syncResources / resourceGroupRoom produced (v1 retired, task M2).
import { describe, expect, it } from 'vitest';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { runRule } from '../automation-v2/runtime';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncResources } from './engine';
import type { Automation } from '../automation-v2/v1-types';

interface Feature { name: string; automation?: Automation }
const classes = JSON.parse(v1CatalogText('classes')) as
  { entries: Array<{ id: string; features?: Feature[] }> };
const feature = (entry: string, name: string): Feature => classes.entries.find(item => item.id === entry)!.features!.find(item => item.name === name)!;

/** The real circle declarations of Summon Entity (its summon action is task J's) and the real Grim Harvest gain. */
const CIRCLES: Automation = { resources: feature('summoner', 'Summon Entity').automation!.resources };
const HARVEST: Automation = feature('summoner-necromancy-foundation', 'Grim Harvest').automation!;
const CIRCLE = (n: number) => `summoner-circle-${n}`;

const converted = (automation: Automation): Automation => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'classes',
  entries: [{ id: 'x', name: 'X', automation }] }).entries[0].automation as unknown as Automation;

function sheet(level: number, values: Record<string, number>): CharacterSheet {
  const c = emptyCharacter('Summoner');
  c.level = level;
  c.features = [{ source: 'Class', name: 'Summon Entity', text: '', automation: converted(CIRCLES) },
    { source: 'Subclass', name: 'Grim Harvest', text: '', automation: converted(HARVEST) }];
  c.resources = { ...values };
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

describe('N2 group caps match v1 on the Summoner circles', () => {
  const C = (one: number, two: number, three: number, four: number) =>
    ({ [CIRCLE(1)]: one, [CIRCLE(2)]: two, [CIRCLE(3)]: three, [CIRCLE(4)]: four });
  it.each([
    [3, { [CIRCLE(1)]: 2, [CIRCLE(2)]: 2, [CIRCLE(3)]: 1 }, C(2, 1, 0, 0)],
    [2, { [CIRCLE(1)]: 3, [CIRCLE(2)]: 0, [CIRCLE(3)]: 0, [CIRCLE(4)]: 1 }, C(2, 0, 0, 0)],
    [5, { [CIRCLE(1)]: 1, [CIRCLE(2)]: 1 }, C(1, 1, 0, 0)],
    [1, { [CIRCLE(2)]: 4, [CIRCLE(4)]: 1 }, C(0, 1, 0, 0)],
  ])('re-clamps stored circles like v1 syncResources at level %i', (level, values, expected) => {
    const v2 = sheet(level, values);
    syncResources(v2);
    expect(v2.resources).toEqual(expected);
  });

  it.each([
    [3, { [CIRCLE(1)]: 1, [CIRCLE(2)]: 1 }, 2],
    [3, { [CIRCLE(1)]: 3, [CIRCLE(2)]: 0 }, 0],
    // Over the group maximum without a sync: v1's gain lowered the value to its room.
    [3, { [CIRCLE(1)]: 3, [CIRCLE(2)]: 2, [CIRCLE(3)]: 0, [CIRCLE(4)]: 0 }, 0],
  ])('gains a circle within resourceGroupRoom like v1 (level %i)', async (level, values, expected) => {
    const v2 = sheet(level, values);
    const sources = sheetSources(v2).sources;
    const harvest = sources.find(item => item.name === 'Grim Harvest')!;
    const result = await runRule(sheetContext(v2, { sources }), harvest, harvest.automation.rules.find(rule => rule.trigger.type === 'action')!.id);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.pools?.[CIRCLE(2)]).toBe(expected);
  });
});
