// The editor model (pointer edits that keep untouched parts as they were, behaviours and steps with prefilled texts) and
// the checks (validator diagnostics mapped to the behaviour and step, in words, with fixes).
import { describe, expect, it } from 'vitest';
import { duplicateProblem, entryChecks, hostChecks, stepChain, validateEntry } from './checks';
import {
  addRule, addStep, automationSources, duplicateRule, EntryModel, freshIds, getAt, removeAt, renameRule, setAt, textNamesFor, textsNaming,
} from './model';
import { testCatalogFiles as catalogFiles } from '../test-support/test-catalogs';

const card = () => ({
  id: 'test-card', name: 'Test Card', cardType: 'Ability', domain: 'Bone', level: 1, recall: 0, text: 'Spend Hope.',
  automation: {
    rules: [{
      id: 'r1', label: 'Test Card', trigger: { type: 'action' }, texts: { button: 'Test Card', chatButton: 'Test Card', reportTitle: 'Test Card' },
      steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }, { type: 'report', text: 'Test Card helps.' }],
    }],
  },
});
const names = (model: EntryModel) => (source: string) => textNamesFor(model, source.replace(/\/automation$/, ''));

describe('editor model', () => {
  it('reads and writes JSON Pointers, keeping key order and creating missing objects', () => {
    const value: Record<string, unknown> = { a: 1, 'b/c': { d: [1, 2] }, e: 3 };
    expect(getAt(value, '/b~1c/d/1')).toBe(2);
    setAt(value, '/a', 5);
    expect(Object.keys(value)).toEqual(['a', 'b/c', 'e']);
    setAt(value, '/x/y', true);
    expect(value.x).toEqual({ y: true });
    removeAt(value, '/b~1c/d/0');
    expect(getAt(value, '/b~1c/d')).toEqual([2]);
  });

  it('changes only what was edited and tracks unsaved changes', () => {
    const model = new EntryModel('domain-cards', 'test-card', 'rev', card());
    expect(model.dirty()).toBe(false);
    model.set('/automation/rules/0/steps/0/amount', 2);
    expect(model.dirty()).toBe(true);
    expect(Object.keys(model.entry)).toEqual(Object.keys(card()));
    expect(JSON.stringify(model.get('/automation/rules/0/steps/1'))).toBe(JSON.stringify(card().automation.rules[0].steps[1]));
    model.set('/automation/rules/0/steps/0/amount', 1);
    expect(model.dirty()).toBe(false);
    model.set('/text', 'Changed.');
    model.discard();
    expect(model.entry).toEqual(card());
    model.set('/level', 2);
    model.saved(model.toSave(), 'rev2');
    expect(model.revision).toBe('rev2');
    expect(model.dirty()).toBe(false);
  });

  it('adds behaviours with their texts prefilled, duplicates, reorders and deletes them', () => {
    const model = new EntryModel('domain-cards', 'test-card', 'rev', card());
    const pointer = addRule(model, '/automation', 'action', textNamesFor(model, ''));
    const rule = model.get(pointer) as Record<string, unknown>;
    expect(rule.label).toBe('Test Card');
    expect(rule.texts).toMatchObject({ button: 'Test Card', reportTitle: 'Test Card' });
    expect(typeof rule.id).toBe('string');
    const copy = duplicateRule(model, '/automation/rules/0')!;
    expect(copy).toBe('/automation/rules/1');
    expect((model.get(copy) as { id: string }).id).not.toBe('r1');
    model.move('/automation/rules', 2, 0);
    expect((model.get('/automation/rules/0') as { id: string }).id).toBe(rule.id);
    model.remove('/automation/rules/0');
    expect((model.get('/automation/rules') as unknown[]).length).toBe(2);
    expect(validateEntry('domain-cards', model.entry)).toEqual([]);
  });

  it('adds steps with defaults, unique internal names and the texts the behaviour now needs', () => {
    const model = new EntryModel('domain-cards', 'test-card', 'rev', card());
    addRule(model, '/automation', 'passive', textNamesFor(model, ''));
    const first = addStep(model, '/automation/rules/1/steps', undefined, 'counter', textNamesFor(model, ''));
    const second = addStep(model, '/automation/rules/1/steps', undefined, 'counter', textNamesFor(model, ''));
    expect(model.get(`${first}/id`)).toBe('uses');
    expect(model.get(`${second}/id`)).toBe('uses-2');
    // A roll in an action makes its roll title required: it is prefilled, visibly, in the entry.
    addStep(model, '/automation/rules/0/steps', 0, 'requestRoll', textNamesFor(model, ''));
    expect(model.get('/automation/rules/0/texts/roll')).toBe('Test Card');
    expect((model.get('/automation/rules/0/steps/0') as { type: string }).type).toBe('requestRoll');
  });

  it('renames a behaviour and offers the texts that say the old name', () => {
    const model = new EntryModel('domain-cards', 'test-card', 'rev', card());
    expect(textsNaming(model.get('/automation/rules/0'), 'Test Card', '/automation/rules/0'))
      .toEqual(['/automation/rules/0/texts/button', '/automation/rules/0/texts/chatButton', '/automation/rules/0/texts/reportTitle', '/automation/rules/0/steps/1/text']);
    renameRule(model, '/automation/rules/0', 'Bone Trick', true);
    expect(model.get('/automation/rules/0/label')).toBe('Bone Trick');
    expect(model.get('/automation/rules/0/steps/1/text')).toBe('Bone Trick helps.');
  });

  it('duplicates every test catalog behaviour (the step zoo has every step type) into an entry the validator accepts, with its own internal names', () => {
    const failed: string[] = [];
    const blocked: string[] = [];
    let count = 0;
    for (const file of catalogFiles()) {
      const sources = automationSources(file.entry);
      for (const source of sources) {
        const automation = getAt(file.entry, source.pointer) as { rules?: unknown[] } | undefined;
        (automation?.rules ?? []).forEach((_, i) => {
          const model = new EntryModel(file.category, String(file.entry.id), 'rev', file.entry);
          const pointer = `${source.pointer}/rules/${i}`;
          count++;
          if (duplicateProblem(model, pointer)) { blocked.push(`${file.category}/${file.stem} ${pointer}`); return; }
          const copy = duplicateRule(model, pointer)!;
          const problems = validateEntry(file.category, model.entry);
          if (problems.length) failed.push(`${file.category}/${file.stem} ${copy}: ${problems[0].path} ${problems[0].message}`);
        });
      }
    }
    expect(failed).toEqual([]);
    // Both paths run: most behaviours copy, and the ones that set up something an entry has once are refused.
    expect(blocked.length).toBeGreaterThan(0);
    expect(count - blocked.length).toBeGreaterThan(blocked.length);
  }, 120_000);

  it('gives a copied behaviour fresh declarations and makes its own references follow', () => {
    const model = new EntryModel('domain-cards', 'test-card', 'rev', { id: 'test-card', name: 'Test Card', automation: { rules: [
      { id: 'decl', trigger: { type: 'passive' }, steps: [{ type: 'counter', id: 'uses', max: 1, per: 'longRest' },
        { type: 'resource', id: 'charges', label: 'Charges', initial: 0 }] },
    ] } });
    const copy = duplicateRule(model, '/automation/rules/0')!;
    expect(model.get(`${copy}/steps/0/id`)).toBe('uses-2');
    expect(model.get(`${copy}/steps/1/id`)).toBe('charges-2');
    expect(model.get('/automation/rules/0/steps/0/id')).toBe('uses');
    const inner = { id: 'r', label: 'X', trigger: { type: 'action' }, texts: { button: 'X', reportTitle: 'X' },
      steps: [{ type: 'counter', id: 'n' }, { type: 'use', counter: 'n' }, { type: 'spend', resource: { resource: 'p' }, amount: { expr: 'resources.p + 1' } }] };
    const fake = structuredClone(inner) as Record<string, unknown>;
    freshIds(fake, new Set(['n']));
    expect(fake.steps).toEqual([{ type: 'counter', id: 'n-2' }, { type: 'use', counter: 'n-2' }, inner.steps[2]]);
  });

  it('renames only player texts, never formulas, internal names, result names, effect names or an option label that is its id', () => {
    const rule = { id: 'Bolt', label: 'Bolt', trigger: { type: 'action' }, texts: { button: 'Bolt', reportTitle: 'Bolt!' }, steps: [
      { type: 'choose', prompt: 'Bolt how?', as: 'Bolt', options: [{ id: 'Bolt', label: 'Bolt' }, { id: 'twice', label: 'Bolt twice' }] },
      { type: 'branch', condition: 'contains(results.Bolt, "Bolt")', then: [{ type: 'report', text: 'Bolt hits.' }] },
      { type: 'require', when: { expr: 'hasEffect("Bolt")' }, unavailable: 'No Bolt.' },
      { type: 'applyEffect', effect: { key: 'Bolt', name: 'Bolt', text: 'Bolt burns.' } },
    ] };
    expect(textsNaming(rule, 'Bolt', '')).toEqual(['/texts/button', '/texts/reportTitle', '/steps/0/prompt', '/steps/0/options/1/label',
      '/steps/1/then/0/text', '/steps/2/unavailable', '/steps/3/effect/text']);
  });

  it('renames every test catalog behaviour, updating every suggested text, into a valid entry with every formula unchanged', () => {
    /** Every formula (`expr`) and every string a formula may find things by (effect names and keys, option ids) of an entry. */
    const identities = (value: unknown, at = '', out: string[] = []): string[] => {
      if (Array.isArray(value)) value.forEach((item, i) => identities(item, `${at}/${i}`, out));
      else if (value && typeof value === 'object') for (const [key, child] of Object.entries(value)) {
        if (typeof child === 'string' && (key === 'expr' || key === 'key' || key === 'id' || /\/effect(\/|$)/.test(`${at}/${key}`) && key === 'name'))
          out.push(`${at}/${key}=${child}`);
        identities(child, `${at}/${key}`, out);
      }
      return out;
    };
    const failed: string[] = [];
    let renamed = 0;
    for (const file of catalogFiles()) {
      const before = identities(file.entry);
      for (const source of automationSources(file.entry)) {
        const automation = getAt(file.entry, source.pointer) as { rules?: Array<{ label?: unknown }> } | undefined;
        (automation?.rules ?? []).forEach((rule, i) => {
          if (typeof rule.label !== 'string' || !rule.label.trim()) return;
          const model = new EntryModel(file.category, String(file.entry.id), 'rev', file.entry);
          const pointer = `${source.pointer}/rules/${i}`;
          if (textsNaming(model.get(pointer), rule.label, pointer).length) renamed++;
          renameRule(model, pointer, `${rule.label} Renamed`, true);
          const problems = validateEntry(file.category, model.entry);
          if (problems.length) failed.push(`${file.category}/${file.stem} ${pointer}: ${problems[0].path} ${problems[0].message}`);
          const after = identities(model.entry);
          if (JSON.stringify(after) !== JSON.stringify(before)) failed.push(`${file.category}/${file.stem} ${pointer}: a formula or identity changed`);
        });
      }
    }
    expect(renamed).toBeGreaterThan(0);
    expect(failed).toEqual([]);
  }, 120_000);

  it('lists the automations of an entry and of its features', () => {
    expect(automationSources({ id: 'x', name: 'X', features: [{ name: 'A', text: '' }, { name: 'B', automation: { rules: [] } }] }).map(source => source.pointer))
      .toEqual(['/features/0/automation', '/features/1/automation']);
    expect(automationSources({ id: 'x', name: 'X' }).map(source => source.pointer)).toEqual(['/automation']);
  });
});

describe('editor checks', () => {
  it('maps a missing player text to its behaviour, in words, with the suggested text as a fix', () => {
    const entry = card();
    delete (entry.automation.rules[0].texts as Record<string, unknown>).reportTitle;
    const model = new EntryModel('domain-cards', 'test-card', 'rev', entry);
    const checks = entryChecks('domain-cards', model.entry, names(model));
    expect(checks).toHaveLength(1);
    expect(checks[0]).toMatchObject({ severity: 'error', pointer: '/automation/rules/0/texts/reportTitle', rule: '/automation/rules/0', source: '/automation' });
    expect(checks[0].place).toBe('“Test Card”: Report title');
    expect(checks[0].message).not.toMatch(/texts|chatButton|\//);
    expect(checks[0].technical).toContain('/automation/rules/0/texts/reportTitle');
    expect(checks[0].fix).toMatchObject({ pointer: '/automation/rules/0/texts/reportTitle', value: 'Test Card' });
    model.set(checks[0].fix!.pointer, checks[0].fix!.value);
    expect(entryChecks('domain-cards', model.entry, names(model))).toEqual([]);
  });

  it('maps a step problem to the step, and a step that does not fit to the behaviour kind', () => {
    const entry = card();
    (entry.automation.rules[0].steps as unknown[]).push({ type: 'modify', stat: 'evasion', value: 1 });
    const [check] = entryChecks('domain-cards', entry);
    expect(check.step).toBe('/automation/rules/0/steps/2');
    expect(check.place).toContain('step 3, Bonus to a stat');
    expect(stepChain('/automation/rules/0/steps/2/then/1/amount')).toEqual(['/automation/rules/0/steps/2', '/automation/rules/0/steps/2/then/1']);
  });

  it('warns (without blocking) about a behaviour that does nothing', () => {
    const entry = card();
    entry.automation.rules[0].steps = [];
    const checks = entryChecks('domain-cards', entry);
    expect(checks.map(check => check.severity)).toEqual(['warning']);
  });

  it('reads the host\'s save diagnostics the same way', () => {
    const checks = hostChecks(card(), [{ entryId: 'test-card', entryName: 'Test Card', path: '/automation/rules/0/steps/0/amount', message: 'Expected a number' }]);
    expect(checks[0]).toMatchObject({ severity: 'error', step: '/automation/rules/0/steps/0' });
    expect(checks[0].place).toBe('“Test Card” › step 1, Spend: How much');
  });
});
