// Task K4: `grantsFeatures` and `groupGrantedFeatures` become `presentation.grantsFeatures` and
// `presentation.groupGrantedFeatures`. Parity with v1: the feature grouping (sheet, quick access, compendium) and the on-load
// hydration of granted features (updateCharacterAutomation) give the same result from the v1 originals and from the live
// (rewritten) catalog. The host never reads either field, so there is no host half beyond the shared validator fixtures.
import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1Catalog } from '../catalog-fixtures';
import type { CompendiumFile } from '../daggerheart/compendium';
import { emptyCharacter, type Feature } from '../daggerheart/data';
import type { Automation as V1Automation } from '../daggerheart/engine';
import { characterFeatureGroups, grantedFeatures, groupFeatures } from '../daggerheart/feature-groups';
import { updateCharacterAutomation } from '../daggerheart/persist';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import type { Automation } from './schema';

function failure(fn: () => unknown): { path: string; code: string } {
  try { fn(); } catch (error) {
    expect(error).toBeInstanceOf(CatalogValidationError);
    const { path, code } = (error as CatalogValidationError).diagnostics[0];
    return { path, code };
  }
  throw new Error('converted');
}

const v1Classes: CompendiumFile = v1Catalog('classes') as unknown as CompendiumFile;
const liveClasses: CompendiumFile = JSON.parse(liveCatalogText('classes'));

type Entry = NonNullable<CompendiumFile['entries']>[number];

/** Entries that have a feature granting others in the v1 originals. */
const granting = (v1Classes.entries ?? []).filter(entry => (entry.features ?? []).some(f => grantedFeatures(f.automation).names.length));

function sheetFeatures(entry: Entry): Feature[] {
  const source = entry.kind === 'class' ? `Class feature - ${entry.name}` : `Subclass ${entry.stage} - ${entry.name}`;
  return (entry.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '', source }) as Feature);
}

const liveEntry = (id: string) => liveClasses.entries!.find(entry => entry.id === id)!;
const shape = (features: Feature[]) =>
  groupFeatures(features).map(({ feature, children }) => ({ name: feature.name, children: children.map(child => child.name) }));

describe('K4 feature grants', () => {
  it('finds the granting features of the maintained catalog', () => {
    expect(granting.map(entry => entry.id)).toEqual(expect.arrayContaining(['bard-troubadour-foundation',
      'brawler-martial-artist-foundation']));
    expect(granting.length).toBeGreaterThanOrEqual(5);
  });

  it.each(granting.map(entry => [entry.id!] as const))('groups the features of %s as v1 does', id => {
    const v1 = v1Classes.entries!.find(entry => entry.id === id)!;
    expect(shape(sheetFeatures(liveEntry(id)))).toEqual(shape(sheetFeatures(v1)));
    expect(shape(sheetFeatures(v1)).some(group => group.children.length) || id === 'brawler-martial-artist-foundation').toBe(true);
  });

  it('converts the grant lists into presentation and reads them back unchanged', () => {
    for (const entry of granting) for (const feature of entry.features ?? []) {
      const v1 = grantedFeatures(feature.automation);
      if (!v1.names.length && !v1.group) continue;
      const converted = convertV1Automation({ grantsFeatures: v1.names, ...v1.group && { groupGrantedFeatures: true } },
        'classes', '/automation') as unknown as Automation;
      expect(converted.rules).toEqual([]);
      expect(converted.presentation).toEqual({ grantsFeatures: v1.names, ...v1.group && { groupGrantedFeatures: true } });
      expect(grantedFeatures(converted as unknown as V1Automation)).toEqual(v1);
    }
  });

  it('rewrites the features of converting entries and keeps the others on v1', () => {
    const live = (id: string, name: string) => liveEntry(id).features!.find(f => f.name === name)!.automation as object;
    expect(live('druid-warden-of-the-elements-foundation', 'Elemental Incarnation')).toHaveProperty('presentation.groupGrantedFeatures', true);
    expect(live('druid-warden-of-the-elements-specialization', 'Elemental Aura')).toHaveProperty('presentation.grantsFeatures.3', 'Elemental Aura: Air');
    // Stance Fighter and the Earth Dominion keep a mitigation (task L); Martial Preparation is a downtime action (RD1); the
    // Troubadour foundation is held by name (HELD_BACK) until the host has a v2 song test.
    expect(live('brawler-martial-artist-foundation', 'Stance Fighter')).toHaveProperty('grantsFeatures', ['Focus']);
    expect(live('warrior-call-of-the-slayer-mastery', 'Martial Preparation')).toHaveProperty('partyDowntime', true);
    expect(live('bard-troubadour-foundation', 'Gifted Performer')).toHaveProperty('groupGrantedFeatures', true);
  });

  it('rejects what v1 would read differently', () => {
    expect(failure(() => convertV1Automation({ grantsFeatures: ['A', 'A'] }, 'classes', '/automation')).code).toBe('v1-ambiguous');
    expect(failure(() => convertV1Automation({ grantsFeatures: [] }, 'classes', '/automation')).code).toBe('v1-shape');
    expect(failure(() => convertV1Automation({ grantsFeatures: ['A'] }, 'weapons', '/automation')).code).toBe('v1-ambiguous');
    expect(convertV1Automation({ groupGrantedFeatures: false }, 'classes', '/automation')).toEqual({ rules: [] });
  });

  it.each([
    ['druid-warden-of-the-elements-foundation', 'Elemental Incarnation', ['Elemental Incarnation: Water', 'Elemental Incarnation: Air']],
    ['druid-warden-of-the-elements-specialization', 'Elemental Aura', ['Elemental Aura: Earth']],
    ['bard-troubadour-foundation', 'Gifted Performer', ['Epic Song', 'Heartbreaking Song']],
  ])('hydrates the features %s grants onto an existing sheet from v1 and v2 alike, keeping usage', (id, parent, dropped) => {
    const granted = grantedFeatures(v1Classes.entries!.find(entry => entry.id === id)!.features!.find(f => f.name === parent)!.automation).names;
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
    const v1 = hydrate(v1Classes);
    const v2 = hydrate(liveClasses);
    const view = (c: typeof v1) => c.features.map(f => [f.name, f.source, f.text]);
    expect(view(v2)).toEqual(view(v1));
    expect(v2.usage[`feat:${granted[0]}`]).toEqual(v1.usage[`feat:${granted[0]}`]);
    expect(v2.features.filter(f => granted.includes(f.name))).toHaveLength(granted.length);
    expect(v2.features.find(f => f.name === granted[0])!.text).not.toBe('Old text');
    const groups = (c: typeof v1) => characterFeatureGroups(c.features, []).map(g => [g.feature.name, g.children.map(child => child.name)]);
    expect(groups(v2)).toEqual(groups(v1));
  });
});
