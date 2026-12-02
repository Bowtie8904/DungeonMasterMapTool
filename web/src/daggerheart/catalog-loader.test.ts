import { readdirSync, readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { loadCatalogSources } from '../automation-v2/catalog';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { loadCompendiumFile } from './catalog-loader';

const directory = new URL('../../../dmmap-daggerheart/', import.meta.url);
const files = readdirSync(directory).filter(name => name.endsWith('.json')).sort();
const raw = (file: string) => JSON.parse(readFileSync(new URL(file, directory), 'utf8')) as { category: string; entries: Array<Record<string, unknown>> };

const v2 = (value: unknown = 1) => ({ rules: [{ id: 'ward', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value }] }] });
const envelope = (entries: unknown[], extra: Record<string, unknown> = {}) =>
  ({ format: 'dmmap-daggerheart', version: 1, category: 'classes', label: 'Classes', entries, ...extra });
const failure = (run: () => unknown) => { try { run(); } catch (error) { return error as CatalogValidationError; } return undefined; };

describe('live compendium loader (task R1)', () => {
  it('returns every maintained catalog unchanged with each source on the v1 engine', () => {
    for (const file of files) {
      const input = raw(file);
      const before = structuredClone(input);
      const loaded = loadCompendiumFile(input, input.category);
      expect(loaded.file, file).toEqual(before);
      expect(input).toEqual(before);
      expect(loaded.legacy).toEqual([]);
      expect(loaded.sources.length, file).toBeGreaterThan(0);
      expect(loaded.sources.every(source => source.status === 'v1' && source.route === 'v1'), file).toBe(true);
    }
  });

  it('validates a v2 source in a version-1 envelope and routes it to the v2 runtime, beside v1 sources', () => {
    const input = envelope([
      { id: 'warden', name: 'Warden', automation: { modifiers: [{ stat: 'evasion', value: 1 }] },
        features: [{ name: 'Ward', text: '', automation: v2() }, { name: 'Old', text: '', automation: { uses: { max: 1, per: 'rest' } } }] },
    ]);
    const loaded = loadCompendiumFile(input, 'classes');
    expect(loaded.file).toEqual(input);
    expect(loaded.sources).toEqual([
      { path: '/entries/0/automation', entryId: 'warden', name: 'Warden', status: 'v1', route: 'v1' },
      { path: '/entries/0/features/0/automation', name: 'Ward', status: 'v2', route: 'v2' },
      { path: '/entries/0/features/1/automation', name: 'Old', status: 'v1', route: 'v1' },
    ]);
  });

  it('rejects an invalid v2 source with the real entry, name and JSON Pointer', () => {
    const input = envelope([{ id: 'first', name: 'First' },
      { id: 'warden', name: 'Warden', features: [{ name: 'Plain' }, { name: 'Ward', automation: v2({ expr: 'nope.value' }) }] }]);
    const error = failure(() => loadCompendiumFile(input, 'classes'));
    expect(error).toBeInstanceOf(CatalogValidationError);
    expect(error!.diagnostics).toEqual([expect.objectContaining({ path: '/entries/1/features/1/automation/rules/0/steps/0/value/expr',
      code: 'expression', category: 'classes', entryId: 'warden', entryName: 'Warden' })]);
    expect(error!.message).toContain('classes entry "warden" (Warden) /entries/1/features/1/automation/rules/0/steps/0/value/expr');
  });

  it('keeps the host\'s lenient version-1 envelope checks: only explicit v2 sources are validated', () => {
    // Malformed v1 parts, a missing or legacy version, envelope templates and entries outside the v2 schema load as before.
    const input = { category: 'classes', templates: [{ junk: true }], entries: [
      'not an entry', { name: '' }, { id: 'odd id!', name: 'Odd', features: 'none', automation: { modifiers: 'v1 data stays opaque' } },
      { id: 'ok', name: 'Ok', features: [7, { name: 'Ward', automation: v2() }] },
    ] };
    const loaded = loadCompendiumFile(input, 'classes');
    expect(loaded.file).toEqual(input);
    expect(loaded.sources.map(source => [source.path, source.route])).toEqual([
      ['/entries/2/automation', 'v1'], ['/entries/3/features/1/automation', 'v2']]);
    expect(loadCompendiumFile({ ...input, version: '1' }, 'classes').file).toEqual({ ...input, version: '1' });
  });

  it('validates a version-2 envelope in full and rejects its v1 sources', () => {
    const input = { ...envelope([{ id: 'warden', name: 'Warden', automation: v2() }]), version: 2 };
    expect(loadCompendiumFile(input, 'classes').sources).toEqual([
      { path: '/entries/0/automation', entryId: 'warden', name: 'Warden', status: 'v2', route: 'v2' }]);
    const mixed = { ...input, entries: [...input.entries, { id: 'old', name: 'Old', automation: { uses: { max: 1, per: 'rest' } } }] };
    expect(failure(() => loadCompendiumFile(mixed, 'classes'))!.diagnostics).toEqual([
      expect.objectContaining({ path: '/entries/1/automation', code: 'v1-source', entryId: 'old' })]);
    expect(failure(() => loadCompendiumFile({ ...input, entries: [{ name: 'No id', automation: v2() }] }, 'classes'))).toBeInstanceOf(CatalogValidationError);
  });

  it('converts on load only whole entries, keeping every v1 source of an entry with an unconvertible source', () => {
    const input = envelope([
      { id: 'all', name: 'All', features: [{ name: 'A', automation: { modifiers: [{ stat: 'evasion', value: 1 }] } },
        { name: 'B', automation: { uses: { max: 1, per: 'rest' }, actions: [{ id: 'go', label: 'Go' }] } }] },
      { id: 'some', name: 'Some', features: [{ name: 'C', automation: { modifiers: [{ stat: 'evasion', value: 1 }] } },
        { name: 'D', automation: { companion: { name: 'Pet' } } }, { name: 'E', automation: v2() }] },
    ]);
    const loaded = loadCompendiumFile(input, 'classes', { convert: true });
    expect(loaded.sources.map(source => [source.name, source.status, source.route])).toEqual([
      ['A', 'converted', 'v2'], ['B', 'converted', 'v2'], ['C', 'v1', 'v1'], ['D', 'legacy', 'v1'], ['E', 'v2', 'v2']]);
    const features = (i: number) => loaded.file.entries[i].features!.map(feature => feature.automation as unknown);
    expect(features(0).every(automation => Object.hasOwn(automation as object, 'rules'))).toBe(true);
    expect(features(1)).toEqual(structuredClone(input.entries[1] as { features: Array<{ automation: unknown }> }).features.map(feature => feature.automation));
    expect(loaded.legacy).toEqual([expect.objectContaining({ path: '/entries/1/features/1/automation', name: 'D', owners: ['J'],
      diagnostics: [expect.objectContaining({ entryId: 'some', entryName: 'Some' })] })]);
  });

  it('converts maintained entries exactly as the mixed loader and the coverage test do', () => {
    for (const file of files) {
      const input = raw(file);
      const loaded = loadCompendiumFile(input, input.category, { convert: true });
      // Per-source loading converts each source as loading the whole file does.
      const direct = loadCatalogSources(input);
      const at = (document: unknown, path: string) => path.split('/').slice(1).reduce((node: unknown, key) => (node as Record<string, unknown>)[key], document);
      for (const source of loaded.sources) {
        if (source.status === 'converted') expect(at(loaded.file, source.path), source.path).toEqual(at(direct.catalog, source.path));
        else expect(at(loaded.file, source.path), source.path).toEqual(at(input, source.path));
      }
      // An entry goes v2 exactly when it converts in isolation (the coverage test's definition).
      input.entries.forEach((entry, i) => {
        if (!JSON.stringify(entry).includes('"automation"')) return;
        const whole = loadCatalogSources({ ...input, entries: [entry] }).legacy.length === 0;
        const routed = loaded.sources.filter(source => source.path.startsWith(`/entries/${i}/`));
        expect(routed.every(source => source.route === 'v2'), `${file} ${String(entry.id)}`).toBe(whole);
      });
    }
  });
});
