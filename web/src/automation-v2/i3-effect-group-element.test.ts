// Task I3: v1 `EffectDef.group` (named effect groups, Druid channels) and `Automation.elementChoice` (Sorcerer Elementalist).
// The effect-group parity runs the shared fixture effect-group-parity.json (also asserted by the host, EffectGroupParityTest)
// through the v1 engine and the v2 runtime; the element choice compares creation, the saved choice and the sheet field of the
// archived v1 entry with the rewritten v2 entry.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { runActionDetailed, type ActionDef, type ActiveEffect, type Automation as V1Automation } from '../daggerheart/engine';
import { buildCharacter, creationProblems, elementChoices, emptyChoices, type RulesData } from '../daggerheart/rules';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { runRule, type RuntimeSource } from './runtime';
import type { Automation, Effect } from './schema';
import { stateFieldEdit, stateFieldViews } from './surfaces';
import { FakeElement, installFakeDom } from './test-dom';
import { stateField } from './widgets';

const fixturePath = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/effect-group-parity.json', import.meta.url));
const fixture = JSON.parse(readFileSync(fixturePath, 'utf8')) as {
  source: { key: string; name: string }; action: ActionDef; v2Effect: Effect;
  cases: { name: string; effects: ActiveEffect[]; removed: string[]; kept: string[] }[];
};

function reject(fn: () => unknown): { path: string; code: string } {
  try { fn(); } catch (error) {
    expect(error).toBeInstanceOf(CatalogValidationError);
    const { path, code } = (error as CatalogValidationError).diagnostics[0];
    return { path, code };
  }
  throw new Error('converted');
}

function sheet(effects: ActiveEffect[]): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.usage = {}; c.resources = {};
  c.effects = structuredClone(effects);
  return c;
}

const convert = (automation: V1Automation): Automation => convertV1Automation(structuredClone(automation), 'classes', '/automation') as Automation;

describe('I3 effect group conversion', () => {
  it('converts a grouped effect of a sheet action to Effect.group', () => {
    const rules = convert({ actions: [fixture.action] }).rules;
    const step = rules.find(rule => rule.id === `action-${fixture.action.id}`)!.steps[0];
    expect(step).toEqual({ type: 'applyEffect', effect: fixture.v2Effect });
  });

  it('rejects a grouped effect of a host-run action, whose group v1\'s host ignores', () => {
    expect(reject(() => convert({ actions: [{ ...structuredClone(fixture.action), hostOwned: true }] })))
      .toEqual({ path: '/automation/actions/0/steps/0/effect/group', code: 'v1-host-stacking' });
  });

  it('rejects a group that is not an ID', () => {
    const action = structuredClone(fixture.action);
    action.steps![0].effect!.group = 'two words';
    expect(reject(() => convert({ actions: [action] })).code).toBe('v1-id');
  });
});

describe('I3 effect group parity (effect-group-parity.json)', () => {
  it.each(fixture.cases)('$name', async ({ effects, removed, kept }) => {
    const label = fixture.action.label;
    // v1: the browser's runAction applies the effect step through addEffect.
    const c1 = sheet(effects);
    const v1Automation: V1Automation = { actions: [structuredClone(fixture.action)] };
    c1.features = [{ source: 'Subclass foundation', name: fixture.source.name, text: '', automation: v1Automation }];
    expect(runActionDetailed(c1, `feat:${fixture.source.name}`, v1Automation, v1Automation.actions![0], label)).toBeTruthy();
    expect(c1.effects.slice(0, -1).map(effect => effect.id)).toEqual(kept);
    expect(c1.effects.at(-1)!.name).toBe(fixture.v2Effect.name);

    // v2: the converted rule through the runtime; its removals and the new effect are the batch operations.
    const c2 = sheet(effects);
    c2.features = [{ source: 'Subclass foundation', name: fixture.source.name, text: '',
      automation: convert({ actions: [structuredClone(fixture.action)] }) as unknown as V1Automation }];
    syncAutomationState(c2);
    const { sources, problems } = sheetSources(c2);
    expect(problems).toEqual([]);
    const source = sources.find(item => item.name === fixture.source.name)! as RuntimeSource;
    const ctx = { ...sheetContext(c2, { sources }), createId: () => 'new' };
    const result = await runRule(ctx, source, `action-${fixture.action.id}`);
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    expect(result.operations.filter(op => op.type === 'removeEffect').map(op => op.id).sort()).toEqual([...removed].sort());
    const applied = result.operations.filter(op => op.type === 'applyEffect');
    expect(applied).toHaveLength(1);
    expect(applied[0].effect).toEqual(fixture.v2Effect);
    const after = c2.effects.filter(effect => !removed.includes(effect.id)).map(effect => effect.id);
    expect(after).toEqual(kept);
    // The runtime's snapshot now holds only the kept effects and the new one, which carries its group.
    expect(result.state.actors[ctx.actor].effects).toEqual([...kept.map(id => expect.objectContaining({ id })),
      { id: 'new', key: fixture.v2Effect.key, source: source.key, group: 'channel' }]);
  });

  it('lets v1\'s addEffect replace a stored v2 instance of its group', () => {
    const c = sheet([{ id: 'v2', key: 'Channeling: Water', name: 'Channeling: Water', kind: 'buff', until: 'rest', stacking: 'replaceKey',
      group: 'channel', sourceKey: 'f2', params: {} } as unknown as ActiveEffect]);
    const automation: V1Automation = { actions: [structuredClone(fixture.action)] };
    runActionDetailed(c, `feat:${fixture.source.name}`, automation, automation.actions![0], fixture.action.label);
    expect(c.effects.map(effect => effect.name)).toEqual(['Channeling: Fire']);
  });
});

// ---- Automation.elementChoice -------------------------------------------------------------------------------------------

type Entry = { id: string; features?: { name: string; automation?: unknown }[] };
const v1Classes = (): Entry[] => JSON.parse(v1CatalogText('classes')).entries;
const liveClasses = (): Entry[] => JSON.parse(liveCatalogText('classes')).entries;
const ELEMENTALIST = 'sorcerer-elemental-origin-foundation';
const elementalist = (entries: Entry[]) => entries.find(entry => entry.id === ELEMENTALIST)!.features!.find(f => f.name === 'Elementalist')!;

function rulesData(classes: Entry[]): RulesData {
  return { classes: classes as RulesData['classes'], ancestries: [], communities: [], transformations: [], cards: [], armor: [],
    consumables: [], weapons: JSON.parse(v1CatalogText('weapons')).entries, items: JSON.parse(v1CatalogText('items')).entries };
}

describe('I3 element choice conversion', () => {
  it('converts elementChoice to the optional enum state element and a set-once choice field', () => {
    const v1 = elementalist(v1Classes()).automation as V1Automation;
    const converted = convert(v1);
    expect(converted.rules[0]).toEqual({ id: 'element-choice', trigger: { type: 'passive' },
      steps: [{ type: 'state', id: 'element', valueType: { enum: ['Air', 'Earth', 'Fire', 'Lightning', 'Water'] }, optional: true }] });
    expect(converted.presentation?.stateFields).toEqual([{ state: 'element', label: 'Element', once: true }]);
    // The maintained catalog holds the rewritten entry, and the creation helpers read the same choices from both forms.
    expect(elementalist(liveClasses()).automation).toEqual(converted);
    expect(elementChoices(converted)).toEqual(v1.elementChoice);
    expect(elementChoices(v1)).toEqual(v1.elementChoice);
  });

  it('rejects an element list v1 could not offer', () => {
    expect(reject(() => convert({ elementChoice: [] })).code).toBe('v1-shape');
    expect(reject(() => convert({ elementChoice: ['Fire', 'Fire'] })).path).toBe('/automation/elementChoice/1');
    expect(reject(() => convert({ elementChoice: ['Raw fire'] })).code).toBe('v1-id');
    expect(reject(() => convertV1Automation({ elementChoice: ['Fire'] }, 'items', '/automation')).code).toBe('v1-ambiguous');
  });
});

describe('I3 element choice parity: creation, the saved choice and the sheet field', () => {
  afterEach(() => vi.unstubAllGlobals());

  const create = (classes: Entry[], element?: string) => {
    const d = rulesData(classes);
    const choices = { ...emptyChoices(), className: 'Sorcerer', subclass: 'Sorcerer: Elemental Origin', ...element && { element } };
    const testing = emptyCharacter('Sorcerer');
    testing.testingCharacter = true;
    return { problems: creationProblems(d, choices), build: () => buildCharacter(d, choices, testing) };
  };

  it('requires the element at creation and saves it, as v1', () => {
    for (const element of [undefined, 'Lightning']) {
      const v1 = create(v1Classes(), element);
      const v2 = create(liveClasses(), element);
      expect(v2.problems).toEqual(v1.problems);
      expect(v1.problems.includes('Choose your Elementalist element.')).toBe(element === undefined);
    }
    expect(create(liveClasses(), 'Lightning').build().element).toBe('Lightning');
    expect(create(v1Classes(), 'Lightning').build().element).toBe('Lightning');
  });

  async function field(c: CharacterSheet) {
    syncAutomationState(c);
    const { sources, problems } = sheetSources(c);
    expect(problems).toEqual([]);
    const source = sources.find(item => item.name === 'Elementalist')!;
    const [view] = await stateFieldViews(sheetContext(c, { sources }), source);
    return { view, source, ctx: sheetContext(c, { sources }) };
  }

  it('shows the saved element read-only, as v1\'s "Element: X" line', async () => {
    const c = create(liveClasses(), 'Lightning').build();
    const { view } = await field(c);
    expect(view).toEqual({ state: 'element', label: 'Element', optional: true, once: true, value: 'Lightning',
      options: ['Air', 'Earth', 'Fire', 'Lightning', 'Water'] });
    installFakeDom();
    const [line] = stateField(view, async () => undefined) as unknown as FakeElement[];
    expect(line.text()).toBe(`Element: ${c.element}`);
  });

  it('lets a sheet without a choice set it once from v1\'s select, committing a setState', async () => {
    const c = create(liveClasses(), 'Lightning').build();
    delete c.element;
    const { view, source, ctx } = await field(c);
    expect(view.value).toBeUndefined();
    installFakeDom();
    const edits: Array<string | number | undefined> = [];
    const [label] = stateField(view, async (_view, value) => { edits.push(value); return undefined; }) as unknown as FakeElement[];
    const select = label.querySelector('select')!;
    const v1Options = ['Choose your element', ...(elementalist(v1Classes()).automation as V1Automation).elementChoice!];
    expect(select.children.map(option => (option as FakeElement).text())).toEqual(v1Options);
    select.value = '';
    await select.dispatch('change');
    expect(edits).toEqual([]);
    select.value = 'Water';
    await select.dispatch('change');
    expect(edits).toEqual(['Water']);
    const edit = stateFieldEdit(source, view, 'Water');
    const result = await runRule(ctx, edit.source, edit.rule.id);
    expect(result.status).toBe('completed');
    if (result.status === 'completed')
      expect(result.operations).toEqual([expect.objectContaining({ type: 'setState', source: source.key, state: 'element', value: 'Water' })]);
  });

  it('refuses a value that is not one of the elements', async () => {
    const c = create(liveClasses(), 'Lightning').build();
    delete c.element;
    const { view, source, ctx } = await field(c);
    const edit = stateFieldEdit(source, view, 'Plasma');
    expect((await runRule(ctx, edit.source, edit.rule.id)).status).toBe('failed');
  });
});
