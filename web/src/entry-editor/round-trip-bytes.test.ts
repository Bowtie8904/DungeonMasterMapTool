// Task CE6: the round-trip guarantee at the level of the file. Every maintained entry file is loaded the way the editor loads it
// (the host sends the parsed entry), saved through the same code path Save uses (`saveEntry`'s request body, JSON on the wire),
// and the text the host writes for it (`test-support/entry-file-format.ts`) must be the original file, byte for byte.
import { readFileSync } from 'node:fs';
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { CATEGORIES } from '../automation-v2/schema';
import { EntryEditor } from './entry-editor';
import { saveEntry, type EditorHttp } from './host-api';
import { EntryModel } from './model';
import { CATALOG_ROOT, catalogFiles } from '../test-support/entry-catalog';
import { entryText, entryTextWith } from '../test-support/entry-file-format';

const folderOf = (category: string) => `${CATALOG_ROOT}${category}/`;

describe('entry file round trip', () => {
  it('writes every maintained entry back as the very bytes of its file', async () => {
    const differing: string[] = [];
    const withSnapshot: string[] = [];
    for (const file of catalogFiles()) {
      const bytes = readFileSync(`${folderOf(file.category)}${file.stem}.json`, 'utf8');
      // What the host sends: the parsed file. What Save sends: the model's working entry, as the request's JSON.
      const model = new EntryModel(file.category, String(file.entry.id), 'revision', JSON.parse(bytes) as Record<string, unknown>);
      let sent: unknown;
      const http: EditorHttp = async (_method, _url, body) => {
        sent = JSON.parse(JSON.stringify(body));
        return { status: 200, body: { id: model.id, revision: 'next' } };
      };
      await saveEntry(http, model.category, model.id, model.revision, model.toSave());
      const request = sent as { revision: string; entry: Record<string, unknown> };
      expect(request.revision).toBe('revision');
      expect(JSON.stringify(request.entry)).toBe(JSON.stringify(file.entry));
      if (entryText(bytes, request.entry) !== bytes) differing.push(`${file.category}/${file.stem}`);
      if ('_editorOriginal' in file.entry) {
        withSnapshot.push(`${file.category}/${file.stem}`);
        // The hidden snapshot is the file's even when a request leaves it out.
        const { _editorOriginal: _snapshot, ...withoutSnapshot } = request.entry;
        expect(entryText(bytes, withoutSnapshot), `${file.category}/${file.stem}`).toBe(bytes);
      }
    }
    // Every file is in the host's write format (shipped-catalogs.test.ts), and the host keeps the legacy `_editorOriginal`
    // snapshots (CatalogFiles.editorOriginal), so every entry, those with a snapshot included, is written back byte for byte.
    expect(differing).toEqual([]);
    expect(withSnapshot.length, 'entries carrying the old editor snapshot').toBe(10);
  }, 300_000);

  it('keeps or records the rename snapshot as the host does', () => {
    const old = entryTextWith({ id: 'blade', name: 'Blade', tier: 1 }, '\r\n');
    expect(entryText(old, { id: 'blade', name: 'Blade', tier: 2 })).toBe(entryTextWith({ id: 'blade', name: 'Blade', tier: 2 }, '\r\n'));
    const renamed = entryText(old, { id: 'blade', name: 'Sword', tier: 2 });
    expect(JSON.parse(renamed)).toEqual({ id: 'blade', name: 'Sword', tier: 2, _editorOriginal: { id: 'blade', name: 'Blade', tier: 1 } });
    expect(entryText(renamed, { id: 'blade', name: 'Long Sword', tier: 3, _editorOriginal: { name: 'Stale' } }))
      .toBe(entryTextWith({ id: 'blade', name: 'Long Sword', tier: 3, _editorOriginal: { id: 'blade', name: 'Blade', tier: 1 } }, '\r\n'));
  });

  it('writes every _category.json as the host does when it adds an entry', () => {
    for (const category of CATEGORIES) {
      const bytes = readFileSync(`${folderOf(category)}_category.json`, 'utf8');
      const linefeed = bytes.includes('\r\n') ? '\r\n' : '\n';
      expect(entryTextWith(JSON.parse(bytes), linefeed), category).toBe(bytes);
    }
  });
});

describe('drawing every screen of the editor', () => {
  beforeAll(() => { installFakeDom(); });
  afterAll(() => { vi.unstubAllGlobals(); });

  it('never marks an entry as changed, in the normal and the expert view, on every tab', async () => {
    const marked: string[] = [];
    for (const file of catalogFiles()) {
      const http: EditorHttp = async () => ({ status: 404, body: { error: 'not used' } });
      const editor = new EntryEditor(http);
      const model = new EntryModel(file.category, String(file.entry.id), 'revision', structuredClone(file.entry));
      editor.useModel(model);
      const root = editor.element as unknown as FakeElement;
      for (const expert of [false, true]) {
        editor.setExpert(expert);
        for (const tab of expert ? ['Basics', 'Automation', 'JSON'] : ['Basics', 'Automation']) {
          const button = root.buttons().find(item => item.text().startsWith(tab));
          expect(button, `${file.category}/${file.stem} ${tab}`).toBeDefined();
          await button!.click();
        }
      }
      await settle();
      if (editor.unsaved() || model.dirty() || JSON.stringify(model.toSave()) !== JSON.stringify(file.entry)) marked.push(`${file.category}/${file.stem}`);
    }
    expect(marked).toEqual([]);
  }, 300_000);
});
