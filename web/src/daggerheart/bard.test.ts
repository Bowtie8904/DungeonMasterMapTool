import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';
import { emptyCharacter } from './data';
import { updateCharacterAutomation } from './persist';

const catalog: CompendiumFile = JSON.parse(v1CatalogText('classes'));

function bard() {
  const c = emptyCharacter('Bard');
  c.className = 'Bard';
  c.subclass = 'Troubadour';
  c.features = catalog.entries.filter(e => e.id === 'bard' || e.id?.startsWith('bard-troubadour'))
    .flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '',
      source: e.kind === 'class' ? 'Class feature - Bard' : `Subclass ${e.stage} - Troubadour` })));
  return c;
}

describe('Bard automation', () => {
  // v1 song/Rally Die/Heart of a Poet automation retired (task M2); only the catalog refresh remains here.
  it('refreshes existing Gifted Performer sheets with the split songs without duplicate features or lost usage', () => {
    const c = bard();
    c.features = c.features.filter(f => !['Epic Song', 'Heartbreaking Song'].includes(f.name));
    c.features.find(f => f.name === 'Relaxing Song')!.text = 'Old combined songs';
    c.usage['feat:Relaxing Song'] = { used: 1, per: 'longRest' };
    updateCharacterAutomation(c, [catalog]);
    updateCharacterAutomation(c, [catalog]);
    expect(c.features.filter(f => ['Relaxing Song', 'Epic Song', 'Heartbreaking Song'].includes(f.name))).toHaveLength(3);
    expect(c.features.find(f => f.name === 'Relaxing Song')!.text).not.toContain('Old combined');
    expect(c.usage['feat:Relaxing Song'].used).toBe(1);
  });
});
