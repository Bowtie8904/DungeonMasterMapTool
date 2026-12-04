// Task CE5: the ready-made sample characters of the "Test it" tab and their starting values, in one place (the text rule: names
// and setup values live in one data module). Each sample is built from the real catalogs (`daggerheart/testing.ts`,
// `applyTestingBuild`) by class, subclass, level, ancestry and community; its weapon and armor are catalog entries by name. The
// entry under test is placed on it where it belongs (test-run.ts). A name the catalogs do not have falls back to the first fitting
// entry, so a DM catalog without these entries still gets a sample.

export interface SampleCharacter {
  /** Stable key of the sample (settings and focus keys); never shown. */
  id: string;
  name: string;
  className: string;
  subclass: string;
  level: number;
  ancestry: string;
  community: string;
  /** Equipped primary weapon and armor (catalog names). */
  weapon: string;
  armor: string;
}

/** One sample per tier, so level- and tier-based numbers can be checked at each step of the game. */
export const SAMPLE_CHARACTERS: readonly SampleCharacter[] = [
  { id: 'brenna', name: 'Brenna', className: 'Warrior', subclass: 'Warrior: Call of the Brave', level: 1, ancestry: 'Human',
    community: 'Highborne', weapon: 'Broadsword', armor: 'Chainmail Armor' },
  { id: 'kestrel', name: 'Kestrel', className: 'Rogue', subclass: 'Rogue: Nightwalker', level: 4, ancestry: 'Faerie',
    community: 'Slyborne', weapon: 'Improved Dagger', armor: 'Improved Leather Armor' },
  { id: 'orrin', name: 'Orrin', className: 'Wizard', subclass: 'Wizard: School of Knowledge', level: 7, ancestry: 'Elf',
    community: 'Loreborne', weapon: 'Advanced Greatstaff', armor: 'Advanced Mage Robes' },
  { id: 'sable', name: 'Sable', className: 'Ranger', subclass: 'Ranger: Wayfinder', level: 10, ancestry: 'Faun',
    community: 'Wildborne', weapon: 'Legendary Longbow', armor: 'Legendary Leather Armor' },
];

/**
 * The ally of a sample: the next sample in the list. Behaviours for an ally's roll ("when an ally within Close range rolls with
 * Fear") are tried on a roll this character makes; it is built from the catalogs like any sample, without the entry under test.
 */
export function allyOf(id: string): SampleCharacter {
  const index = SAMPLE_CHARACTERS.findIndex(item => item.id === id);
  return SAMPLE_CHARACTERS[(Math.max(0, index) + 1) % SAMPLE_CHARACTERS.length];
}

/** The workflow ids of the sample (the holder) and its ally in the sandbox; never shown. */
export const SAMPLE_IDS = { player: 'sample', ally: 'ally' } as const;

/** What every sample starts with: Hope, marked Stress, HP and Armor Slots, the GM's Fear, and a consumable's quantity. */
export const SAMPLE_SETUP = {
  hope: 3,
  stress: 1,
  hp: 1,
  armorMarked: 0,
  fear: 3,
  /** Consumables are placed twice, so using one shows the count going down. */
  consumableQuantity: 2,
  /** The Difficulty of a test roll; empty means "unknown", as when the GM keeps it secret. */
  difficulty: 12,
} as const;

/** The subclass card a sample of `level` holds (foundation, specialization from level 5, mastery from level 8). */
export function stageForLevel(level: number): 'foundation' | 'specialization' | 'mastery' {
  return level >= 8 ? 'mastery' : level >= 5 ? 'specialization' : 'foundation';
}
