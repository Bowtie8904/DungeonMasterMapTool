// Small text formatters shared by the views.

/** A number with its sign: `+2`, `0` as `+0`, `-1`. */
export function signed(n: number): string {
  return n >= 0 ? `+${n}` : `${n}`;
}

/** The text with its first character in upper case. */
export function capitalize(text: string): string {
  return text.charAt(0).toUpperCase() + text.slice(1);
}
