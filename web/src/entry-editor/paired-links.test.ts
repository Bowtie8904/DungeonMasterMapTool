// Task CE7: linked item and weapon in the entry editor, against an in-memory host (CE3 endpoints): the Basics dropdowns, the writes
// that keep both sides agreeing after Save and Save as new, a refused write (409) that leaves the main save in place, and the check.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, openDialog, settle, type FakeDom, type FakeElement } from '../automation-v2/test-dom';
import { EntryEditor } from './entry-editor';
import type { EditorHttp } from './host-api';

type Entry = Record<string, unknown>;

function catalog(): Record<string, Record<string, Entry>> {
  return {
    items: {
      torch: { id: 'torch', name: 'Torch', pairedWeapon: 'torch', text: 'An ordinary torch.' },
      lantern: { id: 'lantern', name: 'Lantern', text: 'A lantern.' },
      rope: { id: 'rope', name: 'Rope', pairedWeapon: 'whip', text: 'Rope.' },
    },
    weapons: {
      torch: { id: 'torch', name: 'Torch', tier: 1, pairedItem: 'torch', weapon: { slot: 'secondary' } },
      club: { id: 'club', name: 'Club', tier: 1, weapon: { slot: 'primary' } },
      whip: { id: 'whip', name: 'Whip', tier: 1, weapon: { slot: 'primary' } },
    },
  };
}

function host(refuse: (method: string, url: string) => boolean = () => false) {
  const data = catalog();
  const revisions = new Map<string, number>();
  const puts: Array<{ url: string; entry: Entry }> = [];
  const http: EditorHttp = async (method, url, body) => {
    if (url === '/api/compendium') return { status: 200, body: { categories: [{ category: 'items', label: 'Items', count: 3 }, { category: 'weapons', label: 'Weapons', count: 3 }] } };
    const list = /^\/api\/compendium\/([\w-]+)$/.exec(url);
    if (list) return { status: 200, body: { entries: Object.values(data[list[1]] ?? {}).map(entry => structuredClone(entry)) } };
    const one = /^\/api\/dm\/catalog\/([\w-]+)\/entries(?:\/([\w-]+))?$/.exec(url);
    if (!one) return { status: 404, body: { error: 'Not found' } };
    const [, category, id] = one;
    const key = `${category}/${id}`;
    if (method === 'GET') {
      const entry = data[category][id!];
      return entry ? { status: 200, body: { id, revision: `r${revisions.get(key) ?? 0}`, entry: structuredClone(entry) } } : { status: 404, body: { error: 'No such entry' } };
    }
    if (refuse(method, url)) return { status: 409, body: { error: 'Changed meanwhile' } };
    if (method === 'PUT') {
      const sent = body as { revision: string; entry: Entry };
      if (sent.revision !== `r${revisions.get(key) ?? 0}`) return { status: 409, body: { error: 'Changed meanwhile' } };
      data[category][id!] = structuredClone(sent.entry);
      revisions.set(key, (revisions.get(key) ?? 0) + 1);
      puts.push({ url, entry: structuredClone(sent.entry) });
      return { status: 200, body: { id, revision: `r${revisions.get(key)}` } };
    }
    const sent = body as { name: string; entry: Entry };
    const newId = sent.name.toLowerCase().replace(/[^a-z0-9]+/g, '-');
    data[category][newId] = { ...structuredClone(sent.entry), id: newId, name: sent.name };
    return { status: 200, body: { id: newId, revision: 'r0' } };
  };
  return { http, data, puts };
}

const byFocus = (root: FakeElement, key: string) => root.all().find(node => node.dataset.focus === key)!;
async function pick(root: FakeElement, key: string, value: string): Promise<void> {
  const control = byFocus(root, key);
  control.value = value;
  await control.dispatch('change');
}

describe('linked item and weapon', () => {
  let dom: FakeDom;
  beforeEach(() => { dom = installFakeDom(); });
  afterEach(() => { vi.unstubAllGlobals(); });

  async function open(category: string, id: string, refuse?: Parameters<typeof host>[0]) {
    const mock = host(refuse);
    const editor = new EntryEditor(mock.http);
    await editor.start();
    const root = editor.element as unknown as FakeElement;
    dom.body.append(root);
    expect(await editor.openEntry(category, id)).toBe(true);
    await settle();
    return { ...mock, editor, root };
  }
  const status = (root: FakeElement) => root.querySelector('.ee-status')!.text();

  it('offers the other category by name and writes nothing until a weapon is picked', async () => {
    const { root, editor, puts } = await open('items', 'lantern');
    const control = byFocus(root, '/pairedWeapon');
    expect(control.querySelectorAll('option').map(option => option.text())).toEqual(['None', 'Club', 'Torch', 'Whip']);
    expect(control.value).toBe('');
    expect(root.text()).toContain('Each one the character owns also gives them this weapon to equip.');
    expect(editor.current?.dirty()).toBe(false);
    expect(puts).toEqual([]);
    // A weapon offers the items.
    await editor.openEntry('weapons', 'club');
    await settle();
    expect(byFocus(root, '/pairedItem').querySelectorAll('option').map(option => option.text())).toEqual(['None', 'Lantern', 'Rope', 'Torch']);
  });

  it('links a weapon to an item on Save and writes the weapon back', async () => {
    const { root, data, puts } = await open('items', 'lantern');
    await pick(root, '/pairedWeapon', 'club');
    await root.buttons('Save')[0].click();
    await settle();
    expect(data.items.lantern.pairedWeapon).toBe('club');
    expect(data.weapons.club.pairedItem).toBe('lantern');
    expect(puts.map(put => put.url)).toEqual(['/api/dm/catalog/items/entries/lantern', '/api/dm/catalog/weapons/entries/club']);
    expect(status(root)).toBe('Saved. Also linked “Club” (weapon) back to this item.');
  });

  it('changing to another weapon unlinks the old one, and a weapon taken from another item unlinks that item', async () => {
    const { root, data } = await open('items', 'torch');
    await pick(root, '/pairedWeapon', 'whip');
    await root.buttons('Save')[0].click();
    await settle();
    expect(data.items.torch.pairedWeapon).toBe('whip');
    expect(data.weapons.torch).not.toHaveProperty('pairedItem');
    expect(data.weapons.whip.pairedItem).toBe('torch');
    // Rope linked the whip one way; a weapon pairs with one item only.
    expect(data.items.rope).not.toHaveProperty('pairedWeapon');
    expect(status(root)).toBe('Saved. Also removed the link back from “Torch” (weapon). Also unlinked “Rope” (item): “Whip” can be linked to one item only.'
      + ' Also linked “Whip” (weapon) back to this item.');
  });

  it('clearing the link removes both sides', async () => {
    const { root, data } = await open('weapons', 'torch');
    await pick(root, '/pairedItem', '');
    await root.buttons('Save')[0].click();
    await settle();
    expect(data.weapons.torch).not.toHaveProperty('pairedItem');
    expect(data.items.torch).not.toHaveProperty('pairedWeapon');
    expect(Object.keys(data.items.torch)).toEqual(['id', 'name', 'text']);
    expect(status(root)).toBe('Saved. Also removed the link back from “Torch” (item).');
  });

  it('reports a refused write back, keeps the main save, and tries again', async () => {
    let refuse = true;
    const { root, data, editor } = await open('items', 'lantern', (method, url) => refuse && method === 'PUT' && url.includes('/weapons/'));
    await pick(root, '/pairedWeapon', 'club');
    await root.buttons('Save')[0].click();
    await settle();
    expect(data.items.lantern.pairedWeapon).toBe('club');
    expect(editor.current?.dirty()).toBe(false);
    expect(data.weapons.club).not.toHaveProperty('pairedItem');
    expect(status(root)).toContain('Could not update “Club” (weapon): it was changed elsewhere meanwhile.');
    expect(status(root)).toContain('This entry is saved');
    // Until then the check says the link is one way.
    expect(editor.currentChecks.map(check => check.message)).toContain('“Club” (weapon) does not link back to this item, so characters cannot use the pair.');
    refuse = false;
    await root.querySelector('.ee-status')!.buttons('Try again')[0].click();
    await settle();
    expect(data.weapons.club.pairedItem).toBe('lantern');
    expect(status(root)).toBe('Saved. Also linked “Club” (weapon) back to this item.');
    expect(editor.currentChecks).toEqual([]);
  });

  it('checks a one-way link and fixes it by linking back', async () => {
    const { root, data, editor } = await open('items', 'rope');
    const check = editor.currentChecks.find(item => item.pointer === '/pairedWeapon')!;
    expect(check).toMatchObject({ severity: 'warning', place: 'Linked weapon' });
    expect(root.querySelector('.ee-checks')!.text()).toContain('“Whip” (weapon) does not link back to this item');
    await root.querySelector('.ee-checks')!.buttons('Link it back')[0].click();
    await settle();
    expect(data.weapons.whip.pairedItem).toBe('rope');
    expect(editor.currentChecks).toEqual([]);
    expect(status(root)).toBe('Also linked “Whip” (weapon) back to this item.');
  });

  it('checks a link to a missing entry and fixes it by clearing the link', async () => {
    const mock = host();
    mock.data.items.lantern.pairedWeapon = 'gone';
    const editor = new EntryEditor(mock.http);
    await editor.start();
    const root = editor.element as unknown as FakeElement;
    dom.body.append(root);
    await editor.openEntry('items', 'lantern');
    await settle();
    expect(byFocus(root, '/pairedWeapon').querySelectorAll('option').at(-1)!.text()).toBe('A weapon that no longer exists');
    expect(editor.currentChecks.map(check => check.message)).toEqual(['This links to a weapon that no longer exists, so characters get no weapon from it.']);
    await root.querySelector('.ee-checks')!.buttons('Clear the link')[0].click();
    expect(editor.current?.entry).not.toHaveProperty('pairedWeapon');
    await root.buttons('Save')[0].click();
    await settle();
    expect(mock.data.items.lantern).not.toHaveProperty('pairedWeapon');
    expect(mock.puts).toHaveLength(1);
  });

  it('Save as new of a linked entry leaves the link with the original and says the copy is not linked', async () => {
    const { root, data, editor, puts } = await open('items', 'torch');
    await root.buttons('Save as new…')[0].click();
    const dialog = openDialog(dom.body as unknown as FakeElement, 'Save as a new entry')!;
    dialog.querySelector('input')!.value = 'Blessed Torch';
    await dialog.buttons('Save as new')[0].click();
    await settle();
    expect(editor.current?.id).toBe('blessed-torch');
    expect(data.items['blessed-torch']).not.toHaveProperty('pairedWeapon');
    expect(data.items.torch.pairedWeapon).toBe('torch');
    expect(data.weapons.torch.pairedItem).toBe('torch');
    expect(puts).toEqual([]);
    expect(status(root)).toBe('Saved as “Blessed Torch”. The copy is not linked to a weapon; pick one under Linked weapon if it should give one.');
    expect(editor.currentChecks).toEqual([]);
  });

  it('Save as new with a weapon the GM picked links the new entry, after it is created', async () => {
    const { root, data, editor } = await open('items', 'lantern');
    await pick(root, '/pairedWeapon', 'club');
    await root.buttons('Save as new…')[0].click();
    const dialog = openDialog(dom.body as unknown as FakeElement, 'Save as a new entry')!;
    dialog.querySelector('input')!.value = 'Blessed Lantern';
    await dialog.buttons('Save as new')[0].click();
    await settle();
    expect(editor.current?.id).toBe('blessed-lantern');
    expect(data.items['blessed-lantern'].pairedWeapon).toBe('club');
    expect(data.weapons.club.pairedItem).toBe('blessed-lantern');
    expect(data.items.lantern).not.toHaveProperty('pairedWeapon');
    expect(status(root)).toBe('Saved as “Blessed Lantern”. Also linked “Club” (weapon) back to this item.');
  });
});
