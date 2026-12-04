import { describe, expect, it } from 'vitest';
import { automationKind, loadCatalog, loadCatalogSources, loadTemplateLibrary } from './catalog';
import { CatalogValidationError } from './diagnostics';
import { validateTemplateLibrary } from './validate';
import type { Template } from './schema';
import { withTexts } from './test-texts';

const v1Catalog = (entries: unknown[]) => ({
  format: 'dmmap-daggerheart', version: 1, category: 'items', entries,
});
// Task TX2b: a v2 source carries its required texts.
const source = (id: string, automation: unknown) => ({ id, name: id,
  automation: (automation as { rules?: unknown }).rules ? withTexts(automation, id) : automation });

describe('incremental v1/v2 coexistence', () => {
  it('uses the presence of rules as the per-source discriminator; an empty object stays v1', () => {
    expect(automationKind({ rules: [] })).toBe('v2');
    expect(automationKind({})).toBe('v1');
    expect(automationKind(undefined)).toBe('v1');
  });

  it('loads converted, v2 and unsupported legacy sources independently under a v1 envelope', () => {
    const mixed = v1Catalog([
      source('legacy-empty', {}),
      source('migrated', { rules: [{ id: 'new', trigger: { type: 'action' }, label: 'New', steps: [] }] }),
      source('unsupported', { actions: [{ id: 'forage', label: 'Forage', steps: [{ op: 'inventory', itemId: 'rope' }] }] }),
    ]);
    const result = loadCatalogSources(mixed);
    expect(result.catalog.version).toBe(2);
    expect(result.catalog.entries.map(entry => entry.automation?.rules.length)).toEqual([0, 1, undefined]);
    expect(result.sources.map(item => item.status)).toEqual(['converted', 'v2', 'legacy']);
    expect(result.legacy).toHaveLength(1);
    expect(result.legacy[0]).toMatchObject({
      entryId: 'unsupported', automation: { actions: [{ id: 'forage', label: 'Forage', steps: [{ op: 'inventory', itemId: 'rope' }] }] }, owners: ['rejected'],
    });
    expect(() => loadCatalog(mixed)).toThrow(CatalogValidationError);
  });

  it('supports migrating sources one at a time without requiring other sources to convert yet', () => {
    const result = loadCatalogSources(v1Catalog([
      source('first', { rules: [{ id: 'new', trigger: { type: 'action' }, label: 'New', steps: [] }] }),
      source('second', { actions: [{ id: 'forage', label: 'Forage', steps: [{ op: 'inventory', itemId: 'rope' }] }] }),
    ]));
    expect(result.sources.map(item => item.status)).toEqual(['v2', 'legacy']);
    expect(result.catalog.entries[0].automation?.rules[0].id).toBe('new');
    expect(result.legacy[0].entryId).toBe('second');
  });

  it('rejects v1-shaped sources in a v2 envelope and rejects mixed v1 fields beside rules', () => {
    expect(() => loadCatalog({ ...v1Catalog([source('old', {})]), version: 2 }))
      .toThrow(expect.objectContaining({ diagnostics: expect.arrayContaining([expect.objectContaining({ code: 'v1-source' })]) }));
    expect(() => loadCatalog(v1Catalog([source('hybrid', { rules: [], actions: [] })])))
      .toThrow(CatalogValidationError);
  });
});

describe('malformed catalog structures', () => {
  const envelope = (version: 1 | 2, entries: unknown) => ({ format: 'dmmap-daggerheart', version, category: 'items', entries });
  const paths = (run: () => unknown): string[] => {
    try { run(); } catch (error) {
      if (error instanceof CatalogValidationError) return error.diagnostics.map(diagnostic => diagnostic.path);
      throw error;
    }
    throw new Error('Expected a CatalogValidationError');
  };

  const cases: Array<[string, unknown, string]> = [
    ['a null entry', [null], '/entries/0'],
    ['a scalar entry', [7], '/entries/0'],
    ['an array entry', [[]], '/entries/0'],
    ['an object-valued features container', [{ id: 'a', name: 'a', features: {} }], '/entries/0/features'],
    ['a string-valued spells container', [{ id: 'a', name: 'a', spells: 'none' }], '/entries/0/spells'],
    ['a null nested feature', [{ id: 'a', name: 'a', features: [null] }], '/entries/0/features/0'],
    ['a malformed source inside a nested feature', [{ id: 'a', name: 'a', features: [{ name: 'f', spells: {} }] }], '/entries/0/features/0/spells'],
  ];

  for (const version of [1, 2] as const) {
    for (const [name, entries, path] of cases) {
      it(`reports ${name} at its JSON Pointer in a version-${version} catalog`, () => {
        expect(paths(() => loadCatalog(envelope(version, entries)))).toEqual(expect.arrayContaining([expect.stringContaining(path)]));
        expect(paths(() => loadCatalogSources(envelope(version, entries)))).toEqual(expect.arrayContaining([expect.stringContaining(path)]));
      });
    }
    it(`reports a non-array entries container in a version-${version} catalog`, () => {
      expect(paths(() => loadCatalog(envelope(version, {})))).toContain('/entries');
      expect(paths(() => loadCatalogSources(envelope(version, 'entries')))).toContain('/entries');
    });
  }

  it('still converts well-formed sources beside a malformed sibling before reporting it', () => {
    expect(paths(() => loadCatalogSources(v1Catalog([source('ok', {}), null])))).toEqual(expect.arrayContaining([expect.stringContaining('/entries/1')]));
  });
});

describe('shared template libraries', () => {
  const template = (id: string, steps: Template['steps'] = []) => ({ id, parameters: {}, steps });

  it('loads a library and resolves templates supplied by another library', () => {
    const base = loadTemplateLibrary({
      format: 'dmmap-daggerheart', version: 2, kind: 'templates', templates: [template('base')],
    });
    const dependent = loadTemplateLibrary({
      format: 'dmmap-daggerheart', version: 2, kind: 'templates',
      templates: [template('dependent', [{ type: 'call', template: 'base', args: {} }])],
    }, { templates: base.templates });
    expect(dependent.templates[0].id).toBe('dependent');
  });

  it('rejects duplicate names, unknown references and cycles across libraries', () => {
    const shared = [template('shared')];
    expect(() => validateTemplateLibrary({
      format: 'dmmap-daggerheart', version: 2, kind: 'templates',
      templates: [template('shared')],
    }, { templates: shared })).toThrow(CatalogValidationError);
    expect(() => validateTemplateLibrary({
      format: 'dmmap-daggerheart', version: 2, kind: 'templates',
      templates: [template('caller', [{ type: 'call', template: 'missing', args: {} }])],
    })).toThrow('Unknown template');
    const a = [template('a', [{ type: 'call', template: 'b', args: {} }])];
    expect(() => validateTemplateLibrary({
      format: 'dmmap-daggerheart', version: 2, kind: 'templates',
      templates: [template('b', [{ type: 'call', template: 'a', args: {} }])],
    }, { templates: a })).toThrow('cycle');
  });
});
