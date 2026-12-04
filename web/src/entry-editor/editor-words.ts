// Task CE4: every word of the entry editor's screens (list, Basics, Automation, checks, saving), in one place so wording changes
// (CE7) and searches find them. The words for the format itself (steps, fields, triggers) live in descriptors.ts and for formulas in
// expression-words.ts. These are editor chrome only: what players see lives in the catalogs and texts.json, never here.
// `{x}` placeholders are filled by the screens.

import type { Trigger } from '../automation-v2/schema';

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
  testPlaceholder: 'Trying a behaviour on a sample character comes in a later version of the editor.',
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
  changeType: 'Kind of behaviour',
  moreSettings: 'More settings',
  addBehaviour: '+ Add a behaviour',
  addBehaviourTitle: 'Add a behaviour',
  renameOffer: '{count} texts still say “{old}”. Update them to “{name}”?',
  renameYes: 'Update the texts',
  renameNo: 'Keep them',
  plainWords: 'In plain words',
  plainWordsHelp: 'Written automatically from the behaviour, so you can check it matches the card text.',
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

/** The kinds of behaviour offered by "+ Add a behaviour", in the mockup's order, with an example each. */
export const BEHAVIOUR_KINDS: ReadonlyArray<{ type: Trigger['type']; name: string; example: string }> = [
  { type: 'action', name: 'A button the player presses', example: 'e.g. spend 1 Stress to make a Spellcast roll' },
  { type: 'passive', name: 'A bonus that is always on', example: 'e.g. +1 Evasion while this is equipped' },
  { type: 'roll', name: 'An option in a roll window, or a button after a roll', example: 'e.g. +1d6 to damage, tick to use' },
  { type: 'event', name: 'When something happens', example: 'e.g. before you take damage, after a rest' },
  { type: 'watch', name: 'When something becomes true', example: 'e.g. when your last Hit Point is marked' },
  { type: 'claim', name: 'Something another character claims', example: 'e.g. an ally takes the bonus from your chat report' },
];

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
  kind: 'text' | 'long' | 'number' | 'select' | 'toggle' | 'list';
  options?: ReadonlyArray<readonly [string, string]>;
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
    { path: ['starter'], label: 'Offered at character creation', kind: 'toggle' },
  ],
  armor: [
    TIER,
    { path: ['armor', 'score'], label: 'Armor Score', kind: 'number' },
    { path: ['armor', 'major'], label: 'Major threshold', kind: 'number' },
    { path: ['armor', 'severe'], label: 'Severe threshold', kind: 'number' },
    { path: ['starter'], label: 'Offered at character creation', kind: 'toggle' },
  ],
  items: [{ path: ['rarity'], label: 'Rarity', kind: 'select', options: RARITIES }],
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

/** A category's entries named in the singular ("a domain card with this name already exists"). */
export const CATEGORY_KIND: Readonly<Record<string, string>> = {
  'domain-cards': 'domain card', weapons: 'weapon', armor: 'armor', items: 'item', consumables: 'consumable', classes: 'class or subclass',
  ancestries: 'ancestry', communities: 'community', transformations: 'transformation',
};

/** The meta line of an entry in the list and the preview ("Blade · 4"). */
export const META_WORDS = { level: 'Level {n}', tier: 'Tier {n}', recall: 'Recall {n}', separator: ' · ' } as const;

/** Fills `{name}` placeholders of an editor word. */
export function words(template: string, values: Record<string, string | number> = {}): string {
  return template.replace(/\{(\w+)\}/g, (match, key: string) => values[key] !== undefined ? String(values[key]) : match);
}
