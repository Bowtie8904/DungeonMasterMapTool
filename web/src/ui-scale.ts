import { rememberSetting } from './account-settings';

/**
 * The UI scale: every page is laid out for a 1920x1080 viewport and zoomed (CSS `zoom` on the root, set through the
 * `--ui-zoom` variable) so panels, chat and text take the same share of the screen on larger displays. The automatic
 * part never shrinks below 1 (small screens keep readable text) and the player's "UI size" setting multiplies it.
 *
 * The map canvas and the 3D dice tray cancel the zoom (they draw in device pixels themselves). Positions measured in
 * viewport pixels (pointer events, getBoundingClientRect, innerWidth) are divided by {@link uiScale} before they are
 * written to the style of a zoomed element; see {@link toCssPx}.
 */

export const UI_REFERENCE_WIDTH = 1920;
export const UI_REFERENCE_HEIGHT = 1080;
const MIN_AUTO_SCALE = 1;
const MAX_AUTO_SCALE = 2.5;

export const UI_SIZE_KEY = 'dmmt.uiSize';
/** The choices of the "UI size" setting, as factors of the automatic scale. */
export const UI_SIZE_CHOICES: readonly number[] = [0.8, 0.9, 1, 1.1, 1.25, 1.5];
/** Sent on `window` after the scale of this page changed. */
export const UI_SCALE_EVENT = 'dmmt-ui-scale';

let current = 1;

/** The automatic scale for a viewport of `width` x `height` CSS pixels. */
export function autoUiScale(width: number, height: number): number {
  if (!(width > 0) || !(height > 0)) return 1;
  const fit = Math.min(width / UI_REFERENCE_WIDTH, height / UI_REFERENCE_HEIGHT);
  return Math.max(MIN_AUTO_SCALE, Math.min(MAX_AUTO_SCALE, fit));
}

/** The player's "UI size" factor (1 when unset or not one of the choices). */
export function uiSizeFactor(): number {
  let stored: string | null = null;
  try { stored = localStorage.getItem(UI_SIZE_KEY); } catch { /* storage blocked: default size */ }
  const value = Number(stored);
  return stored !== null && UI_SIZE_CHOICES.includes(value) ? value : 1;
}

export function setUiSizeFactor(factor: number): void {
  if (!UI_SIZE_CHOICES.includes(factor)) return;
  try { rememberSetting(UI_SIZE_KEY, String(factor)); } catch { /* storage blocked: applies to this page only */ }
}

/** The zoom of this page's UI (1 on the reference screen). */
export function uiScale(): number {
  return current;
}

/** Converts viewport pixels (pointer coordinates, element rects, innerWidth) to CSS pixels of a zoomed element. */
export function toCssPx(viewportPx: number): number {
  return viewportPx / current;
}

/** `element`'s bounds in CSS pixels of the zoomed page (getBoundingClientRect gives viewport pixels). */
export function cssRect(element: Element): { left: number; top: number; right: number; bottom: number; width: number; height: number } {
  const r = element.getBoundingClientRect();
  return { left: toCssPx(r.left), top: toCssPx(r.top), right: toCssPx(r.right), bottom: toCssPx(r.bottom),
    width: toCssPx(r.width), height: toCssPx(r.height) };
}

/** The window's inner size in CSS pixels of the zoomed page. */
export function cssViewport(view: Pick<Window, 'innerWidth' | 'innerHeight'> = window): { width: number; height: number } {
  return { width: toCssPx(view.innerWidth), height: toCssPx(view.innerHeight) };
}

/** The viewport the automatic scale follows: a pop-out follows the map window that opened it, so text matches. */
function referenceViewport(win: Window): { width: number; height: number } {
  try {
    const opener = win.opener as Window | null;
    if (opener && opener !== win && opener.innerWidth > 0) return { width: opener.innerWidth, height: opener.innerHeight };
  } catch { /* opener of another origin: the page's own viewport */ }
  return { width: win.innerWidth, height: win.innerHeight };
}

/** Computes the scale of this page and writes it to the root's `--ui-zoom`; returns whether it changed. */
export function applyUiScale(win: Window = window): boolean {
  const { width, height } = referenceViewport(win);
  const next = Math.round(autoUiScale(width, height) * uiSizeFactor() * 100) / 100;
  if (next === current && win.document.documentElement.style.getPropertyValue('--ui-zoom') !== '') return false;
  current = next;
  win.document.documentElement.style.setProperty('--ui-zoom', String(next));
  win.dispatchEvent(new Event(UI_SCALE_EVENT));
  return true;
}

/** Applies the scale now and again whenever the window (or the opener's), or the "UI size" setting, changes. */
export function installUiScale(win: Window = window): void {
  try { (win.opener as Window | null)?.addEventListener('resize', update); } catch { /* opener of another origin */ }
  function update(): void {
    if (win.closed) return;
    applyUiScale(win);
  }
  update();
  win.addEventListener('resize', update);
  // Another window of this browser changed the setting (the sheet follows the map window's choice).
  win.addEventListener('storage', ({ key: storageKey }) => { if (storageKey === UI_SIZE_KEY) update(); });
}
