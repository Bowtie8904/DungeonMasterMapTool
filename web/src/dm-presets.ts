// The DM app's dice presets flyout: `/?dm-presets=1#<token>` in a JavaFX WebView, with the DM chat token as bearer. The DM
// sees, edits and deletes every preset; Roll asks the DM app (`window.dmPresetsHost.roll`), which rolls it as the DM with
// the chat's secret-roll toggle. There is no socket: the page polls the list.
import { hostFetch } from './api';
import { el, loadingNote } from './core/dom';
import { startSession } from './core/session';
import { installHostTexts, retryTexts } from './daggerheart/text-catalog';
import { PresetPanel } from './dice-presets/panel';
import { DicePresetStore, presetsApi } from './dice-presets/store';
import { backoffDelay } from './net';

/** How often the DM page asks the host for the presets. */
export const DM_PRESETS_POLL_MS = 2000;

/** The bridge the DM app injects as `window.dmPresetsHost` (JavaFX `JSObject.setMember`). */
interface DmPresetsHost { roll?(command: string): string | null | undefined }

/** Entry for `/?dm-presets=1#<token>`: reads and strips the token, loads the texts and the presets, then polls. */
export function startDmPresets(root: HTMLElement): void {
  const token = location.hash.slice(1);
  history.replaceState(null, '', location.pathname + location.search);
  startSession({ dmSheetToken: token });
  document.title = 'Dice presets';
  const toast = el('div', { class: 'toast hidden', role: 'status' });
  let hide: ReturnType<typeof setTimeout> | undefined;
  const report = (text: string) => {
    toast.textContent = text;
    toast.classList.remove('hidden');
    clearTimeout(hide);
    hide = setTimeout(() => toast.classList.add('hidden'), 4000);
  };
  root.replaceChildren(loadingNote('', { centered: true }), toast);
  void retryTexts(() => installHostTexts(path => hostFetch(path)), error => report(error.message), backoffDelay).then(() => {
    const store = new DicePresetStore();
    const bridge = () => (window as unknown as { dmPresetsHost?: DmPresetsHost }).dmPresetsHost;
    const panel = new PresetPanel({
      viewer: () => 'dm', store, report,
      roll: preset => {
        const host = bridge();
        if (!host?.roll) { report(`Type /${preset.command} in the DM chat to roll it.`); return; }
        const error = host.roll(preset.command);
        if (error) report(String(error));
      },
    });
    root.replaceChildren(el('div', { class: 'dm-presets-page' }, panel.element), toast);
    const load = () => presetsApi.list().then(list => store.accept(list));
    void load().catch((error: Error) => report(error.message));
    const timer = setInterval(() => { void load().catch(() => {}); }, DM_PRESETS_POLL_MS);
    window.addEventListener('pagehide', () => clearInterval(timer), { once: true });
  }, (error: Error) => root.replaceChildren(el('p', { class: 'error', role: 'alert' }, error.message)));
}
