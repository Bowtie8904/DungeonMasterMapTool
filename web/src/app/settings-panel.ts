import { logout } from '../api';
import type { OnlineAudio } from '../audio';
import { CHAT_FILTER_KINDS, chatFilterMode, setChatFilterMode, type ChatFilterMode } from '../chat-filter';
import { el } from '../core/dom';
import type { MapView } from '../map/map-view';
import { markAudioGesture, settings } from '../settings';
import { DiceSettings, type DiceSettingsHost } from './dice-settings';

/** What the Settings section needs from the App shell. */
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
}

const SHORTCUTS = [
  'C - Open the active character sheet.',
  'F - Toggle Quick Access.',
  'D - Open the active character\'s damage mitigation dialog.',
  'R - Activate the Distance ruler.',
  'Space - Center on character.',
  'P - Ping.',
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

/** A collapsible settings group, collapsed until the player opens it. */
function settingsFold(title: string, ...content: Array<Node | string>): HTMLDetailsElement {
  return el('details', { class: 'settings-group settings-fold' }, el('summary', {}, title),
    el('div', { class: 'settings-fold-body' }, ...content));
}

const CHAT_FILTER_OPTIONS: ReadonlyArray<{ mode: ChatFilterMode; label: string }> = [
  { mode: 'all', label: 'See all' }, { mode: 'mine', label: 'See mine' }, { mode: 'none', label: 'See none' }];

/**
 * The Settings section of the sidebar, in collapsible groups (collapsed by default): the shortcut list, audio (shown while
 * the host plays audio), display and performance settings of this device, dice, the chat filter, and Log out. Browsers allow sound only after a gesture, so the first click or
 * key press anywhere starts it.
 */
export class SettingsPanel {
  readonly element: HTMLElement;
  private audioAvailable = false;
  private soundBtn = el('button', { class: 'primary hidden' }, 'Click to enable sound');
  private soundToggle = el('input', { type: 'checkbox', checked: !settings.muted });
  private audioSection = settingsFold('Audio');
  private volumeBox = el('span', { class: 'volumes' });
  private dice?: DiceSettings;
  private audioGesture = () => {
    if (this.audioAvailable && !settings.muted) { this.host.audio.enable(); this.updateSoundUi(); }
  };

  constructor(private readonly host: SettingsPanelHost) {
    this.element = this.build();
  }

  /** Shows the audio controls while the host has audio enabled. */
  setAudioAvailable(available: boolean): void {
    this.audioAvailable = available;
    this.updateSoundUi();
  }

  /** Shows the Dice group's controls while the DM has physical dice on for the table. */
  setDiceTable(enabled: boolean): void {
    this.dice?.setTable(enabled);
  }

  dispose(): void {
    this.dice?.dispose();
    document.removeEventListener('pointerdown', this.audioGesture, true);
    document.removeEventListener('keydown', this.audioGesture, true);
  }

  private build(): HTMLElement {
    const shortcuts = settingsFold('Shortcuts', el('ul', { class: 'shortcut-list' }, ...SHORTCUTS.map(line => el('li', {}, line))));
    this.buildAudio();
    this.dice = new DiceSettings(this.host);
    return el('div', { class: 'settings-section' }, shortcuts, this.audioSection, this.displaySettings(),
      this.performanceSettings(), this.dice.element, this.chatSettings(), this.logoutButton());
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
    return settingsFold('Chat',
      el('p', { class: 'tool-hint' }, 'Choose which messages your chat shows. Others still see everything. Hidden messages come back with their buttons when you show them again. Plain messages and whispers are always shown.'),
      ...CHAT_FILTER_KINDS.map(row));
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
    for (const input of [volume, musicVol, effectsVol]) input.setAttribute('aria-label', input.title);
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
    this.audioSection.lastElementChild!.append(
      el('label', { class: 'setting-check', title: 'Turn off to stop all music and effects and free audio resources.' },
        this.soundToggle, ' Enable sound'),
      this.soundBtn, this.volumeBox,
      el('p', { class: 'tool-hint' }, 'Your volume is independent of the DM.'));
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
    return settingsFold('Display',
      el('label', { class: 'setting-check', title: 'Glide moving tokens between updates. Turn off on slow devices to redraw less.' },
        smooth, ' Smooth token movement'),
      el('label', { class: 'setting-check', title: 'While dragging your token, show a dashed line from its start with the distance in tiles and Daggerheart range.' },
        moveLine, ' Show movement distance line'),
      el('label', { class: 'setting-check', title: 'Show HP, Stress, Armor and Hope on your own tokens, like the DM sees them.' },
        resources, ' Show resources on my tokens'));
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
    return settingsFold('Performance',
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
    const out = el('button', { class: 'icon logout' }, 'Log out');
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
    this.audioSection.classList.toggle('hidden', !this.audioAvailable);
    this.soundBtn.classList.toggle('hidden', !needsClick);
    this.volumeBox.classList.toggle('disabled', settings.muted);
    for (const input of this.volumeBox.querySelectorAll('input')) input.disabled = settings.muted;
    this.soundToggle.checked = !settings.muted;
  }
}
