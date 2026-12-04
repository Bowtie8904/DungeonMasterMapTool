import { describe, expect, it } from 'vitest';
import { isAnyKey, isKey, keyOf, type KeyName } from './keys';

/** What JavaFX's WebView sends: `key` and `code` empty, only `keyCode` set. */
const webview = (keyCode: number): KeyboardEvent => ({ key: '', code: '', keyCode }) as KeyboardEvent;
/** What a normal browser sends. */
const browser = (key: string, keyCode = 0): KeyboardEvent => ({ key, code: key, keyCode }) as KeyboardEvent;

const NAMED: Array<[KeyName, number]> = [
  ['Backspace', 8], ['Tab', 9], ['Enter', 13], ['Escape', 27], [' ', 32], ['PageUp', 33], ['PageDown', 34], ['End', 35],
  ['Home', 36], ['ArrowLeft', 37], ['ArrowUp', 38], ['ArrowRight', 39], ['ArrowDown', 40], ['Insert', 45], ['Delete', 46],
];

describe('key helper', () => {
  it.each(NAMED)('recognises %s from the key code alone, as the JavaFX WebView sends it', (key, keyCode) => {
    expect(isKey(webview(keyCode), key)).toBe(true);
    expect(keyOf(webview(keyCode))).toBe(key);
    for (const [other] of NAMED) if (other !== key) expect(isKey(webview(keyCode), other)).toBe(false);
  });

  it('recognises function keys, letters and digits from the key code', () => {
    for (let n = 1; n <= 12; n++) expect(isKey(webview(111 + n), `F${n}`)).toBe(true);
    expect(isKey(webview(75), 'k')).toBe(true);
    expect(isKey(webview(75), 'K')).toBe(true);
    expect(isKey(webview(75), 'j')).toBe(false);
    expect(isKey(webview(48), '0')).toBe(true);
    expect(isKey(webview(57), '9')).toBe(true);
    expect(isKey(webview(98), '2')).toBe(true);
    expect(keyOf(webview(65))).toBe('a');
    expect(keyOf(webview(0))).toBe('');
    expect(isKey(webview(0), 'Enter')).toBe(false);
  });

  it.each(NAMED)('keeps matching %s by key in a normal browser, whatever the key code', (key) => {
    expect(isKey(browser(key), key)).toBe(true);
    expect(isKey(browser(key, 999), key)).toBe(true);
    expect(isKey(browser('x', 13), 'Enter')).toBe(false);
  });

  it('compares single characters without case and named keys exactly, like the old checks', () => {
    expect(isKey(browser('P'), 'p')).toBe(true);
    expect(isKey(browser('z'), 'Z')).toBe(true);
    expect(isKey(browser('enter'), 'Enter')).toBe(false);
    expect(keyOf(browser('Z'))).toBe('Z');
  });

  it('matches any of several keys', () => {
    expect(isAnyKey(webview(32), 'Enter', ' ')).toBe(true);
    expect(isAnyKey(webview(13), 'Enter', ' ')).toBe(true);
    expect(isAnyKey(webview(27), 'Enter', ' ')).toBe(false);
    expect(isAnyKey(browser(' '), 'Enter', ' ')).toBe(true);
  });
});
