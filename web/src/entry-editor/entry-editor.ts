// Task CE4: the entry editor's screens in the DM compendium (docs/CATALOG_EDITOR.md "Screens", mockup Main.html): the entry list
// (category, search, "+ New entry"), the header (unsaved changes, Discard, Save as new…, Save, expert view), the tabs Basics,
// Automation, Test it (CE5) and, in expert view, JSON, and the checks. Saving goes through the CE3 endpoints: Save overwrites the
// entry from the revision it was opened at (409: someone else changed it, offer to reload), Save as new asks for a new, unique name.
// The editor only ever sends the working entry as a whole, and only when the checks find no error.

import { isObject } from '../automation-v2/diagnostics';
import { automationTab, behaviourCount } from './automation-tab';
import { basicsTab, metaLine } from './basics-tab';
import { entryChecks, hostChecks, stepChain, validateEntry, type Check } from './checks';
import { CATEGORY_KIND, EDITOR_WORDS, words } from './editor-words';
import {
  listCategories, listEntries, loadEntry, saveAsNew, saveEntry, type CategoryItem, type EditorHttp, type EntryItem,
} from './host-api';
import { automationSources, EntryModel, textNamesFor, type ModelChange } from './model';
import { ask, button, el, focusKey, row, select } from './ui';
import { isKey } from '../chat';

type Tab = 'basics' | 'automation' | 'test' | 'json';

/** Every element below `root` with a dataset value (works in the browser and in the tests' fake DOM). */
function findByData(root: HTMLElement, key: 'focus' | 'pointer', value: string): HTMLElement | undefined {
  return [...root.querySelectorAll('*')].find(node => (node as HTMLElement).dataset?.[key] === value) as HTMLElement | undefined;
}

export class EntryEditor {
  readonly element: HTMLElement;
  private readonly http: EditorHttp;
  private categories: CategoryItem[] = [];
  private category = '';
  private entries: EntryItem[] = [];
  private query = '';
  private model?: EntryModel;
  private unsubscribe?: () => void;
  private tab: Tab = 'basics';
  private expert = false;
  private expanded = new Set<string>();
  private source = '/automation';
  private live: Array<() => void> = [];
  private checks: Check[] = [];
  private hostProblems: Check[] = [];
  private saving = false;
  private readonly list = el('div', { class: 'ee-list-panel' });
  private readonly main = el('div', { class: 'ee-main' });
  private readonly status = el('p', { class: 'ee-status', role: 'status' });
  private header?: { badge: HTMLElement; save: HTMLButtonElement; discard: HTMLButtonElement; saveAs: HTMLButtonElement; blocked: HTMLElement };
  private checksBox?: HTMLElement;

  constructor(http: EditorHttp) {
    this.http = http;
    this.element = el('div', { class: 'ee-editor' }, this.list, el('div', { class: 'ee-main-column' }, this.status, this.main));
    this.element.setAttribute('aria-label', EDITOR_WORDS.title);
  }

  /** Loads the categories and the first category's entries. */
  async start(): Promise<void> {
    try {
      this.categories = await listCategories(this.http);
      if (!this.category) this.category = this.categories[0]?.category ?? '';
      await this.loadList();
    } catch (error) {
      this.status.textContent = words(EDITOR_WORDS.loadFailed, { message: (error as Error).message });
    }
    this.drawMain();
  }

  get current(): EntryModel | undefined { return this.model; }
  get currentChecks(): readonly Check[] { return [...this.hostProblems, ...this.checks]; }

  /** Whether leaving the current entry is fine (no changes, or the GM agreed to drop them). */
  async mayLeave(): Promise<boolean> {
    if (!this.model?.dirty()) return true;
    return ask(EDITOR_WORDS.leaveTitle, words(EDITOR_WORDS.leaveText, { name: this.entryName() }), EDITOR_WORDS.leaveYes, EDITOR_WORDS.stay);
  }

  private entryName(): string {
    const name = this.model?.entry.name;
    return typeof name === 'string' ? name : this.model?.id ?? '';
  }

  // ---------------------------------------------------------------------------------------------------------- the list

  private async loadList(): Promise<void> {
    this.entries = this.category ? await listEntries(this.http, this.category) : [];
    this.drawList();
  }

  private drawList(): void {
    const category = focusKey(select(this.categories.map(item => ({ value: item.category, label: `${item.label} (${item.count})` })), this.category,
      EDITOR_WORDS.category), 'list#category');
    category.addEventListener('change', async () => {
      if (!await this.mayLeave()) { category.value = this.category; return; }
      this.category = category.value;
      this.closeEntry();
      try { await this.loadList(); } catch (error) { this.status.textContent = words(EDITOR_WORDS.loadFailed, { message: (error as Error).message }); }
    });
    const search = focusKey(el('input', { type: 'search', placeholder: EDITOR_WORDS.searchPlaceholder, value: this.query }), 'list#search');
    search.setAttribute('aria-label', EDITOR_WORDS.search);
    const items = el('ul', { class: 'ee-entries' });
    const drawItems = () => {
      items.replaceChildren();
      const query = this.query.trim().toLowerCase();
      const shown = this.entries.filter(item => !query || item.name.toLowerCase().includes(query));
      if (!shown.length) items.append(el('li', { class: 'ee-muted' }, EDITOR_WORDS.noEntries));
      for (const item of shown) {
        const active = this.model?.id === item.id && this.model.category === this.category;
        const entry = active && this.model ? this.model.entry : item.raw;
        const name = active && typeof entry.name === 'string' ? entry.name : item.name;
        const pick = button(name, () => { void this.openEntry(this.category, item.id); }, { class: `ee-entry${active ? ' active' : ''}` });
        pick.append(el('small', { class: 'ee-muted' }, metaLine(this.category, entry)));
        if (active && this.model?.dirty()) pick.append(el('span', { class: 'ee-unsaved-mark' }, EDITOR_WORDS.unsavedMark));
        if (active) pick.setAttribute('aria-current', 'true');
        focusKey(pick, `list#${item.id}`);
        items.append(el('li', {}, pick));
      }
    };
    search.addEventListener('input', () => { this.query = search.value; drawItems(); });
    drawItems();
    const add = button(EDITOR_WORDS.newEntry, () => this.newEntry(), { class: 'ee-new' });
    this.list.replaceChildren(row(EDITOR_WORDS.category, category), el('div', { class: 'ee-inline' }, search, add), items);
  }

  // ---------------------------------------------------------------------------------------------------------- opening

  private closeEntry(): void {
    this.unsubscribe?.();
    this.unsubscribe = undefined;
    this.model = undefined;
    this.checks = [];
    this.hostProblems = [];
    this.expanded.clear();
    this.drawMain();
  }

  /** Opens an entry (after asking about unsaved changes of the current one). */
  async openEntry(category: string, id: string, force = false): Promise<boolean> {
    if (!force && !await this.mayLeave()) return false;
    try {
      const loaded = await loadEntry(this.http, category, id);
      this.useModel(new EntryModel(category, id, loaded.revision, loaded.entry));
      this.status.textContent = '';
      return true;
    } catch (error) {
      this.status.textContent = words(EDITOR_WORDS.loadFailed, { message: (error as Error).message });
      return false;
    }
  }

  /** Edits an entry that is already loaded (tests, and after a reload). */
  useModel(model: EntryModel): void {
    this.unsubscribe?.();
    this.model = model;
    this.category = model.category;
    this.expanded.clear();
    this.hostProblems = [];
    this.source = automationSources(model.entry)[0]?.pointer ?? '/automation';
    this.unsubscribe = model.onChange(change => this.changed(change));
    this.runChecks();
    this.drawList();
    this.drawMain();
  }

  private changed(change: ModelChange): void {
    this.hostProblems = [];
    this.runChecks();
    if (change.structural) this.drawMain();
    else {
      for (const update of this.live) update();
      this.drawChecks();
      this.updateHeader();
    }
    this.drawEntryMark();
  }

  private drawEntryMark(): void {
    // The list's "unsaved" mark and name follow the entry.
    const focused = (document.activeElement as HTMLElement | null)?.dataset?.focus;
    if (focused?.startsWith('list#')) return;
    this.drawList();
  }

  private runChecks(): void {
    const model = this.model;
    if (!model) { this.checks = []; return; }
    this.checks = entryChecks(model.category, model.entry, source => textNamesFor(model, source.replace(/\/automation$/, '')));
  }

  private errors(): Check[] { return this.currentChecks.filter(check => check.severity === 'error'); }

  // ---------------------------------------------------------------------------------------------------------- drawing

  private drawMain(): void {
    const focusedKey = (document.activeElement as HTMLElement | null)?.dataset?.focus;
    this.live = [];
    const model = this.model;
    if (!model) {
      this.header = undefined;
      this.checksBox = undefined;
      this.main.replaceChildren(el('p', { class: 'ee-muted ee-empty' }, EDITOR_WORDS.pickEntry));
      return;
    }
    const badge = el('span', { class: 'ee-badge' }, EDITOR_WORDS.unsaved);
    const discard = button(EDITOR_WORDS.discard, () => this.discard());
    const saveAs = button(EDITOR_WORDS.saveAsNew, () => this.saveAsNew());
    const save = button(EDITOR_WORDS.save, () => this.save(), { class: 'primary' });
    const blocked = el('small', { class: 'ee-blocked' }, EDITOR_WORDS.saveBlocked);
    const expert = focusKey(el('input', { type: 'checkbox' }), 'head#expert');
    expert.checked = this.expert;
    expert.setAttribute('aria-label', EDITOR_WORDS.expert);
    expert.addEventListener('change', () => this.setExpert(expert.checked));
    this.header = { badge, save, discard, saveAs, blocked };
    const title = el('div', { class: 'ee-title' }, el('span', { class: 'ee-muted' }, `${this.categories.find(item => item.category === model.category)?.label ?? model.category} › `),
      el('strong', {}, this.entryName()));
    const head = el('header', { class: 'ee-head' }, title, badge,
      el('label', { class: 'ee-expert', title: EDITOR_WORDS.expertHelp }, expert, el('span', {}, EDITOR_WORDS.expert)),
      discard, saveAs, save, blocked);

    const count = behaviourCount(model.entry);
    const tabs: Array<[Tab, string]> = [['basics', EDITOR_WORDS.tabBasics],
      ['automation', `${EDITOR_WORDS.tabAutomation} · ${count === 1 ? EDITOR_WORDS.behaviourCountOne : words(EDITOR_WORDS.behaviourCount, { count })}`],
      ['test', EDITOR_WORDS.tabTest], ...this.expert ? [['json', EDITOR_WORDS.tabJson] as [Tab, string]] : []];
    if (this.tab === 'json' && !this.expert) this.tab = 'basics';
    const tabBar = el('div', { class: 'ee-tabs', role: 'tablist' });
    tabBar.setAttribute('aria-label', EDITOR_WORDS.title);
    for (const [id, label] of tabs) {
      const tab = focusKey(button(label, () => { this.tab = id; this.drawMain(); }, { class: `ee-tab${id === this.tab ? ' active' : ''}` }), `tab#${id}`);
      tab.setAttribute('role', 'tab');
      tab.setAttribute('aria-selected', String(id === this.tab));
      tab.dataset.tab = id;
      tab.addEventListener('keydown', event => {
        const key = (event as KeyboardEvent).key;
        const index = tabs.findIndex(([item]) => item === this.tab);
        const next = key === 'ArrowRight' ? tabs[(index + 1) % tabs.length] : key === 'ArrowLeft' ? tabs[(index + tabs.length - 1) % tabs.length] : undefined;
        if (next) { this.tab = next[0]; this.drawMain(); findByData(this.element, 'focus', `tab#${next[0]}`)?.focus(); }
      });
      tabBar.append(tab);
    }
    const content = el('div', { class: 'ee-content', role: 'tabpanel' });
    switch (this.tab) {
      case 'basics': content.append(basicsTab({ model, live: this.live })); break;
      case 'automation': content.append(automationTab({
        model, expert: this.expert, setExpert: on => this.setExpert(on), expanded: this.expanded, source: this.source,
        setSource: pointer => { this.source = pointer; this.drawMain(); }, live: this.live, refresh: () => this.drawMain(),
      })); break;
      case 'test': content.append(el('p', { class: 'ee-muted ee-placeholder' }, EDITOR_WORDS.testPlaceholder)); break;
      case 'json': content.append(this.jsonTab(model)); break;
    }
    this.checksBox = el('aside', { class: 'ee-checks' });
    this.checksBox.setAttribute('aria-label', EDITOR_WORDS.checks);
    this.drawChecks();
    this.main.replaceChildren(head, tabBar, el('div', { class: 'ee-body' }, content, this.checksBox));
    this.updateHeader();
    if (focusedKey) findByData(this.main, 'focus', focusedKey)?.focus();
  }

  private updateHeader(): void {
    const header = this.header;
    const model = this.model;
    if (!header || !model) return;
    const dirty = model.dirty();
    const errors = this.errors().length > 0;
    header.badge.hidden = !dirty;
    header.discard.disabled = !dirty || this.saving;
    header.save.disabled = !dirty || errors || this.saving;
    header.saveAs.disabled = errors || this.saving;
    header.blocked.hidden = !errors;
  }

  private drawChecks(): void {
    const box = this.checksBox;
    if (!box) return;
    const checks = this.currentChecks;
    box.replaceChildren(el('h4', {}, EDITOR_WORDS.checks));
    if (this.hostProblems.length) box.append(el('p', { class: 'ee-error' }, EDITOR_WORDS.hostChecks));
    if (!checks.length) box.append(el('p', { class: 'ee-ok' }, EDITOR_WORDS.checksNone));
    const list = el('ul', { class: 'ee-check-list' });
    for (const check of checks) {
      const item = el('li', { class: `ee-check ${check.severity}` }, el('strong', {}, check.place), el('span', {}, ` ${check.message}`));
      if (this.expert && check.technical) item.append(el('small', { class: 'ee-technical' }, check.technical));
      const actions = el('div', { class: 'ee-check-actions' });
      if (check.fix) {
        const fix = check.fix;
        actions.append(button(fix.label, () => this.model?.set(fix.pointer, fix.value, true), { class: 'link' }));
      }
      if (check.rule || check.step) actions.append(button(check.step ? EDITOR_WORDS.goToStep : EDITOR_WORDS.goTo, () => this.goTo(check), { class: 'link' }));
      else if (check.pointer.startsWith('/name') || check.pointer === '') actions.append(button(EDITOR_WORDS.goTo, () => { this.tab = 'basics'; this.drawMain(); }, { class: 'link' }));
      item.append(actions);
      list.append(item);
    }
    box.append(list, el('small', { class: 'ee-help' }, EDITOR_WORDS.checksHelp));
  }

  /** "Go to the step": opens the Automation tab at the check's automation, opens the step (and those around it) and focuses it. */
  goTo(check: Check): void {
    if (check.source) this.source = check.source;
    for (const step of stepChain(check.pointer)) this.expanded.add(step);
    this.tab = 'automation';
    this.drawMain();
    const target = check.step ?? check.rule;
    const node = target ? findByData(this.main, 'pointer', target) : undefined;
    node?.scrollIntoView?.({ block: 'center' } as ScrollIntoViewOptions);
    node?.focus();
  }

  setExpert(on: boolean): void {
    if (this.expert === on) return;
    this.expert = on;
    this.drawMain();
  }

  private jsonTab(model: EntryModel): HTMLElement {
    const area = focusKey(el('textarea', { class: 'ee-json', rows: 28, value: JSON.stringify(model.entry, null, 1) }), 'json#text');
    area.setAttribute('aria-label', EDITOR_WORDS.tabJson);
    area.spellcheck = false;
    const problems = el('div', { class: 'ee-json-problems', role: 'alert' });
    const apply = button(EDITOR_WORDS.jsonApply, () => {
      problems.replaceChildren();
      let parsed: unknown;
      try {
        parsed = JSON.parse(area.value);
      } catch (error) {
        problems.append(el('p', { class: 'ee-error' }, words(EDITOR_WORDS.jsonInvalid, { message: (error as Error).message })));
        return;
      }
      if (!isObject(parsed)) { problems.append(el('p', { class: 'ee-error' }, EDITOR_WORDS.jsonNotObject)); return; }
      if (parsed.id !== model.id) { problems.append(el('p', { class: 'ee-error' }, words(EDITOR_WORDS.jsonId, { id: model.id }))); return; }
      const diagnostics = validateEntry(model.category, parsed);
      if (diagnostics.length) {
        problems.append(el('p', { class: 'ee-error' }, EDITOR_WORDS.jsonRejected),
          el('ul', {}, ...diagnostics.slice(0, 10).map(item => el('li', {}, words(EDITOR_WORDS.technical, { message: item.message, path: item.path || '/' })))));
        return;
      }
      model.replace(parsed);
      this.status.textContent = EDITOR_WORDS.jsonApplied;
    }, { class: 'primary' });
    const revert = button(EDITOR_WORDS.jsonRevert, () => { area.value = JSON.stringify(model.entry, null, 1); problems.replaceChildren(); });
    return el('div', { class: 'ee-json-tab' }, el('p', { class: 'ee-help' }, EDITOR_WORDS.jsonHelp), area, problems, el('div', { class: 'acts' }, revert, apply));
  }

  // ---------------------------------------------------------------------------------------------------------- saving

  async discard(): Promise<void> {
    const model = this.model;
    if (!model?.dirty()) return;
    if (!await ask(EDITOR_WORDS.discardTitle, words(EDITOR_WORDS.discardText, { name: this.entryName() }), EDITOR_WORDS.discardYes, EDITOR_WORDS.cancel)) return;
    model.discard();
  }

  /** Save: overwrites the entry from the revision it was opened at. */
  async save(): Promise<void> {
    const model = this.model;
    if (!model || this.saving || !model.dirty() || this.errors().length) return;
    this.saving = true;
    this.updateHeader();
    this.status.textContent = EDITOR_WORDS.saving;
    const entry = model.toSave();
    const result = await saveEntry(this.http, model.category, model.id, model.revision, entry);
    this.saving = false;
    switch (result.status) {
      case 'saved':
        model.saved(result.revision);
        this.status.textContent = EDITOR_WORDS.saved;
        void this.refreshList();
        break;
      case 'conflict': {
        this.status.textContent = EDITOR_WORDS.conflictTitle;
        this.updateHeader();
        const reload = await ask(EDITOR_WORDS.conflictTitle, EDITOR_WORDS.conflict, EDITOR_WORDS.conflictReload, EDITOR_WORDS.conflictKeep);
        if (reload) await this.openEntry(model.category, model.id, true);
        break;
      }
      case 'invalid':
        this.hostProblems = hostChecks(model.entry, result.diagnostics, source => textNamesFor(model, source.replace(/\/automation$/, '')));
        this.status.textContent = words(EDITOR_WORDS.failed, { message: result.message });
        this.drawChecks();
        this.updateHeader();
        break;
      case 'failed':
        this.status.textContent = words(EDITOR_WORDS.failed, { message: result.message });
        this.updateHeader();
        break;
    }
  }

  private async refreshList(): Promise<void> {
    try {
      this.categories = await listCategories(this.http);
      await this.loadList();
    } catch {
      // The list catches up on the next open.
    }
  }

  /** Asks for a new, unique name (Save as new… and + New entry). Resolves with the name, or undefined when cancelled. */
  private askName(title: string, text: string, confirm: string, initial: string, submit: (name: string) => Promise<string | undefined>): Promise<boolean> {
    return new Promise(resolve => {
      const previous = document.activeElement;
      const dialog = el('dialog', { class: 'app-message-dialog ee-dialog' });
      dialog.setAttribute('aria-label', title);
      const input = el('input', { type: 'text', value: initial, maxLength: 100 });
      input.setAttribute('aria-label', EDITOR_WORDS.newName);
      const problem = el('p', { class: 'ee-error', role: 'alert' });
      let done = false;
      const ok = button(confirm, async () => {
        const name = input.value.trim();
        const kind = CATEGORY_KIND[this.category] ?? this.category;
        if (!name) { problem.textContent = EDITOR_WORDS.nameMissing; input.focus(); return; }
        if (this.entries.some(item => item.name.trim().toLowerCase() === name.toLowerCase())) {
          problem.textContent = words(EDITOR_WORDS.nameTaken, { kind });
          input.focus();
          return;
        }
        ok.disabled = true;
        const error = await submit(name);
        ok.disabled = false;
        if (error !== undefined) { problem.textContent = error; input.focus(); return; }
        done = true;
        dialog.close();
      }, { class: 'primary' });
      const cancel = button(EDITOR_WORDS.cancel, () => dialog.close());
      input.addEventListener('keydown', event => { if (isKey(event as KeyboardEvent, 'Enter')) { event.preventDefault(); ok.click(); } });
      dialog.addEventListener('keydown', event => { if (isKey(event as KeyboardEvent, 'Escape')) dialog.close(); });
      dialog.append(el('h3', {}, title), el('p', {}, text), row(EDITOR_WORDS.newName, input, EDITOR_WORDS.newNameHelp), problem, el('div', { class: 'acts' }, cancel, ok));
      dialog.addEventListener('close', () => {
        dialog.remove();
        if (!done && previous instanceof HTMLElement && previous.isConnected) previous.focus();
        resolve(done);
      }, { once: true });
      document.body.append(dialog);
      dialog.showModal();
      input.focus();
    });
  }

  private async createFrom(name: string, entry: Record<string, unknown>): Promise<string | undefined> {
    const result = await saveAsNew(this.http, this.category, name, entry);
    const kind = CATEGORY_KIND[this.category] ?? this.category;
    if (result.status === 'conflict') return words(EDITOR_WORDS.nameTaken, { kind });
    if (result.status === 'invalid' || result.status === 'failed') return words(EDITOR_WORDS.failed, { message: result.message });
    this.model?.discard();
    await this.refreshList();
    await this.openEntry(this.category, result.id, true);
    this.status.textContent = words(EDITOR_WORDS.savedAs, { name });
    return undefined;
  }

  /** Save as new…: a separate entry from the working copy under a new name; the original stays as it was. */
  async saveAsNew(): Promise<boolean> {
    const model = this.model;
    if (!model || this.errors().length) return false;
    const kind = CATEGORY_KIND[model.category] ?? model.category;
    return this.askName(EDITOR_WORDS.saveAsTitle, words(EDITOR_WORDS.saveAsText, { kind, name: this.entryName() }), EDITOR_WORDS.saveAsNew.replace('…', ''),
      '', name => this.createFrom(name, model.toSave()));
  }

  /** + New entry: an entry with only a name, then opened for editing. */
  async newEntry(): Promise<boolean> {
    if (!this.category || !await this.mayLeave()) return false;
    const kind = CATEGORY_KIND[this.category] ?? this.category;
    return this.askName(EDITOR_WORDS.newTitle, words(EDITOR_WORDS.newText, { kind }), EDITOR_WORDS.newEntry.replace('+ ', ''), '',
      name => this.createFrom(name, { id: 'new-entry', name }));
  }
}
