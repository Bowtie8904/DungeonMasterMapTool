// The structural JSON Schema checks (Ajv, compiled from the shared automation-v2.schema.json) and type-declaration checks.

import Ajv2020, { type ErrorObject } from 'ajv/dist/2020.js';
import sharedSchema from '../../../../src/main/resources/daggerheart/automation-v2.schema.json';
import { pointer } from '../../core/util/json';
import { reject, type Diagnostic } from '../diagnostics';
import type { Catalog, DefinitionKind, Effect, Rule, Signature, Template, TemplateLibrary, ValueType } from '../schema';

export const ajv = new Ajv2020({ strict: true, strictRequired: false, allErrors: true, allowUnionTypes: true });
export const catalogShape = ajv.compile<Catalog>(sharedSchema);
export const signatureShape = ajv.compile<Signature>({ $ref: `${sharedSchema.$id}#/$defs/signature` });
export const libraryShape = ajv.compile<TemplateLibrary>({ $ref: `${sharedSchema.$id}#/$defs/templateLibrary` });
export const templateShape = ajv.compile<Template>({ $ref: `${sharedSchema.$id}#/$defs/template` });
export const definitionShapes = {
  effect: ajv.compile<Effect>({ $ref: `${sharedSchema.$id}#/$defs/effect` }),
  rule: ajv.compile<Rule>({ $ref: `${sharedSchema.$id}#/$defs/rule` }),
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
