// The shapes of the entry editor's descriptors (docs/CATALOG_EDITOR.md, "Step descriptions"). The words themselves live
// in descriptors.ts; this module only says what a descriptor holds.

import type { Category, TriggerEvent } from '../automation/schema';

/**
 * How the editor shows and edits a field. One kind per editor control:
 * - `number`: a number source (a fixed number, "based on…", or an expert formula); `whole` and `decimal` are fixed numbers only;
 * - `dice`: a dice picker (count, sides, optional bonus);
 * - `resource`: a resource picker (Hope, Stress, HP, Armor, gold, or a resource of this entry);
 * - `choice`: a dropdown with plain labels (`options`);
 * - `toggle`: an on/off switch (a `true`-only flag is on when present);
 * - `condition`: an "Only if…" condition (yes, no, or a formula);
 * - `formula`: an expert formula only (who is targeted, which roll, which list);
 * - `text`: a player-visible text that may hold `{placeholders}`; `name` is a short player-visible name;
 * - `id`: an internal name that links parts of this entry (a counter, a resource, a state, a mode group);
 * - `resultName`: the name later steps use to read this step's result ("remember as");
 * - `steps`: a nested list of steps; `effect`: an effect definition; `automation`: nested behaviours of their own;
 * - `options`: the choices of a "pick one" step; `period`: a reset period; `duration`: how long an effect lasts;
 * - `values`: named values that fill a text's placeholders or a template's inputs; `numbers`: named numbers (stats, records);
 * - `value`: any value of the type the step needs; `type`: a value type picker; `group`: a box of sub-fields; `list`: a list
 *   of sub-items (`item`).
 */
export type FieldKind = 'number' | 'whole' | 'decimal' | 'dice' | 'resource' | 'choice' | 'toggle' | 'condition' | 'formula'
  | 'text' | 'name' | 'id' | 'resultName' | 'steps' | 'effect' | 'automation' | 'options' | 'period' | 'duration' | 'values'
  | 'numbers' | 'value' | 'type' | 'group' | 'list';

/** Where a rule runs, as the validator tells rules apart (`ruleContext`). */
export type RuleContext = 'passive' | 'action' | 'downtime' | 'rollBefore' | 'rollAfter' | 'claim' | 'watch' | `event:${TriggerEvent}`;

/**
 * Where a step (or a choice of a field) may appear, consistent with the validator's context rules (`validate.ts` `allowed` and
 * the per-step checks): the rule kinds it may run in, whether the rule must have no "Only if" condition, whether it must be a
 * step of the rule itself (not inside "If…" or "For each…"), and the catalog categories it needs. `reason` says it in plain
 * words for a disabled step.
 */
export interface Placement {
  in: readonly RuleContext[];
  /** An always-on behaviour holding it must have no "Only if" condition. */
  unconditional?: true;
  /** Directly in the behaviour (not inside "If…", "For each…" or a table row): everywhere, or only in the listed rule kinds. */
  topLevel?: true | readonly RuleContext[];
  categories?: readonly Category[];
  reason: string;
}

export interface ChoiceOption {
  value: string | number;
  label: string;
  help?: string;
  /** Where this choice is allowed when it narrows the step's own placement (a Duality dice change before or after a roll). */
  placement?: Placement;
}

export interface FieldDescriptor {
  /** Plain name, shown as the field's label. */
  name: string;
  kind: FieldKind;
  help: string;
  /** Choices of a `choice` field, in display order. */
  options?: readonly ChoiceOption[];
  /** Sub-fields of a `group` field, or of each item of a `list`/`options` field. */
  fields?: Readonly<Record<string, FieldDescriptor>>;
  /**
   * Kind of each item of a `list` field whose items are plain values (no `fields`). With `fields` of exactly one field, the list
   * is mixed (`mixedKey`): each item is a plain value or an object of that one field (a downtime table's text or `{item}` row).
   */
  item?: FieldKind;
  /** The shape (`SHAPES`) a field of this kind edits, when it is a shared one: `effect`, `dice` and similar. */
  shape?: ShapeName;
  /**
   * What an `id` field names, so the summary shows that thing by its label (or describes it) instead of the internal name: a
   * counter, resource, saved value, shared pool, behaviour, template, handler, mode group, creature kind, another entry's uses,
   * another entry (`feat:<name>`, …), an effect key or a crafting move.
   */
  ref?: IdRef;
  /** Shown only in the expert view or under "More settings": rare, technical or legacy fields. */
  advanced?: true;
  /** Where the field may be set when that is narrower than its step's placement. */
  placement?: Placement;
  /**
   * A `formula` field that names a character (`one`: you, the picked character, each picked character) or a list of
   * them (`list`: the characters picked in an earlier step), edited with a plain dropdown in the normal view.
   */
  character?: 'one' | 'list';
}

export type IdRef = 'counter' | 'resource' | 'state' | 'pool' | 'rule' | 'template' | 'handler' | 'mode' | 'entity' | 'otherCounter'
  | 'entry' | 'effect' | 'craft' | 'restMove' | 'actionMenu';

export type FieldTable = Readonly<Record<string, FieldDescriptor>>;

/** A maintained catalog entry that uses a step, trigger or event: `<category>/<file stem>`. */
export interface CatalogExample { category: Category; entry: string }

export type StepGroup = 'costs' | 'roll' | 'effects' | 'choices' | 'flow' | 'declarations' | 'damage' | 'equipment' | 'rest'
  | 'class' | 'expert';

export interface StepDescriptor {
  name: string;
  group: StepGroup;
  help: string;
  /** A maintained entry that uses this step; absent only for a step no maintained entry uses yet. */
  example?: CatalogExample;
  fields: FieldTable;
  /** A new step of this type (without `type`): what the step picker inserts. */
  defaults: Readonly<Record<string, unknown>>;
  /**
   * The "In plain words" sentence: `{field}` is the field's value in words, `[ … ]` is left out when a field inside it is not
   * set, `{field|choice}` picks a phrase by the field's value from `phrases`, `{+field}` writes a number with its sign and
   * `{-field}` without it. `{amount*noun}` is an amount with its noun in the right number: "1 Armor Slot", "2 Armor
   * Slots", "Stress equal to your level"; the noun is the step's resource field (`{amount*resource}`) or a `NOUNS` key.
   */
  summary: string;
  /**
   * Other sentences for particular settings, tried in order before `summary`: "That character gains 3 Hope" when the
   * step names another character, "Set Hope to 3" for a set. The first variant that matches and can be filled is used.
   */
  variants?: readonly SummaryVariant[];
  /**
   * Phrases of a `{field|choice}` placeholder by field and value; `field|choice` keys a phrase set of its own (so one field can
   * have several, such as "Gain" and "gains").
   */
  phrases?: Readonly<Record<string, Readonly<Record<string, string>>>>;
  placement: Placement;
}

/**
 * A summary sentence for particular settings (`StepDescriptor.variants`): used when every field of `when` is set (a
 * character field naming "you" counts as not set) and, with `is`, the first one's value is one of them; `formula` asks for a
 * calculated value, `negative` for a number below 0.
 */
export interface SummaryVariant {
  when: string | readonly string[];
  is?: readonly (string | number | boolean)[];
  formula?: true;
  negative?: true;
  summary: string;
}

export interface TriggerDescriptor {
  name: string;
  help: string;
  example?: CatalogExample;
  fields: FieldTable;
  defaults: Readonly<Record<string, unknown>>;
}

export interface EventDescriptor {
  name: string;
  /** The "When …" phrase of the summary, completing "When" (or replacing it): "before you take damage". */
  when: string;
  help: string;
  example?: CatalogExample;
  /** Rule-level restrictions of the event, in plain words (only from armor, only from a domain card, only some steps). */
  note?: string;
}

/** Shared shapes with their own fields: a rule, its texts and presentation, an effect, dice and the other nested objects. */
export type ShapeName = 'rule' | 'texts' | 'rulePresentation' | 'invite' | 'automation' | 'automationPresentation' | 'effect'
  | 'effectEnd' | 'dice' | 'rollModifierDice' | 'effectWeapon' | 'effectFeature' | 'formFeature' | 'companionOption';

export interface ShapeDescriptor {
  name: string;
  help: string;
  fields: FieldTable;
}
