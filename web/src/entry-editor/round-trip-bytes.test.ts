// The round-trip guarantee at the level of the file. Every test catalog entry file is loaded the way the editor loads it
// (the host sends the parsed entry), saved through the same code path Save uses (`saveEntry`'s request body, JSON on the wire),
// and the text the host writes for it (`test-support/entry-file-format.ts`) must be the original file, byte for byte.
import { readFileSync } from 'node:fs';
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { CATEGORIES } from '../automation/schema';
import { EntryEditor } from './entry-editor';
import { saveEntry, type EditorHttp } from './host-api';
import { EntryModel } from './model';
import { TEST_CATALOG_ROOT as CATALOG_ROOT, testCatalogFiles as catalogFiles } from '../test-support/test-catalogs';
import { entryText, entryTextWith } from '../test-support/entry-file-format';

const folderOf = (category: string) => `${CATALOG_ROOT}${category}/`;

describe('entry file round trip', () => {
  it('writes every test catalog entry back as the very bytes of its file', async () => {
    const differing: string[] = [];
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
    }
    // Every file is in the host's write format, so every entry is written back byte for byte.
    expect(differing).toEqual([]);
  }, 300_000);

  it('keeps the legacy editor snapshot of a file even when the request leaves it out', async () => {
    // The host keeps an entry's legacy `_editorOriginal` snapshot (CatalogFiles.editorOriginal): an entry carrying one is
    // written back byte for byte, whether the saved entry still carries it or not.
    const entry = { id: 'test-snapshot-blade', name: 'Test Snapshot Blade', tier: 2, _editorOriginal: { id: 'test-snapshot-blade', name: 'Test Old Blade', tier: 1 } };
    for (const linefeed of ['\n', '\r\n']) {
      const bytes = entryTextWith(entry, linefeed);
      const model = new EntryModel('weapons', entry.id, 'revision', JSON.parse(bytes) as Record<string, unknown>);
      let sent: unknown;
      const http: EditorHttp = async (_method, _url, body) => {
        sent = JSON.parse(JSON.stringify(body));
        return { status: 200, body: { id: model.id, revision: 'next' } };
      };
      await saveEntry(http, model.category, model.id, model.revision, model.toSave());
      const request = (sent as { entry: Record<string, unknown> }).entry;
      expect(entryText(bytes, request)).toBe(bytes);
      const { _editorOriginal: _snapshot, ...withoutSnapshot } = request;
      expect(entryText(bytes, withoutSnapshot)).toBe(bytes);
    }
  });

  it('keeps or records the rename snapshot as the host does', () => {
    const old = entryTextWith({ id: 'blade', name: 'Blade', tier: 1 }, '\r\n');
    expect(entryText(old, { id: 'blade', name: 'Blade', tier: 2 })).toBe(entryTextWith({ id: 'blade', name: 'Blade', tier: 2 }, '\r\n'));
    const renamed = entryText(old, { id: 'blade', name: 'Sword', tier: 2 });
    expect(JSON.parse(renamed)).toEqual({ id: 'blade', name: 'Sword', tier: 2, _editorOriginal: { id: 'blade', name: 'Blade', tier: 1 } });
    expect(entryText(renamed, { id: 'blade', name: 'Long Sword', tier: 3, _editorOriginal: { name: 'Stale' } }))
      .toBe(entryTextWith({ id: 'blade', name: 'Long Sword', tier: 3, _editorOriginal: { id: 'blade', name: 'Blade', tier: 1 } }, '\r\n'));
  });

  it('writes every test _category.json as the host does when it adds an entry', () => {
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
