// Scripted edits on the test catalogs' entries, through the editor model's own calls (the ones the controls make). For each
// common step type (`COMMON_STEPS`) and each trigger kind: change a number, change a text, toggle an option, remove the step and
// move it, on catalog entries that use it (test-common-steps-card holds each in several behaviours); add it to a fresh behaviour of every kind that accepts it. Every result must pass the real
// validator, and only what was targeted may change: the whole entry is compared with the original edited by hand
// (same keys, same order, same values elsewhere), plus the JSON Pointers that differ.
import { describe, expect, it } from 'vitest';
import { CATEGORIES, type Category, type Trigger } from '../automation/schema';
import { entryChecks, validateEntry } from './checks';
import { COMMON_STEPS, SHAPES, STEPS, TRIGGERS } from './descriptors';
import { placeOf, stepUnavailable } from './contexts';
import {
  addRule, addStep, childPointer, EntryModel, getAt, textNamesFor,
} from './model';
import type { EntryFile as CatalogFile } from '../test-support/catalog-rules';
import { testCatalogFiles as catalogFiles } from '../test-support/test-catalogs';
import { isObject } from '../core/util/json';

type Json = Record<string, unknown>;
const TRIGGER_KINDS = Object.keys(TRIGGERS) as Array<Trigger['type']>;

/** The pointers of the leaves that differ between two JSON values (a changed array length counts as the array). */
function changedPointers(before: unknown, after: unknown, at = ''): string[] {
  if (Array.isArray(before) && Array.isArray(after) && before.length === after.length)
    return before.flatMap((item, i) => changedPointers(item, after[i], childPointer(at, i)));
  if (isObject(before) && isObject(after)) {
    const keys = new Set([...Object.keys(before), ...Object.keys(after)]);
    return [...keys].flatMap(key => !(key in before) || !(key in after) ? [childPointer(at, key)] : changedPointers(before[key], after[key], childPointer(at, key)));
  }
  return JSON.stringify(before) === JSON.stringify(after) ? [] : [at || ''];
}

interface Occurrence {
  file: CatalogFile;
  pointer: string;
  step: Json;
  kind: Trigger['type'];
  rulePointer: string;
  listPointer: string;
  index: number;
}

/** Every step of an entry that has a descriptor (nested steps too), with the kind of the behaviour it belongs to. */
function occurrences(file: CatalogFile): Occurrence[] {
  const found: Occurrence[] = [];
  const visit = (value: unknown, at: string, rule?: { pointer: string; kind: Trigger['type'] }): void => {
    if (Array.isArray(value)) { value.forEach((item, i) => visit(item, childPointer(at, i), rule)); return; }
    if (!isObject(value)) return;
    let current = rule;
    if (isObject(value.trigger) && typeof value.trigger.type === 'string' && Array.isArray(value.steps))
      current = { pointer: at, kind: value.trigger.type as Trigger['type'] };
    const match = /^(.*\/(?:steps|then|else))\/(\d+)$/.exec(at);
    if (current && match && typeof value.type === 'string' && Object.hasOwn(STEPS, value.type))
      found.push({ file, pointer: at, step: value, kind: current.kind, rulePointer: current.pointer, listPointer: match[1], index: Number(match[2]) });
    for (const [key, child] of Object.entries(value)) visit(child, childPointer(at, key), current);
  };
  visit(file.entry, '');
  return found;
}

const all = catalogFiles().flatMap(occurrences);
const named = (item: Occurrence) => `${item.file.category}/${item.file.stem}${item.pointer}`;

/** Up to `count` occurrences from different entries, spread over the list. */
function sample(list: Occurrence[], count = 3): Occurrence[] {
  const picked: Occurrence[] = [];
  const entries = new Set<string>();
  for (const index of [0, Math.floor(list.length / 2), list.length - 1, 1, list.length - 2]) {
    const item = list[index];
    if (!item || entries.has(item.file.stem + item.file.category)) continue;
    entries.add(item.file.stem + item.file.category);
    picked.push(item);
    if (picked.length === count) break;
  }
  return picked;
}

const model = (file: CatalogFile) => new EntryModel(file.category, String(file.entry.id), 'revision', structuredClone(file.entry));

/** The original with one value set by plain JS (an independent way to write it). */
function expectedSet(original: Json, pointer: string, value: unknown): string {
  const copy = structuredClone(original);
  const keys = pointer.slice(1).split('/').map(key => key.replace(/~1/g, '/').replace(/~0/g, '~'));
  let at: any = copy;
  for (const key of keys.slice(0, -1)) at = at[key];
  if (value === undefined) delete at[keys.at(-1)!]; else at[keys.at(-1)!] = value;
  return JSON.stringify(copy);
}

function expectedSplice(original: Json, listPointer: string, from: number, to?: number): string {
  const copy = structuredClone(original);
  const list = getAt(copy, listPointer) as unknown[];
  const [item] = list.splice(from, 1);
  if (to !== undefined) list.splice(to, 0, item);
  return JSON.stringify(copy);
}

interface Tally { done: number; skipped: number }
const tally: Record<string, Tally> = {};
const count = (key: string, did: boolean) => { const t = tally[key] ??= { done: 0, skipped: 0 }; if (did) t.done++; else t.skipped++; };

/** The step's own top-level fields of a kind, with their current values. */
function fieldsOf(item: Occurrence, kinds: string[]): Array<[string, unknown]> {
  const table = STEPS[String(item.step.type)].fields;
  return Object.entries(item.step).filter(([key]) => Object.hasOwn(table, key) && kinds.includes(table[key].kind));
}

/** The first whole number of at least 1 inside a step's own settings (not in its nested steps or behaviours). */
function firstNumber(value: unknown, at: string): { pointer: string; value: number } | undefined {
  if (typeof value === 'number') return Number.isInteger(value) && value >= 1 ? { pointer: at, value } : undefined;
  if (Array.isArray(value)) return value.map((item, i) => firstNumber(item, childPointer(at, i))).find(Boolean);
  if (!isObject(value)) return undefined;
  for (const [key, child] of Object.entries(value)) {
    if (['steps', 'then', 'else', 'automation', 'outcomes'].includes(key)) continue;
    const found = firstNumber(child, childPointer(at, key));
    if (found) return found;
  }
  return undefined;
}

function check(problems: string[], where: string, ok: boolean, what: string): void {
  if (!ok) problems.push(`${where}: ${what}`);
}

/** Applies one edit, then checks the result validates and equals the hand-edited original; `targets` are the pointers that may differ. */
function verifyEdit(problems: string[], item: Occurrence, label: string, edit: (m: EntryModel) => void, expected: string, targets?: string[]): void {
  const m = model(item.file);
  edit(m);
  const where = `${named(item)} [${label}]`;
  const diagnostics = validateEntry(item.file.category, m.entry);
  check(problems, where, diagnostics.length === 0, `does not validate: ${diagnostics.map(d => `${d.path} ${d.message}`).join('; ')}`);
  check(problems, where, JSON.stringify(m.entry) === expected, 'changed more than the target (or changed key order)');
  if (targets) check(problems, where, JSON.stringify(changedPointers(item.file.entry, m.entry)) === JSON.stringify(targets), `changed ${JSON.stringify(changedPointers(item.file.entry, m.entry))}`);
  check(problems, where, m.dirty(), 'not marked as changed');
}

describe('scripted edits of the common step types, on catalog entries', () => {
  it('has catalog entries for every common step type', () => {
    for (const type of COMMON_STEPS) expect(all.some(item => item.step.type === type), type).toBe(true);
  });

  for (const type of COMMON_STEPS) {
    it(`edits "${type}" steps: number, text, option, remove and move`, () => {
      const problems: string[] = [];
      for (const kind of TRIGGER_KINDS) {
        for (const item of sample(all.filter(entry => entry.step.type === type && entry.kind === kind))) {
          const original = item.file.entry;
          // A number goes up by one.
          const number = fieldsOf(item, ['number', 'whole', 'decimal']).find(([, value]) => typeof value === 'number' && Number.isInteger(value) && value >= 0);
          count(`${type}/${kind}/number`, !!number);
          if (number) {
            const pointer = childPointer(item.pointer, number[0]);
            verifyEdit(problems, item, `number ${number[0]}`, m => m.set(pointer, (number[1] as number) + 1), expectedSet(original, pointer, (number[1] as number) + 1), [pointer]);
          }
          // A number inside the step's settings (an effect's duration, a dice count, a table row's amount) goes up by one.
          if (!number) {
            const nested = firstNumber(item.step, item.pointer);
            count(`${type}/${kind}/nested-number`, !!nested);
            if (nested) {
              const m = model(item.file);
              m.set(nested.pointer, nested.value + 1);
              if (!validateEntry(item.file.category, m.entry).length)
                check(problems, `${named(item)} [${nested.pointer}]`, JSON.stringify(m.entry) === expectedSet(original, nested.pointer, nested.value + 1)
                  && JSON.stringify(changedPointers(original, m.entry)) === JSON.stringify([nested.pointer]), 'changed more than the target');
              else count(`${type}/${kind}/nested-number/blocked`, true);
            }
          }
          // The settings of an effect given by the step: its text and its kind (the controls of the effect's box).
          for (const [key, descriptor] of Object.entries(STEPS[type].fields)) {
            const box = item.step[key];
            if (descriptor.shape !== 'effect' || !isObject(box)) continue;
            for (const [subKey, sub] of Object.entries(SHAPES.effect.fields)) {
              const pointer = childPointer(childPointer(item.pointer, key), subKey);
              const current = box[subKey];
              const values = sub.kind === 'text' && typeof current === 'string' ? [`${current} (edited)`]
                : sub.kind === 'choice' && current !== undefined ? (sub.options ?? []).map(option => option.value).filter(option => option !== current) : [];
              for (const value of values) {
                const m = model(item.file);
                m.set(pointer, value);
                if (validateEntry(item.file.category, m.entry).length) continue;
                check(problems, `${named(item)} [${subKey}]`, JSON.stringify(m.entry) === expectedSet(original, pointer, value)
                  && JSON.stringify(changedPointers(original, m.entry)) === JSON.stringify([pointer]), 'changed more than the target');
                count(`${type}/${kind}/effect-${sub.kind}`, true);
                break;
              }
            }
          }
          // A text gets an addition.
          const text = fieldsOf(item, ['text', 'name']).find(([key, value]) => typeof value === 'string' && value.trim() && !(key === 'label' && item.step.id === value));
          count(`${type}/${kind}/text`, !!text);
          if (text) {
            const pointer = childPointer(item.pointer, text[0]);
            const value = `${text[1]} (edited)`;
            verifyEdit(problems, item, `text ${text[0]}`, m => m.set(pointer, value), expectedSet(original, pointer, value), [pointer]);
          }
          // An option is switched (a present switch flips; a "true-only" one is removed when it was on).
          // removeEffect's `self` is not an option but a form: without it the step needs a `key` (schema), so it is not switched.
          const toggle = fieldsOf(item, ['toggle'])
            .find(([key, value]) => typeof value === 'boolean' && !(type === 'removeEffect' && key === 'self'));
          count(`${type}/${kind}/toggle`, !!toggle);
          if (toggle) {
            const pointer = childPointer(item.pointer, toggle[0]);
            const value = toggle[1] === true ? undefined : true;
            verifyEdit(problems, item, `toggle ${toggle[0]}`, m => m.set(pointer, value), expectedSet(original, pointer, value), [pointer]);
          }
          // A dropdown is set to another of its choices, and a switch that is not there yet is turned on; whatever the validator
          // accepts must change that value alone (a choice that the step's place does not allow is the validator's to refuse).
          const table = STEPS[type].fields;
          for (const [key, descriptor] of Object.entries(table)) {
            const pointer = childPointer(item.pointer, key);
            const options = descriptor.kind === 'choice' && Object.hasOwn(item.step, key) ? (descriptor.options ?? []).map(option => option.value)
              : descriptor.kind === 'toggle' && !Object.hasOwn(item.step, key) ? [true] : [];
            for (const value of options.filter(option => option !== item.step[key])) {
              const m = model(item.file);
              m.set(pointer, value);
              if (validateEntry(item.file.category, m.entry).length) continue;
              check(problems, `${named(item)} [${key} = ${String(value)}]`, JSON.stringify(m.entry) === expectedSet(original, pointer, value)
                && JSON.stringify(changedPointers(original, m.entry)) === JSON.stringify([pointer]), 'changed more than the target');
              count(`${type}/${kind}/option`, true);
              break;
            }
          }
        }
      }
      // The step is removed and moved. A step whose result later steps read cannot go (or move past them): the validator says so and
      // the editor's checks must show it; the edit is verified on the first entries where nothing depends on the step.
      const verifiedByAction = { remove: 0, move: 0 };
      for (const kind of TRIGGER_KINDS) {
        const candidates = all.filter(entry => entry.step.type === type && entry.kind === kind);
        for (const action of ['remove', 'move'] as const) {
          let verified = 0;
          const seen = new Set<string>();
          for (const item of candidates) {
            if (verified === 3) break;
            const key = item.file.category + item.file.stem;
            if (seen.has(key)) continue;
            const original = item.file.entry;
            const list = getAt(original, item.listPointer) as unknown[];
            const to = item.index + 1 < list.length ? item.index + 1 : item.index - 1;
            if (action === 'move' && to < 0) continue;
            const apply = (edit: EntryModel) => { if (action === 'remove') edit.remove(item.pointer); else edit.move(item.listPointer, item.index, to); };
            const expected = action === 'remove' ? expectedSplice(original, item.listPointer, item.index) : expectedSplice(original, item.listPointer, item.index, to);
            const m = model(item.file);
            apply(m);
            if (validateEntry(item.file.category, m.entry).length) {
              count(`${type}/${kind}/${action}/blocked`, true);
              check(problems, `${named(item)} [${action}]`, entryChecks(item.file.category, m.entry, source => textNamesFor(m, source.replace(/\/automation$/, ''))).some(c => c.severity === 'error'), 'invalid, but the checks show no error');
              continue;
            }
            seen.add(key);
            verified++;
            verifyEdit(problems, item, action, apply, expected);
          }
          // A kind where every catalog use is depended on (or alone in its list) has nothing to verify; the checks were asserted above.
          count(`${type}/${kind}/${action}`, verified > 0);
          verifiedByAction[action] += verified;
        }
      }
      // (Every catalog use counter is declared for something that reads it; removing a fresh one is covered below.)
      if (type !== 'counter') expect(verifiedByAction.remove, `${type}: removes verified`).toBeGreaterThan(0);
      expect(verifiedByAction.move, `${type}: moves verified`).toBeGreaterThan(0);
      expect(problems).toEqual([]);
    }, 120_000);
  }

  it('reports what was covered', () => {
    const lines = COMMON_STEPS.map(type => `${type}: ${TRIGGER_KINDS.map(kind => {
      const entries = sample(all.filter(item => item.step.type === type && item.kind === kind)).length;
      return entries ? `${kind}=${entries}` : '';
    }).filter(Boolean).join(' ')}`);
    expect(lines.every(line => line.includes('='))).toBe(true);
  });
});

interface RuleAt { file: CatalogFile; pointer: string; rule: Json; kind: Trigger['type'] }

/** Every behaviour of an entry (nested ones too) with its pointer. */
function rulesAt(file: CatalogFile): RuleAt[] {
  const found: RuleAt[] = [];
  const visit = (value: unknown, at: string): void => {
    if (Array.isArray(value)) { value.forEach((item, i) => visit(item, childPointer(at, i))); return; }
    if (!isObject(value)) return;
    if (/\/rules\/\d+$/.test(at) && isObject(value.trigger) && typeof value.trigger.type === 'string')
      found.push({ file, pointer: at, rule: value, kind: value.trigger.type as Trigger['type'] });
    for (const [key, child] of Object.entries(value)) visit(child, childPointer(at, key));
  };
  visit(file.entry, '');
  return found;
}

describe('scripted edits of behaviours, per trigger kind', () => {
  const rules = catalogFiles().flatMap(rulesAt);

  for (const kind of TRIGGER_KINDS) {
    it(`edits "${kind}" behaviours: text, trigger setting, Only if, move and remove`, () => {
      const problems: string[] = [];
      const list = rules.filter(item => item.kind === kind);
      expect(list.length, `${kind}: catalog behaviours`).toBeGreaterThan(0);
      const picked = [0, Math.floor(list.length / 3), Math.floor(list.length * 2 / 3), list.length - 1].map(index => list[index]);
      const done = new Set<string>();
      for (const item of picked) {
        const original = item.file.entry;
        const where = `${item.file.category}/${item.file.stem}${item.pointer}`;
        const attempt = (label: string, edit: (m: EntryModel) => void, expected: string, targets?: string[]): void => {
          const m = model(item.file);
          edit(m);
          const diagnostics = validateEntry(item.file.category, m.entry);
          if (diagnostics.length) {
            // An edit that breaks something else (a behaviour another one follows) must show in the checks.
            check(problems, `${where} [${label}]`, entryChecks(item.file.category, m.entry, source => textNamesFor(m, source.replace(/\/automation$/, ''))).some(c => c.severity === 'error'), 'invalid, but the checks show no error');
            return;
          }
          done.add(label);
          check(problems, `${where} [${label}]`, JSON.stringify(m.entry) === expected, 'changed more than the target');
          if (targets) check(problems, `${where} [${label}]`, JSON.stringify(changedPointers(original, m.entry)) === JSON.stringify(targets), 'other pointers changed');
        };
        const texts = isObject(item.rule.texts) ? Object.entries(item.rule.texts).find(([, value]) => typeof value === 'string' && value) : undefined;
        if (texts) {
          const pointer = childPointer(childPointer(item.pointer, 'texts'), texts[0]);
          attempt('text', m => m.set(pointer, `${texts[1]} (edited)`), expectedSet(original, pointer, `${texts[1]} (edited)`), [pointer]);
        }
        for (const [key, descriptor] of Object.entries(TRIGGERS[kind].fields)) {
          const trigger = item.rule.trigger as Json;
          const pointer = childPointer(childPointer(item.pointer, 'trigger'), key);
          const values = descriptor.kind === 'choice' && key in trigger ? (descriptor.options ?? []).map(option => option.value).filter(option => option !== trigger[key])
            : descriptor.kind === 'toggle' ? [trigger[key] === true ? undefined : true] : [];
          for (const value of values) {
            const m = model(item.file);
            m.set(pointer, value);
            if (validateEntry(item.file.category, m.entry).length) continue;
            attempt(`trigger ${key}`, edit => edit.set(pointer, value), expectedSet(original, pointer, value), [pointer]);
            break;
          }
        }
        if (item.rule.condition !== undefined) {
          const pointer = childPointer(item.pointer, 'condition');
          attempt('only if removed', m => m.set(pointer, undefined), expectedSet(original, pointer, undefined), [pointer]);
        }
        const [rulesPointer, index] = [item.pointer.slice(0, item.pointer.lastIndexOf('/')), Number(item.pointer.slice(item.pointer.lastIndexOf('/') + 1))];
        const siblings = getAt(original, rulesPointer) as unknown[];
        const to = index + 1 < siblings.length ? index + 1 : index - 1;
        if (to >= 0) attempt('move', m => m.move(rulesPointer, index, to), expectedSplice(original, rulesPointer, index, to));
        attempt('remove', m => m.remove(item.pointer), expectedSplice(original, rulesPointer, index));
      }
      // (A claim's offering behaviour names it, so removing it is refused and the checks say so; the other edits are verified.)
      expect(done.size, `${kind}: edits verified`).toBeGreaterThanOrEqual(kind === 'claim' || kind === 'passive' ? 2 : 3);
      expect(problems).toEqual([]);
    });
  }
});

describe('adding steps and behaviours', () => {
  /** A catalog entry of a category (the first one with automation). */
  const entryOf = (category: Category): CatalogFile => catalogFiles().find(file => file.category === category && isObject(file.entry.automation))
    ?? catalogFiles().find(file => file.category === category)!;

  for (const type of COMMON_STEPS) {
    it(`adds "${type}" to a fresh behaviour of every kind that accepts it`, () => {
      const problems: string[] = [];
      const placed: string[] = [];
      const categories = STEPS[type].placement.categories ?? ['domain-cards' as Category];
      for (const category of categories) {
        const file = entryOf(category);
        for (const kind of TRIGGER_KINDS) {
          const m = model(file);
          const names = textNamesFor(m, '');
          const rulePointer = addRule(m, '/automation', kind, names);
          const rule = m.get(rulePointer) as unknown as { trigger: Trigger };
          if (stepUnavailable(type, placeOf(rule as never, false, category))) continue;
          const steps = childPointer(rulePointer, 'steps');
          // A step that reads a use needs the use declared first (the step picker offers the declaration right there).
          if (type === 'use') {
            const holder = addRule(m, '/automation', 'passive', names);
            addStep(m, childPointer(holder, 'steps'), undefined, 'counter', names);
          }
          const withoutStep = JSON.stringify(m.entry);
          const added = addStep(m, steps, undefined, type, names);
          placed.push(`${category}/${kind}`);
          const where = `${category}/${file.stem} ${kind} + ${type}`;
          const diagnostics = validateEntry(category, m.entry);
          check(problems, where, diagnostics.length === 0, diagnostics.map(d => `${d.path} ${d.message}`).join('; '));
          check(problems, where, !entryChecks(category, m.entry, source => textNamesFor(m, source.replace(/\/automation$/, ''))).some(c => c.severity === 'error'), 'the checks report an error');
          // Everything before the new behaviour is untouched.
          const before = structuredClone(file.entry) as Json;
          const rules = getAt(m.entry, '/automation/rules') as unknown[];
          const originalRules = isObject(before.automation) && Array.isArray(before.automation.rules) ? before.automation.rules : [];
          check(problems, where, JSON.stringify(rules.slice(0, originalRules.length)) === JSON.stringify(originalRules), 'changed an existing behaviour');
          check(problems, where, rules.length === originalRules.length + (type === 'use' ? 2 : 1), 'did not add the expected behaviours');
          // Removing the new step brings back the entry as it was (the texts it made required stay, as the GM sees them).
          const kept = JSON.parse(JSON.stringify(m.entry)) as Json;
          m.remove(added);
          const rest = JSON.parse(withoutStep) as Json;
          check(problems, where, JSON.stringify(changedPointers(rest, m.entry).filter(path => !path.includes('/texts') && !path.endsWith('/label'))) === '[]', 'removing the new step left something behind');
          check(problems, where, JSON.stringify(kept) !== JSON.stringify(m.entry), 'removing did nothing');
        }
      }
      expect(placed.length, `${type} was placed nowhere`).toBeGreaterThan(0);
      expect(problems).toEqual([]);
    });
  }

  it('adds a behaviour of every kind on the add-a-behaviour panel, with its texts prefilled, in every category', () => {
    const problems: string[] = [];
    for (const category of CATEGORIES) {
      const file = catalogFiles().find(item => item.category === category)!;
      for (const kind of TRIGGER_KINDS) {
        const m = model(file);
        const pointer = addRule(m, '/automation', kind, textNamesFor(m, ''));
        const rule = m.get(pointer) as Json;
        const where = `${category}/${file.stem} + ${kind}`;
        check(problems, where, typeof rule.id === 'string' && rule.id.length > 0, 'no id');
        if (kind !== 'passive') check(problems, where, typeof rule.label === 'string' && rule.label.length > 0, 'no label');
        const diagnostics = validateEntry(category, m.entry);
        check(problems, where, diagnostics.length === 0, diagnostics.map(d => `${d.path} ${d.message}`).join('; '));
        // Only the automation grew; no other part of the entry moved.
        const changed = changedPointers(file.entry, m.entry).filter(path => !path.startsWith('/automation'));
        check(problems, where, changed.length === 0, `changed ${changed.join(', ')}`);
      }
    }
    expect(problems).toEqual([]);
  });

  it('starts a new "Only continue if" step with a message, so the entry validates the moment it is added', () => {
    // Regression: the step's defaults had an empty message, which the validator refuses, so the first thing a GM saw was an error.
    const file = catalogFiles().find(item => item.category === 'domain-cards')!;
    const m = model(file);
    const names = textNamesFor(m, '');
    const rule = addRule(m, '/automation', 'action', names);
    const step = addStep(m, childPointer(rule, 'steps'), undefined, 'require', names);
    expect(String(m.get(`${step}/unavailable`)).trim()).not.toBe('');
    expect(validateEntry(file.category, m.entry)).toEqual([]);
  });

  it('prefills a behaviour\'s texts from the entry\'s name', () => {
    const file = catalogFiles().find(item => item.category === 'weapons')!;
    for (const kind of ['action', 'roll', 'event'] as const) {
      const m = model(file);
      const rule = m.get(addRule(m, '/automation', kind, textNamesFor(m, ''))) as Json;
      const texts = isObject(rule.texts) ? Object.values(rule.texts) : [];
      expect(texts.length + (typeof rule.label === 'string' ? 1 : 0), kind).toBeGreaterThan(0);
      for (const value of texts) if (typeof value === 'string') expect(value, kind).not.toBe('');
    }
  });
});
