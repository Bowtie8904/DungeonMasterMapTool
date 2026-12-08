import { diceDesignsPreference, saveDiceDesigns } from '../api';
import { el, loadingNote } from '../core/dom';
import type { DiceQuality } from '../dice3d/tray';
import type { DiceDesigns } from '../dice3d/types';
import type { DesignEditor } from '../dice3d/view/index';
import { settings } from '../settings';

/** How long the "My dice" editor waits after the last change before it stores the designs. */
export const DESIGN_SAVE_DELAY_MS = 400;

/** What the Dice settings need from the App shell. */
export interface DiceSettingsHost {
  readonly tray: { setShow3d(on: boolean): void; setQuality(quality: DiceQuality): void };
  toast(text: string): void;
}

type CreateEditor = (opts: { designs: DiceDesigns; onChange(designs: DiceDesigns): void }) => DesignEditor;

/** The host requests and the editor module; replaced in tests. */
export interface DiceSettingsDeps {
  loadDesigns(): Promise<DiceDesigns>;
  saveDesigns(designs: DiceDesigns): Promise<unknown>;
  loadEditor(): Promise<CreateEditor>;
}

/** Puts the dice tray over the floating windows or below them (the page's `dice-above-windows` class, see map-ui.css). */
export function applyDiceAboveWindows(on: boolean): void {
  if (typeof document !== 'undefined') document.documentElement?.classList.toggle('dice-above-windows', on);
}

const defaultDeps: DiceSettingsDeps = {
  loadDesigns: diceDesignsPreference,
  saveDesigns: saveDiceDesigns,
  loadEditor: () => import('../dice3d/view/index').then(module => module.createDesignEditor),
};

/**
 * The Dice section of the Settings window: "Show 3D dice" and the quality (this device only), and "My dice", the editor of
 * the player's dice designs (stored on the host, seen by everyone). The editor (and three.js with it) loads only while the
 * section is shown. While the DM has physical dice off for the table, the section only says so.
 */
export class DiceSettings {
  readonly element: HTMLElement;
  private readonly offLine = el('p', { class: 'tool-hint' }, 'Physical dice are turned off for this table.');
  private readonly controls = el('div', { class: 'settings-pane-body dice-settings hidden' });
  private readonly show3d = el('input', { type: 'checkbox', checked: settings.show3dDice });
  private readonly above = el('input', { type: 'checkbox', checked: settings.diceAboveWindows });
  private readonly volume = el('input', { type: 'range', min: '0', max: '1', step: '0.05', value: String(settings.diceVolume), title: 'Dice volume' });
  private readonly qualityButtons: Array<[DiceQuality, HTMLButtonElement]>;
  private readonly editorSlot = el('div', { class: 'dice-design-editor' });
  private tableEnabled = false;
  private shown = false;
  private editor: DesignEditor | null = null;
  private editorGeneration = 0;
  private designs: DiceDesigns | null = null;
  private saveTimer: ReturnType<typeof setTimeout> | null = null;

  constructor(private readonly host: DiceSettingsHost, private readonly deps: DiceSettingsDeps = defaultDeps) {
    this.volume.setAttribute('aria-label', 'Dice volume');
    this.volume.addEventListener('input', () => { settings.diceVolume = Number(this.volume.value); });
    this.show3d.addEventListener('change', () => {
      settings.show3dDice = this.show3d.checked;
      this.host.tray.setShow3d(this.show3d.checked);
      this.updateQuality();
    });
    this.above.addEventListener('change', () => {
      settings.diceAboveWindows = this.above.checked;
      applyDiceAboveWindows(this.above.checked);
    });
    this.qualityButtons = (['low', 'high'] as const).map(quality => {
      const button = el('button', { type: 'button' }, quality === 'low' ? 'Low' : 'High');
      button.addEventListener('click', () => {
        if (settings.diceQuality === quality) return;
        settings.diceQuality = quality;
        this.host.tray.setQuality(quality);
        this.updateQuality();
      });
      return [quality, button] as [DiceQuality, HTMLButtonElement];
    });
    const quality = el('div', { class: 'dice-quality' }, ...this.qualityButtons.map(([, button]) => button));
    quality.setAttribute('role', 'group');
    quality.setAttribute('aria-label', 'Dice quality');
    this.controls.append(
      el('label', { class: 'setting-check', title: 'Draw the dice of every roll in 3D over the map.' }, this.show3d, ' Show 3D dice'),
      el('div', { class: 'setting-select' }, el('span', {}, 'Quality'), quality),
      el('label', { class: 'setting-check', title: 'Roll the dice over character sheets, notes and handouts instead of below them.' }, this.above, ' Roll dice over windows'),
      el('p', { class: 'tool-hint' }, 'Off: nothing is drawn and no 3D graphics are loaded. The dice still roll in the background, so results stay the same for everyone and cards appear when the dice stop.'),
      el('label', { class: 'vol' }, 'Dice volume', this.volume),
      el('p', { class: 'tool-hint' }, 'The sound of the dice hitting the table and each other, also with 3D dice off. It is independent of the music and ambience the DM plays; turning sound off under Audio mutes it too.'),
      el('p', { class: 'settings-subhead' }, 'My dice'),
      this.editorSlot);
    this.element = el('div', { class: 'settings-pane-body' }, this.offLine, this.controls);
    applyDiceAboveWindows(settings.diceAboveWindows);
    this.updateQuality();
  }

  /** The DM turned physical dice for the table on or off. */
  setTable(enabled: boolean): void {
    this.tableEnabled = enabled;
    this.offLine.classList.toggle('hidden', enabled);
    this.controls.classList.toggle('hidden', !enabled);
    this.syncEditor();
  }

  /** The Settings window shows the Dice section (true) or closed it or switched to another section (false). */
  setShown(shown: boolean): void {
    this.shown = shown;
    this.syncEditor();
  }

  dispose(): void {
    this.closeEditor();
  }

  private updateQuality(): void {
    const on = this.show3d.checked;
    this.above.disabled = !on;
    for (const [quality, button] of this.qualityButtons) {
      button.setAttribute('aria-pressed', String(quality === settings.diceQuality));
      button.disabled = !on;
      button.title = on ? '' : 'Only used while 3D dice are shown';
    }
  }

  /** Loads the editor while the section is shown on a table with physical dice; frees it (and its preview) otherwise. */
  private syncEditor(): void {
    if (this.shown && this.tableEnabled) {
      if (this.editor || this.editorSlot.childElementCount) return;
      void this.openEditor();
    } else {
      this.closeEditor();
    }
  }

  private async openEditor(): Promise<void> {
    const generation = ++this.editorGeneration;
    this.editorSlot.replaceChildren(loadingNote('Loading your dice...', { delayed: true }));
    try {
      const [designs, createEditor] = await Promise.all([this.designs ?? this.deps.loadDesigns(), this.deps.loadEditor()]);
      if (generation !== this.editorGeneration) return;
      this.designs = designs;
      this.editor = createEditor({ designs, onChange: changed => this.designsChanged(changed) });
      this.editorSlot.replaceChildren(this.editor.element);
    } catch (error) {
      if (generation !== this.editorGeneration) return;
      this.editorSlot.replaceChildren(el('p', { class: 'tool-hint' }, `Your dice could not be loaded: ${(error as Error).message}`));
    }
  }

  private closeEditor(): void {
    this.editorGeneration++;
    this.flushSave();
    this.editor?.dispose();
    this.editor = null;
    this.editorSlot.replaceChildren();
  }

  private designsChanged(designs: DiceDesigns): void {
    this.designs = designs;
    if (this.saveTimer !== null) clearTimeout(this.saveTimer);
    this.saveTimer = setTimeout(() => this.flushSave(), DESIGN_SAVE_DELAY_MS);
  }

  private flushSave(): void {
    if (this.saveTimer === null) return;
    clearTimeout(this.saveTimer);
    this.saveTimer = null;
    const designs = this.designs;
    if (designs) this.deps.saveDesigns(designs).catch((error: Error) => this.host.toast(`Your dice were not saved: ${error.message}`));
  }
}
