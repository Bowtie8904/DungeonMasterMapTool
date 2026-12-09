import { rememberSetting } from './account-settings';
import { notesRequest } from './api';
import { bringToFront, makeDraggable, trackStacking } from './daggerheart/window';
import { CANCEL_LABEL, el, openDialog } from './core/dom';
import { openPopout } from './popout';
import { folderSvg, searchField } from './handouts';
import { isKey } from './keys';
import { confirmDialog } from './dialogs';
import { closeButton, icon, iconButton, minimiseButton, popOutButton } from './icons';
import { openMenu, type MenuEntry } from './core/menu';
import { cssViewport, toCssPx } from './ui-scale';

const noteIcon = 'M6 3h8l5 5v13H6Z M14 3v5h5 M9 13h7 M9 17h7';

function noteSvg(): SVGSVGElement {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  svg.setAttribute('class', 'handout-folder-icon note-icon');
  const path = document.createElementNS(svg.namespaceURI, 'path');
  path.setAttribute('d', noteIcon);
  svg.append(path);
  return svg;
}

function noteRow(label: string, lead: SVGSVGElement, chevron: string, title: string, more: HTMLElement): HTMLButtonElement {
  return el('button', { type: 'button', class: 'file-row note-row', role: 'treeitem', title },
    el('span', { class: 'file-chevron', ariaHidden: 'true' }, chevron), lead, el('span', { class: 'file-name' }, label), more);
}

/** The folder a note or folder sits in, as players see it ('' for the top level and Group Notes). */
export function noteFolderName(path: string): string {
  const parent = path.slice(0, Math.max(0, path.lastIndexOf('/')));
  return parent === '' || parent === 'private' ? '' : parent.slice(parent.lastIndexOf('/') + 1);
}

/** The paths to show for `query`: matching entries and every folder above one ('' shows everything). */
export function noteMatches(entries: NoteEntry[], query: string): Set<string> | null {
  if (!query) return null;
  const shown = new Set<string>();
  for (const entry of entries) {
    if (!entry.name.toLowerCase().includes(query)) continue;
    let path = entry.path;
    while (path.includes('/')) { shown.add(path); path = path.slice(0, path.lastIndexOf('/')); }
    shown.add(path);
  }
  return shown;
}

export interface NoteEntry { path: string; name: string; folder: boolean; shared: boolean }
export interface NoteContent { path: string; text: string; revision: string }

export function withinNote(path: string, parent: string): boolean {
  return path === parent || path.startsWith(`${parent}/`);
}

export function noteChildren(entries: NoteEntry[], parent: string): NoteEntry[] {
  return entries.filter(e => e.path.slice(0, e.path.lastIndexOf('/')) === parent)
    .sort((a, b) => Number(b.folder) - Number(a.folder) || a.name.localeCompare(b.name));
}

/** Asks for a note's or folder's name: resolves with the trimmed name, or null when cancelled. */
function askName(title: string, action: string, value: string): Promise<string | null> {
  return new Promise(resolve => {
    const input = el('input', { type: 'text', value, maxLength: 96, required: true, ariaLabel: 'Name' });
    const cancel = el('button', { type: 'button' }, CANCEL_LABEL);
    const ok = el('button', { type: 'submit', class: 'primary' }, action);
    const form = el('form', {}, el('h3', {}, title), input, el('div', { class: 'acts' }, cancel, ok));
    let result: string | null = null;
    form.addEventListener('submit', event => { event.preventDefault(); result = input.value.trim(); dialog.close(); });
    cancel.addEventListener('click', () => dialog.close());
    const dialog = openDialog({ class: 'inventory-picker notes-dialog', ariaLabel: title, body: [form], cancel, primary: ok, onClose: () => resolve(result) });
    input.select();
  });
}

class NoteEditor {
  readonly element: HTMLElement;
  readonly textarea = el('textarea', { class: 'note-text', spellcheck: true });
  private heading = el('h2');
  private headingName = el('span');
  private headingFolder = el('span', { class: 'note-folder' });
  private status = el('span', { class: 'note-status' });
  private saveButton = el('button', { type: 'button', class: 'primary' }, 'Save');
  private reloadButton = el('button', { type: 'button' }, 'Reload');
  private original: string;
  private revision: string;
  private busy = false;
  private observer: ResizeObserver;
  private readonly sizeKey: string;

  constructor(public entry: NoteEntry, content: NoteContent, sizeKey: string, private report: (text: string) => void,
    private removed: () => void, standalone = false) {
    this.original = content.text;
    this.revision = content.revision;
    this.sizeKey = sizeKey;
    this.textarea.value = content.text;
    const close = closeButton(() => { void this.close(); });
    close.title = 'Close note';
    close.setAttribute('aria-label', 'Close note');
    const minimise = minimiseButton(() => this.element.classList.toggle('minimised'), 'Minimise note');
    const pop = popOutButton(() => { void this.popOut(); });
    this.heading.append(this.headingName, this.headingFolder);
    const bar = el('div', { class: 'dh-win-title' }, this.heading, ...(standalone ? [] : [pop, minimise, close]));
    this.status.setAttribute('role', 'status');
    this.element = el('section', { class: 'dh-win note-win' }, bar,
      el('div', { class: 'dh-win-body' }, this.textarea,
        el('div', { class: 'note-actions' }, this.status, this.reloadButton, this.saveButton)));
    trackStacking(this.element);
    if (standalone) this.element.classList.add('note-popout');
    this.rename(entry);
    if (!standalone) makeDraggable(this.element, bar);
    this.saveButton.addEventListener('click', () => { void this.save(); });
    this.reloadButton.addEventListener('click', () => { void this.reload(); });
    this.textarea.addEventListener('input', () => this.updateStatus());
    this.element.addEventListener('keydown', event => {
      if ((event.ctrlKey || event.metaKey) && isKey(event, 's')) {
        event.preventDefault(); void this.save();
      }
    });
    try {
      const size: unknown = JSON.parse(localStorage.getItem(sizeKey) ?? 'null');
      if (Array.isArray(size) && size.length === 2 && size.every(n => typeof n === 'number' && Number.isFinite(n))) {
        const view = cssViewport();
        this.element.style.width = `${Math.max(280, Math.min(view.width, size[0]))}px`;
        this.element.style.height = `${Math.max(200, Math.min(view.height, size[1]))}px`;
      }
    } catch (error) {
      report(`Could not restore note window size: ${(error as Error).message}`);
    }
    let sizeWarning = false;
    this.observer = new ResizeObserver(() => {
      if (this.element.classList.contains('minimised') || !this.element.offsetWidth) return;
      try {
        rememberSetting(this.sizeKey, JSON.stringify([this.element.offsetWidth, this.element.offsetHeight]));
      } catch (error) {
        if (!sizeWarning) report(`Could not remember note window size: ${(error as Error).message}`);
        sizeWarning = true;
      }
    });
    if (!standalone) this.observer.observe(this.element);
    this.updateStatus();
  }

  get dirty(): boolean { return this.textarea.value !== this.original; }
  get saving(): boolean { return this.busy; }

  rename(entry: NoteEntry): void {
    this.entry = entry;
    this.headingName.textContent = entry.name;
    const folder = noteFolderName(entry.path);
    this.headingFolder.textContent = folder ? `\u00b7 ${folder}` : '';
    this.element?.setAttribute('aria-label', `${entry.name} note`);
    this.textarea.setAttribute('aria-label', `${entry.name} contents`);
  }

  focus(): void {
    this.element.classList.remove('minimised');
    bringToFront(this.element);
    this.textarea.focus();
  }

  /** Shows `message` (a request in progress or an error), else whether the draft is saved; the dot's colour follows. */
  private updateStatus(message?: string, failed = false): void {
    this.saveButton.disabled = this.busy || !this.dirty;
    this.reloadButton.disabled = this.busy;
    this.status.textContent = message ?? (this.busy ? 'Saving...' : this.dirty ? 'Unsaved changes \u00b7 Ctrl+S' : 'Saved');
    this.status.classList.toggle('failed', failed);
    this.status.classList.toggle('dirty', !failed && !this.busy && message === undefined && this.dirty);
    this.status.classList.toggle('saved', !failed && !this.busy && message === undefined && !this.dirty);
  }

  private async save(): Promise<boolean> {
    if (this.busy) return false;
    if (!this.dirty) return true;
    this.busy = true;
    const draft = this.textarea.value;
    this.updateStatus('Saving...');
    try {
      const saved = await notesRequest<NoteContent>('', {
        action: 'save', path: this.entry.path, text: draft, revision: this.revision,
      });
      this.original = draft;
      this.revision = saved.revision;
      this.busy = false;
      this.updateStatus();
      return true;
    } catch (error) {
      this.busy = false;
      this.updateStatus((error as Error).message, true);
      return false;
    }
  }

  private async popOut(): Promise<void> {
    if (this.busy) { this.report('Wait for the note request to finish before popping out.'); return; }
    const popup = openPopout('', this.element.offsetWidth, this.element.offsetHeight);
    if (!popup) { this.report('The note pop-out was blocked. Allow pop-ups for this site and try again.'); return; }
    this.textarea.readOnly = true;
    try {
      if (!await this.save()) { popup.close(); return; }
      if (popup.closed) { this.report('The note pop-out closed before it could open. Your note is saved.'); return; }
      popup.location.replace(`/?popout=note&path=${encodeURIComponent(this.entry.path)}`);
      this.destroy();
      this.removed();
    } catch (error) {
      popup.close();
      this.report(`Could not open the note pop-out: ${(error as Error).message}`);
    } finally { this.textarea.readOnly = false; }
  }

  private async reload(): Promise<void> {
    if (this.busy || this.dirty && !await confirmDialog('Discard your draft and reload this note?', 'Reload note', 'Discard and reload', { danger: true })) return;
    this.busy = true;
    this.textarea.readOnly = true;
    this.updateStatus('Loading...');
    try {
      const content = await notesRequest<NoteContent>(`/content?path=${encodeURIComponent(this.entry.path)}`);
      this.original = content.text;
      this.revision = content.revision;
      this.textarea.value = content.text;
      this.busy = false;
      this.updateStatus();
    } catch (error) {
      this.busy = false;
      this.updateStatus((error as Error).message, true);
    } finally {
      this.textarea.readOnly = false;
    }
  }

  private async close(): Promise<void> {
    if (this.busy) { this.report('Wait for the note request to finish before closing.'); return; }
    if (this.dirty && !await confirmDialog('Discard unsaved changes to this note?', 'Close note', 'Discard', { danger: true })) return;
    this.destroy();
    this.removed();
  }

  destroy(): void {
    this.observer.disconnect();
    this.element.remove();
  }
}

export class NotesPanel {
  readonly element = el('div', { class: 'notes-section' });
  private tree = el('div', { class: 'notes-tree', ariaLabel: 'Private notes' });
  private message = el('p', { class: 'tool-hint' }, 'Waiting for the host...');
  private search = el('input', { type: 'search', placeholder: 'Search notes', ariaLabel: 'Search notes' });
  private group = el('button', { type: 'button', class: 'notes-group', title: 'Double-click to edit' },
    el('span', { class: 'notes-group-icon' }, icon('group')),
    el('span', {}, el('b', {}, 'Group Notes'), el('small', {}, 'Every player in the campaign can read and edit')));
  private content = el('div', { class: 'notes-content hidden' });
  private entries: NoteEntry[] = [];
  private windows = new Set<NoteEditor>();
  private loading = new Set<string>();
  private collapsed = new Set<string>();
  private selected = 'private';
  private enabled = false;
  private key = '';
  private generation = 0;
  private closeMenu?: () => void;
  private readonly buttons: HTMLButtonElement[];
  private unload = (event: BeforeUnloadEvent) => {
    if ([...this.windows].some(win => win.dirty || win.saving)) { event.preventDefault(); event.returnValue = ''; }
  };

  constructor(private mount: (element: HTMLElement) => void, private report: (text: string) => void) {
    const note = iconButton('newNote', 'New note', () => { void this.create(false); });
    const folder = iconButton('newFolder', 'New folder', () => { void this.create(true); });
    this.buttons = [note, folder];
    this.buttons.forEach(b => b.disabled = true);
    this.search.disabled = true;
    this.search.addEventListener('input', () => this.render());
    const groupEntry = () => this.entries.find(e => e.shared);
    this.group.addEventListener('dblclick', () => { const g = groupEntry(); if (g) void this.edit(g); });
    this.group.addEventListener('keydown', e => { const g = groupEntry(); if (isKey(e, 'Enter') && g) { e.preventDefault(); void this.edit(g); } });
    this.group.addEventListener('contextmenu', e => { e.preventDefault(); const g = groupEntry(); if (g) this.menuAt(e, g); });
    this.content.append(
      el('p', { class: 'notes-label' }, 'Shared'), this.group,
      el('p', { class: 'notes-label' }, 'Private', el('span', {}, 'only you')), this.tree);
    this.element.append(el('div', { class: 'notes-toolbar' }, searchField(this.search), ...this.buttons), this.message, this.content);
    this.tree.addEventListener('contextmenu', event => {
      if (this.enabled && !(event.target as Element).closest('.file-row')) {
        event.preventDefault(); this.selected = 'private'; this.render(); this.menuAt(event, undefined);
      }
    });
    this.tree.addEventListener('click', event => {
      if (!(event.target as Element).closest('.file-row') && this.selected !== 'private') { this.selected = 'private'; this.render(); }
    });
    window.addEventListener('beforeunload', this.unload);
  }

  setSession(campaign: string, player: string): void {
    const key = `dmmt.notes.size.${campaign}.${player}`;
    if (this.key && this.key !== key) {
      this.windows.forEach(w => w.destroy()); this.windows.clear();
      this.entries = []; this.collapsed.clear(); this.tree.replaceChildren(); this.selected = 'private';
    }
    this.generation++;
    this.key = key;
    this.enabled = true;
    this.buttons.forEach(b => b.disabled = false);
    this.search.disabled = false;
    this.message.classList.add('hidden');
    this.content.classList.remove('hidden');
  }

  async open(): Promise<void> {
    if (!this.enabled) return;
    const generation = this.generation;
    try {
      const entries = await notesRequest<NoteEntry[]>();
      if (generation !== this.generation) return;
      this.entries = entries;
      this.render();
    } catch (error) {
      if (generation === this.generation) this.report((error as Error).message);
    }
  }

  private parent(): string {
    const entry = this.entries.find(e => e.path === this.selected);
    return entry?.folder ? entry.path : entry && !entry.shared ? entry.path.slice(0, entry.path.lastIndexOf('/')) : 'private';
  }

  private render(): void {
    const query = this.search.value.trim().toLowerCase();
    const shown = noteMatches(this.entries, query);
    const group = this.entries.find(e => e.shared);
    this.group.classList.toggle('hidden', !group || shown !== null && !shown.has(group.path));
    this.group.classList.toggle('selected', !!group && this.selected === group.path);
    const branch = (parent: string): HTMLElement => {
      const list = el('ul', { class: 'file-tree', role: parent === 'private' ? 'tree' : 'group' });
      if (parent === 'private') list.setAttribute('aria-label', 'Private notes');
      for (const entry of noteChildren(this.entries, parent)) {
        if (shown && !shown.has(entry.path)) continue;
        const open = entry.folder && (shown !== null || !this.collapsed.has(entry.path));
        const more = el('span', { class: 'note-more', title: 'Actions', ariaHidden: 'true' }, icon('more'));
        const row = noteRow(entry.name, entry.folder ? folderSvg() : noteSvg(), entry.folder ? open ? '\u25be' : '\u25b8' : '',
          entry.folder ? 'Click to expand; right-click for actions' : 'Double-click to edit; right-click for actions', more);
        row.classList.toggle('selected', this.selected === entry.path);
        if (entry.folder) row.setAttribute('aria-expanded', String(open));
        more.addEventListener('click', event => {
          event.stopPropagation();
          this.selected = entry.path;
          this.tree.querySelectorAll('.selected').forEach(e => e.classList.remove('selected'));
          row.classList.add('selected');
          this.menu(more, entry, true);
        });
        more.addEventListener('dblclick', event => event.stopPropagation());
        row.addEventListener('click', () => {
          this.selected = entry.path;
          if (entry.folder) {
            if (this.collapsed.has(entry.path)) this.collapsed.delete(entry.path); else this.collapsed.add(entry.path);
            this.render();
          } else {
            this.tree.querySelectorAll('.selected').forEach(e => e.classList.remove('selected'));
            row.classList.add('selected');
          }
        });
        row.addEventListener('dblclick', () => { if (!entry.folder) void this.edit(entry); });
        row.addEventListener('keydown', event => {
          if (!entry.folder && isKey(event, 'Enter')) { event.preventDefault(); void this.edit(entry); }
          if (isKey(event, 'F2')) { event.preventDefault(); void this.rename(entry); }
          if (isKey(event, 'Delete')) { event.preventDefault(); void this.delete(entry); }
          if (isKey(event, 'ContextMenu')) { event.preventDefault(); this.menu(row, entry); }
        });
        row.addEventListener('contextmenu', event => {
          event.preventDefault(); event.stopPropagation();
          this.tree.querySelectorAll('.selected').forEach(e => e.classList.remove('selected'));
          row.classList.add('selected');
          this.menuAt(event, entry);
        });
        list.append(el('li', {}, row, ...(open ? [branch(entry.path)] : [])));
      }
      return list;
    };
    const top = branch('private');
    this.tree.replaceChildren(top.childElementCount ? el('ul', { class: 'file-list' }, el('li', { class: 'file-root' }, top))
      : el('p', { class: 'file-empty muted' }, query ? 'No matching notes.' : 'No private notes yet. Use New note to start one.'));
  }

  /**
   * The actions on `entry` (the private top level when undefined), in the shared popup menu below `anchor`; `closed` runs once
   * the menu is gone. An anchor that `expands` (the row's actions button) reports whether its menu is open.
   */
  private menu(anchor: HTMLElement, entry: NoteEntry | undefined, expands = false, closed?: () => void): void {
    this.closeMenu?.();
    if (entry) this.selected = entry.path;
    const entries: MenuEntry[] = [];
    if (entry && !entry.folder) entries.push({ label: 'Open', marker: 'Enter', choose: () => { void this.edit(entry); } });
    if (!entry?.shared && (!entry || entry.folder)) {
      entries.push({ label: 'New note', choose: () => { void this.create(false); } },
        { label: 'New folder', choose: () => { void this.create(true); } });
    }
    if (entry && !entry.shared) {
      entries.push({ label: 'Rename', marker: 'F2', choose: () => { void this.rename(entry); } },
        { label: 'Delete', marker: 'Del', danger: true, choose: () => { void this.delete(entry); } });
    }
    if (expands) anchor.setAttribute('aria-expanded', 'true');
    this.closeMenu = openMenu(anchor, entries, {
      ariaLabel: entry ? `${entry.name} actions` : 'Note actions',
      onClose: () => {
        if (expands) anchor.setAttribute('aria-expanded', 'false');
        this.closeMenu = undefined;
        closed?.();
      },
    });
  }

  /** {@link menu} at the pointer of a right-click: an invisible point there anchors it. */
  private menuAt(event: MouseEvent, entry: NoteEntry | undefined): void {
    const point = el('span', { class: 'popup-menu-point' });
    point.style.left = `${toCssPx(event.clientX)}px`;
    point.style.top = `${toCssPx(event.clientY)}px`;
    document.body.append(point);
    this.menu(point, entry, false, () => point.remove());
  }

  private async create(folder: boolean): Promise<void> {
    const parent = this.parent();
    const name = await askName(folder ? 'New folder' : 'New note', 'Create', '');
    if (name === null) return;
    try {
      const entry = await notesRequest<NoteEntry>('', { action: 'create', path: parent, name, folder });
      this.selected = entry.path; this.collapsed.delete(parent);
      await this.open();
      if (!folder) await this.edit(entry);
    } catch (error) { this.report((error as Error).message); }
  }

  async edit(entry: NoteEntry, standalone = false): Promise<void> {
    const existing = [...this.windows].find(w => w.entry.path === entry.path);
    if (existing) { existing.focus(); return; }
    if (this.loading.has(entry.path)) return;
    this.loading.add(entry.path);
    const generation = this.generation;
    try {
      const content = await notesRequest<NoteContent>(`/content?path=${encodeURIComponent(entry.path)}`);
      if (generation !== this.generation) return;
      const editor = new NoteEditor(entry, content, this.key, this.report, () => this.windows.delete(editor), standalone);
      this.windows.add(editor);
      this.mount(editor.element);
      editor.focus();
    } catch (error) { this.report((error as Error).message); }
    finally { this.loading.delete(entry.path); }
  }

  async openStandalone(path: string): Promise<void> {
    const entries = await notesRequest<NoteEntry[]>();
    const entry = entries.find(e => e.path === path && !e.folder);
    if (!entry) throw new Error('This note is unavailable or belongs to another player.');
    document.title = `${entry.name} - Notes`;
    await this.edit(entry, true);
  }

  private async rename(entry: NoteEntry): Promise<void> {
    if ([...this.windows].some(w => withinNote(w.entry.path, entry.path) && w.saving)) {
      this.report('Wait for the note request to finish before renaming.'); return;
    }
    const name = await askName(`Rename ${entry.folder ? 'folder' : 'note'}`, 'Rename', entry.name);
    if (name === null) return;
    try {
      const renamed = await notesRequest<NoteEntry>('', { action: 'rename', path: entry.path, name });
      for (const win of this.windows) {
        if (!withinNote(win.entry.path, entry.path)) continue;
        const path = renamed.path + win.entry.path.slice(entry.path.length);
        win.rename({ ...win.entry, path, name: win.entry.path === entry.path ? renamed.name : win.entry.name });
      }
      this.selected = renamed.path;
      this.collapsed = new Set([...this.collapsed].map(p => withinNote(p, entry.path) ? renamed.path + p.slice(entry.path.length) : p));
      await this.open();
    } catch (error) { this.report((error as Error).message); }
  }

  private async delete(entry: NoteEntry): Promise<void> {
    const affected = [...this.windows].filter(w => withinNote(w.entry.path, entry.path));
    if (affected.some(w => w.saving)) { this.report('Wait for the note request to finish before deleting.'); return; }
    const warning = entry.folder ? `Delete "${entry.name}" and all notes and folders inside it?` : `Delete "${entry.name}"?`;
    if (!await confirmDialog(warning + (affected.some(w => w.dirty) ? ' Unsaved drafts will also be lost.' : ''),
      entry.folder ? 'Delete folder' : 'Delete note', 'Delete', { danger: true })) return;
    try {
      await notesRequest('', { action: 'delete', path: entry.path });
      affected.forEach(w => { w.destroy(); this.windows.delete(w); });
      this.selected = 'private';
      await this.open();
    } catch (error) { this.report((error as Error).message); }
  }

  async confirmLeave(): Promise<boolean> {
    if ([...this.windows].some(w => w.saving)) { this.report('Wait for the note request to finish before logging out.'); return false; }
    return ![...this.windows].some(w => w.dirty) || await confirmDialog('Log out and discard unsaved note changes?', 'Log out', 'Discard and log out', { danger: true });
  }

  dispose(): void {
    this.generation++;
    this.windows.forEach(w => w.destroy()); this.windows.clear();
    this.closeMenu?.();
    window.removeEventListener('beforeunload', this.unload);
  }
}
