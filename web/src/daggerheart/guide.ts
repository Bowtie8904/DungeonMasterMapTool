// Character creation guidance: the suggested traits, starting gear, class items and question prompts the Character Mancer,
// the testing build and the Demiplane import offer for a class. A class entry carries its own guidance in `guide`
// (ClassGuideData in compendium.ts, resolved by guideFor in rules.ts); what it leaves out comes from the generic guidance
// here, whose texts live in texts.json (`guide.*`).
import { sharedText } from './text-catalog';

/** Resolved guidance: traits in TRAIT_ORDER, gear by display name ('' when nothing is suggested). */
export interface ClassGuide {
  traits: number[];
  primary: string;
  secondary?: string;
  armor: string;
  classItems: string[];
  background: string[];
  connections: string[];
}

/** The suggested trait allocation (in TRAIT_ORDER) before a class is chosen and for a class without suggested traits. */
export const GENERIC_TRAITS: readonly number[] = [0, 1, 1, 0, 2, -1];

const numbered = (prefix: string) => [1, 2, 3].map(n => sharedText(`${prefix}.${n}`));

/** The guidance for a class without its own: the generic traits and the generic texts of texts.json. */
export function genericGuide(): ClassGuide {
  return {
    traits: [...GENERIC_TRAITS],
    primary: '',
    armor: '',
    classItems: [sharedText('guide.classItem')],
    background: numbered('guide.background'),
    connections: numbered('guide.connection'),
  };
}
