// Transformations that swap the character's ancestry (Shapeshifter). Such a transformation is recognised by its data, a v2
// `replaceAncestry` step in one of its features, never by its name; it keeps one ancestry feature of the player's choice.
import type { Automation } from '../automation-v2/schema';
import { featureOrigin, type FeatureOrigin } from './feature-origin';

/** The sheet fields these checks read (a `CharacterSheet`). */
interface TransformedSheet {
  transformation?: string;
  ancestryFeature?: string;
  heritage: Array<{ source?: string; origin?: FeatureOrigin; automation?: Automation }>;
}

/** Whether a source's automation replaces the character's ancestry keeping one feature: a v2 `replaceAncestry` step. */
export function replacesAncestry(automation: Automation | undefined): boolean {
  const v2 = (automation as { rules?: unknown } | undefined)?.rules;
  return Array.isArray(v2) && JSON.stringify(v2).includes('"type":"replaceAncestry"');
}

/** Whether a transformation entry swaps the ancestry, so it keeps one ancestry feature from the start. */
export function keepsOneAncestryFeature(entry: { features?: Array<{ automation?: Automation }> } | undefined): boolean {
  return !!entry?.features?.some(f => replacesAncestry(f.automation));
}

/** {@link keepsOneAncestryFeature} of the transformation named `name` among `transformations` (false for none). */
export function transformationKeepsOneAncestryFeature(
  transformations: ReadonlyArray<{ name: string; features?: Array<{ automation?: Automation }> }>, name: string | undefined): boolean {
  return !!name && keepsOneAncestryFeature(transformations.find(e => e.name === name));
}

/** Whether the sheet's transformation swaps the ancestry (one of its feature rows has a `replaceAncestry` step). */
export function sheetKeepsOneAncestryFeature(c: TransformedSheet): boolean {
  return !!c.transformation && c.heritage.some(f => featureOrigin(f)?.kind === 'transformation' && replacesAncestry(f.automation));
}

/** The sheet's transformation swaps the ancestry, but the ancestry feature it retains is not chosen yet. */
export function awaitsRetainedAncestryFeature(c: TransformedSheet): boolean {
  return sheetKeepsOneAncestryFeature(c) && !c.ancestryFeature;
}
