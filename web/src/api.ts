import { SessionInfo } from './protocol';
import type { CharacterSheet } from './daggerheart/data';
import { currentSession } from './core/session';
import { DIE_FONTS, DIE_TEXTURES, MAX_TEXTURE_SEED, type DiceDesigns, type DieDesign } from './dice3d/types';

/** The bearer token of a DM sheet or DM chat page (`startSession`); unset on player pages, which use the cookie. */
export function dmSheetAuthorization(): string | undefined { return currentSession().dmSheetToken; }
/** A request to the host, with the DM page's bearer token instead of cookies when the session has one. */
export function hostFetch(url: string, options: RequestInit = {}): Promise<Response> {
  const dmSheetToken = dmSheetAuthorization();
  if (!dmSheetToken) return fetch(url, options);
  const headers = new Headers(options.headers);
  headers.set('Authorization', `Bearer ${dmSheetToken}`);
  return fetch(url, { ...options, credentials: 'omit', headers });
}

/** Records the sheet version the host confirmed, and the sheet at that version as the baseline of the next patch save. */
export function acceptSheetVersion(actorId: string, version?: string, sheet?: Partial<CharacterSheet> | null): void {
  const session = currentSession();
  if (version) session.sheetVersions.set(actorId, version);
  if (version && sheet) session.sheetBaselines.set(actorId, { version, sheet: structuredClone(sheet) });
}
export function sheetVersion(actorId: string): string | undefined { return currentSession().sheetVersions.get(actorId); }

export class ApiError extends Error {
  constructor(message: string, public status: number, public retryAfterSeconds?: number) {
    super(message);
  }
}

export class InventoryConflict extends ApiError {
  constructor(public sheet: Partial<CharacterSheet>, public version?: string) {
    super(version ? 'The character sheet changed in another window. Latest sheet loaded; please reapply your edit.'
      : 'Inventory changed in chat; inventory refreshed. Please review your changes.', 409);
  }
}

async function readError(res: Response): Promise<ApiError> {
  let body: { error?: string; retryAfterSeconds?: number } = {};
  try {
    body = await res.json();
  } catch {
    /* no body */
  }
  let message = body.error ?? `Request failed (${res.status})`;
  if (res.status === 429 && body.retryAfterSeconds !== undefined) {
    message = `${body.error ?? 'Too many attempts'} Try again in ${body.retryAfterSeconds} s.`;
  }
  return new ApiError(message, res.status, body.retryAfterSeconds);
}

export async function getSession(): Promise<SessionInfo> {
  const res = await fetch('/api/session', { credentials: 'same-origin' });
  if (!res.ok) throw await readError(res);
  return (await res.json()) as SessionInfo;
}

export async function login(playerId: string, password: string): Promise<void> {
  const res = await fetch('/api/login', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ playerId, password }),
  });
  if (!res.ok) throw await readError(res);
}

export async function logout(): Promise<void> {
  const res = await fetch('/api/logout', { method: 'POST', credentials: 'same-origin' });
  if (!res.ok) throw await readError(res);
}

export async function getDemiplaneCharacter(actorId: string, url: string): Promise<import('./daggerheart/demiplane').DemiplaneCharacter> {
  const res = await hostFetch(`/api/sheet/${encodeURIComponent(actorId)}/demiplane`, {
    method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ url }),
  });
  if (!res.ok) throw await readError(res);
  return res.json();
}

export type DomainCardView = 'card' | 'list';
export interface DomainCardPreference { userId: string; domainCardView: DomainCardView }

export async function domainCardPreference(view?: DomainCardView): Promise<DomainCardPreference> {
  const res = await hostFetch('/api/preferences', {
    credentials: 'same-origin',
    ...(view ? { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ domainCardView: view }) } : {}),
  });
  if (!res.ok) throw await readError(res);
  const data = await res.json() as DomainCardPreference;
  if (typeof data.userId !== 'string' || !['card', 'list'].includes(data.domainCardView))
    throw new Error('The host returned an invalid domain card view preference.');
  return data;
}

const DIE_FINISHES = ['matte', 'gloss', 'metal', 'glass'];
const HEX_COLOR = /^#[0-9a-f]{6}$/i;

function isDieDesign(value: unknown): value is DieDesign {
  const design = value as Partial<DieDesign> | null;
  return typeof design === 'object' && design !== null && typeof design.body === 'string' && HEX_COLOR.test(design.body)
    && typeof design.ink === 'string' && HEX_COLOR.test(design.ink) && DIE_FINISHES.includes(design.finish as string)
    && (design.edge === undefined || typeof design.edge === 'string' && HEX_COLOR.test(design.edge))
    && (design.texture === undefined || (DIE_TEXTURES as readonly unknown[]).includes(design.texture))
    && (design.pattern === undefined || typeof design.pattern === 'string' && HEX_COLOR.test(design.pattern))
    && (design.strength === undefined || typeof design.strength === 'number' && design.strength >= 0 && design.strength <= 1)
    && (design.seed === undefined || Number.isInteger(design.seed) && design.seed! >= 0 && design.seed! <= MAX_TEXTURE_SEED)
    && (design.font === undefined || (DIE_FONTS as readonly unknown[]).includes(design.font));
}

/** Whether `value` is a complete set of dice designs (Hope, Fear and other dice, each with valid colours and finish). */
export function isDiceDesigns(value: unknown): value is DiceDesigns {
  const designs = value as Partial<DiceDesigns> | null;
  return typeof designs === 'object' && designs !== null && isDieDesign(designs.hope) && isDieDesign(designs.fear)
    && isDieDesign(designs.other);
}

async function diceDesignsRequest(init: RequestInit): Promise<DiceDesigns> {
  const res = await hostFetch('/api/preferences', { credentials: 'same-origin', ...init });
  if (!res.ok) throw await readError(res);
  const data = await res.json() as { diceDesigns?: unknown };
  if (!isDiceDesigns(data.diceDesigns)) throw new Error('The host returned invalid dice designs.');
  return { hope: { ...data.diceDesigns.hope }, fear: { ...data.diceDesigns.fear }, other: { ...data.diceDesigns.other } };
}

/** The player's dice designs (the host's defaults until the player changes them). */
export function diceDesignsPreference(): Promise<DiceDesigns> {
  return diceDesignsRequest({});
}

/** Stores the player's dice designs; the host copies them onto the player's future throws. */
export function saveDiceDesigns(designs: DiceDesigns): Promise<DiceDesigns> {
  if (!isDiceDesigns(designs)) return Promise.reject(new Error('Invalid dice designs.'));
  return diceDesignsRequest({ method: 'PUT', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ diceDesigns: { hope: pickDesign(designs.hope), fear: pickDesign(designs.fear), other: pickDesign(designs.other) } }) });
}

/** The fields of a die design the host stores (anything else on the object is left out). */
const DESIGN_FIELDS = ['body', 'ink', 'finish', 'edge', 'texture', 'pattern', 'strength', 'seed', 'font'] as const satisfies ReadonlyArray<keyof DieDesign>;

function pickDesign(design: DieDesign): DieDesign {
  const picked: Record<string, unknown> = {};
  for (const field of DESIGN_FIELDS) if (design[field] !== undefined) picked[field] = design[field];
  return picked as unknown as DieDesign;
}

export async function uploadArtwork(actorId: string, file: File): Promise<string> {
  const res = await hostFetch(`/api/actors/${encodeURIComponent(actorId)}/artwork`, {
    method: 'PUT',
    credentials: 'same-origin',
    headers: { 'Content-Type': file.type || 'application/octet-stream' },
    body: file,
  });
  if (!res.ok) throw await readError(res);
  const data = await res.json() as { artwork?: string };
  if (typeof data.artwork !== 'string' || !data.artwork) throw new Error('The host returned an invalid artwork URL.');
  return data.artwork;
}

export interface TokenArtworkSettings {
  source?: string;
  color: string;
  sizeTiles: number;
  zoom: number;
  centerX: number;
  centerY: number;
}

export function tokenArtwork(actorId: string): Promise<TokenArtworkSettings>;
export function tokenArtwork(actorId: string, settings: TokenArtworkSettings & { image?: string }): Promise<{ artwork: string }>;
export async function tokenArtwork(actorId: string, settings?: TokenArtworkSettings & { image?: string }): Promise<TokenArtworkSettings | { artwork: string }> {
  const res = await hostFetch(`/api/actors/${encodeURIComponent(actorId)}/artwork`, {
    credentials: 'same-origin',
    ...(settings ? { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(settings) } : {}),
  });
  if (!res.ok) throw await readError(res);
  const data = await res.json() as TokenArtworkSettings & { artwork?: string };
  if (settings ? typeof data.artwork !== 'string' || !data.artwork
    : typeof data.color !== 'string' || !/^#[0-9a-f]{6}$/i.test(data.color)
      || ![data.sizeTiles, data.zoom, data.centerX, data.centerY].every(Number.isFinite))
    throw new Error('The host returned invalid character token settings.');
  if (settings && data.artwork) return { artwork: data.artwork };
  return data;
}

export interface SheetData {
  version?: string;
  testingCharacter?: boolean;
  disabled?: boolean;
  id?: string;
  name?: string;
  artwork?: string;
  /** The stored character sheet; null until the player has created one. */
  sheet?: Partial<CharacterSheet> | null;
  [key: string]: unknown;
}

export async function getSheet(actorId: string): Promise<SheetData> {
  const res = await hostFetch(`/api/sheet/${encodeURIComponent(actorId)}`, { credentials: 'same-origin' });
  if (!res.ok) throw await readError(res);
  const data = (await res.json()) as SheetData;
  if (!currentSession().sheetVersions.has(actorId)) acceptSheetVersion(actorId, data.version);
  return data;
}

export async function saveSheet(actorId: string, sheet: CharacterSheet, serialized = JSON.stringify(sheet)): Promise<SheetData | void> {
  const session = currentSession();
  const version = session.sheetVersions.get(actorId);
  const baseline = session.sheetBaselines.get(actorId);
  const snapshot = JSON.parse(serialized) as CharacterSheet;
  const patch = version && baseline?.version === version;
  const fields: Record<string, unknown> = {};
  const removed: string[] = [];
  if (patch) {
    for (const [key, value] of Object.entries(snapshot))
      if (JSON.stringify(value) !== JSON.stringify(Reflect.get(baseline.sheet, key))) fields[key] = value;
    for (const key of Object.keys(baseline.sheet)) if (!(key in snapshot)) removed.push(key);
  }
  const res = await hostFetch(`/api/sheet/${encodeURIComponent(actorId)}`, {
    method: 'PUT',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', ...(version ? { 'If-Match': version } : {}), ...(patch ? { 'X-DMMT-Sheet-Patch': '1' } : {}) },
    body: patch ? JSON.stringify({ fields, removed }) : serialized,
  });
  if (res.status === 409) {
    const body: { error?: string; sheet?: Partial<CharacterSheet>; version?: string } = await res.json();
    if (body.sheet && typeof body.sheet === 'object' && !Array.isArray(body.sheet)) throw new InventoryConflict(body.sheet, body.version);
    throw new ApiError(body.error ?? 'The character sheet changed. Reload before saving.', 409);
  }
  if (!res.ok) throw await readError(res);
  const data = await res.json() as SheetData;
  acceptSheetVersion(actorId, data.version, data.sheet ?? snapshot);
  return data;
}

export interface FeatureRequest {
  helpAlly?: import('./daggerheart/help-ally').HelpAllyRequest;
  expectedSheetVersion?: string;
  incomingDamage?: { sheet: import('./daggerheart/data').CharacterSheet; input: Omit<import('./daggerheart/damage').DamageInput, 'selected'> & { selected: string[] }; result: { armorUsed: number; armorMarked: number; hp: number; hpBeforeReplace: number; final: number; applied: Array<{ key: string; id: string }> }; report: string };
  transactionalRoll?: import('./daggerheart/sheet/sheet-bus').RollRequest;
  rest?: { kind: 'short' | 'long'; picks: import('./daggerheart/rest').RestPick[]; options: import('./daggerheart/rest').RestOptions; sheet: import('./daggerheart/data').CharacterSheet; result: import('./daggerheart/rest').RestResult; report: string };
  actorId: string;
  key: string;
  actionId: string;
  targetActorId?: string;
  copyActorId?: string;
  copyCardName?: string;
  confirmRange?: boolean;
  amount?: number;
  restDie?: number;
  benefitId?: string;
  choiceId?: string;
  allocations?: Array<{ actorId: string; amount: number }>;
  restoreActorId?: string;
  restoreKey?: string;
  choices?: Array<'hp' | 'stress' | 'thresholds'>;
  dice?: number[];
  expectedDice?: number[];
  roll?: { id: number | string; ts: number };
  damage?: import('./daggerheart/sheet/sheet-bus').RollRequest;
}

export interface CommittedSheetState {
  actorId: string;
  version: string;
  sheet: Partial<CharacterSheet>;
  testingCharacter?: boolean;
}
export interface FeatureResponse { ok: true; sheetState?: CommittedSheetState }

export async function useFeature(request: FeatureRequest): Promise<FeatureResponse | undefined> {
  const body: FeatureRequest = { ...request };
  delete body.expectedSheetVersion;
  const version = request.expectedSheetVersion ?? sheetVersion(request.actorId);
  if (version && (request.incomingDamage || request.rest))
    body.expectedSheetVersion = version;
  const res = await hostFetch('/api/feature', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', 'X-DMMT-Sheet-Response': '1' },
    body: JSON.stringify(body),
  });
  if (res.status === 409) {
    let conflict: { error?: string; sheet?: Partial<CharacterSheet>; version?: string } = {};
    try { conflict = await res.json(); } catch { /* use the standard status message below */ }
    if (conflict.sheet && typeof conflict.sheet === 'object' && !Array.isArray(conflict.sheet))
      throw new InventoryConflict(conflict.sheet, conflict.version);
    throw new ApiError(conflict.error ?? 'The character sheet changed. Reload before continuing.', 409);
  }
  if (!res.ok) throw await readError(res);
  // Older hosts may return an empty success body.
  const text = await res.text();
  return text ? JSON.parse(text) as FeatureResponse : undefined;
}

export async function getDeathOptions(actorId: string): Promise<import('./daggerheart/death').DeathOptions> {
  const res = await hostFetch(`/api/death-move/${encodeURIComponent(actorId)}`, { credentials: 'same-origin' });
  if (!res.ok) throw await readError(res);
  return res.json();
}

export async function applyDeathRecovery(actorId: string, roll: { id: number | string; ts: number }, recovery: { hp?: number; stress?: number; undying?: boolean }): Promise<void> {
  const res = await hostFetch('/api/death-recovery', { method: 'POST', credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ actorId, roll, ...recovery }) });
  if (!res.ok) throw await readError(res);
}

export async function takeDeathMove(actorId: string, move: import('./daggerheart/death').DeathMove, extras?: import('./daggerheart/death').DeathMoveExtras): Promise<void> {
  const res = await hostFetch('/api/death-move', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ actorId, move, ...extras }),
  });
  if (!res.ok) throw await readError(res);
}

/**
 * Claims a roll's reward. `bonuses` names the automation roll reward rules the sheet found applicable to the roll;
 * the host adds their amounts from its own copy of each rule. An older host ignores the field.
 */
export async function claimRollReward(actorId: string, roll: { id: number | string; ts: number }, reward?: 'removeFear' | 'favor' | 'slayer',
  bonuses: readonly { source: string; rule: string }[] = []): Promise<void> {
  const res = await hostFetch('/api/roll-reward', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ actorId, roll, ...(reward ? { reward } : {}), ...(bonuses.length ? { bonuses } : {}) }),
  });
  if (!res.ok) throw await readError(res);
}

export async function damageTaken(actorId: string, severity: number): Promise<void> {
  if (severity < 3) return;
  const res = await hostFetch('/api/damage-taken', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ actorId, severity }),
  });
  if (!res.ok) throw await readError(res);
}

export async function cardRequest<T>(path: string, body?: unknown): Promise<T> {
  const res = await hostFetch(`/api/chat-cards${path}`, {
    method: body === undefined ? 'GET' : 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
  if (!res.ok) throw await readError(res);
  return await res.json() as T;
}

export async function notesRequest<T>(path = '', body?: unknown): Promise<T> {
  const res = await fetch(`/api/notes${path}`, {
    method: body === undefined ? 'GET' : 'POST',
    credentials: 'same-origin',
    cache: 'no-store',
    headers: { 'Content-Type': 'application/json' },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
  if (!res.ok) throw await readError(res);
  return await res.json() as T;
}

/** A way to start a Tag Team Roll: the standard way (no name) or one a source of the initiator grants. */
export interface TagTeamWayOption { id: string; name?: string; hope: number; partners: number; sessionLimit: boolean; pair?: string; usesLeft?: number }
/** A character the initiator may team up with; `partnerHope` is the reduced cost of the standard way with it. */
export interface TagTeamPartnerOption { actorId: string; partnerHope?: number; pairs: string[]; busy: boolean }
/** What the Tag Team dialog offers: the session uses, the initiator's current Hope, the ways and the possible partners. */
export interface TagTeamOptions { used: number; max: number; hope: number; ways: TagTeamWayOption[]; partners: TagTeamPartnerOption[] }

/** A Tag Team Roll action of the caller's own character `actorId` (`start` needs `way` and `partners`). */
export interface TagTeamRequest {
  actorId: string;
  action: 'start' | 'cancel' | 'pick' | 'hope' | 'damageType' | 'skipDamage' | 'finish' | 'end';
  teamId?: string; way?: string; partners?: string[]; pick?: string; damageType?: 'physical' | 'magic';
}

/** A Group Action Roll action of the caller's own character `actorId`: take the lead, or step down as the leader. */
export interface GroupActionRequest { actorId: string; groupId: string; action: 'lead' | 'stepDown' }

export async function groupAction(body: GroupActionRequest): Promise<void> {
  const res = await hostFetch('/api/group-action', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
  if (!res.ok) throw await readError(res);
}

export async function tagTeamOptions(actorId: string): Promise<TagTeamOptions> {
  const res = await hostFetch(`/api/tag-team/options?actorId=${encodeURIComponent(actorId)}`, { credentials: 'same-origin' });
  if (!res.ok) throw await readError(res);
  return await res.json() as TagTeamOptions;
}

/** The host's check of a potion to brew: a problem that refuses its name, or the existing potion of that name with the same effects. */
export async function checkPotion(brew: import('./daggerheart/potion-recipe').PotionBrew): Promise<import('./daggerheart/potion-recipe').PotionCheck> {
  const res = await hostFetch('/api/potions/check', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(brew),
  });
  if (!res.ok) throw await readError(res);
  return res.json() as Promise<import('./daggerheart/potion-recipe').PotionCheck>;
}

export async function tagTeamAction(body: TagTeamRequest): Promise<void> {
  const res = await hostFetch('/api/tag-team', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
  if (!res.ok) throw await readError(res);
}
