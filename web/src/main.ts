import './styles/index.css';
import { installActionLog, installClientLog } from './client-log';
import { installClientTimings } from './client-timings';
import { hostFetch } from './api';
import { loadAccountSettings } from './account-settings';
import { startSession } from './core/session';
import { applyUiScale, installUiScale } from './ui-scale';

// Each page loads only its own code (a dynamic import per page), so a small DM window such as Dice presets does not
// download and compile the whole map app first.

const root = document.getElementById('app')!;
const sheetMatch = /^\/sheet\/([^/]+)\/?$/.exec(location.pathname);
const params = new URLSearchParams(location.search);
const popout = params.get('popout');

const pageName = params.get('dm-compendium') === '1' ? 'DM compendium' : params.get('dm-chat') === '1' ? 'DM chat'
  : params.get('dm-party') === '1' ? 'DM party inventory' : params.get('dm-presets') === '1' ? 'DM dice presets'
  : params.get('dm-damage') === '1' ? 'DM apply damage'
  : popout ? `${popout} pop-out` : sheetMatch ? (params.get('dm-sheet') === '1' ? 'DM sheet' : 'sheet') : 'map';
installClientLog(pageName);
installClientTimings(pageName, body => void hostFetch('/api/client-timings', {
  method: 'POST', headers: { 'Content-Type': 'application/json' }, body, keepalive: true,
}).catch(() => undefined));
// Before the first layout; applied again once the account's settings (the player's UI size) are in local storage.
installUiScale();
installActionLog(pageName);

/** Starts the map page once the player's account settings are in local storage (a new session URL starts empty). */
function startMain(): void {
  void Promise.all([import('./app/app'), import('./login'), loadAccountSettings()]).then(([{ App }, { showLogin }]) => {
    applyUiScale();
    const app = new App(root, () => void showLogin(root, startMain));
    app.start();
  });
}

if (params.get('dm-compendium') === '1') {
  void import('./dm-compendium').then(page => page.startDmCompendium(root));
} else if (params.get('dm-chat') === '1') {
  void import('./dm-chat').then(page => page.startDmChat(root));
} else if (params.get('dm-party') === '1') {
  void import('./dm-party').then(page => page.startDmParty(root));
} else if (params.get('dm-presets') === '1') {
  void import('./dm-presets').then(page => page.startDmPresets(root));
} else if (params.get('dm-damage') === '1') {
  void import('./dm-damage').then(page => page.startDmDamage(root));
} else if (popout === 'note' || popout === 'compendium') {
  void import('./compendium-popout').then(page => page.startToolPopout(root, popout, params.get('path') ?? ''));
} else if (sheetMatch) {
  const dmSheet = params.get('dm-sheet') === '1';
  if (dmSheet) {
    startSession({ dmSheetToken: location.hash.slice(1) });
    history.replaceState(null, '', location.pathname + location.search);
  }
  void Promise.all([import('./sheet'), dmSheet ? undefined : loadAccountSettings()]).then(([{ startSheet }]) => {
    applyUiScale();
    startSheet(root, decodeURIComponent(sheetMatch[1]));
  });
} else {
  // The session cookie is HttpOnly: try the socket first, the login screen appears when it is refused.
  startMain();
}
