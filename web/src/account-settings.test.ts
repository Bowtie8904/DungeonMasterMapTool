import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { flushAccountSettings, loadAccountSettings, rememberSetting, resetAccountSettingsForTests } from './account-settings';

function memoryStorage(initial: Record<string, string> = {}): Storage {
  const data = new Map(Object.entries(initial));
  return {
    get length() { return data.size; },
    key: (i: number) => [...data.keys()][i] ?? null,
    getItem: (key: string) => data.get(key) ?? null,
    setItem: (key: string, value: string) => { data.set(key, value); },
    removeItem: (key: string) => { data.delete(key); },
    clear: () => data.clear(),
  };
}

function respond(status: number, body: unknown = {}): Response {
  return { ok: status >= 200 && status < 300, status, json: async () => body } as Response;
}

function sentChanges(fetchMock: ReturnType<typeof vi.fn>): Record<string, string | null>[] {
  return fetchMock.mock.calls
    .filter(([, init]) => (init as RequestInit | undefined)?.method === 'PUT')
    .map(([, init]) => (JSON.parse(String((init as RequestInit).body)) as { browserSettings: Record<string, string | null> }).browserSettings);
}

describe('account settings', () => {
  beforeEach(() => resetAccountSettingsForTests());
  afterEach(() => { vi.unstubAllGlobals(); vi.useRealTimers(); });

  it('copies the account settings into local storage, the account winning over this browser', async () => {
    const storage = memoryStorage({ 'dmmt.diceAboveWindows': '0', 'dmmt.volume': '0.2' });
    const fetchMock = vi.fn(async () => respond(200, { browserSettings: { 'dmmt.diceAboveWindows': '1', other: 'x' } }));
    vi.stubGlobal('localStorage', storage);
    vi.stubGlobal('fetch', fetchMock);
    await loadAccountSettings();
    expect(storage.getItem('dmmt.diceAboveWindows')).toBe('1');
    expect(storage.getItem('dmmt.volume')).toBe('0.2');
    expect(storage.getItem('other')).toBeNull();
    await flushAccountSettings();
    expect(sentChanges(fetchMock)).toEqual([]);
  });

  it('uploads this browser\'s settings to an account that has none yet', async () => {
    const storage = memoryStorage({ 'dmmt.diceAboveWindows': '1', unrelated: 'x' });
    const fetchMock = vi.fn(async (_url: string, init?: RequestInit) => respond(200, init?.method === 'PUT' ? {} : { browserSettings: {} }));
    vi.stubGlobal('localStorage', storage);
    vi.stubGlobal('fetch', fetchMock);
    await loadAccountSettings();
    await flushAccountSettings();
    expect(sentChanges(fetchMock)).toEqual([{ 'dmmt.diceAboveWindows': '1' }]);
  });

  it('batches changes into one save and skips values the account already holds', async () => {
    vi.useFakeTimers();
    const storage = memoryStorage();
    const fetchMock = vi.fn(async (_url: string, init?: RequestInit) => respond(200, init?.method === 'PUT' ? {} : { browserSettings: { 'dmmt.muted': '1' } }));
    vi.stubGlobal('localStorage', storage);
    vi.stubGlobal('fetch', fetchMock);
    await loadAccountSettings();
    rememberSetting('dmmt.muted', '1');
    rememberSetting('dmmt.volume', '0.3');
    rememberSetting('dmmt.volume', '0.4');
    expect(storage.getItem('dmmt.volume')).toBe('0.4');
    await vi.runAllTimersAsync();
    expect(sentChanges(fetchMock)).toEqual([{ 'dmmt.volume': '0.4' }]);
  });

  it('keeps settings local when no player is logged in', async () => {
    const storage = memoryStorage({ 'dmmt.volume': '0.2' });
    const fetchMock = vi.fn(async () => respond(401));
    vi.stubGlobal('localStorage', storage);
    vi.stubGlobal('fetch', fetchMock);
    await loadAccountSettings();
    expect(storage.getItem('dmmt.volume')).toBe('0.2');
    rememberSetting('dmmt.volume', '0.5');
    await flushAccountSettings();
    expect(storage.getItem('dmmt.volume')).toBe('0.5');
  });
});
