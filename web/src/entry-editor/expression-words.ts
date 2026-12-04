// Task CE2: every word the editor shows for formula patterns (expressions.ts), in one place so wording changes and searches find
// them: the names and help of the pattern kinds, the plain names of the quantities a number can be based on, the event fields,
// the roll results and the phrases of the "In plain words" summary. `{x}` placeholders are filled by expressions.ts.

import type { ConditionKind, NumberKind, Operator, RollOutcome } from './expressions';

export interface PatternWords { name: string; help: string }

/** The "Only if…" row kinds, as offered in the condition picker. */
export const CONDITION_KINDS: Readonly<Record<ConditionKind, PatternWords>> = {
  always: { name: 'Always', help: 'No condition: yes or no, fixed.' },
  all: { name: 'All of these', help: 'True only when every row below is true.' },
  any: { name: 'Any of these', help: 'True when at least one row below is true.' },
  compare: { name: 'Compare a number', help: 'A number of the character, the roll or this entry compared with another number, such as "Your tier is at least 2".' },
  outcome: { name: 'Roll result', help: 'How the roll turned out: a success, a failure, with Hope, with Fear or a critical success.' },
  flag: { name: 'Yes/no fact', help: 'A fact that is either true or not, such as "the roll uses a weapon".' },
  text: { name: 'Kind of roll, damage or event', help: 'A word that describes the roll, the damage or the event, such as "the damage is magic".' },
  tag: { name: 'Roll tag', help: 'The roll is of a kind (an attack, a spellcast, a reaction) or uses one of this entry\'s roll options.' },
  has: { name: 'Has an effect, feature or card', help: 'The character holds an effect, has a feature, or has a domain card.' },
  equipped: { name: 'Has equipped', help: 'The character has armor, a weapon or an item equipped (this one or any).' },
  picked: { name: 'Player picked', help: 'In an earlier "Ask the player to pick" step the player picked this option.' },
  custom: { name: 'Custom formula', help: 'A formula the editor cannot show as plain rows; edit it in the expert view.' },
};

/** The number sources: a fixed number, "based on…", "depends on…" or an expert formula. */
export const NUMBER_KINDS: Readonly<Record<NumberKind, PatternWords>> = {
  fixed: { name: 'A fixed number', help: 'Always the same number.' },
  based: { name: 'Based on…', help: 'A number of the character, the roll or this entry, optionally multiplied, with something added, or kept within limits.' },
  choice: { name: 'Depends on…', help: 'One number when a condition holds, another otherwise (for example by level).' },
  pick: { name: 'The option picked', help: 'A number for each option the player can pick in an earlier "Ask the player to pick" step.' },
  custom: { name: 'Custom formula', help: 'A formula the editor cannot show as plain controls; edit it in the expert view.' },
};

/** The steps of a "based on…" number, in plain words; `{x}` is the number so far, `{n}` the step's number. */
export const BASED_STEPS: Readonly<Record<string, { name: string; words: string; before?: string }>> = {
  times: { name: 'Multiplied by', words: '{x} × {n}', before: '{n} × {x}' },
  plus: { name: 'Plus', words: '{x} + {n}', before: '{n} + {x}' },
  minus: { name: 'Minus', words: '{x} − {n}', before: '{n} − {x}' },
  divide: { name: 'Divided by', words: '{x} ÷ {n}' },
  roundDown: { name: 'Rounded down', words: '{x}, rounded down' },
  roundUp: { name: 'Rounded up', words: '{x}, rounded up' },
  atLeast: { name: 'At least', words: '{x} (at least {n})' },
  atMost: { name: 'At most', words: '{x} (at most {n})' },
};

export const OPERATOR_WORDS: Readonly<Record<Operator, string>> = {
  '>=': 'is at least', '>': 'is more than', '<=': 'is at most', '<': 'is less than', '==': 'is', '!=': 'is not',
};

/** Words of the summary's formula phrases. */
export const FORMULA_WORDS = {
  compare: '{left} {operator} {right}',
  and: ' and ', or: ' or ', listJoin: ', ',
  /** A group inside another group. */
  bothGroup: 'both {items}', eitherGroup: 'either {items}',
  choice: '{then} if {when}, otherwise {otherwise}',
  /** The value of the option picked: "your Finesse if “Finesse” is picked, otherwise your Agility". */
  pick: '{cases}, otherwise {otherwise}', pickCase: '{value} if {option} is picked',
  textIs: '{field} is {value}', textIsNot: '{field} is not {value}',
  lowerText: '{field} (in any case)',
  quoted: '“{text}”',
  tagIs: 'the roll is {tag}', tagIsNot: 'the roll is not {tag}',
  tagged: 'tagged “{tag}”',
  option: 'the roll uses the option “{option}”', optionNot: 'the roll does not use the option “{option}”',
  anyOption: 'the roll uses one of this entry\'s roll options', anyOptionNot: 'the roll does not use that roll option',
  picked: 'the player picked {option}', pickedNot: 'the player did not pick {option}', aParticularOption: 'a particular option',
  stateHolds: '{state} includes {option}', stateHoldsNot: '{state} does not include {option}',
  hasEffect: 'you hold {effect}', hasEffectNot: 'you do not hold {effect}',
  hasEffectTag: 'you hold an effect tagged “{name}”', hasEffectTagNot: 'you hold no effect tagged “{name}”',
  hasFeature: 'you have the feature “{name}”', hasFeatureNot: 'you do not have the feature “{name}”',
  hasSheetFeature: 'your sheet lists the feature “{name}”', hasSheetFeatureNot: 'your sheet does not list the feature “{name}”',
  hasPool: 'you have the shared pool of another entry', hasPoolNot: 'you do not have the shared pool of another entry',
  hasCard: 'you have the domain card “{name}”', hasCardNot: 'you do not have the domain card “{name}”',
  inLoadout: 'the domain card “{name}” is in your loadout', inLoadoutNot: 'the domain card “{name}” is not in your loadout',
  equippedThis: 'this {item} is equipped', equippedThisNot: 'this {item} is not equipped',
  equippedAny: 'you have {item} equipped', equippedAnyNot: 'you have no {item} equipped',
  equippedNamed: 'you have the {item} “{name}” equipped', equippedNamedNot: 'you do not have the {item} “{name}” equipped',
  anEffect: 'an effect',
  result: 'the result of “{step}”', anEarlierResult: 'an earlier step\'s result', resultTotal: 'the total of {result}',
  param: 'a value given to this effect', paramNamed: 'the value “{name}” given to this effect',
  domainCards: 'the number of your {domain} cards in your loadout', domainCardsVault: 'the number of your {domain} cards (loadout and vault)',
  weaponDie: 'the die size of your {slot} weapon',
  training: 'how often your companion trained in “{option}”',
  listCount: 'the number of items in {result}', listSum: 'the sum of {result}',
  rollRecord: 'the roll\'s recorded “{name}”',
} as const;

/** The things a "based on…" number or a comparison reads, by quantity key (expressions.ts `quantityKey`). */
export const QUANTITY_WORDS: Readonly<Record<string, string>> = {
  level: 'your level', tier: 'your tier', fear: 'the GM\'s Fear',
  'stat:proficiency': 'your Proficiency', 'stat:spellcast': 'your Spellcast trait', 'stat:evasion': 'your Evasion',
  'stat:armorScore': 'your Armor Score', 'stat:majorThreshold': 'your Major threshold', 'stat:severeThreshold': 'your Severe threshold',
  'base:proficiency': 'your Proficiency before bonuses', 'base:spellcast': 'your Spellcast trait before bonuses',
  'trait:Agility': 'your Agility', 'trait:Strength': 'your Strength', 'trait:Finesse': 'your Finesse',
  'trait:Instinct': 'your Instinct', 'trait:Presence': 'your Presence', 'trait:Knowledge': 'your Knowledge',
  'baseTrait:Agility': 'your Agility before bonuses', 'baseTrait:Strength': 'your Strength before bonuses',
  'baseTrait:Finesse': 'your Finesse before bonuses', 'baseTrait:Instinct': 'your Instinct before bonuses',
  'baseTrait:Presence': 'your Presence before bonuses', 'baseTrait:Knowledge': 'your Knowledge before bonuses',
  'track:hp.marked': 'your marked HP', 'track:hp.max': 'your HP slots', 'track:hp.available': 'your unmarked HP',
  'track:stress.marked': 'your marked Stress', 'track:stress.max': 'your Stress slots', 'track:stress.available': 'your unmarked Stress',
  'track:armor.marked': 'your marked Armor Slots', 'track:armor.max': 'your Armor Slots', 'track:armor.available': 'your unmarked Armor Slots',
  'track:scars.marked': 'your scars', 'track:scars.max': 'your Hope slots before scars', 'track:scars.available': 'your Hope slots left after scars',
  'track:permanentHp.marked': 'your permanently marked HP', 'track:permanentHp.max': 'your HP slots (for permanent marks)',
  'track:permanentHp.available': 'your HP slots not permanently marked',
  'track:companionStress.marked': 'your companion\'s marked Stress', 'track:companionStress.max': 'your companion\'s Stress slots',
  'track:companionStress.available': 'your companion\'s unmarked Stress',
  'track:hope.current': 'your Hope', 'track:hope.max': 'your maximum Hope', 'track:gold.current': 'your gold',
  'free:hp': 'your HP slots minus marked HP', 'free:stress': 'your Stress slots minus marked Stress',
  'free:armor': 'your Armor Slots minus marked ones',
};

/**
 * The fields of an event or roll a rule can read (`event.<field>`), by field path. Numbers and words have a `name`; yes/no facts
 * a `yes` and a `no` phrase. expressions.test.ts checks that every field the validator's event scopes offer has words here.
 */
export const EVENT_FIELD_WORDS: Readonly<Record<string, { name?: string; yes?: string; no?: string }>> = {
  'roll.kind': { name: 'the kind of roll' },
  'roll.weapon': { yes: 'the roll uses a weapon', no: 'the roll uses no weapon' },
  'roll.magic': { yes: 'the roll is magic', no: 'the roll is not magic' },
  'roll.weaponName': { name: 'the roll\'s weapon' },
  'roll.weaponRange': { name: 'the range of the roll\'s weapon' },
  'roll.ownWeapon': { yes: 'the roll uses one of your own weapons', no: 'the roll does not use one of your own weapons' },
  'roll.damageSource': { name: 'what the damage roll is for' },
  'roll.spellCard': { name: 'the spell card of the roll' },
  'roll.spellDomain': { name: 'the domain of the roll\'s spell' },
  'roll.attackOutcome': { name: 'the result of the attack this damage belongs to' },
  'roll.total': { name: 'the roll\'s total' },
  'roll.hasDuality': { yes: 'the roll is a Duality roll', no: 'the roll is not a Duality roll' },
  'roll.hope': { name: 'the Hope die' },
  'roll.fear': { name: 'the Fear die' },
  'roll.critical': { yes: 'the roll is a critical success', no: 'the roll is not a critical success' },
  'roll.outcome': { name: 'the roll\'s result' },
  'roll.successKnown': { yes: 'the roll has a known Difficulty', no: 'the roll has no known Difficulty' },
  'roll.success': { yes: 'the roll succeeds', no: 'the roll does not succeed' },
  'roll.difficulty': { name: 'the roll\'s Difficulty' },
  'rest.kind': { name: 'the kind of rest' },
  'rest.move': { name: 'the rest move' },
  'rest.ally': { yes: 'the rest move is for an ally', no: 'the rest move is for yourself' },
  'rest.start.hp': { name: 'your marked HP when the rest started' },
  'rest.start.stress': { name: 'your marked Stress when the rest started' },
  'rest.start.armor': { name: 'your marked Armor Slots when the rest started' },
  'rest.start.hope': { name: 'your Hope when the rest started' },
  'rest.die.index': { name: 'the rest die\'s position' },
  'rest.die.expression': { name: 'the rest die' },
  'rest.die.value': { name: 'the rest die\'s result' },
  'damage.amount': { name: 'the damage' },
  'damage.severity': { name: 'the damage severity (1 minor, 2 major, 3 severe, 4 massive)' },
  'damage.markedHp': { name: 'the HP the damage marks' },
  'damage.markedHpWithout': { name: 'the HP the damage would have marked without this option' },
  'damage.armorMarked': { name: 'the Armor Slots the damage marked' },
  'damage.type': { name: 'the damage type' },
  'marked.count': { name: 'the HP just marked' },
  'marked.damage': { yes: 'the HP were marked by damage', no: 'the HP were not marked by damage' },
  'marked.stress': { name: 'the Stress just marked' },
  'action.source': { name: 'the action used' },
  'effect.key': { name: 'the effect' },
  'effect.kind': { name: 'the kind of effect' },
  'effect.cause': { name: 'what ended the effect' },
  'entities.resource': { name: 'where the creatures were added' },
  'entities.count': { name: 'how many creatures were summoned' },
  'armor.requested': { name: 'the Armor Slots asked to clear' },
  'armor.cleared': { name: 'the Armor Slots cleared' },
};

/** Fixed yes/no facts that are not event fields. */
export const FLAG_WORDS: Readonly<Record<'companionAvailable' | 'hasSpellcast', { yes: string; no: string }>> = {
  companionAvailable: { yes: 'your companion can act', no: 'your companion cannot act' },
  hasSpellcast: { yes: 'you have a Spellcast trait', no: 'you have no Spellcast trait' },
};

/** Plain words of known values of a word field (`event.<field> == "value"`); other values are quoted. */
export const TEXT_VALUE_WORDS: Readonly<Record<string, Readonly<Record<string, string>>>> = {
  'roll.kind': { damage: 'a damage roll', action: 'an action roll', reaction: 'a reaction roll', plain: 'a plain dice roll' },
  'roll.outcome': { hope: 'with Hope', fear: 'with Fear', critical: 'a critical success' },
  'roll.attackOutcome': { hope: 'with Hope', fear: 'with Fear', critical: 'a critical success' },
  'damage.type': { physical: 'physical', magic: 'magic' },
  'rest.kind': { short: 'a short rest', long: 'a long rest' },
  'effect.cause': { duration: 'its duration running out', lifecycle: 'one of its end conditions' },
};

/** The roll results a condition can check, by name (expressions.ts `ROLL_OUTCOMES`). */
export const OUTCOME_WORDS: Readonly<Record<RollOutcome, PatternWords>> = {
  success: { name: 'Succeeds', help: 'The roll succeeds, or it has no known Difficulty (a critical success always succeeds).' },
  failure: { name: 'Fails', help: 'The roll fails against a known Difficulty and is not a critical success.' },
  withHope: { name: 'With Hope', help: 'The Hope die is higher (not a critical success).' },
  withFear: { name: 'With Fear', help: 'The Fear die is higher (not a critical success).' },
  hopeOrCritical: { name: 'With Hope or critical', help: 'The roll is with Hope or a critical success.' },
  critical: { name: 'Critical success', help: 'A Duality roll whose two dice match.' },
  notCritical: { name: 'Duality roll, not critical', help: 'A Duality roll whose two dice do not match.' },
  diceDiffer: { name: 'Dice differ', help: 'A Duality roll whose Hope and Fear dice show different numbers.' },
  successNotCritical: { name: 'Succeeds without a critical', help: 'The roll succeeds (or has no known Difficulty) but is not a critical success.' },
  totalAtLeast: { name: 'Total or critical', help: 'The roll is a critical success or its total is at least a number.' },
};

/** The summary's words of a roll result (`{n}`: the total). */
export const OUTCOME_PHRASES: Readonly<Record<RollOutcome, string>> = {
  success: 'the roll succeeds (or has no known Difficulty)',
  failure: 'the roll fails',
  withHope: 'the roll is with Hope',
  withFear: 'the roll is with Fear',
  hopeOrCritical: 'the roll is with Hope or a critical success',
  critical: 'the roll is a critical success',
  notCritical: 'the Duality roll is not a critical success',
  diceDiffer: 'the Hope and Fear dice differ',
  successNotCritical: 'the roll succeeds without a critical',
  totalAtLeast: 'the roll is a critical success or totals at least {n}',
};

/** Roll tags in words ("the roll is {tag}"); other tags read "tagged “…”". */
export const TAG_WORDS: Readonly<Record<string, string>> = {
  attack: 'an attack', action: 'an action roll', reaction: 'a reaction roll', damage: 'a damage roll',
  spellcast: 'a Spellcast roll', spelldamage: 'spell damage', magicdamage: 'magic damage', reroll: 'a reroll',
};

/** The words of `equipped("<kind>", …)`. */
export const EQUIPMENT_WORDS: Readonly<Record<string, { one: string; any: string }>> = {
  armor: { one: 'armor', any: 'armor' }, weapons: { one: 'weapon', any: 'a weapon' }, items: { one: 'item', any: 'an item' },
};

export const SLOT_WORDS: Readonly<Record<string, string>> = { primary: 'primary', secondary: 'secondary' };

/**
 * Task CE7: the "Whose" dropdown of a field that names a character (whose track changes, who gets or loses an effect) and the
 * "List" of a "For each…" over picked characters, plus their words in the "In plain words" summary. `{n}`: the number of the
 * "Ask the player to pick characters" step.
 */
export const CHARACTER_WORDS = {
  you: 'you',
  picked: 'the picked character', pickedIn: 'the character picked in step {n}',
  each: 'each picked character', eachIn: 'each character picked in step {n}',
  list: 'the characters picked in step {n}', listAny: 'the picked characters',
  /** The summary: "The picked character gains 3 Hope.", "For each picked character:" / "That character gains 1 Hope." */
  summaryPicked: 'the picked character', summaryList: 'the picked characters', summaryEach: 'that character',
  forEachPicked: 'For each picked character:',
} as const;
