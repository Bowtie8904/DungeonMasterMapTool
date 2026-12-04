// Replaces the text of explicit `automation` values inside a catalog file's text and leaves every other byte as it is, so a tool
// that converts sources (the one-time data migration, data-migration.ts) writes a reviewable diff. Moved here from the retired
// maintained-catalog rewrite (user decision 2026-12-04: the catalog files are the source of truth).

const SOURCE = /^\/entries\/\d+((?:\/(?:features|spells)\/\d+)*)\/automation$/;

/** Byte spans of every explicit automation value, keyed by JSON Pointer. The input is valid JSON (parsed before). */
function automationSpans(text: string): Map<string, [number, number]> {
  const spans = new Map<string, [number, number]>();
  let at = 0;
  const ws = () => { while (at < text.length && /\s/.test(text[at])) at++; };
  const str = (): string => {
    const start = at++;
    while (text[at] !== '"') { if (text[at] === '\\') at++; at++; }
    at++;
    return JSON.parse(text.slice(start, at)) as string;
  };
  const escape = (key: string) => key.replace(/~/g, '~0').replace(/\//g, '~1');
  const value = (path: string): void => {
    ws();
    const start = at;
    if (text[at] === '{') {
      at++; ws();
      if (text[at] === '}') at++;
      else do { ws(); const key = str(); ws(); at++; value(`${path}/${escape(key)}`); ws(); } while (text[at++] === ',');
    } else if (text[at] === '[') {
      at++; ws();
      if (text[at] === ']') at++;
      else { let i = 0; do { value(`${path}/${i++}`); ws(); } while (text[at++] === ','); }
    } else if (text[at] === '"') str();
    else while (at < text.length && !/[\s,\]}]/.test(text[at])) at++;
    if (SOURCE.test(path)) spans.set(path, [start, at]);
  };
  value('');
  return spans;
}

function serialize(value: unknown, indent: string, eol: string): string {
  return JSON.stringify(value, null, 1).split('\n').map((line, i) => (i ? indent + line : line)).join(eol);
}

/**
 * Replaces the text of the named explicit automation values (`/entries/<i>[/features|spells/<j>...]/automation`) of a catalog
 * file (JSON.stringify with one-space indentation, at the key's indentation and with the file's line endings) and leaves every
 * other byte as it is. Pure.
 */
export function replaceAutomationTexts(text: string, replacements: ReadonlyArray<{ pointer: string; automation: unknown }>): string {
  const eol = text.includes('\r\n') ? '\r\n' : '\n';
  const spans = automationSpans(text);
  for (const { pointer } of replacements) if (!spans.has(pointer)) throw new Error(`No automation value at ${pointer}`);
  let result = text;
  // Splice from the end so earlier spans stay valid.
  for (const { pointer, automation } of [...replacements].sort((a, b) => spans.get(b.pointer)![0] - spans.get(a.pointer)![0])) {
    const [start, end] = spans.get(pointer)!;
    const lineStart = result.lastIndexOf('\n', start - 1) + 1;
    const indent = /^[ \t]*/.exec(result.slice(lineStart, start))![0];
    result = result.slice(0, start) + serialize(automation, indent, eol) + result.slice(end);
  }
  return result;
}
