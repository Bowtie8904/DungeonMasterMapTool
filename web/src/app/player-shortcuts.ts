import type { SheetBus } from '../daggerheart/sheet/sheet-bus';
import type { SheetWindow } from '../daggerheart/window';
import { isKey, keyOf } from '../keys';
import type { Actor } from '../protocol';

const MODAL = 'dialog[open]';

/** A character sheet window as the shortcuts drive it. */
type ShortcutWindow = Pick<SheetWindow, 'isOpen' | 'isMinimised' | 'setOpen' | 'toggleMinimised' | 'toggleQuickAccess' | 'closeQuickAccess'>;

/** What the player shortcuts need from the App shell. */
export interface PlayerShortcutsHost {
  readonly view: { readonly paused: boolean; focusActor(actorId: string): boolean };
  readonly tools: { clickPing(): void; activateDistanceRuler(): boolean; closeTools(): void };
  readonly sheets: {
    readonly windows: ReadonlyMap<string, ShortcutWindow>;
    readonly quickAccessButton: HTMLElement;
    ensureSheet(actor: Actor): Promise<{ bus: Pick<SheetBus, 'takeDamage'> }>;
  };
  /** The player's first enabled actor, which the character shortcuts act on. */
  activeActor(): Actor | undefined;
  undoDrawing(): void;
  toast(text: string): void;
  /** Opens the Settings window (Escape; the window closes itself on Escape). */
  openSettings(): void;
  /** Shows or hides the light buttons on the map (L). */
  toggleLightButtons(): void;
}

/**
 * The player's keyboard shortcuts: C (sheet), F (Quick Access), D (damage), R (Distance ruler), Space (center on the
 * character), P (ping), L (show or hide light buttons) and Ctrl/Cmd+Z (undo the latest drawing edit). None acts while typing or while a dialog is open.
 * Escape opens Settings, also while typing, unless a dialog is open or something it belongs to (a menu, a popup) took it.
 */
export class PlayerShortcuts {
  constructor(private readonly host: PlayerShortcutsHost) {}

  readonly onKeyDown = (e: KeyboardEvent): void => {
    if (this.settingsShortcut(e)) return;
    if (this.characterShortcut(e)) return;
    const target = e.target;
    if (e.defaultPrevented || target instanceof HTMLElement &&
      (target.isContentEditable || target.closest('textarea, select')
        || target instanceof HTMLInputElement && !['range', 'color', 'checkbox', 'button'].includes(target.type))) return;
    if (!e.ctrlKey && !e.metaKey && !e.altKey && !e.repeat && isKey(e, 'p')
      && !document.querySelector('dialog[open]') && !this.host.view.paused) {
      e.preventDefault(); this.host.tools.clickPing();
    } else if (!e.ctrlKey && !e.metaKey && !e.altKey && !e.repeat && isKey(e, 'l') && !document.querySelector('dialog[open]')) {
      e.preventDefault(); this.host.toggleLightButtons();
    } else if ((e.ctrlKey || e.metaKey) && !e.shiftKey && isKey(e, 'z')) {
      e.preventDefault(); this.host.undoDrawing();
    }
  };

  /** Escape opens Settings; false when it is not Escape or must not act now. */
  settingsShortcut(e: KeyboardEvent): boolean {
    if (!isKey(e, 'Escape') || e.defaultPrevented || e.repeat || e.isComposing || document.querySelector(MODAL)) return false;
    e.preventDefault();
    this.host.openSettings();
    return true;
  }

  /** Handles C, F, D, R and Space; false when the key is not one of them or must not act now. */
  characterShortcut(e: KeyboardEvent): boolean {
    const key = keyOf(e).toLowerCase();
    const target = e.target;
    if (!['c', 'f', 'd', 'r', ' '].includes(key) || e.defaultPrevented || e.repeat || e.isComposing
      || e.ctrlKey || e.metaKey || e.altKey || e.shiftKey
      || target instanceof HTMLElement && (target.isContentEditable
        || target.closest('input, textarea, select, [contenteditable]:not([contenteditable="false"]), [role="textbox"]'))
      || key === ' ' && target instanceof HTMLElement
        && target.closest('button, a[href], [role="button"], [role="tab"], [role="switch"], summary')
      || document.querySelector(MODAL)) return false;
    if (key === 'r') {
      if (!this.host.tools.activateDistanceRuler()) return false;
      e.preventDefault();
      return true;
    }
    const actor = this.host.activeActor();
    if (!actor) return false;
    if (key === ' ') {
      e.preventDefault();
      if (this.host.view.focusActor(actor.id)) this.host.tools.closeTools();
      return true;
    }
    e.preventDefault();
    const { sheets } = this.host;
    void sheets.ensureSheet(actor).then(handle => {
      if (this.host.activeActor()?.id !== actor.id || document.querySelector(MODAL)) return;
      const win = sheets.windows.get(actor.id)!;
      if (key === 'c') {
        if (win.isOpen) win.toggleMinimised();
        else win.setOpen(true);
      } else if (key === 'f') {
        for (const [id, other] of sheets.windows) if (id !== actor.id) other.closeQuickAccess();
        win.toggleQuickAccess(win.isMinimised ? undefined : sheets.quickAccessButton);
      } else if (!handle.bus.takeDamage?.()) {
        this.host.toast('Finish character creation and ancestry selection before taking damage.');
      }
    }).catch((e: Error) => this.host.toast(`Cannot load the character sheet: ${e.message}`));
    return true;
  }
}
