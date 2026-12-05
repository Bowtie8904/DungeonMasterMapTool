// Feature grants: `presentation.grantsFeatures` and `presentation.groupGrantedFeatures` drive the feature grouping (sheet, quick
// access, compendium) and the on-load hydration of granted features (updateCharacterAutomation). The host never reads either
// field, so there is no host half beyond the shared validator fixtures. The granting entry is the test subclass
// `test-class-granting-path-foundation`.
import { describe, expect, it } from 'vitest';
import { testCatalog, testEntry } from '../test-support/test-catalogs';
import type { CompendiumFile } from '../daggerheart/compendium';
import { emptyCharacter, type Feature } from '../daggerheart/data';
import { characterFeatureGroups, grantedFeatures, groupFeatures } from '../daggerheart/feature-groups';
import { updateCharacterAutomation } from '../daggerheart/persist';

type Entry = NonNullable<CompendiumFile['entries']>[number];

const ID = 'test-class-granting-path-foundation';
const entry = (): Entry => testEntry<Entry>('classes', ID);
const granter = () => entry().features!.find(f => grantedFeatures(f.automation).names.length)!;

function sheetFeatures(item: Entry): Feature[] {
  const source = item.kind === 'class' ? `Class feature - ${item.name}` : `Subclass ${item.stage} - ${item.name}`;
  return (item.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '', source }) as Feature);
}

const shape = (features: Feature[]) =>
  groupFeatures(features).map(({ feature, children }) => ({ name: feature.name, children: children.map(child => child.name) }));

describe('Feature grants', () => {
  it('reads the grant list and the grouping flag from the presentation', () => {
    const { names, group } = grantedFeatures(granter().automation);
    expect(names.length).toBeGreaterThan(1);
    expect(group).toBe(true);
    expect(grantedFeatures(undefined)).toEqual({ names: [], group: false });
  });

  it('groups the granted features under their parent, and only those', () => {
    const { names } = grantedFeatures(granter().automation);
    const groups = shape(sheetFeatures(entry()));
    expect(groups.find(group => group.name === granter().name)!.children).toEqual(names);
    // The granted features are no top-level rows; the other features keep their own rows without children.
    expect(groups.map(group => group.name)).toEqual(entry().features!.map(f => f.name).filter(name => !names.includes(name)));
    expect(groups.filter(group => group.name !== granter().name).every(group => !group.children.length)).toBe(true);
  });

  it('does not group a grant list without the grouping flag', () => {
    const item = entry();
    const parent = item.features!.find(f => f.name === granter().name)!;
    (parent.automation as { presentation: { groupGrantedFeatures?: boolean } }).presentation.groupGrantedFeatures = false;
    expect(shape(sheetFeatures(item)).every(group => !group.children.length)).toBe(true);
  });

  it('hydrates the features a parent grants onto an existing sheet, keeping usage', () => {
    const file = testCatalog('classes');
    const granted = grantedFeatures(granter().automation).names;
    const dropped = granted.slice(1);
    const c = emptyCharacter('Hero');
    c.className = entry().parent!;
    c.subclass = entry().name.replace(/^[^:]+:\s*/, '');
    c.features = sheetFeatures(entry()).filter(f => !dropped.includes(f.name));
    c.features.find(f => f.name === granted[0])!.text = 'Old text';
    c.usage[`feat:${granted[0]}`] = { used: 1, per: 'longRest' };
    updateCharacterAutomation(c, [file]);
    updateCharacterAutomation(c, [file]);
    const view = (features: Feature[]) => features.map(f => [f.name, f.source, f.text]);
    // Every feature of the entry is back once, with the catalog's source and text (hydrated ones after the kept ones).
    const full = view(sheetFeatures(entry()));
    expect(view(c.features)).toHaveLength(full.length);
    expect(view(c.features)).toEqual(expect.arrayContaining(full));
    expect(c.usage[`feat:${granted[0]}`]).toEqual({ used: 1, per: 'longRest' });
    expect(c.features.filter(f => granted.includes(f.name))).toHaveLength(granted.length);
    expect(c.features.find(f => f.name === granted[0])!.text).not.toBe('Old text');
    const groups = characterFeatureGroups(c.features, []).map(g => [g.feature.name, g.children.map(child => child.name)]);
    expect(groups).toContainEqual([granter().name, granted]);
  });
});
