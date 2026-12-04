// Task TX2b/TX3a: every player-visible text of a rule is explicit data (`requiredRuleTexts` in validate.ts says which). This
// module writes a rule's missing required texts with exactly what the app showed for them before the texts became required (the
// old code defaults), as literal text: the converter (`convert-v1`, through `loadCatalogSources`), the one-time data migration and
// every place that builds rules at runtime call it, so no reader needs a default any more.

import { isObject } from './diagnostics';
import { isPassiveRollModifier, missingRuleTexts, type RequiredText } from './validate';
import type { Automation, Rule } from './schema';

/**
 * The names a source's rules were shown with: the source's own name (an entry, feature, spell, effect or companion option) and,
 * for class, subclass and heritage features, the origin the sheet prefixes report titles and applied labels with (the class,
 * subclass, ancestry, community or transformation name; `featureRollOrigin`).
 */
export interface TextNames {
  source: string;
  origin?: string;
  /** The name a passive roll modifier's breakdown line used (a weapon with a feature: "<weapon> - <feature>"); default `source`. */
  passive?: string;
  /**
   * An effect with `bindings` (task I7/Z3): its name and its rules' labels are templates filled when it is applied
   * (`fillBoundTexts`), so a default that repeats them names them as `{source}` and `{label}`, filled when shown.
   */
  bound?: boolean;
}

/**
 * "<origin> - <source> - <action>" without repeats: a part equal to the one before it is dropped, and one that extends the one before
 * it (`<previous> (`, `<previous>:`, `<previous> - `) replaces it. The generated report title and applied label of v1.
 */
export function sourceActionLabel(origin: string | undefined, source: string, action: string): string {
  const parts: string[] = [];
  for (const name of [origin, source, action]
    .filter((name): name is string => !!name?.trim())
    .map((name) => name.trim())) {
    const previous = parts[parts.length - 1];
    if (previous === name) continue;
    if (previous && [' (', ':', ' - '].some(suffix => name.startsWith(previous + suffix))) {
      parts[parts.length - 1] = name;
    } else {
      parts.push(name);
    }
  }
  return parts.join(' - ');
}

/**
 * A rule's required text as data (`label` or a `texts` field). Validation guarantees it on every catalog and stored rule, and
 * rules built at runtime set it too; a rule without it is a programming error, never shown with a default.
 */
export function ruleText(rule: Pick<Rule, 'id' | 'label' | 'texts'>, field: RequiredText): string {
  const value = field === 'label' ? rule.label : rule.texts?.[field];
  if (typeof value !== 'string' || !value.trim())
    throw new Error(`Rule "${rule.id}" has no ${field === 'label' ? 'label' : `texts.${field}`}`);
  return value;
}

/** Categories whose sources the sheet lists as class, subclass or heritage features, with the entry as their origin. */
const ORIGIN_CATEGORIES: ReadonlySet<string> = new Set(['classes', 'ancestries', 'communities', 'transformations']);

/**
 * The names a catalog source is shown with (`TextNames`): `entry` is the catalog entry, `source` the entry itself or one of its
 * features or spells. A class's features take the class name as origin, a subclass card's the subclass name without its class
 * (`shortSubclass`: "Executioners Guild"), heritage and transformation features their entry's name; an entry's own automation
 * names itself (the origin repeats the source, which the label drops).
 */
export function catalogTextNames(category: string | undefined, entry: Record<string, unknown>, source: Record<string, unknown>): TextNames {
  const name = typeof source.name === 'string' ? source.name : '';
  const entryName = typeof entry.name === 'string' ? entry.name : '';
  const origin = category !== undefined && ORIGIN_CATEGORIES.has(category) && entryName
    ? entry.kind === 'subclass' ? entryName.replace(/^[^:]+:\s*/, '') : entryName : undefined;
  // A weapon's passive roll modifiers were labelled with its feature too (`namedSources`).
  const feature = isObject(source.feature) && typeof source.feature.name === 'string' ? source.feature.name : undefined;
  return { source: name, ...origin && { origin }, ...category === 'weapons' && feature && { passive: `${name} - ${feature}` } };
}

/** A literal shown as is by `formatText`: braces doubled. */
export const literalText = (text: string) => text.replace(/\{/g, '{{').replace(/\}/g, '}}');
const literal = literalText;

/** The button of an action that rolls with the character's highest trait: the trait and its value, filled when shown. */
export const HIGHEST_TRAIT_BUTTON = 'Attack {traitValue} ({trait})';

/**
 * What the app showed for a rule's required `field` while it was unset (the pre-TX2b default), as `texts` data; `reportTitle` is
 * the automation's entry-level `texts.reportTitle`, which a rule without its own took. Without a source name (a conversion that
 * names no source: test fixtures) the source is named by its `{source}` placeholder, a label cannot be written, and undefined is
 * returned for what depends on a missing label.
 */
export function defaultRuleText(rule: Rule, field: RequiredText, names: TextNames, reportTitle?: string): string | undefined {
  const anonymous = !names.source.trim();
  // The label itself is a literal (never formatted); every texts field is a template.
  // A damage.after rule's label showed only in its "<source>: <label> was not applied" line, which named the rule ID without one.
  if (field === 'label') return rule.trigger.type === 'event' && rule.trigger.event === 'damage.after' ? rule.id
    : anonymous ? undefined : names.source;
  const label = rule.label ?? (anonymous ? undefined : names.source);
  // A bound name or label is shown filled: repeat it as its placeholder (equal templates fill equally).
  const sourceText = names.bound || anonymous ? '{source}' : literal(names.source);
  if (field === 'name') return sourceText;
  if (field === 'applied' && isPassiveRollModifier(rule)) return names.passive !== undefined ? literal(names.passive) : sourceText;
  if (label === undefined) return undefined;
  const labelText = names.bound ? label === names.source ? '{source}' : '{label}' : literal(label);
  const generated = () => names.bound
    ? sourceActionLabel(undefined, names.source, label) === label ? labelText : `${sourceText} - ${labelText}`
    : anonymous ? `{source} - ${labelText}` : literal(sourceActionLabel(names.origin, names.source, label));
  switch (field) {
    case 'button':
      return rule.steps.some(step => step.type === 'requestRoll' && step.trait === 'highest') ? HIGHEST_TRAIT_BUTTON : labelText;
    case 'chatButton': case 'roll': case 'option':
      return labelText;
    case 'reportTitle':
      // A claim's report was titled by its label alone (an entry-level title never reached it).
      if (rule.trigger.type === 'claim') return labelText;
      return reportTitle ?? generated();
    case 'applied':
      return generated();
  }
}

/** Sets every missing required text of `rule` (`missingRuleTexts`) it can to its pre-TX2b default. Returns the fields it set. */
export function fillRuleTexts(rule: Rule, names: TextNames, reportTitle?: string): RequiredText[] {
  const missing = missingRuleTexts(rule);
  // The label first: the other defaults read it.
  const set: RequiredText[] = [];
  for (const field of missing) {
    const text = defaultRuleText(rule, field, names, reportTitle);
    if (text === undefined) continue;
    if (field === 'label') rule.label = text;
    else rule.texts = { ...rule.texts, [field]: text };
    set.push(field);
  }
  return set;
}

/**
 * Fills the missing required texts of every rule of `automation` (`fillRuleTexts`) in place, and of the automations nested in its
 * steps (an applied effect's own automation and its features', a companion option's), each with its own name (an effect, feature
 * or option runs as a source of that name, without an origin). Returns the number of fields set.
 */
export function fillAutomationTexts(automation: Automation, names: TextNames): number {
  let count = 0;
  // An entry-level reportTitle (a converted v1 entry's default for its actions) titles each reporting rule that sets none; the
  // runtime reads only the rule's own (task TX2b).
  const reportTitle = typeof automation.texts?.reportTitle === 'string' && automation.texts.reportTitle.trim() ? automation.texts.reportTitle : undefined;
  for (const rule of automation.rules ?? []) {
    if (!isObject(rule)) continue;
    count += fillRuleTexts(rule, names, reportTitle).length;
    count += fillNested(rule.steps, names.source);
  }
  return count;
}

/**
 * Fills the missing required texts of an effect's own automation (named by the effect, `{source}`/`{label}` placeholders for an
 * effect with bindings) and of its features' (named by each feature): the texts of an effect a generator builds (a stored instance's
 * conversion, the help effect, a dice pool's die). Returns the number of fields set.
 */
export function fillEffectTexts(effect: object): number {
  return fillNested([effect], '');
}

function fillNested(value: unknown, outer: string): number {
  if (Array.isArray(value)) return value.reduce<number>((sum, item) => sum + fillNested(item, outer), 0);
  if (!isObject(value)) return 0;
  let count = 0;
  for (const [key, child] of Object.entries(value)) {
    if (key === 'automation' && isObject(child) && Array.isArray(child.rules))
      // An attachment's automation runs as the weapon or armor it is attached to; anything else is named by its holder.
      count += fillAutomationTexts(child as unknown as Automation, { source: typeof value.name === 'string' ? value.name : outer,
        ...value.bindings !== undefined && { bound: true } });
    else count += fillNested(child, outer);
  }
  return count;
}
