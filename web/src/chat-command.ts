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
