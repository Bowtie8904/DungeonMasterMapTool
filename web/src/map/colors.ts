/** CSS colour helpers for the map canvas; colours arrive as #RRGGBB or #RRGGBBAA. */

export function withAlpha(color: string, alpha: number): string {
  const m = /^#?([0-9a-f]{6})([0-9a-f]{2})?$/i.exec(color.trim());
  if (!m) return `rgba(255,255,255,${alpha})`;
  const n = parseInt(m[1], 16);
  return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${Math.max(0, Math.min(1, alpha))})`;
}

/** Alpha (0..1) of a #RRGGBB or #RRGGBBAA colour; unreadable values count as transparent. */
export function withAlphaValue(hex: string | undefined): number {
  const m = hex ? /^#?([0-9a-f]{6})([0-9a-f]{2})?$/i.exec(hex.trim()) : null;
  if (!m) return 0;
  return m[2] ? parseInt(m[2], 16) / 255 : 1;
}

export function parseCssColor(hex: string): [number, number, number] {
  const m = /^#?([0-9a-f]{6})/i.exec(hex.trim());
  const n = m ? parseInt(m[1], 16) : 0xffffff;
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
}

export function cssColor(hex: string): string {
  const m = /^#?([0-9a-f]{6})([0-9a-f]{2})?$/i.exec(hex.trim());
  if (!m) return 'rgba(0,0,0,0)';
  const n = parseInt(m[1], 16);
  const a = m[2] ? parseInt(m[2], 16) / 255 : 1;
  return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${a})`;
}

/** Multiplies the RGB channels of a #rrggbb colour (JavaFX darker/brighter use 0.7 / 1/0.7). */
export function shade(hex: string, factor: number): string {
  const m = /^#?([0-9a-f]{6})/i.exec(hex);
  const n = m ? parseInt(m[1], 16) : 0x5599cc;
  const ch = (v: number) => Math.max(0, Math.min(255, Math.round(v * factor)));
  return `rgb(${ch((n >> 16) & 255)},${ch((n >> 8) & 255)},${ch(n & 255)})`;
}
