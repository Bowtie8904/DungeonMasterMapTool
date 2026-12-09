// Command suggestions for the chat composer: while the text is a `/` and part of a command (no space yet), a list above
// the input shows the matching commands (built-ins and dice presets). Arrow keys move, Tab or Enter completes the chosen
// one (Enter only while the text is not already a whole command, so `/coin` + Enter still sends), Escape hides it.
import { el } from '../core/dom';
import { isKey } from '../keys';

export interface CommandSuggestion {
  /** Without the slash. */
  command: string;
  /** Right-hand note: the preset's name and owner, or "built-in". */
  note: string;
  /** How it is typed, shown under it (`/forage [terrain=forest]`). */
  usage?: string;
}

const MAX_SHOWN = 8;

export function attachCommandSuggestions(input: HTMLInputElement, container: HTMLElement,
                                         commands: () => CommandSuggestion[]): void {
  const list = el('div', { class: 'command-suggestions hidden', role: 'listbox' });
  list.setAttribute('aria-label', 'Commands');
  container.append(list);
  let shown: CommandSuggestion[] = [];
  let selected = 0;
  let dismissed = '';

  const matches = (): CommandSuggestion[] => {
    const typed = /^\/([^\s]*)$/.exec(input.value);
    if (!typed || input.value === dismissed) return [];
    const prefix = typed[1].toLowerCase();
    return commands().filter(c => c.command.startsWith(prefix)).sort((a, b) => a.command.localeCompare(b.command)).slice(0, MAX_SHOWN);
  };
  const render = () => {
    shown = matches();
    selected = Math.min(selected, Math.max(0, shown.length - 1));
    list.classList.toggle('hidden', !shown.length);
    list.replaceChildren(...shown.map((suggestion, index) => {
      const item = el('div', { class: `command-suggestion${index === selected ? ' selected' : ''}`, role: 'option' },
        el('span', { class: 'command-name' }, `/${suggestion.command}`), el('span', { class: 'command-note' }, suggestion.note),
        ...suggestion.usage ? [el('span', { class: 'command-usage' }, suggestion.usage)] : []);
      item.setAttribute('aria-selected', String(index === selected));
      // Mouse down (not click) so the input keeps focus.
      item.addEventListener('mousedown', event => { event.preventDefault(); complete(index); });
      return item;
    }));
  };
  const complete = (index: number) => {
    const suggestion = shown[index];
    if (!suggestion) return;
    input.value = `/${suggestion.command} `;
    input.dispatchEvent(new Event('input'));
    input.focus();
  };
  input.addEventListener('input', () => { selected = 0; render(); });
  input.addEventListener('blur', () => list.classList.add('hidden'));
  input.addEventListener('focus', render);
  // Captured on the container, so a completing Enter never reaches the composer's own Enter (which sends).
  // The composer clears the text itself after sending (no input event): the list follows on key up.
  input.addEventListener('keyup', render);
  container.addEventListener('keydown', event => {
    if (event.target !== input || list.classList.contains('hidden') || !shown.length) return;
    const key = event as KeyboardEvent;
    // Enter on a whole command sends it: the list closes (the DM chat clears the text only once the host answered).
    if (isKey(key, 'Enter') && shown.some(s => `/${s.command}` === input.value.toLowerCase())) {
      dismissed = input.value;
      list.classList.add('hidden');
      return;
    }
    if (isKey(key, 'ArrowDown') || isKey(key, 'ArrowUp')) {
      selected = (selected + (isKey(key, 'ArrowDown') ? 1 : shown.length - 1)) % shown.length;
      render();
    } else if (isKey(key, 'Tab') || isKey(key, 'Enter') && !shown.some(s => `/${s.command}` === input.value.toLowerCase())) {
      complete(selected);
    } else if (isKey(key, 'Escape')) {
      dismissed = input.value;
      list.classList.add('hidden');
    } else return;
    event.preventDefault();
    event.stopImmediatePropagation();
  }, true);
}
