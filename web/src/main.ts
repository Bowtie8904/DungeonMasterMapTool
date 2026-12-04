import './style.css';
import './daggerheart/sheet.css';
import { App } from './app/app';
import { showLogin } from './login';
import { startSheet } from './sheet';
import { startToolPopout } from './compendium-popout';
import { startDmCompendium } from './dm-compendium';
import { startDmChat } from './dm-chat';
import { startSession } from './core/session';

const root = document.getElementById('app')!;
const sheetMatch = /^\/sheet\/([^/]+)\/?$/.exec(location.pathname);
const params = new URLSearchParams(location.search);
const popout = params.get('popout');

function startMain(): void {
  const app = new App(root, () => void showLogin(root, startMain));
  app.start();
}

if (params.get('dm-compendium') === '1') {
  startDmCompendium(root);
} else if (params.get('dm-chat') === '1') {
  startDmChat(root);
} else if (popout === 'note' || popout === 'compendium') {
  startToolPopout(root, popout, params.get('path') ?? '');
} else if (sheetMatch) {
  if (params.get('dm-sheet') === '1') {
    startSession({ dmSheetToken: location.hash.slice(1) });
    history.replaceState(null, '', location.pathname + location.search);
  }
  void startSheet(root, decodeURIComponent(sheetMatch[1]));
} else {
  // The session cookie is HttpOnly: try the socket first, the login screen appears when it is refused.
  startMain();
}
