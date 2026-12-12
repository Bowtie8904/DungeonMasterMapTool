// "Start from a common pattern" (presets.ts) and the "Whose" dropdown of character fields (expressions.ts
// `parseCharacter`, field-controls.ts `characterControl`): every preset in every category and nesting it is offered in builds a
// valid behaviour with its texts prefilled, a preset that is not offered really does not validate, character formulas round-trip
// over the test catalogs, and a user's case (Test Bond Card, modelled on a card a user built) is built with normal-view controls only.
import { readFileSync } from 'node:fs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { CATEGORIES, type Category, type Rule } from '../automation/schema';
import { installFakeDom, openDialog, settle, type FakeDom, type FakeElement } from '../test-support/fake-dom';
import { entryChecks, validateEntry } from './checks';
import { buildCharacter, buildCharacterList, parseCharacter, parseCharacterList } from './expressions';
import { EntryEditor } from './entry-editor';
import { automationSources, childPointer, EntryModel, getAt, nestedTextNames } from './model';
import { requiredTextFields } from './player-texts';
import { addPreset, PRESETS, presetFits, type PresetId } from './presets';
import { summaryLines, summaryNames } from './summary';
import type { EntryFile as CatalogFile } from '../test-support/catalog-rules';
import { TEST_CATALOG_ROOT as CATALOG_ROOT, testCatalogFiles as catalogFiles } from '../test-support/test-catalogs';
import type { EditorHttp } from './host-api';
import { isObject } from '../core/util/json';

type Json = Record<string, unknown>;

/** The step types of each preset, in order (nested steps of a "For each…" in brackets). */
const SHAPES: Record<PresetId, unknown[]> = {
  statBonus: ['modify'], consumable: ['applyEffect', 'consumeItem'], rollBonus: ['rollModifier', 'spend'], payTo: ['spend', 'applyEffect'],
  makeRoll: ['requestRoll'], helpAllies: ['selectTargets', ['forEach', ['change']]],
};
const shape = (steps: unknown): unknown[] => (steps as Json[]).map(step => step.type === 'forEach' ? [step.type, shape(step.steps)] : step.type);

interface Place { file: CatalogFile; label: string; model: () => EntryModel; pointer: string }

/** An automation nested in an effect of the entry, or one made for the test (a "Pay to do something" behaviour's effect). */
function nestedPlace(file: CatalogFile): Place {
  let found: string | undefined;
  const visit = (value: unknown, at: string): void => {
    if (found) return;
    if (Array.isArray(value)) value.forEach((item, i) => visit(item, childPointer(at, i)));
    else if (isObject(value)) for (const [key, child] of Object.entries(value)) {
      if (key === 'effect' && isObject(child) && isObject(child.automation)) { found = childPointer(childPointer(at, key), 'automation'); return; }
      visit(child, childPointer(at, key));
    }
  };
  visit(file.entry, '');
  const fresh = () => new EntryModel(file.category, String(file.entry.id), 'r', structuredClone(file.entry));
  if (found) return { file, label: `${file.category}/${file.stem} ${found}`, model: fresh, pointer: found };
  const source = automationSources(file.entry)[0].pointer;
  const probe = fresh();
  const rule = addPreset(probe, source, 'payTo', nestedTextNames(probe, source));
  const pointer = `${rule}/steps/1/effect/automation`;
  return {
    file, label: `${file.category}/${file.stem} (new effect) ${pointer}`, pointer,
    model: () => { const model = fresh(); addPreset(model, source, 'payTo', nestedTextNames(model, source)); return model; },
  };
}

/** Per category: the first entry's own automation, the first entry without automation, and an effect's automation. */
function places(category: Category): Place[] {
  const files = catalogFiles().filter(file => file.category === category);
  const top = (file: CatalogFile): Place => {
    const pointer = automationSources(file.entry)[0].pointer;
    return { file, label: `${file.category}/${file.stem} ${pointer}`, pointer,
      model: () => new EntryModel(file.category, String(file.entry.id), 'r', structuredClone(file.entry)) };
  };
  const bare = files.find(file => file.entry.automation === undefined && !Array.isArray(file.entry.features));
  const withNested = files.find(file => JSON.stringify(file.entry).includes('"effect":{') && /"effect":\{[^]*"automation"/.test(JSON.stringify(file.entry))) ?? files[0];
  return [top(files[0]), ...bare && bare !== files[0] ? [top(bare)] : [], nestedPlace(withNested)];
}

describe('presets', () => {
  it('builds a valid behaviour with prefilled texts wherever a preset is offered, and offered only where it validates', () => {
    const offered: Record<string, string[]> = {};
    let built = 0;
    let refused = 0;
    const problems: string[] = [];
    for (const category of CATEGORIES) {
      for (const place of places(category)) {
        const model = place.model();
        expect(validateEntry(category, model.entry), place.label).toEqual([]);
        const names = nestedTextNames(model, place.pointer);
        offered[place.label] = PRESETS.filter(preset => presetFits(model, place.pointer, preset, names));
        for (const preset of PRESETS) {
          const trial = place.model();
          const rule = addPreset(trial, place.pointer, preset, nestedTextNames(trial, place.pointer));
          const value = trial.get(rule) as Json;
          expect(shape(value.steps), `${place.label} ${preset}`).toEqual(SHAPES[preset]);
          expect(typeof value.id).toBe('string');
          if (offered[place.label].includes(preset)) {
            built++;
            const errors = entryChecks(category, trial.entry).filter(check => check.severity === 'error');
            if (errors.length) problems.push(`${place.label} ${preset}: ${errors.map(check => check.technical).join('; ')}`);
            // Its required texts are there, as explicit values (nothing left to prefill).
            for (const field of requiredTextFields(value as unknown as Rule, nestedTextNames(trial, place.pointer)))
              if (field.prefilled || !field.value.trim()) problems.push(`${place.label} ${preset}: ${field.pointer} not filled`);
          } else {
            // Not offered: building it really does not validate, and the problem lies in the new behaviour.
            refused++;
            const diagnostics = validateEntry(category, trial.entry);
            expect(diagnostics.length, `${place.label} ${preset}`).toBeGreaterThan(0);
            expect(diagnostics.some(item => item.path.startsWith(rule)), `${place.label} ${preset}`).toBe(true);
          }
        }
      }
    }
    expect(problems).toEqual([]);
    // Both paths run: presets offered and built, and presets refused where they would not validate.
    expect(built).toBeGreaterThan(0);
    expect(refused).toBeGreaterThan(0);
    // "Potion or consumable" uses up the item: only an item's, consumable's or weapon's own behaviours (a weapon is one unit);
    // everything else fits everywhere.
    for (const [label, list] of Object.entries(offered)) {
      const inventory = /^(items|consumables|weapons)\//.test(label) && !label.includes('/effect/');
      expect(list, label).toEqual(inventory ? [...PRESETS] : PRESETS.filter(preset => preset !== 'consumable'));
    }
  });

  it('fills each preset with the defaults the GM then adjusts', () => {
    const file = catalogFiles().find(item => item.category === 'consumables')!;
    const built = (preset: PresetId) => {
      const model = new EntryModel(file.category, 'x', 'r', structuredClone(file.entry));
      const rule = addPreset(model, '/automation', preset, nestedTextNames(model, '/automation'));
      const { id, ...rest } = model.get(rule) as Json;
      expect(id).toMatch(/^[A-Za-z0-9_-]{6,}$/);
      return rest;
    };
    expect(built('statBonus')).toMatchObject({ trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 1 }] });
    expect(built('consumable')).toMatchObject({ trigger: { type: 'action' }, steps: [{ type: 'applyEffect' }, { type: 'consumeItem', amount: 1 }] });
    expect(built('rollBonus')).toMatchObject({ trigger: { type: 'roll', phase: 'before', on: 'any', activation: 'optional' },
      steps: [{ type: 'rollModifier', value: 1 }, { type: 'spend', resource: { track: 'hope' }, amount: 1 }] });
    expect(built('payTo')).toMatchObject({ trigger: { type: 'action' }, steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }, { type: 'applyEffect' }] });
    expect(built('makeRoll')).toMatchObject({ trigger: { type: 'action' }, steps: [{ type: 'requestRoll', trait: 'Agility', as: 'roll' }] });
    expect(built('helpAllies')).toMatchObject({ trigger: { type: 'action' }, steps: [
      { type: 'selectTargets', from: 'connectedParty', includeSelf: false, min: 1, max: 1, as: 'targets' },
      { type: 'forEach', collection: { expr: 'results.targets' }, item: 'target', steps: [
        { type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1, target: { expr: 'locals.target' } }] }] });
  });

  it('gives a second pick in the same behaviour a result name formulas can read', () => {
    const file = catalogFiles().find(item => item.category === 'domain-cards')!;
    const model = new EntryModel(file.category, 'x', 'r', structuredClone(file.entry));
    const rule = addPreset(model, '/automation', 'helpAllies', nestedTextNames(model, '/automation'));
    const again = addPreset(model, '/automation', 'helpAllies', nestedTextNames(model, '/automation'));
    expect(model.get(`${again}/steps/0/as`)).toBe('targets');
    expect(rule).not.toBe(again);
    expect(validateEntry(model.category, model.entry)).toEqual([]);
  });
});

describe('Whose: character formulas', () => {
  it('reads and builds back every catalog target and "For each" list exactly; anything else stays custom and untouched', () => {
    const counts = { you: 0, picked: 0, each: 0, custom: 0, lists: 0, listsPicked: 0, listsCustom: 0 };
    const problems: string[] = [];
    for (const file of catalogFiles()) {
      const visit = (value: unknown, at: string): void => {
        if (Array.isArray(value)) return value.forEach((item, i) => visit(item, `${at}/${i}`));
        if (!isObject(value)) return;
        if (['change', 'applyEffect', 'removeEffect'].includes(value.type as string)) {
          const formula = parseCharacter(value.target);
          counts[formula.pattern.kind]++;
          const back = buildCharacter(formula);
          if (JSON.stringify(back) !== JSON.stringify(value.target)) problems.push(`${file.stem}${at}: ${JSON.stringify(value.target)} -> ${JSON.stringify(back)}`);
        }
        if (value.type === 'forEach') {
          counts.lists++;
          const formula = parseCharacterList(value.collection);
          if (formula.pattern.kind === 'picked') counts.listsPicked++; else counts.listsCustom++;
          const back = buildCharacterList(formula);
          if (JSON.stringify(back) !== JSON.stringify(value.collection)) problems.push(`${file.stem}${at}: ${JSON.stringify(value.collection)} -> ${JSON.stringify(back)}`);
        }
        for (const [key, child] of Object.entries(value)) visit(child, `${at}/${key}`);
      };
      visit(file.entry, '');
    }
    expect(problems).toEqual([]);
    // Every choice of the dropdown is read from a catalog step (test-character-targets-card); a custom target is in the next test.
    expect(counts.you).toBeGreaterThan(0);
    expect(counts.picked).toBeGreaterThan(0);
    expect(counts.each).toBeGreaterThan(0);
    expect(counts.listsPicked).toBeGreaterThan(0);
    expect(counts.listsCustom).toBeGreaterThan(0);
  });

  it('parses and builds each choice, in both stored forms', () => {
    expect(parseCharacter(undefined).pattern).toEqual({ kind: 'you' });
    expect(buildCharacter({ pattern: { kind: 'you' }, form: 'expr' })).toBeUndefined();
    expect(parseCharacter({ expr: 'coalesce(first(results.targets), actor)' }).pattern).toEqual({ kind: 'picked', name: 'targets' });
    expect(buildCharacter({ pattern: { kind: 'picked', name: 'allies' }, form: 'expr' })).toEqual({ expr: 'coalesce(first(results.allies), actor)' });
    expect(buildCharacter({ pattern: { kind: 'each', item: 'ally' }, form: 'text' })).toBe('locals.ally');
    for (const custom of [{ expr: 'event.claim.source' }, { expr: 'first(results.targets)' }, { expr: 'locals.target ' }, { expr: 'x', other: 1 }, 'locals.a.b']) {
      const formula = parseCharacter(custom);
      expect(formula.pattern.kind).toBe('custom');
      expect(buildCharacter(formula)).toEqual(custom);
    }
    expect(parseCharacterList({ expr: 'results.patronRoll.dice' }).pattern.kind).toBe('custom');
    expect(buildCharacterList({ pattern: { kind: 'picked', name: 'targets' }, form: 'expr' })).toEqual({ expr: 'results.targets' });
  });
});

// ------------------------------------------------------------------------------------------------------------ the screens

const SOLDIERS_BOND_FILE = `${CATALOG_ROOT}domain-cards/test-bond-card.json`;
const SOLDIERS_BOND_TEXT = readFileSync(SOLDIERS_BOND_FILE, 'utf8');
/**
 * The card as the user started it: the catalog file without its automation. The user built the card's automation with these
 * controls and saved it (the catalog files are the source of truth), so the screens start from a copy with it removed.
 */
const SOLDIERS_BOND = (() => {
  const { automation: _built, ...card } = JSON.parse(SOLDIERS_BOND_TEXT) as Json;
  return card as Json;
})();

function host(entry: Json) {
  const calls: Array<{ method: string; url: string }> = [];
  const http: EditorHttp = async (method, url) => {
    calls.push({ method, url });
    if (method === 'GET' && url === `/api/dm/catalog/domain-cards/entries/${String(entry.id)}`)
      return { status: 200, body: { id: entry.id, revision: 'rev-1', entry: structuredClone(entry) } };
    return { status: 404, body: { error: 'Not found' } };
  };
  return { http, calls };
}

const byFocus = (root: FakeElement, key: string) => root.all().find(node => node.dataset.focus === key)!;
async function type(node: FakeElement, value: string): Promise<void> { node.value = value; await node.dispatch('input'); }
async function choose(node: FakeElement, value: string): Promise<void> { node.value = value; await node.dispatch('change'); }
const optionLabels = (node: FakeElement) => node.all().filter(item => item.tag === 'option').map(item => item.text());
const inMoreSettings = (node: FakeElement) => { for (let at: FakeElement | null = node; at; at = at.parent) if (at.tag === 'details') return true; return false; };

describe('screens', () => {
  let dom: FakeDom;
  beforeEach(() => { dom = installFakeDom(); });
  afterEach(() => { vi.unstubAllGlobals(); });

  async function opened(entry: Json) {
    const mock = host(entry);
    const editor = new EntryEditor(mock.http);
    await editor.start();
    const root = editor.element as unknown as FakeElement;
    dom.body.append(root);
    await editor.openEntry('domain-cards', String(entry.id));
    await settle();
    await root.buttons().find(button => button.dataset.tab === 'automation')!.click();
    return { ...mock, editor, root };
  }
  const preset = (root: FakeElement, name: string) => root.buttons().find(button => button.ariaLabel?.startsWith(`Start from a common pattern: ${name}.`));
  const errors = (editor: EntryEditor) => editor.currentChecks.filter(check => check.severity === 'error');

  it('offers the presets that fit below the kinds, and each opens a valid behaviour', async () => {
    const names = { statBonus: 'Stat bonus', consumable: 'Potion or consumable', rollBonus: 'Roll bonus option', payTo: 'Pay to do something',
      makeRoll: 'Make a roll', helpAllies: 'Help allies' };
    for (const id of PRESETS) {
      const { editor, root } = await opened(SOLDIERS_BOND);
      const menu = root.querySelector('.ee-add-behaviour')!;
      expect(menu.text()).toContain('Start from a common pattern');
      expect(menu.text().indexOf('Limited uses')).toBeLessThan(menu.text().indexOf('Start from a common pattern'));
      const item = preset(root, names[id]);
      if (id === 'consumable') { expect(item).toBeUndefined(); continue; }
      await item!.click();
      const rules = editor.current!.get('/automation/rules') as Json[];
      expect(shape(rules.at(-1)!.steps)).toEqual(SHAPES[id]);
      expect(root.querySelectorAll('article.ee-rule').at(-1)!.classList.contains('collapsed')).toBe(false);
      expect(errors(editor)).toEqual([]);
    }
  });

  it('chooses whose Hope changes from a plain dropdown, and the "For each" list as the characters picked', async () => {
    const { editor, root } = await opened(SOLDIERS_BOND);
    await preset(root, 'Help allies')!.click();
    const rule = '/automation/rules/0';
    await byFocus(root, `${rule}/steps/1#edit`).click();
    const list = byFocus(root, `${rule}/steps/1/collection#list`);
    expect(optionLabels(list)).toEqual(['the characters picked in step 1']);
    expect(inMoreSettings(list)).toBe(false);
    await byFocus(root, `${rule}/steps/1/steps/0#edit`).click();
    const who = () => byFocus(root, `${rule}/steps/1/steps/0/target#who`);
    expect(optionLabels(who())).toEqual(['you', 'the picked character', 'each picked character']);
    expect(who().value).toBe('each:target');
    expect(inMoreSettings(who())).toBe(false);
    await choose(who(), 'you');
    expect(editor.current!.get(`${rule}/steps/1/steps/0/target`)).toBeUndefined();
    await choose(who(), 'picked:targets');
    expect(editor.current!.get(`${rule}/steps/1/steps/0/target`)).toEqual({ expr: 'coalesce(first(results.targets), actor)' });
    expect(errors(editor)).toEqual([]);
    await choose(who(), 'each:target');
    expect(editor.current!.get(`${rule}/steps/1/steps/0/target`)).toEqual({ expr: 'locals.target' });
    expect(errors(editor)).toEqual([]);
    expect((editor as unknown as { expert: boolean }).expert).toBe(false);
    // A formula no choice matches is a custom chip, untouched.
    editor.current!.set(`${rule}/steps/1/steps/0/target`, { expr: 'event.claim.source' }, true);
    expect(root.all().some(node => node.dataset.focus === `${rule}/steps/1/steps/0/target#who`)).toBe(false);
    expect(root.text()).toContain('Custom formula');
    expect(editor.current!.get(`${rule}/steps/1/steps/0/target`)).toEqual({ expr: 'event.claim.source' });
  });

  it('builds the Test Bond Card with normal-view controls only: once per long rest, pick 1 ally, both gain 3 Hope', async () => {
    const { editor, root, calls } = await opened(SOLDIERS_BOND);
    await root.buttons().find(button => button.ariaLabel?.startsWith('Add a behaviour: Limited uses.'))!.click();
    await preset(root, 'Help allies')!.click();
    const rule = '/automation/rules/1';
    const pick = async (type: string) => {
      await byFocus(root, `${rule}/steps#add`).click();
      const dialog = openDialog(dom.body as unknown as FakeElement)!;
      await dialog.querySelectorAll('button.ee-picker-card').find(node => node.dataset.step === type)!.click();
      await dialog.buttons('Add this step')[0].click();
    };
    // "Use up a use" (of the only uses), moved to the top.
    await pick('use');
    await byFocus(root, `${rule}/steps/2#up`).click();
    await byFocus(root, `${rule}/steps/1#up`).click();
    // The ally gains 3 Hope.
    await byFocus(root, `${rule}/steps/2#edit`).click();
    await byFocus(root, `${rule}/steps/2/steps/0#edit`).click();
    await type(byFocus(root, `${rule}/steps/2/steps/0/amount`), '3');
    // You gain 3 Hope ("Whose" stays "you").
    await pick('change');
    await type(byFocus(root, `${rule}/steps/3/amount`), '3');
    expect(byFocus(root, `${rule}/steps/3/target#who`).value).toBe('you');
    expect((editor as unknown as { expert: boolean }).expert).toBe(false);

    const automation = editor.current!.get('/automation') as Json;    const rules = automation.rules as Json[];
    expect(rules[0].steps).toEqual([{ type: 'counter', id: 'uses', max: 1, per: 'longRest' }]);
    expect(rules[1].steps).toEqual([
      { type: 'use', counter: 'uses' },
      { type: 'selectTargets', prompt: 'Choose allies', from: 'connectedParty', includeSelf: false, min: 1, max: 1, as: 'targets' },
      { type: 'forEach', collection: { expr: 'results.targets' }, item: 'target', maxIterations: 10, steps: [
        { type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 3, target: { expr: 'locals.target' } }] },
      { type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 3 },
    ]);
    expect(validateEntry('domain-cards', editor.current!.entry)).toEqual([]);
    expect(errors(editor)).toEqual([]);
    const lines = summaryLines(rules[1], { names: summaryNames(automation) });
    expect(lines).toEqual([
      'When you use it:',
      '  1. Use it once (1 use per long rest).',
      '  2. Ask the player to pick 1 character from the connected party ("Choose allies").',
      '  3. For each picked character:',
      '    - That character gains 3 Hope.',
      '  4. Gain 3 Hope.',
      '  Chat report: posts “Test Bond Card” to the chat, listing what it did.',
    ]);
    // Nothing was saved.
    expect(calls.filter(call => call.method !== 'GET')).toEqual([]);
    expect(readFileSync(SOLDIERS_BOND_FILE, 'utf8')).toBe(SOLDIERS_BOND_TEXT);
    // The same behaviour as the one the user saved, up to the generated rule ids.
    const saved = getAt(JSON.parse(SOLDIERS_BOND_TEXT), '/automation') as Json;
    const withoutIds = (value: Json) => JSON.parse(JSON.stringify(value, (key, item) => key === 'id' && typeof item === 'string' && /^[0-9a-f-]{36}$/.test(item) ? undefined : item));
    expect(withoutIds(automation)).toEqual(withoutIds(saved));
  });
});
