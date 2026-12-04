import { describe, expect, it } from 'vitest';
import { loadCatalog, loadCatalogSources, loadTemplateLibrary } from './catalog';
import { CatalogValidationError } from './diagnostics';
import { validateTemplateLibrary } from './validate';
import { isAutomation, type Template } from './schema';
import { withTexts } from '../test-support/automation-texts';

const v2Catalog = (entries: unknown[]) => ({
  format: 'dmmap-daggerheart', version: 2, category: 'items', entries,
});
// A source with rules carries its required texts.
const source = (id: string, automation: unknown) => ({ id, name: id,
  automation: (automation as { rules?: unknown }).rules ? withTexts(automation, id) : automation });
const rejectsWith = (code: string) =>
  expect.objectContaining({ diagnostics: expect.arrayContaining([expect.objectContaining({ code })]) });

describe('automation sources without rules', () => {
  it('uses the presence of rules as the discriminator; an empty object or no automation is not a block', () => {
    expect(isAutomation({ rules: [] })).toBe(true);
    expect(isAutomation({})).toBe(false);
    expect(isAutomation(undefined)).toBe(false);
  });

  it('rejects a source without rules as v1-source and does not load it', () => {
    expect(() => loadCatalog(v2Catalog([source('old', {})]))).toThrow(rejectsWith('v1-source'));
    expect(() => loadCatalogSources(v2Catalog([
      source('first', { rules: [{ id: 'new', trigger: { type: 'action' }, label: 'New', steps: [] }] }),
      source('second', { actions: [{ id: 'forage', label: 'Forage', steps: [{ op: 'inventory', itemId: 'rope' }] }] }),
    ]))).toThrow(rejectsWith('v1-source'));
  });

  it('rejects mixed v1 fields beside rules and a version-1 envelope', () => {
    expect(() => loadCatalog(v2Catalog([source('hybrid', { rules: [], actions: [] })])))
      .toThrow(CatalogValidationError);
    expect(() => loadCatalog({ ...v2Catalog([source('migrated', { rules: [] })]), version: 1 })).toThrow(rejectsWith('version'));
  });
});

describe('malformed catalog structures', () => {
  const envelope = (entries: unknown) => v2Catalog(entries as unknown[]);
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

  for (const [name, entries, path] of cases) {
    it(`reports ${name} at its JSON Pointer`, () => {
      expect(paths(() => loadCatalog(envelope(entries)))).toEqual(expect.arrayContaining([expect.stringContaining(path)]));
      expect(paths(() => loadCatalogSources(envelope(entries)))).toEqual(expect.arrayContaining([expect.stringContaining(path)]));
    });
  }
  it('reports a non-array entries container', () => {
    expect(paths(() => loadCatalog(envelope({})))).toContain('/entries');
    expect(paths(() => loadCatalogSources(envelope('entries')))).toContain('/entries');
  });

  it('still lists well-formed sources beside a malformed sibling before reporting it', () => {
    expect(paths(() => loadCatalogSources(v2Catalog([source('ok', { rules: [] }), null])))).toEqual(expect.arrayContaining([expect.stringContaining('/entries/1')]));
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
