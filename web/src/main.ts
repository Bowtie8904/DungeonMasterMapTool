import './styles/index.css';
import { App } from './app/app';
import { showLogin } from './login';
import { startSheet } from './sheet';
import { startToolPopout } from './compendium-popout';
import { startDmCompendium } from './dm-compendium';
import { startDmChat } from './dm-chat';
import { startDmParty } from './dm-party';
import { startDmPresets } from './dm-presets';
import { startDmDamage } from './dm-damage';
import { startSession } from './core/session';
import { installActionLog, installClientLog } from './client-log';
import { loadAccountSettings } from './account-settings';
import { applyUiScale, installUiScale } from './ui-scale';

const root = document.getElementById('app')!;
const sheetMatch = /^\/sheet\/([^/]+)\/?$/.exec(location.pathname);
const params = new URLSearchParams(location.search);
const popout = params.get('popout');

const pageName = params.get('dm-compendium') === '1' ? 'DM compendium' : params.get('dm-chat') === '1' ? 'DM chat'
  : params.get('dm-party') === '1' ? 'DM party inventory' : params.get('dm-presets') === '1' ? 'DM dice presets'
  : params.get('dm-damage') === '1' ? 'DM apply damage'
  : popout ? `${popout} pop-out` : sheetMatch ? (params.get('dm-sheet') === '1' ? 'DM sheet' : 'sheet') : 'map';
installClientLog(pageName);
// Before the first layout; applied again once the account's settings (the player's UI size) are in local storage.
installUiScale();
installActionLog(pageName);

/** Starts the map page once the player's account settings are in local storage (a new session URL starts empty). */
function startMain(): void {
  void loadAccountSettings().then(() => {
    applyUiScale();
    const app = new App(root, () => void showLogin(root, startMain));
    app.start();
  });
}

if (params.get('dm-compendium') === '1') {
  startDmCompendium(root);
} else if (params.get('dm-chat') === '1') {
  startDmChat(root);
} else if (params.get('dm-party') === '1') {
  startDmParty(root);
} else if (params.get('dm-presets') === '1') {
  startDmPresets(root);
} else if (params.get('dm-damage') === '1') {
  startDmDamage(root);
} else if (popout === 'note' || popout === 'compendium') {
  startToolPopout(root, popout, params.get('path') ?? '');
} else if (sheetMatch) {
  if (params.get('dm-sheet') === '1') {
    startSession({ dmSheetToken: location.hash.slice(1) });
    history.replaceState(null, '', location.pathname + location.search);
  }
  const accountSettings = params.get('dm-sheet') === '1' ? Promise.resolve() : loadAccountSettings();
  void accountSettings.then(() => {
    applyUiScale();
    startSheet(root, decodeURIComponent(sheetMatch[1]));
  });
} else {
  // The session cookie is HttpOnly: try the socket first, the login screen appears when it is refused.
  startMain();
}
