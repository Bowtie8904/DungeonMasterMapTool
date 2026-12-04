import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import { installHostTexts, loadTextCatalog, sharedJoin, sharedPlural, sharedText, TEXT_KEYS, textCatalog, TextCatalog, textsFileProblems, TEXTS_ROUTE,
  type TextKeySpec } from './text-catalog';
import type { TextVars } from './texts';

const resource = (name: string) => JSON.parse(readFileSync(new URL(`../../../src/test/resources/daggerheart/${name}`, import.meta.url), 'utf8'));
const textsFile = () => JSON.parse(readFileSync(new URL('../../../dmmap-daggerheart/texts.json', import.meta.url), 'utf8'));

interface Render { text?: string; plural?: string; join?: string; n?: number; vars?: TextVars; expect: string }
interface Case { name: string; file: unknown; problems: string[]; render?: Render[] }

describe('texts.json (task TX2a)', () => {
  it('the code knows exactly the keys of the shared key list (TextCatalogTest checks the host against the same file)', () => {
    const fixture = resource('texts-keys.json') as { keys: Record<string, TextKeySpec> };
    expect(TEXT_KEYS).toEqual(fixture.keys);
  });

  it('the shipped texts.json holds exactly the known keys and placeholders', () => {
    expect(textsFileProblems(textsFile())).toEqual([]);
    expect(() => TextCatalog.from(textsFile())).not.toThrow();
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

  it('every shared phrase reads the texts in use, which the app loads once per page (task TX2c)', async () => {
    const shipped = textCatalog();
    expect(sharedText('blocked.notEnoughHope')).toBe(textsFile().texts['blocked.notEnoughHope']);
    expect(sharedPlural('track.armor', 1)).toBe('Armor Slot');
    expect(sharedJoin('cost.join')).toBe(', ');
    // Texts already in use (here: the test setup's shipped file) are not fetched again.
    const fetcher = vi.fn(async () => new Response('{}'));
    await expect(installHostTexts(fetcher)).resolves.toBe(shipped);
    expect(fetcher).not.toHaveBeenCalled();
    // A key the code does not know is an error, never a fallback.
    expect(() => sharedText('no.such.key')).toThrow('Unknown template text key "no.such.key"');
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
