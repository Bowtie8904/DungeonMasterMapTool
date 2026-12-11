import Ajv2020 from 'ajv/dist/2020.js';
import { readdirSync, readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import sharedSchema from '../../../../src/main/resources/daggerheart/automation-v2.schema.json';
import { catalogShape, definitionShapes, libraryShape, signatureShape, templateShape } from './shapes';

// The prebuilt checks (web/scripts/generate-shapes.mjs) must behave exactly like Ajv compiling the schema at runtime, as
// the page did before they were generated: same verdicts, same errors.
const ajv = new Ajv2020({ strict: true, strictRequired: false, allErrors: true, allowUnionTypes: true });
const runtimeCatalog = ajv.compile(sharedSchema);
const runtime = (name: string) => ajv.compile({ $ref: `${sharedSchema.$id}#/$defs/${name}` });

const testItems = new URL('../../../../src/test/resources/test-catalogs/items/', import.meta.url);
const items = readdirSync(testItems).filter(file => file.endsWith('.json'))
  .map(file => JSON.parse(readFileSync(new URL(file, testItems), 'utf8')) as Record<string, unknown>)
  .filter(entry => entry.automation);

function catalog(entries: unknown[]): unknown {
  return { format: 'dmmap-daggerheart', version: 2, category: 'items', entries };
}

/** A copy of `value` with an unknown field, a wrong type and a missing field somewhere in its automation. */
function broken(entry: Record<string, unknown>): unknown {
  const copy = structuredClone(entry) as { automation: { rules: Record<string, unknown>[] } };
  const rule = copy.automation.rules[0];
  rule.unknownField = true;
  rule.id = 42;
  delete rule.trigger;
  return copy;
}

describe('prebuilt schema checks', () => {
  it('has test automation to compare', () => {
    expect(items.length).toBeGreaterThan(3);
  });

  it('agree with runtime-compiled Ajv on valid and broken catalogs', () => {
    for (const value of [catalog(items), ...items.map(item => catalog([item])), ...items.map(item => catalog([broken(item)])), {}, null, 'x']) {
      const expected = runtimeCatalog(value);
      expect(catalogShape(value)).toBe(expected);
      expect(catalogShape.errors ?? null).toEqual(runtimeCatalog.errors ?? null);
    }
    expect(catalogShape(catalog(items))).toBe(true);
    expect(catalogShape(catalog([broken(items[0])]))).toBe(false);
  });

  it('agree with runtime-compiled Ajv for each definition check', () => {
    const checks = [[signatureShape, 'signature'], [libraryShape, 'templateLibrary'], [templateShape, 'template'],
      [definitionShapes.effect, 'effect'], [definitionShapes.rule, 'rule']] as const;
    const samples: unknown[] = [{}, [], null, { id: 'x', steps: [] }, { parameters: {} }, (items[0].automation as { rules: unknown[] }).rules[0]];
    for (const [check, name] of checks) {
      const expected = runtime(name);
      for (const sample of samples) {
        expect(check(sample), `${name}: ${JSON.stringify(sample)}`).toBe(expected(sample));
        expect(check.errors ?? null).toEqual(expected.errors ?? null);
      }
    }
  });
});
