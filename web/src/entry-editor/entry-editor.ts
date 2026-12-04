// Task CE4: the entry editor's screens in the DM compendium (docs/CATALOG_EDITOR.md "Screens", mockup Main.html): the entry list
// (category, search, "+ New entry"), the header (unsaved changes, Discard, Save as new…, Save, expert view), the tabs Basics,
// Automation, Test it (CE5) and, in expert view, JSON, and the checks. Saving goes through the CE3 endpoints: Save overwrites the
// entry from the revision it was opened at (409: someone else changed it, offer to reload), Save as new asks for a new, unique name.
// The editor only ever sends the working entry as a whole, and only when the checks find no error.

import { button, el } from '../core/dom';
import { isObject } from '../core/util/json';
import { automationTab, behaviourCount } from './automation-tab';
import { basicsTab, metaLine } from './basics-tab';
import { entryChecks, hostChecks, stepChain, validateEntry, type Check } from './checks';
import { BASICS_FIELDS, CATEGORY_KIND, EDITOR_WORDS, LINK_WORDS, words } from './editor-words';
import {
  listCategories, listEntries, loadEntry, saveAsNew, saveEntry, type CategoryItem, type EditorHttp, type EntryItem,
} from './host-api';
import { automationSources, EntryModel, OpenSteps, textNamesFor, type ModelChange } from './model';
import { followSource, sourceOwner } from './parts';

/** A feature's or spell's name or text (Basics). */
const PART_POINTER = /^\/(?:(?:features|spells)\/\d+|feature)\/(?:name|text)$/;
import { ask, focusKey, isArrow, row, select } from './ui';
import { isKey } from '../chat';
import { STEPS } from './descriptors';
import { summarizeSteps, summaryNames } from './summary';
import { TestBench } from './test-tab';
import { LINK_POINTERS, linkChecks, linkOf, PAIRS, reconcileLink, type LinkReport } from './paired-links';

type Tab = 'basics' | 'automation' | 'test' | 'json';

/** Every element below `root` with a dataset value (works in the browser and in the tests' fake DOM). */
function findByData(root: HTMLElement, key: 'focus' | 'pointer', value: string): HTMLElement | undefined {
  return [...root.querySelectorAll('*')].find(node => (node as HTMLElement).dataset?.[key] === value) as HTMLElement | undefined;
}

/** Lowercases a sentence's first letter to continue a sentence ("Add 1d6" → "add 1d6"), but not a name such as "HP" or "“Favor”". */
const continued = (text: string) => /^[A-Z][a-z]/.test(text) ? text.charAt(0).toLowerCase() + text.slice(1) : text;

/**
 * Task CE7: "Dark Whispers: Spend 1 Stress, then ask for a roll with the Spellcast trait.": an entry's name and the first behaviour
 * step of a type with the steps around it (at most one before and one after) as one sentence, in its own automation's names.
 */
export function exampleWords(entry: Record<string, unknown>, type: string): string | undefined {
  let found: { steps: unknown[]; index: number; automation: unknown } | undefined;
  const visit = (value: unknown, automation: unknown): void => {
    if (found) return;
    if (Array.isArray(value)) value.forEach(item => visit(item, automation));
    else if (isObject(value)) {
      // A behaviour holding the step among its own steps, with its neighbours.
      if (automation !== undefined && isObject(value.trigger) && Array.isArray(value.steps)) {
        const index = value.steps.findIndex(step => isObject(step) && step.type === type);
        if (index >= 0) { found = { steps: value.steps, index, automation }; return; }
      }
      for (const [key, child] of Object.entries(value)) visit(child, key === 'automation' ? child : automation);
    }
  };
  visit(entry, undefined);
  if (!found) {
    // Nested only (inside "If …" or an effect): that step alone.
    const single = (value: unknown, automation: unknown): { steps: unknown[]; index: number; automation: unknown } | undefined => {
      if (Array.isArray(value)) { for (const item of value) { const hit = single(item, automation); if (hit) return hit; } return undefined; }
      if (!isObject(value)) return undefined;
      if (value.type === type && automation !== undefined) return { steps: [value], index: 0, automation };
      for (const [key, child] of Object.entries(value)) { const hit = single(child, key === 'automation' ? child : automation); if (hit) return hit; }
      return undefined;
    };
    found = single(entry, undefined);
  }
  if (!found) return undefined;
  const { steps, index, automation } = found;
  const options = { names: summaryNames(automation) };
  const text = (step: unknown) => summarizeSteps([step], options)[0]?.text;
  const own = text(steps[index]);
  if (!own) return undefined;
  // One neighbour that reads as a plain action (the next one, else the one before): no "If …:", "Damage: …" or "Only when …"
  // heads, no custom formulas, so the example stays one short sentence.
  const plain = (line: string | undefined): line is string => !!line && !line.includes(':') && !line.includes('formula') && !/^Only\b/.test(line);
  const after = index + 1 < steps.length ? text(steps[index + 1]) : undefined;
  const before = index > 0 ? text(steps[index - 1]) : undefined;
  const neighbour = !plain(own) ? undefined : plain(after) ? { after } : plain(before) ? { before } : undefined;
  const parts = [...neighbour?.before ? [neighbour.before] : [], own, ...neighbour?.after ? [neighbour.after] : []];
  const sentence = parts.map((part, i) => (i ? continued(part) : part).replace(/\.$/, '')).join(EDITOR_WORDS.pickerThen);
  const name = typeof entry.name === 'string' ? entry.name : '';
  return `${name}: ${sentence}${sentence.endsWith(':') || sentence.endsWith('"') ? '' : '.'}`;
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
  private expanded = new OpenSteps(() => this.model);
  /** JSON typed in the expert view and not applied yet: unsaved work, kept across redraws. */
  private jsonDraft?: string;
  private source = '/automation';
  /** The object holding the chosen automation when the screen was last drawn (the entry, a feature, a spell), to follow it. */
  private sourceHolder?: { entry: Record<string, unknown>; owner: unknown };
  private live: Array<() => void> = [];
  private checks: Check[] = [];
  private hostProblems: Check[] = [];
  /** The entries a link dropdown offers, per category (paired-links.ts), read when an item or weapon opens. */
  private links = new Map<string, EntryItem[]>();
  private saving = false;
  private readonly list = el('div', { class: 'ee-list-panel' });
  private readonly main = el('div', { class: 'ee-main' });
  private readonly status = el('p', { class: 'ee-status', role: 'status' });
  private header?: { badge: HTMLElement; save: HTMLButtonElement; discard: HTMLButtonElement; saveAs: HTMLButtonElement; blocked: HTMLElement };
  private checksBox?: HTMLElement;
  /** The "Test it" tab: its sample, settings and tries survive redraws (task CE5). */
  private readonly bench: TestBench;

  constructor(http: EditorHttp) {
    this.http = http;
    this.bench = new TestBench(http);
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
  /** Settles once the "Test it" tab shows the current entry. */
  get testReady(): Promise<void> { return this.bench.ready; }

  /** Whether leaving the current entry is fine (no changes, or the GM agreed to drop them). */
  async mayLeave(): Promise<boolean> {
    if (!this.unsaved()) return true;
    return ask(EDITOR_WORDS.leaveTitle, words(EDITOR_WORDS.leaveText, { name: this.entryName() }), EDITOR_WORDS.leaveYes, EDITOR_WORDS.stay);
  }

  /** Unsaved work: changes to the entry, or JSON typed in the expert view and not applied. */
  unsaved(): boolean { return !!this.model?.dirty() || this.jsonDraft !== undefined; }

  /** Drops every unsaved change (the GM agreed to leave without saving). */
  dropChanges(): void {
    this.jsonDraft = undefined;
    if (this.model?.dirty()) this.model.discard();
    else this.drawMain();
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
        if (active && this.unsaved()) pick.append(el('span', { class: 'ee-unsaved-mark' }, EDITOR_WORDS.unsavedMark));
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
    this.bench.forget();
    this.checks = [];
    this.hostProblems = [];
    this.jsonDraft = undefined;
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
    if (this.model?.id !== model.id || this.model.category !== model.category) this.bench.forget();
    this.model = model;
    this.category = model.category;
    this.expanded.clear();
    this.hostProblems = [];
    this.jsonDraft = undefined;
    this.source = automationSources(model.entry)[0]?.pointer ?? '/automation';
    this.unsubscribe = model.onChange(change => this.changed(change));
    this.runChecks();
    this.drawList();
    this.drawMain();
    void this.loadLinks();
  }

  /** Reads the entries the opened entry can link to (its dropdown and its check), then draws them. */
  private async loadLinks(): Promise<void> {
    const model = this.model;
    const side = model && PAIRS[model.category];
    if (!side) return;
    try {
      this.links.set(side.other, await listEntries(this.http, side.other));
    } catch {
      this.links.delete(side.other);
    }
    if (this.model !== model) return;
    this.runChecks();
    this.drawMain();
  }

  private changed(change: ModelChange): void {
    this.hostProblems = [];
    this.runChecks();
    if (change.structural && this.model) {
      // Task CE7: the chosen automation follows its feature or spell when parts are added, moved or removed.
      this.source = followSource(this.model.entry, this.source, this.sourceHolder?.owner, this.sourceHolder?.entry === this.model.entry);
    }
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
    const side = PAIRS[model.category];
    if (side) {
      const label = BASICS_FIELDS[model.category]?.find(field => field.kind === 'link')?.label ?? side.field;
      this.checks.push(...linkChecks(model, this.links.get(side.other), label,
        () => this.applyLink(model.category, model.id, undefined, linkOf(model.original, side.field), '')));
    }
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
      ['test', EDITOR_WORDS.tabTest], ...this.expert || this.jsonDraft !== undefined ? [['json', EDITOR_WORDS.tabJson] as [Tab, string]] : []];
    if (this.tab === 'json' && !this.expert && this.jsonDraft === undefined) this.tab = 'basics';
    const tabBar = el('div', { class: 'ee-tabs', role: 'tablist' });
    tabBar.setAttribute('aria-label', EDITOR_WORDS.title);
    for (const [id, label] of tabs) {
      const tab = focusKey(button(label, () => { this.tab = id; this.drawMain(); }, { class: `ee-tab${id === this.tab ? ' active' : ''}` }), `tab#${id}`);
      tab.setAttribute('role', 'tab');
      tab.setAttribute('aria-selected', String(id === this.tab));
      tab.dataset.tab = id;
      tab.addEventListener('keydown', event => {
        const index = tabs.findIndex(([item]) => item === this.tab);
        const next = isArrow(event as KeyboardEvent, 'ArrowRight') ? tabs[(index + 1) % tabs.length]
          : isArrow(event as KeyboardEvent, 'ArrowLeft') ? tabs[(index + tabs.length - 1) % tabs.length] : undefined;
        if (next) { this.tab = next[0]; this.drawMain(); findByData(this.element, 'focus', `tab#${next[0]}`)?.focus(); }
      });
      tabBar.append(tab);
    }
    const content = el('div', { class: 'ee-content', role: 'tabpanel' });
    this.sourceHolder = { entry: model.entry, owner: sourceOwner(model.entry, this.source) };
    switch (this.tab) {
      case 'basics': content.append(basicsTab({ model, live: this.live, links: category => this.links.get(category) })); break;
      case 'automation': content.append(automationTab({
        model, expert: this.expert, setExpert: on => this.setExpert(on), expanded: this.expanded, source: this.source,
        setSource: pointer => { this.source = pointer; this.drawMain(); }, live: this.live, refresh: () => this.drawMain(),
        example: type => this.example(type),
      })); break;
      case 'test': content.append(this.bench.element({ model, expert: this.expert, checks: () => this.currentChecks,
        goTo: check => this.goTo(check), live: this.live })); break;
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
    const dirty = this.unsaved();
    const errors = this.errors().length > 0;
    const draft = this.jsonDraft !== undefined;
    header.badge.hidden = !dirty;
    header.discard.disabled = !dirty || this.saving;
    header.save.disabled = !model.dirty() || errors || draft || this.saving;
    header.saveAs.disabled = errors || draft || this.saving;
    header.blocked.hidden = !errors && !draft;
    header.blocked.textContent = draft ? EDITOR_WORDS.jsonPending : EDITOR_WORDS.saveBlocked;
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
      if (check.action) actions.append(button(check.action.label, check.action.run, { class: 'link' }));
      if (check.rule || check.step) actions.append(button(check.step ? EDITOR_WORDS.goToStep : EDITOR_WORDS.goTo, () => this.goTo(check), { class: 'link' }));
      else if (check.pointer.startsWith('/name') || check.pointer === '' || LINK_POINTERS.has(check.pointer) || PART_POINTER.test(check.pointer)) actions.append(button(EDITOR_WORDS.goTo, () => { this.tab = 'basics'; this.drawMain(); }, { class: 'link' }));
      item.append(actions);
      list.append(item);
    }
    box.append(list, el('small', { class: 'ee-help' }, EDITOR_WORDS.checksHelp));
  }

  /** "Go to the step": opens the Automation tab at the check's automation, opens the step (and those around it) and focuses it. */
  goTo(check: Check): void {
    if (check.source) this.source = check.source;
    for (const step of stepChain(check.pointer)) this.expanded.add(step);
    // Behaviours start collapsed (task CE7): open every behaviour on the way to the check, an effect's own ones included.
    for (const match of check.pointer.matchAll(/\/rules\/\d+(?=\/|$)/g)) this.expanded.add(check.pointer.slice(0, match.index! + match[0].length));
    this.tab = 'automation';
    this.drawMain();
    const target = check.step ?? check.rule;
    const node = target ? findByData(this.main, 'pointer', target) : undefined;
    node?.scrollIntoView?.({ block: 'center' } as ScrollIntoViewOptions);
    node?.focus();
  }

  private examples = new Map<string, Promise<string | undefined>>();

  /** What the step picker's catalog example does with a step: the example entry's name and that step's summary. */
  example(type: string): Promise<string | undefined> {
    const descriptor = Object.hasOwn(STEPS, type) ? STEPS[type] : undefined;
    if (!descriptor?.example) return Promise.resolve(undefined);
    let pending = this.examples.get(type);
    if (!pending) {
      const { category, entry: id } = descriptor.example;
      pending = loadEntry(this.http, category, id).then(loaded => exampleWords(loaded.entry, type)).catch(() => undefined);
      this.examples.set(type, pending);
    }
    return pending;
  }

  setExpert(on: boolean): void {
    if (this.expert === on) return;
    this.expert = on;
    this.drawMain();
  }

  private jsonTab(model: EntryModel): HTMLElement {
    const current = () => JSON.stringify(model.entry, null, 1);
    const area = focusKey(el('textarea', { class: 'ee-json', rows: 28, value: this.jsonDraft ?? current() }), 'json#text');
    area.setAttribute('aria-label', EDITOR_WORDS.tabJson);
    area.spellcheck = false;
    // Typed JSON is unsaved work until it is applied or reset: it survives redraws and counts for the unsaved badge.
    area.addEventListener('input', () => {
      const before = this.jsonDraft !== undefined;
      this.jsonDraft = area.value === current() ? undefined : area.value;
      if (before !== (this.jsonDraft !== undefined)) { this.updateHeader(); this.drawEntryMark(); }
    });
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
      this.jsonDraft = undefined;
      model.replace(parsed);
      this.status.textContent = EDITOR_WORDS.jsonApplied;
    }, { class: 'primary' });
    const revert = button(EDITOR_WORDS.jsonRevert, () => {
      area.value = current();
      problems.replaceChildren();
      this.jsonDraft = undefined;
      this.drawMain();
    });
    return el('div', { class: 'ee-json-tab' }, el('p', { class: 'ee-help' }, EDITOR_WORDS.jsonHelp), area, problems, el('div', { class: 'acts' }, revert, apply));
  }

  // ---------------------------------------------------------------------------------------------------------- saving

  async discard(): Promise<void> {
    if (!this.model || !this.unsaved()) return;
    if (!await ask(EDITOR_WORDS.discardTitle, words(EDITOR_WORDS.discardText, { name: this.entryName() }), EDITOR_WORDS.discardYes, EDITOR_WORDS.cancel)) return;
    this.dropChanges();
  }

  /** Save: overwrites the entry from the revision it was opened at. */
  async save(): Promise<void> {
    const model = this.model;
    if (!model || this.saving || !model.dirty() || this.errors().length) return;
    if (this.jsonDraft !== undefined) { this.status.textContent = EDITOR_WORDS.jsonPending; return; }
    this.saving = true;
    this.updateHeader();
    this.status.textContent = EDITOR_WORDS.saving;
    const entry = model.toSave();
    const side = PAIRS[model.category];
    const before = side && linkOf(model.original, side.field), after = side && linkOf(entry, side.field);
    const result = await saveEntry(this.http, model.category, model.id, model.revision, entry);
    this.saving = false;
    // The GM may have opened another entry meanwhile: an answer about the previous one changes nothing on screen.
    if (this.model !== model) {
      if (result.status === 'saved') model.saved(entry, result.revision);
      if (result.status === 'saved' && before !== after) await this.applyLink(model.category, model.id, before, after, EDITOR_WORDS.saved);
      return;
    }
    switch (result.status) {
      case 'saved':
        model.saved(entry, result.revision);
        this.status.textContent = EDITOR_WORDS.saved;
        void this.refreshList();
        // The other side of a changed link follows only once this entry is saved.
        if (before !== after) await this.applyLink(model.category, model.id, before, after, EDITOR_WORDS.saved);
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

  /**
   * Writes the other entries of a changed link (paired-links.ts) and reports each in the status after `lead` ("Saved."). A write
   * that fails leaves this entry saved; the status says so and offers "Try again", which finishes the rest.
   */
  private async applyLink(category: string, id: string, before: string | undefined, after: string | undefined, lead: string): Promise<void> {
    this.status.replaceChildren([lead, LINK_WORDS.updating].filter(Boolean).join(' '));
    const reports = await reconcileLink(this.http, category, id, before, after);
    this.showLinkReports(lead, reports, () => this.applyLink(category, id, before, after, lead));
    if (this.model?.category === category && this.model.id === id) await this.loadLinks();
  }

  private showLinkReports(lead: string, reports: readonly LinkReport[], retry: () => unknown): void {
    const failed = reports.some(report => !report.ok);
    const text = [lead, ...reports.map(report => report.text), ...failed ? [LINK_WORDS.failedHint] : []].filter(Boolean).join(' ');
    this.status.replaceChildren(text);
    if (failed) this.status.append(' ', button(LINK_WORDS.tryAgain, retry, { class: 'link' }));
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

  private async createFrom(name: string, entry: Record<string, unknown>, note?: string): Promise<string | undefined> {
    const result = await saveAsNew(this.http, this.category, name, entry);
    const kind = CATEGORY_KIND[this.category] ?? this.category;
    if (result.status === 'conflict') return words(EDITOR_WORDS.nameTaken, { kind });
    if (result.status === 'invalid' || result.status === 'failed') return words(EDITOR_WORDS.failed, { message: result.message });
    // The changes now live in the new entry; the original stays as it was.
    if (this.model) this.dropChanges();
    const category = this.category;
    await this.refreshList();
    const opened = await this.openEntry(category, result.id, true);
    // When the new entry cannot be opened, the load failure stays on screen (it was saved all the same).
    const saved = [words(EDITOR_WORDS.savedAs, { name }), note].filter(Boolean).join(' ');
    const lead = opened ? saved : `${saved} ${this.status.textContent ?? ''}`.trim();
    this.status.textContent = lead;
    // A link the GM picked for the copy: the linked entry now points back to it (and leaves the one it pointed at before).
    const side = PAIRS[category];
    const link = side && linkOf(entry, side.field);
    if (link !== undefined) await this.applyLink(category, result.id, undefined, link, lead);
    return undefined;
  }

  /** Save as new…: a separate entry from the working copy under a new name; the original stays as it was. */
  async saveAsNew(): Promise<boolean> {
    const model = this.model;
    if (!model || this.errors().length) return false;
    const kind = CATEGORY_KIND[model.category] ?? model.category;
    return this.askName(EDITOR_WORDS.saveAsTitle, words(EDITOR_WORDS.saveAsText, { kind, name: this.entryName() }), EDITOR_WORDS.saveAsNew.replace('…', ''),
      '', name => {
        // A copied link stays with the original (a weapon goes with one item): the copy is saved without it. A link the GM
        // picked before Save as new (different from the saved one) goes with the copy, as with Save.
        const entry = model.toSave();
        const side = PAIRS[model.category];
        const link = side && linkOf(entry, side.field);
        const copied = side !== undefined && link !== undefined && link === linkOf(model.original, side.field);
        if (copied) delete entry[side.field];
        return this.createFrom(name, entry, copied ? LINK_WORDS.copyNotLinked[model.category as 'items' | 'weapons'] : undefined);
      });
  }

  /** + New entry: an entry with only a name, then opened for editing. */
  async newEntry(): Promise<boolean> {
    if (!this.category || !await this.mayLeave()) return false;
    const kind = CATEGORY_KIND[this.category] ?? this.category;
    return this.askName(EDITOR_WORDS.newTitle, words(EDITOR_WORDS.newText, { kind }), EDITOR_WORDS.newEntry.replace('+ ', ''), '',
      name => this.createFrom(name, { id: 'new-entry', name }));
  }
}
