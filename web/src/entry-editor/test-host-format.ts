// Task CE6 test helper: the bytes the host writes for an entry file (CatalogFiles.entryText / CatalogFolders.entryBytes, CE3), so a
// test can check that saving an unchanged entry reproduces the file it was loaded from. The host keeps the old file's line break
// (CRLF when it contains one) and indentation unit (the first indented line's whitespace, a tab when it holds one, else one
// space), prints `"key": value`, `[]` and `{}` for empty containers, one value per line, and ends the file with a line break.

/** Jackson escapes a string like JSON.stringify does, but writes control characters with upper-case hex digits. */
function text(value: string): string {
  return JSON.stringify(value).replace(/\\u00([0-9a-f]{2})/g, (_, hex: string) => `\\u00${hex.toUpperCase()}`);
}

function print(value: unknown, indent: string, linefeed: string, depth: number): string {
  if (Array.isArray(value)) {
    if (!value.length) return '[]';
    const inner = indent.repeat(depth + 1);
    return `[${linefeed}${value.map(item => inner + print(item, indent, linefeed, depth + 1)).join(`,${linefeed}`)}${linefeed}${indent.repeat(depth)}]`;
  }
  if (value !== null && typeof value === 'object') {
    const keys = Object.keys(value);
    if (!keys.length) return '{}';
    const inner = indent.repeat(depth + 1);
    return `{${linefeed}${keys.map(key => `${inner}${text(key)}: ${print((value as Record<string, unknown>)[key], indent, linefeed, depth + 1)}`)
      .join(`,${linefeed}`)}${linefeed}${indent.repeat(depth)}}`;
  }
  return typeof value === 'string' ? text(value) : JSON.stringify(value);
}

/** The style of an old file's text: its line break and indentation unit. */
export function styleOf(old: string): { indent: string; linefeed: string } {
  const linefeed = old.includes('\r\n') ? '\r\n' : '\n';
  const indent = /\n([ \t]+)\S/.exec(old)?.[1];
  return { indent: indent === undefined ? ' ' : indent.includes('\t') ? '\t' : indent, linefeed };
}

/**
 * The file text the host writes when it overwrites `old` with `entry` (CatalogFiles.entryText). The host drops the legacy
 * `_editorOriginal` snapshot of the entry (`saved.remove("_editorOriginal")`) before it writes.
 */
export function entryText(old: string, entry: unknown): string {
  const { _editorOriginal: _dropped, ...rest } = entry as Record<string, unknown>;
  return fileText(old, rest);
}

/** `value` printed as the host prints an entry file in the style of `old` (CatalogFiles.entryText), every key kept. */
export function fileText(old: string, value: unknown): string {
  const { indent, linefeed } = styleOf(old);
  return print(value, indent, linefeed, 0) + linefeed;
}

/** `_category.json` and new entry files: one space indentation, the folder's line break (CatalogFolders.entryBytes). */
export function entryTextWith(entry: unknown, linefeed: string): string {
  return print(entry, ' ', linefeed, 0) + linefeed;
}
