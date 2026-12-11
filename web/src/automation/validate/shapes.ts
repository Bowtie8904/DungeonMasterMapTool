// The structural JSON Schema checks and the type-declaration checks.
//
// The schema checks are Ajv's checks for the shared automation-v2.schema.json, generated at build time
// (web/scripts/generate-shapes.mjs -> web/generated/automation-shapes.js) rather than compiled in the page: compiling took
// most of a second in the DM app's WebView on every character sheet.

import type { ErrorObject } from 'ajv';
import * as generated from '../../../generated/automation-shapes.js';
import { pointer } from '../../core/util/json';
import { reject, type Diagnostic } from '../diagnostics';
import type { Catalog, DefinitionKind, Effect, Rule, Signature, Template, TemplateLibrary, ValueType } from '../schema';

/** A schema check: call it, then read `errors` after a failure. */
export type Shape<T> = ((value: unknown) => value is T) & { readonly errors?: ErrorObject[] | null };

const shape = <T>(check: generated.GeneratedShape) => check as Shape<T>;

export const catalogShape = shape<Catalog>(generated.catalogShape);
export const signatureShape = shape<Signature>(generated.signatureShape);
export const libraryShape = shape<TemplateLibrary>(generated.libraryShape);
export const templateShape = shape<Template>(generated.templateShape);
export const definitionShapes = {
  effect: shape<Effect>(generated.effectShape),
  rule: shape<Rule>(generated.ruleShape),
};

export function shapeDiagnostics(errors: readonly ErrorObject[], prefix = ''): Diagnostic[] {
  return errors.filter(error => !['if', 'anyOf', 'oneOf'].includes(error.keyword)).slice(0, 25).map(error => {
    let path = prefix + error.instancePath;
    let message = error.message ?? 'Invalid value';
    if (error.keyword === 'additionalProperties') {
      path = pointer(path, String(error.params.additionalProperty));
      message = 'Unknown field';
    } else if (error.keyword === 'required') {
      path = pointer(path, String(error.params.missingProperty));
      message = 'Required field is missing';
    } else if (error.keyword === 'enum') message = `Expected one of ${JSON.stringify(error.params.allowedValues)}`;
    else if (error.keyword === 'const') message = `Expected ${JSON.stringify(error.params.allowedValue)}`;
    return { path, code: 'schema', message };
  });
}

export function checkType(type: ValueType, path: string, definitions: boolean, inOptional = false): void {
  if (typeof type === 'string') return;
  if ('definition' in type) {
    if (!definitions) reject(path, 'type', 'Effect and rule definitions are only available to registered handlers');
    return;
  }
  if ('optional' in type) {
    if (inOptional) reject(path, 'type', 'Optional types cannot be nested');
    checkType(type.optional, `${path}/optional`, definitions, true);
  } else if ('array' in type) checkType(type.array, `${path}/array`, definitions);
  else if ('object' in type)
    for (const [key, child] of Object.entries(type.object)) checkType(child, pointer(`${path}/object`, key), definitions);
}

export function isOptional(type: ValueType): boolean {
  return typeof type === 'object' && 'optional' in type;
}

export function definitionKind(type: ValueType): DefinitionKind | undefined {
  const inner = typeof type === 'object' && 'optional' in type ? type.optional : type;
  return typeof inner === 'object' && 'definition' in inner ? inner.definition : undefined;
}
