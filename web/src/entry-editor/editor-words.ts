// Every word of the entry editor's screens (list, Basics, Automation, checks, saving), in one place so wording changes
// and searches find them. The words for the format itself (steps, fields, triggers) live in descriptors.ts and for formulas in
// expression-words.ts. These are editor chrome only: what players see lives in the catalogs and texts.json, never here.
// `{x}` placeholders are filled by the screens.

import type { Trigger } from '../automation/schema';

export const EDITOR_WORDS = {
  title: 'Entry editor',
  open: 'Edit entries',
  openHelp: 'Change the name, texts, numbers and automation of any entry.',
  back: 'Back to the compendium',
  // Entry list
  category: 'Category',
  search: 'Find',
  searchPlaceholder: 'Find an entry…',
  newEntry: '+ New entry',
  noEntries: 'No entries match.',
  loading: 'Loading…',
  unsavedMark: 'unsaved',
  pickEntry: 'Pick an entry on the left to edit it, or make a new one.',
  saveHelp: 'Save changes the entry itself (a backup of the old one is kept). Save as new keeps the original and makes a separate entry with a new name.',
  // Header
  unsaved: 'Unsaved changes',
  saved: 'Saved.',
  savedAs: 'Saved as “{name}”.',
  discard: 'Discard changes',
  saveAsNew: 'Save as new…',
  save: 'Save',
  saving: 'Saving…',
  saveBlocked: 'Fix the problems marked in red first.',
  expert: 'Expert view',
  expertHelp: 'Shows formulas, internal names, technical messages and the entry\'s JSON.',
  // Tabs
  tabBasics: 'Basics',
  tabAutomation: 'Automation',
  tabTest: 'Test it',
  tabJson: 'JSON',
  behaviourCount: '{count} behaviours',
  behaviourCountOne: '1 behaviour',
  // Basics
  name: 'Name',
  nameRequired: 'The entry needs a name.',
  cardText: 'Card text',
  cardTextHelp: 'What the player reads on the card. Bold marks the important words.',
  bold: 'B',
  boldLabel: 'Bold',
  italic: 'I',
  italicLabel: 'Italic',
  list: '• List',
  listLabel: 'Bulleted list',
  more: 'More (image, id, notes for the GM)',
  moreHelp: 'Rarely needed. The id is created from the name and stays the same when you rename the entry.',
  image: 'Picture',
  imageHelp: 'The picture\'s path inside the app.',
  id: 'Id',
  feature: 'Feature',
  featureName: 'Feature name',
  featureText: 'Feature text',
  features: 'Features',
  spells: 'Spells',
  partName: 'Name',
  partText: 'Text',
  preview: 'Live preview · as on the card',
  previewHelp: 'Updates as you type.',
  previewButtons: 'Buttons and options:',
  // Automation
  automationIntro: 'A behaviour is one thing this entry does by itself or offers to the player. Read each one like a sentence.',
  sourcePick: 'Behaviours of',
  sourceEntry: 'this entry',
  sourceFeature: 'feature “{name}”',
  sourceSpell: 'spell “{name}”',
  unnamed: '(no name)',
  noBehaviours: 'This has no behaviours yet. The card text alone does nothing in the game.',
  behaviourName: 'Behaviour name',
  behaviourNameHelp: 'Shown in notices and reports.',
  behaviourNumber: 'Behaviour {n}',
  duplicate: 'Duplicate',
  duplicateBlocked: 'This behaviour sets up something an entry can have only once (such as a companion, a death move or a shared pool), so it cannot be copied.',
  delete: 'Delete',
  moveUp: 'Move up',
  moveDown: 'Move down',
  when: 'WHEN',
  onlyIf: 'ONLY IF',
  do: 'DO',
  whatPlayersSee: 'What players see',
  chatButton: 'Chat button style',
  chatButtonAuto: 'Automatic ({style})',
  chatButtonPrimary: 'Primary',
  chatButtonSecondary: 'Secondary',
  chatButtonTertiary: 'Tertiary',
  chatButtonHelp: 'How its button looks on a chat card. A picked style always wins; on a roll card the button also moves to that style’s group (primary with the result, secondary with the features, tertiary with the other buttons).',
  changeType: 'Kind of behaviour',
  moreSettings: 'More settings',
  addBehaviour: '+ Add a behaviour',
  addBehaviourTitle: 'Add a behaviour',
  renameOffer: '{count} texts still say “{old}”. Update them to “{name}”?',
  renameYes: 'Update the texts',
  renameNo: 'Keep them',
  plainWords: 'In plain words',
  showBehaviour: 'Show the settings',
  hideBehaviour: 'Hide the settings',
  plainWordsHelp: 'Written automatically from the behaviour, so you can check it matches the card text.',
  // Chat report
  chatReport: 'CHAT REPORT',
  chatReportPick: 'Post a chat report when it is used?',
  chatReportAuto: 'Yes, listing what it did',
  chatReportExplicit: 'Yes, only what it spends and its “Tell the table” lines',
  chatReportOff: 'No chat report',
  chatReportAutoHelp: 'A card in the chat with the report title, what it cost and a line for each thing it did. Write report lines below to say it in your own words.',
  chatReportExplicitHelp: 'The card shows only what it spends and the lines of its “Tell the table” steps. When there is nothing to say, nothing is posted.',
  chatReportOffHelp: 'Nothing is posted to the chat when it is used. Rolls it asks for still get their own roll card.',
  chatReportAlways: 'This kind of behaviour always posts a chat report.',
  chatReportRequestRoll: 'It asks for a roll: that roll gets its own roll card and is shown again on this report. Pick “No chat report” if the roll card is enough.',
  chatReportDice: 'The dice it rolls are shown on the report.',
  chatReportTest: 'Use “Test it” to see the report as players will.',
  chatReportOffExtras: 'Set while there is no chat report, which the game does not allow: remove them or post a report.',
  // Steps
  stepNumber: 'Step {n}',
  edit: 'Edit',
  done: 'Done',
  removeStep: 'Remove step',
  addStep: '+ Add a step',
  noSteps: 'No steps yet: this behaviour does nothing.',
  customStep: 'A step the editor cannot show (kept as it is; change it in expert view).',
  otherSettings: 'Other settings, kept as they are',
  // Step picker
  pickerTitle: 'Add a step to “{name}”',
  pickerWhere: 'Steps run from top to bottom. This one goes at the end.',
  pickerWhereAfter: 'Steps run from top to bottom. This one goes after step {n}.',
  pickerCommon: 'Most used',
  pickerFind: 'Find a step',
  pickerDisabled: 'Greyed-out steps don\'t fit this kind of behaviour. The reason is shown on the card.',
  pickerClassNote: '“Class mechanics” holds the rare special cases (summons, companions, Beastform…).',
  pickerAdd: 'Add this step',
  pickerExample: 'Example from the catalog: {name}',
  /** Joins the example's steps: "Spend 1 Stress, then ask for a roll". */
  pickerThen: ', then ',
  pickerFields: 'You set:',
  close: 'Close',
  cancel: 'Cancel',
  // Fields
  notSet: 'not set',
  set: 'Set',
  clear: 'Clear',
  add: 'Add',
  remove: 'Remove',
  addItem: '+ Add',
  addOption: '+ Add an option',
  optionLabel: 'Option {n}',
  addValue: '+ Add a value',
  valueName: 'Name',
  howMuch: 'How much?',
  fixed: 'A fixed number',
  based: 'Based on…',
  dependsOn: 'Depends on…',
  dice: 'Dice',
  expertFormula: 'Expert formula',
  pickedQuantity: 'The option picked ({options})',
  pickedCase: 'If {option} is picked',
  pickedOtherwise: 'Otherwise',
  times: '×',
  timesLabel: 'Multiplied by',
  plus: '+',
  plusLabel: 'Plus',
  diceCount: 'How many dice',
  diceSides: 'Die size',
  diceBonus: 'Plus',
  custom: 'Custom',
  customFormula: 'Custom formula · {words}',
  customValue: 'a custom value',
  openInExpert: 'Open in expert view',
  customKept: 'It is kept exactly as it was, so editing the rest of the entry never breaks it.',
  formulaInvalid: 'This formula cannot be read.',
  formulaHelp: 'A formula of the automation format; the checks say whether the game accepts it here.',
  numberInvalid: 'Enter a number.',
  yes: 'yes',
  no: 'no',
  textList: 'one per line',
  // Conditions
  conditionAll: 'All of these are true',
  conditionAny: 'Any of these is true',
  conditionNone: 'Always (no condition).',
  addCondition: '+ Add a condition',
  removeCondition: 'Remove',
  conditionIs: 'is',
  conditionIsNot: 'is not',
  conditionAboutRoll: 'About the roll',
  conditionAboutYou: 'About you',
  conditionAboutEvent: 'About what happened',
  conditionExpert: 'Expert',
  conditionWrite: 'Write a formula…',
  conditionFormula: 'Expert: the formula these conditions make',
  conditionGroup: 'A group of conditions: {words}',
  conditionName: 'Name',
  thisOne: 'this one',
  anyOne: 'any',
  // Texts
  required: 'required',
  textsHelp: 'Words in {curly braces} are filled in by the game: {placeholders}. Write {{ or }} for a brace itself.',
  textsMore: 'More texts',
  suggestion: 'Use “{text}”',
  textEmpty: 'Players would see nothing here. Write a text.',
  // Checks
  checks: 'Checks',
  checksNone: 'No problems found',
  checksHelp: 'The game\'s own checks run on every change. Errors (red) must be fixed before Save; warnings (amber) don\'t block.',
  goToStep: 'Go to the step',
  goTo: 'Show me',
  fix: 'Fix it',
  hostChecks: 'The host refused to save because of these problems:',
  technical: 'Technical: {message} ({path})',
  // Expert JSON
  jsonHelp: 'The entry exactly as it is saved. Changes here are checked before they are applied.',
  jsonApply: 'Apply',
  jsonRevert: 'Reset to the current entry',
  jsonInvalid: 'This is not valid JSON: {message}',
  jsonNotObject: 'The entry must be one JSON object.',
  jsonId: 'The id must stay “{id}”. To make a separate entry, use Save as new.',
  jsonRejected: 'Not applied: the game does not accept this entry.',
  jsonApplied: 'Applied.',
  jsonPending: 'Apply or reset the JSON you typed first.',
  // Saving
  saveAsTitle: 'Save as a new entry',
  saveAsText: 'Your changes become a separate {kind}. “{name}” stays as it was.',
  newTitle: 'New entry',
  newText: 'A new {kind} with only a name. Add the rest once it is created.',
  newName: 'New name',
  newNameHelp: 'Players will see it in the compendium under this name.',
  nameTaken: 'A {kind} with this name already exists. Choose a different name.',
  nameMissing: 'Enter a name.',
  conflictTitle: 'Someone else changed this entry',
  conflict: 'This entry was saved from another window or edited directly since you opened it, so your changes were not saved. Reload it to see the other changes (your changes here are lost), or keep editing and use Save as new.',
  conflictReload: 'Reload the entry',
  conflictKeep: 'Keep editing',
  discardTitle: 'Discard changes?',
  discardText: 'Your changes to “{name}” are lost.',
  discardYes: 'Discard',
  leaveTitle: 'Leave this entry?',
  leaveText: 'You have unsaved changes to “{name}”. Leaving discards them.',
  leaveYes: 'Discard and leave',
  stay: 'Stay',
  failed: 'Could not save: {message}',
  loadFailed: 'Could not load: {message}',
} as const;

/**
 * The "When" part read as a sentence with dropdowns in it, one per kind of behaviour. `{field}`
 * is that trigger field's control; fields a sentence does not name, and rare ones, are under "More settings". `options` words a
 * dropdown's choices to fit the sentence (the values are the descriptors'); `toggles` is the text next to a tick box.
 */
export const WHEN_SENTENCES = {
  passive: 'It is always on while the character has this.',
  action: 'The player presses its button {timing}, {visibility}.',
  roll: '{phase} {audience} {on} {scope}, it is {activation}{defaultOn}.',
  event: 'It happens {event}.',
  eventChoice: 'It happens {event}, and it is {activation}{defaultOn}.',
  watch: 'It happens as soon as {condition} {edge}.',
  claim: 'Another character claims it from a chat report this entry posted. {exclusive} {sourceOnly}',
  options: {
    timing: { action: 'any time', downtime: 'as a downtime move', rest: 'during a rest' },
    visibility: { sheet: 'on the character sheet', chat: 'in the chat', both: 'on the sheet and in the chat' },
    phase: { before: 'Before', after: 'After' },
    audience: { self: 'you make', ally: 'an ally makes', any: 'anyone makes', otherPlayer: 'another player makes' },
    scope: { any: 'with or without a weapon', sourceWeapon: 'with this weapon', primaryWeapon: 'with the primary weapon',
      secondaryWeapon: 'with the secondary weapon', anyWeapon: 'with any weapon' },
    activation: { automatic: 'something that always happens', optional: 'a choice the player may take', required: 'a choice the player must make' },
    edge: { enter: 'becomes true', exit: 'stops being true' },
  } as Readonly<Record<string, Readonly<Record<string, string>>>>,
  /** A dropdown of a field the entry leaves out: what the game does then. */
  unset: {
    timing: 'any time', visibility: 'on the character sheet', audience: 'you make', scope: 'with or without a weapon', edge: 'becomes true',
  } as Readonly<Record<string, string>>,
  toggles: {
    defaultOn: 'ticked at first',
    exclusive: 'Only one character can claim it.',
    sourceOnly: 'Only the character who posted the report can claim it.',
  } as Readonly<Record<string, string>>,
} as const;

/** The words of the condition rows' own dropdowns. */
export const CONDITION_ROW_WORDS = {
  has: {
    effect: 'You hold the effect', effectTag: 'You hold an effect tagged', feature: 'You have the feature', sheetFeature: 'Your sheet lists the feature',
    pool: 'You have the shared pool', card: 'You have the domain card', loadout: 'This domain card is in your loadout',
  } as Readonly<Record<string, string>>,
  equipped: { armor: 'Armor', weapons: 'A weapon', items: 'An item' } as Readonly<Record<string, string>>,
  equippedWhich: { thisOne: 'this one', any: 'any' } as Readonly<Record<string, string>>,
  equippedIs: 'is equipped',
  roll: 'The roll',
  rollIs: 'is',
  picked: 'The player picked',
  total: 'with a total of at least',
} as const;

/** The kinds of behaviour offered by "+ Add a behaviour", in display order, with an example each. */
export const BEHAVIOUR_KINDS: ReadonlyArray<{ type: Trigger['type']; name: string; example: string }> = [
  { type: 'action', name: 'A button the player presses', example: 'e.g. spend 1 Stress to make a Spellcast roll' },
  { type: 'passive', name: 'A bonus that is always on', example: 'e.g. +1 Evasion while this is equipped' },
  { type: 'roll', name: 'An option in a roll window, or a button after a roll', example: 'e.g. +1d6 to damage, tick to use' },
  { type: 'event', name: 'When something happens', example: 'e.g. before you take damage, after a rest' },
  { type: 'watch', name: 'When something becomes true', example: 'e.g. when your last Hit Point is marked' },
  { type: 'claim', name: 'Something another character claims', example: 'e.g. an ally takes the bonus from your chat report' },
];

/**
 * "+ Add a behaviour" shortcut for a usage limit: an always-on behaviour holding one
 * "Uses per …" step, once per long rest by default (rest, short rest, long rest, scene and session can be picked).
 */
export const LIMIT_BEHAVIOUR = { name: 'Limited uses', example: 'e.g. once per long rest, twice per scene, once per session' } as const;

/**
 * "+ Add a behaviour" › "Start from a common pattern": a behaviour with its steps already in place
 * (presets.ts), named and explained here. Only the presets that would be valid here are offered.
 */
export const PRESET_WORDS = {
  title: 'Start from a common pattern',
  statBonus: { name: 'Stat bonus', example: 'e.g. +1 Evasion while you have this (like Earthkin, Galapa)' },
  consumable: { name: 'Potion or consumable', example: 'e.g. drink it to get an effect, then it is used up (like Attune Potion, Aetherflower Tea)' },
  rollBonus: { name: 'Roll bonus option', example: 'e.g. tick it in the roll window: +1 to the roll for 1 Hope (like Centaur, Emberkin)' },
  payTo: { name: 'Pay to do something', example: 'e.g. spend Hope or mark Stress to get an effect (like Drakona, Dwarf, Guardian)' },
  makeRoll: { name: 'Make a roll', example: 'e.g. a button that asks for an Agility roll (like Katari, Fungril)' },
  helpAllies: { name: 'Help allies', example: 'e.g. pick an ally, who gains 1 Hope (like Halfling\'s Luckbringer)' },
} as const;

/** The words of the `{placeholders}` players' texts use most; others are "filled in by the game". */
export const PLACEHOLDER_WORDS: Readonly<Record<string, string>> = {
  source: 'the entry\'s name', amount: 'the number', label: 'the behaviour\'s name', die: 'the die', result: 'the result',
  resource: 'the resource', count: 'how many', name: 'the name', actor: 'the character', value: 'the value', dice: 'the dice',
  total: 'the total', effect: 'the effect', cost: 'the cost', ally: 'the ally', item: 'the item',
};
export const PLACEHOLDER_OTHER = 'filled in by the game';

/** The words of the checks: what kind of problem a validator code means, in plain words. */
export const CHECK_WORDS: Readonly<Record<string, string>> = {
  texts: 'A text players see is missing.',
  text: 'A text players see is not valid.',
  label: 'The name is missing or not valid.',
  context: 'This does not fit this kind of behaviour.',
  reference: 'This refers to something the entry does not have, such as uses or a resource that are not set up.',
  duplicate: 'Two parts of this entry have the same internal name.',
  declaration: 'Uses, resources and saved values must be set up in an always-on behaviour.',
  bounds: 'A number is too big or too small.',
  limit: 'Something is too long or there are too many.',
  value: 'A setting has a value the game does not accept.',
  type: 'A setting has the wrong kind of value.',
  enum: 'A setting has a value the game does not know.',
  expression: 'A formula cannot be read.',
  scope: 'A formula uses something that is not available here.',
  trigger: 'The “When” part of this behaviour is not valid.',
  presentation: 'A display setting does not fit this behaviour.',
  resource: 'Something is wrong with what is spent or changed.',
  state: 'Something is wrong with a saved value.',
  effect: 'Something is wrong with an effect.',
  choice: 'Something is wrong with the options to pick from.',
  schema: 'A part of this entry is missing or has a value the game does not accept.',
  other: 'The game does not accept this.',
};

export const CHECK_PLACES = {
  entry: 'The entry',
  behaviour: '“{label}”',
  step: 'step {n}, {name}',
  inside: '{outer} › {inner}',
  field: '{place}: {field}',
  noSteps: 'This behaviour has no steps yet, so it does nothing.',
} as const;

/** The per-category fields of the Basics tab (paths inside the entry). Values not listed in `options` are kept and offered. */
export interface BasicsField {
  path: readonly string[];
  label: string;
  kind: 'text' | 'long' | 'number' | 'select' | 'toggle' | 'list' | 'link';
  options?: ReadonlyArray<readonly [string, string]>;
  /** `link`: the category whose entries the dropdown offers (paired-links.ts keeps both sides agreeing). */
  link?: string;
  help?: string;
}

const pairs = (...values: string[]) => values.map(value => [value, value] as const);
const TRAITS = pairs('Agility', 'Strength', 'Finesse', 'Instinct', 'Presence', 'Knowledge');
const RARITIES = pairs('Common', 'Uncommon', 'Rare', 'Legendary', 'Foraged');
const TIER: BasicsField = { path: ['tier'], label: 'Tier', kind: 'number' };

export const BASICS_FIELDS: Readonly<Record<string, readonly BasicsField[]>> = {
  'domain-cards': [
    { path: ['domain'], label: 'Domain', kind: 'select', options: pairs('Arcana', 'Blade', 'Blood', 'Bone', 'Codex', 'Dread', 'Grace', 'Midnight', 'Sage', 'Splendor', 'Valor') },
    { path: ['cardType'], label: 'Card type', kind: 'select', options: pairs('Ability', 'Spell', 'Grimoire') },
    { path: ['level'], label: 'Level', kind: 'number' },
    { path: ['recall'], label: 'Recall cost', kind: 'number' },
  ],
  weapons: [
    TIER,
    { path: ['weapon', 'slot'], label: 'Slot', kind: 'select', options: [['primary', 'Primary'], ['secondary', 'Secondary']] },
    { path: ['weapon', 'trait'], label: 'Trait', kind: 'select', options: [...TRAITS, ['Spellcast', 'Spellcast']] },
    { path: ['weapon', 'range'], label: 'Range', kind: 'select', options: pairs('Melee', 'Very Close', 'Close', 'Far', 'Very Far') },
    { path: ['weapon', 'damage', 'dice'], label: 'Damage dice', kind: 'text', help: 'Such as d8 or 2d6.' },
    { path: ['weapon', 'damage', 'bonus'], label: 'Damage bonus', kind: 'number' },
    { path: ['weapon', 'damage', 'type'], label: 'Damage type', kind: 'select', options: [['physical', 'Physical'], ['magic', 'Magic']] },
    { path: ['weapon', 'burden'], label: 'Burden', kind: 'select', options: pairs('One-Handed', 'Two-Handed') },
    { path: ['weapon', 'throwable'], label: 'Throwable', kind: 'toggle',
      help: 'Melee weapons only. The sheet offers a Throw attack: Finesse, Very Close range; the weapon is unequipped after the throw.' },
    { path: ['weapon', 'classifiers'], label: 'Classifiers', kind: 'list',
      help: 'One per line, such as arrows, ammunition or firearm. Hidden from players; the Weapon kinds of a roll behaviour select weapons by them. Classifiers never imply each other: a bow lists both arrows and ammunition.' },
    { path: ['starter'], label: 'Offered at character creation', kind: 'toggle' },
    { path: ['pairedItem'], label: 'Linked item', kind: 'link', link: 'items',
      help: 'Characters who own that item also get this weapon to equip, one for each.' },
  ],
  armor: [
    TIER,
    { path: ['armor', 'score'], label: 'Armor Score', kind: 'number' },
    { path: ['armor', 'major'], label: 'Major threshold', kind: 'number' },
    { path: ['armor', 'severe'], label: 'Severe threshold', kind: 'number' },
    { path: ['starter'], label: 'Offered at character creation', kind: 'toggle' },
  ],
  items: [
    { path: ['rarity'], label: 'Rarity', kind: 'select', options: RARITIES },
    { path: ['startingKit'], label: 'Part of the starting kit', kind: 'toggle',
      help: 'Every new character from the Character Mancer gets one.' },
    { path: ['pairedWeapon'], label: 'Linked weapon', kind: 'link', link: 'weapons',
      help: 'Each one the character owns also gives them this weapon to equip.' },
  ],
  consumables: [{ path: ['rarity'], label: 'Rarity', kind: 'select', options: RARITIES }],
  classes: [
    { path: ['kind'], label: 'Class or subclass', kind: 'select', options: [['class', 'Class'], ['subclass', 'Subclass card']] },
    { path: ['parent'], label: 'Belongs to class', kind: 'text' },
    { path: ['stage'], label: 'Card', kind: 'select', options: [['foundation', 'Foundation'], ['specialization', 'Specialization'], ['mastery', 'Mastery']] },
    { path: ['domains'], label: 'Domains', kind: 'list', help: 'One per line.' },
    { path: ['spellcastTrait'], label: 'Spellcast trait', kind: 'select', options: TRAITS },
    { path: ['startingHp'], label: 'Starting Hit Points', kind: 'number' },
    { path: ['startingEvasion'], label: 'Starting Evasion', kind: 'number' },
  ],
  ancestries: [],
  communities: [],
  transformations: [],
};

/** The rolls the "Test it" tab can make, in words. */
export type SituationId = 'action' | 'attack' | 'weaponDamage' | 'spellcast' | 'spellDamage' | 'reaction';
export const SITUATIONS: Readonly<Record<SituationId, string>> = {
  action: 'An action roll',
  attack: 'An attack roll with the equipped weapon',
  weaponDamage: 'Damage after a successful weapon attack',
  spellcast: 'A Spellcast roll',
  spellDamage: 'Damage of a spell',
  reaction: 'A reaction roll',
};

/**
 * The words of the "Test it" tab and of its step-by-step list. The player texts it shows (buttons, options, reports, roll
 * labels) come from the entry and texts.json, as on the sheet; these are the tab's own words.
 */
export const TEST_WORDS = {
  intro: 'Try your changes on a pretend character. Nothing is saved, sent to the chat or shown to players. The test always uses what you see in the editor, unsaved changes included.',
  loading: 'Loading the sample characters…',
  catalogFailed: 'The catalogs for the sample characters could not be loaded (the host answered {status}).',
  buildFailed: 'The sample character could not be built: {message}',
  notLoaded: 'The entry could not be read the way the game reads it.',
  problemsTitle: 'This entry has problems, so it cannot be tried yet.',
  goToProblem: 'Go to the problem',
  // Sample character
  sampleHeading: '1 · Sample character',
  sample: 'Character',
  sampleOption: '{name} · {className}, level {level}',
  className: 'Class',
  classAuto: 'The sample’s own (or the one this entry needs)',
  level: 'Level',
  hope: 'Hope',
  stress: 'Marked Stress',
  hp: 'Marked Hit Points',
  armorMarked: 'Marked Armor Slots',
  weapon: 'Weapon',
  weaponAuto: 'The sample’s own',
  fear: 'GM Fear',
  dice: 'Roll as',
  diceHelp: 'Fixed dice, used in order (for example “4 6”). Leave empty for random dice.',
  answers: 'Questions to the player',
  answersAuto: 'Answer with the first choice',
  answersAsk: 'Ask me each time',
  difficulty: 'Difficulty of test rolls',
  difficultyHelp: 'Leave empty when the GM keeps it secret.',
  reset: 'Start over',
  resetHelp: 'Forgets what earlier tries spent or changed.',
  summary: '{traits} · Proficiency {proficiency} · Evasion {evasion}',
  weaponLine: 'Weapon: {name} ({damage})',
  placement: 'This entry: {where}',
  missing: 'Not on this sample: {names}',
  allyLine: 'Ally for rolls of other characters: {name} · {className}, level {level}',
  placedCard: 'in the loadout',
  placedWeapon: 'equipped',
  placedArmor: 'worn',
  placedItem: 'in the inventory',
  placedConsumable: 'in the inventory ({count} of them)',
  placedClass: 'the character’s class',
  placedSubclass: 'the character’s subclass',
  placedAncestry: 'the character’s ancestry',
  placedCommunity: 'the character’s community',
  placedTransformation: 'the character’s transformation',
  placedNothing: 'not on the sheet (it has nothing the sheet can hold)',
  // What the player sees
  playerHeading: '2 · What the player sees',
  rowsNone: 'This entry shows no buttons or counters on the sheet.',
  actionBlocked: '“{name}” cannot be used now: {reason}',
  sourceProblem: 'The automation of “{name}” cannot run, so the game would not offer it.',
  viewProblem: 'The sheet could not show “{name}”.',
  passiveHeading: 'Numbers on the sheet',
  passiveNone: 'This entry changes no numbers on the sheet by itself.',
  passiveRow: '{label}: {before} → {after}',
  rollHeading: 'Try a roll',
  situation: 'Roll',
  optionsNone: 'This entry offers nothing on this roll.',
  passiveOnRoll: 'Added to this roll by itself:',
  rollButton: 'Roll to chat',
  afterHeading: 'On the roll in chat',
  afterNone: 'This entry offers nothing on the roll in chat.',
  notesHeading: 'Runs during play (not tried here)',
  chatHeading: 'Chat preview',
  chatEmpty: 'Press a button or make a roll to see what the chat would show.',
  // Step by step
  traceHeading: '3 · Step by step',
  traceEmpty: 'What happens is explained here, step by step.',
  goToStep: 'Go to the step',
  goToBehaviour: 'Go to the behaviour',
  notes: {
    chatAction: '“{name}”: {when}. It is offered on a chat card during play, so it is not tried here.',
    restAction: '“{name}”: {when}. It is offered in the rest dialog during play, so it is not tried here.',
    hiddenAction: '“{name}” has no button of its own; other behaviours or the host start it during play.',
    event: '“{name}”: {when}. The game starts it during play, so it is not tried here.',
    watch: '“{name}”: {when}. It runs by itself during play, so it is not tried here.',
    claim: '“{name}”: another character claims it from the chat. The host handles claims during play.',
    other: '“{name}” runs during play; it is not tried here.',
    beforeOthers: '“{name}”: {when}. A roll dialog shows only the options of the rolling character’s own sheet, so the game never offers this one.',
  },
  // The trace
  pressed: 'Pressed “{label}”.',
  conditionMet: 'Checked “{condition}”: yes.',
  conditionNotMet: 'Checked “{condition}”: no, so it is not offered.',
  conditionError: 'Checked “{condition}”: the game could not tell, so it is not offered.',
  someCondition: 'only if its condition holds',
  blocked: 'Not possible right now: {reason}',
  confirmed: 'Asked the player to confirm “{text}”: yes.',
  asked: 'Asked the player “{prompt}”: {answer}.',
  dieFixed: 'Rolled a d{sides}: {face} (your fixed die).',
  dieRandom: 'Rolled a d{sides}: {face} (random).',
  skipped: 'Stopped: the behaviour is not available right now.',
  cancelled: 'Stopped: a question was not answered, so nothing happened.',
  stopped: 'Stopped: {reason}',
  stoppedAtStep: 'Stopped at step {n} ({step}): {reason}',
  noReport: 'Nothing is posted to the chat for this.',
  finished: 'Done.',
  helpAllyHost: 'This opens the Help an Ally dialog during play, which picks the ally to help; it is not tried here.',
  deathMoveHost: 'This is resolved in the Death move dialog during play; it is not tried here.',
  borrowHost: 'Borrowing a card needs another player’s cards, which the host lists during play.',
  requestedRollDone: 'Made the roll it asked for with your test dice (the roll dialog’s own options are not offered here).',
  chatRollHost: 'The host rolls this in play; shown here with your test dice.',
  damageDialog: 'The player’s damage dialog opens here in play; shown here with your test dice.',
  postedRollHost: 'The host changes the roll in chat during play; the roll card above does not show that change.',
  inviteHost: 'Other players can claim what it offers from the chat; the host handles that during play.',
  followUpHost: 'Its chat card gets a follow-up button in play.',
  rolling: 'Made {situation}.',
  passivePart: 'Added by itself: {label} {amount}.',
  optionOn: 'Ticked “{name}”.',
  optionOff: '“{name}” was not ticked.',
  optionAutomatic: '“{name}” applies by itself.',
  optionBlocked: '“{name}” cannot be used: {reason}',
  spellDamageBase: 'A spell’s own damage dice are rolled by the button that casts it; only what this entry adds is rolled here.',
  rolled: 'The roll came to {total}.',
  afterAutomatic: 'After the roll, “{name}” ran by itself.',
  // Rolls of an ally (behaviours for others' rolls)
  roller: 'Who rolls',
  rollerSelf: '{name} (this character)',
  rollerAlly: '{name}, an ally',
  rollerHelp: 'This entry reacts to your own rolls and to other characters’ rolls. Pick who makes the roll in chat.',
  rollerAllyOnly: 'This entry reacts to other characters’ rolls, so {ally}, an ally of {name}, makes the roll here.',
  allyOptions: 'The roll dialog of an ally shows only the ally’s own options, so this entry offers nothing before this roll.',
  allyRolling: '{ally}, an ally of {name}, made {situation}.',
  afterOnAlly: 'In play, {name} sees these buttons on {ally}’s roll in chat.',
  afterOffered: '“{name}” is offered on the roll in chat.',
  afterOfferedAlly: '“{name}” is offered on the roll in chat. In play, {holder} sees this button on {ally}’s roll.',
  afterBlocked: '“{name}” is shown on the roll in chat, but cannot be used: {reason}',
  notOfferedKind: '“{name}” is not offered: it is for “{when}”, and this is another kind of roll.',
  notOfferedRoller: '“{name}” is not offered: it is for “{when}”, and {roller} made this roll.',
  notOfferedPickAlly: ' Choose “{ally}” under “Who rolls” to try it.',
  notOfferedPickSelf: ' Choose “{name}” under “Who rolls” to try it.',
  notOfferedCondition: '“{name}” is not offered: checked “{condition}”: no.',
  notOfferedConditionError: '“{name}” is not offered: the game could not check “{condition}”.',
  notOfferedUsedUp: '“{name}” is not offered: no uses are left. “Start over” gives them back.',
  notOfferedNothing: '“{name}” is not offered: this roll has nothing it could change.',
  postedOutcomeShown: 'The roll in the chat preview now counts as rolled with {outcome}. In play the host makes this change to the roll in chat.',
  postedRollPartly: 'The host changes the roll in chat during play; the chat preview shows only its new Hope or Fear, not the other changes.',
  outcomeHope: 'Hope',
  outcomeFear: 'Fear',
  changed: 'This behaviour changed. Make the roll again.',
  outdated: 'The entry changed since the last try. Try it again.',
  someResource: 'a resource of this entry',
  sharedPool: 'a shared resource',
  anEffect: 'an effect',
  op: {
    between: ' ({before} → {after})',
    spend: 'Paid {amount} {resource}{between}.',
    gain: 'Gained {amount} {resource}{between}.',
    mark: 'Marked {amount} {resource}{between}.',
    clear: 'Cleared {amount} {resource}{between}.',
    set: 'Set {resource} to {amount}{between}.',
    fear: 'Changed the GM’s Fear{between}.',
    use: 'Used it: {used} of {max} uses taken.',
    consume: 'Used up {amount} of the item{between}.',
    applyEffect: 'Gave the effect “{effect}”.',
    removeEffect: 'Ended an effect.',
    setState: 'Remembered a value for later.',
    clearState: 'Forgot a remembered value.',
    rollModifier: 'Added {amount} to the roll.',
    rollModifierNone: 'Added nothing to the roll.',
    difficulty: 'Set the roll’s Difficulty to {value}.',
    trait: 'The roll uses {trait} instead.',
    withHope: 'The roll counts as rolled with Hope.',
    withFear: 'The roll counts as rolled with Fear.',
    report: 'Told the player: “{text}”',
    reportEmpty: 'Told the player something.',
    rolled: 'Rolled: {total}.',
    requestRoll: 'Asked for a roll.',
    chatRoll: 'Posted a roll to the chat.',
    damage: 'Asked for a damage roll.',
    modify: 'Changed a number on the sheet by {amount}.',
    generic: '{name}.',
    other: 'Did something only the game tracks',
  },
  fail: {
    unpayable: 'there is not enough to pay for it.',
    exhausted: 'no uses are left.',
    range: 'the number is outside what this step allows.',
    interaction: 'it needs something only the real sheet or the host has.',
    reference: 'it reads something this sample character does not have.',
    nodice: 'there is no die it can change.',
    other: 'the game could not run this step here.',
  },
  stats: {
    evasion: 'Evasion',
    armorSlots: 'Armor Score',
    major: 'Major threshold',
    severe: 'Severe threshold',
    proficiency: 'Proficiency',
    loadoutMax: 'Loadout size',
    hp: 'Hit Point slots',
    stress: 'Stress slots',
    hope: 'Hope slots',
  },
} as const;

/** A category's entries named in the singular ("a domain card with this name already exists"). */
export const CATEGORY_KIND: Readonly<Record<string, string>> = {
  'domain-cards': 'domain card', weapons: 'weapon', armor: 'armor', items: 'item', consumables: 'consumable', classes: 'class or subclass',
  ancestries: 'ancestry', communities: 'community', transformations: 'transformation',
};

/**
 * Linked item and weapon (paired-links.ts): the dropdown, the writes that keep the other entry pointing back, and the check.
 * `{name}` is the other entry, `{kind}` its kind ("weapon"), `{self}` this entry's kind.
 */
export const LINK_WORDS = {
  none: 'None',
  loadingOption: 'The linked {kind} (list still loading)',
  missingOption: 'A {kind} that no longer exists',
  updating: 'Updating the linked entries…',
  linkedBack: 'Also linked “{name}” ({kind}) back to this {self}.',
  unlinkedOld: 'Also removed the link back from “{name}” ({kind}).',
  unlinkedOther: 'Also unlinked “{name}” ({self}): “{target}” can be linked to one {self} only.',
  gone: 'The linked {kind} no longer exists, so nothing was linked back.',
  failed: 'Could not update “{name}” ({kind}): {message}',
  listFailed: 'Could not read the {kind} list to link back: {message}',
  conflict: 'it was changed elsewhere meanwhile.',
  failedHint: 'This entry is saved, but the link only goes one way until the other entry is updated. Characters cannot use the pair until then.',
  tryAgain: 'Try again',
  missing: 'This links to a {kind} that no longer exists, so characters get no {kind} from it.',
  oneWay: '“{name}” ({kind}) does not link back to this {self}, so characters cannot use the pair.',
  clear: 'Clear the link',
  linkBack: 'Link it back',
  /** Save as new on a linked entry: the copy is saved without the link (the original keeps its pair). */
  copyNotLinked: {
    items: 'The copy is not linked to a weapon; pick one under Linked weapon if it should give one.',
    weapons: 'The copy is not linked to an item; pick one under Linked item if it should come with one.',
  },
} as const;

/** The meta line of an entry in the list and the preview ("Blade · 4"). */
export const META_WORDS = { level: 'Level {n}', tier: 'Tier {n}', recall: 'Recall {n}', separator: ' · ' } as const;

/** Fills `{name}` placeholders of an editor word. */
export function words(template: string, values: Record<string, string | number> = {}): string {
  return template.replace(/\{(\w+)\}/g, (match, key: string) => values[key] !== undefined ? String(values[key]) : match);
}

/**
 * Adding, renaming, moving and removing an entry's features and spells (Basics, parts.ts). A new part's name and text are
 * written by the GM: nothing here is ever put into the entry.
 */
export const PART_WORDS = {
  addFeature: '+ Add a feature',
  addSpell: '+ Add a spell',
  featureNumber: 'Feature {n}',
  spellNumber: 'Spell {n}',
  kind: 'Kind',
  hopeFeature: 'Hope feature',
  classFeature: 'Class feature',
  subclassFeature: 'Subclass feature',
  moveUpLabel: 'Move “{name}” up',
  moveDownLabel: 'Move “{name}” down',
  removeLabel: 'Remove “{name}”',
  newHelp: 'A new one starts empty: write the name and the text players see.',
  removeTitle: 'Remove “{name}”?',
  removeYes: 'Remove it',
  removeNo: 'Keep it',
  removeNew: 'It was added since the last save, so no character has it yet.',
  removeSpell: 'Characters who have this grimoire lose the spell from their card the next time their sheet loads. A character whose spells were changed by hand keeps their own list.',
  removeSingle: 'Characters who carry this {kind} lose the feature from their copy the next time their sheet loads. A character whose copy of the feature was changed by hand keeps it.',
  removeSaved: 'Characters who have “{name}” lose it the next time their sheet loads, together with its uses and anything else saved for it. Their player gets a note in chat. Renaming or moving it instead is safe: characters keep it.',
  nameMissing: 'Write the name players see.',
  textMissing: 'Write the text players see.',
} as const;
