import { el } from './core/dom';

const paths: Record<string, string> = {
  add: 'M12 5v14M5 12h14',
  subtract: 'M5 12h14',
  navigate: 'M5 3 19 12 12 13 9 20Z',
  ping: 'M12 2v5M12 17v5M2 12h5M17 12h5M19 12a7 7 0 1 1-14 0 7 7 0 0 1 14 0ZM14 12a2 2 0 1 1-4 0 2 2 0 0 1 4 0Z',
  draw: 'm10 14 9-11 3 3-11 9M10 14c-6-2-3 6-8 6 6 3 11-2 8-6Z',
  pen: 'm4 15 12-12 5 5L9 20l-6 1ZM14 5l5 5M4 15l5 5',
  copy: 'M9 9h11v11H9ZM5 15H4V4h11v1',
  line: 'M4 20 20 4M3 18l3 3M18 3l3 3',
  circle: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Z',
  rect: 'M4 4h16v16H4Z',
  measure: 'm3 16 13-13 5 5L8 21ZM12 7l2 2M8 11l2 2M4 15l2 2',
  radius: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0ZM12 12h9M12 10v4',
  cone: 'M3 12 20 3a19 19 0 0 1 0 18Z',
  chat: 'M4 4h16v12H9l-5 5ZM8 8h8M8 12h5',
  cards: 'M3 4h7v16H3ZM14 4h7v16h-7Z',
  list: 'M3 5h2M8 5h13M3 12h2M8 12h13M3 19h2M8 19h13',
  transfer: 'M4 8h15m-4-4 4 4-4 4M20 16H5m4-4-4 4 4 4',
  grab: 'M8 13V6a2 2 0 0 1 4 0v5-2a2 2 0 0 1 4 0v3a2 2 0 0 1 4 0v4c0 4-2 6-6 6h-1c-2 0-3-1-4-2l-5-6a2 2 0 0 1 3-2l2 2',
  chest: 'M3 10h18v10H3ZM3 10V8a4 4 0 0 1 4-4h10a4 4 0 0 1 4 4v2M10 10v4h4v-4',
  take: 'M21.5 7a3.5 3.5 0 1 1-7 0 3.5 3.5 0 0 1 7 0ZM12.5 20v-2a5.5 5.5 0 0 1 11 0v2M1 12h8m-3-3 3 3-3 3',
  actors: 'M14 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0ZM3 21v-3a7 7 0 0 1 14 0v3M17 4a4 4 0 0 1 0 8M20 21v-4',
  notes: 'M5 3h10l4 4v14H5ZM14 3v5h5M8 12h8M8 16h8',
  settings: 'M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2ZM15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0Z',
  close: 'M6 6l12 12M18 6 6 18',
  audio: 'M4 9h4l5-4v14l-5-4H4ZM16 9a4 4 0 0 1 0 6M18.5 6.5a8 8 0 0 1 0 11',
  display: 'M3 5h18v12H3ZM8 21h8M12 17v4',
  performance: 'M12 13l4-4M3 17a9 9 0 1 1 18 0',
  dice: 'M12 2 21 7v10l-9 5-9-5V7ZM12 2v20M3 7l9 5 9-5',
  dicePresets: 'M6 3h12a3 3 0 0 1 3 3v12a3 3 0 0 1-3 3H6a3 3 0 0 1-3-3V6a3 3 0 0 1 3-3ZM9.4 8.5a.9.9 0 1 1-1.8 0 .9.9 0 0 1 1.8 0ZM16.4 8.5a.9.9 0 1 1-1.8 0 .9.9 0 0 1 1.8 0ZM12.9 12a.9.9 0 1 1-1.8 0 .9.9 0 0 1 1.8 0ZM9.4 15.5a.9.9 0 1 1-1.8 0 .9.9 0 0 1 1.8 0ZM16.4 15.5a.9.9 0 1 1-1.8 0 .9.9 0 0 1 1.8 0Z',
  /** The Dice presets sidebar section (same die as `dicePresets`). */
  presets: 'M6 3h12a3 3 0 0 1 3 3v12a3 3 0 0 1-3 3H6a3 3 0 0 1-3-3V6a3 3 0 0 1 3-3ZM9.4 8.5a.9.9 0 1 1-1.8 0 .9.9 0 0 1 1.8 0ZM16.4 8.5a.9.9 0 1 1-1.8 0 .9.9 0 0 1 1.8 0ZM12.9 12a.9.9 0 1 1-1.8 0 .9.9 0 0 1 1.8 0ZM9.4 15.5a.9.9 0 1 1-1.8 0 .9.9 0 0 1 1.8 0ZM16.4 15.5a.9.9 0 1 1-1.8 0 .9.9 0 0 1 1.8 0Z',
  keyboard: 'M3 6h18v12H3ZM7 10h1M11 10h1M15 10h2M7 14h10',
  logout: 'M14 4h5v16h-5M10 8l-4 4 4 4M6 12h10',
  minimise: 'M6 12h12',
  popOut: 'M14 4h6v6M20 4l-8 8M18 14v5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1h5',
  search: 'M11 18a7 7 0 1 1 0-14 7 7 0 0 1 0 14ZM16 16l4.5 4.5',
  newNote: 'M6 3h8l5 5v13H6ZM14 3v5h5M12.5 11v6M9.5 14h6',
  newFolder: 'M3 6a2 2 0 0 1 2-2h5l2 2h7a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2ZM12 10v6M9 13h6',
  more: 'M5 12h.01M12 12h.01M19 12h.01',
  group: 'M14 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0ZM3 21v-3a7 7 0 0 1 14 0v3M17 4a4 4 0 0 1 0 8M20 21v-4',
  sheet: 'M6 3h9l3 3v15H6zM9 10h6M9 14h6M9 18h4',
  compendium: 'M4 5a2 2 0 0 1 2-2h13v15H6a2 2 0 0 0-2 2zM4 20a2 2 0 0 0 2 2h13M9 7h6',
  files: 'M3 6a2 2 0 0 1 2-2h5l2 2h7a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2ZM7 17l3-4 2 2 2-3 3 5',
  delete: 'M3 6h18M9 6V3h6v3M6 6v15h12V6M10 10v7M14 10v7',
  unequip: 'M12 3v10m0 0-4-4m4 4 4-4M4 15v4a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-4',
  eyeOff: 'M3 3l18 18M10.6 6.2A9.8 9.8 0 0 1 12 6c6 0 9.5 6 9.5 6a17 17 0 0 1-2.4 3.1M6.6 6.7C3.9 8.4 2.5 12 2.5 12S6 18 12 18c1.9 0 3.5-.6 4.9-1.4M9.9 9.9a3 3 0 0 0 4.2 4.2',
  shield: 'M12 3 4 6v6c0 5 3.5 8 8 9 4.5-1 8-4 8-9V6ZM9 12h6',
  star: 'm12 3 2.8 5.7 6.2.9-4.5 4.4 1.1 6.2L12 17.3l-5.6 2.9 1.1-6.2L3 9.6l6.2-.9Z',
};

/** The 24x24 stroke icon `icon` as an SVG element, hidden from assistive technology (its control carries the name). */
export function icon(icon: string): SVGSVGElement {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  path.setAttribute('d', paths[icon] ?? paths.navigate);
  svg.append(path);
  return svg;
}

export function iconButton(name: string, label: string, action: () => void): HTMLButtonElement {
  const button = el('button', { class: 'icon-button', type: 'button', title: label });
  button.setAttribute('aria-label', label);
  button.append(icon(name));
  button.addEventListener('click', action);
  return button;
}

/** The close (X) button of windows, the sidebar, Quick Access and the Character Mancer: one icon, class and name everywhere. */
export function closeButton(action: () => void): HTMLButtonElement {
  const button = iconButton('close', 'Close', action);
  button.classList.add('close-button');
  return button;
}

/** A window title bar's minimise button: the same icon and name on every floating window. */
export function minimiseButton(action: () => void, label = 'Minimise'): HTMLButtonElement {
  const button = iconButton('minimise', label, action);
  button.classList.add('close-button');
  return button;
}

/** A window title bar's pop-out button: the same icon and name on every floating window that can pop out. */
export function popOutButton(action: () => void): HTMLButtonElement {
  const button = iconButton('popOut', 'Pop out to a new browser window', action);
  button.classList.add('close-button');
  return button;
}
