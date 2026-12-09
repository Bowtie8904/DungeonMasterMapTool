import type { Actor } from './protocol';
import { sharedText } from './daggerheart/text-catalog';

export function emoteCommand(text: string, actors: Actor[]):
    { text: string; emoteText: string } | { error: string } | null {
  const command = /^\/em(?:\s+([\s\S]*))?$/i.exec(text);
  if (!command) return null;
  const emoteText = (command[1] ?? '').trim();
  if (!emoteText) return { error: sharedText('chat.command.emoteUsage') };
  const actor = actors.find(candidate => !candidate.disabled && candidate.name.trim());
  if (!actor) return { error: sharedText('chat.command.emoteActor') };
  return { text: `${actor.name} ${emoteText}`, emoteText };
}

/** The longest word a coin flip prints on a side (the host checks the same). */
export const MAX_COIN_WORD = 24;

/**
 * `/coin` rolls a plain d2 (1 and 2 on the coin); `/coin <word> <word>` flips a coin printing those words instead (the first
 * for 1, the second for 2). Null for any other text.
 */
export function coinCommand(text: string): { expression: '1d2'; coin?: [string, string] } | { error: string } | null {
  const command = /^\/coin(?:\s+([\s\S]*))?$/i.exec(text.trim());
  if (!command) return null;
  const words = (command[1] ?? '').trim().split(/\s+/).filter(Boolean);
  if (!words.length) return { expression: '1d2' };
  if (words.length !== 2 || words.some(word => [...word].length > MAX_COIN_WORD)) return { error: sharedText('chat.command.coinUsage') };
  return { expression: '1d2', coin: [words[0], words[1]] };
}
