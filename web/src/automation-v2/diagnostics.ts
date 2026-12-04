export interface Diagnostic {
  path: string;
  code: string;
  message: string;
  category?: string;
  entryId?: string;
  entryName?: string;
}

export function isObject(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

export function pointer(path: string, key: string | number): string {
  return `${path}/${String(key).replace(/~/g, '~0').replace(/\//g, '~1')}`;
}

export class CatalogValidationError extends Error {
  readonly diagnostics: readonly Diagnostic[];
  constructor(diagnostics: readonly Diagnostic[], document?: unknown) {
    const category = isObject(document) && typeof document.category === 'string' ? document.category : undefined;
    const detailed = diagnostics.map(diagnostic => {
      const match = /^\/entries\/(\d+)(?:\/|$)/.exec(diagnostic.path);
      const entry: unknown = match && isObject(document) && Array.isArray(document.entries) ? document.entries[Number(match[1])] : undefined;
      return { ...diagnostic, ...(category ? { category } : {}),
        ...(isObject(entry) && typeof entry.id === 'string' ? { entryId: entry.id } : {}),
        ...(isObject(entry) && typeof entry.name === 'string' ? { entryName: entry.name } : {}) };
    });
    super(detailed.map(diagnostic => {
      const entry = diagnostic.entryId ? ` entry "${diagnostic.entryId}" (${diagnostic.entryName ?? 'unnamed'})` : '';
      return `${diagnostic.category ?? 'Catalog'}${entry} ${diagnostic.path || '/'}: ${diagnostic.message}`;
    }).join('\n'));
    this.name = 'CatalogValidationError';
    this.diagnostics = detailed;
  }
}

export function reject(path: string, code: string, message: string): never {
  throw new CatalogValidationError([{ path, code, message }]);
}

export function assertJson(value: unknown): void {
  let nodes = 0;
  const ancestors = new Set<object>();
  function visit(node: unknown, path: string, depth: number): void {
    if (++nodes > 100000) reject(path, 'limit', 'JSON exceeds 100000 values');
    if (depth > 64) reject(path, 'limit', 'JSON nesting exceeds 64');
    if (node === null || typeof node === 'string' || typeof node === 'boolean') return;
    if (typeof node === 'number') {
      if (!Number.isFinite(node)) reject(path, 'number', 'Numbers must be finite');
      return;
    }
    if (typeof node !== 'object') reject(path, 'json', 'Expected a JSON value');
    if (ancestors.has(node)) reject(path, 'cycle', 'Cyclic JSON is not supported');
    if (!Array.isArray(node) && Object.getPrototypeOf(node) !== Object.prototype && Object.getPrototypeOf(node) !== null)
      reject(path, 'json', 'Expected a plain JSON object');
    if (Array.isArray(node)) for (let i = 0; i < node.length; i++)
      if (!Object.hasOwn(node, i)) reject(pointer(path, i), 'json', 'Sparse arrays are not JSON');
    ancestors.add(node);
    for (const [key, child] of Object.entries(node)) {
      if (['__proto__', 'prototype', 'constructor'].includes(key))
        reject(pointer(path, key), 'reserved', `Reserved field name "${key}"`);
      visit(child, pointer(path, key), depth + 1);
    }
    ancestors.delete(node);
  }
  visit(value, '', 0);
}
