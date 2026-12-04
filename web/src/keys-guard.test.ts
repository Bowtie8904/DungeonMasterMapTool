import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';

// JavaFX's WebView (the DM app's embedded pages) leaves KeyboardEvent.key/code empty, so browser code must not read them directly:
// it goes through isKey / keyOf in keys.ts, which fall back to keyCode.
const SRC = __dirname;
const HELPER = 'keys.ts';
const FORBIDDEN = [
  /\b(?:e|ev|evt|event|ke|kev|keyEvent)\??\.(?:key|code|keyCode|which)\b(?!\s*(?:[=!]==?|[<>]=?)\s*\d)/,
  /\bswitch\s*\(\s*\w+\??\.(?:key|code|keyCode)\s*\)/,
];
/** Files where `e` is not a keyboard event (demiplane.ts: `e` is an engine with a `key`). dm-chat's `event.code === 1008` is a CloseEvent, matched by the number rule. */
const ALLOWED_FILES = ['daggerheart/demiplane.ts'];

function sources(dir: string): string[] {
  return readdirSync(dir, { withFileTypes: true }).flatMap(entry => {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) return sources(path);
    return /\.ts$/.test(entry.name) && !/\.test\.ts$/.test(entry.name) ? [path] : [];
  });
}

describe('keyboard keys in browser code', () => {
  it('are only read through keys.ts', () => {
    const found: string[] = [];
    for (const path of sources(SRC)) {
      const name = path.slice(SRC.length + 1).replace(/\\/g, '/');
      if (name === HELPER || ALLOWED_FILES.includes(name)) continue;
      readFileSync(path, 'utf8').split(/\r?\n/).forEach((line, index) => {
        if (FORBIDDEN.some(pattern => pattern.test(line))) {
          found.push(`${name}:${index + 1}  ${line.trim()}`);
        }
      });
    }
    expect(found, 'use isKey/keyOf from keys.ts (the DM WebView leaves key/code empty)').toEqual([]);
  });

  it('the guard itself catches the direct reads', () => {
    for (const line of ["if (e.key === 'Escape') close();", "event.key.toLowerCase() === 's'", 'switch (event.key) {', "if (ev.code === 'Space')"]) {
      expect(FORBIDDEN.some(pattern => pattern.test(line)), line).toBe(true);
    }
    expect(FORBIDDEN.some(pattern => pattern.test('if (event.code === 1008) {'))).toBe(false);
  });
});
