import type { Automation } from '../automation-v2/v1-types';
import { featureOrigin, type FeatureOrigin } from './feature-origin';

type GroupableFeature = {
  name: string;
  source?: string;
  origin?: FeatureOrigin;
  automation?: Automation;
};

type GrantingAutomation = { grantsFeatures?: string[]; groupGrantedFeatures?: boolean; presentation?: { grantsFeatures?: string[]; groupGrantedFeatures?: boolean }; rules?: unknown };

/**
 * The features a feature grants and whether they nest under it. A v2 block (own `rules`) keeps them in `presentation`
 * (task K4); a v1 block keeps them on the automation itself.
 */
export function grantedFeatures(automation: Automation | undefined): { names: string[]; group: boolean } {
  const source = automation as GrantingAutomation | undefined;
  const from = source && Object.hasOwn(source, 'rules') ? source.presentation : source;
  return { names: from?.grantsFeatures ?? [], group: from?.groupGrantedFeatures === true };
}

/** Group only explicitly linked, unambiguous features from the same source. */
export function groupFeatures<T extends GroupableFeature>(features: T[]): Array<{ feature: T; children: T[] }> {
  const claimed = new Set<T>();
  const childrenByParent = new Map<T, T[]>();
  for (const parent of features) {
    if (!grantedFeatures(parent.automation).group) continue;
    const children: T[] = [];
    for (const name of grantedFeatures(parent.automation).names) {
      const matches = features.filter(f => f !== parent && f.name === name && f.source === parent.source);
      const parents = features.filter(f => f.source === parent.source && grantedFeatures(f.automation).group
        && grantedFeatures(f.automation).names.includes(name));
      if (matches.length !== 1 || parents.length !== 1 || claimed.has(matches[0]) || grantedFeatures(matches[0].automation).group) continue;
      claimed.add(matches[0]);
      children.push(matches[0]);
    }

    childrenByParent.set(parent, children);
  }
  return features.filter(f => !claimed.has(f)).map(feature => ({ feature, children: childrenByParent.get(feature) ?? [] }));
}

export function characterFeatureGroups<T extends GroupableFeature & { hope?: boolean }>(features: T[], heritage: T[]): Array<{ feature: T; children: T[] }> {
  // Task TX4: ordered by the rows' origins, never by their shown source text.
  const rank = (f: T) => {
    const kind = featureOrigin(f)?.kind;
    if (f.hope || kind === 'hope') return 0;
    if (kind === 'subclass') return 2;
    if (kind === 'ancestry') return 3;
    if (kind === 'community') return 4;
    if (kind === 'transformation') return 5;
    return 1;
  };
  return [...groupFeatures(features), ...groupFeatures(heritage)]
    .sort((a, b) => rank(a.feature) - rank(b.feature));
}
