// The DM app's party inventory window: `/?dm-party=1#<token>` in a JavaFX WebView, with the DM chat token as bearer. The
// DM edits everything silently and offers entries for transfer; there is no socket, the page polls for changes.
import { hostFetch } from './api';
import { el, loadingNote } from './core/dom';
import { startSession } from './core/session';
import { PartyModel } from './daggerheart/party/model';
import { renderPartyView } from './daggerheart/party/view';
import { installHostTexts, retryTexts, sharedText } from './daggerheart/text-catalog';
import { backoffDelay } from './net';
import { postPartyCard } from './shared-cards';

/** How often the DM page asks the host for a newer party inventory. */
export const DM_PARTY_POLL_MS = 2000;

/** Entry for `/?dm-party=1#<token>`: reads and strips the token, loads the texts and the party inventory, then polls. */
export function startDmParty(root: HTMLElement): void {
  const token = location.hash.slice(1);
  history.replaceState(null, '', location.pathname + location.search);
  startSession({ dmSheetToken: token });
  const toast = el('div', { class: 'toast hidden', role: 'status' });
  let hide: ReturnType<typeof setTimeout> | undefined;
  const report = (text: string) => {
    toast.textContent = text;
    toast.classList.remove('hidden');
    clearTimeout(hide);
    hide = setTimeout(() => toast.classList.add('hidden'), 4000);
  };
  root.replaceChildren(loadingNote('', { centered: true }), toast);
  void retryTexts(() => installHostTexts(path => hostFetch(path)), error => report(error.message), backoffDelay).then(async () => {
    document.title = sharedText('party.title');
    const model = new PartyModel(report);
    const view = renderPartyView(model, {
      dm: true,
      rootClass: 'dh-popout',
      share: (entry, offerQuantity) => {
        void model.flush().then(() => postPartyCard(entry, undefined, offerQuantity)).catch((error: Error) => report(error.message));
      },
    });
    root.replaceChildren(view, toast);
    // The JavaFX window saves pending edits before it closes.
    window.dmmtFlushSheet = () => model.flush();
    await model.load().catch((error: Error) => report(error.message));
    const timer = setInterval(() => { void model.poll().catch(() => {}); }, DM_PARTY_POLL_MS);
    window.addEventListener('pagehide', () => {
      clearInterval(timer);
      void model.flush().catch(() => {});
    }, { once: true });
  }, (error: Error) => root.replaceChildren(el('p', { class: 'error', role: 'alert' }, error.message)));
}
