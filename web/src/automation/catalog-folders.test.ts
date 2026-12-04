import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { afterAll, describe, expect, it } from 'vitest';
import {
  applyChanges, catalogSources, changesFromCombinedText, combine, combinedText, entryStem, entryTexts, LEGACY_BACKUP_SUFFIX, orderStems,
  planCategoryFolder, readCatalog, readCategoryFolder, splitSingleFile,
} from './catalog-folders';
import { CATALOG_DIRECTORY } from './catalog-folders';

// Task C1: the catalog folder layout's naming and order rules (shared with the host through the fixture), the split of an old
// single file, and the edit-in-combined-text path the tooling uses.

const fixture = JSON.parse(readFileSync(fileURLToPath(new URL('../../../src/test/resources/daggerheart/catalog-entry-file-names.json', import.meta.url)),
  'utf8')) as { stems: Array<{ ids: string[]; stems: string[] }>; order: Array<{ order: unknown; files: string[]; expected: string[] }> };

const roots: string[] = [];
afterAll(() => { for (const root of roots) rmSync(root, { recursive: true, force: true }); });
const temp = () => { const root = mkdtempSync(join(tmpdir(), 'dmmt-c1-')); roots.push(root); return root; };

describe('catalog folder naming and order (shared fixture)', () => {
  it('derives the same entry file stems as the host', () => {
    for (const example of fixture.stems) {
      const taken = new Set(['_category']);
      expect(example.ids.map(id => entryStem(id, taken)), JSON.stringify(example.ids)).toEqual(example.stems);
    }
  });

  it('orders the entry files as the host does', () => {
    for (const example of fixture.order) expect(orderStems(example.order, example.files), JSON.stringify(example)).toEqual(example.expected);
  });
});

describe('the maintained catalogs', () => {
  it('are one folder per category with _category.json and one file per entry, named by the entry id', () => {
    const sources = catalogSources(CATALOG_DIRECTORY);
    expect(sources.map(source => [source.category, source.kind, source.ignored])).toEqual(
      ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'].map(name => [name, 'folder', undefined]));
    let entries = 0;
    for (const source of sources) {
      const folder = readCategoryFolder(source.path);
      expect(folder.headerText, source.category).toBeDefined();
      const order = (JSON.parse(folder.headerText!) as { order: string[] }).order;
      expect(folder.entries.map(entry => entry.stem), source.category).toEqual(order);
      for (const entry of folder.entries) expect(entry.stem).toBe((entry.value as { id: string }).id);
      expect(readdirSync(source.path).filter(name => !name.endsWith('.json')), source.category).toEqual([]);
      entries += folder.entries.length;
    }
    // Catalog files are the source of truth (2026-12-04): the GM adds entries; none of the 1,232 R3 shipped may go missing.
    expect(entries).toBeGreaterThanOrEqual(1232);
  });
});

describe('catalog sources of a directory', () => {
  it('lists a single category file as a file source, and a folder of the same category in its place with the file ignored', () => {
    const root = temp();
    writeFileSync(join(root, 'items.json'), '{}');
    writeFileSync(join(root, 'armor.json'), '{}');
    mkdirSync(join(root, 'armor'));
    writeFileSync(join(root, 'armor', '_category.json'), '{}');
    writeFileSync(join(root, 'notes.txt'), '');
    expect(catalogSources(root).map(source => [source.category, source.kind, source.ignored])).toEqual([
      ['armor', 'folder', join(root, 'armor.json')], ['items', 'file', undefined]]);
    expect(catalogSources(join(root, 'missing'))).toEqual([]);
  });
});

describe('splitting an old single file', () => {
  it('keeps every entry\'s text, the order and the envelope, and keeps the old file as a backup', () => {
    const root = temp();
    const text = '{\r\n "format": "dmmap-daggerheart",\r\n "version": 2,\r\n "category": "items",\r\n "label": "Items",\r\n "extra": {"keep": true},\r\n'
      + ' "entries": [\r\n  {\r\n   "id": "torch",\r\n   "name": "Torch",\r\n   "tags": ["a", "b"]\r\n  },\r\n'
      + '  {"id": "Torch", "name": "Upper", "n": 2.50},\r\n  {\r\n   "id": "con",\r\n   "name": "Con"\r\n  }\r\n ]\r\n}\r\n';
    writeFileSync(join(root, 'items.json'), text);
    const folder = splitSingleFile(root, 'items');
    expect(readdirSync(folder).sort()).toEqual(['Torch-2.json', '_category.json', 'con_.json', 'torch.json'].sort());
    expect(readFileSync(join(folder, 'torch.json'), 'utf8')).toBe('{\r\n "id": "torch",\r\n "name": "Torch",\r\n "tags": ["a", "b"]\r\n}\r\n');
    expect(readFileSync(join(folder, 'Torch-2.json'), 'utf8')).toBe('{"id": "Torch", "name": "Upper", "n": 2.50}\r\n');
    expect(readCatalog(root, 'items')).toEqual(JSON.parse(text));
    expect(readFileSync(join(root, `items.json${LEGACY_BACKUP_SUFFIX}`), 'utf8')).toBe(text);
    expect(existsSync(join(root, 'items.json'))).toBe(false);
    // A later single file of the same category is ignored: the folder wins.
    writeFileSync(join(root, 'items.json'), '{"entries":[]}');
    expect(catalogSources(root)).toEqual([{ category: 'items', kind: 'folder', path: folder, ignored: join(root, 'items.json') }]);
    expect(() => splitSingleFile(root, 'items')).toThrow(/already exists; the folder wins/);
    expect((readCatalog(root, 'items').entries as unknown[]).length).toBe(3);
  });

  it('refuses a file whose entries cannot be laid out, and changes nothing', () => {
    const root = temp();
    for (const [name, text, error] of [['dupes', '{"entries":[{"id":"a"},{"id":"a"}]}', /duplicate id "a"/],
      ['noid', '{"entries":[{"name":"x"}]}', /entries\[0\] has no text id/], ['list', '[]', /must be a JSON object/]] as const) {
      writeFileSync(join(root, `${name}.json`), text);
      expect(() => splitSingleFile(root, name)).toThrow(error);
      expect(readFileSync(join(root, `${name}.json`), 'utf8')).toBe(text);
    }
    expect(readdirSync(root).sort()).toEqual(['dupes.json', 'list.json', 'noid.json']);
  });
});

describe('editing a category folder', () => {
  it('keeps file names by id, names new entries by the rules and deletes removed ones', () => {
    const root = temp();
    const folder = join(root, 'weapons');
    const envelope = { format: 'dmmap-daggerheart', version: 2, category: 'weapons', label: 'Weapons',
      entries: [{ id: 'b', name: 'B' }, { id: 'a', name: 'A' }] };
    applyChanges(planCategoryFolder(folder, envelope));
    expect(combine(readCategoryFolder(folder))).toEqual(envelope);
    const untouched = readFileSync(join(folder, 'a.json'), 'utf8');
    const next = { ...envelope, entries: [{ id: 'a', name: 'A' }, { id: 'A', name: 'Upper' }, { id: 'nul', name: 'N' }] };
    const changes = planCategoryFolder(folder, next);
    expect(changes.map(change => [change.path.slice(folder.length + 1), change.after === undefined ? 'delete' : 'write'])).toEqual([
      ['A-2.json', 'write'], ['nul_.json', 'write'], ['b.json', 'delete'], ['_category.json', 'write']]);
    applyChanges(changes);
    expect(combine(readCategoryFolder(folder))).toEqual(next);
    expect(readFileSync(join(folder, 'a.json'), 'utf8')).toBe(untouched);
    expect(planCategoryFolder(folder, next)).toEqual([]);
  });

  it('writes back only the entry files whose text changed in the combined text', () => {
    const root = temp();
    const folder = join(root, 'items');
    mkdirSync(folder);
    writeFileSync(join(folder, '_category.json'), '{"format":"dmmap-daggerheart","version":2,"category":"items","label":"Items","order":["b","a"]}\n');
    writeFileSync(join(folder, 'a.json'), '{\r\n "id": "a",\r\n "automation": {"x": 1}\r\n}\r\n');
    writeFileSync(join(folder, 'b.json'), '{"id": "b"}');
    const read = readCategoryFolder(folder);
    const text = combinedText(read);
    expect(JSON.parse(text)).toEqual(combine(read));
    expect(entryTexts(text, '\n')).toEqual(['{"id": "b"}\n', '{\n "id": "a",\n "automation": {"x": 1}\n}\n']);
    expect(changesFromCombinedText(read, text)).toEqual([]);
    const edited = text.replace('{"x": 1}', '{"x": 2}').replace('"version":2', '"version":1');
    const changes = changesFromCombinedText(read, edited);
    expect(changes.map(change => change.path)).toEqual([join(folder, 'a.json'), join(folder, '_category.json')]);
    expect(changes[0].after).toBe('{\r\n "id": "a",\r\n "automation": {"x": 2}\r\n}\r\n');
    expect(JSON.parse(changes[1].after!)).toEqual({ format: 'dmmap-daggerheart', version: 1, category: 'items', label: 'Items', order: ['b', 'a'] });
  });
});
