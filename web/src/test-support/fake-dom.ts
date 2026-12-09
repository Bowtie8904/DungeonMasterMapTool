// Minimal DOM for UI tests (vitest runs in node). Not imported by production code.

import { vi } from 'vitest';

type Listener = (event: FakeEvent) => unknown;
export interface FakeEvent { type: string; target: FakeElement; preventDefault(): void; stopPropagation(): void }

const ATTRIBUTE_PROPERTIES: Record<string, keyof FakeElement> = { 'aria-label': 'ariaLabel', role: 'role', type: 'type', name: 'name', open: 'open' };

function compoundMatches(node: FakeElement, compound: string): boolean {
  const tag = /^[a-z][a-z0-9-]*/i.exec(compound)?.[0];
  if (tag && tag !== node.tag) return false;
  for (const [, name] of compound.matchAll(/\.([\w-]+)/g)) if (!node.classList.contains(name)) return false;
  for (const [, name, value] of compound.matchAll(/\[([\w-]+)(?:="([^"]*)")?\]/g)) {
    const actual = node.getAttribute(name);
    if (actual === null || value !== undefined && actual !== value) return false;
  }
  return true;
}

export class FakeElement {
  className = '';
  private own = '';
  value = '';
  checked = false;
  disabled = false;
  hidden = false;
  readOnly = false;
  draggable = false;
  open = false;
  ariaLabel = '';
  ariaPressed = '';
  ariaHidden = '';
  title = '';
  type = '';
  name = '';
  role = '';
  min = '';
  max = '';
  step = '';
  scrollTop = 0;
  tabIndex = 0;
  placeholder = '';
  clientWidth = 0;
  clientHeight = 0;
  style = { cssText: '', setProperty: () => {} };
  dataset: Record<string, string> = {};
  attributes: Record<string, string> = {};
  children: Array<FakeElement | string> = [];
  parent: FakeElement | null = null;
  listeners = new Map<string, Listener[]>();
  classList = {
    toggle: (name: string, force?: boolean) => {
      const names = new Set(this.className.split(' ').filter(Boolean));
      if (force ?? !names.has(name)) names.add(name); else names.delete(name);
      this.className = [...names].join(' ');
    },
    add: (...names: string[]) => names.forEach(name => this.classList.toggle(name, true)),
    remove: (...names: string[]) => names.forEach(name => this.classList.toggle(name, false)),
    contains: (name: string) => this.className.split(' ').includes(name),
  };
  constructor(readonly tag: string) {}

  get textContent(): string { return this.text(); }
  set textContent(value: string) { this.replaceChildren(); this.own = value ?? ''; }
  get valueAsNumber(): number { return this.value.trim() === '' ? NaN : Number(this.value); }
  set valueAsNumber(value: number) { this.value = String(value); }
  get isConnected(): boolean { return true; }
  get ownerDocument(): unknown { return document; }
  get childElementCount(): number { return this.elements().length; }
  get firstElementChild(): FakeElement | null { return this.elements()[0] ?? null; }
  get parentElement(): FakeElement | null { return this.parent; }

  private elements(): FakeElement[] { return this.children.filter((child): child is FakeElement => typeof child !== 'string'); }
  private adopt(children: Array<FakeElement | string>): Array<FakeElement | string> {
    for (const child of children) if (typeof child !== 'string') { child.remove(); child.parent = this; }
    return children;
  }
  append(...children: Array<FakeElement | string>): void { this.children.push(...this.adopt(children)); }
  prepend(...children: Array<FakeElement | string>): void { this.children.unshift(...this.adopt(children)); }
  insertBefore(child: FakeElement, before: FakeElement | null): void {
    this.adopt([child]);
    const index = before ? this.children.indexOf(before) : -1;
    if (index < 0) this.children.push(child); else this.children.splice(index, 0, child);
  }
  replaceChildren(...children: Array<FakeElement | string>): void {
    for (const child of this.elements()) child.parent = null;
    this.own = '';
    this.children = [];
    this.append(...children);
  }
  remove(): void {
    if (!this.parent) return;
    const index = this.parent.children.indexOf(this);
    if (index >= 0) this.parent.children.splice(index, 1);
    this.parent = null;
  }
  contains(node: FakeElement | null): boolean {
    for (let current = node; current; current = current.parent) if (current === this) return true;
    return false;
  }

  setAttribute(name: string, value: string): void {
    this.attributes[name] = value;
    const property = ATTRIBUTE_PROPERTIES[name];
    if (property) (this as unknown as Record<string, string>)[property] = value;
  }
  getAttribute(name: string): string | null {
    const property = ATTRIBUTE_PROPERTIES[name];
    const value = property ? (this as unknown as Record<string, string>)[property] : undefined;
    return value || (this.attributes[name] ?? null);
  }
  removeAttribute(name: string): void { delete this.attributes[name]; }

  addEventListener(type: string, handler: Listener, options?: boolean | { once?: boolean }): void {
    const once = typeof options === 'object' && options.once;
    const wrapped: Listener = once ? event => { this.removeEventListener(type, wrapped); return handler(event); } : handler;
    this.listeners.set(type, [...this.listeners.get(type) ?? [], wrapped]);
  }
  removeEventListener(type: string, handler: Listener): void {
    this.listeners.set(type, (this.listeners.get(type) ?? []).filter(item => item !== handler));
  }
  /** Runs the element's own listeners and waits for async handlers. */
  async dispatch(type: string, init: Record<string, unknown> = {}): Promise<void> {
    const event: FakeEvent = { type, target: this, preventDefault() {}, stopPropagation() {}, ...init };
    for (const handler of [...this.listeners.get(type) ?? []]) await handler(event);
  }
  dispatchEvent(event: { type: string }): boolean { void this.dispatch(event.type); return true; }
  selectionStart = 0;
  selectionEnd = 0;
  setSelectionRange(start: number, end: number): void { this.selectionStart = start; this.selectionEnd = end; }
  async click(): Promise<void> { if (!this.disabled) await this.dispatch('click'); }
  /** Toggles a checkbox like a user would and fires `change`. */
  async toggle(checked = !this.checked): Promise<void> {
    if (this.disabled) return;
    this.checked = checked;
    await this.dispatch('change');
  }
  showModal(): void { this.open = true; }
  close(): void {
    if (!this.open) return;
    this.open = false;
    void this.dispatch('close');
  }
  focus(): void { (document as unknown as { activeElement: unknown }).activeElement = this; }
  blur(): void {}
  select(): void {}
  scrollIntoView(): void {}
  setCustomValidity(): void {}
  reportValidity(): boolean { return true; }
  getBoundingClientRect(): { top: number; left: number; width: number; height: number; bottom: number; right: number } {
    return { top: 0, left: 0, width: 0, height: 0, bottom: 0, right: 0 };
  }

  matches(selector: string): boolean {
    return selector.split(',').some(part => {
      const compounds = part.trim().split(/\s+/);
      if (!compoundMatches(this, compounds.at(-1)!)) return false;
      let ancestor = this.parent;
      for (let i = compounds.length - 2; i >= 0; i--) {
        while (ancestor && !compoundMatches(ancestor, compounds[i])) ancestor = ancestor.parent;
        if (!ancestor) return false;
        ancestor = ancestor.parent;
      }
      return true;
    });
  }
  closest(selector: string): FakeElement | null {
    for (let current: FakeElement | null = this; current; current = current.parent) if (current.matches(selector)) return current;
    return null;
  }
  /** This element and every descendant element, in document order. */
  all(): FakeElement[] { return [this, ...this.elements().flatMap(child => child.all())]; }
  querySelectorAll(selector: string): FakeElement[] { return this.all().slice(1).filter(node => node.matches(selector)); }
  querySelector(selector: string): FakeElement | null { return this.querySelectorAll(selector)[0] ?? null; }
  /** Rendered text, including descendants. */
  text(): string { return this.own + this.children.map(child => typeof child === 'string' ? child : child.text()).join(''); }
  /** Descendant buttons with exactly this text. */
  buttons(text?: string): FakeElement[] { return this.querySelectorAll('button').filter(button => text === undefined || button.text() === text); }
}

export interface FakeDom { body: FakeElement; document: { activeElement: unknown } }

/** Installs the fake DOM globals. Undo with `vi.unstubAllGlobals()`. Native browser dialogs throw. */
export function installFakeDom(): FakeDom {
  const body = new FakeElement('body');
  const doc = {
    body, documentElement: new FakeElement('html'), activeElement: null as unknown,
    createElement: (tag: string) => new FakeElement(tag),
    createElementNS: (_namespace: string, tag: string) => new FakeElement(tag),
    createTextNode: (text: string) => text,
    addEventListener: () => {},
    removeEventListener: () => {},
    querySelector: (selector: string) => body.querySelector(selector),
    querySelectorAll: (selector: string) => body.querySelectorAll(selector),
  };
  vi.stubGlobal('document', doc);
  vi.stubGlobal('HTMLElement', FakeElement);
  vi.stubGlobal('Element', FakeElement);
  vi.stubGlobal('HTMLInputElement', class { static [Symbol.hasInstance](node: unknown): boolean { return node instanceof FakeElement && node.tag === 'input'; } });
  vi.stubGlobal('HTMLTextAreaElement', class { static [Symbol.hasInstance](node: unknown): boolean { return node instanceof FakeElement && node.tag === 'textarea'; } });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} unobserve(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => 0);
  for (const name of ['alert', 'confirm', 'prompt'])
    vi.stubGlobal(name, () => { throw new Error(`Native ${name}() must not be used`); });
  return { body, document: doc };
}

/** Lets pending promises settle (macrotask turns, without timer granularity). */
export async function settle(rounds = 25): Promise<void> {
  for (let i = 0; i < rounds; i++) await new Promise(resolve => setImmediate(resolve));
}

/** The open dialog with this accessible name, if any. */
export function openDialog(body: FakeElement, name?: string): FakeElement | undefined {
  return body.querySelectorAll('dialog').filter(dialog => dialog.open && (name === undefined || dialog.ariaLabel === name)).at(-1);
}
