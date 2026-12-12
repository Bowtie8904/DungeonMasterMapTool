// Automation catalog validation: the JSON Schema shape first, then the semantic checks of the `Validator`. Strict and
// non-mutating; a problem throws a `CatalogValidationError` with its diagnostics.
//
// Layout: shapes.ts (JSON Schema), scope.ts (expression scopes), contexts.ts (placement rules and rule classes),
// texts.ts (required texts), size.ts (workflow size limits), validator.ts (the Validator) and steps/ (one validator per
// step type, registered in steps/index.ts). This module is the public API.

import { pointer } from '../../core/util/json';
import { assertJson, CatalogValidationError } from '../diagnostics';
import type { Catalog, Signature, Template, TemplateLibrary, ValidationOptions } from '../schema';
import { catalogShape, checkType, libraryShape, shapeDiagnostics, signatureShape, templateShape } from './shapes';
import { Validator } from './validator';

export { ARMOR_CLEARED_CONTEXT, ARMOR_CLEARED_STEPS, BORROW_CONTEXT, CLAIM_SOURCE_TRACKS, COMPANION_CONTEXT, COUNTER_MAX_CONTEXT,
  CREATION_CONTEXT, DAMAGE_AFTER_CONTEXT, DEATH_MOVE_ACTION_CONTEXT, DEATH_MOVE_CONTEXT, DEATH_MOVE_FIELDS, DEATH_MOVE_SHAPE,
  ENTITY_POOL_CONTEXT, EXPIRY_CONTEXT, FORM_CONTEXT, HELP_ALLY_CONTEXT, HELP_MARKER_CONTEXT, LIFE_WARD_CONTEXT, LINKED_ITEM_CONTEXT,
  NESTED_OPTION_TABLE, PARTY_GRANT_NESTED, REFRESH_USES_CONTEXT, REPLACE_ANCESTRY_CONTEXT, GAIN_ITEM_CONTEXT, REPLACE_EVERYWHERE_CONTEXT,
  REROLL_REST_DIE_CONTEXT, REST_CONFIG_CONTEXT, RESTORE_USE_CONTEXT, SUMMON_CONTEXT, SUMMON_REQUESTED_ROLL, TAG_TEAM_CONTEXT, TRANSFORM_CONTEXT,
  UNARMORED_CONTEXT, isClaimSourceTarget, isExpiryConsequence, isInsteadRewardRule, isLiteralTrackChange, isPassiveRollModifier,
  isRollRewardRule, restRule, chatButtonRule, sheetButtonRule } from './contexts';
export { missingRuleTexts, missingStepTextMessage, missingStepTexts, missingTextMessage, requiredRuleTexts, requiredStepTexts,
  stepTextValue, type RequiredStepText, type RequiredText } from './texts';
export { eventScope } from './scope';
export { MAX_EXPANDED_STEPS, MAX_WORKFLOW_DEPTH } from './size';

function checkHandlers(handlers: Readonly<Record<string, Signature>>): void {
  assertJson(handlers);
  for (const [key, signature] of Object.entries(handlers)) {
    if (!signatureShape(signature))
      throw new CatalogValidationError(shapeDiagnostics(signatureShape.errors ?? [], pointer('/handlers', key)));
    const path = pointer('/handlers', key);
    for (const [name, type] of Object.entries(signature.parameters)) checkType(type, pointer(`${path}/parameters`, name), true);
    if (signature.output) checkType(signature.output, `${path}/output`, false);
  }
}

function checkTemplates(templates: readonly Template[], prefix: string): void {
  templates.forEach((template, i) => {
    if (!templateShape(template)) throw new CatalogValidationError(shapeDiagnostics(templateShape.errors ?? [], pointer(prefix, i)));
  });
}

/** Strict, non-mutating validation. Returns the same object only after structural and semantic checks pass. */
export function validateCatalog(value: unknown, options: ValidationOptions = {}): Catalog {
  try {
    assertJson(value);
    if (!catalogShape(value)) throw new CatalogValidationError(shapeDiagnostics(catalogShape.errors ?? []));
    checkHandlers(options.handlers ?? {});
    checkTemplates(options.templates ?? [], '/options/templates');
    const validator = new Validator(value.category, value.templates, options);
    validator.validateTemplates();
    validator.validateEntries(value.entries);
    return value;
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}

/** Validates a shared template library; `options.templates` supplies the libraries it may call into. */
export function validateTemplateLibrary(value: unknown, options: ValidationOptions = {}): TemplateLibrary {
  try {
    assertJson(value);
    if (!libraryShape(value)) throw new CatalogValidationError(shapeDiagnostics(libraryShape.errors ?? []));
    checkHandlers(options.handlers ?? {});
    checkTemplates(options.templates ?? [], '/options/templates');
    new Validator(undefined, value.templates, options).validateTemplates();
    return value;
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}
