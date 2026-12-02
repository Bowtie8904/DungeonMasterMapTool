// Task N2: v1/v2 parity of group caps (groupMax) on the Summoner's real circle pools: v1 syncResources clamping and
// resourceGroupRoom against v2's re-clamping (materializeSharedPools) and its runtime capacity, from the real catalog.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { runRule } from '../automation-v2/runtime';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { resourceDefinitions, resourceGroupRoom, runActionDetailed, syncResources, type Automation } from './engine';

interface Feature { name: string; automation?: Automation }
const classes = JSON.parse(readFileSync(fileURLToPath(new URL('../../../dmmap-daggerheart/classes.json', import.meta.url)), 'utf8')) as
  { entries: Array<{ id: string; features?: Feature[] }> };
const feature = (entry: string, name: string): Feature => classes.entries.find(item => item.id === entry)!.features!.find(item => item.name === name)!;

/** The real circle declarations of Summon Entity (its summon action is task J's) and the real Grim Harvest gain. */
const CIRCLES: Automation = { resources: feature('summoner', 'Summon Entity').automation!.resources };
const HARVEST: Automation = feature('summoner-necromancy-foundation', 'Grim Harvest').automation!;
const CIRCLE = (n: number) => `summoner-circle-${n}`;

const converted = (automation: Automation): Automation => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'classes',
  entries: [{ id: 'x', name: 'X', automation }] }).entries[0].automation as unknown as Automation;

function sheet(version: 1 | 2, level: number, values: Record<string, number>): CharacterSheet {
  const c = emptyCharacter('Summoner');
  c.level = level;
  c.features = [{ source: 'Class', name: 'Summon Entity', text: '', automation: version === 1 ? structuredClone(CIRCLES) : converted(CIRCLES) },
    { source: 'Subclass', name: 'Grim Harvest', text: '', automation: version === 1 ? structuredClone(HARVEST) : converted(HARVEST) }];
  c.resources = { ...values };
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

describe('N2 group caps match v1 on the Summoner circles', () => {
  it.each([
    [3, { [CIRCLE(1)]: 2, [CIRCLE(2)]: 2, [CIRCLE(3)]: 1 }],
    [2, { [CIRCLE(1)]: 3, [CIRCLE(2)]: 0, [CIRCLE(3)]: 0, [CIRCLE(4)]: 1 }],
    [5, { [CIRCLE(1)]: 1, [CIRCLE(2)]: 1 }],
    [1, { [CIRCLE(2)]: 4, [CIRCLE(4)]: 1 }],
  ])('re-clamps stored circles like v1 syncResources at level %i', (level, values) => {
    const v1 = sheet(1, level, values);
    const v2 = sheet(2, level, values);
    syncResources(v1);
    syncResources(v2);
    expect(v2.resources).toEqual(v1.resources);
  });

  it.each([
    [3, { [CIRCLE(1)]: 1, [CIRCLE(2)]: 1 }],
    [3, { [CIRCLE(1)]: 3, [CIRCLE(2)]: 0 }],
    // Over the group maximum without a sync: v1's gain lowers the value to its room.
    [3, { [CIRCLE(1)]: 3, [CIRCLE(2)]: 2, [CIRCLE(3)]: 0, [CIRCLE(4)]: 0 }],
  ])('gains a circle within resourceGroupRoom like v1 (level %i)', async (level, values) => {
    const v1 = sheet(1, level, values);
    const definition = resourceDefinitions(v1).find(item => item.id === CIRCLE(2))!;
    const room = resourceGroupRoom(v1, definition);
    runActionDetailed(v1, 'feat:Grim Harvest', HARVEST, HARVEST.actions![0], 'Grim Harvest', () => 1);
    const v2 = sheet(2, level, values);
    const sources = sheetSources(v2).sources;
    const harvest = sources.find(item => item.name === 'Grim Harvest')!;
    const result = await runRule(sheetContext(v2, { sources }), harvest, harvest.automation.rules.find(rule => rule.trigger.type === 'action')!.id);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.pools?.[CIRCLE(2)]).toBe(v1.resources![CIRCLE(2)]);
    expect(v1.resources![CIRCLE(2)]).toBe(Math.min(room, values[CIRCLE(2)] + 1));
  });
});
