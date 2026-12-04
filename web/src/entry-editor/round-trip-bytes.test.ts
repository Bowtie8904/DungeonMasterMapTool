// Task CE6: the round-trip guarantee at the level of the file. Every maintained entry file is loaded the way the editor loads it
// (the host sends the parsed entry), saved through the same code path Save uses (`saveEntry`'s request body, JSON on the wire),
// and the text the host writes for it (CE3's format, `test-host-format.ts`) must be the original file, byte for byte.
import { readFileSync } from 'node:fs';
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';
import { installFakeDom, settle, type FakeElement } from '../automation-v2/test-dom';
import { CATEGORIES } from '../automation-v2/schema';
import { EntryEditor } from './entry-editor';
import { saveEntry, type EditorHttp } from './host-api';
import { EntryModel } from './model';
import { CATALOG_ROOT, catalogFiles } from './test-catalog';
import { entryText, entryTextWith } from './test-host-format';

const folderOf = (category: string) => `${CATALOG_ROOT}${category}/`;

const HAND_LAID_OUT = ['classes/summoner-necromancy-foundation', 'classes/summoner-necromancy-mastery',
  'classes/summoner-necromancy-specialization', 'classes/summoner-theurgy-foundation', 'classes/summoner-theurgy-mastery',
  'classes/summoner-theurgy-specialization', 'classes/summoner', 'weapons/torch'];

const WITH_SNAPSHOT = ['armor/harrowbone-armor', 'weapons/advanced-longsword', 'weapons/advanced-quarterstaff', 'weapons/cane-sword',
  'weapons/improved-longsword', 'weapons/improved-quarterstaff', 'weapons/legendary-longsword', 'weapons/legendary-quarterstaff',
  'weapons/longsword', 'weapons/quarterstaff'];

describe('entry file round trip', () => {
  it('writes every maintained entry back as the very bytes of its file', async () => {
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
      const written = entryText(bytes, request.entry);
      if (written === bytes) continue;
      differing.push(`${file.category}/${file.stem}`);
      // Nothing but layout (and the dropped snapshot): the content and its key order are the file's.
      const { _editorOriginal: _snapshot, ...kept } = file.entry;
      expect(JSON.stringify(JSON.parse(written)), `${file.category}/${file.stem}`).toBe(JSON.stringify(kept));
    }
    // These files were laid out by hand with short objects or arrays on one line (`"damage": { "dice": "1d4", … }`); the host
    // prints every container over several lines, so a Save of such an entry re-lays it out (same content, more lines). The
    // entries that still carry the legacy `_editorOriginal` snapshot lose that key when the host saves them (CatalogFiles).
    expect([...differing].sort()).toEqual([...HAND_LAID_OUT, ...WITH_SNAPSHOT].sort());
  }, 300_000);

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
