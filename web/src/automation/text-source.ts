// The player-visible texts the engine shows (report lines, blockers, problems), read from the texts the game installs.
// The game registers its text catalog with `useTextSource` when it loads one (daggerheart/text-catalog.ts
// `useTextCatalog`); a lookup before that is an error, never a fallback to wording in code.

import type { TextVars } from '../core/util/text-template';

/** Where the engine reads its texts: template keys and plural keys, with their placeholders filled. */
export interface TextSource {
  text(key: string, vars?: TextVars): string;
  plural(key: string, n: number, vars?: TextVars): string;
}

let source: TextSource | undefined;

/** Makes `texts` the source every engine text is read from. */
export function useTextSource(texts: TextSource): void {
  source = texts;
}

function current(): TextSource {
  if (!source) throw new Error('The shared texts file is not loaded');
  return source;
}

/** A template key's text from the installed texts. */
export function engineText(key: string, vars: TextVars = {}): string {
  return current().text(key, vars);
}

/** A plural key's text for `n` from the installed texts. */
export function enginePlural(key: string, n: number, vars: TextVars = {}): string {
  return current().plural(key, n, vars);
}

/** English plural of a name by the regular rules ("Fate Spirit" -> "Fate Spirits", "Entity" -> "Entities", "Lynx" -> "Lynxes"). */
export function pluralName(name: string): string {
  if (/[^aeiou]y$/i.test(name)) return `${name.slice(0, -1)}ies`;
  if (/(s|x|z|ch|sh)$/i.test(name)) return `${name}es`;
  return `${name}s`;
}

/** The core tracks with a noun in texts.json (`track.<id>`, plural). */
const TRACKS: readonly string[] = ['hope', 'stress', 'armor', 'hp', 'scars', 'permanentHp', 'gold', 'companionStress'];

/**
 * The noun of a core track for `n` (texts.json `track.<id>`: "Armor Slot" for 1, "Armor Slots" otherwise); an unknown track is
 * named by its key.
 */
export function trackNoun(track: string, n: number): string {
  return TRACKS.includes(track) ? enginePlural(`track.${track}`, n) : track;
}
