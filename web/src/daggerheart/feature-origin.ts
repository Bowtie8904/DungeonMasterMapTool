// Task TX4: where a class or heritage feature row comes from, as data (`Feature.origin`, mirrored by FeatureOrigins.java). The row's
// shown `source` text is never read to decide anything: `legacyFeatureOrigin` reads it only for rows stored before task TX4, when a
// sheet is loaded (`normalizeSheet`, the host's sheet hydration) and by the data migration (`npm run automation:migrate-data`).

export type SubclassStage = 'foundation' | 'specialization' | 'mastery';

export interface FeatureOrigin {
  kind: 'class' | 'hope' | 'subclass' | 'ancestry' | 'community' | 'transformation' | 'creation' | 'multiclass';
  /**
   * The entry the row comes from: the class (a Hope feature's class, when known), the subclass (its short name), ancestry, community,
   * transformation or creation entry; a multiclass row's class.
   */
  name?: string;
  /** A subclass row's card, and a multiclass subclass row's. */
  stage?: SubclassStage;
  /** An ancestry feature's place on its ancestry card; absent on the ancestry's own row. */
  slot?: 'first' | 'second';
  /** A multiclass row of the subclass (its short name); absent on the multiclass class feature. */
  subclass?: string;
}

const STAGES = 'foundation|specialization|mastery';

/**
 * Legacy read (stored sheets from before task TX4 only): the origin a row's `source` text named in the wording the app wrote then, or
 * undefined for any other source (a hand-written one).
 */
export function legacyFeatureOrigin(source: unknown): FeatureOrigin | undefined {
  if (typeof source !== 'string') return undefined;
  if (source === 'Hope feature') return { kind: 'hope' };
  let match = /^Multiclass (.+?) - class feature$/.exec(source);
  if (match) return { kind: 'multiclass', name: match[1] };
  match = new RegExp(`^Multiclass (.+?) - (.+) (${STAGES})$`).exec(source);
  if (match) return { kind: 'multiclass', name: match[1], subclass: match[2], stage: match[3] as SubclassStage };
  // The testing builder's wording of a multiclass subclass row.
  match = new RegExp(`^Multiclass (.+) (${STAGES}) - (.+)$`).exec(source);
  if (match) return { kind: 'multiclass', name: match[1], subclass: match[3], stage: match[2] as SubclassStage };
  match = new RegExp(`^Subclass (${STAGES}) - (.+)$`).exec(source);
  if (match) return { kind: 'subclass', name: match[2], stage: match[1] as SubclassStage };
  match = /^Ancestry - (.+?)(?: \((first|second)\))?$/.exec(source);
  if (match) return { kind: 'ancestry', name: match[1], ...match[2] && { slot: match[2] as 'first' | 'second' } };
  match = /^(Class feature|Community|Transformation|Creation) - (.+)$/.exec(source);
  if (match) return { kind: ({ 'Class feature': 'class', Community: 'community', Transformation: 'transformation', Creation: 'creation' } as const)[match[1] as 'Class feature'], name: match[2] };
  return undefined;
}

/**
 * The origin of a row: its `origin`, or for a row stored before task TX4 (none yet; a load gives it one) the one its stored source
 * text names (legacy read).
 */
export function featureOrigin(row: { origin?: FeatureOrigin; source?: unknown }): FeatureOrigin | undefined {
  return row.origin ?? legacyFeatureOrigin(row.source);
}

/** Legacy read: gives each row of `rows` without an origin the one its stored `source` names (in place); returns how many it gave. */
export function fillLegacyOrigins(rows: unknown): number {
  let filled = 0;
  for (const row of Array.isArray(rows) ? rows : []) {
    if (!row || typeof row !== 'object' || Array.isArray(row) || (row as { origin?: unknown }).origin !== undefined) continue;
    const origin = legacyFeatureOrigin((row as { source?: unknown }).source);
    if (origin) { (row as { origin?: FeatureOrigin }).origin = origin; filled++; }
  }
  return filled;
}
