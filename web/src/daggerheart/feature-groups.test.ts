import { describe, expect, it } from 'vitest';
import { characterFeatureGroups } from './feature-groups';
import type { Feature } from './data';
import { legacyFeatureOrigin } from './feature-origin';

/** Rows carry their origin; their source text is reworded to show it is not read. */
const row = (source: string, name: string, extra: Partial<Feature> = {}): Feature =>
  ({ source: `${source} (reworded)`, origin: legacyFeatureOrigin(source), name, text: '', ...extra });

describe('character feature groups', () => {
  it('orders categories stably without changing saved arrays', () => {
    const features: Feature[] = [
      row('Subclass foundation - Test', 'Foundation'),
      row('Class feature - Test', 'Class one'),
      row('Hope feature - Test', 'Hope', { hope: true }),
      row('Class feature - Test', 'Class two'),
      row('Subclass mastery - Test', 'Mastery'),
    ];
    const heritage: Feature[] = [
      row('Transformation - Test', 'Transformation'),
      row('Community - Test', 'Community'),
      row('Ancestry - Test', 'Ancestry'),
    ];
    const saved = [...features, ...heritage];
    expect(characterFeatureGroups(features, heritage).map(g => g.feature.name))
      .toEqual(['Hope', 'Class one', 'Class two', 'Foundation', 'Mastery', 'Ancestry', 'Community', 'Transformation']);
    expect([...features, ...heritage]).toEqual(saved);
  });

  it('keeps explicitly granted features inside their parent', () => {
    const parent: Feature = row('Subclass mastery - Test', 'Elements', { automation: { rules: [], presentation: { groupGrantedFeatures: true, grantsFeatures: ['Fire', 'Earth'] } } });
    const fire: Feature = { ...row('Subclass mastery - Test', 'Fire'), text: 'Fire rules' };
    const earth: Feature = { ...row('Subclass mastery - Test', 'Earth'), text: 'Earth rules' };
    const other: Feature = { ...row('Class feature - Test', 'Fire'), text: 'Different source' };
    expect(characterFeatureGroups([fire, parent, earth, other], []))
      .toEqual([{ feature: other, children: [] }, { feature: parent, children: [fire, earth] }]);
  });
});
