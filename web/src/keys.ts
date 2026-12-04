/**
 * Keyboard key checks that also work in JavaFX's WebView (the DM app's embedded pages), which leaves `KeyboardEvent.key` and
 * `KeyboardEvent.code` empty and only sets `keyCode`. Every key comparison in browser code goes through here; a test fails if
 * code outside this module reads `event.key` / `event.code` / `event.keyCode` directly.
 */

const NAMED: Record<number, string> = {
  8: 'Backspace', 9: 'Tab', 13: 'Enter', 27: 'Escape', 32: ' ', 33: 'PageUp', 34: 'PageDown', 35: 'End', 36: 'Home',
  37: 'ArrowLeft', 38: 'ArrowUp', 39: 'ArrowRight', 40: 'ArrowDown', 45: 'Insert', 46: 'Delete',
};

export type NamedKey = 'Enter' | 'Escape' | 'ArrowLeft' | 'ArrowRight' | 'ArrowUp' | 'ArrowDown' | ' ' | 'Tab' | 'Backspace'
  | 'Delete' | 'Home' | 'End' | 'PageUp' | 'PageDown' | 'Insert' | 'F1' | 'F2' | 'F3' | 'F4' | 'F5' | 'F6' | 'F7' | 'F8' | 'F9'
  | 'F10' | 'F11' | 'F12';
/** A named key, or one letter or digit (compared case-insensitively, like `event.key.toLowerCase() === 'k'`). */
export type KeyName = NamedKey | (string & {});

function fromKeyCode(code: number): string {
  if (NAMED[code]) return NAMED[code];
  if (code >= 48 && code <= 57) return String.fromCharCode(code);
  if (code >= 65 && code <= 90) return String.fromCharCode(code + 32);
  if (code >= 96 && code <= 105) return String(code - 96);
  if (code >= 112 && code <= 123) return `F${code - 111}`;
  return '';
}

/** The key's name as `KeyboardEvent.key` gives it; letters from the key code are lower case. Empty when unknown. */
export function keyOf(event: KeyboardEvent): string {
  return event.key || fromKeyCode(event.keyCode);
}

/** Whether the event is that key: `isKey(e, 'Enter')`, `isKey(e, ' ')`, `isKey(e, 'k')` (any case), `isKey(e, 'F2')`. */
export function isKey(event: KeyboardEvent, key: KeyName): boolean {
  const actual = keyOf(event);
  return key.length === 1 ? actual.toLowerCase() === key.toLowerCase() : actual === key;
}

/** Whether the event is one of these keys. */
export function isAnyKey(event: KeyboardEvent, ...keys: KeyName[]): boolean {
  return keys.some(key => isKey(event, key));
}
