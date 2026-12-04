// Task CE1: every trigger, event, step type and field of the JSON Schema has a descriptor (and every choice of an enumerated field
// a plain label), and no descriptor names something the schema lacks. A schema change that adds a field fails here, naming it,
// until descriptors.ts describes it, so no format feature silently becomes uneditable in the entry editor.
import Ajv2020 from 'ajv/dist/2020.js';
import { describe, expect, it } from 'vitest';
import schema from '../../../src/main/resources/daggerheart/automation-v2.schema.json';
import { EVENTS, NOUNS, ROLL_ON_OPTIONS, SETTING_PHRASES, SHAPES, STEP_GROUPS, STEPS, TRACK_OPTIONS, TRIGGERS } from './descriptors';
import { catalogFiles, rulesOf, stepsIn } from '../test-support/entry-catalog';
import type { FieldDescriptor, FieldTable, ShapeName } from './types';

type Node = Record<string, unknown>;
const defs = (schema as unknown as { $defs: Record<string, Node> }).$defs;
const refName = (ref: string) => ref.replace('#/$defs/', '');

/** Shared shapes by the definition that holds them (`effectEnd` is an item of `effectEnds`). */
const SHAPE_ROOTS: Record<ShapeName, Node> = {
  rule: defs.rule, texts: defs.texts, rulePresentation: defs.rulePresentation, invite: defs.invite, automation: defs.automation,
  automationPresentation: defs.automationPresentation, effect: defs.effect, effectEnd: defs.effectEnds.items as Node, dice: defs.dice,
  rollModifierDice: defs.rollModifierDice, effectWeapon: defs.effectWeapon, effectFeature: defs.effectFeature,
  formFeature: defs.formFeature, companionOption: defs.companionOption,
};
const SHAPE_REFS: Record<string, ShapeName> = { ...Object.fromEntries(Object.keys(SHAPE_ROOTS).map(name => [name, name as ShapeName])),
  effectEnds: 'effectEnd' };
delete SHAPE_REFS.effectEnd;
/**
 * Definitions the editor edits as one value with its own control (a formula, a typed value, a resource picker), so their inner
 * keys are not fields. The catalog envelope, entries and template libraries are not part of a behaviour (the Basics tab edits the
 * entry's own fields with variant-fields.ts).
 */
const LEAVES = new Set(['expression', 'value', 'valueType', 'stateType', 'parameters', 'arguments', 'signature', 'resourceRef']);
/** References to other descriptor tables: a trigger, a step or a list of steps. */
const isStepReference = (name: string) => name === 'trigger' || name === 'steps' || name === 'step' || name.endsWith('Step');

interface SchemaField { enum: Set<string | number>; shape?: ShapeName; pattern?: string }

/** The field paths ("reset.per", "outcomes.text") of a schema object, with their enumerated values and shared shapes. */
function schemaFields(root: Node, skipType: boolean): Map<string, SchemaField> {
  const out = new Map<string, SchemaField>();
  const at = (path: string) => { if (!out.has(path)) out.set(path, { enum: new Set() }); return out.get(path)!; };
  const visit = (node: unknown, path: string, alternative: boolean, top: boolean): void => {
    if (!node || typeof node !== 'object') return;
    const value = node as Node;
    if (typeof value.$ref === 'string') {
      const name = refName(value.$ref);
      if (SHAPE_REFS[name]) { if (path) at(path).shape = SHAPE_REFS[name]; return; }
      if (LEAVES.has(name) || isStepReference(name)) return;
      return visit(defs[name], path, alternative, false);
    }
    if (path && Array.isArray(value.enum)) (value.enum as Array<string | number>).forEach(item => at(path).enum.add(item));
    if (path && alternative && (typeof value.const === 'string' || typeof value.const === 'number')) at(path).enum.add(value.const);
    if (path && typeof value.pattern === 'string') at(path).pattern = value.pattern;
    if (value.properties && typeof value.properties === 'object')
      for (const [key, child] of Object.entries(value.properties as Node)) {
        if (top && skipType && key === 'type') continue;
        const childPath = path ? `${path}.${key}` : key;
        at(childPath);
        visit(child, childPath, false, false);
      }
    if (value.items) visit(value.items, path, alternative, false);
    for (const key of ['anyOf', 'oneOf'] as const)
      if (Array.isArray(value[key])) (value[key] as unknown[]).forEach(child => visit(child, path, true, top));
    if (Array.isArray(value.allOf)) (value.allOf as unknown[]).forEach(child => visit(child, path, alternative, top));
  };
  visit(root, '', false, true);
  return out;
}

/** The field paths a descriptor table names, nested `fields` included (a field with a `shape` is described by that shape). */
function descriptorFields(table: FieldTable, prefix = ''): Map<string, FieldDescriptor> {
  const out = new Map<string, FieldDescriptor>();
  for (const [key, descriptor] of Object.entries(table)) {
    const path = prefix ? `${prefix}.${key}` : key;
    out.set(path, descriptor);
    if (descriptor.fields) for (const [sub, child] of descriptorFields(descriptor.fields, path)) out.set(sub, child);
  }
  return out;
}

/** Problems of one descriptor table against its schema object, in words that name the place to fix. */
function compare(owner: string, schemaTable: Map<string, SchemaField>, table: FieldTable): string[] {
  const problems: string[] = [];
  const described = descriptorFields(table);
  for (const [path, info] of schemaTable) {
    const descriptor = described.get(path);
    if (!descriptor) { problems.push(`${owner}: schema field "${path}" has no descriptor`); continue; }
    if (info.shape && descriptor.shape !== info.shape)
      problems.push(`${owner}: field "${path}" is a shared "${info.shape}" but its descriptor says shape ${descriptor.shape ?? '(none)'}`);
    const options = (descriptor.options ?? []).map(option => option.value);
    const values = [...info.enum];
    const missing = values.filter(item => !options.includes(item));
    const extra = values.length ? options.filter(item => !values.includes(item)) : [];
    if (missing.length) problems.push(`${owner}: field "${path}" has no plain label for ${missing.map(item => JSON.stringify(item)).join(', ')}`);
    if (extra.length) problems.push(`${owner}: field "${path}" offers ${extra.map(item => JSON.stringify(item)).join(', ')}, which the schema lacks`);
    if (!values.length && options.length && !info.pattern)
      problems.push(`${owner}: field "${path}" offers choices but the schema does not enumerate it`);
    if (info.pattern) {
      const pattern = new RegExp(info.pattern);
      const bad = options.filter(item => !pattern.test(String(item)));
      if (bad.length) problems.push(`${owner}: field "${path}" offers ${bad.join(', ')}, which the schema pattern rejects`);
    }
  }
  for (const path of described.keys()) if (!schemaTable.has(path)) problems.push(`${owner}: descriptor field "${path}" is not in the schema`);
  return problems;
}

const triggerSchema = defs.trigger as { properties: { type: { enum: string[] } }; allOf: Array<{ if: { properties: { type: { const: string } } }; then: Node }> };
const stepSchema = defs.step as { properties: { type: { enum: string[] } }; allOf: Array<{ if: { properties: { type: { const: string } } }; then: { $ref: string } }> };
const eventEnum = ((triggerSchema.allOf.find(item => item.if.properties.type.const === 'event')!.then.properties as Node).event as { enum: string[] }).enum;

const sameSet = (label: string, schemaNames: readonly string[], described: readonly string[]) => {
  const missing = schemaNames.filter(name => !described.includes(name));
  const extra = described.filter(name => !schemaNames.includes(name));
  return [...missing.map(name => `${label} "${name}" has no descriptor`), ...extra.map(name => `descriptor ${label} "${name}" is not in the schema`)];
};

describe('CE1 descriptor coverage of automation-v2.schema.json', () => {
  it('describes every trigger type, event and step type, and nothing else', () => {
    expect([
      ...sameSet('trigger', triggerSchema.properties.type.enum, Object.keys(TRIGGERS)),
      ...sameSet('event', eventEnum, Object.keys(EVENTS)),
      ...sameSet('step type', stepSchema.properties.type.enum, Object.keys(STEPS)),
    ]).toEqual([]);
  });

  it('describes every field of every trigger, step and shared shape, and every enumerated choice', () => {
    const problems: string[] = [];
    for (const branch of triggerSchema.allOf) {
      const type = branch.if.properties.type.const as keyof typeof TRIGGERS;
      if (TRIGGERS[type]) problems.push(...compare(`trigger "${type}"`, schemaFields(branch.then, true), TRIGGERS[type].fields));
    }
    for (const type of stepSchema.properties.type.enum) {
      const branch = stepSchema.allOf.find(item => item.if.properties.type.const === type);
      if (!branch) { problems.push(`step "${type}" has no schema definition`); continue; }
      if (STEPS[type]) problems.push(...compare(`step "${type}"`, schemaFields(defs[refName(branch.then.$ref)], true), STEPS[type].fields));
    }
    for (const [name, root] of Object.entries(SHAPE_ROOTS))
      problems.push(...compare(`shape "${name}"`, schemaFields(root, false), SHAPES[name as ShapeName].fields));
    const tracks = ((defs.resourceRef.anyOf as Node[])[0].properties as { track: { enum: string[] } }).track.enum;
    problems.push(...sameSet('track', tracks, TRACK_OPTIONS.map(option => String(option.value))));
    expect(problems).toEqual([]);
  });

  it('fails loudly, naming the field, when the schema gains one', () => {
    const extended = structuredClone(defs.useStep) as { properties: Node };
    extended.properties.newField = { type: 'boolean' };
    expect(compare('step "use"', schemaFields(extended, true), STEPS.use.fields)).toEqual(['step "use": schema field "newField" has no descriptor']);
  });

  it('gives every descriptor a name, help, a known group and summary placeholders of its own fields', () => {
    const problems: string[] = [];
    const check = (owner: string, table: FieldTable) => {
      for (const [path, descriptor] of descriptorFields(table)) {
        if (!descriptor.name.trim() || !descriptor.help.trim()) problems.push(`${owner}.${path}: name or help is empty`);
        if (descriptor.kind === 'choice' && !descriptor.options?.length && owner !== 'trigger "roll"') problems.push(`${owner}.${path}: a choice without options`);
      }
    };
    for (const [type, step] of Object.entries(STEPS)) {
      if (!step.name.trim() || !step.help.trim() || !step.summary.trim()) problems.push(`step "${type}": name, help or summary is empty`);
      if (!STEP_GROUPS[step.group]) problems.push(`step "${type}": unknown group ${step.group}`);
      check(`step "${type}"`, step.fields);
      // Task CE7: the variants' sentences too; "{amount*noun}" counts a field with a resource field or a `NOUNS` noun.
      const templates = [step.summary, ...(step.variants ?? []).map(variant => variant.summary)];
      for (const variant of step.variants ?? [])
        for (const key of typeof variant.when === 'string' ? [variant.when] : variant.when)
          if (!step.fields[key]) problems.push(`step "${type}": summary variant for unknown field "${key}"`);
      for (const match of templates.join(' ').matchAll(/\{[+-]?([\w.]+)(?:\*(\w+))?(?:\|\w+)?\}/g)) {
        if (match[2] !== undefined && !step.fields[match[2]] && !NOUNS[match[2]]) problems.push(`step "${type}": unknown noun "${match[2]}"`);
        const path = match[1].split('.');
        if (match[1] === 'settings') {
          for (const key of Object.keys(SETTING_PHRASES[type] ?? {})) if (!step.fields[key]) problems.push(`step "${type}": setting phrase for unknown field "${key}"`);
          if (!SETTING_PHRASES[type]) problems.push(`step "${type}": summary uses {settings} without setting phrases`);
          continue;
        }
        if (match[1] === 'pick') { if (!step.fields.min || !step.fields.max) problems.push(`step "${type}": {pick} needs min and max`); continue; }
        let table: FieldTable | undefined = step.fields;
        let found: FieldDescriptor | undefined;
        for (const key of path) {
          found = table?.[key];
          table = found?.fields ?? (found?.shape ? SHAPES[found.shape].fields : undefined);
        }
        if (!found) problems.push(`step "${type}": summary names "${match[1]}", which is not a field`);
      }
      for (const key of Object.keys(step.phrases ?? {})) if (!step.fields[key.split('|')[0]]) problems.push(`step "${type}": phrases for unknown field "${key}"`);
    }
    for (const [type, trigger] of Object.entries(TRIGGERS)) check(`trigger "${type}"`, trigger.fields);
    for (const [name, shape] of Object.entries(SHAPES)) check(`shape "${name}"`, shape.fields);
    expect(problems).toEqual([]);
  });

  it('gives every step type a new-step default that the JSON Schema accepts, and every trigger too', () => {
    const ajv = new Ajv2020({ strict: true, strictRequired: false, allErrors: true, allowUnionTypes: true });
    ajv.addSchema(schema);
    const step = ajv.compile({ $ref: `${schema.$id}#/$defs/step` });
    const trigger = ajv.compile({ $ref: `${schema.$id}#/$defs/trigger` });
    const problems: string[] = [];
    for (const [type, descriptor] of Object.entries(STEPS))
      if (!step({ type, ...descriptor.defaults })) problems.push(`step "${type}": ${ajv.errorsText(step.errors)}`);
    for (const [type, descriptor] of Object.entries(TRIGGERS))
      if (!trigger({ type, ...descriptor.defaults })) problems.push(`trigger "${type}": ${ajv.errorsText(trigger.errors)}`);
    expect(problems).toEqual([]);
  });

  it('gives an example from the maintained catalog for every step type, trigger and event the catalog uses', () => {
    const steps = new Map<string, Set<string>>();
    const triggers = new Map<string, Set<string>>();
    const events = new Map<string, Set<string>>();
    const add = (map: Map<string, Set<string>>, key: string, where: string) => { if (!map.has(key)) map.set(key, new Set()); map.get(key)!.add(where); };
    for (const file of catalogFiles()) {
      const where = `${file.category}/${file.stem}`;
      for (const { rule } of rulesOf(file)) {
        const ruleTrigger = rule.trigger as { type: string; event?: string };
        add(triggers, ruleTrigger.type, where);
        if (ruleTrigger.event) add(events, ruleTrigger.event, where);
        stepsIn(rule.steps, item => add(steps, item.type as string, where));
      }
    }
    const problems: string[] = [];
    const check = (label: string, names: Record<string, { example?: { category: string; entry: string } }>, used: Map<string, Set<string>>) => {
      for (const [name, descriptor] of Object.entries(names)) {
        const example = descriptor.example && `${descriptor.example.category}/${descriptor.example.entry}`;
        if (used.has(name) && !example) problems.push(`${label} "${name}" is used (${[...used.get(name)!][0]}) but has no example`);
        if (example && !used.get(name)?.has(example)) problems.push(`${label} "${name}": its example ${example} does not use it`);
      }
    };
    check('step', STEPS, steps);
    check('trigger', TRIGGERS, triggers);
    check('event', EVENTS, events);
    expect(problems).toEqual([]);
  });

  it('offers only roll kinds the schema accepts for "Which roll"', () => {
    const on = ((triggerSchema.allOf.find(item => item.if.properties.type.const === 'roll')!.then.properties as Node).on as { pattern: string }).pattern;
    expect(ROLL_ON_OPTIONS.filter(option => !new RegExp(on).test(String(option.value)))).toEqual([]);
  });
});
