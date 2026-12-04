import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import { installHostTexts, loadTextCatalog, retryTexts, sharedJoin, TextsLoadError, sharedPlural, sharedText, TEXT_KEYS, textCatalog, TextCatalog, textsFileProblems, TEXTS_ROUTE,
  type TextKeySpec } from './text-catalog';
import { type TextVars } from '../core/util/text-template';
import { TEST_TEXTS_FILE } from '../test-support/test-catalogs';

const resource = (name: string) => JSON.parse(readFileSync(new URL(`../../../src/test/resources/daggerheart/${name}`, import.meta.url), 'utf8'));
/** The test texts, the texts in use in every test (test-setup.ts). */
const textsFile = () => JSON.parse(readFileSync(TEST_TEXTS_FILE, 'utf8'));

interface Render { text?: string; plural?: string; join?: string; n?: number; vars?: TextVars; expect: string }
interface Case { name: string; file: unknown; problems: string[]; render?: Render[] }

describe('texts.json', () => {
  it('every entry of the key list has a kind and string placeholders (TextCatalog.java refuses a malformed list)', () => {
    const malformed = Object.entries(TEXT_KEYS).filter(([, spec]) => !['template', 'plural', 'join'].includes(spec.kind)
      || !Array.isArray(spec.placeholders) || spec.placeholders.some(name => typeof name !== 'string'));
    expect(malformed).toEqual([]);
    expect(Object.keys(TEXT_KEYS).length).toBeGreaterThan(0);
    expect(TEXT_KEYS['widgets.selectDice.count']).toEqual({ kind: 'plural', placeholders: ['count'] });
  });

  const shared = resource('texts-validation-cases.json') as { keys: Record<string, TextKeySpec>; cases: Case[] };
  for (const c of shared.cases) {
    it(`shared case: ${c.name}`, () => {
      expect(textsFileProblems(c.file, shared.keys)).toEqual(c.problems);
      if (c.problems.length) {
        expect(() => TextCatalog.from(c.file, 'x/texts.json', shared.keys)).toThrow(`The shared texts file x/texts.json is invalid: ${c.problems.join('; ')}`);
        return;
      }
      const catalog = TextCatalog.from(c.file, 'texts.json', shared.keys);
      for (const r of c.render ?? []) {
        const out = r.text !== undefined ? catalog.text(r.text, r.vars) : r.plural !== undefined ? catalog.plural(r.plural, r.n!, r.vars) : catalog.join(r.join!);
        expect(out).toBe(r.expect);
      }
    });
  }

  it('a lookup of a key the code does not know, or of the wrong kind, is an error', () => {
    const catalog = TextCatalog.from(shared.cases[0].file, 'texts.json', shared.keys);
    expect(() => catalog.text('nope')).toThrow('Unknown template text key "nope"');
    expect(() => catalog.text('track.armor')).toThrow('Unknown template text key "track.armor"');
    expect(() => catalog.join('report.spent')).toThrow('Unknown join text key "report.spent"');
  });

  it('every shared phrase reads the texts in use, which the app loads once per page', async () => {
    const shipped = textCatalog();
    const texts = textsFile().texts;
    expect(sharedText('blocked.notEnoughHope')).toBe(texts['blocked.notEnoughHope']);
    expect(sharedPlural('track.armor', 1)).toBe(texts['track.armor.one']);
    expect(sharedPlural('track.armor', 2)).toBe(texts['track.armor.many']);
    expect(sharedJoin('cost.join')).toBe(texts['cost.join']);
    // Texts already in use (here: the test setup's test texts) are not fetched again.
    const fetcher = vi.fn(async () => new Response('{}'));
    await expect(installHostTexts(fetcher)).resolves.toBe(shipped);
    expect(fetcher).not.toHaveBeenCalled();
    // A key the code does not know is an error, never a fallback.
    expect(() => sharedText('no.such.key')).toThrow('Unknown template text key "no.such.key"');
  });

  it('retries a failed load with the connection backoff until it succeeds, but not a refusal before login', async () => {
    const shipped = textCatalog();
    const failures = [new TextsLoadError('Could not load the shared texts file: HTTP 500', 500), new Error('Failed to fetch')];
    const load = vi.fn(async () => { const failure = failures.shift(); if (failure) throw failure; return shipped; });
    const retries: Array<[string, number]> = [];
    const waits: number[] = [];
    await expect(retryTexts(load, (error, attempt) => retries.push([error.message, attempt]), attempt => 100 * (attempt + 1),
      async ms => { waits.push(ms); })).resolves.toBe(shipped);
    expect(load).toHaveBeenCalledTimes(3);
    expect(retries).toEqual([['Could not load the shared texts file: HTTP 500', 0], ['Failed to fetch', 1]]);
    expect(waits).toEqual([100, 200]);
    const login = vi.fn(async (): Promise<TextCatalog> => { throw new TextsLoadError('Could not load the shared texts file: Login required', 401); });
    const onRetry = vi.fn();
    await expect(retryTexts(login, onRetry, () => 0, async () => {})).rejects.toMatchObject({ status: 401 });
    expect(login).toHaveBeenCalledTimes(1);
    expect(onRetry).not.toHaveBeenCalled();
  });

  it('loads the file from the host route and reports a missing or invalid one clearly', async () => {
    const reply = (status: number, body: unknown) => async (path: string) => {
      expect(path).toBe(TEXTS_ROUTE);
      return new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } });
    };
    await expect(loadTextCatalog(reply(200, textsFile()))).resolves.toBeInstanceOf(TextCatalog);
    await expect(loadTextCatalog(reply(500, { error: 'The shared texts file C:/x/texts.json is missing.' })))
      .rejects.toThrow('Could not load the shared texts file: The shared texts file C:/x/texts.json is missing.');
    await expect(loadTextCatalog(reply(200, { format: 'dmmap-daggerheart-texts', version: 1, texts: { stray: 'x' } })))
      .rejects.toThrow('The shared texts file texts.json is invalid: unknown text "stray"');
  });
});
