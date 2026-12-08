import { rememberSetting } from './account-settings';
import { bringToFront, makeDraggable, trackStacking } from './daggerheart/window';
import { el, loadingNote } from './core/dom';
import { sharedText } from './daggerheart/text-catalog';
import { closeButton, icon, minimiseButton } from './icons';
import type { HandoutFile } from './protocol';
import { isKey } from './keys';

export interface HandoutRow { kind: 'folder' | 'file'; name: string; path: string; file?: HandoutFile }

export function handoutPath(file: HandoutFile): string {
  return file.folder ? `${file.folder}/${file.name}` : file.name;
}

/** A handout's name as players see it: the file name without its extension. */
export function handoutTitle(file: Pick<HandoutFile, 'name' | 'ext'>): string {
  const suffix = `.${file.ext}`;
  return file.ext && file.name.toLowerCase().endsWith(suffix.toLowerCase()) && file.name.length > suffix.length
    ? file.name.slice(0, -suffix.length) : file.name;
}

/** Folders first, then files, each sorted by name, for the folder at {@code folder} ('' is the root). */
export function handoutRows(folders: string[], files: HandoutFile[], folder: string): HandoutRow[] {
  const rows: HandoutRow[] = [];
  for (const path of folders) {
    const cut = path.lastIndexOf('/');
    if ((cut < 0 ? '' : path.slice(0, cut)) === folder) rows.push({ kind: 'folder', name: path.slice(cut + 1), path });
  }
  for (const file of files) if (file.folder === folder) rows.push({ kind: 'file', name: file.name, path: handoutPath(file), file });
  return rows.sort((a, b) => Number(b.kind === 'folder') - Number(a.kind === 'folder')
    || a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }));
}

export function formatSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

export function handoutUrl(id: string): string {
  return `/api/handouts/${encodeURIComponent(id)}`;
}

const folderIcon = 'M3 6a2 2 0 0 1 2-2h5l2 2h7a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Z';

export function folderSvg(): SVGSVGElement {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  svg.setAttribute('class', 'handout-folder-icon');
  const path = document.createElementNS(svg.namespaceURI, 'path');
  path.setAttribute('d', folderIcon);
  svg.append(path);
  return svg;
}

/** A sidebar search field: the magnifier and the input in one rounded box. */
export function searchField(input: HTMLInputElement): HTMLElement {
  return el('label', { class: 'search-field' }, icon('search'), input);
}

/**
 * The ids of the handouts a player has seen, per campaign and player in local storage. A player who has no record yet has seen
 * everything (the first list after a login marks nothing as new).
 */
class SeenHandouts {
  private ids: Set<string> | null = null;
  private key = '';

  load(key: string): void {
    this.key = key;
    this.ids = null;
    try {
      const stored: unknown = JSON.parse(localStorage.getItem(key) ?? 'null');
      if (Array.isArray(stored)) this.ids = new Set(stored.filter((id): id is string => typeof id === 'string'));
    } catch { /* unreadable storage: treat as no record */ }
  }

  /** Whether `id` is new to the player; the first call without a record marks all of `ids` as seen. */
  isNew(id: string): boolean {
    return this.ids !== null && !this.ids.has(id);
  }

  /** Marks `ids` as seen, keeping only `current` (the files that still exist). */
  mark(ids: Iterable<string>, current: Iterable<string>): void {
    const next = new Set(this.ids ?? []);
    for (const id of ids) next.add(id);
    const keep = new Set(current);
    this.ids = new Set([...next].filter(id => keep.has(id)));
    if (!this.key) return;
    try { rememberSetting(this.key, JSON.stringify([...this.ids])); } catch { /* storage full or blocked: dots return */ }
  }

  get known(): boolean { return this.ids !== null; }
}

/** Read-only list-style file browser for the handouts the DM shared with this player. */
export class HandoutsPanel {
  readonly element = el('div', { class: 'handouts-section' });
  private search = el('input', { type: 'search', placeholder: 'Search files', ariaLabel: 'Search files' });
  private list = el('ul', { class: 'file-list', ariaLabel: 'Handouts' });
  private folders: string[] = [];
  private files: HandoutFile[] = [];
  private collapsed = new Set<string>();
  private windows = new Map<string, HTMLElement>();
  private seen = new SeenHandouts();
  private visible = false;

  /** `onUnread` hears whether any listed file is new to the player (shared since the Files section was last open). */
  constructor(private mount: (element: HTMLElement) => void, private onUnread: (unread: boolean) => void = () => {}) {
    this.search.addEventListener('input', () => this.render());
    this.element.append(searchField(this.search), this.list);
    this.render();
  }

  /** Loads which files this player has already seen. */
  setSession(campaign: string, player: string): void {
    this.seen.load(`dmmt.handouts.seen.${campaign}.${player}`);
  }

  /** The Files section opened or closed; closing it marks every listed file as seen. */
  setVisible(visible: boolean): void {
    const wasVisible = this.visible;
    this.visible = visible;
    if (wasVisible && !visible) {
      const ids = this.files.map(f => f.id);
      this.seen.mark(ids, ids);
    }
    if (wasVisible !== visible) this.render();
  }

  update(folders: string[], files: HandoutFile[]): void {
    this.folders = folders;
    this.files = files;
    const ids = files.map(f => f.id);
    if (!this.seen.known) this.seen.mark(ids, ids);
    for (const [id, win] of [...this.windows]) {
      const file = files.find(f => f.id === id);
      if (!file) { win.remove(); this.windows.delete(id); } else win.querySelector('h2')!.textContent = handoutTitle(file);
    }
    this.render();
  }

  open(id: string, name: string): void {
    const known = this.files.find(f => f.id === id);
    const title = known ? handoutTitle(known) : name;
    if (known && this.seen.isNew(id)) { this.seen.mark([id], this.files.map(f => f.id)); this.render(); }
    const existing = this.windows.get(id);
    if (existing) {
      existing.classList.remove('minimised');
      this.mount(existing);
      bringToFront(existing);
      return;
    }
    const win = el('section', { class: 'dh-win handout-win', ariaLabel: title });
    const bar = el('div', { class: 'dh-win-title' }, el('h2', {}, title),
      minimiseButton(() => win.classList.toggle('minimised')),
      closeButton(() => { win.remove(); this.windows.delete(id); }));
    // The image stays hidden behind a spinner until it downloaded (a cached one shows at once, without the spinner).
    const image = el('img', { class: 'handout-image hidden', src: handoutUrl(id), alt: title, draggable: false });
    const loading = loadingNote(sharedText('handout.loading'), { delayed: true });
    const fit = el('button', { type: 'button', ariaPressed: 'true' }, 'Fit');
    const actual = el('button', { type: 'button', ariaPressed: 'false' }, '100%');
    const zoom = (full: boolean) => {
      image.classList.toggle('actual', full);
      fit.setAttribute('aria-pressed', String(!full));
      actual.setAttribute('aria-pressed', String(full));
    };
    fit.addEventListener('click', () => zoom(false));
    actual.addEventListener('click', () => zoom(true));
    image.addEventListener('dblclick', () => zoom(!image.classList.contains('actual')));
    image.addEventListener('load', () => { loading.remove(); image.classList.remove('hidden'); });
    const failed = el('p', { class: 'muted hidden' }, 'This image is no longer available.');
    image.addEventListener('error', () => { loading.remove(); image.classList.add('hidden'); failed.classList.remove('hidden'); });
    const toggle = el('div', { class: 'pill-toggle', role: 'group', ariaLabel: 'Image size' }, fit, actual);
    win.append(bar, el('div', { class: 'dh-win-body handout-body' }, loading, image, failed),
      el('div', { class: 'handout-footer' }, toggle));
    trackStacking(win);
    makeDraggable(win, bar);
    const offset = this.windows.size * 24;
    win.style.left = `${40 + offset}px`;
    win.style.top = `${40 + offset}px`;
    this.windows.set(id, win);
    this.mount(win);
    bringToFront(win);
  }

  closeAll(): void {
    this.windows.forEach(w => w.remove());
    this.windows.clear();
    this.folders = []; this.files = []; this.collapsed = new Set();
    this.render();
  }

  private render(): void {
    const query = this.search.value.trim().toLowerCase();
    const root = el('li', { class: 'file-root' });
    const branch = this.branch('', query, this.visibleFor(query));
    this.onUnread(!this.visible && this.files.some(f => this.seen.isNew(f.id)));
    if (!branch.childElementCount) {
      this.list.replaceChildren(el('li', { class: 'file-empty muted' },
        query ? 'No matching files.' : 'Your DM has not shared any files yet.'));
      return;
    }
    root.append(branch);
    this.list.replaceChildren(root);
  }

  private branch(folder: string, query: string, visible: Set<string>): HTMLElement {
    const ul = el('ul', { class: 'file-tree', role: folder ? 'group' : 'tree' });
    for (const item of handoutRows(this.folders, this.files, folder)) {
      if (query && (item.kind === 'folder' ? !visible.has(item.path) : !item.name.toLowerCase().includes(query))) continue;
      ul.append(this.row(item, query, visible));
    }
    return ul;
  }

  private row(item: HandoutRow, query: string, visible: Set<string>): HTMLElement {
    const folder = item.kind === 'folder';
    const file = item.file;
    const open = folder && (query !== '' || !this.collapsed.has(item.path));
    const chevron = el('span', { class: 'file-chevron', ariaHidden: 'true' }, folder ? (open ? '▾' : '▸') : '');
    const lead = folder ? folderSvg()
      : el('img', { class: 'file-thumb', src: handoutUrl(file!.id), alt: '', loading: 'lazy', draggable: false });
    const text = el('span', { class: 'file-text' }, el('span', { class: 'file-name' }, folder ? item.name : handoutTitle(file!)),
      ...(folder ? [] : [el('span', { class: 'file-meta' }, `${file!.ext.toUpperCase()} · ${formatSize(file!.size)}`)]));
    const fresh = !folder && this.seen.isNew(file!.id);
    const trail = folder
      ? el('span', { class: 'file-count', title: 'Items in this folder' }, String(handoutRows(this.folders, this.files, item.path).length))
      : el('span', fresh ? { class: 'file-new', title: 'New since you last opened Files' } : {});
    const button = el('button', { type: 'button', class: 'file-row', role: 'treeitem',
      title: folder ? 'Click to expand or collapse' : 'Double-click to view' }, chevron, lead, text, trail);
    if (fresh) button.setAttribute('aria-description', 'New');
    if (folder) button.setAttribute('aria-expanded', String(open));
    const toggle = () => {
      if (this.collapsed.has(item.path)) this.collapsed.delete(item.path); else this.collapsed.add(item.path);
      this.render();
    };
    if (folder) button.addEventListener('click', toggle);
    else {
      const activate = () => this.open(file!.id, file!.name);
      button.addEventListener('dblclick', activate);
      button.addEventListener('keydown', event => { if (isKey(event, 'Enter')) { event.preventDefault(); activate(); } });
      button.addEventListener('click', () => {
        this.list.querySelectorAll('.selected').forEach(e => e.classList.remove('selected'));
        button.classList.add('selected');
      });
    }
    const li = el('li', {}, button);
    if (open) li.append(this.branch(item.path, query, visible));
    return li;
  }

  private visibleFor(query: string): Set<string> {
    const visible = new Set<string>(['']);
    if (!query) return visible;
    for (const f of this.files) {
      if (!f.name.toLowerCase().includes(query)) continue;
      let path = f.folder;
      while (path) { visible.add(path); path = path.includes('/') ? path.slice(0, path.lastIndexOf('/')) : ''; }
    }
    return visible;
  }
}
