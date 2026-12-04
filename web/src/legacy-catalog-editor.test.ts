import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

const source = new URL('./', import.meta.url);

function files(directory: URL): URL[] {
  return readdirSync(directory, { withFileTypes: true }).flatMap(entry => entry.isDirectory()
    ? files(new URL(`${entry.name}/`, directory))
    : /\.(ts|css|html)$/.test(entry.name) && !entry.name.endsWith('.test.ts') ? [new URL(entry.name, directory)] : []);
}

describe('legacy catalog editor removal', () => {
  it('leaves no editor module, entry point, close guard or editor styles in the web client', () => {
    expect(existsSync(new URL('catalog-editor.ts', source))).toBe(false);
    const checked = files(source);
    expect(checked.some(file => file.pathname.endsWith('/dm-compendium.ts'))).toBe(true);
    for (const file of checked) {
      const text = readFileSync(file, 'utf8');
      for (const legacy of ['Edit JSON catalogs', 'catalog-editor', 'CatalogEditor', 'catalog-tabs',
        'dmmtCanCloseCatalog', 'dmmtRequestCloseCatalog', 'Save to JSON']) {
        expect(text, `${file.pathname} still references ${legacy}`).not.toContain(legacy);
      }
    }
  });

  it('saves Customize copy through the Save as new endpoint', () => {
    const dialog = readFileSync(new URL('variant-dialog.ts', source), 'utf8');
    expect(dialog).toContain('/entries`');
    expect(dialog).not.toContain('existingId');
    expect(readFileSync(new URL('dm-compendium.ts', source), 'utf8')).toContain('openVariantDialog');
  });
});
