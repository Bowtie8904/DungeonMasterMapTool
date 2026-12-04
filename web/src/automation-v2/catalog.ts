import { assertJson, CatalogValidationError, isObject, pointer, reject } from './diagnostics';
import { compactAutomation, convertV1Automation } from './convert-v1';
import { catalogTextNames } from './required-texts';
import { inspectAutomation, owningTasks } from './inventory';
import { validateCatalog, validateTemplateLibrary } from './validate';
import type { Catalog, CatalogSource, Category, TemplateLibrary, ValidationOptions } from './schema';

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

export type AutomationKind = 'v1' | 'v2' | undefined;
export interface SourceReport {
  path: string;
  status: 'converted' | 'v2' | 'legacy';
  entryId?: string;
  name?: string;
}
export interface LegacySource extends SourceReport {
  status: 'legacy';
  automation: unknown;
  diagnostics: CatalogValidationError['diagnostics'];
  fields: string[];
  owners: string[];
}
export interface CatalogSources {
  catalog: Catalog;
  sources: SourceReport[];
  legacy: LegacySource[];
}

/**
 * Task M2: what a sheet row says when its automation is still in the retired version-1 format (it could not be converted on
 * load). The stored data is kept as it is; the v2 runtime never runs it.
 */
export const UNCONVERTED_AUTOMATION = 'Its automation is in the retired version-1 format and could not be converted to v2, so its actions are '
  + 'unavailable. Re-add it from the compendium, or have the DM convert the data once (npm run automation:migrate-data).';

/** Whether a source's automation is non-empty version-1 automation (an empty object or no automation carries nothing). */
export function unconvertedAutomation(automation: unknown): boolean {
  return isObject(automation) && !Object.hasOwn(automation, 'rules') && Object.keys(automation).length > 0;
}

/** The fields through which a stored version-1 effect instance carried automation (task M5: none of them runs any more). */
const V1_EFFECT_AUTOMATION = ['actions', 'modifiers', 'rollOptions', 'rollTriggers', 'mitigation', 'resources', 'damage', 'die', 'rest'] as const;

/**
 * Task M5: whether a stored effect instance is a version-1 instance (no v2 `key` or `automation`) that carries automation in any of
 * its v1 fields. Such automation does not run, so the effects page shows `UNCONVERTED_AUTOMATION` for it.
 */
export function storedV1EffectAutomation(effect: unknown): boolean {
  if (!isObject(effect) || typeof effect.key === 'string' || Object.hasOwn(effect, 'automation')) return false;
  return V1_EFFECT_AUTOMATION.some(field => {
    const value = effect[field];
    return Array.isArray(value) ? value.length > 0 : value !== undefined && value !== null;
  });
}

/** Rules is a reserved v2 discriminator; an empty object remains a v1 source. */
export function automationKind(automation: unknown): AutomationKind {
  if (!isObject(automation)) return 'v1';
  return Object.hasOwn(automation, 'rules') ? 'v2' : 'v1';
}

/** Malformed containers are skipped here; the structural validator that runs afterwards reports them with their JSON Pointer. */
function visitSources(
  entries: unknown[],
  visit: (source: CatalogSource, path: string, entry: boolean, top: CatalogSource) => void,
): void {
  const walk = (source: unknown, path: string, entry: boolean, top: CatalogSource): void => {
    if (!isObject(source)) return;
    visit(source as CatalogSource, path, entry, top);
    for (const key of ['features', 'spells'] as const) {
      const children = source[key];
      if (Array.isArray(children)) children.forEach((child, i) => walk(child, `${path}/${key}/${i}`, false, top));
    }
  };
  entries.forEach((entry, i) => { if (isObject(entry)) walk(entry, `/entries/${i}`, true, entry as CatalogSource); });
}

/** Converts/validates each explicit source independently and returns unsupported v1 sources separately. */
export function loadCatalogSources(input: unknown, options: ValidationOptions = {}): CatalogSources {
  const value = typeof input === 'string' ? parseCatalogJson(input) : input;
  try {
    assertJson(value);
    if (!isObject(value)) reject('', 'catalog', 'Expected a catalog object');
    if (value.version !== 1 && value.version !== 2)
      reject('/version', 'version', `Supported catalog versions are 1 and 2; received ${JSON.stringify(value.version) ?? 'missing'}`);
    if (value.version === 1 && value.templates !== undefined)
      reject('/templates', 'v1-ambiguous', 'v1 templates metadata conflicts with the v2 template namespace');
    const result = structuredClone(value) as Record<string, unknown>;
    result.version = 2;
    const sources: SourceReport[] = [];
    const legacy: LegacySource[] = [];
    const resourceOwners = new Map<string, string>();
    if (Array.isArray(result.entries)) visitSources(result.entries, (source, path, entry, top) => {
      const automation = source.automation;
      if (automation === undefined) return;
      const identity = {
        path: `${path}/automation`,
        ...(entry && typeof source.id === 'string' ? { entryId: source.id } : {}),
        ...(typeof source.name === 'string' ? { name: source.name } : {}),
      };
      if (automationKind(automation) === 'v2') {
        sources.push({ ...identity, status: 'v2' });
        return;
      }
      if (value.version === 2) {
        reject(`${path}/automation`, 'v1-source', 'Version-2 catalogs cannot contain a version-1 automation source; migrate this source or keep the catalog envelope at version 1');
      }
      try {
        // Task Z1: a catalog's converted source leaves out the action triggers' default timing and visibility (`compactAutomation`).
        source.automation = compactAutomation(convertV1Automation(automation, value.category as Category, identity.path, resourceOwners,
          entry ? identity.name : undefined, identity.name, catalogTextNames(value.category as string | undefined, top, source)));
        sources.push({ ...identity, status: 'converted' });
      } catch (error) {
        if (!(error instanceof CatalogValidationError)) throw error;
        const findings = inspectAutomation(automation);
        const unsupported = findings.filter(finding => !finding.mapping || !finding.mapping.converts);
        const fields = unsupported.map(finding => finding.path);
        const owners: string[] = owningTasks(unsupported);
        // Cross-source/external resource bindings and source-tag selectors have no field of their own; task N owns them.
        // Any other rejection without an owning field is a converter gap and is reported as A2.
        if (error.diagnostics.some(diagnostic => diagnostic.code === 'v1-reference') && !owners.includes('N')) owners.push('N');
        // The damage dialog v1 opens from a posted attack's or an effect's chat damage button (bus.damage, by feature or effect name) has no
        // field of its own either; task G2 owns the chat follow-up actions that resolve it.
        if (error.diagnostics.some(diagnostic => diagnostic.code === 'v1-chat-damage') && !owners.includes('G2')) owners.push('G2');
        // A roll trigger's `selectAmount.heal` (Siphon Essence) heals the HP the adversary marked on the posted damage; the row
        // converts otherwise, and G2 (G2c, with Siphon Essence's hostOwned damage follow-up) owns the heal form.
        if (error.diagnostics.some(diagnostic => diagnostic.code === 'v1-trigger-heal') && !owners.includes('G2')) owners.push('G2');
        // Task I5: `specialAction: "vitality"` converts but for its permanent card vaulting, which J (J4, handler:card-vaulting) owns.
        if (error.diagnostics.some(diagnostic => diagnostic.code === 'v1-card-vault') && !owners.includes('J')) owners.push('J');
        // Task K3: an entry with a Splendor kind other than Stunning Sunlight (`splendorAction`) has a named blocker; task K owns it, even when
        // another of its fields (Invigoration's host-rolled resource dice) is what the converter reports first.
        if ((error.diagnostics.some(diagnostic => diagnostic.code === 'v1-splendor') || JSON.stringify(automation).includes('"splendorAction":')) && !owners.includes('K')) owners.push('K');
        // Task K7: an anyActor, party or allActors target (code `v1-target`) has a named blocker; task K owns it.
        if (error.diagnostics.some(diagnostic => diagnostic.code === 'v1-target') && !owners.includes('K')) owners.push('K');
        // Task K7: an effect v1's host replaces on every character (endOnSourceSevere or exclusiveSource on a target action) needs the
        // proposed replaceSourceEverywhere stacking; task K owns it.
        if (error.diagnostics.some(diagnostic => diagnostic.code === 'v1-host-stacking' && /endOnSourceSevere|exclusiveSource/.test(diagnostic.path))
          && !owners.includes('K')) owners.push('K');
        // Task I7: an aura channel benefit needs its element named in the catalog data (`channelBenefit.auraElement`), a catalog
        // change awaiting approval; task I owns it.
        if (error.diagnostics.some(diagnostic => diagnostic.code === 'v1-aura-element') && !owners.includes('I')) owners.push('I');
        // Task L2c: a host stacking difference v1 keeps (task G3x: a claimed effect is no longer one, see "Claim stacking") has no
        // field of its own; G3 (chat claims) owns it.
        if (error.diagnostics.some(diagnostic => diagnostic.code === 'v1-host-stacking') && !owners.includes('G3')) owners.push('G3');
        legacy.push({ ...identity, status: 'legacy', automation: structuredClone(automation),
          diagnostics: error.diagnostics, fields, owners: owners.length ? owners.sort() : ['A2'] });
        sources.push({ ...identity, status: 'legacy' });
        delete source.automation;
      }
    });
    const catalog = structuredClone(validateCatalog(result, options));
    return { catalog, sources, legacy };
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
}

/** Foundation entry point only: existing browser/host compendium loaders remain on v1. */
export function loadCatalog(input: unknown, options: ValidationOptions = {}): Catalog {
  const value = typeof input === 'string' ? parseCatalogJson(input) : input;
  try {
    if (isObject(value) && value.version === 1) {
      const result = loadCatalogSources(value, options);
      if (result.legacy.length) {
        throw new CatalogValidationError(result.legacy.flatMap(source => source.diagnostics), value);
      }
      return result.catalog;
    }
    if (isObject(value) && value.version === 2) {
      if (Array.isArray(value.entries)) visitSources(value.entries, (source, path) => {
        if (source.automation !== undefined && automationKind(source.automation) === 'v1')
          reject(`${path}/automation`, 'v1-source', 'Version-2 catalogs cannot contain a version-1 automation source; migrate this source or keep the catalog envelope at version 1');
      });
      return structuredClone(validateCatalog(value, options));
    }
    if (!isObject(value)) reject('', 'catalog', 'Expected a catalog object');
    reject('/version', 'version', `Supported catalog versions are 1 and 2; received ${JSON.stringify(value.version) ?? 'missing'}`);
  } catch (error) {
    if (!(error instanceof CatalogValidationError)) throw error;
    throw new CatalogValidationError(error.diagnostics, value);
  }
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
