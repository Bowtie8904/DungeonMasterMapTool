// A feature granting several features (the Bard's Gifted Performer and its songs): the test subclass "Test Song Class: Song Path"
// grants three songs. A catalog refresh of an existing sheet adds the missing ones and refreshes the stale ones, without
// duplicates or lost usage.
import { describe, expect, it } from 'vitest';
import { testCatalog } from '../test-support/test-catalogs';
import type { CompendiumFile } from './compendium';
import { emptyCharacter } from './data';
import { grantedFeatures } from './feature-groups';
import { updateCharacterAutomation } from './persist';

const catalog: CompendiumFile = testCatalog('classes');
const entries = catalog.entries.filter(e => e.id === 'test-song-class' || e.id?.startsWith('test-song-class-song-path-'));
const performer = entries.flatMap(e => e.features ?? []).find(f => grantedFeatures(f.automation).names.length)!;
const songs = grantedFeatures(performer.automation).names;

function singer() {
  const c = emptyCharacter('Singer');
  c.className = 'Test Song Class';
  c.subclass = 'Song Path';
  c.features = entries.flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '',
    source: e.kind === 'class' ? 'Class feature - Test Song Class' : `Subclass ${e.stage} - Song Path` })));
  return c;
}

describe('granted features on a catalog refresh', () => {
  it('adds the missing granted features and refreshes the stale ones without duplicates or lost usage', () => {
    expect(songs).toHaveLength(3);
    const [first, ...missing] = songs;
    const c = singer();
    c.features = c.features.filter(f => !missing.includes(f.name));
    c.features.find(f => f.name === first)!.text = 'Old combined songs';
    c.usage[`feat:${first}`] = { used: 1, per: 'longRest' };
    updateCharacterAutomation(c, [catalog]);
    updateCharacterAutomation(c, [catalog]);
    expect(c.features.filter(f => songs.includes(f.name)).map(f => f.name).sort()).toEqual([...songs].sort());
    const declared = entries.flatMap(e => e.features ?? []).find(f => f.name === first)!;
    expect(c.features.find(f => f.name === first)!.text).toBe(declared.text);
    expect(c.usage[`feat:${first}`].used).toBe(1);
  });
});
