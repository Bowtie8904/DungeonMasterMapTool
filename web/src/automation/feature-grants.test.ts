// Feature grants: `presentation.grantsFeatures` and `presentation.groupGrantedFeatures` drive the feature grouping (sheet, quick
// access, compendium) and the on-load hydration of granted features (updateCharacterAutomation). The host never reads either
// field, so there is no host half beyond the shared validator fixtures.
import { describe, expect, it } from 'vitest';
import { liveCatalogText } from '../test-support/catalog-fixtures';
import type { CompendiumFile } from '../daggerheart/compendium';
import { emptyCharacter, type Feature } from '../daggerheart/data';
import { characterFeatureGroups, grantedFeatures, groupFeatures } from '../daggerheart/feature-groups';
import { updateCharacterAutomation } from '../daggerheart/persist';

const liveClasses: CompendiumFile = JSON.parse(liveCatalogText('classes'));

type Entry = NonNullable<CompendiumFile['entries']>[number];

/** Entries that have a feature granting others. */
const granting = (liveClasses.entries ?? []).filter(entry => (entry.features ?? []).some(f => grantedFeatures(f.automation).names.length));

function sheetFeatures(entry: Entry): Feature[] {
  const source = entry.kind === 'class' ? `Class feature - ${entry.name}` : `Subclass ${entry.stage} - ${entry.name}`;
  return (entry.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '', source }) as Feature);
}

const liveEntry = (id: string) => liveClasses.entries!.find(entry => entry.id === id)!;
const shape = (features: Feature[]) =>
  groupFeatures(features).map(({ feature, children }) => ({ name: feature.name, children: children.map(child => child.name) }));

describe('Feature grants', () => {
  it('finds the granting features of the maintained catalog', () => {
    expect(granting.map(entry => entry.id)).toEqual(expect.arrayContaining(['bard-troubadour-foundation',
      'brawler-martial-artist-foundation']));
    expect(granting.length).toBeGreaterThanOrEqual(5);
  });

  it.each(granting.map(entry => [entry.id!] as const))('groups the granted features of %s under their parent', id => {
    expect(shape(sheetFeatures(liveEntry(id))).some(group => group.children.length) || id === 'brawler-martial-artist-foundation').toBe(true);
  });

  it('holds the grant lists in the presentation of the maintained features', () => {
    const live = (id: string, name: string) => liveEntry(id).features!.find(f => f.name === name)!.automation as object;
    expect(live('druid-warden-of-the-elements-foundation', 'Elemental Incarnation')).toHaveProperty('presentation.groupGrantedFeatures', true);
    expect(live('druid-warden-of-the-elements-specialization', 'Elemental Aura')).toHaveProperty('presentation.grantsFeatures.3', 'Elemental Aura: Air');
    expect(live('brawler-martial-artist-foundation', 'Stance Fighter')).toHaveProperty('presentation.grantsFeatures', ['Focus']);
    expect(live('warrior-call-of-the-slayer-mastery', 'Martial Preparation')).toHaveProperty('rules');
    expect(live('bard-troubadour-foundation', 'Gifted Performer')).toHaveProperty('presentation.groupGrantedFeatures', true);
  });

  it.each([
    ['druid-warden-of-the-elements-foundation', 'Elemental Incarnation', ['Elemental Incarnation: Water', 'Elemental Incarnation: Air']],
    ['druid-warden-of-the-elements-specialization', 'Elemental Aura', ['Elemental Aura: Earth']],
    ['bard-troubadour-foundation', 'Gifted Performer', ['Epic Song', 'Heartbreaking Song']],
  ])('hydrates the features %s grants onto an existing sheet, keeping usage', (id, parent, dropped) => {
    const granted = grantedFeatures(liveEntry(id).features!.find(f => f.name === parent)!.automation).names;
    const hydrate = (file: CompendiumFile) => {
      const c = emptyCharacter('Hero');
      const entry = file.entries!.find(item => item.id === id)!;
      c.className = entry.parent!;
      c.subclass = entry.name.replace(/^[^:]+:\s*/, '');
      c.features = sheetFeatures(entry).filter(f => !dropped.includes(f.name));
      c.features.find(f => f.name === granted[0])!.text = 'Old text';
      c.usage[`feat:${granted[0]}`] = { used: 1, per: 'longRest' };
      updateCharacterAutomation(c, [file]);
      updateCharacterAutomation(c, [file]);
      return c;
    };
    const v2 = hydrate(liveClasses);
    const view = (c: typeof v2) => c.features.map(f => [f.name, f.source, f.text]);
    // Every feature of the entry is back once, with the catalog's source and text (hydrated ones after the kept ones).
    const full = view({ features: sheetFeatures(liveEntry(id)) } as typeof v2);
    expect(view(v2)).toHaveLength(full.length);
    expect(view(v2)).toEqual(expect.arrayContaining(full));
    expect(v2.usage[`feat:${granted[0]}`]).toEqual({ used: 1, per: 'longRest' });
    expect(v2.features.filter(f => granted.includes(f.name))).toHaveLength(granted.length);
    expect(v2.features.find(f => f.name === granted[0])!.text).not.toBe('Old text');
    const groups = (c: typeof v2) => characterFeatureGroups(c.features, []).map(g => [g.feature.name, g.children.map(child => child.name)]);
    expect(groups(v2).some(([, children]) => children.length)).toBe(true);
  });
});
