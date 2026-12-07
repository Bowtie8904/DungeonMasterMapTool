// The host's party inventory endpoints (`/api/party-inventory`): the shared state, and moving units between it and a
// player's character.
import { hostFetch } from '../../api';
import type { Armor, InventoryItem, Weapon } from '../data';
import type { InventoryHolder } from '../sheet/inventory-rows';
import { sharedText } from '../text-catalog';

/** The campaign's party inventory as the host stores it; `revision` grows with every change. */
export interface PartyState extends InventoryHolder {
  revision: number;
  gold: number;
  inventory: InventoryItem[];
  carriedWeapons: Weapon[];
  carriedArmor: Armor[];
}

/** What a take or put moves: gold, an item stack, or a carried weapon or armor piece. */
export type PartyCategory = 'gold' | 'item' | 'weapon' | 'armor';

/** A take from the party into a character, or a put from a character into the party. */
export interface PartyMove {
  actorId: string;
  category: PartyCategory;
  item: unknown;
  quantity: number;
}

/** The result of a take or put: the party after it and the units moved. */
export interface PartyMoveResult { party: PartyState; quantity: number }

/** A save that was based on an older revision; `party` is the host's current state. */
export class PartyConflict extends Error {
  constructor(message: string, readonly party: PartyState) {
    super(message);
  }
}

const PATH = '/api/party-inventory';

async function request(path: string, init: RequestInit = {}): Promise<Response> {
  return hostFetch(`${PATH}${path}`, { credentials: 'same-origin', cache: 'no-store', ...init,
    headers: { 'Content-Type': 'application/json', ...init.headers as Record<string, string> } });
}

async function failure(res: Response): Promise<Error> {
  let body: { error?: string; party?: PartyState } = {};
  try {
    body = await res.json() as typeof body;
  } catch { /* not JSON */ }
  const message = body.error ?? sharedText('party.error.unavailable');
  return res.status === 409 && body.party ? new PartyConflict(message, body.party) : new Error(message);
}

/** The party inventory; with `revision`, null when it is still that revision (304). */
export async function getParty(revision?: number): Promise<PartyState | null> {
  const res = await request('', revision === undefined ? {} : { headers: { 'If-None-Match': `"${revision}"` } });
  if (res.status === 304) return null;
  if (!res.ok) throw await failure(res);
  return await res.json() as PartyState;
}

/** Saves the whole party inventory based on `state.revision`; throws {@link PartyConflict} when that is stale. */
export async function putParty(state: PartyState): Promise<PartyState> {
  const { revision, gold, inventory, carriedWeapons, carriedArmor } = state;
  const res = await request('', { method: 'PUT', body: JSON.stringify({ revision, gold, inventory, carriedWeapons, carriedArmor }) });
  if (!res.ok) throw await failure(res);
  return await res.json() as PartyState;
}

/** Moves units from the party into the player's character. */
export async function takeFromParty(move: PartyMove): Promise<PartyMoveResult> {
  return postMove('/take', move);
}

/** Moves units from the player's character into the party. */
export async function putIntoParty(move: PartyMove): Promise<PartyMoveResult> {
  return postMove('/put', move);
}

async function postMove(path: string, move: PartyMove): Promise<PartyMoveResult> {
  const res = await request(path, { method: 'POST', body: JSON.stringify(move) });
  if (!res.ok) throw await failure(res);
  return await res.json() as PartyMoveResult;
}
