import { afterEach, expect, it, vi } from 'vitest';
import { acceptSheetVersion, applyDeathRecovery, diceDesignsPreference, isDiceDesigns, saveDiceDesigns, getDeathOptions, logout, saveSheet, takeDeathMove, tokenArtwork, uploadArtwork, useFeature } from './api';
import { startSession } from './core/session';
import { emptyCharacter } from './daggerheart/data';

afterEach(() => { vi.unstubAllGlobals(); });

it('sends versioned top-level patches only with a known accepted baseline', async () => {
  const c = emptyCharacter('Hero');
  c.otherDetails = 'delete me';
  c.notes = 'Unchanged character background. '.repeat(4000);
  acceptSheetVersion('patch-actor', '"one"', c);
  const fetch = vi.fn(async (_url: string, _init: RequestInit) => new Response(JSON.stringify({ version: '"two"' })));
  vi.stubGlobal('fetch', fetch);
  c.hp.on = 1;
  Reflect.deleteProperty(c, 'otherDetails');
  await saveSheet('patch-actor', c);
  const init = fetch.mock.calls[0][1] as RequestInit;
  expect(new Headers(init.headers).get('X-DMMT-Sheet-Patch')).toBe('1');
  expect(new Headers(init.headers).get('If-Match')).toBe('"one"');
  expect(JSON.parse(String(init.body))).toEqual({ fields: { hp: c.hp }, removed: ['otherDetails'] });
  expect(new TextEncoder().encode(String(init.body)).length).toBeLessThan(512);
  expect(String(init.body).length).toBeLessThan(JSON.stringify(c).length / 100);
  c.notes = 'Next edit';
  await saveSheet('patch-actor', c);
  expect(JSON.parse(String(fetch.mock.calls[1][1].body))).toEqual({ fields: { notes: 'Next edit' }, removed: [] });
  await saveSheet('unknown-patch-baseline', c);
  expect(new Headers(fetch.mock.calls[2][1].headers).has('X-DMMT-Sheet-Patch')).toBe(false);
  expect(JSON.parse(String(fetch.mock.calls[2][1].body)).name).toBe('Hero');
});

it('requests committed feature sheets and retains an empty success', async () => {
  const state = { actorId: 'hero', version: '"done"', sheet: emptyCharacter('Hero'), testingCharacter: false };
  const fetch = vi.fn(async (_url: string, _init?: RequestInit) => new Response(JSON.stringify({ ok: true, sheetState: state })));
  vi.stubGlobal('fetch', fetch);
  expect((await useFeature({ actorId: 'hero', key: '', actionId: 'use' }))?.sheetState).toEqual(state);
  expect(new Headers(fetch.mock.calls[0][1]?.headers).get('X-DMMT-Sheet-Response')).toBe('1');
  fetch.mockResolvedValueOnce(new Response(null, { status: 204 }));
  expect(await useFeature({ actorId: 'hero', key: '', actionId: 'use' })).toBeUndefined();
});

it('versions rest and damage actions with the accepted sheet version', async () => {
  const c = emptyCharacter('Hero');
  acceptSheetVersion('rebase-actor', '"baseline"', c);
  const fetch = vi.fn(async (_url: string, _init: RequestInit) => new Response(null, { status: 204 }));
  vi.stubGlobal('fetch', fetch);
  const request = { actorId: 'rebase-actor', key: '', actionId: 'rest',
    rest: { kind: 'short' as const, picks: [], options: {}, sheet: c, result: { lines: [] }, report: 'Rested.' } };
  await useFeature(request);
  expect(JSON.parse(String(fetch.mock.calls[0][1].body)).expectedSheetVersion).toBe('"baseline"');
  const latest = { ...c, gold: 9 };
  fetch.mockResolvedValueOnce(new Response(JSON.stringify({ error: 'stale', sheet: latest, version: '"latest"' }), { status: 409 }));
  await expect(useFeature(request)).rejects.toMatchObject({ sheet: latest, version: '"latest"' });
});

it('loads token editor settings and saves a crop without replacing its source', async () => {
  const settings = { source: '/a/source.png', color: '#123456', sizeTiles: 1.5, zoom: 2, centerX: .2, centerY: .8 };
  const fetch = vi.fn().mockResolvedValueOnce(new Response(JSON.stringify(settings)))
    .mockResolvedValueOnce(new Response(JSON.stringify({ artwork: '/a/finished.png' })));
  vi.stubGlobal('fetch', fetch);
  expect(await tokenArtwork('a b')).toEqual(settings);
  expect(fetch.mock.calls[0][0]).toBe('/api/actors/a%20b/artwork');
  expect((await tokenArtwork('a b', settings)).artwork).toBe('/a/finished.png');
  expect(fetch.mock.calls[1][1].method).toBe('PUT');
  expect(JSON.parse(fetch.mock.calls[1][1].body)).toEqual(settings);
});

it('reports read-only actors and malformed token responses', async () => {
  vi.stubGlobal('fetch', vi.fn()
    .mockResolvedValueOnce(new Response(JSON.stringify({ error: 'Actor is disabled' }), { status: 403 }))
    .mockResolvedValueOnce(new Response('{}')));
  await expect(tokenArtwork('actor')).rejects.toThrow('Actor is disabled');
  await expect(tokenArtwork('actor')).rejects.toThrow('invalid character token settings');
});

it('does not report logout success when the host rejects it', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({ error: 'Session unavailable' }), { status: 503 })));
  await expect(logout()).rejects.toThrow('Session unavailable');
});

it('logs out through the authenticated same-origin endpoint', async () => {
  const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
  vi.stubGlobal('fetch', fetch);
  await logout();
  expect(fetch).toHaveBeenCalledWith('/api/logout', { method: 'POST', credentials: 'same-origin' });
});

it('loads encoded authoritative death options with authenticated credentials', async () => {
  const options = { options: [{ move: 'risk', label: 'Risk It All' }], bonuses: [], undying: false };
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify(options)));
  vi.stubGlobal('fetch', fetch);
  expect(await getDeathOptions('a b')).toEqual(options);
  expect(fetch).toHaveBeenCalledWith('/api/death-move/a%20b', { credentials: 'same-origin' });
});

it('preserves basic death payloads and sends expanded recovery/range contracts', async () => {
  const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
  vi.stubGlobal('fetch', fetch);
  await takeDeathMove('actor', 'risk');
  expect(JSON.parse(fetch.mock.calls[0][1].body)).toEqual({ actorId: 'actor', move: 'risk' });
  await takeDeathMove('actor', 'avoid', { mask: true, wearingMask: true });
  expect(JSON.parse(fetch.mock.calls[1][1].body)).toEqual({ actorId: 'actor', move: 'avoid', mask: true, wearingMask: true });
  await applyDeathRecovery('actor', { id: 1, ts: 2 }, { undying: true });
  expect(JSON.parse(fetch.mock.calls[2][1].body)).toEqual({ actorId: 'actor', roll: { id: 1, ts: 2 }, undying: true });
  await applyDeathRecovery('actor', { id: 1, ts: 2 }, { hp: 2, stress: 3 });
  expect(JSON.parse(fetch.mock.calls[3][1].body)).toEqual({ actorId: 'actor', roll: { id: 1, ts: 2 }, hp: 2, stress: 3 });
  await useFeature({ actorId: 'actor', key: 'card:Life Ward', actionId: 'use', targetActorId: 'offline', confirmRange: true });
  expect(JSON.parse(fetch.mock.calls[4][1].body).confirmRange).toBe(true);
});

it('reports authoritative death option and claim errors', async () => {
  vi.stubGlobal('fetch', vi.fn().mockImplementation(async () => new Response(JSON.stringify({ error: 'Recovery is no longer pending' }), { status: 409 })));
  await expect(applyDeathRecovery('actor', { id: 1, ts: 2 }, { hp: 1 })).rejects.toThrow('no longer pending');
  await expect(getDeathOptions('actor')).rejects.toThrow('no longer pending');
});

it('returns the uploaded portrait URL and authenticates actor-scoped DM sheet uploads', async () => {
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ artwork: '/a/portrait.png' })));
  vi.stubGlobal('fetch', fetch);
  const image = new File(['image'], 'portrait.png', { type: 'image/png' });
  expect(await uploadArtwork('a b', image)).toBe('/a/portrait.png');
  expect(fetch.mock.calls[0][0]).toBe('/api/actors/a%20b/artwork');
  expect(fetch.mock.calls[0][1].body).toBe(image);
  startSession({ dmSheetToken: 'sheet-test' });
  try {
    fetch.mockResolvedValueOnce(new Response(JSON.stringify({ artwork: '/a/next.png' })));
    expect(await uploadArtwork('hero', image)).toBe('/a/next.png');
    expect(fetch.mock.calls[1][1].credentials).toBe('omit');
    expect(fetch.mock.calls[1][1].headers.get('Authorization')).toBe('Bearer sheet-test');
  } finally { startSession(); }
});

it('surfaces portrait upload rejection and invalid response data', async () => {
  const image = new File(['image'], 'portrait.png', { type: 'image/png' });
  const fetch = vi.fn().mockResolvedValueOnce(new Response(JSON.stringify({ error: 'Invalid image' }), { status: 400 }))
    .mockResolvedValueOnce(new Response(JSON.stringify({})));
  vi.stubGlobal('fetch', fetch);
  await expect(uploadArtwork('hero', image)).rejects.toThrow('Invalid image');
  await expect(uploadArtwork('hero', image)).rejects.toThrow('invalid artwork URL');
});

const DICE_DESIGNS = {
  hope: { body: '#d9a93a', ink: '#3a2606', finish: 'gloss' },
  fear: { body: '#4b3279', ink: '#eadcff', finish: 'gloss' },
  other: { body: '#2b3747', ink: '#e2edfa', finish: 'matte' },
} as const;

it('reads and stores the dice designs through the preferences and rejects invalid designs', async () => {
  const fetch = vi.fn(async (_url: string, _init: RequestInit) =>
    new Response(JSON.stringify({ userId: 'p1', domainCardView: 'card', diceDesigns: DICE_DESIGNS })));
  vi.stubGlobal('fetch', fetch);
  expect(await diceDesignsPreference()).toEqual(DICE_DESIGNS);
  expect(fetch.mock.calls[0][0]).toBe('/api/preferences');
  expect(fetch.mock.calls[0][1].method).toBeUndefined();
  await saveDiceDesigns({ ...DICE_DESIGNS, other: { ...DICE_DESIGNS.other, extra: 1 } as never });
  expect(fetch.mock.calls[1][1].method).toBe('PUT');
  expect(JSON.parse(String(fetch.mock.calls[1][1].body))).toEqual({ diceDesigns: DICE_DESIGNS });
  await expect(saveDiceDesigns({ ...DICE_DESIGNS, fear: { ...DICE_DESIGNS.fear, ink: 'red' } })).rejects.toThrow('Invalid dice designs.');
  expect(fetch).toHaveBeenCalledTimes(2);
  fetch.mockResolvedValueOnce(new Response(JSON.stringify({ userId: 'p1', domainCardView: 'card' })));
  await expect(diceDesignsPreference()).rejects.toThrow('The host returned invalid dice designs.');
  expect(isDiceDesigns({ ...DICE_DESIGNS, hope: { ...DICE_DESIGNS.hope, finish: 'chrome' } })).toBe(false);
  expect(isDiceDesigns(null)).toBe(false);
  expect(isDiceDesigns(DICE_DESIGNS)).toBe(true);
  expect(isDiceDesigns({ ...DICE_DESIGNS, hope: { ...DICE_DESIGNS.hope, edge: '#c0ffee' } })).toBe(true);
  expect(isDiceDesigns({ ...DICE_DESIGNS, hope: { ...DICE_DESIGNS.hope, edge: 'red' } })).toBe(false);
  const textured = { ...DICE_DESIGNS.hope, texture: 'marble', pattern: '#123456', strength: 0.5, seed: 12, font: 'roadrage' };
  expect(isDiceDesigns({ ...DICE_DESIGNS, hope: textured })).toBe(true);
  for (const bad of [{ texture: 'plaid' }, { pattern: 'red' }, { strength: 2 }, { seed: 1.5 }, { seed: 10000 }, { font: 'comic' }])
    expect(isDiceDesigns({ ...DICE_DESIGNS, hope: { ...textured, ...bad } })).toBe(false);
  // Saving sends the whole design: texture, pattern, strength, variation and font included.
  await saveDiceDesigns({ ...DICE_DESIGNS, hope: textured as typeof DICE_DESIGNS.hope });
  expect(JSON.parse(String(fetch.mock.calls.at(-1)![1].body)).diceDesigns.hope).toEqual(textured);
  await saveDiceDesigns({ ...DICE_DESIGNS, hope: { ...DICE_DESIGNS.hope, edge: '#c0ffee' } });
  expect(JSON.parse(String(fetch.mock.calls.at(-1)![1].body)).diceDesigns.hope.edge).toBe('#c0ffee');
});
