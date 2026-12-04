// Task TX2b/TX3a: every player-visible text of a rule is explicit data (`requiredRuleTexts` in validate.ts says which). This
// module writes a rule's missing required texts with exactly what the app showed for them before the texts became required (the
// old code defaults), as literal text: the converter (`convert-v1`, through `loadCatalogSources`), the one-time data migration and
// every place that builds rules at runtime call it, so no reader needs a default any more.

import { isObject } from './diagnostics';
import { isPassiveRollModifier, missingRuleTexts, missingStepTexts, type RequiredStepText, type RequiredText } from './validate';
import type { Automation, CompanionText, CompanionTexts, DeathMoveText, DeathMoveTexts, Rule, Step } from './schema';
import { sharedText } from '../daggerheart/text-catalog';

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

/**
 * Task TX3b: a step's required text (`requiredStepTexts`): validation guarantees it on every catalog and stored step, so a step
 * without it is a programming error, never shown with a default.
 */
export function stepText(step: Step, field: 'unavailable' | 'label' | 'confirm'): string {
  const value = (step as Record<string, unknown>)[field];
  if (typeof value !== 'string' || !value.trim()) throw new Error(`A ${step.type} step has no ${field}`);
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

/**
 * Task TX3b: the label the host gave the Combo Dice of a combo option before the label became the rule's `texts.combo`; the
 * converter and the data migration write it into rules that lack one (a generator default, never read at runtime).
 */
const PRE_TX3B_COMBO_LABEL = 'Combo Strike rolls';

/**
 * Task TX3c: what the host and the death-move dialog showed for a death-move declaration's texts before they became data, by kind
 * (each kind is declared by one maintained entry); the converter writes them into declarations that lack them (a generator
 * default, never read at runtime). Every text is a template: `{amount}` (HP cleared, recovery budget), `{narrative}`, `{actor}`,
 * `{caster}`, `{before}`/`{after}` (permanent HP) and `{recovery}` (the applied recovery line).
 */
const PRE_TX3C_DEATH_MOVE_TEXTS: Partial<Record<string, DeathMoveTexts>> = {
  hopeSpend: {
    field: 'Optional Hope spend (Blessed)',
    wrongMove: 'Blessed only applies to Risk It All.',
    notEnough: 'Not enough Hope for Blessed.',
  },
  mask: {
    field: 'Spend one Mask token (+1 Hope)',
    confirm: 'I confirm I am wearing the mask',
    confirmMissing: 'Confirm you are wearing the mask before spending a token.',
    blocked: 'No Mask tokens.',
  },
  undying: {
    title: 'Won\'t Stay Dead',
    confirm: 'Confirm Won\'t Stay Dead',
    description: 'Permanently mark one HP ({before} → {after}). This HP can never be healed or cleared by rest. If this is your last nonpermanent HP, you cannot recover. Confirm with your GM.',
    result: 'Won\'t Stay Dead: permanently marked 1 HP to succeed. Clear {amount} HP and/or Stress using Apply recovery.',
    resultLast: 'Permanently marked the last HP: cross through the veil of death.',
    applied: 'Won\'t Stay Dead; {recovery}',
    unavailable: 'Won\'t Stay Dead is not available for this roll.',
  },
  spectral: {
    title: 'Spectral Form',
    description: 'Clear 1 HP and enter Spectral Form: physical resistance and movement through walls and closed doors. Clearing further HP ends the form. Reaching full HP ends it and prevents choosing it for that trigger. Repositioning inside solid objects is GM-controlled.',
    result: 'Cleared 1 HP and became spectral. Physical resistance and passage through walls/doors are active. Further HP healing or marking the last HP ends this form; choose a different death move at last HP. The GM handles shunting from inside solid objects.',
    blocked: 'Choose a different death move after Spectral Form ends at your last HP.',
    effectName: 'Spectral Form',
    effectText: 'Resistance to physical damage; pass through objects. Ends when you clear more HP or mark your last HP. If inside an object when it ends, the GM must move you to the nearest open space.',
    ended: '{actor}: Spectral Form ended. If inside a solid object, the GM must reposition the token to the nearest open space.',
  },
  egg: {
    title: 'Break Cathartoid Egg',
    description: 'Consume one Cathartoid Egg and record your narrative transformation. This does not heal HP or change your build. Agree the transformation with your GM.',
    narrative: 'Cathartoid Egg: returned as an ancient black-winged avian, retaining memories, now desiring to reside in the Sanctum Mortalis.',
    result: '{narrative} One egg consumed; resolve the new form with the GM. No build or HP changes applied.',
    blocked: 'No Cathartoid Egg remains.',
  },
  battleHardened: {
    title: 'Battle-Hardened',
    description: 'Spend 1 Hope to prevent death and clear 1 HP. Requires the active card and an unused long-rest use.',
    result: 'Spent 1 Hope and cleared {amount} HP instead of a death move (once per long rest).',
  },
  unbreakable: {
    title: 'Unbreakable',
    description: 'Prevent death, recover a host-rolled d6 HP and move Unbreakable to your vault.',
    result: 'Cleared {amount} HP instead of a death move; moved Unbreakable to the vault.',
    contribution: 'Unbreakable',
    blocked: 'Unbreakable must be in the active loadout.',
  },
  lifeWard: {
    consumed: '{actor}: Life Ward from {caster} consumed; cleared {amount} HP instead of a death move.',
    consumedNone: '{actor}: Life Ward from {caster} consumed; cleared {amount} HP; all HP remain permanently marked.',
    restEnded: '{actor}: long rest ended all Life Wards cast by this character.',
  },
};

/**
 * Task TX3c: what the sheet and host showed for a companion declaration's texts before they became data (a generator default,
 * never read at runtime): the attack row's feature, and the command text of a companion roll's source.
 */
const PRE_TX3C_COMPANION_TEXTS: CompanionTexts = {
  weaponFeature: 'Companion',
  weaponText: 'Commands use your Spellcast trait. Attacks inherit your applicable benefits, including Ranger\'s Focus.',
  command: 'Command with a Spellcast Roll. Spend Hope to add an applicable companion Experience. Attacks use the owner\'s Proficiency and applicable benefits, including Ranger\'s Focus. A successful Hope command grants advantage only if the next action builds on the success.',
};

/** Task TX3c: the damage dialog's companion confirmation before it was data (a generator default, never read at runtime). */
const PRE_TX3C_INTERCEPT_CONFIRM = 'Confirm this is attack damage and you are within Close range of your available companion. They take the damage instead, using the selected Stress or Armored option.';

/** Task TX3c: a companion declaration's required text (`COMPANION_TEXTS`); validation guarantees it, so a missing one throws. */
export function companionText(step: { texts?: CompanionTexts }, field: CompanionText): string {
  const value = step.texts?.[field];
  if (typeof value !== 'string' || !value.trim()) throw new Error(`A companion declaration has no texts.${field}`);
  return value;
}

/** Task TX3c: a death-move declaration's required text (`DEATH_MOVE_TEXTS`); validation guarantees it, so a missing one throws. */
export function deathMoveText(step: Extract<Step, { type: 'deathMove' }>, field: DeathMoveText): string {
  const value = step.texts?.[field];
  if (typeof value !== 'string' || !value.trim()) throw new Error(`A ${step.kind ?? 'deathMove'} death move has no texts.${field}`);
  return value;
}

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
  // Task TX3b: the host labelled a doubled damage roll's doubling entry with the doubling feature's name (v1 matched it by that
  // name), and the Combo Dice it rolled for a combo option with a fixed label.
  if (field === 'doubled') return sourceText;
  if (field === 'combo') return PRE_TX3B_COMBO_LABEL;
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
    count += fillStepTexts(rule.steps, names);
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

/**
 * Task TX3b: what the app showed for a step's required text (`requiredStepTexts`) while it was unset: the shared phrase (filled
 * with the source's name as a literal, or its `{source}` placeholder when the name is a template or unknown), the source's name
 * (the same way) for a damage rules label, the pool ID for a bound pool. Fields the app formats (`repostRoll`/`summonEntities`
 * reasons, `damageRules` labels) are written as templates; the others are shown as is. The host's `RuleTexts.defaultStepText`
 * writes the same (shared fixture `required-text-defaults.json`).
 */
export function defaultStepText(step: Step, names: TextNames, field?: RequiredStepText): string | undefined {
  const anonymous = !names.source.trim();
  const source = names.bound || anonymous ? '{source}' : literal(names.source);
  switch (step.type) {
    // Task TX3c: what the host and the death-move dialog showed for the declaration of each kind (one entry declares each).
    case 'deathMove':
      return step.kind !== undefined && field?.startsWith('texts.')
        ? PRE_TX3C_DEATH_MOVE_TEXTS[step.kind]?.[field.slice('texts.'.length) as DeathMoveText] : undefined;
    // Task TX3c: what the sheet showed for the companion's attack row and command (one entry declares a companion).
    // Task TX3c: the confirmation the damage dialog asked before the companion took the hit.
    case 'companionIntercept': return PRE_TX3C_INTERCEPT_CONFIRM;
    case 'companion':
      return field?.startsWith('texts.') ? PRE_TX3C_COMPANION_TEXTS[field.slice('texts.'.length) as CompanionText] : undefined;
    case 'requestAmount': return sharedText('blocked.notEnoughAvailable', { prompt: step.prompt });
    case 'repostRoll': return sharedText('blocked.noDiceToRemove', { source: '\u0000' }).replace(/[{}]/g, m => m + m).replace('\u0000', source);
    case 'requestChatRoll': return sharedText('blocked.notEnoughDice');
    case 'summonEntities': return literal(sharedText('blocked.entityLimit'));
    // A damage rules label is a template (`{source}` filled when shown), so a bound or unnamed source is named by its placeholder.
    case 'damageRules': return source;
    case 'bindPool': return step.pool;
    default: return undefined;
  }
}

/**
 * Sets every missing required text of the steps in `value` (a rule's steps, walked into branches, loops and options but not into
 * nested automations, which `fillNested` names by their own holder) to its pre-TX3b default. Returns the number of fields set.
 */
export function fillStepTexts(value: unknown, names: TextNames): number {
  if (Array.isArray(value)) return value.reduce<number>((sum, item) => sum + fillStepTexts(item, names), 0);
  if (!isObject(value)) return 0;
  let count = 0;
  if (typeof value.type === 'string') for (const field of missingStepTexts(value as unknown as Step)) {
    const text = defaultStepText(value as unknown as Step, names, field);
    if (text === undefined) continue;
    if (field.startsWith('texts.')) value.texts = { ...isObject(value.texts) ? value.texts : {}, [field.slice('texts.'.length)]: text };
    else value[field] = text;
    count++;
  }
  for (const [key, child] of Object.entries(value)) if (key !== 'automation') count += fillStepTexts(child, names);
  return count;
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
