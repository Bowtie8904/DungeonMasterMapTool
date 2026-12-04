// The "add a step type" checklist (docs/DEVELOPMENT.md): every step type of the shared JSON Schema has a runtime handler, a
// validator, an entry-editor descriptor with a name and a summary sentence, and the summary code describes it. The handler and
// validator tables are also exhaustive over the TypeScript `Step` union at compile time.
import { describe, expect, it } from 'vitest';
import schema from '../../../src/main/resources/daggerheart/automation-v2.schema.json';
import { STEPS } from '../entry-editor/descriptors';
import { summarizeSteps } from '../entry-editor/summary';
import { STEP_HANDLERS } from './runtime/steps';
import { STEP_VALIDATORS } from './validate/steps';

const schemaSteps = (schema as unknown as { $defs: { step: { properties: { type: { enum: string[] } } } } })
  .$defs.step.properties.type.enum;
const missing = (table: object) => schemaSteps.filter(type => !Object.hasOwn(table, type));
const extra = (table: object) => Object.keys(table).filter(type => !schemaSteps.includes(type));

describe('every step type of the schema', () => {
  it('lists the step types', () => {
    expect(schemaSteps.length).toBeGreaterThan(80);
  });

  it('has a runtime handler (runtime/steps/index.ts)', () => {
    expect(missing(STEP_HANDLERS)).toEqual([]);
    expect(extra(STEP_HANDLERS)).toEqual([]);
    for (const type of schemaSteps) expect(typeof STEP_HANDLERS[type as keyof typeof STEP_HANDLERS], type).toBe('function');
  });

  it('has a validator (validate/steps/index.ts)', () => {
    expect(missing(STEP_VALIDATORS)).toEqual([]);
    expect(extra(STEP_VALIDATORS)).toEqual([]);
    for (const type of schemaSteps) expect(typeof STEP_VALIDATORS[type as keyof typeof STEP_VALIDATORS], type).toBe('function');
  });

  it('has an entry-editor descriptor with a name, help and a summary sentence (entry-editor/descriptors.ts)', () => {
    expect(missing(STEPS)).toEqual([]);
    expect(extra(STEPS)).toEqual([]);
    const incomplete = schemaSteps.filter(type => [STEPS[type].name, STEPS[type].help, STEPS[type].summary]
      .some(text => typeof text !== 'string' || !text.trim()));
    expect(incomplete).toEqual([]);
  });

  it('is summarized in plain words from its defaults (entry-editor/summary.ts)', () => {
    const unsummarized = schemaSteps.filter(type => {
      const [line] = summarizeSteps([{ type, ...STEPS[type].defaults }]);
      return !line?.text.trim() || /undefined|NaN|\[object/.test(line.text);
    });
    expect(unsummarized).toEqual([]);
  });
});
