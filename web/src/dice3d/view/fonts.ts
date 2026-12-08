/**
 * The number fonts of the dice. Sans (the default) and Serif are system fonts; Medieval (Pirata One) and Road Rage are
 * bundled under `/fonts` (Pirata One: SIL Open Font License; Road Rage by Youssef Habchi: free for personal use only; see
 * the licence files next to them) and loaded the first time a die uses
 * them. A face painted before its font arrived is painted again once it has (see `DiceKit`).
 */
import type { DieFont } from '../types';

interface FontLook { family: string; weight: number; scale: number; file?: string }

const LOOKS: Record<DieFont | 'sans', FontLook> = {
  sans: { family: '"Segoe UI", system-ui, sans-serif', weight: 800, scale: 1 },
  serif: { family: '"Times New Roman", Times, "Liberation Serif", serif', weight: 700, scale: 1.05 },
  medieval: { family: '"DMMT Pirata One", serif', weight: 400, scale: 1.12, file: '/fonts/PirataOne-Regular.ttf' },
  roadrage: { family: '"DMMT Road Rage", sans-serif', weight: 400, scale: 0.78, file: '/fonts/RoadRage.otf' },
};

/** The fonts in the editor's order: the stored value (`undefined` = sans) and the name shown. */
export const NUMBER_FONTS: ReadonlyArray<{ font: DieFont | undefined; label: string }> = [
  { font: undefined, label: 'Sans' }, { font: 'serif', label: 'Serif' }, { font: 'medieval', label: 'Medieval' }, { font: 'roadrage', label: 'Road Rage' }];

/** The CSS font of numbers `px` pixels high in `font` (the font's own scale applied). */
export function numberFont(font: DieFont | undefined, px: number): string {
  const look = LOOKS[font ?? 'sans'];
  return `${look.weight} ${px * look.scale}px ${look.family}`;
}

/** The CSS font family, weight and relative size of `font`, e.g. for the editor's font buttons. */
export function fontStyle(font: DieFont | undefined): { family: string; weight: number; scale: number } {
  const look = LOOKS[font ?? 'sans'];
  return { family: look.family, weight: look.weight, scale: look.scale };
}

const loading = new Map<string, Promise<void>>();
const done = new Set<string>();

/**
 * Starts loading a bundled font; resolves once it can be drawn (at once for system fonts, and also when loading fails:
 * the numbers then fall back to the next font of the family). `null` when nothing has to wait.
 */
export function loadFont(font: DieFont | undefined): Promise<void> | null {
  const look = LOOKS[font ?? 'sans'];
  if (!look.file || typeof document === 'undefined' || typeof FontFace === 'undefined') return null;
  let pending = loading.get(look.file);
  if (!pending) {
    const face = new FontFace(look.family.split(',')[0].replace(/"/g, ''), `url(${look.file})`);
    pending = face.load().then(loaded => { document.fonts.add(loaded); }, () => undefined).then(() => { done.add(look.file!); });
    loading.set(look.file, pending);
  }
  return done.has(look.file) ? null : pending;
}
