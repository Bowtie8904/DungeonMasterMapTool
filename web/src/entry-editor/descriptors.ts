// The entry editor's words for the automation format (docs/CATALOG_EDITOR.md, "Step descriptions"): one descriptor
// per trigger, event, step type and shared shape, with every field's plain name, help, kind and choices. The form renderer, the
// step picker, the "In plain words" summary and the disabled reasons are generated from this table, so this is the one place to
// change how the editor names things. These words are editor chrome: player-visible texts live in the catalogs (`texts`, step
// texts) and `dmmap-daggerheart/texts.json`, never here. `coverage.test.ts` fails when the JSON Schema gains a trigger, event,
// step or field without a descriptor here (or loses one this table still names).

import { REST_EVENTS, TRIGGER_EVENTS, type TriggerEvent } from '../automation/schema';
import type { ChoiceOption, EventDescriptor, FieldDescriptor, FieldKind, FieldTable, Placement, RuleContext, ShapeDescriptor,
  ShapeName, StepDescriptor, StepGroup, TriggerDescriptor } from './types';

// ---------------------------------------------------------------------------------------------------------------------------
// Helpers (data only)

const field = (name: string, kind: FieldKind, help: string, more: Partial<FieldDescriptor> = {}): FieldDescriptor =>
  ({ name, kind, help, ...more });
const opts = (...pairs: Array<[string | number, string, string?]>): ChoiceOption[] =>
  pairs.map(([value, label, help]) => ({ value, label, ...help !== undefined && { help } }));
const choice = (name: string, help: string, options: readonly ChoiceOption[], more: Partial<FieldDescriptor> = {}): FieldDescriptor =>
  field(name, 'choice', help, { options, ...more });
const advanced = (descriptor: FieldDescriptor): FieldDescriptor => ({ ...descriptor, advanced: true });

// ---------------------------------------------------------------------------------------------------------------------------
// Where rules run (placements). Consistent with the validator's context rules; `contexts.test.ts` checks every step against it.

const EVENT_CONTEXTS: RuleContext[] = TRIGGER_EVENTS.map(event => `event:${event}` as RuleContext);
const REST_CHOICES: RuleContext[] = REST_EVENTS.map(event => `event:${event}` as RuleContext);
/** Every rule that runs (all but passive rules). */
const RUNNING: RuleContext[] = ['action', 'downtime', 'rollBefore', 'rollAfter', 'claim', 'watch', ...EVENT_CONTEXTS];
const without = (list: readonly RuleContext[], ...remove: RuleContext[]) => list.filter(item => !remove.includes(item));
/** Rules whose steps the app applies itself and so allow only a few steps: an effect ending, an Armor clear. */
const LIFECYCLE: RuleContext[] = ['event:effect.expired', 'event:armor.cleared'];
/** Ordinary steps: every running rule but a claim and the two lifecycle rules. */
const ORDINARY: RuleContext[] = without(RUNNING, 'claim', ...LIFECYCLE);
const ACTIONS: RuleContext[] = ['action', 'downtime'];

const place = (contexts: readonly RuleContext[], reason: string, more: Omit<Partial<Placement>, 'in' | 'reason'> = {}): Placement =>
  ({ in: contexts, reason, ...more });
const ANYWHERE = place(ORDINARY, 'Not in an always-on behaviour, a claim, an effect ending or an Armor clear.');
const ANYWHERE_OR_CLAIM = place([...ORDINARY, 'claim'], 'Not in an always-on behaviour, an effect ending or an Armor clear.');
const DECLARATION = place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.',
  { unconditional: true, topLevel: true });
const PASSIVE = place(['passive'], 'Only in an always-on behaviour.');
const PASSIVE_TOP = place(['passive'], 'Only directly in an always-on behaviour, not inside another step.', { topLevel: true });
const BEFORE_ROLL = place(['rollBefore'], 'Only before a roll.');
const AFTER_ROLL = place(['rollAfter'], 'Only after a roll.');
const ROLLS = place(['rollBefore', 'rollAfter'], 'Only before or after a roll.');
const DAMAGE_BEFORE = place(['event:damage.before'], 'Only when the character is about to take damage.');
const ACTION_ONLY = place(ACTIONS, 'Only in an action the player uses.');
/** An inline control of the roll dialog or the incoming-damage dialog, before the rule's other steps. */
const IN_DIALOG = place(['rollBefore', 'event:damage.before'], 'Only before a roll or when about to take damage, before the other steps.', { topLevel: true });

// ---------------------------------------------------------------------------------------------------------------------------
// Shared choices

export const TRAIT_OPTIONS = opts(['Agility', 'Agility'], ['Strength', 'Strength'], ['Finesse', 'Finesse'], ['Instinct', 'Instinct'],
  ['Presence', 'Presence'], ['Knowledge', 'Knowledge']);

/** Core tracks a resource picker offers (`{track}`), besides the entry's own resources. */
export const TRACK_OPTIONS = opts(['hope', 'Hope'], ['stress', 'Stress'], ['hp', 'HP'], ['armor', 'Armor Slots'], ['gold', 'Gold'],
  ['scars', 'Scars', 'Crossed-out Hope slots.'], ['permanentHp', 'permanently marked HP'],
  ['companionStress', 'companion\'s Stress', 'The Stress of the character\'s companion.']);

/** The one-of form of a track whose name is plural ("1 Armor Slot"); the others read the same for one and many. */
export const TRACK_ONE: Readonly<Record<string, string>> = { armor: 'Armor Slot', scars: 'Scar' };

/**
 * Nouns of the summary's amounts (`{amount*noun}`), for one and for many: "1 use", "2 uses". An unlabelled shared
 * pool or resource of this entry counts points of it.
 */
export const NOUNS: Readonly<Record<string, { one: string; many: string }>> = {
  use: { one: 'use', many: 'uses' },
  time: { one: 'time', many: 'times' },
  die: { one: 'die', many: 'dice' },
  extraDie: { one: 'extra die', many: 'extra dice' },
  character: { one: 'character', many: 'characters' },
  creature: { one: 'creature', many: 'creatures' },
  trainingPick: { one: 'more companion training pick', many: 'more companion training picks' },
  extraMove: { one: 'extra move', many: 'extra moves' },
  hpSlot: { one: 'HP slot', many: 'HP slots' },
  stressSlot: { one: 'Stress slot', many: 'Stress slots' },
  domainCard: { one: 'domain card', many: 'domain cards' },
  armorSlot: { one: 'Armor Slot', many: 'Armor Slots' },
  stress: { one: 'Stress', many: 'Stress' },
  hp: { one: 'HP', many: 'HP' },
  poolPoint: { one: 'point of the shared pool', many: 'points of the shared pool' },
  resourcePoint: { one: 'point of this entry\'s resource', many: 'points of this entry\'s resource' },
};

export const STAT_OPTIONS = opts(['evasion', 'Evasion'], ['armorScore', 'Armor Score'], ['majorThreshold', 'Major threshold'],
  ['severeThreshold', 'Severe threshold'], ['thresholds', 'both damage thresholds'], ['proficiency', 'Proficiency'],
  ['loadoutMax', 'loadout size', 'How many domain cards fit in the loadout.'], ['traits', 'every trait'],
  ['trait.Agility', 'Agility'], ['trait.Strength', 'Strength'], ['trait.Finesse', 'Finesse'], ['trait.Instinct', 'Instinct'],
  ['trait.Presence', 'Presence'], ['trait.Knowledge', 'Knowledge']);

/** A reset period in "per …" form ("1 per long rest"). */
export const PERIOD_SHORT: Readonly<Record<string, string>> = { rest: 'rest', shortRest: 'short rest', longRest: 'long rest', scene: 'scene', session: 'session' };

export const PERIOD_OPTIONS = opts(['rest', 'every rest'], ['shortRest', 'every short rest'], ['longRest', 'every long rest'],
  ['scene', 'every scene'], ['session', 'every session']);

export const DURATION_OPTIONS = opts(['manual', 'until removed'], ['rest', 'until the next rest'],
  ['shortRest', 'until the next short rest'], ['longRest', 'until the next long rest'], ['scene', 'until the scene ends'],
  ['session', 'until the session ends'], ['permanent', 'permanently']);

const WEAPON_DAMAGE_TYPE = opts(['phys', 'physical'], ['magic', 'magic']);
const SLOT_OPTIONS = opts(['Primary', 'primary weapon'], ['Secondary', 'secondary weapon']);
const HANDS_OPTIONS = opts([1, 'one-handed'], [2, 'two-handed']);
const HELP_DIE_OPTIONS = opts([4, 'd4'], [6, 'd6'], [8, 'd8'], [10, 'd10'], [12, 'd12'], [20, 'd20'], [100, 'd100']);
const ACTIVATION_OPTIONS = opts(['automatic', 'always', 'It happens on its own.'], ['optional', 'the player may choose it'],
  ['required', 'the player must pick it', 'Only before a roll: one of the required choices must be picked.']);

const ICON_OPTIONS = opts(['cond_bleeding', 'Bleeding'], ['cond_blessed', 'Blessed'], ['cond_blinded', 'Blinded'],
  ['cond_burning', 'Burning'], ['cond_charmed', 'Charmed'], ['cond_concentrating', 'Concentrating'], ['cond_dead', 'Dead'],
  ['cond_deafened', 'Deafened'], ['cond_exhaustion', 'Exhaustion'], ['cond_frightened', 'Frightened'], ['cond_grappled', 'Grappled'],
  ['cond_hasted', 'Hasted'], ['cond_hidden', 'Hidden'], ['cond_incapacitated', 'Incapacitated'], ['cond_invisible', 'Invisible'],
  ['cond_paralyzed', 'Paralyzed'], ['cond_petrified', 'Petrified'], ['cond_poisoned', 'Poisoned'], ['cond_prone', 'Prone'],
  ['cond_raging', 'Raging'], ['cond_restrained', 'Restrained'], ['cond_slowed', 'Slowed'], ['cond_stunned', 'Stunned'],
  ['cond_unconscious', 'Unconscious']);

/** Fixed roll kinds a roll trigger reacts to (`on`); `source:<tag>` (one feature's or card's own roll) is entered as custom. */
export const ROLL_ON_OPTIONS = opts(['any', 'any roll'], ['duality', 'an action or reaction roll', 'Any Duality roll.'],
  ['action', 'an action roll'], ['reaction', 'a reaction roll'], ['attack', 'an attack roll'], ['damage', 'a damage roll'],
  ['spellcast', 'a Spellcast roll'], ['trait', 'a roll with a trait'], ['trait:Agility', 'an Agility roll'],
  ['trait:Strength', 'a Strength roll'], ['trait:Finesse', 'a Finesse roll'], ['trait:Instinct', 'an Instinct roll'],
  ['trait:Presence', 'a Presence roll'], ['trait:Knowledge', 'a Knowledge roll']);

/** "you make", "an ally makes": who rolls, by a roll trigger's `audience`. */
export const AUDIENCE_OPTIONS = opts(['self', 'you'], ['ally', 'an ally'], ['any', 'anyone'], ['otherPlayer', 'another player']);
export const AUDIENCE_SUBJECT: Readonly<Record<string, string>> =
  { self: 'you make', ally: 'an ally makes', any: 'anyone makes', otherPlayer: 'another player makes' };

// ---------------------------------------------------------------------------------------------------------------------------
// Events

export const EVENTS: Readonly<Record<TriggerEvent, EventDescriptor>> = {
  'rest.started': { name: 'Rest starts', when: 'when a rest starts', help: 'A rest choice offered as the rest begins, before the moves.', example: { category: 'consumables', entry: 'potion-of-stability' } },
  'rest.move': { name: 'Rest move', when: 'when a rest move is taken', help: 'A rest choice offered with each downtime move.', example: { category: 'consumables', entry: 'pipeweed' } },
  'rest.completed': { name: 'Rest done', when: 'when a rest is completed', help: 'A rest choice offered when the moves are done.', example: { category: 'armor', entry: 'dormant-sigil-armor' } },
  'rest.ended': { name: 'Rest ended', when: 'when a rest has ended', help: 'A rest choice offered after the rest is over.', example: { category: 'items', entry: 'insomniacs-periapt' } },
  'rest.reported': { name: 'Rest report', when: 'when a rest report is posted', help: 'A button on the posted rest report, for example to reroll one of its dice. Always optional.', example: { category: 'communities', entry: 'duneborne' } },
  'scene.ended': { name: 'Scene ends', when: 'when the scene ends', help: 'Runs when the GM ends the scene.' },
  'session.started': { name: 'Session starts', when: 'when a session starts', help: 'Runs at the start of a play session.', example: { category: 'classes', entry: 'warrior-call-of-the-slayer-foundation' } },
  'damage.before': { name: 'About to take damage', when: 'when you are about to take damage', help: 'A choice in the incoming-damage dialog: reduce, prevent or pay for the damage.', example: { category: 'ancestries', entry: 'aetheris' } },
  'damage.after': { name: 'Took damage', when: 'after you took damage', help: 'Runs after incoming damage was applied.', example: { category: 'domain-cards', entry: 'blood-touched' }, note: 'Only on a domain card, not in an effect.' },
  'damage.dealt': { name: 'Dealt damage', when: 'when you deal damage', help: 'Runs when the character deals damage.' },
  'hp.marked': { name: 'HP marked', when: 'when you mark HP', help: 'Runs when the character marks Hit Points.' },
  'action.used': { name: 'Action used', when: 'when you use an action', help: 'Runs when the character uses an action.' },
  'attack.made': { name: 'Attack made', when: 'when you make an attack', help: 'Runs when the character attacks.' },
  'effect.applied': { name: 'Effect gained', when: 'when an effect is applied to you', help: 'Runs when an effect is applied to the character.' },
  'effect.expired': { name: 'This effect ends', when: 'when this effect runs out', help: 'Runs when this effect expires. Only changes HP, Stress, Hope, Armor or a resource by a fixed amount, and reports.', example: { category: 'domain-cards', entry: 'wild-surge' }, note: 'Only "Change" steps with a fixed amount and "Tell the table" steps without values.' },
  'effect.removed': { name: 'Effect removed', when: 'when an effect is removed from you', help: 'Runs when an effect is removed from the character.' },
  'entities.summoned': { name: 'Summoned', when: 'when creatures are summoned into this pool', help: 'Runs when a summon adds creatures to this entry\'s pool.', example: { category: 'classes', entry: 'summoner-theurgy-mastery' } },
  'armor.cleared': { name: 'Armor cleared', when: 'when Armor Slots of this armor are cleared', help: 'Runs when this armor\'s Armor Slots are cleared. Only changes HP, Stress or Hope by a fixed amount.', example: { category: 'armor', entry: 'reservoir-plate' }, note: 'Only on armor, and only "Change" steps of HP, Stress or Hope by a fixed amount.' },
};

const EVENT_OPTIONS = (events: readonly TriggerEvent[]): ChoiceOption[] => events.map(event => ({ value: event, label: EVENTS[event].name }));
const END_EVENT_LIST: TriggerEvent[] = ['rest.started', 'rest.move', 'rest.completed', 'scene.ended', 'session.started', 'damage.before',
  'damage.after', 'damage.dealt', 'hp.marked', 'action.used', 'attack.made', 'effect.applied', 'effect.removed'];

// ---------------------------------------------------------------------------------------------------------------------------
// Triggers ("When")

export const TRIGGERS: Readonly<Record<'passive' | 'action' | 'roll' | 'event' | 'watch' | 'claim', TriggerDescriptor>> = {
  passive: {
    name: 'Always on', help: 'Applies while the character has this: bonuses, uses, resources and other settings.',
    example: { category: 'ancestries', entry: 'aetheris' }, fields: {}, defaults: {},
  },
  action: {
    name: 'When the player uses it', help: 'A button the player presses on the sheet or in the chat.',
    example: { category: 'ancestries', entry: 'aetheris' },
    fields: {
      timing: choice('When', 'When the player can use it.', opts(['action', 'any time'], ['downtime', 'as a downtime move'],
        ['rest', 'during a rest'])),
      visibility: choice('Where', 'Where the button is offered.', opts(['sheet', 'on the character sheet'], ['chat', 'in the chat'],
        ['both', 'on the sheet and in the chat'])),
      offer: advanced(field('Offer when an ally takes damage', 'toggle', 'Also offered on another character\'s incoming-damage chat report.')),
    },
    defaults: {},
  },
  roll: {
    name: 'Before or after a roll', help: 'An option in the roll dialog (before) or a button on the posted roll (after).',
    example: { category: 'ancestries', entry: 'aetheris' },
    fields: {
      phase: choice('Before or after', 'Before: an option while the roll is set up. After: a button on the posted roll.',
        opts(['before', 'before the roll'], ['after', 'after the roll'])),
      on: choice('Which roll', 'The kind of roll it reacts to, or the roll of one particular feature or card (set in expert view).',
        ROLL_ON_OPTIONS),
      activation: choice('Who decides', 'Whether it always happens or the player chooses it.', ACTIVATION_OPTIONS),
      audience: choice('Whose roll', 'Whose rolls it reacts to.', AUDIENCE_OPTIONS),
      scope: choice('With which weapon', 'Only rolls with a certain weapon.', opts(['any', 'any weapon or none'],
        ['sourceWeapon', 'this weapon'], ['primaryWeapon', 'the primary weapon'], ['secondaryWeapon', 'the secondary weapon'],
        ['anyWeapon', 'any weapon'])),
      weaponClassifiers: field('Weapon kinds', 'list', 'Only rolls with an own weapon that has at least one of these classifiers (such as arrows, ammunition or firearm; see the Classifiers of a weapon). Leave empty for every weapon or none.', { item: 'id' }),
      defaultOn: field('Ticked by default', 'toggle', 'The option starts ticked in the roll dialog (optional choices only).'),
      repeatable: advanced(field('Can be used again on the same roll', 'toggle', 'After a roll: may be claimed more than once per roll.')),
      group: advanced(field('Shared claim group', 'name', 'After a roll: rules in the same group share one claim per roll.')),
      groupScope: advanced(choice('Group shared by', 'Whether the claim group is shared by this entry or by the whole character.',
        opts(['source', 'this entry'], ['actor', 'the whole character']))),
    },
    defaults: { phase: 'before', on: 'any', activation: 'optional' },
  },
  event: {
    name: 'When something happens', help: 'Runs when the game reports something: a rest, incoming damage, a session start.',
    example: { category: 'ancestries', entry: 'aetheris' },
    fields: {
      event: choice('What happens', 'The game event it reacts to.', EVENT_OPTIONS(TRIGGER_EVENTS)),
      activation: choice('Who decides', 'Rest choices and incoming damage only: whether it always happens or the player chooses it.',
        ACTIVATION_OPTIONS),
      defaultOn: field('Ticked by default', 'toggle', 'The choice starts ticked (optional choices only).'),
    },
    defaults: { event: 'damage.before', activation: 'optional' },
  },
  watch: {
    name: 'When something becomes true', help: 'Watches the character and runs when a condition starts or stops being true.',
    example: { category: 'armor', entry: 'blacksignal-harness' },
    fields: {
      condition: field('Condition', 'formula', 'What is watched: something that is either true or not (changed in expert view).'),
      edge: choice('Runs when it', 'Whether it runs when the condition starts or stops being true.',
        opts(['enter', 'becomes true'], ['exit', 'stops being true'])),
      given: advanced(field('Only while', 'formula', 'It only counts while this is true (changed in expert view).')),
    },
    defaults: { condition: { expr: 'false' }, edge: 'enter' },
  },
  claim: {
    name: 'When another character claims it', help: 'A button another character presses on a chat report this entry posted.',
    example: { category: 'classes', entry: 'bard-troubadour-foundation' },
    fields: {
      exclusive: field('Only one character can claim it', 'toggle', 'The first claim closes it for everyone else.'),
      sourceOnly: field('Only the posting character', 'toggle', 'Only the character who posted the report may claim it.'),
      invitedBy: advanced(field('Offered by', 'id', 'The card or feature that offers this claim.')),
      opens: advanced(field('Opens an action', 'group', 'After the claim, the claimant can use an action of the effect it gave them.', {
        fields: {
          effect: field('Effect', 'name', 'Which effect the claim gives.'),
          feature: field('Feature number', 'whole', 'Which of that effect\'s features: 0 is the first, 1 the second, and so on.'),
          rule: field('Action', 'id', 'The action of that feature.', { ref: 'rule' }),
        },
      })),
    },
    defaults: {},
  },
};

// ---------------------------------------------------------------------------------------------------------------------------
// Shared shapes

const TEXT_FIELDS: FieldTable = {
  button: field('Button', 'text', 'The button on the sheet.'),
  blocked: field('Why it is unavailable', 'text', 'Shown when the button cannot be used.'),
  chatButton: field('Chat button', 'text', 'The button in the chat.'),
  roll: field('Roll title', 'text', 'The title of the roll it asks for.'),
  reportTitle: field('Report title', 'text', 'The title of the chat report.'),
  report: field('Report lines', 'list', 'The lines of the chat report, in place of the list of what it did. Leave empty to list what it did; a line of just {effects} puts that list back in. The cost line always comes first.', { item: 'text' }),
  name: field('Option name', 'text', 'The option\'s name in the roll or damage dialog.'),
  option: field('Option text', 'text', 'The option\'s label in the dialog.'),
  optionNote: field('Option note', 'text', 'A small note under the option.'),
  applied: field('Breakdown line', 'text', 'How its bonus is named in the roll breakdown.'),
  doubled: field('Doubled damage label', 'text', 'How the doubling is named in the damage breakdown.'),
  combo: field('Combo dice label', 'text', 'How the Combo Dice are named in the damage breakdown.'),
};

export const SHAPES: Readonly<Record<ShapeName, ShapeDescriptor>> = {
  rule: {
    name: 'Behaviour', help: 'One thing the entry does: when it happens, only if…, the steps, and what players see.',
    fields: {
      id: advanced(field('Internal name', 'id', 'Links other parts of the entry to this behaviour. Generated for new behaviours.')),
      trigger: field('When', 'group', 'When the behaviour happens.'),
      condition: field('Only if', 'condition', 'The behaviour only happens while this is true.'),
      label: field('Name', 'name', 'The behaviour\'s name in notices and reports.'),
      description: field('Description', 'text', 'A longer explanation shown with the behaviour.'),
      texts: field('What players see', 'group', 'Buttons, titles and labels.', { shape: 'texts' }),
      presentation: advanced(field('Display', 'group', 'How the sheet shows it.', { shape: 'rulePresentation' })),
      followUp: advanced(field('Follow-up action', 'id', 'An action of this entry offered on its chat report.', { ref: 'rule' })),
      invite: advanced(field('Claims on the report', 'group', 'Claims other characters may take from the chat report.', { shape: 'invite' })),
      steps: field('Do', 'steps', 'What happens, in order.'),
    },
  },
  texts: { name: 'What players see', help: 'Every text players see of this behaviour.', fields: TEXT_FIELDS },
  rulePresentation: {
    name: 'Display', help: 'How the sheet and dialogs show the behaviour.',
    fields: {
      hidden: field('Hidden', 'toggle', 'Not shown as a button on the sheet.'),
      cardOnly: field('Only on the card', 'toggle', 'Shown only on the card, not in the sheet\'s action list.'),
      keepItem: field('Keep the item', 'toggle', 'Using it does not use up the item.'),
      confirm: field('Confirmation question', 'text', 'Asked before it runs.'),
      selectionGroup: field('Pick one of', 'name', 'Before a roll: only one option of this group can be ticked.'),
      optionValue: field('Option value', 'number', 'Before a roll: the number the option row shows.'),
      optionDice: field('Option dice', 'dice', 'Before a roll: the dice the option row shows.', { shape: 'dice' }),
      mergeRollModifier: field('Merge into the roll bonus', 'toggle', 'Before a roll: its bonus joins the roll\'s own bonus line.'),
      optionId: field('Option id', 'id', 'Before a roll or incoming damage: names the option for "unless" ends.'),
      optionOwnUses: field('Option has its own uses', 'toggle', 'Before a roll: the option counts its own uses.'),
      noReport: field('No chat report', 'toggle', 'Posts no chat report when used. Also set in the behaviour\'s Chat report section.'),
      explicitReport: field('Only its own report lines', 'toggle', 'The chat report shows only what it spends and its "Tell the table" lines. Also set in the behaviour\'s Chat report section.'),
      chatButton: choice('Chat button style', 'How its chat card button looks; overrides the automatic style. Also set in the behaviour\'s What players see section.',
        opts(['primary', 'primary'], ['secondary', 'secondary'], ['tertiary', 'tertiary'])),
      sheetButton: choice('Sheet button style', 'How its sheet button looks (primary when not set). Not for a behaviour in a button menu.',
        opts(['primary', 'primary'], ['secondary', 'secondary'], ['tertiary', 'tertiary'])),
      menu: field('In button menu', 'id', 'Its sheet button becomes an entry of this button menu (the entry\'s Display: Button menus).', { ref: 'actionMenu' }),
    },
  },
  invite: {
    name: 'Claims on the report', help: 'Other characters claim these from the chat report.',
    fields: {
      rules: field('Claims offered', 'list', 'The claim behaviours of this entry offered on the report.', { item: 'id', ref: 'rule' }),
      allowSourceOwner: field('The poster may claim too', 'toggle', 'The character who posted the report can claim as well.'),
      maxClaims: field('At most', 'number', 'How many characters may claim.'),
      excludeSourceActor: field('Not the poster', 'toggle', 'The posting character cannot claim.'),
    },
  },
  automation: {
    name: 'Automation', help: 'The behaviours of an entry, effect or feature.',
    fields: {
      rules: field('Behaviours', 'list', 'Each behaviour of this automation.', { shape: 'rule' }),
      notes: field('Notes', 'list', 'Notes for the GM; they do nothing.', { item: 'text' }),
      texts: advanced(field('Shared texts', 'group', 'No longer read: every behaviour sets its own texts.', { shape: 'texts' })),
      presentation: advanced(field('Display', 'group', 'How the sheet shows this entry.', { shape: 'automationPresentation' })),
    },
  },
  automationPresentation: {
    name: 'Entry display', help: 'How the sheet shows the entry as a whole.',
    fields: {
      hideProseControls: field('Hide text buttons', 'toggle', 'Hides the buttons the sheet makes from the card text.'),
      spellcastDifficulty: field('Spellcast difficulty', 'decimal', 'The difficulty the card\'s Spellcast roll shows.'),
      spellcastCounter: field('Spellcast uses', 'id', 'The uses counter the card\'s Spellcast roll spends.', { ref: 'counter' }),
      effectCounters: field('Effect counters', 'list', 'Counts of an effect shown on the card.', {
        fields: {
          label: field('Label', 'name', 'Shown next to the count.'),
          effect: field('Effect', 'name', 'Which effect is counted.'),
          cardOnly: field('Only on the card', 'toggle', 'Shown only on the card.'),
        },
      }),
      dicePools: field('Dice pools', 'list', 'Dice held by an effect, shown on the card.', {
        fields: {
          label: field('Label', 'name', 'Shown with the dice.'),
          effect: field('Effect', 'name', 'Which effect holds the dice.'),
          face: field('Face value', 'resultName', 'The effect value holding the die\'s face.'),
        },
      }),
      resourceLayout: field('Resources on the card', 'toggle', 'Shows the resources as a card instead of a row.'),
      actionMenus: field('Button menus', 'list', 'Sheet buttons that open a menu of behaviours (their Display: In button menu).', {
        fields: {
          id: field('Internal name', 'id', 'Names the menu for its behaviours.'),
          label: field('Label', 'name', 'The menu button\'s text.'),
          style: choice('Style', 'How the menu button looks (primary when not set).',
            opts(['primary', 'primary'], ['secondary', 'secondary'], ['tertiary', 'tertiary'])),
        },
      }),
      grantsFeatures: field('Granted features', 'list', 'Features this entry grants, by name.', { item: 'name' }),
      groupGrantedFeatures: field('Group granted features', 'toggle', 'Shows granted features grouped under the entry.'),
      stateFields: field('Editable values', 'list', 'Saved values the player can edit on the sheet.', {
        fields: {
          state: field('Saved value', 'id', 'The saved value (a "Saved value" step) edited here.', { ref: 'state' }),
          label: field('Label', 'name', 'The field\'s label.'),
          once: field('Set only once', 'toggle', 'Read-only once it holds a value.'),
        },
      }),
    },
  },
  effect: {
    name: 'Effect', help: 'A condition or bonus put on a character, with its own name, duration and automation.',
    fields: {
      key: advanced(field('Internal name', 'name', 'Identifies the effect, so other steps can end or count it.')),
      name: field('Name', 'name', 'The effect\'s name on the sheet.'),
      kind: choice('Kind', 'Helpful or harmful.', opts(['buff', 'helpful'], ['debuff', 'harmful'])),
      duration: field('Lasts', 'duration', 'How long the effect lasts.', { options: DURATION_OPTIONS }),
      stacking: choice('If applied again', 'What happens when the effect is applied again.', opts(
        ['stack', 'add another copy'], ['replaceSource', 'replace the copy from this entry'], ['replaceKey', 'replace any copy'],
        ['replaceSourceEverywhere', 'replace this entry\'s copy on every character',
          'Only from an action, a roll or a claim.'])),
      group: advanced(field('Effect group', 'id', 'Applying it first removes the character\'s other effects of this group.')),
      tags: advanced(field('Tags', 'list', 'Tags other formulas can look for ("name" or "name:value").', { item: 'name' })),
      text: field('Text', 'text', 'The effect\'s description. Words in {curly braces} are filled in from its values.'),
      bindings: advanced(field('Values', 'values', 'Values worked out when the effect is applied, usable as {placeholders}.')),
      ends: field('Ends when', 'list', 'Events that end the effect early.', { shape: 'effectEnd' }),
      while: field('Only while', 'condition', 'The effect ends as soon as this is no longer true.'),
      requiresSourceEffect: advanced(field('Needs the source\'s effect', 'name', 'Ends when the character who applied it loses this effect.')),
      onlineCondition: field('Token condition', 'group', 'The condition icon shown on the character\'s token.', {
        fields: {
          id: field('Condition id', 'id', 'Identifies the condition on the token.'),
          iconId: choice('Icon', 'The icon on the token.', ICON_OPTIONS),
        },
      }),
      automation: field('While it lasts', 'automation', 'Behaviours of the effect while the character has it.', { shape: 'automation' }),
      linked: advanced(field('Also gives', 'group', 'A second effect given to the party or to the holder of an item while this one lasts.', {
        fields: {
          to: choice('To', 'Who gets the linked effect.', opts(['party', 'the whole party'], ['itemHolder', 'whoever holds the item'])),
          effect: field('Linked effect', 'effect', 'The effect they get.', { shape: 'effect' }),
          item: field('Item', 'group', 'The item the linked effect follows.', {
            fields: {
              name: field('Item name', 'name', 'The item\'s name.'),
              note: field('Item note', 'text', 'A note shown with the item.'),
              image: field('Item picture', 'text', 'The picture of the item (a path inside the app).'),
            },
          }),
        },
      })),
      // The Elemental Aura: Earth bonus.
      partyGrant: advanced(field('Gives the party', 'group', 'While a character has this effect, every party character has a copy of another effect they cannot remove.', {
        fields: {
          effect: field('Effect for the party', 'effect', 'The effect each party character gets, one per character who has this one.', { shape: 'effect' }),
          dismiss: field('Why it cannot be removed', 'text', 'Shown on the copy\'s Remove button.'),
        },
      })),
      lockedHp: advanced(field('Locked HP', 'number', 'HP slots the effect keeps marked.')),
      weapon: advanced(field('Weapon', 'group', 'A weapon the effect gives.', { shape: 'effectWeapon' })),
      features: advanced(field('Features', 'list', 'Features the effect gives.', { shape: 'effectFeature' })),
      transformation: advanced(field('Transformation', 'group', 'Marks the effect as a transformation.', {
        fields: { label: field('Form name', 'name', 'The form\'s name.') },
      })),
    },
  },
  effectEnd: {
    name: 'Ends when', help: 'An event that ends the effect.',
    fields: {
      event: choice('Event', 'What ends the effect.', EVENT_OPTIONS(END_EVENT_LIST)),
      when: field('Only if', 'condition', 'Only ends it when this is true.'),
      count: field('After how many times', 'whole', 'Ends after the event happened this many times.'),
      actor: choice('Whose event', 'Whether the holder\'s or the applying character\'s event counts.',
        opts(['holder', 'the holder\'s'], ['source', 'the applying character\'s'])),
      unlessOption: advanced(field('Unless option', 'id', 'Not when the damage option with this id was chosen.')),
    },
  },
  dice: {
    name: 'Dice', help: 'A number of dice, their size and a flat bonus.',
    fields: {
      count: field('How many', 'number', 'How many dice.'),
      sides: field('Die size', 'number', 'Sides of each die (6 for a d6).'),
      bonus: field('Plus', 'number', 'A flat number added.'),
    },
  },
  rollModifierDice: {
    name: 'Dice', help: 'Dice added to (or taken from) the roll.',
    fields: {
      count: field('How many', 'number', 'How many dice.'),
      sides: field('Die size', 'number', 'Sides of each die (6 for a d6).'),
      bonus: field('Plus', 'number', 'A flat number added.'),
      subtract: field('Subtract', 'toggle', 'The dice are subtracted from the roll (a penalty die). Only before a roll.', { placement: BEFORE_ROLL }),
    },
  },
  effectWeapon: {
    name: 'Weapon', help: 'A weapon an effect gives.',
    fields: {
      name: field('Name', 'name', 'The weapon\'s name.'),
      trait: choice('Trait', 'The trait it attacks with.', TRAIT_OPTIONS),
      damage: field('Damage', 'text', 'Damage dice such as "d8+2".'),
      damageType: choice('Damage type', 'Physical or magic damage.', WEAPON_DAMAGE_TYPE),
      range: field('Range', 'name', 'Melee, Very Close, Close, Far or Very Far.'),
      slot: choice('Slot', 'Primary or secondary weapon.', SLOT_OPTIONS),
      hands: choice('Hands', 'One- or two-handed.', HANDS_OPTIONS),
      tier: field('Tier', 'whole', 'The weapon\'s tier (1-4).'),
    },
  },
  effectFeature: {
    name: 'Feature', help: 'A feature an effect gives.',
    fields: {
      name: field('Name', 'name', 'The feature\'s name.'),
      text: field('Text', 'text', 'The feature\'s text.'),
      automation: field('Automation', 'automation', 'The feature\'s behaviours.', { shape: 'automation' }),
    },
  },
  formFeature: {
    name: 'Form feature', help: 'A feature of a transformation form.',
    fields: {
      name: field('Name', 'name', 'The feature\'s name.'),
      text: field('Text', 'text', 'The feature\'s text.'),
      automation: field('Automation', 'automation', 'The feature\'s behaviours.', { shape: 'automation' }),
      ends: field('Ends when', 'list', 'Events that end the form.', { shape: 'effectEnd' }),
    },
  },
  companionOption: {
    name: 'Companion training', help: 'A training option the companion can learn.',
    fields: {
      id: advanced(field('Internal name', 'id', 'Identifies the option.')),
      name: field('Name', 'name', 'The option\'s name.'),
      text: field('Text', 'text', 'The option\'s text.'),
      max: field('Can be taken', 'whole', 'How many times it can be taken.'),
      choose: choice('Player picks', 'Something the player picks with it.', opts(['experience', 'an Experience'], ['attack', 'an attack'])),
      stat: choice('Raises', 'The companion stat it raises.', opts(['hope', 'Hope'], ['stress', 'Stress slots'], ['evasion', 'Evasion'])),
      value: field('By', 'whole', 'How much it raises the stat.'),
      armored: field('Armored', 'toggle', 'The companion can take a hit for the character with armor.'),
      rescue: field('Rescue', 'toggle', 'The companion can come to the character\'s rescue.'),
      automation: field('Automation', 'automation', 'Behaviours while the option is trained.', { shape: 'automation' }),
    },
  },
};

// ---------------------------------------------------------------------------------------------------------------------------
// Steps ("Do")

export const STEP_GROUPS: Readonly<Record<StepGroup, { name: string; help: string }>> = {
  costs: { name: 'Costs and resources', help: 'Spend, gain or change Hope, Stress, HP, Armor, uses and items.' },
  roll: { name: 'Rolls', help: 'Change a roll, ask for a roll or roll dice.' },
  effects: { name: 'Effects and reports', help: 'Give or remove effects, tell the table what happened.' },
  choices: { name: 'Ask the player', help: 'Let the player pick an option, a number or a target.' },
  flow: { name: 'Checks and logic', help: 'Only continue if…, do something for each…, remember a value.' },
  declarations: { name: 'Uses and resources', help: 'Declare uses per rest, resources and saved values.' },
  damage: { name: 'Damage', help: 'Change incoming damage or damage dice.' },
  equipment: { name: 'Weapons, armor and items', help: 'Weapon profiles, attachments, lights and similar settings.' },
  rest: { name: 'Rest and death', help: 'Rest choices, downtime moves and death moves.' },
  class: { name: 'Class mechanics', help: 'Rare mechanics of particular classes and cards.' },
  expert: { name: 'Expert', help: 'Templates and registered handlers.' },
};

/** The step types most of the maintained catalog is made of, first in the step picker. */
export const COMMON_STEPS = ['spend', 'rollModifier', 'applyEffect', 'report', 'change', 'use', 'counter', 'modify', 'consumeItem',
  'require', 'branch', 'dualityDice', 'removeEffect'] as const;

/**
 * Starter texts the editor writes into a new item, as explicit values the GM sees and changes (like the steps' `defaults`): the
 * label of an option added to "Ask the player to pick" (`{n}`: its number).
 */
export const STARTER_TEXTS = { option: 'Option {n}' } as const;

const resultName = (help = 'Later steps read the result under this name.') => field('Remember as', 'resultName', help);
const prompt = (help = 'The question the player sees.') => field('Question', 'name', help);
const dice = (name = 'Dice', help = 'The dice to roll.') => field(name, 'dice', help, { shape: 'dice' });
const minMax = {
  min: field('At least', 'number', 'The fewest the player must pick.'),
  max: field('At most', 'number', 'The most the player may pick.'),
  maxLimit: advanced(field('Upper limit', 'whole', 'With a calculated "at most": the largest it can be.')),
};

export const STEPS: Readonly<Record<string, StepDescriptor>> = {
  // Costs and resources
  spend: {
    name: 'Spend', group: 'costs', help: 'Pay a cost: spend Hope or gold, mark Stress, HP or Armor, or use points of a resource. If it cannot be paid, nothing happens.',
    example: { category: 'ancestries', entry: 'aetheris' },
    fields: {
      resource: field('What', 'resource', 'What is spent.'),
      amount: field('How much', 'number', 'How much is spent.'),
      preview: advanced(field('Shown cost', 'number', 'Before a roll: the cost the option row shows instead of the amount.',
        { placement: place(['rollBefore'], 'Only directly in a before-roll behaviour.', { topLevel: true }) })),
    },
    defaults: { resource: { track: 'hope' }, amount: 1 },
    summary: 'Spend {amount*resource}.',
    placement: ANYWHERE_OR_CLAIM,
  },
  change: {
    name: 'Change', group: 'costs', help: 'Gain Hope or gold, clear or mark Stress, HP or Armor, or set a resource to a value.',
    example: { category: 'ancestries', entry: 'firbolg' },
    fields: {
      resource: field('What', 'resource', 'What changes.'),
      operation: choice('How', 'Gain, clear, mark or set.', opts(['gain', 'gain'], ['clear', 'clear'], ['mark', 'mark'], ['set', 'set to'])),
      amount: field('How much', 'number', 'How much; "all" clears or marks everything.', { options: opts(['all', 'all']) }),
      target: field('Whose', 'formula', 'Another character whose track changes (the character itself when empty).', { character: 'one' }),
      as: resultName('Later steps read how much actually changed under this name.'),
    },
    defaults: { resource: { track: 'hope' }, operation: 'gain', amount: 1 },
    summary: '{operation|how} {amount*resource}[ for {target}].',
    variants: [
      { when: 'operation', is: ['set'], summary: 'Set {resource}[ for {target}] to {amount}.' },
      { when: ['target', 'operation'], summary: '{target} {operation|does} {amount*resource}.' },
    ],
    phrases: { operation: { gain: 'Gain', clear: 'Clear', mark: 'Mark', set: 'Set to' }, 'operation|does': { gain: 'gains', clear: 'clears', mark: 'marks' } },
    placement: place([...ORDINARY, 'claim', ...LIFECYCLE], 'Not in an always-on behaviour.'),
  },
  use: {
    name: 'Use up a use', group: 'costs', help: 'Uses one of a limited number of uses (declared with "Uses per …"). When none are left, the behaviour cannot be used.',
    example: { category: 'ancestries', entry: 'aetheris' },
    fields: {
      counter: field('Uses', 'id', 'Which limited uses (set up with a "Uses per …" step).', { ref: 'counter' }),
      deferred: advanced(field('Only check', 'toggle', 'Only checks that a use is left; a later behaviour uses it.')),
    },
    defaults: { counter: 'uses' },
    summary: 'Use it once ({counter}).',
    variants: [{ when: 'deferred', summary: 'Check that a use is left ({counter}).' }],
    placement: ANYWHERE,
  },
  consumeItem: {
    name: 'Use up the item', group: 'costs',
    help: 'Removes units of this item from the inventory after it was used. A weapon is one unit: using it up removes the weapon.',
    example: { category: 'consumables', entry: 'abyssal-sap' },
    fields: { amount: field('How many', 'number', 'How many units are used up.') },
    defaults: { amount: 1 },
    summary: 'Use up {amount} of this item.',
    placement: place(ORDINARY, 'Only for items, consumables and weapons, in a behaviour that runs.',
      { categories: ['items', 'consumables', 'weapons'] }),
  },
  gainItem: {
    name: 'Gain an item', group: 'costs', help: 'Adds one unit of a catalog consumable or item to the character\'s inventory.',
    example: { category: 'items', entry: 'cloak-of-the-master-baker' },
    fields: { item: field('Item', 'name', 'The name of the consumable or item gained.') },
    defaults: { item: 'Minor Health Potion' },
    summary: 'Gain one {item}.',
    placement: ACTION_ONLY,
  },
  changeFear: {
    name: 'Change the GM\'s Fear', group: 'costs', help: 'The GM gains Fear, loses Fear or has it set.',
    example: { category: 'armor', entry: 'brightnerv-vest' },
    fields: {
      operation: choice('How', 'Gain, clear or set.', opts(['gain', 'gain'], ['clear', 'clear'], ['set', 'set to'])),
      amount: field('How much', 'number', 'How much Fear.'),
    },
    defaults: { operation: 'gain', amount: 1 },
    summary: 'The GM {operation|how} {amount} Fear.',
    phrases: { operation: { gain: 'gains', clear: 'clears', set: 'sets their Fear to' } },
    placement: ANYWHERE,
  },
  setState: {
    name: 'Set a saved value', group: 'costs', help: 'Stores a value (declared with "Saved value") or clears it.',
    example: { category: 'classes', entry: 'guardian' },
    fields: {
      state: field('Saved value', 'id', 'Which saved value.', { ref: 'state' }),
      value: field('New value', 'value', 'The value stored.'),
      clear: field('Clear it', 'toggle', 'Removes the stored value (optional saved values only).'),
    },
    defaults: { state: 'value', value: 0 },
    summary: 'Set {state}[ to {value}][{clear|clear}].',
    phrases: { clear: { true: ' (clear it)' } },
    placement: ANYWHERE,
  },
  grant: {
    name: 'Grant slots or a stat', group: 'costs', help: 'Adds HP or Stress slots, Hope, Armor or a stat: while the character has this, or permanently.',
    example: { category: 'domain-cards', entry: 'vitality' },
    fields: {
      stat: choice('What', 'What is granted.', [...STAT_OPTIONS, ...opts(['hp', 'HP slots'], ['stress', 'Stress slots'], ['hope', 'Hope slots'],
        ['armor', 'Armor Slots'])]),
      amount: field('How much', 'number', 'How much is granted.'),
      lifetime: choice('For how long', 'While the character has this (always-on behaviours) or permanently (other behaviours).', [
        { value: 'source', label: 'while the character has this', placement: place(['passive'], 'Only in an always-on behaviour.') },
        { value: 'permanent', label: 'permanently', placement: place(without(ORDINARY, 'claim'), 'Not in an always-on behaviour.') },
      ]),
      record: advanced(field('Recorded on', 'formula', 'A permanent effect of this run that records the grant, so it can be undone.')),
    },
    defaults: { stat: 'evasion', amount: 1, lifetime: 'source' },
    summary: 'Grant {+amount} {stat} {lifetime}.',
    placement: place(['passive', ...ORDINARY], 'Not in a claim, an effect ending or an Armor clear.'),
  },
  modify: {
    name: 'Bonus to a stat', group: 'costs', help: 'Adds to Evasion, Armor Score, thresholds, Proficiency or a trait while the character has this.',
    example: { category: 'ancestries', entry: 'earthkin' },
    fields: {
      stat: choice('Stat', 'Which stat.', STAT_OPTIONS),
      value: field('By', 'number', 'How much is added (negative to lower it).'),
    },
    defaults: { stat: 'evasion', value: 1 },
    summary: '{+value} to {stat}.',
    variants: [{ when: 'value', formula: true, summary: 'Add {value} to {stat}.' }],
    placement: PASSIVE,
  },
  // Rolls
  rollModifier: {
    name: 'Add to the roll', group: 'roll', help: 'Adds a number or dice to the roll.',
    example: { category: 'ancestries', entry: 'centaur' },
    fields: {
      value: field('Number', 'number', 'A flat number added (negative to subtract).'),
      dice: field('Dice', 'dice', 'Dice added to the roll.', { shape: 'rollModifierDice' }),
      diceResource: advanced(field('Dice belong to', 'id', 'Before a roll: marks the dice as dice of this pool.', { ref: 'pool', placement: BEFORE_ROLL })),
    },
    defaults: { value: 1 },
    summary: 'Add[ {value}][ {dice}] to the roll.',
    variants: [
      { when: ['dice', 'value'], summary: 'Add {dice} and {value} to the roll.' },
      { when: 'value', negative: true, summary: 'Subtract {-value} from the roll.' },
    ],
    placement: ROLLS,
  },
  dualityDice: {
    name: 'Change the Duality dice', group: 'roll', help: 'Advantage, disadvantage, a bigger or extra die, a bonus, a swap or a reroll of the Hope and Fear dice.',
    example: { category: 'ancestries', entry: 'birdfolk' },
    fields: {
      operation: choice('Change', 'What happens to the dice.', [
        { value: 'advantage', label: 'roll with advantage', placement: BEFORE_ROLL },
        { value: 'disadvantage', label: 'roll with disadvantage', placement: BEFORE_ROLL },
        { value: 'ignoreDisadvantage', label: 'ignore disadvantage', placement: BEFORE_ROLL },
        { value: 'advantageDie', label: 'use a bigger advantage die', placement: BEFORE_ROLL },
        { value: 'disadvantageDie', label: 'use a bigger disadvantage die', placement: BEFORE_ROLL },
        { value: 'replaceDie', label: 'replace the Hope or Fear die', placement: BEFORE_ROLL },
        { value: 'helperDie', label: 'add a helper\'s advantage die', placement: BEFORE_ROLL },
        { value: 'extraDie', label: 'add an extra Hope or Fear die' },
        { value: 'bonus', label: 'add to the Hope or Fear die', placement: AFTER_ROLL },
        { value: 'swap', label: 'swap the Hope and Fear dice', placement: AFTER_ROLL },
        { value: 'reroll', label: 'reroll a die', placement: AFTER_ROLL },
        { value: 'repeat', label: 'roll again', placement: AFTER_ROLL },
      ]),
      die: choice('Which die', 'The Hope die, the Fear die or both.', opts(['hope', 'the Hope die'], ['fear', 'the Fear die'], ['duality', 'both Duality dice'])),
      size: field('Die size', 'whole', 'Sides of the new or extra die.'),
      value: field('By', 'number', 'How much is added to the die.'),
      withAdvantage: advanced(field('With advantage', 'toggle', 'A repeated roll has advantage.')),
      withDisadvantage: advanced(field('With disadvantage', 'toggle', 'A repeated roll has disadvantage.')),
    },
    defaults: { operation: 'advantage' },
    summary: '{operation}[ ({die})][, d{size}][, +{value}].',
    variants: [
      { when: ['operation', 'die', 'size'], is: ['replaceDie'], summary: 'Replace {die} with a d{size}.' },
      { when: ['operation', 'size'], is: ['advantageDie'], summary: 'Use a d{size} as the advantage die.' },
      { when: ['operation', 'size'], is: ['disadvantageDie'], summary: 'Use a d{size} as the disadvantage die.' },
      { when: ['operation', 'die', 'value'], is: ['bonus'], summary: 'Add {+value} to {die}.' },
      { when: ['operation', 'die'], is: ['reroll'], summary: 'Reroll {die}.' },
      { when: ['operation', 'die'], is: ['repeat'], summary: 'Roll {die} again.' },
    ],
    placement: ROLLS,
  },
  rollOutcome: {
    name: 'Change the outcome', group: 'roll', help: 'Makes a roll count as rolled with Hope or with Fear (not on a critical).',
    example: { category: 'ancestries', entry: 'aetheris' },
    fields: { outcome: choice('Counts as', 'The new outcome.', opts(['hope', 'rolled with Hope'], ['fear', 'rolled with Fear'])) },
    defaults: { outcome: 'hope' },
    summary: 'The roll counts as {outcome}.',
    placement: AFTER_ROLL,
  },
  rollTrait: {
    name: 'Roll with another trait', group: 'roll', help: 'The roll uses another trait.',
    example: { category: 'domain-cards', entry: 'versatile-fighter' },
    fields: { trait: choice('Trait', 'The trait used instead.', TRAIT_OPTIONS) },
    defaults: { trait: 'Agility' },
    summary: 'Roll with {trait} instead.',
    placement: BEFORE_ROLL,
  },
  rollDifficulty: {
    name: 'Change the difficulty', group: 'roll', help: 'Changes the difficulty of the roll.',
    fields: { value: field('Difficulty', 'number', 'The new difficulty.') },
    defaults: { value: 10 },
    summary: 'The difficulty is {value}.',
    placement: BEFORE_ROLL,
  },
  experienceCost: {
    name: 'Pay for an Experience with Stress', group: 'roll', help: 'Using an Experience costs Stress instead of Hope.',
    example: { category: 'classes', entry: 'wizard-school-of-knowledge-foundation' },
    fields: {
      resource: field('Paid with Stress', 'toggle', 'The Experience is paid with Stress.'),
      multiplier: field('Times', 'decimal', 'How many Stress per Experience bonus.'),
    },
    defaults: { resource: 'stress', multiplier: 1 },
    summary: 'Experiences cost Stress (×{multiplier}) instead of Hope.',
    placement: place(['rollBefore'], 'Only directly in a before-roll behaviour, once.', { topLevel: true }),
  },
  outgoingDamage: {
    name: 'Change the damage you deal', group: 'roll', help: 'Extra Proficiency dice, a bigger die, double damage, magic damage, Combo dice and similar.',
    example: { category: 'classes', entry: 'assassin-executioners-guild-foundation' },
    fields: {
      proficiency: field('Extra Proficiency', 'whole', 'Adds this many Proficiency dice.'),
      damageDie: field('Damage die', 'whole', 'Uses this damage die (sides).'),
      multiplier: field('Double damage', 'toggle', 'Doubles the damage.'),
      magic: field('Magic damage', 'toggle', 'The damage is magic.'),
      maximizeDie: field('Maximize one die', 'toggle', 'One damage die counts as its maximum.'),
      combo: field('Combo dice', 'toggle', 'Starts a Combo Strike.'),
      matchingDice: field('Double matching dice', 'toggle', 'Matching damage dice are doubled.'),
      linkedDamage: advanced(field('Linked damage', 'number', 'Damage carried on to the damage roll.')),
      critical: field('Only on a critical', 'toggle', 'The extra Proficiency counts only on a critical hit.'),
      minimumProficiency: advanced(field('Proficiency can drop to 0', 'toggle', 'Proficiency is not raised to 1.')),
      rerollBelow: advanced(field('Reroll dice below', 'number', 'Damage dice below this are rerolled once.')),
    },
    defaults: { proficiency: 1 },
    summary: 'Damage: {settings}.',
    placement: place(['rollBefore'], 'Only directly in a before-roll behaviour, once.', { topLevel: true }),
  },
  rollReward: {
    name: 'Extra reward for the roll', group: 'roll', help: 'Adds Hope (or Stress on a critical) to the roll\'s reward, or offers another reward instead.',
    example: { category: 'classes', entry: 'brawler-juggernaut-mastery' },
    fields: {
      hope: field('Extra Hope', 'whole', 'Hope added to the reward.'),
      stress: field('Extra Stress cleared', 'whole', 'Stress added to the reward on a critical.'),
      instead: field('Instead of the reward', 'toggle', 'The other steps are a reward chosen instead of the Hope.'),
    },
    defaults: { hope: 1 },
    summary: 'The roll\'s reward[ gives {hope} more Hope][ clears {stress} more Stress][{instead|instead}].',
    variants: [{ when: ['hope', 'stress'], summary: 'The roll\'s reward gives {hope} more Hope and clears {stress} more Stress[{instead|instead}].' }],
    phrases: { instead: { true: ': the other steps are offered instead' } },
    placement: place(['rollAfter'], 'Only directly in an automatic after-roll behaviour for your own roll.', { topLevel: true }),
  },
  editDice: {
    name: 'Change dice of a roll', group: 'roll', help: 'Rerolls, doubles, sets or removes the dice of a roll that match a condition.',
    example: { category: 'classes', entry: 'sorcerer-primal-origin-foundation' },
    fields: {
      roll: field('Roll', 'formula', 'Which roll.'),
      operation: choice('Change', 'What happens to the dice.', opts(['reroll', 'reroll'], ['double', 'double'], ['set', 'set'], ['remove', 'remove'])),
      where: field('Which dice', 'condition', 'Only dice for which this is true.'),
      value: field('To', 'number', 'The new face (set only).'),
      as: resultName(),
      anyPool: advanced(field('Also Combo and penalty dice', 'toggle', 'Combo Strike and subtracted dice can be changed too.')),
    },
    defaults: { roll: { expr: 'event.roll' }, operation: 'reroll', where: true },
    summary: '{operation} the dice of {roll} where {where}[ to {value}].',
    placement: ANYWHERE,
  },
  repostRoll: {
    name: 'Post the roll again without some dice', group: 'roll', help: 'The player removes dice from the posted roll and it is posted again.',
    example: { category: 'domain-cards', entry: 'deathrun' },
    fields: {
      where: field('Which dice', 'condition', 'Dice the player may remove.'),
      count: field('How many', 'whole', 'How many dice are removed.'),
      prompt: prompt(),
      label: field('Roll label', 'name', 'The new roll\'s label.'),
      consequence: field('Result line', 'text', 'A line shown on the new roll; {result} is its total.'),
      unavailable: field('Why it is unavailable', 'text', 'Shown when no dice can be removed.'),
      as: resultName(),
    },
    defaults: { where: true, count: 1, prompt: 'Choose a die to remove' },
    summary: 'Remove {count*die} ("{prompt}") and post the roll again.',
    placement: AFTER_ROLL,
  },
  requestRoll: {
    name: 'Ask for a Duality roll', group: 'roll', help: 'Opens a Duality roll for the player: an action, an attack or a reaction.',
    example: { category: 'ancestries', entry: 'drakona' },
    fields: {
      trait: choice('Trait', 'The trait rolled.', [...TRAIT_OPTIONS, ...opts(['highest', 'the highest trait'], ['spellcast', 'the Spellcast trait'],
        ['beastform', 'the Beastform trait'])]),
      attack: field('Attack', 'toggle', 'It is an attack roll.'),
      reaction: field('Reaction', 'toggle', 'It is a reaction roll.'),
      difficulty: field('Difficulty', 'number', 'The roll\'s difficulty.'),
      action: advanced(field('Action tag', 'id', 'Tags the roll so other behaviours can react to it.')),
      weapon: advanced(field('Damage action', 'id', 'An action of this entry whose damage the roll offers.', { ref: 'rule' })),
      weaponEffect: advanced(field('From the effect', 'name', 'The damage action belongs to the effect this behaviour applies.')),
      record: advanced(field('Numbers carried', 'numbers', 'Numbers the posted roll carries for later behaviours.')),
      as: resultName(),
    },
    defaults: { trait: 'Agility', as: 'roll' },
    summary: 'Ask for a roll[ with {trait}][ against difficulty {difficulty}].',
    variants: [
      { when: 'attack', summary: 'Ask for an attack roll[ with {trait}][ against difficulty {difficulty}].' },
      { when: 'reaction', summary: 'Ask for a reaction roll[ with {trait}][ against difficulty {difficulty}].' },
    ],
    placement: ACTION_ONLY,
  },
  requestChatRoll: {
    name: 'Roll dice in the chat', group: 'roll', help: 'Posts a plain roll of dice to the chat, such as a resource roll or a feature\'s damage.',
    example: { category: 'ancestries', entry: 'centaur' },
    fields: {
      label: field('Label', 'name', 'The roll\'s label.'),
      count: field('How many dice', 'number', 'How many dice.'),
      sides: field('Die size', 'whole', 'Sides of each die.'),
      keep: advanced(field('Keep highest', 'whole', 'Keeps only this many of the highest dice.')),
      base: advanced(field('Base value', 'group', 'A named number added before the dice.', {
        fields: { label: field('Label', 'name', 'The base value\'s name.'), value: field('Value', 'number', 'The base value.') },
      })),
      minimumCount: advanced(field('At least', 'whole', 'Fewer dice than this make it unavailable.')),
      unavailable: field('Why it is unavailable', 'text', 'Shown when there are too few dice.'),
      damage: choice('Damage', 'Makes it a damage roll.', opts(['physical', 'physical damage'], ['magic', 'magic damage'])),
      bonus: field('Plus', 'number', 'A flat number added (resource or damage rolls).'),
      takeDamage: field('Anyone can take it', 'toggle', 'A damage roll every player can answer with Take damage, like an adversary\'s.'),
      direct: field('Direct damage', 'toggle', 'Armor Slots cannot reduce the damage taken from it (needs "Anyone can take it").'),
      spent: advanced(field('Spent unit', 'name', 'Makes it a resource roll: "<count> <unit>".')),
      spentOne: advanced(field('Spent unit (one)', 'name', 'The unit for a count of 1.')),
      consequence: field('Result line', 'text', 'A line shown on the roll; {result} is its total.'),
      values: advanced(field('Values for the {curly braces}', 'values', 'What fills the result line\'s other words in {curly braces}.')),
      host: advanced(field('Rolled by the host', 'toggle', 'The host rolls and posts it with the action.', { placement: place(['action'], 'Only in an action.') })),
      action: advanced(field('Action tag', 'id', 'Tags the roll so other behaviours can react to it.')),
    },
    defaults: { label: 'Roll', count: 1, sides: 6 },
    summary: 'Roll {count}[d{sides}] in the chat ("{label}")[: {damage}].',
    placement: place(without(ORDINARY, 'rollBefore'), 'Not before a roll.'),
  },
  requestDamage: {
    name: 'Ask for a damage roll', group: 'roll', help: 'Opens the damage dialog for a damage roll of this entry.',
    example: { category: 'ancestries', entry: 'centaur' },
    fields: {
      dice: dice('Damage dice', 'The damage dice (scaled by Proficiency unless fixed).'),
      damageType: choice('Damage type', 'Physical or magic damage.', opts(['physical', 'physical'], ['magic', 'magic'])),
      fixed: field('Not scaled by Proficiency', 'toggle', 'The dice are not multiplied by Proficiency.'),
      extraDice: advanced(field('Extra dice', 'whole', 'Adds this many dice.')),
      spellcastCount: advanced(field('Times Spellcast', 'toggle', 'Multiplies the dice by the Spellcast trait.')),
      critical: field('Critical', 'condition', 'Opens it as a critical hit.'),
      spell: field('Spell damage', 'toggle', 'It is a spell\'s damage.'),
      weapon: advanced(field('The roll\'s weapon', 'toggle', 'After a roll: rolls the damage of the weapon of that roll.', { placement: AFTER_ROLL })),
      halfProficiency: advanced(field('Half Proficiency', 'toggle', 'With the roll\'s weapon: half the Proficiency dice.')),
    },
    defaults: { dice: { count: 1, sides: 8 }, damageType: 'physical' },
    summary: 'Ask for a damage roll[ of {dice}][ ({damageType})][{weapon|weapon}].',
    phrases: { weapon: { event: ' with the roll\'s weapon' } },
    placement: place(without(ORDINARY, 'rollBefore'), 'Not before a roll.'),
  },
  chatRoll: {
    name: 'Roll dice', group: 'roll', help: 'Rolls dice and remembers the total for later steps.',
    fields: { dice: dice(), label: field('Label', 'name', 'The roll\'s label.'), as: resultName() },
    defaults: { dice: { count: 1, sides: 6 }, label: 'Roll' },
    summary: 'Roll {dice} ("{label}").',
    placement: ANYWHERE,
  },
  roll: {
    name: 'Roll dice (keep the roll)', group: 'roll', help: 'Rolls dice; later steps can read the roll and its dice.',
    example: { category: 'ancestries', entry: 'firbolg' },
    fields: { dice: dice(), label: field('Label', 'name', 'The roll\'s label.'), as: resultName() },
    defaults: { dice: { count: 1, sides: 6 }, as: 'roll' },
    summary: 'Roll {dice}[ ("{label}")].',
    placement: ANYWHERE_OR_CLAIM,
  },
  damageRoll: {
    name: 'Roll damage', group: 'roll', help: 'Rolls damage dice.',
    fields: {
      dice: dice(),
      proficiency: field('Times Proficiency', 'toggle', 'The dice are multiplied by Proficiency.'),
      damageType: field('Damage type', 'name', 'The damage type shown.'),
      as: resultName(),
    },
    defaults: { dice: { count: 1, sides: 8 } },
    summary: 'Roll {dice} damage[ ({damageType})].',
    placement: ANYWHERE,
  },
  table: {
    name: 'Roll on a table', group: 'roll', help: 'Rolls dice and does what the matching row says.',
    example: { category: 'consumables', entry: 'boomberry' },
    fields: {
      dice: dice(),
      as: resultName(),
      outcomes: field('Rows', 'list', 'Each row: the results it covers, a text and steps.', {
        fields: {
          min: field('From', 'whole', 'The lowest result of this row.'),
          max: field('To', 'whole', 'The highest result of this row (the same as "from" when empty).'),
          text: field('Text', 'text', 'What the row says.'),
          steps: field('Do', 'steps', 'What happens on this row.'),
        },
      }),
    },
    defaults: { dice: { count: 1, sides: 6 }, outcomes: [{ min: 1, max: 6, text: '' }] },
    summary: 'Roll {dice} on a table:',
    placement: place(ORDINARY, ANYWHERE.reason + ' Before a roll, only directly in the behaviour.', { topLevel: ['rollBefore'] }),
  },
  selectDice: {
    name: 'Ask the player to pick dice', group: 'roll', help: 'The player picks dice of a roll.',
    example: { category: 'classes', entry: 'sorcerer-primal-origin-foundation' },
    fields: {
      prompt: prompt(), roll: field('Roll', 'formula', 'Which roll.'), where: field('Which dice', 'condition', 'Only dice for which this is true.'),
      ...minMax, as: resultName(),
    },
    defaults: { prompt: 'Choose dice', roll: { expr: 'event.roll' }, min: 1, max: 1, as: 'dice' },
    summary: 'Ask the player to pick {pick*die} from {roll} ("{prompt}").',
    placement: ANYWHERE,
  },
  // Effects and reports
  applyEffect: {
    name: 'Give an effect', group: 'effects', help: 'Puts an effect on the character or a target: a bonus, a condition or behaviours that last a while.',
    example: { category: 'ancestries', entry: 'emberkin' },
    fields: {
      effect: field('Effect', 'effect', 'The effect given.', { shape: 'effect' }),
      target: field('To', 'formula', 'Who gets it (the character itself when empty).', { character: 'one' }),
      as: resultName(),
    },
    defaults: { effect: { key: 'effect', name: 'Effect', kind: 'buff', duration: 'scene', stacking: 'replaceSource' } },
    summary: 'Give the effect “{effect}”[ to {target}] ({effect.duration}).',
    placement: ANYWHERE_OR_CLAIM,
  },
  removeEffect: {
    name: 'Remove an effect', group: 'effects', help: 'Ends an effect on the character or a target.',
    example: { category: 'armor', entry: 'blacksignal-harness' },
    fields: {
      key: field('Effect', 'name', 'Which effect ends.', { ref: 'effect' }),
      target: field('From', 'formula', 'Whose effect (the character itself when empty).', { character: 'one' }),
      fromSource: field('Only this entry\'s', 'toggle', 'Only the copies this entry applied.'),
      self: field('This effect itself', 'toggle', 'In an effect: ends this effect.'),
    },
    defaults: { key: 'effect' },
    summary: 'Remove[ the effect {key}][ from {target}][{fromSource|from}][{self|self}].',
    phrases: { fromSource: { true: ' (only this entry\'s)' }, self: { true: ' this effect' } },
    placement: ANYWHERE_OR_CLAIM,
  },
  setMode: {
    name: 'Switch to a mode', group: 'effects', help: 'Switches to one of several modes (stances); the previous mode of the group ends.',
    example: { category: 'classes', entry: 'brawler-martial-artist-foundation' },
    fields: {
      group: field('Mode group', 'id', 'The group of modes.', { ref: 'mode' }),
      mode: field('Mode', 'id', 'The new mode.', { ref: 'mode' }),
      effect: field('Mode effect', 'effect', 'The effect of the mode.', { shape: 'effect' }),
    },
    defaults: { group: 'stance', mode: 'mode', effect: { key: 'mode', name: 'Mode', kind: 'buff', duration: 'manual', stacking: 'replaceSource' } },
    summary: 'Switch to the mode “{effect}”.',
    placement: ANYWHERE,
  },
  clearMode: {
    name: 'End the mode', group: 'effects', help: 'Ends the current mode of a group.',
    fields: { group: field('Mode group', 'id', 'The group of modes.', { ref: 'mode' }) },
    defaults: { group: 'stance' },
    summary: 'End the current mode.',
    placement: ANYWHERE,
  },
  report: {
    name: 'Tell the table', group: 'effects', help: 'Adds a line to the chat report. Words in {curly braces} are filled in by the game.',
    example: { category: 'ancestries', entry: 'firbolg' },
    fields: {
      text: field('Line', 'text', 'The line; {source} is the entry\'s name.'),
      values: field('Values for the {curly braces}', 'values', 'What fills the line\'s other words in {curly braces}.'),
    },
    defaults: { text: '' },
    summary: 'Tell the table: "{text}"',
    placement: place([...ORDINARY, 'claim', 'event:effect.expired'], 'Not in an always-on behaviour or an Armor clear.'),
  },
  startCountdown: {
    name: 'Start a countdown', group: 'effects', help: 'Starts a GM countdown.',
    example: { category: 'domain-cards', entry: 'mass-disguise' },
    fields: {
      name: field('Countdown name', 'text', 'The countdown\'s name. Words in {curly braces} are filled in by the game.'),
      start: field('Starts at', 'number', 'The countdown\'s starting value.'),
      values: field('Values for the {curly braces}', 'values', 'What fills the name\'s words in {curly braces}.'),
    },
    defaults: { name: 'Countdown', start: 3 },
    summary: 'Start the countdown "{name}" at {start}.',
    placement: ANYWHERE,
  },
  // Ask the player
  choose: {
    name: 'Ask the player to pick', group: 'choices', help: 'The player picks one or more options; later steps check which.',
    example: { category: 'classes', entry: 'blood-hunter-order-of-the-mutant-foundation' },
    fields: {
      prompt: prompt(),
      options: field('Options', 'options', 'The options offered.', {
        fields: {
          id: field('Internal name', 'id', 'How later steps check for this option.'),
          label: field('Label', 'name', 'What the player sees.'),
          condition: field('Only if', 'condition', 'Offered only while this is true.'),
          detail: advanced(field('Number shown', 'number', 'A number shown with the option.')),
        },
      }),
      optionsFrom: advanced(field('Options from a list', 'group', 'Builds the options from a list.', {
        fields: {
          collection: field('List', 'formula', 'The list.'), item: field('Each item as', 'resultName', 'The name of each item.'),
          id: field('Internal name', 'formula', 'Each option\'s internal name.'), label: field('Label', 'formula', 'Each option\'s label.'),
          condition: field('Only if', 'condition', 'Only items for which this is true.'),
        },
      })),
      ...minMax,
      as: resultName('Later steps check the picked options under this name.'),
      inline: advanced(field('In the dialog', 'group', 'Before a roll or incoming damage: a dropdown in the dialog.', {
        placement: IN_DIALOG,
        fields: {
          default: field('Preselected', 'id', 'The option picked at first.'),
          ariaLabel: field('Screen reader label', 'name', 'Read out by screen readers.'),
        },
      })),
    },
    defaults: { prompt: 'Choose one', options: [{ id: 'a', label: 'A' }, { id: 'b', label: 'B' }], min: 1, max: 1, as: 'choice' },
    summary: 'Ask the player to pick {pick} of {options} ("{prompt}").',
    variants: [{ when: 'optionsFrom', summary: 'Ask the player to pick {pick} from a list of options ("{prompt}").' }],
    placement: ANYWHERE_OR_CLAIM,
  },
  requestAmount: {
    name: 'Ask the player for a number', group: 'choices', help: 'The player enters a number, for example how much to spend.',
    example: { category: 'classes', entry: 'assassin-poisoners-guild-mastery' },
    fields: {
      prompt: prompt(),
      min: field('At least', 'number', 'The smallest number.'),
      max: field('At most', 'number', 'The largest number.'),
      maxLimit: advanced(field('Upper limit', 'whole', 'With a calculated "at most": the largest it can be.')),
      as: resultName('Later steps read the number under this name.'),
      inline: field('In the dialog', 'toggle', 'Before a roll or incoming damage: a number field in the dialog.', { placement: IN_DIALOG }),
      unavailable: field('Why it is unavailable', 'text', 'Shown when not even the smallest number is possible.'),
      costSuffix: advanced(field('Cost note', 'text', 'In the dialog: a note after the cost.')),
      bonusSuffix: advanced(field('Bonus note', 'text', 'In the dialog: a note after the bonus.')),
      default: advanced(field('Starts at', 'whole', 'In the dialog: the number at first.')),
      initialFrom: advanced(field('Starts at the attack\'s Fear', 'toggle', 'In the damage dialog: starts at the attack\'s Fear die.')),
      submit: advanced(field('Button', 'name', 'The confirm button.')),
    },
    defaults: { prompt: 'How many?', min: 1, max: 1, as: 'amount' },
    summary: 'Ask the player for a number from {min} to {max} ("{prompt}").',
    placement: ANYWHERE_OR_CLAIM,
  },
  selectTargets: {
    name: 'Ask the player to pick characters', group: 'choices', help: 'The player picks characters, for example allies who get an effect.',
    example: { category: 'ancestries', entry: 'halfling' },
    fields: {
      prompt: prompt(),
      from: choice('From', 'Who can be picked.', opts(['connectedParty', 'the connected party'], ['allActors', 'all characters'], ['anyActor', 'anyone'])),
      includeSelf: field('Including yourself', 'toggle', 'The character can pick itself.'),
      ...minMax,
      filter: advanced(field('Only if', 'condition', 'Only characters for which this is true.')),
      all: field('Everyone', 'toggle', 'Picks everyone without asking.'),
      as: resultName('Later steps read the picked characters under this name.'),
    },
    defaults: { prompt: 'Choose allies', from: 'connectedParty', includeSelf: false, min: 1, max: 1, as: 'targets' },
    summary: 'Ask the player to pick {pick*character} from {from}[{includeSelf|self}] ("{prompt}").',
    variants: [{ when: 'all', summary: 'Pick everyone from {from}[{includeSelf|self}].' }],
    phrases: { includeSelf: { true: ' (you included)' } },
    placement: ANYWHERE,
  },
  selectEntities: {
    name: 'Ask the player to pick creatures', group: 'choices', help: 'The player picks creatures (summons, constructs) of this entry.',
    fields: {
      prompt: prompt(), kind: field('Kind', 'id', 'Which kind of creature.', { ref: 'entity' }), ...minMax,
      filter: advanced(field('Only if', 'condition', 'Only creatures for which this is true.')), as: resultName(),
    },
    defaults: { prompt: 'Choose', kind: 'entity', min: 1, max: 1, as: 'entities' },
    summary: 'Ask the player to pick {pick*creature} ("{prompt}").',
    placement: ANYWHERE,
  },
  borrowCard: {
    name: 'Borrow a card', group: 'choices', help: 'The player picks a domain card from another character\'s loadout.',
    example: { category: 'domain-cards', entry: 'copycat' },
    fields: { prompt: prompt(), maxLevel: field('Up to level', 'whole', 'The highest card level.'), as: resultName() },
    defaults: { prompt: 'Choose a card', maxLevel: 1, as: 'card' },
    summary: 'Borrow a card up to level {maxLevel} ("{prompt}").',
    placement: place(ACTIONS, 'Only directly in an action the player uses.', { topLevel: true }),
  },
  // Checks and logic
  require: {
    name: 'Only continue if', group: 'flow', help: 'Stops with a message when a condition is not met; at the start it disables the button.',
    example: { category: 'ancestries', entry: 'birdfolk' },
    fields: {
      when: field('Condition', 'condition', 'Continues only while this is true.'),
      unavailable: field('Message', 'text', 'Shown when it is not true; {source} is the entry\'s name.'),
    },
    defaults: { when: true, unavailable: 'This is not possible right now.' },
    summary: 'Only continue if {when} (otherwise: "{unavailable}").',
    placement: ANYWHERE_OR_CLAIM,
  },
  branch: {
    name: 'If… then… otherwise', group: 'flow', help: 'Does some steps if a condition is true, others if not.',
    example: { category: 'ancestries', entry: 'firbolg' },
    fields: {
      condition: field('If', 'condition', 'The condition.'),
      then: field('Then', 'steps', 'Steps when it is true.'),
      else: field('Otherwise', 'steps', 'Steps when it is not.'),
    },
    defaults: { condition: true, then: [] },
    summary: 'If {condition}:',
    placement: place(['passive', ...ORDINARY, 'claim'], 'Not in an effect ending or an Armor clear.'),
  },
  forEach: {
    name: 'For each…', group: 'flow', help: 'Repeats steps for each item of a list (each target, each die).',
    example: { category: 'ancestries', entry: 'halfling' },
    fields: {
      collection: field('List', 'formula', 'The list.', { character: 'list' }),
      item: field('Each item as', 'resultName', 'The steps read the current item under this name.'),
      index: advanced(field('Position as', 'resultName', 'The steps read the item\'s position under this name.')),
      maxIterations: field('At most', 'whole', 'The longest the list can be.'),
      steps: field('Do', 'steps', 'Steps for each item.'),
      collect: advanced(field('Collect', 'value', 'A value collected from each item.')),
      as: resultName('Later steps read the collected values under this name.'),
    },
    defaults: { collection: { expr: 'results.targets' }, item: 'target', maxIterations: 10, steps: [] },
    summary: 'For each item of {collection}:',
    placement: place(['passive', ...ORDINARY, 'claim'], 'Not in an effect ending or an Armor clear.'),
  },
  let: {
    name: 'Remember a value', group: 'flow', help: 'Works out a value once and remembers it for later steps.',
    example: { category: 'armor', entry: 'cloverweave-cloak' },
    fields: { value: field('Value', 'value', 'The value.'), as: resultName() },
    defaults: { value: 0, as: 'value' },
    summary: 'For the later steps, work out {value}.',
    placement: place(['passive', ...ORDINARY, 'claim'], 'Not in an effect ending or an Armor clear.'),
  },
  // Uses and resources (declarations)
  counter: {
    name: 'Uses per …', group: 'declarations', help: 'A limited number of uses that come back each rest, scene or session.',
    example: { category: 'ancestries', entry: 'aetheris' },
    fields: {
      id: field('Internal name', 'id', '"Use up a use" steps name it.', { ref: 'counter' }),
      max: field('Uses', 'number', 'How many uses.'),
      per: field('Come back', 'period', 'When the uses come back.', { options: PERIOD_OPTIONS }),
    },
    defaults: { id: 'uses', max: 1, per: 'longRest' },
    summary: 'Has {max*use}, refilled {per}.',
    placement: DECLARATION,
  },
  resource: {
    name: 'Resource', group: 'declarations', help: 'Points the entry keeps track of, such as tokens or charges, shown on the sheet.',
    example: { category: 'classes', entry: 'assassin-poisoners-guild-foundation' },
    fields: {
      id: field('Internal name', 'id', 'Other steps name the resource by it.', { ref: 'resource' }),
      label: field('Name', 'name', 'The resource\'s name on the sheet.'),
      initial: field('Starts at', 'number', 'The starting value.'),
      max: field('At most', 'number', 'The maximum (none when empty).'),
      reset: field('Resets', 'group', 'When and to what the resource resets.', {
        fields: {
          per: field('When', 'period', 'When it resets.', { options: PERIOD_OPTIONS }),
          to: field('To', 'number', 'The value it resets to (the starting value when empty).'),
        },
      }),
      loss: advanced(field('Lost on a long rest', 'number', 'Points lost on each long rest.')),
      group: advanced(field('Shared limit group', 'name', 'Resources of the same group share a limit.')),
      groupMax: advanced(field('Shared limit', 'number', 'The limit of the group.')),
      cardOnly: advanced(field('Only on the card', 'toggle', 'Shown only on the card.')),
      pool: advanced(field('Shared pool', 'id', 'Shares the resource with other entries under this name.', { ref: 'pool' })),
      while: advanced(field('Only while', 'condition', 'The shared pool is 0 while this is not true.')),
      display: advanced(field('Shown value', 'number', 'The number the sheet shows instead of the value.')),
      emptiesOffLoadout: advanced(field('Empties off the loadout', 'toggle',
        'The shared pool empties when the card leaves the loadout, and effects bound to it end.')),
    },
    defaults: { id: 'points', label: 'Points', initial: 0 },
    summary: 'A resource “{label}” starting at {initial}[ (at most {max})].',
    placement: DECLARATION,
  },
  bindPool: {
    name: 'Use a shared pool', group: 'declarations', help: 'Uses a resource another entry shares, under a name of this entry.',
    example: { category: 'classes', entry: 'assassin-poisoners-guild-mastery' },
    fields: {
      id: field('Internal name', 'id', 'This entry\'s name for the pool.', { ref: 'resource' }),
      pool: field('Shared pool', 'id', 'The pool\'s shared name.', { ref: 'pool' }),
      access: choice('Access', 'Whether this entry can change the pool.', opts(['read', 'read only'], ['write', 'read and change'])),
      actor: advanced(field('The source\'s pool', 'toggle', 'Uses the pool of the character who applied the effect.')),
      label: field('Name', 'name', 'The pool\'s name on the sheet and in costs.'),
      display: advanced(field('Shown value', 'number', 'The number the sheet shows.')),
    },
    defaults: { id: 'pool', pool: 'pool', access: 'read' },
    summary: 'Use points shared with other entries[, called “{label}”] ({access}).',
    placement: DECLARATION,
  },
  state: {
    name: 'Saved value', group: 'declarations', help: 'A value the entry remembers, such as a chosen element.',
    example: { category: 'classes', entry: 'brawler-martial-artist-foundation' },
    fields: {
      id: field('Internal name', 'id', 'Other steps name the value by it.', { ref: 'state' }),
      valueType: field('Kind of value', 'type', 'A number, yes/no, a text, one of a list, or a list.'),
      initial: field('Starts as', 'value', 'The starting value.'),
      reset: field('Resets', 'period', 'When it goes back to the starting value.', { options: PERIOD_OPTIONS }),
      max: field('At most', 'number', 'The maximum of a number.'),
      optional: field('May be empty', 'toggle', 'The value may be unset.'),
    },
    defaults: { id: 'value', valueType: 'number', initial: 0 },
    summary: 'Keep track of {id}[ (starts at {initial})].',
    placement: DECLARATION,
  },
  counterMax: {
    name: 'More uses for another entry', group: 'declarations', help: 'While the character has this, another entry\'s uses are at least this many.',
    example: { category: 'classes', entry: 'bard-troubadour-mastery' },
    fields: {
      source: field('Entry', 'id', 'The other card or feature whose uses go up.', { ref: 'entry' }),
      counter: field('Uses', 'id', 'The other entry\'s uses.', { ref: 'otherCounter' }),
      max: field('At least', 'whole', 'The number of uses.'),
    },
    defaults: { source: 'feat:Name', counter: 'uses', max: 2 },
    summary: '{source} has at least {max} uses.',
    placement: DECLARATION,
  },
  entityPool: {
    name: 'Creature count', group: 'declarations', help: 'A resource that counts creatures this entry has summoned.',
    example: { category: 'classes', entry: 'summoner-necromancy-foundation' },
    fields: { resource: field('Resource', 'id', 'The resource that counts them.', { ref: 'resource' }), name: field('Creature name', 'name', 'What they are called.') },
    defaults: { resource: 'points', name: 'Creature' },
    summary: 'Count “{name}” creatures in {resource}.',
    placement: DECLARATION,
  },
  // Damage
  adjustDamage: {
    name: 'Change incoming damage', group: 'damage', help: 'Reduces, halves or prevents incoming damage, changes thresholds or what it costs.',
    example: { category: 'ancestries', entry: 'aetheris' },
    fields: {
      operation: choice('Change', 'What happens to the damage.', opts(['reduce', 'reduce the damage by'], ['halve', 'halve the damage'],
        ['double', 'double the damage'], ['negate', 'prevent the damage'], ['thresholds', 'raise the thresholds by'],
        ['severity', 'lower the severity by'], ['hp', 'change the HP it marks by'], ['replaceHp', 'mark something else instead of HP'],
        ['armorSlots', 'allow Armor Slots'], ['anyArmorSlots', 'allow any number of Armor Slots'],
        ['armorSeverity', 'each Armor Slot lowers the severity by'], ['saveArmor', 'save Armor Slots'], ['blockArmor', 'no Armor Slots'],
        ['markedHp', 'change the HP finally marked by'], ['armorCost', 'each Armor Slot also costs'], ['markStress', 'mark Stress'])),
      amount: field('By', 'number', 'How much (for the changes that need it).'),
      resource: field('Paid with', 'resource', 'What an Armor Slot costs instead.'),
    },
    defaults: { operation: 'reduce', amount: 1 },
    summary: 'Incoming damage: {operation}[ {amount}][ {resource}].',
    variants: [
      { when: ['operation', 'amount'], is: ['armorSlots'], summary: 'Incoming damage: allow up to {amount*armorSlot}.' },
      { when: ['operation', 'amount'], is: ['saveArmor'], summary: 'Incoming damage: save up to {amount*armorSlot}.' },
      { when: ['operation', 'amount'], is: ['markStress'], summary: 'Incoming damage: mark {amount*stress} instead.' },
      { when: ['operation', 'amount'], is: ['hp', 'markedHp'], summary: 'Incoming damage: {operation} {+amount}.' },
      { when: ['operation', 'amount', 'resource'], is: ['armorCost'], summary: 'Incoming damage: each Armor Slot also costs {amount*resource}.' },
    ],
    placement: DAMAGE_BEFORE,
  },
  damageGate: {
    name: 'Only for some damage', group: 'damage', help: 'The damage option is only offered for damage of a certain kind.',
    example: { category: 'ancestries', entry: 'drakona' },
    fields: {
      gate: choice('Only when', 'Which damage.', opts(['severity', 'the damage is of a severity'], ['armorMarked', 'an Armor Slot was marked'],
        ['lastArmor', 'it is the last Armor Slot'], ['lastHp', 'it would mark the last HP'], ['markingHp', 'it marks HP'],
        ['minMarkedHp', 'it marks at least this many HP'], ['avoidsAll', 'all of it can be avoided'], ['finalSevere', 'it ends up Severe'],
        ['noArmorSlot', 'it is used instead of marking an Armor Slot'], ['marksHp', 'HP are marked'], ['preserveOnHp', 'HP would be marked (keeps an effect going)'],
        ['preserveOnDamage', 'damage is taken (keeps an effect going)'])),
      severity: field('Severity', 'list', 'The severities.', { options: opts(['minor', 'Minor'], ['major', 'Major'], ['severe', 'Severe'], ['massive', 'Massive']) }),
      amount: field('At least', 'whole', 'The fewest HP.'),
    },
    defaults: { gate: 'markingHp' },
    summary: 'Only when {gate}[: {severity}][ ({amount})].',
    variants: [
      { when: ['gate', 'severity'], is: ['severity'], summary: 'Only when the damage is {severity}.' },
      { when: ['gate', 'amount'], is: ['minMarkedHp'], summary: 'Only when it marks at least {amount*hp}.' },
    ],
    placement: DAMAGE_BEFORE,
  },
  damageDice: {
    name: 'Roll mitigation dice', group: 'damage', help: 'Rolls dice against incoming damage; hits count as successes.',
    example: { category: 'armor', entry: 'harrowbone-armor' },
    fields: {
      dice: dice(),
      success: field('Hit on', 'whole', 'A die showing this or more is a hit.'),
      each: field('Count every hit', 'toggle', 'Each hit counts.'),
      as: resultName(),
      hidden: advanced(field('Hidden', 'toggle', 'The dice are not shown.')),
      post: advanced(field('Post to the chat', 'toggle', 'The dice are posted to the chat.')),
    },
    defaults: { dice: { count: 1, sides: 6 } },
    summary: 'Roll {dice} against the damage[ (hit on {success}+)].',
    placement: DAMAGE_BEFORE,
  },
  damageRules: {
    name: 'Damage dice rules', group: 'damage', help: 'Extra dice, dropping the lowest, rerolling ones and similar rules for this weapon\'s damage.',
    example: { category: 'classes', entry: 'brawler-martial-artist-foundation' },
    fields: {
      extraDice: field('Extra dice', 'number', 'Adds this many dice.'),
      dropLowest: field('Drop lowest', 'number', 'Drops this many of the lowest dice.'),
      maximumOnes: field('Ones count as maximum', 'toggle', 'Each 1 counts as the die\'s maximum.'),
      proficiencyOnly: field('Only Proficiency dice', 'toggle', 'The rules apply only to the Proficiency dice.'),
      onesAs: field('Ones count as', 'whole', 'Each 1 counts as this.'),
      onesBonus: field('Bonus for ones', 'whole', 'Each 1 adds this.'),
      explode: choice('Exploding dice', 'Maximum results roll again.', opts(['once', 'once'], ['repeat', 'again and again'])),
      typeChoice: field('Choose the damage type', 'toggle', 'The player chooses physical or magic damage.'),
      label: field('Breakdown label', 'text', 'How the rules are named in the damage breakdown.'),
    },
    defaults: { extraDice: 1 },
    summary: 'Damage dice: {settings}.',
    placement: PASSIVE,
  },
  companionIntercept: {
    name: 'Companion takes the hit', group: 'class', help: 'The companion can take the damage instead.',
    example: { category: 'classes', entry: 'ranger-beastbound-mastery' },
    fields: {
      armored: field('Armored', 'toggle', 'The companion uses its armor.'),
      confirm: field('Confirmation', 'text', 'What the damage dialog asks the player to confirm before the companion takes the hit.'),
    },
    defaults: {},
    summary: 'The companion can take the hit[{armored|armored}].',
    phrases: { armored: { true: ' with its armor' } },
    placement: DAMAGE_BEFORE,
  },
  // Weapons, armor and items
  weaponProfile: {
    name: 'Weapon profile', group: 'equipment', help: 'Another way to attack with this weapon: its own trait, range and damage.',
    example: { category: 'weapons', entry: 'advanced-casting-dagger' },
    fields: {
      label: field('Name', 'name', 'The profile\'s name.'),
      trait: choice('Trait', 'The trait it attacks with.', TRAIT_OPTIONS),
      range: field('Range', 'name', 'Melee, Very Close, Close, Far or Very Far.'),
      damage: dice('Damage', 'The damage dice.'),
      damageType: choice('Damage type', 'Physical or magic damage.', WEAPON_DAMAGE_TYPE),
      classifiers: field('Classifiers', 'list', 'Replaces the classifiers of the weapon while this profile is used; an empty list means none (a melee profile of a gun).', { item: 'id' }),
    },
    defaults: { label: 'Profile', trait: 'Agility', range: 'Melee', damage: { count: 1, sides: 8 } },
    summary: 'A weapon profile “{label}”: {trait}, {range}, {damage}.',
    placement: PASSIVE,
  },
  generatedWeapon: {
    name: 'Granted weapon', group: 'equipment', help: 'A weapon the character has while no other weapon is equipped.',
    example: { category: 'classes', entry: 'brawler' },
    fields: {
      name: field('Name', 'name', 'The weapon\'s name.'),
      slot: choice('Slot', 'Primary or secondary weapon.', SLOT_OPTIONS),
      range: field('Range', 'name', 'Melee, Very Close, Close, Far or Very Far.'),
      damage: field('Damage', 'text', 'Damage dice such as "d8+d6".'),
      damageType: choice('Damage type', 'Physical or magic damage.', WEAPON_DAMAGE_TYPE),
      hands: choice('Hands', 'One- or two-handed.', HANDS_OPTIONS),
      tier: field('Tier', 'whole', 'The weapon\'s tier (1-4).'),
      trait: choice('Trait', 'The trait it attacks with, or a saved value holding the player\'s choice.', TRAIT_OPTIONS, {
        fields: { state: field('Saved value', 'id', 'The saved value holding the chosen trait.') },
      }),
      steps: field('Bonuses', 'steps', 'Stat bonuses while it is the only weapon ("Bonus to a stat" steps).'),
    },
    defaults: { name: 'Unarmed', slot: 'Primary', range: 'Melee', damage: 'd6', damageType: 'phys', hands: 1, tier: 1, trait: 'Strength' },
    summary: 'Grants the weapon “{name}” ({damage}, {range}).',
    placement: place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.', { unconditional: true, topLevel: true }),
  },
  weaponRestriction: {
    name: 'Trait limit', group: 'equipment', help: 'Limits a trait while wielding this weapon.',
    example: { category: 'weapons', entry: 'ego-blade' },
    fields: {
      trait: choice('Trait', 'The trait.', TRAIT_OPTIONS),
      min: field('At least', 'whole', 'The lowest value.'),
      max: field('At most', 'whole', 'The highest value.'),
    },
    defaults: { trait: 'Agility', max: 0 },
    summary: '{trait}[ at least {min}][ at most {max}].',
    placement: PASSIVE,
  },
  reloading: {
    name: 'Reloading', group: 'equipment', help: 'After an attack, roll a die; on a low result the weapon must be reloaded.',
    example: { category: 'weapons', entry: 'advanced-runelock-pistol' },
    fields: { dice: dice('Reload die', 'The die rolled.'), fail: field('Reload on', 'whole', 'A result of this or less means reloading.') },
    defaults: { dice: { count: 1, sides: 6 }, fail: 1 },
    summary: 'Reloading: roll {dice}, reload on {fail} or less.',
    placement: PASSIVE,
  },
  attach: {
    name: 'Attachment', group: 'equipment', help: 'Attaches to a weapon or armor and gives it a trait, a feature or behaviours.',
    example: { category: 'items', entry: 'airblade-charm' },
    fields: {
      to: choice('Attaches to', 'A weapon or armor.', opts(['weapon', 'a weapon'], ['armor', 'armor'])),
      requires: field('Only to', 'group', 'Which weapons or armor it fits.', {
        fields: {
          noFeature: field('Without a feature', 'toggle', 'Only to one without a feature.'),
          range: field('Range', 'name', 'Only to one with this range.'),
          nameIncludes: field('Name includes', 'list', 'Only to one whose name includes one of these.', { item: 'name' }),
          damageType: choice('Damage type', 'Only to one with this damage type.', WEAPON_DAMAGE_TYPE),
        },
      }),
      trait: choice('Trait', 'The trait it gives.', TRAIT_OPTIONS),
      feature: field('Feature', 'group', 'The feature it gives.', {
        fields: { name: field('Name', 'name', 'The feature\'s name.'), text: field('Text', 'text', 'The feature\'s text.') },
      }),
      automation: field('Behaviours', 'automation', 'Behaviours it gives the weapon or armor.', { shape: 'automation' }),
    },
    defaults: { to: 'weapon', trait: 'Agility' },
    summary: 'Attaches to {to}.',
    placement: PASSIVE,
  },
  tokenLight: {
    name: 'Light on the token', group: 'equipment', help: 'The character\'s token sheds light.',
    example: { category: 'weapons', entry: 'torch' },
    fields: {
      preset: choice('Light', 'The kind of light.', opts(['torch', 'a torch'])),
      rangeTiles: field('Range in tiles', 'decimal', 'How far the light reaches.'),
      color: field('Colour', 'name', 'The colour as "#rrggbb".'),
      brightness: field('Brightness', 'decimal', 'From 0 to 1.'),
      flicker: field('Flicker', 'decimal', 'From 0 to 1.'),
      flickerSpeed: field('Flicker speed', 'decimal', 'How fast it flickers.'),
      castsShadows: field('Casts shadows', 'toggle', 'Walls cast shadows.'),
      revealMode: choice('Reveals the map', 'What the light reveals.', opts(['WHILE_LIT', 'while lit'], ['PERSISTENT', 'for good'], ['NONE', 'nothing'])),
      ownerOnly: field('Only the owner sees it', 'toggle', 'Only the players controlling the token see the light; the DM always does.'),
    },
    defaults: { preset: 'torch' },
    summary: 'The token sheds light ({preset}).',
    placement: place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.', { unconditional: true, topLevel: true }),
  },
  tokenMovement: {
    name: 'Token movement', group: 'equipment',
    help: 'The player cannot move the character\'s token, or its moves pass through walls and closed doors.',
    example: { category: 'ancestries', entry: 'galapa' },
    fields: {
      blocked: field('Blocked', 'toggle', 'Movement is blocked.'),
      phase: field('Through walls', 'toggle', 'The player\'s moves of the token pass through walls and closed doors (not off the map).'),
    },
    defaults: { blocked: true },
    summary: 'The token cannot move[{blocked|blocked}].',
    phrases: { blocked: { false: ' (off)' } },
    variants: [{ when: ['blocked', 'phase'], summary: 'The token cannot move (through walls once it can).' },
      { when: 'phase', summary: 'The token moves through walls and closed doors.' }],
    placement: place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.', { unconditional: true, topLevel: true }),
  },
  tokenAppearance: {
    name: 'Token size', group: 'equipment',
    help: 'While the effect lasts, the character\'s token is drawn bigger or smaller.',
    example: { category: 'consumables', entry: 'growing-potion' },
    fields: {
      sizeMultiplier: field('Size multiplier', 'decimal', 'The token\'s size is multiplied by this, from 0.25 to 4 (2 doubles it, 0.5 halves it).'),
    },
    defaults: { sizeMultiplier: 2 },
    summary: 'The token is shown at {sizeMultiplier} times its size.',
    placement: place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.', { unconditional: true, topLevel: true }),
  },
  ignoreWeaponBurden: {
    name: 'Ignore weapon burden', group: 'equipment', help: 'Two-handed weapons do not stop the character from using a second weapon.',
    example: { category: 'classes', entry: 'warrior' },
    fields: {},
    defaults: {},
    summary: 'Two-handed weapons do not take up the other hand.',
    placement: place(['passive'], 'Only directly in an always-on behaviour of a class, ancestry, community or transformation.',
      { unconditional: true, topLevel: true, categories: ['classes', 'ancestries', 'communities', 'transformations'] }),
  },
  unarmoredBase: {
    name: 'Unarmored defense', group: 'equipment', help: 'Armor Score and thresholds while the character wears no armor.',
    example: { category: 'domain-cards', entry: 'bare-bones' },
    fields: {
      score: field('Armor Score', 'whole', 'The base Armor Score.'),
      trait: choice('Plus trait', 'The trait added to it.', TRAIT_OPTIONS),
      thresholdsByTier: field('Thresholds by tier', 'numbers', 'Major and Severe thresholds for each tier.'),
    },
    defaults: { score: 3, trait: 'Strength', thresholdsByTier: { 1: [9, 19] } },
    summary: 'Without armor: Armor Score {score} + {trait}.',
    placement: place(['passive'], 'Only directly in an always-on behaviour of a domain card.',
      { unconditional: true, topLevel: true, categories: ['domain-cards'] }),
  },
  // Rest and death
  restConfig: {
    name: 'Rest setting', group: 'rest', help: 'Extra rest moves, a rest choice or a downtime move.',
    example: { category: 'ancestries', entry: 'clank' },
    fields: {
      extraMoves: field('Extra moves', 'whole', 'More downtime moves (always-on, or as a rest starts).',
        { placement: place(['passive', 'event:rest.started'], 'Only always on or as a rest starts.') }),
      longMovesInShort: field('Long rest moves in a short rest', 'toggle', 'Long rest moves are available in a short rest.',
        { placement: place(['passive'], 'Only in an always-on behaviour.') }),
      rest: choice('Rest', 'Only for a short or a long rest.', opts(['short', 'short rest'], ['long', 'long rest']),
        { placement: place(['downtime', ...REST_CHOICES], 'Only in a rest choice or a downtime move.') }),
      move: field('Move', 'id', 'The rest move it changes.', { ref: 'restMove', placement: place(['event:rest.move'], 'Only with a rest move.') }),
      bonus: field('Bonus', 'whole', 'A bonus to that move.', { placement: place(['event:rest.move'], 'Only with a rest move.') }),
      reroll: field('Reroll', 'toggle', 'A rest die can be rerolled.', { placement: place(['event:rest.started'], 'Only as a rest starts.') }),
      additional: field('Additional move', 'toggle', 'This downtime move does not take a move slot.', { placement: place(['downtime'], 'Only in a downtime move.') }),
      afterRefresh: field('After the refresh', 'toggle', 'Runs after the rest refreshed uses.', { placement: place(['downtime'], 'Only in a downtime move.') }),
      table: field('Table', 'group', 'A downtime move that rolls on a table.', {
        placement: place(['downtime'], 'Only in a downtime move.'),
        fields: {
          dice: dice(), repeat: dice('Repeat', 'Dice deciding how often to roll.'),
          outcomes: field('Rows', 'list', 'The table\'s rows. A row marked Item names a compendium item the player can claim from the rest report.', {
            item: 'name',
            fields: { item: field('Item', 'name', 'The row names a weapon, armor, item or consumable of the compendium: the rest report links it for the resting player to claim.') },
          }),
        },
      }),
      craft: field('Craft', 'id', 'A downtime move that crafts.', { ref: 'craft', placement: place(['downtime'], 'Only in a downtime move.') }),
      cast: field('Cast', 'id', 'An action of this entry cast as the rest starts.', { ref: 'rule', placement: place(['event:rest.started'], 'Only as a rest starts.') }),
      forage: field('Forage', 'toggle', 'A downtime move that forages.', { placement: place(['downtime'], 'Only in a downtime move.') }),
      brew: field('Brew a potion', 'group', 'A long rest move that brews a named potion from ingredient items (one item per kind).', {
        placement: place(['downtime'], 'Only in a downtime move.'),
        fields: {
          ingredients: field('Ingredient items', 'group', 'The item that is each kind of ingredient.', {
            fields: {
              heal: field('Heal', 'name', 'Clears 2 Hit Points (2d8 direct damage when inverted).'),
              soothe: field('Soothe', 'name', 'Clears 2 Stress.'),
              empower: field('Empower', 'name', '+2 to the next damage roll.'),
              enhance: field('Enhance', 'name', '+1 to the next action or reaction roll.'),
              bolster: field('Bolster', 'name', 'Doubles all ingredients.'),
              invert: field('Invert', 'name', 'Makes all effects harmful.'),
            },
          }),
        },
      }),
    },
    defaults: { extraMoves: 1 },
    summary: 'Rest: {settings}.',
    placement: place(['passive', 'downtime', ...REST_CHOICES], 'Only directly in an always-on behaviour, a rest choice or a downtime move.', { topLevel: true }),
  },
  refreshUses: {
    name: 'Refresh uses', group: 'rest', help: 'Uses come back as after a short or long rest.',
    example: { category: 'consumables', entry: 'cockerel-claw-tea' },
    fields: { through: choice('As after', 'Which uses come back.', opts(['short', 'a short rest'], ['long', 'a long rest'])) },
    defaults: { through: 'short' },
    summary: 'Uses come back as after {through}.',
    placement: place([...ACTIONS, ...REST_CHOICES], 'Only in an action or a rest choice.'),
  },
  restoreUse: {
    name: 'Restore a use', group: 'rest', help: 'The player picks a used feature or card; one use comes back.',
    example: { category: 'domain-cards', entry: 'invigoration' },
    fields: { prompt: prompt() },
    defaults: { prompt: 'Choose a feature' },
    summary: 'Restore one use ("{prompt}").',
    placement: place([...ACTIONS, 'rollAfter'], 'Only in an action or after a roll.'),
  },
  rerollRestDie: {
    name: 'Reroll a rest die', group: 'rest', help: 'Rerolls a die of the posted rest report.',
    example: { category: 'communities', entry: 'duneborne' },
    fields: { keep: field('Keep the higher', 'toggle', 'Keeps the higher result.') },
    defaults: { keep: 'higher' },
    summary: 'Reroll a rest die and keep the higher result.',
    placement: place(['event:rest.reported'], 'Only on a rest report.'),
  },
  deathMove: {
    name: 'Death move', group: 'rest', help: 'A death move option, or an action that opens the death move dialog.',
    example: { category: 'armor', entry: 'hallowed-heroplate' },
    fields: {
      kind: choice('Kind', 'The death move this entry offers.', opts(['hopeBonus', 'Hope bonus'], ['hopeSpend', 'spend Hope'], ['mask', 'mask'],
        ['undying', 'undying'], ['spectral', 'spectral form'], ['egg', 'egg'], ['battleHardened', 'battle-hardened'], ['lifeWard', 'life ward'],
        ['unbreakable', 'unbreakable']), { placement: place(['passive'], 'Only in an always-on behaviour.', { unconditional: true }) }),
      moves: field('Moves', 'list', 'Which death moves it changes.', { options: opts(['risk', 'Risk It All'], ['avoid', 'Avoid Death']),
        placement: place(['passive'], 'Only in an always-on behaviour.') }),
      bonus: field('Bonus', 'whole', 'A bonus to the move.', { placement: place(['passive'], 'Only in an always-on behaviour.') }),
      counter: field('Uses', 'id', 'The uses it spends.', { ref: 'counter', placement: place(['passive'], 'Only in an always-on behaviour.') }),
      move: choice('Opens', 'The death move the action opens.', opts(['risk', 'Risk It All'], ['avoid', 'Avoid Death'], ['spectral', 'spectral form'],
        ['egg', 'egg'], ['battleHardened', 'battle-hardened'], ['unbreakable', 'unbreakable']),
        { placement: place(['action'], 'Only in an action.') }),
      // What the death move dialog, the chat and the reports show of this option; which ones are needed depends on the kind.
      texts: field('What players see', 'group', 'The death move\'s texts. Which ones are needed depends on its kind.', {
        placement: place(['passive'], 'Only in an always-on behaviour.'),
        fields: {
          title: field('Option title', 'name', 'The option\'s name in the death move dialog and on its chat roll, such as "Spectral Form".'),
          description: field('Dialog text', 'text', 'What the dialog says about the option before it is chosen.'),
          result: field('Result', 'text', 'The chat line after the move. {amount} is the HP cleared (or the recovery for Won\'t Stay Dead); {narrative} is the narrative below.'),
          narrative: field('Narrative', 'text', 'The line added to the character\'s death narrative (the Cathartoid Egg).'),
          blocked: field('Why it is unavailable', 'text', 'Shown when the option cannot be used (no token left, no egg, not in the loadout).'),
          effectName: field('Effect name', 'name', 'The name of the effect the move gives (Spectral Form).'),
          effectText: field('Effect text', 'text', 'The text of the effect the move gives.'),
          ended: field('Ended line', 'text', 'The report line when the effect ends. {actor} is the character.'),
          contribution: field('Roll label', 'name', 'The label of the move\'s d6 in the roll breakdown (Unbreakable).'),
          field: field('Dialog field', 'name', 'The label of the bonus\'s field in the dialog, such as "Optional Hope spend (Blessed)".'),
          confirm: field('Confirmation', 'name', 'The Mask\'s "I am wearing it" box, or Won\'t Stay Dead\'s confirm button.'),
          confirmMissing: field('Unconfirmed message', 'text', 'Shown when the Mask is spent without confirming it is worn.'),
          wrongMove: field('Wrong move message', 'text', 'Shown when the Hope spend is used with a move it does not apply to.'),
          notEnough: field('Not enough Hope message', 'text', 'Shown when the character does not have the Hope to spend.'),
          resultLast: field('Last HP result', 'text', 'Won\'t Stay Dead\'s chat line when it marks the last HP.'),
          applied: field('Recovery line', 'text', 'Won\'t Stay Dead\'s line for the recovery that follows; {recovery} is the applied recovery.'),
          unavailable: field('Unavailable message', 'text', 'Shown when Won\'t Stay Dead cannot be used for this roll.'),
          consumed: field('Used line', 'text', 'The report line when the ward is used. {actor} is its holder, {caster} who gave it, {amount} the HP cleared.'),
          consumedNone: field('Used, nothing cleared', 'text', 'The report line when the ward is used but no HP could be cleared; same placeholders.'),
          restEnded: field('Rest line', 'text', 'The report line when the caster\'s long rest ends their wards. {actor} is the caster.'),
        },
      }),
    },
    defaults: { kind: 'hopeBonus' },
    summary: 'Death move:[ {kind}][ opens {move}].',
    placement: place(['passive', 'action'], 'Only directly in an always-on behaviour or an action.', { topLevel: true, unconditional: true }),
  },
  // Class mechanics
  form: {
    name: 'Transformation form', group: 'class', help: 'A form the character can take, such as a Beastform.',
    example: { category: 'classes', entry: 'druid' },
    fields: {
      group: field('Form family', 'id', 'The family of forms.'),
      name: field('Name', 'name', 'The form\'s name.'),
      tier: field('Tier', 'whole', 'The form\'s tier (1-4).'),
      examples: field('Examples', 'text', 'Example creatures.'),
      trait: choice('Trait', 'The trait it raises.', TRAIT_OPTIONS),
      bonus: field('Trait bonus', 'whole', 'How much the trait rises.'),
      evasion: field('Evasion', 'whole', 'The Evasion bonus.'),
      damage: field('Damage', 'text', 'Damage dice such as "d8+2".'),
      range: field('Range', 'name', 'The attack range.'),
      advantages: field('Advantages', 'list', 'Rolls with advantage.', { item: 'name' }),
      features: field('Features', 'list', 'The form\'s features.', { shape: 'formFeature' }),
      evolved: advanced(field('Evolved', 'group', 'Evolved form bonuses.', {
        fields: {
          maxTier: field('Up to tier', 'whole', 'The highest tier.'), damage: field('Damage bonus', 'whole', 'Extra damage.'),
          trait: field('Trait bonus', 'whole', 'Extra trait.'), evasion: field('Evasion bonus', 'whole', 'Extra Evasion.'),
          increaseDie: field('Bigger damage die', 'toggle', 'The damage die grows.'),
        },
      })),
      hybrid: advanced(field('Hybrid', 'group', 'Hybrid form settings.', {
        fields: {
          count: field('Forms combined', 'whole', 'How many forms combine.'), maxTier: field('Up to tier', 'whole', 'The highest tier.'),
          advantages: field('Advantages', 'whole', 'How many advantages.'), features: field('Features', 'whole', 'How many features.'),
          stress: field('Stress', 'whole', 'Stress to take it.'),
        },
      })),
    },
    defaults: { group: 'beastform', name: 'Form', tier: 1 },
    summary: 'The form “{name}” (tier {tier}).',
    placement: place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.', { unconditional: true, topLevel: true }),
  },
  formWaiver: {
    name: 'Forms without the cost', group: 'class', help: 'These forms can be taken without their usual cost.',
    example: { category: 'items', entry: 'puddleducks-fins' },
    fields: { group: field('Form family', 'id', 'The family of forms.'), forms: field('Forms', 'list', 'The forms.', { item: 'name' }) },
    defaults: { group: 'beastform', forms: ['Form'] },
    summary: 'Free forms: {forms}.',
    placement: place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.', { unconditional: true, topLevel: true }),
  },
  transform: {
    name: 'Transform', group: 'class', help: 'The character takes a form.',
    example: { category: 'classes', entry: 'druid' },
    fields: {
      group: field('Form family', 'id', 'The family of forms.'),
      label: field('Name', 'name', 'The transformation\'s name.'),
      evolution: advanced(field('Evolution', 'toggle', 'Raises a trait of a form the player picks.')),
      form: field('Form', 'name', 'A specific form.'),
      catalog: advanced(field('From the catalog', 'toggle', 'The form comes from the transformations catalog.')),
      stress: field('Stress', 'whole', 'Stress marked to transform.'),
      duration: field('Lasts', 'duration', 'How long the form lasts.', { options: DURATION_OPTIONS }),
    },
    defaults: { group: 'beastform', label: 'Transform' },
    summary: 'Transform ({label})[ into {form}].',
    placement: ACTION_ONLY,
  },
  companion: {
    name: 'Companion', group: 'class', help: 'The character has an animal companion with these stats and training options.',
    example: { category: 'classes', entry: 'ranger-beastbound-foundation' },
    fields: {
      evasion: field('Evasion', 'whole', 'The companion\'s Evasion.'),
      stress: field('Stress', 'whole', 'Marked Stress at first.'),
      maxStress: field('Stress slots', 'whole', 'The companion\'s Stress slots.'),
      damage: field('Damage', 'name', 'The damage die.'),
      range: field('Range', 'name', 'The attack range.'),
      dice: field('Damage dice steps', 'list', 'The damage dice it grows through.', { item: 'name' }),
      ranges: field('Range steps', 'list', 'The ranges it grows through.', { item: 'name' }),
      options: field('Training', 'list', 'The training options.', { shape: 'companionOption' }),
      // The companion's attack row and the text of its rolls' source.
      texts: field('What players see', 'group', 'The companion\'s attack row and command texts.', {
        fields: {
          weaponFeature: field('Attack feature name', 'name', 'The feature named on the companion\'s attack row, such as "Companion".'),
          weaponText: field('Attack feature text', 'text', 'The text of that feature.'),
          command: field('Command text', 'text', 'Shown with a companion roll: how commanding the companion works.'),
        },
      }),
    },
    defaults: { evasion: 10, stress: 0, maxStress: 3, damage: 'd6', range: 'Melee', dice: ['d6'], ranges: ['Melee'], options: [] },
    summary: 'A companion (Evasion {evasion}, {maxStress} Stress slots).',
    placement: place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.', { unconditional: true, topLevel: true }),
  },
  companionTraining: {
    name: 'Companion training picks', group: 'class', help: 'Extra training picks for the companion.',
    example: { category: 'classes', entry: 'ranger-beastbound-mastery' },
    fields: { count: field('Picks', 'whole', 'How many picks.') },
    defaults: { count: 1 },
    summary: '{count*trainingPick}.',
    placement: place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.', { unconditional: true, topLevel: true }),
  },
  summonEntities: {
    name: 'Summon creatures', group: 'class', help: 'Adds creatures to this entry\'s creature count, within its limit.',
    example: { category: 'classes', entry: 'summoner' },
    fields: {
      count: field('How many', 'number', 'How many creatures.'),
      unavailable: field('Why it is unavailable', 'text', 'Shown when no more can be summoned.'),
    },
    defaults: { count: 1 },
    summary: 'Summon {count*creature}.',
    placement: ACTION_ONLY,
  },
  createEntity: {
    name: 'Create a creature', group: 'class', help: 'Creates a creature (a construct, a summon) with its own stats.',
    fields: {
      kind: field('Kind', 'id', 'The kind of creature.', { ref: 'entity' }), name: field('Name', 'name', 'Its name.'),
      stats: field('Stats', 'numbers', 'Its stats.'), as: resultName(),
    },
    defaults: { kind: 'entity', name: 'Creature', stats: { hp: 1 }, as: 'creature' },
    summary: 'Create the creature “{name}”.',
    placement: ANYWHERE,
  },
  updateEntity: {
    name: 'Change a creature', group: 'class', help: 'Sets or raises a creature\'s stats.',
    fields: {
      entity: field('Creature', 'formula', 'Which creature.'),
      operation: choice('How', 'Set or add.', opts(['set', 'set'], ['add', 'add to'])),
      stats: field('Stats', 'numbers', 'The stats.'),
    },
    defaults: { entity: { expr: 'results.creature' }, operation: 'add', stats: { hp: 1 } },
    summary: '{operation} the stats of {entity}: {stats}.',
    placement: ANYWHERE,
  },
  removeEntity: {
    name: 'Remove a creature', group: 'class', help: 'Removes a creature.',
    fields: { entity: field('Creature', 'formula', 'Which creature.') },
    defaults: { entity: { expr: 'results.creature' } },
    summary: 'Remove {entity}.',
    placement: ANYWHERE,
  },
  helpAlly: {
    name: 'Help an Ally', group: 'class', help: 'A way to help an ally with an advantage die, from the Help an Ally dialog.',
    example: { category: 'armor', entry: 'love-guard' },
    fields: {
      die: choice('Die', 'The advantage die given.', HELP_DIE_OPTIONS),
      spellcastOnly: field('Only Spellcast rolls', 'toggle', 'Only helps with Spellcast rolls.'),
    },
    defaults: { die: 6 },
    summary: 'Help an ally with a {die}[{spellcastOnly|spell}].',
    phrases: { spellcastOnly: { true: ' (Spellcast rolls only)' } },
    placement: place(ACTIONS, 'Only directly in an action, once.', { topLevel: true }),
  },
  helpDie: {
    name: 'Help die', group: 'class', help: 'The die this character gives when helping an ally.',
    example: { category: 'classes', entry: 'bard-wordsmith-mastery' },
    fields: { die: choice('Die', 'The help die.', HELP_DIE_OPTIONS) },
    defaults: { die: 8 },
    summary: 'Help with a {die}.',
    placement: PASSIVE,
  },
  helpExperiences: {
    name: 'Help with Experiences', group: 'class', help: 'When helping, the character can add an Experience.',
    example: { category: 'domain-cards', entry: 'tactician' },
    fields: {},
    defaults: {},
    summary: 'Help with an Experience.',
    placement: place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.', { unconditional: true, topLevel: true }),
  },
  helpEvasion: {
    name: 'Help with Evasion', group: 'class', help: 'When helping, the ally gains Evasion, using one of these uses.',
    example: { category: 'armor', entry: 'love-guard' },
    fields: { amount: field('Evasion', 'whole', 'How much Evasion.'), counter: field('Uses', 'id', 'The uses it spends.', { ref: 'counter' }) },
    defaults: { amount: 1, counter: 'uses' },
    summary: 'Help with {+amount} Evasion ({counter}).',
    placement: place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.', { unconditional: true, topLevel: true }),
  },
  tagTeamBonus: {
    name: 'Tag Team bonus', group: 'class', help: 'More Tag Team Rolls per session, or a lower Hope cost for allies who start one with this character.',
    example: { category: 'classes', entry: 'warrior-call-of-the-brave-mastery' },
    fields: {
      extraUses: field('Extra Tag Team Rolls', 'whole', 'More Tag Team Rolls the character can start each session.'),
      partnerHope: field('Hope for allies', 'whole', 'The Hope an ally pays to start a Tag Team Roll with this character.'),
    },
    defaults: { extraUses: 1 },
    summary: 'Tag Team Rolls[: {extraUses} more per session][, allies pay {partnerHope} Hope].',
    variants: [{ when: ['extraUses', 'partnerHope'], summary: 'Tag Team Rolls: {extraUses} more per session, allies pay {partnerHope} Hope.' }],
    placement: place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.', { unconditional: true, topLevel: true }),
  },
  tagTeamWay: {
    name: 'Tag Team way', group: 'equipment', help: 'Another way to start a Tag Team Roll: its own Hope cost and partner count, using one of these uses.',
    example: { category: 'items', entry: 'belt-of-unity' },
    fields: {
      hope: field('Hope', 'whole', 'The Hope it costs.'),
      partners: field('Partners', 'whole', 'How many other characters join (1 or 2).'),
      counter: field('Uses', 'id', 'The uses it spends.', { ref: 'counter' }),
      sessionLimit: field('Counts against the session limit', 'toggle', 'Unticked on an existing way: it does not count against the Tag Team Rolls per session.'),
      pair: field('Pair', 'id', 'Every partner must hold a Tag Team way with this same pair.'),
    },
    defaults: { hope: 3, partners: 1, counter: 'source' },
    summary: 'Start a Tag Team Roll for {hope} Hope, partners: {partners} ({counter})[{sessionLimit|sessionLimit}][, paired by {pair}].',
    phrases: { sessionLimit: { false: ', not counting against the session limit' } },
    placement: place(['passive'], 'Only directly in an always-on behaviour without an "Only if" condition.', { unconditional: true, topLevel: true }),
  },
  creation: {
    name: 'Character creation bonus', group: 'class', help: 'Extra HP, Stress, Evasion, domain cards or Experience bonus at character creation.',
    example: { category: 'ancestries', entry: 'clank' },
    fields: {
      hp: field('HP', 'whole', 'Extra HP slots.'), stress: field('Stress', 'whole', 'Extra Stress slots.'),
      evasion: field('Evasion', 'whole', 'Extra Evasion.'), domainCards: field('Domain cards', 'whole', 'Extra domain cards.'),
      experienceBonus: field('Experience bonus', 'whole', 'Extra Experience bonus.'),
      domains: field('Domains', 'list', 'Domains the character can pick from.', { item: 'name' }),
    },
    defaults: { hp: 1 },
    summary: 'At creation: {settings}.',
    placement: place(['passive'], 'Only directly in an always-on behaviour of a class, ancestry, community or transformation.',
      { unconditional: true, topLevel: true, categories: ['classes', 'ancestries', 'communities', 'transformations'] }),
  },
  experienceRefund: {
    name: 'Experience refund', group: 'class', help: 'When an Experience is used, roll dice; on a high result its cost is refunded.',
    example: { category: 'classes', entry: 'wizard-school-of-knowledge-mastery' },
    fields: {
      dice: dice(), diceText: field('Dice text', 'name', 'The same dice as text, such as "1d20".'),
      min: field('Refund on', 'decimal', 'A result of this or more refunds the cost.'),
    },
    defaults: { dice: { count: 1, sides: 20 }, diceText: '1d20', min: 10 },
    summary: 'Using an Experience: roll {dice}, refund on {min} or more.',
    placement: PASSIVE_TOP,
  },
  moveCard: {
    name: 'Vault a card', group: 'class', help: 'Moves a domain card between the loadout and the vault, or swaps cards.',
    example: { category: 'classes', entry: 'sorcerer' },
    fields: {
      operation: choice('Move', 'Vault this card or swap it with a vault card.', opts(['vault', 'to the vault'], ['swap', 'swap with a vault card'])),
      prompt: prompt(),
      permanent: field('Permanently', 'toggle', 'The card stays in the vault.'),
      locked: field('Locked', 'toggle', 'The card cannot come back.'),
      as: resultName(),
    },
    defaults: { operation: 'vault' },
    summary: 'Move a card {operation}[ ("{prompt}")].',
    placement: ANYWHERE,
  },
  replaceAncestry: {
    name: 'Change ancestry', group: 'class', help: 'Replaces the character\'s ancestry, keeping one of its features.',
    example: { category: 'transformations', entry: 'shapeshifter' },
    fields: { ancestry: field('Ancestry', 'name', 'The new ancestry.'), feature: field('Kept feature', 'name', 'The feature kept.') },
    defaults: { ancestry: 'Human', feature: 'Feature' },
    summary: 'Change ancestry to {ancestry}, keeping {feature}.',
    placement: ACTION_ONLY,
  },
  // Expert
  call: {
    name: 'Use a template', group: 'expert', help: 'Runs a template of this catalog with the given inputs.',
    fields: { template: field('Template', 'id', 'Which template.', { ref: 'template' }), args: field('Inputs', 'values', 'The template\'s inputs.'), as: resultName() },
    defaults: { template: 'template', args: {} },
    summary: 'Use {template}.',
    placement: place(['passive', ...ORDINARY, 'claim'], 'Not in an effect ending or an Armor clear.'),
  },
  handler: {
    name: 'Registered handler', group: 'expert', help: 'Runs a handler the app registered.',
    fields: { handler: field('Handler', 'id', 'Which handler.', { ref: 'handler' }), args: field('Inputs', 'values', 'The handler\'s inputs.'), as: resultName() },
    defaults: { handler: 'handler', args: {} },
    summary: 'Run {handler}.',
    placement: ANYWHERE,
  },
};

/**
 * The `{settings}` placeholder of a summary: the step's set fields in words, in this order, joined by commas ({value} is the
 * field's value).
 */
export const SETTING_PHRASES: Readonly<Record<string, Readonly<Record<string, string>>>> = {
  outgoingDamage: {
    proficiency: '+{value} Proficiency', damageDie: 'd{value} damage die', multiplier: 'double damage', magic: 'magic damage',
    maximizeDie: 'one die at its maximum', combo: 'Combo dice', matchingDice: 'matching dice doubled', linkedDamage: '{value} linked damage',
    critical: 'only on a critical', minimumProficiency: 'Proficiency may be 0', rerollBelow: 'reroll dice below {value}',
  },
  damageRules: {
    extraDice: '{value*extraDie}', dropLowest: 'drop the lowest {value}', maximumOnes: 'ones count as the maximum',
    proficiencyOnly: 'only Proficiency dice', onesAs: 'ones count as {value}', onesBonus: '+{value} for each one',
    explode: 'maximum results roll again', typeChoice: 'the player chooses the damage type',
  },
  creation: {
    hp: '{value*hpSlot}', stress: '{value*stressSlot}', evasion: '{value} Evasion', domainCards: '{value*domainCard}',
    experienceBonus: '{value} Experience bonus', domains: 'domains: {value}',
  },
  restConfig: {
    extraMoves: '{value*extraMove}', longMovesInShort: 'long rest moves in a short rest', rest: 'on a {value}', move: 'changes {value}',
    bonus: 'a bonus of {value}', reroll: 'a rest die can be rerolled', additional: 'does not take a move', afterRefresh: 'after uses are refreshed',
    table: 'rolls on a table', craft: 'crafts', cast: 'uses {value}', forage: 'forages', brew: 'brews a potion',
  },
};

/** Phrases of the "When" sentence. */
export const WHEN_PHRASES = {
  passive: 'Always',
  action: { action: 'When you use it', downtime: 'When you use it as a downtime move', rest: 'When you choose it during a rest' } as Readonly<Record<string, string>>,
  actionChat: ' from the chat',
  actionBoth: ' (on the sheet or from the chat)',
  allyDamage: ', also when an ally takes damage',
  before: 'Before',
  after: 'After',
  activation: { automatic: '', optional: ', you may choose to', required: ', you must pick one option to' } as Readonly<Record<string, string>>,
  scope: { sourceWeapon: ' with this weapon', primaryWeapon: ' with the primary weapon', secondaryWeapon: ' with the secondary weapon', anyWeapon: ' with a weapon' } as Readonly<Record<string, string>>,
  /** {classifiers} lists the trigger's `weaponClassifiers`, joined by `or`. */
  classifiers: ' with a weapon classified {classifiers}',
  sourceRoll: 'the roll of “{name}”',
  eventChoice: ', you may choose to',
  watch: { enter: 'As soon as {condition}', exit: 'As soon as it is no longer true that {condition}' } as Readonly<Record<string, string>>,
  /** A watched condition that is always true. */
  watchAlways: { enter: 'Right away', exit: 'Never' } as Readonly<Record<string, string>>,
  claim: 'When another character claims it from the chat',
  onlyIf: 'only if {condition}',
  stepsNone: 'Nothing happens.',
};

/** Phrases of the "Chat report" line that closes a behaviour's plain-words summary. */
export const REPORT_PHRASES = {
  /** {title} is the quoted report title (or `noTitle`), {lines} one of the line phrases. */
  posts: 'Chat report: posts “{title}” to the chat, {lines}.',
  noTitle: '(no title yet)',
  autoLines: 'listing what it did',
  ownLines: 'with its own report lines',
  explicitLines: 'with only what it spends and its “Tell the table” lines (nothing is posted when there is nothing to say)',
  off: 'Chat report: none, nothing is posted to the chat when it is used.',
  requestRoll: 'The roll it asks for gets its own roll card and is shown on the report again.',
  dice: 'The dice it rolls are shown on the report.',
};

/** Words for values in the summary. */
export const VALUE_WORDS = {
  yes: 'yes', no: 'no', always: 'always', never: 'never', all: 'all',
  result: 'the result “{name}”', local: '“{name}”', param: 'the value “{name}”', resource: 'the resource “{name}”',
  state: 'the saved value “{name}”', formula: 'the formula “{expr}”', longFormula: 'a custom formula', custom: 'a custom value',
  list: '{count} values', group: 'several values', steps: '{count} steps', noSteps: 'nothing', none: 'none',
  range: '{min} to {max}',
  /** A worked-out amount: "Stress equal to your level". */
  equalTo: '{noun} equal to {amount}',
  diceFormula: 'dice worked out by a formula',
  // Things the summary names by their label or describes, never by their internal name.
  uses: '{max} per {period}', usesUnknown: 'limited uses', otherUses: 'its uses',
  savedValue: 'the saved value', ownResource: 'a resource of this entry', sharedPool: 'the shared pool', restMove: 'a rest move', actionMenu: 'a button menu',
  rule: 'another behaviour of this entry', template: 'a template', handler: 'a registered handler', mode: 'a mode',
  entity: 'a creature', entry: 'another entry', effect: 'an effect', craft: 'a crafting move', labelled: '“{label}”',
  experienceRoll: 'an Experience roll', companionRoll: 'a companion roll',
  unknownStep: 'Unknown step',
  orJoin: ' or ', andJoin: ' and ', listJoin: ', ',
  otherwise: 'Otherwise:', row: 'On {range}:', rowText: '“{text}”', effectWhile: 'While the effect lasts:',
};

/** Last touches of a summary sentence, where a placeholder's words meet the template's ("the effect an effect"). */
export const SUMMARY_TIDY: ReadonlyArray<readonly [RegExp, string]> = [
  [/\bthe effect an effect\b/g, 'an effect'],
  [/\(starts at none\)/g, '(starts empty)'],
];

