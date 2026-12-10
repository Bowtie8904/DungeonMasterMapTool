// The host request of an item link's claim (item-links.ts), apart from the chat's drawing of the links.
import { hostFetch } from './api';
import type { ItemLinkMessage } from './item-links';

/** Claims item `index` of `message` into the player's character `actorId`. */
export async function claimItemLink(message: ItemLinkMessage, index: number, actorId: string): Promise<void> {
  const response = await hostFetch('/api/item-links/claim', { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ id: Number(message.id), ts: message.ts, item: index, actorId }) });
  const data = await response.json().catch(() => ({})) as { error?: string };
  if (!response.ok) throw new Error(data.error ?? `The host answered ${response.status}.`);
}
