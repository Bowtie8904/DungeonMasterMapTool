/**
 * Keeps a player's browser settings on their player account. Local storage belongs to one origin, and a DM who hosts
 * through a tunnel gets a new address (so a new, empty storage) every session; the host keeps a copy of the "dmmt." keys
 * so the player's settings come back wherever the session is reached from.
 *
 * Local storage stays the place the page reads from: {@link loadAccountSettings} fills it from the account when the page
 * starts, and {@link rememberSetting} writes it and sends the change to the host shortly after.
 */

const PREFIX = 'dmmt.';
const SAVE_DELAY_MS = 500;
const pending = new Map<string, string | null>();
/** The values the host is known to hold, so unchanged writes (a window resized to its old size) send nothing. */
const hostValues = new Map<string, string>();
let timer: ReturnType<typeof setTimeout> | undefined;
let flushInstalled = false;

function isSynced(key: string): boolean {
  return key.startsWith(PREFIX);
}

function queue(key: string, value: string | null): void {
  if (!isSynced(key)) return;
  if (value !== null && hostValues.get(key) === value && !pending.has(key)) return;
  pending.set(key, value);
  installFlushOnLeave();
  if (timer === undefined) timer = setTimeout(() => { void flushAccountSettings(); }, SAVE_DELAY_MS);
}

function installFlushOnLeave(): void {
  if (flushInstalled || typeof window === 'undefined') return;
  flushInstalled = true;
  window.addEventListener('pagehide', () => { void flushAccountSettings(true); });
}

/** Writes `key` to local storage and to the player's account; throws only when local storage refuses the write. */
export function rememberSetting(key: string, value: string): void {
  queue(key, value);
  localStorage.setItem(key, value);
}

/** Sends the settings changed since the last save; a page without a logged-in player (401/403) simply keeps them local. */
export async function flushAccountSettings(leaving = false): Promise<void> {
  if (timer !== undefined) clearTimeout(timer);
  timer = undefined;
  if (pending.size === 0) return;
  const changes = Object.fromEntries(pending);
  pending.clear();
  try {
    const res = await fetch('/api/preferences', {
      method: 'PUT', credentials: 'same-origin', keepalive: leaving,
      headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ browserSettings: changes }),
    });
    if (!res.ok) {
      if (res.status !== 401 && res.status !== 403) console.warn(`Could not save browser settings to the account (${res.status}).`);
      return;
    }
    for (const [key, value] of Object.entries(changes)) {
      if (value === null) hostValues.delete(key);
      else hostValues.set(key, value);
    }
  } catch (error) {
    console.warn(`Could not save browser settings to the account: ${(error as Error).message}`);
  }
}

function localSettings(): Map<string, string> {
  const found = new Map<string, string>();
  try {
    for (let i = 0; i < localStorage.length; i++) {
      const key = localStorage.key(i);
      const value = key === null ? null : localStorage.getItem(key);
      if (key !== null && value !== null && isSynced(key)) found.set(key, value);
    }
  } catch { /* storage blocked: nothing local to offer */ }
  return found;
}

/**
 * Copies the logged-in player's settings from their account into local storage (the account wins). A player whose account
 * holds no settings yet gets this browser's settings uploaded, so the settings made before this existed carry over.
 * Without a logged-in player it does nothing.
 */
export async function loadAccountSettings(): Promise<void> {
  let stored: unknown;
  try {
    const res = await fetch('/api/preferences', { credentials: 'same-origin', cache: 'no-store' });
    if (!res.ok) return;
    stored = ((await res.json()) as { browserSettings?: unknown }).browserSettings;
  } catch {
    return;
  }
  if (typeof stored !== 'object' || stored === null || Array.isArray(stored)) return;
  const entries = Object.entries(stored).filter((e): e is [string, string] => isSynced(e[0]) && typeof e[1] === 'string');
  hostValues.clear();
  for (const [key, value] of entries) hostValues.set(key, value);
  if (entries.length === 0) {
    for (const [key, value] of localSettings()) queue(key, value);
    return;
  }
  try {
    for (const [key, value] of entries) localStorage.setItem(key, value);
  } catch { /* storage blocked: the page falls back to its defaults */ }
}

/** Forgets the pending saves and known host values; for tests. */
export function resetAccountSettingsForTests(): void {
  if (timer !== undefined) clearTimeout(timer);
  timer = undefined;
  pending.clear();
  hostValues.clear();
}
