// Task CE6: "Save as new…" on a copy of a real maintained entry, in every category, against a host that behaves like CE3's create
// endpoint (name required and unique ignoring case, id from the name with `-2` on a clash, the validator on the result): the name
// must be refused while it is taken, the new entry must get its own id and validate, and the original must stay untouched.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, openDialog, settle, type FakeDom, type FakeElement } from '../test-support/fake-dom';
import { CATEGORIES } from '../automation-v2/schema';
import { validateEntry } from './checks';
import { EntryEditor } from './entry-editor';
import type { EditorHttp } from './host-api';
import { EntryModel } from './model';
import { catalogFiles } from '../test-support/entry-catalog';

/** CatalogFiles.idFromName. */
const idFromName = (name: string) => name.normalize('NFD').replace(/\p{M}+/gu, '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 100);

describe('Save as new on a copy of a maintained entry', () => {
  let dom: FakeDom;
  beforeEach(() => { dom = installFakeDom(); });
  afterEach(() => { vi.unstubAllGlobals(); });

  for (const category of CATEGORIES) {
    it(`copies a ${category} entry under a new name and id`, async () => {
      const files = catalogFiles().filter(file => file.category === category);
      const source = files.find(file => file.entry.automation !== undefined || Array.isArray(file.entry.features)) ?? files[0];
      const taken = new Map(files.map(file => [String(file.entry.id), String(file.entry.name)]));
      const writes: Array<{ method: string; url: string; body: { name?: string; entry: Record<string, unknown> } }> = [];
      const created = new Map<string, Record<string, unknown>>();
      const http: EditorHttp = async (method, url, body) => {
        if (url === '/api/compendium') return { status: 200, body: { categories: [{ category, label: category, count: files.length }] } };
        if (url === `/api/compendium/${category}`)
          return { status: 200, body: { entries: [...files.map(file => ({ id: file.entry.id, name: file.entry.name })), ...[...created.values()].map(item => ({ id: item.id, name: item.name }))] } };
        const loaded = /\/entries\/([^/]+)$/.exec(url);
        if (method === 'GET' && loaded && created.has(loaded[1])) return { status: 200, body: { id: loaded[1], revision: 'new', entry: created.get(loaded[1]) } };
        if (method === 'POST' && url === `/api/dm/catalog/${category}/entries`) {
          const request = body as { name: string; entry: Record<string, unknown> };
          writes.push({ method, url, body: structuredClone(request) });
          const name = request.name.trim();
          if ([...taken.values()].some(existing => existing.trim().toLowerCase() === name.toLowerCase())) return { status: 409, body: { error: `"${name}" already exists` } };
          let id = idFromName(name) || 'entry';
          for (let n = 2; taken.has(id) || files.some(file => file.stem.toLowerCase() === id); n++) id = `${idFromName(name)}-${n}`;
          const saved = { ...request.entry, id, name };
          const diagnostics = validateEntry(category, saved);
          if (diagnostics.length) return { status: 400, body: { error: 'rejected', diagnostics } };
          taken.set(id, name);
          created.set(id, saved);
          return { status: 200, body: { id, revision: 'new', file: `${category}/${id}.json` } };
        }
        // Task CE7: an item or weapon also reads the other category's list (its "Linked" dropdown); a read, not a write.
        const other = /^\/api\/compendium\/([\w-]+)$/.exec(url);
        if (method === 'GET' && other)
          return { status: 200, body: { entries: catalogFiles().filter(file => file.category === other[1]).map(file => file.entry) } };
        writes.push({ method, url, body: body as never });
        return { status: 404, body: { error: 'not used' } };
      };
      const editor = new EntryEditor(http);
      await editor.start();
      const root = editor.element as unknown as FakeElement;
      dom.body.append(root);
      editor.useModel(new EntryModel(category, String(source.entry.id), 'revision', structuredClone(source.entry)));
      // The copy is the working entry as it is (an unsaved edit would travel with it).
      const edited = structuredClone(editor.current!.entry);

      await root.buttons('Save as new…')[0].click();
      const dialog = openDialog(dom.body as unknown as FakeElement, 'Save as a new entry')!;
      const input = dialog.querySelector('input')!;
      // The original's own name (in other letters) is taken, and so is an empty name.
      input.value = '';
      await dialog.buttons('Save as new')[0].click();
      expect(dialog.querySelector('.ee-error')!.text()).not.toBe('');
      input.value = ` ${String(source.entry.name).toUpperCase()} `;
      await dialog.buttons('Save as new')[0].click();
      expect(dialog.querySelector('.ee-error')!.text()).toContain('already exists');
      expect(writes).toEqual([]);

      const newName = `${source.entry.name} (House copy)`;
      input.value = newName;
      await dialog.buttons('Save as new')[0].click();
      await settle();

      expect(writes).toHaveLength(1);
      const [id] = [...created.keys()];
      expect(id).toBeTruthy();
      expect(id).not.toBe(source.entry.id);
      expect(editor.current?.id).toBe(id);
      expect(editor.current?.dirty()).toBe(false);
      const copy = created.get(id)!;
      expect(copy.name).toBe(newName);
      expect(validateEntry(category, copy)).toEqual([]);
      // Nothing but the id and the name differs, and the key order is the original's.
      expect(JSON.stringify(copy)).toBe(JSON.stringify({ ...edited, id, name: newName }));
      expect(Object.keys(copy)).toEqual(Object.keys(source.entry));
      // The original is where it was.
      expect(taken.get(String(source.entry.id))).toBe(String(source.entry.name));
    }, 30_000);
  }
});
