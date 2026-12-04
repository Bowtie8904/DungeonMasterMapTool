// Named effect groups (`Effect.group`, Druid channels) and the Sorcerer Elementalist's element choice. The effect-group cases of
// the shared fixture effect-group-parity.json (also asserted by the host, EffectGroupParityTest) run through the v2 runtime with
// the grouped action frozen in test-support/fixtures/automation/effect-groups-and-element-choice.json; the element choice covers creation, the saved choice and
// the sheet field of the maintained entry.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalogText } from '../test-support/catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, mockCharacter, type CharacterSheet } from '../daggerheart/data';
import type { ActiveEffect } from '../daggerheart/engine';
import { buildCharacter, creationProblems, emptyChoices, type RulesData } from '../daggerheart/rules';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { runRule, type RuntimeSource } from './runtime';
import type { Automation, Effect } from './schema';
import { stateFieldEdit, stateFieldViews } from '../daggerheart/automation/surfaces';
import { FakeElement, installFakeDom } from '../test-support/fake-dom';
import { stateField } from '../daggerheart/automation/widgets';
import FIXTURES from '../test-support/fixtures/automation/effect-groups-and-element-choice.json';

const fixturePath = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/effect-group-parity.json', import.meta.url));
const fixture = JSON.parse(readFileSync(fixturePath, 'utf8')) as {
  source: { key: string; name: string }; action: { id: string }; v2Effect: Effect;
  cases: { name: string; effects: ActiveEffect[]; removed: string[]; kept: string[] }[];
};

function sheet(effects: ActiveEffect[]): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.usage = {}; c.resources = {};
  c.effects = structuredClone(effects);
  return c;
}

/** The fixture's grouped sheet action as a v2 automation. */
const channelAction = (): Automation => structuredClone(FIXTURES.channelAction) as unknown as Automation;

describe('effect groups (effect-group-parity.json)', () => {
  it.each(fixture.cases)('$name', async ({ effects, removed, kept }) => {
    // The rule through the runtime keeps the fixture's `kept` effects and adds the new one; its removals and the new effect are the
    // batch operations.
    const c2 = sheet(effects);
    c2.features = [{ source: 'Subclass foundation', name: fixture.source.name, text: '',
      automation: channelAction() }];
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

});

// ---- Automation.elementChoice -------------------------------------------------------------------------------------------

type Entry = { id: string; features?: { name: string; automation?: unknown }[] };
const liveClasses = (): Entry[] => JSON.parse(liveCatalogText('classes')).entries;

function rulesData(classes: Entry[]): RulesData {
  return { classes: classes as RulesData['classes'], ancestries: [], communities: [], transformations: [], cards: [], armor: [],
    consumables: [], weapons: JSON.parse(liveCatalogText('weapons')).entries, items: JSON.parse(liveCatalogText('items')).entries };
}

describe('element choice: creation, the saved choice and the sheet field', () => {
  afterEach(() => vi.unstubAllGlobals());

  const create = (classes: Entry[], element?: string) => {
    const d = rulesData(classes);
    const choices = { ...emptyChoices(), className: 'Sorcerer', subclass: 'Sorcerer: Elemental Origin', ...element && { element } };
    const testing = emptyCharacter('Sorcerer');
    testing.testingCharacter = true;
    return { problems: creationProblems(d, choices), build: () => buildCharacter(d, choices, testing) };
  };

  it('requires the element at creation and saves it', () => {
    // Creation asks for the element exactly when none was chosen.
    for (const element of [undefined, 'Lightning']) {
      const v2 = create(liveClasses(), element);
      expect(v2.problems.includes('Choose your Elementalist element.')).toBe(element === undefined);
    }
    expect(create(liveClasses(), 'Lightning').build().element).toBe('Lightning');
  });

  async function field(c: CharacterSheet) {
    syncAutomationState(c);
    const { sources, problems } = sheetSources(c);
    expect(problems).toEqual([]);
    const source = sources.find(item => item.name === 'Elementalist')!;
    const [view] = await stateFieldViews(sheetContext(c, { sources }), source);
    return { view, source, ctx: sheetContext(c, { sources }) };
  }

  it('shows the saved element read-only as an "Element: X" line', async () => {
    const c = create(liveClasses(), 'Lightning').build();
    const { view } = await field(c);
    expect(view).toEqual({ state: 'element', label: 'Element', optional: true, once: true, value: 'Lightning',
      options: ['Air', 'Earth', 'Fire', 'Lightning', 'Water'] });
    installFakeDom();
    const [line] = stateField(view, async () => undefined) as unknown as FakeElement[];
    expect(line.text()).toBe(`Element: ${c.element}`);
  });

  it('lets a sheet without a choice set it once from a select, committing a setState', async () => {
    const c = create(liveClasses(), 'Lightning').build();
    delete c.element;
    const { view, source, ctx } = await field(c);
    expect(view.value).toBeUndefined();
    installFakeDom();
    const edits: Array<string | number | undefined> = [];
    const [label] = stateField(view, async (_view, value) => { edits.push(value); return undefined; }) as unknown as FakeElement[];
    const select = label.querySelector('select')!;
    const options = ['Choose your element', 'Air', 'Earth', 'Fire', 'Lightning', 'Water'];
    expect(select.children.map(option => (option as FakeElement).text())).toEqual(options);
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
