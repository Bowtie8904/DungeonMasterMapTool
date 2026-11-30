import { assertJson, CatalogValidationError, isObject, pointer, reject } from './diagnostics';
import { convertV1Catalog } from './convert-v1';
import { validateCatalog } from './validate';
import type { Catalog, ValidationOptions } from './schema';

/** JSON.parse alone would silently replace duplicate automation keys before validation could see them. */
export function parseCatalogJson(text: string): unknown {
  if (text.length > 8 * 1024 * 1024) reject('', 'limit', 'Catalog text exceeds 8 Mi characters');
  let value: unknown;
  try { value = JSON.parse(text); }
  catch (error) {
    if (!(error instanceof SyntaxError)) throw error;
    reject('', 'json', `Invalid JSON: ${error.message}`);
  }
  let offset = 0;
  const whitespace = () => { while (offset < text.length && /\s/.test(text[offset])) offset++; };
  const string = (): string => {
    const start = offset++;
    while (text[offset] !== '"') {
      if (text[offset] === '\\') offset++;
      offset++;
    }
    offset++;
    return JSON.parse(text.slice(start, offset)) as string;
  };
  function scan(path: string, depth: number): void {
    if (depth > 64) reject(path, 'limit', 'JSON nesting exceeds 64');
    whitespace();
    if (text[offset] === '{') {
      offset++; whitespace();
      const keys = new Set<string>();
      if (text[offset] === '}') { offset++; return; }
      do {
        whitespace();
        const keyOffset = offset;
        const key = string();
        const at = pointer(path, key);
        if (keys.has(key)) reject(at, 'duplicate-key', `Duplicate JSON key "${key}" at character ${keyOffset + 1}`);
        keys.add(key);
        whitespace(); offset++;
        scan(at, depth + 1); whitespace();
      } while (text[offset++] === ',');
    } else if (text[offset] === '[') {
      offset++; whitespace();
      if (text[offset] === ']') { offset++; return; }
      let index = 0;
      do { scan(pointer(path, index++), depth + 1); whitespace(); } while (text[offset++] === ',');
    } else if (text[offset] === '"') string();
    else while (offset < text.length && !/[\s,\]}]/.test(text[offset])) offset++;
  }
  try {
    scan('', 0);
    assertJson(value);
    return value;
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}

/** Foundation entry point only: existing browser/host compendium loaders remain on v1. */
export function loadCatalog(input: unknown, options: ValidationOptions = {}): Catalog {
  const value = typeof input === 'string' ? parseCatalogJson(input) : input;
  try {
    assertJson(value);
    if (!isObject(value)) reject('', 'catalog', 'Expected a catalog object');
    if (value.version === 1) return convertV1Catalog(value, options);
    if (value.version === 2) return structuredClone(validateCatalog(value, options));
    reject('/version', 'version', `Supported catalog versions are 1 and 2; received ${JSON.stringify(value.version) ?? 'missing'}`);
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}
