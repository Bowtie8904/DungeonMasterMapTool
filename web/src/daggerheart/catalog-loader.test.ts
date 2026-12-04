import { describe, expect, it } from 'vitest';
import { catalogFiles, liveCatalog } from '../test-support/catalog-fixtures';
import { loadCompendiumFile } from './catalog-loader';

const files = catalogFiles();
/** The explicit automation sources of a catalog (entries, then their features and spells, depth first). */
const sourceCount = (catalog: { entries: unknown[] }): number => {
  const count = (node: unknown): number => {
    if (!node || typeof node !== 'object') return 0;
    const source = node as Record<string, unknown>;
    return (source.automation !== undefined ? 1 : 0) + (['features', 'spells'] as const)
      .reduce((n, key) => n + (Array.isArray(source[key]) ? (source[key] as unknown[]).reduce<number>((m, child) => m + count(child), 0) : 0), 0);
  };
  return catalog.entries.reduce<number>((n, entry) => n + count(entry), 0);
};
const raw = (file: string) => liveCatalog<{ category: string; entries: Array<Record<string, unknown>> }>(file);

const v2 = (value: unknown = 1) => ({ rules: [{ id: 'ward', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value }] }] });
const envelope = (entries: unknown[], extra: Record<string, unknown> = {}) =>
  ({ format: 'dmmap-daggerheart', version: 1, category: 'classes', label: 'Classes', entries, ...extra });

describe('live compendium loader', () => {
  it('returns every maintained catalog unchanged: a version-2 envelope whose sources all run on the v2 runtime', () => {
    let v2Sources = 0;
    let sources = 0;
    for (const file of files) {
      const input = raw(file);
      sources += sourceCount(input);
      const before = structuredClone(input);
      const loaded = loadCompendiumFile(input, input.category);
      expect((input as { version?: unknown }).version, file).toBe(2);
      expect(loaded.file, file).toEqual(before);
      expect(input).toEqual(before);
      expect(loaded.problems, file).toEqual([]);
      expect(loaded.sources.length, file).toBeGreaterThan(0);
      for (const source of loaded.sources) {
        expect([source.status, source.route], `${file} ${source.path}`).toEqual(['v2', 'v2']);
        v2Sources++;
      }
    }
    // Every explicit source of the files: the catalog files are the source of truth (user decision 2026-12-04), so the count follows them.
    expect(v2Sources).toBe(sources);
    expect(v2Sources).toBeGreaterThan(1000);
  });

  it('validates a v2 source in a version-1 envelope; the sources without rules beside it stay verbatim, run nowhere and are reported', () => {
    const input = envelope([
      { id: 'warden', name: 'Warden', automation: { modifiers: [{ stat: 'evasion', value: 1 }] },
        features: [{ name: 'Ward', text: '', automation: v2() }, { name: 'Old', text: '', automation: { uses: { max: 1, per: 'rest' } } }] },
    ]);
    const unconverted = loadCompendiumFile(input, 'classes');
    expect(unconverted.file).toEqual(input);
    expect(unconverted.sources.map(source => [source.name, source.status, source.route]))
      .toEqual([['Warden', 'v1', 'none'], ['Ward', 'v2', 'v2'], ['Old', 'v1', 'none']]);
    expect(unconverted.problems.map(item => [item.path, item.diagnostics[0].code])).toEqual([
      ['/entries/0/automation', 'v1-source'], ['/entries/0/features/1/automation', 'v1-source']]);
  });

  it('isolates an invalid v2 source: it runs nowhere and is reported with the real entry, name and JSON Pointer', () => {
    const input = envelope([{ id: 'first', name: 'First', automation: v2() },
      { id: 'warden', name: 'Warden', features: [{ name: 'Plain' }, { name: 'Ward', automation: v2({ expr: 'nope.value' }) },
        { name: 'Bad too', automation: { rules: [{ id: 'x' }] } }, { name: 'Good', automation: v2(2) }] }]);
    const loaded = loadCompendiumFile(input, 'classes');
    expect(loaded.file).toEqual(input);
    expect(loaded.sources.map(source => [source.name, source.status, source.route])).toEqual([
      ['First', 'v2', 'v2'], ['Ward', 'invalid', 'none'], ['Bad too', 'invalid', 'none'], ['Good', 'v2', 'v2']]);
    expect(loaded.problems.map(item => [item.path, item.entryId, item.name])).toEqual([
      ['/entries/1/features/1/automation', undefined, 'Ward'], ['/entries/1/features/2/automation', undefined, 'Bad too']]);
    expect(loaded.problems[0].diagnostics).toEqual([expect.objectContaining({ path: '/entries/1/features/1/automation/rules/0/steps/0/value/expr',
      code: 'expression', category: 'classes', entryId: 'warden', entryName: 'Warden' })]);
    expect(loaded.problems[0].message).toContain('classes entry "warden" (Warden) /entries/1/features/1/automation/rules/0/steps/0/value/expr');
    expect(loaded.problems[1].diagnostics[0]).toMatchObject({ entryId: 'warden' });
    expect(loaded.problems[1].diagnostics.every(item => item.path.startsWith('/entries/1/features/2/automation'))).toBe(true);
  });

  it('fails every source it cannot blame individually, still without throwing', () => {
    const loaded = loadCompendiumFile({ ...envelope([{ id: 'a', name: 'A', automation: v2() }]), category: 'nonsense' }, 'nonsense');
    expect(loaded.sources.map(source => source.status)).toEqual(['invalid']);
    expect(loaded.problems[0].diagnostics[0].path).toBe('/category');
    expect(loadCompendiumFile('not a catalog', 'classes')).toMatchObject({ sources: [], problems: [expect.objectContaining({ path: '' })] });
  });

  it('keeps the host\'s lenient version-1 envelope checks: only explicit v2 sources are validated', () => {
    // Malformed version-1 parts, a missing or legacy version, envelope templates and entries outside the version-2 schema still load.
    const input = { category: 'classes', templates: [{ junk: true }], entries: [
      'not an entry', { name: '' }, { id: 'odd id!', name: 'Odd', features: 'none', automation: { modifiers: 'v1 data stays opaque' } },
      { id: 'ok', name: 'Ok', features: [7, { name: 'Ward', automation: v2() }] },
    ] };
    const loaded = loadCompendiumFile(input, 'classes');
    expect(loaded.file).toEqual(input);
    // The source without rules stays verbatim, runs nowhere and is reported.
    expect(loaded.sources.map(source => [source.path, source.status, source.route])).toEqual([
      ['/entries/2/automation', 'v1', 'none'], ['/entries/3/features/1/automation', 'v2', 'v2']]);
    expect(loaded.problems.map(item => [item.path, item.diagnostics[0].code])).toEqual([['/entries/2/automation', 'v1-source']]);
    expect(loadCompendiumFile({ ...input, version: '1' }, 'classes').file).toEqual({ ...input, version: '1' });
  });

  it('validates a version-2 envelope in full and rejects its v1 sources', () => {
    const input = { ...envelope([{ id: 'warden', name: 'Warden', automation: v2() }]), version: 2 };
    expect(loadCompendiumFile(input, 'classes').sources).toEqual([
      { path: '/entries/0/automation', entryId: 'warden', name: 'Warden', status: 'v2', route: 'v2' }]);
    // A source without rules in a version-2 envelope runs nowhere: it keeps its data, and the other sources still load.
    const mixed = { ...input, entries: [...input.entries, { id: 'old', name: 'Old', automation: { uses: { max: 1, per: 'rest' } } }] };
    const loaded = loadCompendiumFile(mixed, 'classes');
    expect(loaded.sources.map(source => [source.name, source.status, source.route])).toEqual([['Warden', 'v2', 'v2'], ['Old', 'v1', 'none']]);
    expect(loaded.file.entries[1]).toEqual(mixed.entries[1]);
    expect(loaded.file.entries[0]).toEqual(input.entries[0]);
    expect(loaded.problems.flatMap(item => item.diagnostics)).toEqual([
      expect.objectContaining({ path: '/entries/1/automation', code: 'v1-source', entryId: 'old' })]);
    // Envelope problems are reported without failing its valid sources.
    const noId = loadCompendiumFile({ ...input, entries: [{ name: 'No id', automation: v2() }] }, 'classes');
    expect(noId.sources.map(source => source.route)).toEqual(['v2']);
    expect(noId.problems).toEqual([expect.objectContaining({ path: '/entries/0/id' })]);
  });
});
