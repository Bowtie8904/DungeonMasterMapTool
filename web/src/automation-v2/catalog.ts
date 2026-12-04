import { isObject, pointer } from '../core/util/json';
import { assertJson, CatalogValidationError, reject } from './diagnostics';
import { validateCatalog, validateTemplateLibrary } from './validate';
import { isAutomation, type Catalog, type CatalogSource, type TemplateLibrary, type ValidationOptions } from './schema';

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

export interface SourceReport {
  path: string;
  entryId?: string;
  name?: string;
}
export interface CatalogSources {
  catalog: Catalog;
  sources: SourceReport[];
}

/**
 * What a sheet row or stored effect says when its automation is in the unsupported version-1 format (it has no `rules`): such
 * automation never runs. The stored data is kept as it is.
 */
export const UNSUPPORTED_AUTOMATION = 'Its automation is in the unsupported version-1 format, so its actions are unavailable. '
  + 'Rewrite its automation as automation v2 (edit its catalog entry, or remove and re-add it on the sheet).';

/**
 * Whether a source's automation is non-empty and not a v2 block (an empty object or no automation carries nothing). Such
 * automation never runs; the sheet and the compendium report it.
 */
export function unsupportedAutomation(automation: unknown): boolean {
  return isObject(automation) && !Object.hasOwn(automation, 'rules') && Object.keys(automation).length > 0;
}

/** The fields through which a version-1 effect instance carried its automation. */
const VERSION_1_EFFECT_FIELDS = ['actions', 'modifiers', 'rollOptions', 'rollTriggers', 'mitigation', 'resources', 'damage', 'die', 'rest'] as const;

/**
 * Whether a stored effect instance is in the version-1 format (no `key` and no `automation`) and carries automation in any of
 * its version-1 fields. That automation never runs, so the effects page shows `UNSUPPORTED_AUTOMATION` for it.
 */
export function unsupportedEffectAutomation(effect: unknown): boolean {
  if (!isObject(effect) || typeof effect.key === 'string' || Object.hasOwn(effect, 'automation')) return false;
  return VERSION_1_EFFECT_FIELDS.some(field => {
    const value = effect[field];
    return Array.isArray(value) ? value.length > 0 : value !== undefined && value !== null;
  });
}

/** The diagnostic message (code `v1-source`) of an automation source that is not a v2 block. */
export const UNSUPPORTED_SOURCE = 'Version-1 automation (no rules) is not supported and does not run. Rewrite its automation as automation v2 (edit its catalog entry, or remove and re-add it on the sheet)';

/** Malformed containers are skipped here; the structural validator that runs afterwards reports them with their JSON Pointer. */
function visitSources(entries: unknown[], visit: (source: CatalogSource, path: string, entry: boolean) => void): void {
  const walk = (source: unknown, path: string, entry: boolean): void => {
    if (!isObject(source)) return;
    visit(source as CatalogSource, path, entry);
    for (const key of ['features', 'spells'] as const) {
      const children = source[key];
      if (Array.isArray(children)) children.forEach((child, i) => walk(child, `${path}/${key}/${i}`, false));
    }
  };
  entries.forEach((entry, i) => { if (isObject(entry)) walk(entry, `/entries/${i}`, true); });
}

/**
 * Validates a version-2 catalog and lists its explicit automation sources in document order (an entry, then its features and
 * spells, depth first). A source that is not a v2 block is rejected with code `v1-source`.
 */
export function loadCatalogSources(input: unknown, options: ValidationOptions = {}): CatalogSources {
  const value = typeof input === 'string' ? parseCatalogJson(input) : input;
  try {
    assertJson(value);
    if (!isObject(value)) reject('', 'catalog', 'Expected a catalog object');
    if (value.version !== 2)
      reject('/version', 'version', `Supported catalog version is 2; received ${JSON.stringify(value.version) ?? 'missing'}`);
    const sources: SourceReport[] = [];
    if (Array.isArray(value.entries)) visitSources(value.entries, (source, path, entry) => {
      if (source.automation === undefined) return;
      if (!isAutomation(source.automation)) reject(`${path}/automation`, 'v1-source', UNSUPPORTED_SOURCE);
      sources.push({ path: `${path}/automation`, ...(entry && typeof source.id === 'string' ? { entryId: source.id } : {}),
        ...(typeof source.name === 'string' ? { name: source.name } : {}) });
    });
    const catalog = structuredClone(validateCatalog(value, options));
    return { catalog, sources };
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}

/** Loads and validates one version-2 catalog. */
export function loadCatalog(input: unknown, options: ValidationOptions = {}): Catalog {
  return loadCatalogSources(input, options).catalog;
}

/** Loads one shared template library; callers supply already-loaded libraries through options.templates. */
export function loadTemplateLibrary(input: unknown, options: ValidationOptions = {}): TemplateLibrary {
  const value = typeof input === 'string' ? parseCatalogJson(input) : input;
  try {
    return structuredClone(validateTemplateLibrary(value, options));
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}
