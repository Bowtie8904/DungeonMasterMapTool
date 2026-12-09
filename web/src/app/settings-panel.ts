import { rememberSetting } from '../account-settings';
import { logout } from '../api';
import type { OnlineAudio } from '../audio';
import { CHAT_FILTER_KINDS, chatFilterMode, setChatFilterMode, type ChatFilterMode } from '../chat-filter';
import { closeDialog, el, openDialog } from '../core/dom';
import { closeButton, icon } from '../icons';
import { keyOf } from '../keys';
import type { MapView } from '../map/map-view';
import { markAudioGesture, settings } from '../settings';
import { DiceSettings, type DiceSettingsHost } from './dice-settings';
import { applyUiScale, setUiSizeFactor, UI_SIZE_CHOICES, uiSizeFactor } from '../ui-scale';

/** What the Settings window needs from the App shell. */
export interface SettingsPanelHost extends DiceSettingsHost {
  readonly view: MapView;
  readonly audio: OnlineAudio;
  toast(text: string): void;
  /** Whether the player may leave (unsaved notes are confirmed first). */
  confirmLeave(): Promise<boolean>;
  /** Tears the page down after the host ended the login. */
  loggedOut(): void;
  /** Repaints the resource bars on the player's tokens after the setting changed. */
  refreshTokenResources(): void;
  /** Shows or hides chat messages after the chat filter changed. */
  chatFilterChanged(): void;
  /** The campaign's dice presets list (dice-presets/panel.ts), shown in the Dice roll presets section. */
  readonly presetPanel: { readonly element: HTMLElement };
  /** The Settings window opened or closed (the gear shows it pressed while it is open). */
  settingsOpenChanged(open: boolean): void;
}

const SHORTCUTS = [
  'Esc - Open or close Settings.',
  'C - Open the active character sheet.',
  'F - Toggle Quick Access.',
  'D - Open the active character\'s damage mitigation dialog.',
  'R - Activate the Distance ruler.',
  'Space - Center on character.',
  'P - Ping.',
  'L - Show or hide light buttons.',
  'Arrow keys - Move selected controlled tokens by half a tile.',
  'Ctrl+Z / Cmd+Z - Undo your latest drawing edit.',
  'Delete / Backspace - Delete selected owned drawings or measurements.',
];

/** Applies the device-local display and performance settings to the map. */
export function applyEffectSettings(view: MapView): void {
  view.setLowResourceMode(settings.lowResource);
  view.maxParticles = settings.effectiveMaxParticles;
  view.weatherEnabled = settings.showWeather;
  view.lightningEnabled = settings.lightningFlashes;
  view.simpleLighting = settings.simpleLighting;
  view.flickerEnabled = settings.lightFlicker;
  view.animatedTextures = settings.animatedTextures;
  view.invalidate();
}

const CHAT_FILTER_OPTIONS: ReadonlyArray<{ mode: ChatFilterMode; label: string }> = [
  { mode: 'all', label: 'See all' }, { mode: 'mine', label: 'See mine' }, { mode: 'none', label: 'See none' }];

type SectionId = 'audio' | 'display' | 'performance' | 'dice' | 'presets' | 'chat' | 'shortcuts';

/** The window's sections in navigation order: id, title and nav icon. */
const SECTIONS: ReadonlyArray<readonly [SectionId, string, string]> = [
  ['audio', 'Audio', 'audio'], ['display', 'Display', 'display'], ['performance', 'Performance', 'performance'],
  ['dice', 'Dice designs', 'dice'], ['presets', 'Dice roll presets', 'dicePresets'], ['chat', 'Chat', 'chat'], ['shortcuts', 'Shortcuts', 'keyboard']];

/** The last shown section (kept on the player account like the settings). */
const SECTION_KEY = 'dmmt.settingsSection';

function storedSection(): SectionId {
  let stored: string | null = null;
  try { stored = localStorage.getItem(SECTION_KEY); } catch { /* storage blocked: start at Display */ }
  return SECTIONS.some(([id]) => id === stored) ? stored as SectionId : 'display';
}

/**
 * The Settings window (gear at the bottom of the section rail, or Escape): a modal dialog with a navigation of sections on
 * the left and one section shown at a time (the last one is remembered): audio (dice volume always, the music and
 * ambience volumes while the host plays audio), display and performance settings of this device, dice designs, the
 * campaign's dice roll presets, the chat filter and the shortcut list. Every control
 * applies at once. The footer with Log out stays put while a section scrolls. Browsers allow sound only after a gesture,
 * so the first click or key press anywhere starts it.
 */
export class SettingsPanel {
  /** The window's content, built once and moved into a new dialog each time the window opens. */
  readonly element: HTMLElement;
  private dialog?: HTMLDialogElement;
  private section: SectionId = storedSection();
  private readonly navButtons = new Map<SectionId, HTMLButtonElement>();
  private readonly panes = new Map<SectionId, HTMLElement>();
  private audioAvailable = false;
  private soundBtn = el('button', { class: 'primary hidden' }, 'Click to enable sound');
  private soundToggle = el('input', { type: 'checkbox', checked: !settings.muted });
  private audioSection = el('div', { class: 'settings-pane-body' });
  private volumeBox = el('span', { class: 'volumes' });
  /** The controls of the host's music and ambience, shown while the host plays audio. */
  private readonly showDoors = el('input', { type: 'checkbox', checked: settings.showDoors });
  private readonly showWindows = el('input', { type: 'checkbox', checked: settings.showWindows });
  private readonly showLights = el('input', { type: 'checkbox', checked: settings.showLights });
  private streamBox = el('div', { class: 'settings-audio-stream' });
  private streamOffHint = el('p', { class: 'tool-hint' }, 'Music and ambience volumes appear here while the DM plays audio.');
  private diceVolume = el('input', { type: 'range', min: '0', max: '1', step: '0.05', value: String(settings.diceVolume), title: 'Dice volume' });
  private dice?: DiceSettings;
  private audioGesture = () => {
    if (this.audioAvailable && !settings.muted) { this.host.audio.enable(); this.updateSoundUi(); }
  };

  constructor(private readonly host: SettingsPanelHost) {
    this.element = this.build();
  }

  get isOpen(): boolean {
    return !!this.dialog;
  }

  /** Opens the window on the last shown section; does nothing while it is open. */
  open(): void {
    if (this.dialog) return;
    this.dialog = openDialog({ class: 'settings-window', ariaLabel: 'Settings', body: [this.element], restoreFocus: true,
      onClose: () => {
        this.dialog = undefined;
        this.dice?.setShown(false);
        this.host.settingsOpenChanged(false);
      } });
    this.render();
    this.navButtons.get(this.section)?.focus();
    this.host.settingsOpenChanged(true);
  }

  close(): void {
    closeDialog(this.dialog);
  }

  toggle(): void {
    if (this.dialog) this.close(); else this.open();
  }

  /** Shows the music and ambience controls in the Audio section while the host has audio enabled. */
  setAudioAvailable(available: boolean): void {
    this.audioAvailable = available;
    this.updateSoundUi();
  }

  /** Shows the Dice section's controls while the DM has physical dice on for the table. */
  setDiceTable(enabled: boolean): void {
    this.dice?.setTable(enabled);
  }

  dispose(): void {
    this.close();
    this.dice?.dispose();
    document.removeEventListener('pointerdown', this.audioGesture, true);
    document.removeEventListener('keydown', this.audioGesture, true);
  }

  private build(): HTMLElement {
    this.buildAudio();
    this.dice = new DiceSettings(this.host);
    const bodies: Record<SectionId, HTMLElement> = {
      audio: this.audioSection, display: this.displaySettings(), performance: this.performanceSettings(),
      dice: this.dice.element, presets: el('div', { class: 'settings-pane-body' }, this.host.presetPanel.element), chat: this.chatSettings(),
      shortcuts: el('div', { class: 'settings-pane-body' },
        el('ul', { class: 'shortcut-list' }, ...SHORTCUTS.map(line => el('li', {}, line)))),
    };
    const nav = el('nav', { class: 'settings-nav' });
    nav.setAttribute('role', 'tablist');
    nav.setAttribute('aria-label', 'Settings sections');
    nav.setAttribute('aria-orientation', 'vertical');
    nav.addEventListener('keydown', event => this.navKey(event));
    const main = el('div', { class: 'settings-main' }, nav);
    for (const [id, title, iconName] of SECTIONS) {
      const button = el('button', { type: 'button', id: `settings-tab-${id}` }, icon(iconName), title);
      button.setAttribute('role', 'tab');
      button.setAttribute('aria-controls', `settings-pane-${id}`);
      button.addEventListener('click', () => this.select(id));
      // The Dice designs section fills the window instead of scrolling: its dice editor scrolls its controls beside a fixed
      // preview. Dice roll presets too: its list scrolls below the search.
      const fill = id === 'dice' || id === 'presets';
      const pane = el('div', { class: `settings-pane hidden${fill ? ' settings-pane-fill' : ''}`, id: `settings-pane-${id}` },
        el('h4', { class: 'settings-pane-title' }, title), bodies[id]);
      pane.setAttribute('role', 'tabpanel');
      pane.setAttribute('aria-labelledby', button.id);
      this.navButtons.set(id, button);
      this.panes.set(id, pane);
      nav.append(button);
      main.append(pane);
    }
    const head = el('header', { class: 'settings-head' }, el('h3', {}, 'Settings'),
      el('span', { class: 'tool-hint settings-esc-hint' }, el('kbd', {}, 'Esc'), ' closes'), closeButton(() => this.close()));
    const foot = el('footer', { class: 'settings-foot' }, this.logoutButton(),
      el('p', { class: 'tool-hint' }, 'Changes apply at once and follow your player account to every device.'));
    this.updateSoundUi();
    this.render();
    return el('div', { class: 'settings-window-body' }, head, main, foot);
  }

  /** Shows section `id` and remembers it. */
  private select(id: SectionId): void {
    this.section = id;
    try { rememberSetting(SECTION_KEY, id); } catch { /* storage blocked: remembered for this page only */ }
    this.render();
    this.panes.get(this.section)!.scrollTop = 0;
  }

  private render(): void {
    const shown = this.section;
    for (const [section, button] of this.navButtons) {
      const selected = section === shown;
      button.setAttribute('aria-selected', String(selected));
      button.tabIndex = selected ? 0 : -1;
      this.panes.get(section)!.classList.toggle('hidden', !selected);
    }
    this.dice?.setShown(!!this.dialog && shown === 'dice');
  }

  /** Up and Down (Left and Right too) move between the listed sections, Home and End to the first and last. */
  private navKey(event: KeyboardEvent): void {
    const listed = SECTIONS.map(([id]) => id).filter(id => !this.navButtons.get(id)!.classList.contains('hidden'));
    const index = listed.indexOf(this.section);
    const key = keyOf(event);
    const next = key === 'ArrowDown' || key === 'ArrowRight' ? listed[(index + 1) % listed.length]
      : key === 'ArrowUp' || key === 'ArrowLeft' ? listed[(index - 1 + listed.length) % listed.length]
        : key === 'Home' ? listed[0] : key === 'End' ? listed.at(-1) : undefined;
    if (!next) return;
    event.preventDefault();
    this.select(next);
    this.navButtons.get(next)!.focus();
  }

  /** The chat filter: per message kind, see all, only the player's own, or none. Only this player's chat changes. */
  private chatSettings(): HTMLElement {
    const row = (kind: typeof CHAT_FILTER_KINDS[number]) => {
      const select = el('select', {},
        ...CHAT_FILTER_OPTIONS.filter(o => o.mode !== 'mine' || kind.mine).map(o => el('option', { value: o.mode }, o.label)));
      select.value = chatFilterMode(kind.key);
      select.setAttribute('aria-label', kind.label);
      select.addEventListener('change', () => {
        setChatFilterMode(kind.key, select.value as ChatFilterMode);
        this.host.chatFilterChanged();
      });
      return el('label', { class: 'setting-select', title: kind.title }, el('span', {}, kind.label), select);
    };
    const groups = [...new Set(CHAT_FILTER_KINDS.map(kind => kind.group))];
    return el('div', { class: 'settings-pane-body' },
      el('p', { class: 'tool-hint' }, 'Choose which messages your chat shows. Others still see everything. Hidden messages come back with their buttons when you show them again. Plain messages and whispers are always shown.'),
      ...groups.map(group => el('section', { class: 'chat-filter-group' }, el('h5', {}, group),
        el('div', { class: 'chat-filter-grid' }, ...CHAT_FILTER_KINDS.filter(kind => kind.group === group).map(row)))));
  }

  private buildAudio(): void {
    const audio = this.host.audio;
    const slider = (title: string, get: () => number, set: (v: number) => void) => {
      const s = el('input', { type: 'range', min: '0', max: '1', step: '0.05', value: String(get()), title });
      s.addEventListener('input', () => {
        set(Number(s.value));
        audio.volumesChanged();
      });
      return s;
    };
    const volume = slider('Master volume', () => settings.volume, (v) => (settings.volume = v));
    const musicVol = slider('Music volume', () => settings.musicVolume, (v) => (settings.musicVolume = v));
    const effectsVol = slider('Ambient volume', () => settings.effectsVolume, (v) => (settings.effectsVolume = v));
    for (const input of [volume, musicVol, effectsVol, this.diceVolume]) input.setAttribute('aria-label', input.title);
    this.diceVolume.addEventListener('input', () => { settings.diceVolume = Number(this.diceVolume.value); });
    this.volumeBox.replaceChildren(
      el('label', { class: 'vol' }, 'Master volume', volume),
      el('label', { class: 'vol' }, 'Music volume', musicVol),
      el('label', { class: 'vol' }, 'Ambient volume', effectsVol),
    );
    this.soundBtn.addEventListener('click', () => {
      markAudioGesture();
      audio.enable();
      this.updateSoundUi();
    });
    this.soundToggle.addEventListener('change', () => {
      settings.muted = !this.soundToggle.checked;
      markAudioGesture();
      audio.volumesChanged();
      this.updateSoundUi();
    });
    audio.onStateChange = () => this.updateSoundUi();
    document.addEventListener('pointerdown', this.audioGesture, { capture: true });
    document.addEventListener('keydown', this.audioGesture, { capture: true });
    this.updateSoundUi();
    this.streamBox.append(this.volumeBox, el('p', { class: 'tool-hint' }, 'Your volume is independent of the DM.'));
    this.audioSection.append(
      el('label', { class: 'setting-check', title: 'Turn off to stop all music, effects and dice sounds and free audio resources.' },
        this.soundToggle, ' Enable sound'),
      this.soundBtn,
      el('label', { class: 'vol' }, 'Dice volume', this.diceVolume),
      el('p', { class: 'tool-hint' }, 'The sound of the dice hitting the table and each other, also with 3D dice off.'),
      this.streamBox, this.streamOffHint);
  }

  private displaySettings(): HTMLElement {
    const smooth = el('input', { type: 'checkbox', checked: settings.smoothTokens });
    smooth.addEventListener('change', () => {
      settings.smoothTokens = smooth.checked;
      this.host.view.smoothMovement = smooth.checked;
      this.host.view.invalidate();
    });
    const moveLine = el('input', { type: 'checkbox', checked: settings.moveLine });
    moveLine.addEventListener('change', () => {
      settings.moveLine = moveLine.checked;
      this.host.view.showMoveLine = moveLine.checked;
      this.host.view.invalidate();
    });
    const resources = el('input', { type: 'checkbox', checked: settings.tokenResources });
    resources.addEventListener('change', () => {
      settings.tokenResources = resources.checked;
      this.host.refreshTokenResources();
    });
    const mapButton = (box: HTMLInputElement, set: (on: boolean) => void) => box.addEventListener('change', () => {
      set(box.checked);
      this.host.view.invalidate();
    });
    mapButton(this.showDoors, on => { settings.showDoors = this.host.view.showDoors = on; });
    mapButton(this.showWindows, on => { settings.showWindows = this.host.view.showWindows = on; });
    mapButton(this.showLights, on => { settings.showLights = this.host.view.showLights = on; });
    const uiSize = el('select', {}, ...UI_SIZE_CHOICES.map(factor =>
      el('option', { value: String(factor) }, factor === 1 ? '100% (fit to screen)' : `${Math.round(factor * 100)}%`)));
    uiSize.value = String(uiSizeFactor());
    uiSize.setAttribute('aria-label', 'UI size');
    uiSize.addEventListener('change', () => {
      setUiSizeFactor(Number(uiSize.value));
      applyUiScale();
    });
    return el('div', { class: 'settings-pane-body' },
      el('label', { class: 'setting-select', title: 'Panels, chat and text grow with your screen so every player sees the same layout. Change this to make them larger or smaller than that on this and your other devices.' },
        el('span', {}, 'UI size'), uiSize),
      el('label', { class: 'setting-check', title: 'Glide moving tokens between updates. Turn off on slow devices to redraw less.' },
        smooth, ' Smooth token movement'),
      el('label', { class: 'setting-check', title: 'While dragging your token, show a dashed line from its start with the distance in tiles and Daggerheart range.' },
        moveLine, ' Show movement distance line'),
      el('label', { class: 'setting-check', title: 'Show HP, Stress, Armor and Hope on your own tokens, like the DM sees them.' },
        resources, ' Show resources on my tokens'),
      el('label', { class: 'setting-check', title: 'Show the door buttons on the map. Click one to open or close the door.' },
        this.showDoors, ' Show doors'),
      el('label', { class: 'setting-check', title: 'Show the window buttons on the map. Click one to open or close the window.' },
        this.showWindows, ' Show windows'),
      el('label', { class: 'setting-check', title: 'Show the light buttons on the map. Click one to turn the light on or off. L toggles this.' },
        this.showLights, ' Show lights'));
  }

  /** Re-reads the map button settings after a shortcut changed them. */
  syncMapButtons(): void {
    this.showDoors.checked = settings.showDoors;
    this.showWindows.checked = settings.showWindows;
    this.showLights.checked = settings.showLights;
  }

  private performanceSettings(): HTMLElement {
    const perfToggle = (label: string, title: string, get: () => boolean, set: (on: boolean) => void) => {
      const box = el('input', { type: 'checkbox', checked: get() });
      box.addEventListener('change', () => {
        set(box.checked);
        applyEffectSettings(this.host.view);
      });
      return el('label', { class: 'setting-check', title }, box, ` ${label}`);
    };
    return el('div', { class: 'settings-pane-body' },
      perfToggle('Low-resource mode', 'Reduce map rendering quality and effect animation rate on this device only.',
        () => settings.lowResource, (on) => (settings.lowResource = on)),
      perfToggle('Show weather', 'Turn off to hide rain, snow, fog and other weather on your screen only.',
        () => settings.showWeather, (on) => (settings.showWeather = on)),
      perfToggle('Reduce weather particles', 'Draw at most 300 weather particles instead of the full amount.',
        () => settings.reduceParticles, (on) => (settings.reduceParticles = on)),
      perfToggle('Lightning flashes', 'Turn off to skip the lightning flashes of thunderstorms.',
        () => settings.lightningFlashes, (on) => (settings.lightningFlashes = on)),
      perfToggle('Light flicker', 'Turn off to keep torches and other flickering lights steady.',
        () => settings.lightFlicker, (on) => (settings.lightFlicker = on)),
      perfToggle('Simplified lighting', 'Draw light-emitting effects without soft glow edges. Much cheaper on slow devices.',
        () => settings.simpleLighting, (on) => (settings.simpleLighting = on)),
      perfToggle('Animated effect textures', 'Turn off to freeze scrolling and pulsing effect textures (fire, water, smoke).',
        () => settings.animatedTextures, (on) => (settings.animatedTextures = on)));
  }

  private logoutButton(): HTMLButtonElement {
    const out = el('button', { type: 'button', class: 'logout' }, icon('logout'), 'Log out');
    out.addEventListener('click', async () => {
      if (!await this.host.confirmLeave()) return;
      out.disabled = true;
      try {
        await logout();
        this.host.loggedOut();
      } catch (error) {
        this.host.toast(`Logout failed: ${(error as Error).message}`);
        out.disabled = false;
      }
    });
    return out;
  }

  private updateSoundUi(): void {
    const needsClick = this.audioAvailable && !settings.muted && !this.host.audio.running;
    this.streamBox.classList.toggle('hidden', !this.audioAvailable);
    this.streamOffHint.classList.toggle('hidden', this.audioAvailable);
    this.soundBtn.classList.toggle('hidden', !needsClick);
    this.volumeBox.classList.toggle('disabled', settings.muted);
    for (const input of this.volumeBox.querySelectorAll('input')) input.disabled = settings.muted;
    this.diceVolume.disabled = settings.muted;
    this.soundToggle.checked = !settings.muted;
  }
}
