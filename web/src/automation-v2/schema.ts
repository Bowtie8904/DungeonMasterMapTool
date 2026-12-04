export const CATALOG_FORMAT = 'dmmap-daggerheart';
export const CATALOG_VERSION = 2;
export const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables',
  'domain-cards', 'items', 'transformations', 'weapons'] as const;
export const TRAITS = ['Agility', 'Strength', 'Finesse', 'Instinct', 'Presence', 'Knowledge'] as const;

export type Category = typeof CATEGORIES[number];
export type Trait = typeof TRAITS[number];
/**
 * Core character tracks. `scars` (crossed-out Hope slots, at most the Hope total) and `permanentHp` (permanently marked
 * HP, at most the HP slots) are ownerless character pools modelled as core tracks (task N1); they stay first-class sheet
 * fields. `gold` (the character's coins; task N2) is an ownerless core pool like Hope, but without a maximum. See
 * "Shared and cross-source pools" in docs/AUTOMATION_V2_SCHEMA.md. `companionStress` (task J2) is the Stress track of the
 * character's companion (the sheet's `companion.stress`), present while an active source declares a companion and the
 * companion exists; see "Companion lifecycle (J2)" in docs/AUTOMATION_V2_SCHEMA.md.
 */
export type Track = 'hp' | 'stress' | 'hope' | 'armor' | 'scars' | 'permanentHp' | 'gold' | 'companionStress';
export const TRACKS = ['hp', 'stress', 'hope', 'armor', 'scars', 'permanentHp', 'gold', 'companionStress'] as const;
/** Tracks that hold an amount (`current`) rather than marks: they are gained, cleared or set, never marked. */
export const CURRENT_TRACKS: readonly Track[] = ['hope', 'gold'];
/** Tracks that can never pay a cost (`spend`). */
export const UNSPENDABLE_TRACKS: readonly Track[] = ['scars', 'permanentHp'];
/**
 * `permanent` (task I5): the effect never expires and no rule removes it; only sheet edit mode removes it, which reverses the
 * permanent grants recorded on it (`permanentGrants`, see `grant.record`).
 */
export type Duration = 'manual' | 'rest' | 'shortRest' | 'longRest' | 'scene' | 'session' | 'permanent';
export type Reset = Exclude<Duration, 'manual' | 'permanent'>;
export type Expression = { expr: string };
export type NumberValue = number | Expression;
export type BooleanValue = boolean | Expression;
export type Value = string | number | boolean | Expression | Value[] | { [key: string]: Value };
export type DefinitionKind = 'effect' | 'rule';
export type ValueType = 'number' | 'boolean' | 'string' | 'actor' | 'roll' | 'entity' | 'effect' | 'resource'
  | { array: ValueType; maxItems: number }
  | { object: Record<string, ValueType> }
  | { enum: string[] }
  | { optional: ValueType }
  | { definition: DefinitionKind }
  | { catalog: Category };
export type CatalogIds = Partial<Record<Category, readonly string[]>>;
export type ResourceRef = { track: Track } | { resource: string } | Expression;
export type Stat = 'evasion' | 'armorScore' | 'majorThreshold' | 'severeThreshold' | 'thresholds'
  | 'proficiency' | 'loadoutMax' | 'traits' | `trait.${Trait}`;
export type RollTarget = 'any' | 'duality' | 'trait' | 'action' | 'reaction' | 'attack' | 'damage'
  | 'spellcast' | `trait:${Trait}` | `source:${string}`;

export interface Texts {
  button?: string;
  blocked?: string;
  chatButton?: string;
  roll?: string;
  reportTitle?: string;
  report?: string[];
  name?: string;
  option?: string;
  optionNote?: string;
  applied?: string;
  /** Task TX3b: the doubling entry's breakdown label of a rule whose `outgoingDamage` doubles (`multiplier: 2`). */
  doubled?: string;
  /** Task TX3b: the Combo Dice breakdown label of a rule whose `outgoingDamage` starts a combo (`combo`). */
  combo?: string;
}

export const TRIGGER_EVENTS = ['source.acquired', 'source.removed', 'character.created', 'character.leveled',
  'rest.started', 'rest.move', 'rest.completed', 'scene.ended', 'session.started', 'damage.before', 'damage.after',
  'damage.dealt', 'hp.marked', 'action.used', 'attack.made', 'effect.applied', 'effect.expired', 'effect.removed',
  'entities.summoned', 'rest.ended', 'armor.cleared', 'rest.reported'] as const;
/** Task RD1: the rest events, in the order the rest resolution produces them; each may carry an optional rest choice. */
export const REST_EVENTS = ['rest.started', 'rest.move', 'rest.completed', 'rest.ended'] as const;
export const END_EVENTS = ['rest.started', 'rest.move', 'rest.completed', 'scene.ended', 'session.started',
  'damage.before', 'damage.after', 'damage.dealt', 'hp.marked', 'action.used', 'attack.made', 'effect.applied',
  'effect.removed'] as const;
export type TriggerEvent = typeof TRIGGER_EVENTS[number];
export type EndEvent = typeof END_EVENTS[number];
export type Activation = 'automatic' | 'optional' | 'required';

export type Trigger =
  | { type: 'passive' }
  | { type: 'action'; timing?: 'action' | 'downtime' | 'rest'; visibility?: 'sheet' | 'chat' | 'both';
      /**
       * Task Z4: also offer the action on another character's incoming-damage chat report (`allyDamage`, v1 roll triggers on the
       * `incomingDamage` selector), where it runs as from its row.
       */
      offer?: 'allyDamage' }
  | { type: 'roll'; phase: 'before' | 'after'; on: RollTarget;
      /**
       * Whose roll the rule reacts to: the holder's own (`self`), another character's (`ally`), either (`any`), or a roll that
       * another player posted (`otherPlayer`, task K8: another character whose message `fromId` is not the holder's player).
       */
      activation: Activation; audience?: 'self' | 'ally' | 'any' | 'otherPlayer';
      scope?: 'any' | 'sourceWeapon' | 'primaryWeapon' | 'secondaryWeapon' | 'anyWeapon';
      defaultOn?: boolean; section?: 'result' | 'feature' | 'other';
      /**
       * After-roll claims (G2b). A rule is applied at most once per roll by each character unless `repeatable`; a rule in a
       * `group` also claims that group, so no rule of the group applies to that roll again. `groupScope: 'actor'` shares the
       * group across every source of the character (default `source`: the rules of this source).
       */
      repeatable?: true; group?: string; groupScope?: 'source' | 'actor' }
  | { type: 'event'; event: TriggerEvent; activation?: Activation; defaultOn?: boolean }
  /**
   * `given` (task K9): the edge counts only when this also holds on both sheet states, before and after the change (a source
   * absent from a state fails it), so the rule reacts to `condition` alone while `given` stays true (v1 `sameArmor`: the same
   * armor equipped before and after).
   */
  | { type: 'watch'; condition: Expression; edge: 'enter' | 'exit'; given?: Expression }
  /**
   * A chat claim (task G3b2, v1 `ChatBenefit`): another character claims it from the chat report of a rule that invites it
   * (`Rule.invite`), and the claimant's sheet runs it for the claimant. `exclusive`: the first claim of the report closes every
   * other one (v1 `exclusiveClaim`); `sourceOnly`: only the character whose rule posted the report may claim it (v1 `sourceOnly`).
   * `invitedBy` (an exact source tag such as `feat:Rally`, v1 `Automation.actionBenefits`) also offers the rule on the reports of
   * that other source of the same character. `opens` (task G3x, v1 `ChatBenefit.featureAction`): once the claim is applied the
   * claimant's sheet opens an action rule of a feature the claim's own `applyEffect` granted.
   */
  | { type: 'claim'; exclusive?: true; sourceOnly?: true; invitedBy?: string; opens?: ClaimOpens };

/**
 * The action a claim opens for the claimant once it was applied (task G3x): `effect` is the key of an effect the claim rule applies,
 * `feature` the index in that effect's `features`, and `rule` an action rule of that feature's automation. The claimant's sheet
 * runs it as if its row's button was pressed; when the sheet does not hold it (yet), the claimant is told to open it on the sheet.
 */
export interface ClaimOpens { effect: string; feature: number; rule: string }

/**
 * The claims a rule's chat report offers (task G3b2, v1 `chatBenefits`): `rules` names claim rules of the same source, in order.
 * `allowSourceOwner` lets the player of the character who used the rule claim with their other characters (and that character
 * itself), `maxClaims` caps the number of claims, and `excludeSourceActor` keeps that character from claiming. Task K9: `maxClaims`
 * may be an expression, evaluated in the inviting run's scope when the run completes (a whole number from 0 to 100; 0 offers no
 * claim), which the report carries to the host (v1 `benefitsPerAmount`: one claim per Hope spent beyond the first).
 */
export interface Invite {
  rules: string[];
  allowSourceOwner?: true;
  maxClaims?: NumberValue;
  excludeSourceActor?: true;
}

export interface RulePresentation {
  hidden?: boolean;
  cardOnly?: boolean;
  keepItem?: boolean;
  confirm?: string;
  selectionGroup?: string;
  optionValue?: NumberValue;
  optionDice?: Dice;
  mergeRollModifier?: boolean;
  optionId?: string;
  optionOwnUses?: boolean;
  /** A sheet action logs no "ACTION USED" report for a completed run (v1 logs none for the resource-roll dialog). */
  noReport?: boolean;
  /**
   * A sheet action's report lists its leading cost line and the lines of its own `report` steps only, not the lines generated
   * for its other state changes (task F2: v1 actions that wrote their own report wording, such as a stance shift).
   */
  explicitReport?: boolean;
}

export interface Rule {
  id: string;
  trigger: Trigger;
  condition?: BooleanValue;
  label?: string;
  description?: string;
  texts?: Texts;
  presentation?: RulePresentation;
  /**
   * The ID of a chat-visible action rule of the same source that the rule's chat report offers as a button (task G2e, v1
   * `followUpAction` and `chatDamage`): the host attaches it to the report as `actionFollowUp`, and the button runs that rule.
   */
  followUp?: string;
  /** Claims the rule's chat report offers to other characters (task G3b2): the host attaches them as v1's `actionBenefits`. */
  invite?: Invite;
  steps: Step[];
}

export interface Dice {
  count: NumberValue;
  sides: NumberValue;
  bonus?: NumberValue;
}

/**
 * Task M3b: the dice of a `rollModifier`. `subtract` subtracts the dice from the roll instead of adding them (a penalty die
 * such as v1's `-1d6`); a `bonus` keeps its own sign, as v1's `-1d6+2` does. Only a before-roll rule subtracts dice.
 */
export interface RollModifierDice extends Dice {
  subtract?: true;
}

/**
 * An effect end condition (task G3a, see "Effect lifecycle" in docs/AUTOMATION_V2_SCHEMA.md): the effect ends when `event`
 * happens to its holder (or, with `actor: "source"`, to the actor that applied it) and `when` holds, on the `count`-th such
 * event. `unlessOption` keeps the effect when the roll that produced the event selected the effect's own before-roll rule
 * whose `presentation.optionId` is that ID (v1 `maintainOnAction`, `preserveEffect`).
 */
export interface EffectEnd {
  event: EndEvent;
  when?: BooleanValue;
  count?: number;
  actor?: 'holder' | 'source';
  unlessOption?: string;
}

/** A condition shown on the holder's map token while the effect lasts (v1 `onlineCondition`). */
export interface EffectTokenCondition {
  /** `hidden`, `restrained`, `vulnerable` (built-in conditions: the effect's name must be the condition's) or a custom ID. */
  id: string;
  iconId?: typeof TOKEN_CONDITION_ICONS[number];
}

export const TOKEN_CONDITION_ICONS = ['cond_bleeding', 'cond_blessed', 'cond_blinded', 'cond_burning', 'cond_charmed',
  'cond_concentrating', 'cond_dead', 'cond_deafened', 'cond_exhaustion', 'cond_frightened', 'cond_grappled', 'cond_hasted',
  'cond_hidden', 'cond_incapacitated', 'cond_invisible', 'cond_paralyzed', 'cond_petrified', 'cond_poisoned', 'cond_prone',
  'cond_raging', 'cond_restrained', 'cond_slowed', 'cond_stunned', 'cond_unconscious'] as const;
/** Built-in token conditions: the effect name and icon they require (the host's `OnlineTokenConditions`). */
export const BUILT_IN_TOKEN_CONDITIONS: Readonly<Record<string, { name: string; iconId: string }>> = {
  hidden: { name: 'Hidden', iconId: 'cond_invisible' },
  restrained: { name: 'Restrained', iconId: 'cond_restrained' },
  vulnerable: { name: 'Vulnerable', iconId: 'cond_concentrating' },
};

export interface Effect {
  key: string;
  name: string;
  kind: 'buff' | 'debuff';
  duration: Duration;
  /**
   * `replaceSourceEverywhere` (task K8, v1 `exclusiveSource` and a host-run `endOnSourceSevere`): before the effect is applied, the
   * same caster's effect of this key and source is removed from every character, so it is held by one character at a time. The run
   * replaces it on the holder (as `replaceSource`); the host's batch removes it from the other characters' saved sheets. Only on an
   * `applyEffect` step of an action, roll or claim rule.
   */
  stacking: 'stack' | 'replaceSource' | 'replaceKey' | 'replaceSourceEverywhere';
  /**
   * Task I3: a named group of mutually exclusive effects. Applying the effect first removes every other effect of the same
   * group the holder carries (any key or source; DM-managed effects stay), then its `stacking` applies (v1 `EffectDef.group`).
   */
  group?: string;
  /**
   * Task I7: tags the effect carries while it is held (each an ID, or two IDs joined by ":" such as `channel:Fire`), read by
   * `hasEffectTag(tag)`. A rule of another source can key on a tag without naming the effect (Druid channel benefits and auras).
   */
  tags?: string[];
  /**
   * Task I7: when the effect has `bindings`, `{name}` placeholders in the text are filled from them as the effect is applied
   * (`{{` and `}}` are literal braces) and the holder keeps the filled text; without bindings the text is literal.
   */
  text?: string;
  bindings?: Record<string, Value>;
  ends?: EffectEnd[];
  /**
   * The effect lasts only while this holds (task G3a): the lifecycle ends it as soon as the holder's state settles with
   * the condition false (v1 `tokenResource`, `requiresEffect`). It reads the effect's own scope (its automation's
   * declarations and pool bindings, its `params`), never event data.
   */
  while?: BooleanValue;
  /**
   * Task K9 (v1 `requiresSourceEffect`): the effect lasts while the character that applied it (its `sourceActorId`) holds the effect
   * of this key that was current when the effect was offered: a claim rule's effect is tied to the inviting character's effect of
   * this key the host found when it posted the invitation (its instance ID is stored on the claimed effect as `sourceEffectId`), so
   * a recast (a new instance) ends earlier claims. The host settles it on every saved change of the party (`LinkedGrants`); a claim
   * whose recorded instance is gone is refused.
   */
  requiresSourceEffect?: string;
  onlineCondition?: EffectTokenCondition;
  automation?: Automation;
  /**
   * Task K2, a linked grant: while the holder carries this effect, the host gives each recipient the `effect` once (v1
   * `witchGrant`). `to: "party"` is every saved player character of the campaign that is not disabled, the holder included.
   * A recipient's copy names the holder as `sourceActorId`, lasts by its own duration and ends with this effect; a recipient
   * that removed it is not given it again. The linked effect cannot grant another. See the schema reference, "Linked grants
   * and source ends (K2)".
   */
  linked?: EffectLink;
  /**
   * Task TX3c, a party grant (the Elemental Aura: Earth bonus, v1's host-built `DruidEffects` grant): while the holder carries this
   * effect, the host gives every party character (the holder included) one copy of `effect` per holder, which they cannot remove
   * (the effects list shows `dismiss` as the reason); it ends with this effect. Unlike `linked`, a copy is given again whenever it
   * is missing and names this effect's source, not its source instance. The granted effect cannot grant another.
   */
  partyGrant?: { effect: Effect; dismiss: string };
  /**
   * Task J5 (v1 `EffectDef.lockedHp`): the Hit Points this effect keeps marked (a whole number from 1 to 1000, or an expression
   * evaluated as the effect is applied). Together with permanently marked HP they are the floor every clear of HP stops at (the
   * healing floor), and the sheet does not let the holder dismiss the effect. Only with `duration: "rest"`: the next rest
   * releases it before its healing. A linked effect carries a literal (nothing is evaluated for a recipient).
   */
  lockedHp?: NumberValue;
  /**
   * Task J1 (v1 `EffectDef.weapon`): while the holder carries the effect, this weapon replaces the holder's active weapons (a
   * transformation's attack). The host stores it with `generated: "effect"`.
   */
  weapon?: EffectWeapon;
  /**
   * Task J1 (v1 `EffectDef.features`): features the holder has while carrying the effect. Each is a nested source
   * (`effect:<id>/feature:<index>`) with its own automation, counted by `hasFeature` and the host's feature lookup.
   */
  features?: EffectFeature[];
  /**
   * Task J1 (v1 `EffectDef.beastform`): the effect is a transformation form. While it is held the holder cannot cast domain-card
   * spells, the sheet shows it on its own page named `label`, and it ends when the holder's last Hit Point is marked.
   */
  transformation?: { label: string };
}

/** Task J1: the replacement weapon of an effect (`Effect.weapon`), in the shape of a sheet weapon. */
export interface EffectWeapon {
  name: string;
  trait: Trait;
  /** Weapon damage text (`d8+2`: every die scales with Proficiency). */
  damage: string;
  damageType: 'phys' | 'magic';
  range: string;
  slot: 'Primary' | 'Secondary';
  hands: 1 | 2;
  tier: number;
}

/** Task J1: a feature an effect grants (`Effect.features`). */
export interface EffectFeature {
  name: string;
  text: string;
  automation?: Automation;
}

/**
 * Task J1: a feature of a transformation form (`form` step). While the composed form effect holds it, the feature is a nested source
 * of the effect, and `ends` are added to the effect's own end conditions (v1 ends a Beastform holding "Fragile" on Major damage).
 */
export interface FormFeature extends EffectFeature {
  ends?: EffectEnd[];
}

/**
 * Task K2: the recipients and the effect of a linked grant (`Effect.linked`). Task Z1: `to: "itemHolder"` gives the effect to
 * whoever holds the grant's `item`, a unique inventory row the host creates on the grant's holder once per grant (marked
 * `linkedItem {sourceActorId, grantId}`); it moves only by an inventory transfer, carries the effect with it and is removed with
 * the grant. Only an itemHolder link names an `item`.
 */
export interface EffectLink {
  to: 'party' | 'itemHolder';
  effect: Effect;
  item?: LinkedItem;
}

/** Task Z1: the inventory row of an itemHolder link (a gear item of quantity 1). `image` is a served image path. */
export interface LinkedItem {
  name: string;
  note?: string;
  image?: string;
}

/**
 * Incoming-damage adjustments of a `damage.before` rule (task L1, see "Incoming damage and mitigation (L1)" in the schema
 * reference). `markedHp` adds HP after the HP the damage marks is capped by the free slots (v1 `markedHpOnly`); `armorCost`
 * charges `resource` per Armor Slot the damage marks (v1 `armorCost`). Task L2b: `markStress` marks that much Stress when the
 * damage is applied; Stress that cannot be marked marks HP instead (v1 `markStress`).
 */
export const DAMAGE_ADJUSTMENTS = ['reduce', 'halve', 'double', 'negate', 'thresholds', 'severity', 'hp',
  'replaceHp', 'armorSlots', 'anyArmorSlots', 'armorSeverity', 'saveArmor', 'blockArmor', 'markedHp', 'armorCost', 'markStress'] as const;
/**
 * Task L1: when a mitigation applies, checked by the code-owned damage resolution at its stage (v1 `MitigationWhen` and the
 * stage-dependent `MitigationOption` gates). See "Incoming damage and mitigation (L1)" in the schema reference.
 */
export const DAMAGE_GATES = ['severity', 'armorMarked', 'lastArmor', 'lastHp', 'markingHp', 'minMarkedHp', 'avoidsAll',
  'finalSevere', 'noArmorSlot', 'marksHp', 'preserveOnHp', 'preserveOnDamage'] as const;
export const DAMAGE_SEVERITIES = ['minor', 'major', 'severe', 'massive'] as const;
export const DUALITY_OPERATIONS = ['advantage', 'disadvantage', 'ignoreDisadvantage', 'advantageDie',
  'disadvantageDie', 'replaceDie', 'extraDie', 'bonus', 'swap', 'reroll', 'repeat', 'helperDie'] as const;
/** The advantage die sizes (task K1: Help an Ally dice and `dualityDice helperDie`). */
export const HELP_DICE = [4, 6, 8, 10, 12, 20, 100] as const;
export type HelpDie = typeof HELP_DICE[number];
export const DEATH_MOVE_KINDS = ['hopeBonus', 'hopeSpend', 'mask', 'undying', 'spectral', 'egg',
  'battleHardened', 'lifeWard', 'unbreakable'] as const;
/** Task RD4: the moves a death-move action opens the core death-move dialog with (v1 `ActionDef.deathMove`). */
export const DEATH_MOVES = ['risk', 'avoid', 'spectral', 'egg', 'battleHardened', 'unbreakable'] as const;
/**
 * Task TX3c: the texts a death-move declaration shows, by kind (identical in the host's AutomationValidator.DEATH_MOVE_TEXTS):
 * a move's option `title`, dialog `description`, chat `result` and `blocked` reason; Spectral Form's effect (`effectName`,
 * `effectText`) and its `ended` line; the Cathartoid Egg's `narrative`; Unbreakable's d6 `contribution` label; a bonus's dialog
 * `field` (and the Mask's `confirm` box and `confirmMissing` refusal); Blessed's `wrongMove` and `notEnough` refusals; Won't Stay
 * Dead's recovery `title`, `confirm` button, `description`, `result`, `resultLast`, `applied` and `unavailable`; a Life Ward's
 * `consumed`, `consumedNone` and `restEnded` lines.
 */
export const DEATH_MOVE_TEXTS: Readonly<Record<typeof DEATH_MOVE_KINDS[number], readonly DeathMoveText[]>> = {
  hopeBonus: [],
  hopeSpend: ['field', 'wrongMove', 'notEnough'],
  mask: ['field', 'confirm', 'confirmMissing', 'blocked'],
  undying: ['title', 'confirm', 'description', 'result', 'resultLast', 'applied', 'unavailable'],
  spectral: ['title', 'description', 'result', 'blocked', 'effectName', 'effectText', 'ended'],
  egg: ['title', 'description', 'narrative', 'result', 'blocked'],
  battleHardened: ['title', 'description', 'result'],
  lifeWard: ['consumed', 'consumedNone', 'restEnded'],
  unbreakable: ['title', 'description', 'result', 'contribution', 'blocked'],
};
export const DEATH_MOVE_TEXT_FIELDS = ['title', 'description', 'result', 'narrative', 'blocked', 'effectName', 'effectText', 'ended',
  'contribution', 'field', 'confirm', 'confirmMissing', 'wrongMove', 'notEnough', 'resultLast', 'applied', 'unavailable', 'consumed',
  'consumedNone', 'restEnded'] as const;
export type DeathMoveText = typeof DEATH_MOVE_TEXT_FIELDS[number];
export type DeathMoveTexts = Partial<Record<DeathMoveText, string>>;
/** Task TX3c: the texts a companion declaration shows (identical in the host's AutomationValidator.COMPANION_TEXTS). */
export const COMPANION_TEXTS = ['weaponFeature', 'weaponText', 'command'] as const;
export type CompanionText = typeof COMPANION_TEXTS[number];
export type CompanionTexts = Partial<Record<CompanionText, string>>;
export const ROLL_TRAITS = [...TRAITS, 'highest', 'spellcast', 'beastform'] as const;
export type StateType = 'number' | 'boolean' | 'string' | { enum: string[] } | { array: 'number' | 'boolean' | 'string'; maxItems: number };
export type TableOutcome = { min: number; max?: number; text: string; steps?: Step[] };
/**
 * Task RD1: a downtime move's result table (v1 `downtime.table`): `repeat` (optional) is rolled once for the number of results, then
 * `dice` once per result; a total `t` reads `outcomes[t - 1]`, clamped to the list.
 */
export type RestTable = { dice: Dice; outcomes: string[]; repeat?: Dice };
/**
 * Task J2: a companion training option. `choose` asks for a companion Experience (+1) or an attack step (damage die or range);
 * `stat` with `value` raises companion Stress slots or Evasion when trained, or (`hope`) gives the owner `value` extra Hope
 * slots while trained; `armored` lets an owner Armor Slot replace companion Stress; `rescue` is the last-HP rescue (roll a d6
 * per unmarked companion Stress slot, any 6 clears the last HP). `automation` is the option's own v2 source, active while
 * trained (source kind `training`).
 */
export interface CompanionOptionDef {
  id: string; name: string; text: string; max: number;
  choose?: 'experience' | 'attack'; stat?: 'hope' | 'stress' | 'evasion'; value?: number;
  armored?: true; rescue?: true; automation?: Automation;
}

export type Step =
  | { type: 'resource'; id: string; label: string; initial: NumberValue; max?: NumberValue;
      reset?: { per: Reset; to?: NumberValue }; loss?: NumberValue; group?: string; groupMax?: NumberValue;
      cardOnly?: boolean;
      /** Shares this resource as the character pool with this ID; other sources reach it only through `bindPool`. */
      pool?: string;
      /** Presentation only: the number the sheet shows for the resource instead of its stored value (a read-only field); costs, rules and stored state keep the raw value. */
      display?: NumberValue;
      /** The resource holds 0 while this is false (task G3a, v1 `whileEffect`); the lifecycle stores the 0 when it settles. */
      while?: BooleanValue }
  /**
   * Binds the character pool `pool` (shared by exactly one other active source) under the local resource ID `id`. Task Z1:
   * `actor: "source"` binds, in a held effect instance that names its applier (`sourceActorId`), the pool of that character:
   * the holder reads and spends a host-kept mirror of it (`sourcePoolKey`), which the host keeps equal to that character's pool
   * while that character still holds the source that applied the effect (else 0) and whose spends it applies to that pool. Such a pool can only
   * fall. Without an applier (any other source, an effect applied locally) it binds the holder's own pool. `label` names the
   * pool in costs (the holder has no definition of it).
   */
  | { type: 'bindPool'; id: string; pool: string; access: 'read' | 'write'; actor?: 'source'; label?: string;
      /** Presentation only: the number the holder's sheet shows for the bound pool (a read-only field, labelled by `label`); without it the binding shows no field. */
      display?: NumberValue }
  | { type: 'counter'; id: string; max: NumberValue; per: Reset }
  /**
   * Task G3h: while this source is active, the counter `counter` of the source whose usage key is `source` (`feat:<name>`,
   * `card:<name>`, `weapon:<name>`, `armor:<name>` or `item:<name>`) allows at least `max` uses (v1 `usesOverrides`). A host-read
   * marker: directly in an unconditional passive rule.
   */
  | { type: 'counterMax'; source: string; counter: string; max: number }
  /**
   * Task J0: this source's entities named `name` are counted in its resource `resource` (a local resource, or a pool it shares
   * or binds with write access), which a `summonEntities` step of any active source adds to. A declaration: directly in an
   * unconditional passive rule. See "Entities (J0)" in the schema reference.
   */
  | { type: 'entityPool'; resource: string; name: string }
  /**
   * Task J2: the source gives the character a companion (the sheet's `companion` record) with these base statistics, damage
   * die and range ladders and training options; the code-owned companion lifecycle reads it. A declaration: directly in an
   * unconditional passive rule, at most one per source. See "Companion lifecycle (J2)" in the schema reference.
   */
  | { type: 'companion'; evasion: number; stress: number; maxStress: number; damage: string; range: string;
      dice: string[]; ranges: string[]; options: CompanionOptionDef[];
      /**
       * Task TX3c (required, `COMPANION_TEXTS`): the companion's attack row on the sheet (its feature `weaponFeature` and
       * `weaponText`) and the `command` text a companion roll's source shows.
       */
      texts?: CompanionTexts }
  /** Task J2: extra companion training picks this source grants (v1 `companionTraining`). A declaration like `companion`. */
  | { type: 'companionTraining'; count: number }
  /**
   * Task L2c: without equipped armor, the base Armor Score (`score` plus the `trait`) and the base Major and Severe thresholds of
   * the character's tier (v1 `unarmoredBase`, Bare Bones); the code-owned stat derivation reads the first active loadout card that
   * declares one. A tier without thresholds gives no base. Directly in an unconditional passive rule of a domain card, at most one.
   */
  | { type: 'unarmoredBase'; score: number; trait: Trait; thresholdsByTier: Partial<Record<'1' | '2' | '3' | '4', [number, number]>> }
  /**
   * Task RD5: what the source changes at character creation (v1 `creation`): HP, Stress and Evasion added to the starting values,
   * more (or fewer) starting domain cards, extra domains for the card pool and extra starting Experience bonus. The creation wizard,
   * the build and an ancestry swap read it from the class, subclass foundation, ancestry, community or transformation source
   * without running the rule. Directly in an unconditional passive rule of such a source (not of an effect), at most one.
   */
  | { type: 'creation'; hp?: number; stress?: number; evasion?: number; domainCards?: number; domains?: string[]; experienceBonus?: number }
  /** Task RD5: two-handed weapons leave no hand used (v1 `ignoreWeaponBurden`). A declaration like `creation`, at most one. */
  | { type: 'ignoreWeaponBurden' }
  /**
   * Task J2: in a `damage.before` rule, the option is the companion taking the hit: on apply the companion marks one Stress, or
   * with `armored` the option's own cost (the owner's Armor Slot) replaces that Stress. At most one per rule.
   */
  | { type: 'companionIntercept'; armored?: true;
      /** Task TX3c (required): the confirmation asked before the companion takes the damage. */
      confirm?: string }
  /**
   * Task J1: a transformation form of the form family `group` that this source makes available to the character (v1
   * `BeastformDef`). An `evolved` form takes the statistics and features of an ordinary form of at most `maxTier` the player picks,
   * plus its bonuses; a `hybrid` form combines `count` ordinary forms of at most `maxTier`, choosing `advantages` of their
   * advantages and `features` of their features, for `stress` more Stress. A declaration: directly in an unconditional passive rule.
   * See "Transformations (J1)" in the schema reference.
   */
  | FormStep
  /**
   * Task J1: while this source is active, a `transform` of `group` into one of `forms` does not pay its waivable Stress (v1
   * `beastformFree`, Puddleduck's Fins). A declaration: directly in an unconditional passive rule.
   */
  | { type: 'formWaiver'; group: string; forms: string[] }
  /**
   * Task J1: the player picks a form of `group` (one the active sources declare, or with `catalog` one the served class catalog
   * declares; `form` fixes it) and the run applies the composed form effect, named `<label>: <form>` (v1 `beastform`, `evolution`
   * and `assumeBeastform` actions). `stress` is paid after the choice unless a `formWaiver` covers the form; a hybrid form adds its
   * own Stress. `evolution` also raises a trait the player picks by 1 while the form lasts. Action rules only.
   */
  | { type: 'transform'; group: string; label: string; evolution?: true; form?: string; catalog?: true; stress?: number;
      duration?: Duration }
  | { type: 'state'; id: string; valueType: StateType; initial?: Value; reset?: Reset;
      /**
       * A clearable number state (task N2): it may hold no value; it reads as an optional number. initial is then optional.
       * Task I3: string and enum states may be optional too (a choice not made yet, v1 `elementChoice`).
       */
      optional?: true;
      /** Derived (never saved) upper bound of a number state, shown beside its value. */
      max?: NumberValue }
  /** Sets a declared state, or (clear, an optional state only) removes its value (task N2). */
  | { type: 'setState'; state: string; value?: Value; clear?: true }
  | { type: 'modify'; stat: Stat; value: NumberValue }
  | { type: 'grant'; stat: 'hp' | 'stress' | 'hope' | 'armor' | Stat; amount: NumberValue;
      lifetime: 'source' | 'permanent';
      /**
       * Task I5: the reversal record of a permanent HP or Stress slot grant, an effect handle of a `permanent` effect this run
       * applied to the actor. The host raises the track's slots (and its total to at least the slots) and records the change on
       * that effect (`permanentGrants`); removing the effect in sheet edit mode reverses it. Only a recorded grant commits.
       */
      record?: Expression }
  | { type: 'spend'; resource: ResourceRef; amount: NumberValue; preview?: NumberValue }
  | { type: 'change'; resource: ResourceRef; operation: 'gain' | 'clear' | 'mark' | 'set';
      amount: NumberValue | 'all'; target?: Expression; as?: string }
  | { type: 'changeFear'; operation: 'gain' | 'clear' | 'set'; amount: NumberValue }
  | { type: 'use'; counter: string;
      /** The run needs a use left but consumes none: a later rule of the source consumes it (v1 `deferSourceUse`, task G2c). */
      deferred?: boolean }
  | { type: 'consumeItem'; amount: NumberValue }
  | { type: 'roll'; dice: Dice; label?: string; as: string }
  | { type: 'chatRoll'; dice: Dice; label: string; as?: string }
  | { type: 'requestChatRoll'; label: string; count: NumberValue; sides?: number; keep?: number;
      base?: { label: string; value: NumberValue }; minimumCount?: number; unavailable?: string;
      /** A damage roll of this type; `bonus` is a flat amount added after the dice; `spent` names what paid for the dice. */
      damage?: 'magic' | 'physical'; bonus?: NumberValue; spent?: string;
      /** Task TX0b: the singular of `spent` ("handful of gold"), named when exactly one die was paid for; requires `spent`. */
      spentOne?: string;
      /** Shown on the posted roll's card under the source's name; `{result}` becomes the roll's total (task G2c). */
      consequence?: string;
      /** Task I5: substitutions for the consequence's other placeholders, formatted like `report.values` when the step runs. */
      values?: Record<string, Value>;
      /**
       * Task I5: the host rolls and posts the roll with the run's commit (one request, in its transaction) instead of the roll owner
       * posting it first, so a refused commit posts nothing. Action rules only; the consequence may also read `{fear}`, the GM's Fear
       * after the commit.
       */
      host?: true;
      /** The v1 action ID: the posted roll is also tagged `featureAction:<source key>:<action>`, as v1's host tags it (task G2c). */
      action?: string }
  | { type: 'require'; when: BooleanValue; unavailable: string }
  | { type: 'requestDamage'; dice?: Dice; damageType?: 'physical' | 'magic'; fixed?: boolean; extraDice?: number; spellcastCount?: boolean;
      /** The dialog opens as a critical hit when this is true (task G2c). */
      critical?: BooleanValue;
      /** A spell's damage: tagged `spelldamage` and titled by the rule's label, as v1's chat-card feature damage (task G2c). */
      spell?: boolean;
      /** `event`: the damage of the weapon of the roll the after-roll rule reacts to, instead of `dice` (task G2c). */
      weapon?: 'event';
      /** With `weapon`: the weapon's Proficiency dice use half the Proficiency, rounded up (v1 Glancing Blow). */
      halfProficiency?: boolean }
  | { type: 'table'; dice: Dice; outcomes: TableOutcome[]; as?: string }
  | { type: 'requestRoll'; trait?: string | Expression; attack?: boolean; reaction?: boolean;
      difficulty?: NumberValue; action?: string;
      /**
       * The ID of an action rule of the same source whose top-level `requestDamage` defines the roll's weapon (task G2c): the
       * roll carries that generated feature weapon, and its chat card's Damage button runs the rule as the attack's damage.
       */
      weapon?: string;
      /**
       * With `weapon`: the key of the effect a top-level `applyEffect` step of the same rule applies, whose own automation holds the
       * `weapon` rule (task G2e, v1's pending-effect attack damage). The chat Damage button runs that rule of the applied effect.
       */
      weaponEffect?: string;
      /**
       * Task Z4: whole numbers (0-1000000) the posted roll carries by name (`v2record:<name>:<n>` source tags), which after-roll rules
       * read for exactly that roll with `rollRecord(event.roll, "<name>")` (v1 `castTokens`: the spent tokens of one cast).
       */
      record?: Readonly<Record<string, NumberValue>>; as: string }
  | { type: 'requestAmount'; prompt: string; min: NumberValue; max: NumberValue; maxLimit?: number; as: string;
      inline?: boolean; unavailable?: string; costSuffix?: string; bonusSuffix?: string;
      default?: number; initialFrom?: 'attackFear'; submit?: string }
  | { type: 'experienceCost'; resource: 'stress'; multiplier: number }
  | { type: 'experienceRefund'; dice: Dice; diceText: string; min: number }
  | { type: 'rollDifficulty'; value: NumberValue }
  /** The roll uses this trait (a trait name) instead of the trait it names: its contribution and trait-keyed modifiers follow. */
  | { type: 'rollTrait'; trait: Value }
  | { type: 'rollModifier'; value?: NumberValue; dice?: RollModifierDice;
      /**
       * Task I4b: the ID of a pool whose dice these are (v1 `diceResource`). The roll owner marks the contribution with v1's
       * "Dice resource" note, and after-roll rules of any source read its dice as `event.roll.dice[].resource`.
       */
      diceResource?: string }
  | { type: 'outgoingDamage'; proficiency?: number; damageDie?: number; multiplier?: 2; magic?: boolean; maximizeDie?: boolean;
      combo?: true; matchingDice?: true; linkedDamage?: NumberValue;
      /** Task F4: `proficiency` applies only to a critical damage roll (the damage dialog's critical hit is set). */
      critical?: true;
      /**
       * Task H1: the lowest Proficiency the damage roll scales by while this option is selected: 0 counts the character's
       * unfloored Proficiency (never below 0) instead of the sheet's floor of 1 (v1 Deathrun's `deathrunProficiency`).
       */
      minimumProficiency?: 0;
      /**
       * Task I4b (v1 `rerollBelow`): a weapon damage roll carries the largest selected value as `damageRules.rerollBelow`, and the
       * host rerolls every damage die below it once while it rolls. Evaluated when the option is staged, like `linkedDamage`.
       */
      rerollBelow?: NumberValue }
  /**
   * Task F4: a bonus on the claimed roll reward (the Hope, and on a critical the Stress, the player claims from a successful roll
   * with Hope). Only in a roll-reward rule (`isRollRewardRule`): it is folded into the roll's one reward claim, never run as a trigger.
   * Task I8: `instead: true` marks an alternative claim: an optional after-roll rule of the roller (`isInsteadRewardRule`) whose
   * other steps are the reward, offered beside the claim button. Running it closes the roll's one reward claim in the same host
   * transaction as the rule's other changes, so the roll pays either the Hope claim or this reward, never both.
   */
  | { type: 'rollReward'; hope?: number; stress?: number; instead?: true }
  | { type: 'rollOutcome'; outcome: 'hope' | 'fear' }
  /**
   * Before a roll: advantage and Duality die settings. After a roll, the host applies `swap`, `bonus`, `reroll` and `extraDie` (task
   * G2e: an extra Hope or Fear die, the higher one is kept) to the posted roll; `repeat` makes the roll owner post the roll again as a
   * new roll (`die: 'hope'` only a new Hope die). `helperDie` (task K1, before a roll) is a helper's advantage die of `size`: the roll
   * counts as an advantage roll, the die is rolled beside the roller's own advantage die (when the roller also has advantage of their
   * own), and only the highest advantage die counts; when the roll has no advantage (cancelled by disadvantage) no die is rolled.
   */
  | { type: 'dualityDice'; operation: typeof DUALITY_OPERATIONS[number]; die?: 'hope' | 'fear' | 'duality';
      size?: number; value?: NumberValue; withAdvantage?: boolean; withDisadvantage?: boolean }
  | { type: 'editDice'; roll: Expression; operation: 'reroll' | 'double' | 'set' | 'remove';
      where: BooleanValue; value?: NumberValue; as?: string;
      /**
       * Task I4b: a posted-roll edit may also select Combo Strike dice and subtracted dice (v1's luck charm rerolls any die). The
       * Hope and Fear dice stay with `dualityDice`.
       */
      anyPool?: true }
  /**
   * Task H1 (multi-target dice): after a roll, the player picks `count` of the event roll's kept dice that `where` selects, and
   * the host posts the roll again as a new roll without them (no new faces; `label` replaces the roll's label, `consequence` is
   * its feature line under the source's name). At least one selected die must remain. `as` binds the number of selected dice
   * that remain in the new roll. See "Multi-target dice (H1)" in the schema reference.
   */
  | { type: 'repostRoll'; where: BooleanValue; count: number; prompt: string; label?: string; consequence?: string;
      unavailable?: string; as?: string }
  /**
   * Task I4b: the player picks dice of `roll` (those for which `where` holds, `die` in scope) in a dice picker that shows each die's
   * size, face and discarded state. Binds the chosen positions in `roll.dice` (`die.index`), ascending.
   */
  | { type: 'selectDice'; prompt: string; roll: Expression; where?: BooleanValue; min: NumberValue; max: NumberValue;
      maxLimit?: number; as: string }
  | { type: 'damageRoll'; dice: Dice; proficiency?: boolean; damageType?: string; as?: string }
  | { type: 'damageRules'; extraDice?: NumberValue; dropLowest?: NumberValue; maximumOnes?: boolean;
      proficiencyOnly?: boolean; onesAs?: number; onesBonus?: number; explode?: 'once' | 'repeat';
      typeChoice?: boolean; label?: string }
  /** `resource` (required exactly for `armorCost`) is what each marked Armor Slot costs (task L1). */
  | { type: 'adjustDamage'; operation: typeof DAMAGE_ADJUSTMENTS[number]; amount?: NumberValue; resource?: ResourceRef }
  /**
   * Task L1: the mitigation of a `damage.before` rule applies only when the code-owned damage resolution reaches this condition
   * (`severity`: the listed incoming severities; `minMarkedHp`: at least `amount` HP marked).
   */
  | { type: 'damageGate'; gate: typeof DAMAGE_GATES[number]; severity?: (typeof DAMAGE_SEVERITIES[number])[]; amount?: number }
  /**
   * Task L2a: the dice the code-owned damage resolution rolls for the mitigation of a `damage.before` rule (v1 `MitigationRoll`).
   * Without `success` their total reduces the damage, beside the damage reductions. With `success` each die at or above it is
   * a hit: the rule's `severity`, `hp`/`markedHp` and `saveArmor` adjustments are multiplied by the hits (`each`), or by 1 when
   * any die hits. `dice.count` sees `event.damage.markedHp` as the HP the damage marks at the stage that reads it (v1 `count:
   * "hp"`). `as` binds the dice the resolution counted (a roll value) for the rule's consequence steps.
   */
  | { type: 'damageDice'; dice: Dice; success?: number; each?: boolean; as?: string;
      /** Task L2b (v1 `hiddenRoll`): the dialog shows no faces and the host rolls the dice when the damage commits. */
      hidden?: boolean;
      /** Task L2b (v1 `reportRoll`): after the damage is applied the dialog posts the counted dice's total to the chat. */
      post?: boolean }
  | { type: 'weaponProfile'; label: string; trait: Trait; range: string; damage: Dice; damageType?: 'phys' | 'magic' }
  /**
   * Task F4: the source grants this active weapon while the character has no other active weapon (the first such source in sheet
   * order). `damage` is weapon damage text (`d8+d6`: every die scales with Proficiency). `trait` is a fixed trait or a declared
   * trait-enum state of the source holding the player's choice. `steps` (only `modify`) apply while the weapon is active.
   */
  | { type: 'generatedWeapon'; name: string; slot: 'Primary' | 'Secondary'; range: string; damage: string;
      damageType: 'phys' | 'magic'; hands: 1 | 2; tier: number; trait: Trait | { state: string }; steps?: Step[] }
  | { type: 'weaponRestriction'; trait: Trait; min?: number; max?: number }
  | { type: 'reloading'; dice: Dice; fail: number }
  | { type: 'tokenLight'; preset: 'torch'; rangeTiles?: number; color?: string; brightness?: number; flicker?: number;
      flickerSpeed?: number; castsShadows?: boolean; revealMode?: 'WHILE_LIT' | 'PERSISTENT' | 'NONE' }
  | { type: 'tokenMovement'; blocked: boolean }
  | { type: 'attach'; to: 'weapon' | 'armor';
      requires?: { noFeature?: boolean; range?: string; nameIncludes?: string[]; damageType?: 'phys' | 'magic' };
      trait?: Trait; feature?: { name: string; text: string }; automation?: Automation }
  /**
   * How the source changes a rest (task RD1, "Rest and downtime actions (RD1)" in the schema reference), read by the code-owned
   * rest resolution without running the rule. In a passive rule: `extraMoves` and `longMovesInShort` hold for every rest. In a rest
   * choice (an optional rule on a `rest.*` event): `extraMoves` while it is on, `rest` (offered only in that rest), `move` with
   * `bonus` (a `rest.move` choice: runs only after that move, which recovers `bonus` more) and `reroll` (every rest die is rolled
   * twice, the higher kept). In a downtime action rule: `rest`, `additional` (its own slot that uses none of the two moves),
   * `afterRefresh` (task J5: the move runs after the rest's own changes, loss, expiry and resets, as v1's post-rest brew),
   * `table` (rolled by the rest after the rule's steps), `craft` (the host adds that catalog consumable) and `forage` (the host
   * rolls the foraged consumable).
   */
  | { type: 'restConfig'; extraMoves?: number; longMovesInShort?: boolean; rest?: 'short' | 'long'; move?: string; bonus?: number;
      reroll?: true; additional?: true; afterRefresh?: true; table?: RestTable; craft?: string; forage?: true;
      /**
       * Task Z2 (v1 `castBeforeRest`, a `rest.started` choice only): the ID of an action rule (action timing) of the same source that
       * the rest dialog runs and commits, as the sheet runs that action, before it resolves the rest while the choice is on. The
       * rest then reads the refreshed sheet; it refuses to resolve while such a choice is still offered and on.
       */
      cast?: string }
  /**
   * A death-move declaration (`kind`, directly in an unconditional passive rule; `lifeWard` only in an effect) the code-owned death
   * resolution reads, with the source's `counter` a use of the option spends (task RD4); or a death-move action (`move`, directly in
   * an action rule), whose button opens the core death-move dialog with that move chosen.
   */
  | { type: 'deathMove'; kind?: typeof DEATH_MOVE_KINDS[number]; moves?: ('risk' | 'avoid')[]; bonus?: number; counter?: string;
      move?: typeof DEATH_MOVES[number];
      /** Task TX3c: a declaration's player-visible texts; which ones it must set depends on its kind (`DEATH_MOVE_TEXTS`). */
      texts?: DeathMoveTexts }
  | { type: 'choose'; prompt: string; options?: { id: string; label: string; condition?: BooleanValue; detail?: NumberValue }[];
      optionsFrom?: { collection: Expression; item: string; id: Expression; label: Expression; condition?: BooleanValue };
      min: NumberValue; max: NumberValue; maxLimit?: number; as: string;
      inline?: { default?: string | Expression; ariaLabel?: string } }
  /**
   * `from`: `connectedParty` (characters of connected players), `allActors` (every active character with a sheet) or `anyActor` (task
   * K8: every active actor, NPC tokens and characters without a sheet included, which are known by identity only: `sheetless`).
   */
  | { type: 'selectTargets'; prompt: string; from: 'connectedParty' | 'allActors' | 'anyActor'; includeSelf: boolean;
      min: NumberValue; max: NumberValue; maxLimit?: number; filter?: BooleanValue;
      /**
       * Task K8: select every candidate without asking (v1 `target: "party"` and `"allActors"`). Fewer candidates than `min` fail
       * as for a prompt; more than `max` fail the run (`choice`) instead of dropping any.
       */
      all?: true; as: string }
  | { type: 'selectEntities'; prompt: string; kind: string; min: NumberValue; max: NumberValue; maxLimit?: number;
      filter?: BooleanValue; as: string }
  | { type: 'let'; value: Value; as: string }
  | { type: 'branch'; condition: BooleanValue; then: Step[]; else?: Step[] }
  /** `index` (task Z3): also binds the item's zero-based position in the collection as `locals.<index>`. */
  | { type: 'forEach'; collection: Expression; item: string; index?: string; maxIterations: number; steps: Step[];
      collect?: Value; as?: string }
  | { type: 'call'; template: string; args: Record<string, Value>; as?: string }
  | { type: 'handler'; handler: string; args: Record<string, Value>; as?: string }
  | { type: 'applyEffect'; effect: Effect; target?: Expression; as?: string }
  /**
   * `fromSource` (task G3h): only the effects of that key the running source applied (v1 `equipEffect` removed only its own).
   * `self: true` (task Z3, instead of `key`, `target` and `fromSource`): ends the running effect instance itself, not every effect of
   * its key; only an effect's own rules can run it (any other source fails with code `context`).
   */
  | { type: 'removeEffect'; key: string; target?: Expression; fromSource?: true; self?: undefined }
  | { type: 'removeEffect'; self: true; key?: undefined; target?: undefined; fromSource?: undefined }
  /**
   * Task J0: asks how many entities to add to each `entityPool` of the active sources (at most `count` in all, within each pool's
   * maximum and its group's `groupMax`), adds them and runs each declaring source's `entities.summoned` rules. Action rules only.
   */
  | { type: 'summonEntities'; count: NumberValue; unavailable?: string }
  | { type: 'createEntity'; kind: string; name: string; stats: Record<string, NumberValue>; as: string }
  | { type: 'updateEntity'; entity: Expression; operation: 'set' | 'add'; stats: Record<string, NumberValue> }
  | { type: 'removeEntity'; entity: Expression }
  | { type: 'setMode'; group: string; mode: string; effect: Effect }
  | { type: 'clearMode'; group: string }
  | { type: 'report'; text: string; values?: Record<string, Value> }
  /**
   * Task K1 (`host-roll-modifier`): the rule is a way to Help an Ally. The sheet runs it from its core Help an Ally dialog, which
   * picks the ally; the commit names that ally, and the host gives the ally a one-use help effect whose before-roll option adds a
   * `helperDie` of at least `die` (raised by the helper's active `helpDie` declarations) to their next action roll (`spellcastOnly`:
   * their next Spellcast action roll). Directly in an action rule, at most one per rule. See "Help an Ally (K1)" in the schema reference.
   */
  | { type: 'helpAlly'; die: HelpDie; spellcastOnly?: true }
  /** Task K1: while the passive rule applies, help this character gives uses at least a d`die` advantage die (v1 `helpAllyDie`). */
  | { type: 'helpDie'; die: HelpDie }
  /**
   * Task K1: help this character gives also offers the ally each of the helper's Experiences, for 1 Hope of the ally (v1
   * `helpAllyExperience`). A host-read marker: directly in an unconditional passive rule.
   */
  | { type: 'helpExperiences' }
  /**
   * Task K1: the first help with a Hope cost this character gives while the source's counter `counter` has a use left spends that
   * use and gives the helper and the ally `amount` Evasion until the end of the scene (v1 `helpAllyEvasion`). A host-read marker:
   * directly in an unconditional passive rule; `counter` is a counter of the source with a literal maximum.
   */
  | { type: 'helpEvasion'; amount: number; counter: string }
  /**
   * Task I5: start a GM countdown of the session at `start` (a whole number from 1 to 100), named by `name` (formatted with
   * `values` like a report, at most 100 characters once formatted; the host clips longer names). Applied by the host batch.
   */
  | { type: 'startCountdown'; name: string; start: NumberValue; values?: Record<string, Value> }
  /**
   * Task J3 (card borrowing): asks the player to choose a domain card of another active character's loadout whose printed level
   * is at most `maxLevel` (a whole number from 1 to 12) and binds it as `{name, level, from}` to `as` (`from` is the lending
   * character's name). The host then gives the acting character's source a copy of the catalog card, ending the one it held before.
   * The source's own steps pay for it (the cost may read `results.<as>.level`) and report it. Action rules only, top level.
   */
  | { type: 'borrowCard'; prompt: string; maxLevel: number; as: string }
  /**
   * Task J4 (card vaulting): moves a domain card between the character's active loadout and its vault; the host applies it with
   * the run's commit. `vault` moves a loadout card to the vault: without `prompt` the card of the running source itself (a card
   * source, or the loadout card a borrowed source lives on), with `prompt` a loadout card the player picks. `permanent` marks the
   * vaulted card permanently vaulted (it can no longer return to the loadout); a character with a fixed testing loadout keeps the
   * card in place, marked. `swap` (requires `prompt`) asks for a vault card that is not permanently vaulted and exchanges it with
   * the source's own card in the loadout, without a Recall cost; a fixed testing loadout cannot swap. `as` binds the card that went
   * to the vault (`{name, level, domain}`).
   */
  /**
   * `locked` (task K8, only with `permanent`; v1 Resurrection's `resurrectionVaulted`): the host also keeps the card in the vault
   * against any later save of the sheet (`vaultLocked` on the card, `SplendorActions.preserveSave`).
   */
  | { type: 'moveCard'; operation: 'vault' | 'swap'; prompt?: string; permanent?: true; locked?: true; as?: string }
  /**
   * Task I6: replaces the acting character's ancestry with `ancestry` (a served ancestry name, or the character's own
   * `character.ancestry`, which may be a mixed "A / B") keeping only its feature `feature` (one of `ancestryFeatures(ancestry)`).
   * Core-owned: the heritage rows, the HP, Stress and Evasion creation grants and the effects of features the character loses
   * change as v1's `replaceAncestry` (rules.ts) changes them; the host applies it with the run's commit. Action rules only.
   */
  | { type: 'replaceAncestry'; ancestry: string | Expression; feature: string | Expression }
  /**
   * Task Z2 (v1 `ActionDef.refreshUses`): refreshes the limited uses of the acting character as if it had taken a rest: every
   * spent use whose reset period is `shortRest` or `rest` (`through: "long"`: also `longRest`) is cleared, on every source (v2
   * counters and the legacy `usage` map) except the running source itself. The host applies it with the run's commit. In an action
   * rule or a rest choice (which the rest dialog runs on the rest's copy of the sheet).
   */
  | { type: 'refreshUses'; through: 'short' | 'long' }
  /**
   * Task Z2 (v1 `restReroll`): rerolls the die of a posted rest report that the `rest.reported` rule was offered for
   * (`event.rest.die`) and keeps the higher result. The sheet rolls it; the host applies the kept value to the stored report and to
   * the resting character's track the die cleared, in the run's commit, and refuses a die already rerolled or changed (409).
   * Directly in a `rest.reported` rule only.
   */
  | { type: 'rerollRestDie'; keep: 'higher' }
  /**
   * Task Z5 (v1 `splendorAction: "invigoration"`): the player picks one spent limited use of the acting character or of another
   * character with a host-linked copy (`ActorSnapshot.spentUses`: a v1 `usage` entry or a v2 counter whose period is a rest, scene or
   * session) and that use is restored. It emits `{type: "restoreUse", source, holder, key, used, name}`; the host lowers that use by
   * one on the holder's live sheet in the run's commit, only from a rule that declares the step (403), and refuses a use that is no
   * longer spent as listed (409). In an action or after-roll rule.
   */
  | { type: 'restoreUse'; prompt: string };

/** Task Z5: a spent limited use of a character as its host-linked copy lists it (`restoreUse`; v1 Invigoration's listing). */
export interface SpentUse { key: string; name: string; text?: string; used: number; max: number; per: string }

/** Task Z2: the reset periods a `refreshUses` step clears (v1 `refreshUses`: a short rest's, or also a long rest's). */
export const REFRESH_PERIODS = { short: ['shortRest', 'rest'], long: ['shortRest', 'rest', 'longRest'] } as const;

/** The card a `moveCard` step binds. */
export const MOVED_CARD: ValueType = { object: { name: 'string', level: 'number', domain: 'string' } };

/** Task J1: a transformation form declaration (see the `form` step). */
export interface FormStep {
  type: 'form';
  group: string;
  name: string;
  tier: number;
  examples?: string;
  trait?: Trait;
  bonus?: number;
  evasion?: number;
  damage?: string;
  range?: string;
  advantages?: string[];
  features?: FormFeature[];
  evolved?: { maxTier: number; damage: number; trait: number; evasion: number; increaseDie?: true };
  hybrid?: { count: number; maxTier: number; advantages: number; features: number; stress: number };
}

export interface AutomationPresentation {
  hideProseControls?: boolean;
  spellcastDifficulty?: number;
  /**
   * Task RD3 (v1 `automaticRestUse`): the declared counter the card's own Spellcast roll spends by an automatic after-roll rule;
   * the sheet's prose Spellcast roll button is blocked while it has no use left (v1 blocked it likewise).
   */
  spellcastCounter?: string;
  /** Read-only displays of the number state `counter` of the first active effect with this name (a converted effect's key) (`cardOnly` keeps it off the sheet header). */
  effectCounters?: { label: string; effect: string; cardOnly?: boolean }[];
  /**
   * Task Z3 (v1 `Automation.dicePool`): dice-pool displays. Each lists the held effects of key `effect` as the dice of a pool named
   * `label` (a header vital and the quick-access card, "No dice rolled" when there is none), each die showing its saved binding
   * `face`, with the die effect's own sheet action rules as its controls. Effects of such a key are left out of the effects list.
   */
  dicePools?: { label: string; effect: string; face: string }[];
  /** `card`: resources show in the sheet header and on the compact source card, not repeated in the action row. */
  resourceLayout?: 'card';
  /**
   * Editable number fields of declared number states on the source row (task N2); blank clears an optional state. Task I3: an
   * enum state is a choice field (a select of its values); `once` (optional states only) shows the field read-only once it holds
   * a value, as v1's set-once choices.
   */
  stateFields?: { state: string; label: string; once?: true }[];
  /**
   * Task K4: names of the other features of the same source (same `source` text on the character, same catalog entry in the
   * compendium) this feature grants. Each is hydrated from the catalog onto a character that holds this feature but not it
   * (the stored copy's text refreshes), and `groupGrantedFeatures` nests the unambiguously matched ones under this feature on
   * the sheet, the quick-access list and the compendium. Class, subclass and heritage features only.
   */
  grantsFeatures?: string[];
  groupGrantedFeatures?: true;
}

/**
 * Whether `automation` is an automation block: an object with an own `rules` property. Stored data may carry other shapes
 * (automation without rules is not supported and never runs), so every reader of unvalidated sheet or catalog data checks this.
 */
export function isAutomation(automation: unknown): automation is Automation {
  return typeof automation === 'object' && automation !== null && !Array.isArray(automation) && Object.hasOwn(automation, 'rules');
}

export interface Automation {
  rules: Rule[];
  notes?: string[];
  texts?: Texts;
  presentation?: AutomationPresentation;
}

export interface Signature {
  parameters: Record<string, ValueType>;
  output?: ValueType;
}

export interface Template {
  id: string;
  parameters: Record<string, ValueType>;
  steps: Step[];
  returns?: { type: ValueType; value: Value };
}

// Content metadata is opaque JSON. Only these explicit source positions contain executable automation.
export interface CatalogSource extends Record<string, unknown> {
  name: string;
  automation?: Automation;
  features?: CatalogSource[];
  spells?: CatalogSource[];
}

export interface CatalogEntry extends CatalogSource {
  id: string;
}

export interface Catalog extends Record<string, unknown> {
  format: typeof CATALOG_FORMAT;
  version: typeof CATALOG_VERSION;
  category: Category;
  label?: string;
  entries: CatalogEntry[];
  templates?: Template[];
}

export interface TemplateLibrary extends Record<string, unknown> {
  format: typeof CATALOG_FORMAT;
  version: typeof CATALOG_VERSION;
  kind: 'templates';
  label?: string;
  templates: Template[];
}

export interface ValidationOptions {
  handlers?: Readonly<Record<string, Signature>>;
  /** Templates from shared libraries; they share one namespace with the catalog's own templates. */
  templates?: readonly Template[];
  /** When present, literal catalog references are checked against these IDs. */
  catalogs?: CatalogIds;
  /**
   * Task L3: the scalar types of a held effect instance's saved bindings (its `params`), which every source automation of the
   * catalog reads as `params` (the browser and the host validate an instance's automation as a one-entry catalog).
   */
  params?: Readonly<Record<string, 'number' | 'string' | 'boolean'>>;
}
