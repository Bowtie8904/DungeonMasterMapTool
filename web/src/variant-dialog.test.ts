import { afterEach, describe, expect, it, vi } from 'vitest';
import { openVariantDialog } from './variant-dialog';
import type { CatalogObject } from './catalog-fields';

type Listener = (event: { preventDefault(): void }) => unknown;

/** The few DOM features the dialog uses. */
class Element {
  className = '';
  textContent = '';
  value = '';
  disabled = false;
  ariaLabel = '';
  isConnected = true;
  open = false;
  children: Element[] = [];
  listeners = new Map<string, Listener[]>();
  classList = { toggle: vi.fn() };
  style = { cssText: '' };
  focus = vi.fn();
  select = vi.fn();
  constructor(readonly tagName: string) {}
  append(...nodes: Array<Element | string>): void {
    for (const node of nodes) {
      if (typeof node === 'string') this.textContent += node;
      else this.children.push(node);
    }
  }
  replaceChildren(...nodes: Array<Element | string>): void { this.children = []; this.append(...nodes); }
  addEventListener(type: string, listener: Listener): void { this.listeners.set(type, [...(this.listeners.get(type) ?? []), listener]); }
  showModal(): void { this.open = true; }
  close(): void { this.open = false; for (const listener of this.listeners.get('close') ?? []) void listener({ preventDefault() {} }); }
  remove(): void { this.isConnected = false; }
  all(): Element[] { return [this, ...this.children.flatMap(child => child.all())]; }
  querySelector(tag: string): Element | null { return this.all().find(node => node !== this && node.tagName === tag) ?? null; }
}

afterEach(() => vi.unstubAllGlobals());

function fixture() {
  const body = new Element('body');
  vi.stubGlobal('document', { body, activeElement: null, createElement: (tag: string) => new Element(tag) });
  vi.stubGlobal('HTMLElement', Element);
  return body;
}

const catalog = {
  revision: 'r1',
  file: {
    format: 'dmmap-daggerheart', version: 2, category: 'items', label: 'Items',
    entries: [{ id: 'torch', name: 'Torch', text: 'Light.' }, { id: 'rope', name: 'Rope', text: 'Fifty feet.' }],
  },
};

function respond(body: unknown): Response {
  return { ok: true, json: async () => body } as unknown as Response;
}

async function open(post: (data: CatalogObject) => unknown) {
  const body = fixture();
  const calls: Array<{ url: string; data?: CatalogObject; method?: string }> = [];
  const request = vi.fn(async (url: string, data?: CatalogObject, method?: string) => {
    calls.push({ url, data, method });
    if (!data) return respond(catalog);
    return respond(post(data));
  });
  const saved = vi.fn();
  await openVariantDialog(request, 'items', 'torch', saved);
  const nodes = body.all();
  const name = nodes.find(node => node.ariaLabel === 'Name of the new item')!;
  const form = nodes.find(node => node.tagName === 'form')!;
  const status = nodes.find(node => node.className === 'error')!;
  const dialog = nodes.find(node => node.tagName === 'dialog')!;
  const submit = async () => { for (const listener of form.listeners.get('submit') ?? []) await listener({ preventDefault() {} }); };
  return { calls, saved, name, status, dialog, submit };
}

describe('Customize copy (task CE3: Save as new)', () => {
  it('saves the copy through the Save as new endpoint with its name and closes', async () => {
    const view = await open(() => ({ id: 'torch-custom', file: 'items/torch-custom.json', revision: 'r2' }));
    expect(view.name.value).toBe('Torch (custom)');
    view.name.value = '  Bright Torch ';
    await view.submit();
    const posts = view.calls.filter(call => call.data);
    expect(posts).toHaveLength(1);
    expect(posts[0].url).toBe('/api/dm/catalog/items/entries');
    expect(posts[0].method).toBe('POST');
    expect(posts[0].data?.name).toBe('Bright Torch');
    const entry = posts[0].data?.entry as CatalogObject;
    expect(entry).toMatchObject({ name: 'Bright Torch', variantOf: 'torch', text: 'Light.' });
    expect(view.calls.some(call => call.method === 'PUT')).toBe(false);
    expect(view.saved).toHaveBeenCalledWith('Bright Torch');
    expect(view.dialog.open).toBe(false);
  });

  it('requires a name that is unique in the category before asking the host', async () => {
    const view = await open(() => ({}));
    for (const taken of ['', '   ', ' rope ']) {
      view.name.value = taken;
      await view.submit();
      expect(view.status.textContent).not.toBe('');
    }
    expect(view.calls.filter(call => call.data)).toHaveLength(0);
    expect(view.dialog.open).toBe(true);
  });

  it('shows the host refusal (a name taken meanwhile) and stays open', async () => {
    const view = await open(() => { throw new Error('"Lantern" already exists in the items catalog. Choose another name.'); });
    view.name.value = 'Lantern';
    await view.submit();
    expect(view.status.textContent).toBe('"Lantern" already exists in the items catalog. Choose another name.');
    expect(view.saved).not.toHaveBeenCalled();
    expect(view.dialog.open).toBe(true);
  });
});
