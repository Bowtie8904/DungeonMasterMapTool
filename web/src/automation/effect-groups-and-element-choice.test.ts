// Named effect groups (`Effect.group`, Druid channels) and the Sorcerer Elementalist's element choice. The effect-group cases of
// the shared fixture effect-group-parity.json (also asserted by the host, EffectGroupParityTest) run through the runtime with
// the grouped action frozen in test-support/fixtures/automation/effect-groups-and-element-choice.json; the element choice covers creation, the saved choice and
// the sheet field of the test subclass modelled on it (`test-class-elemental-path-foundation`).
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testEntry, testRulesData } from '../test-support/test-catalogs';
import { syncAutomationState } from '../daggerheart/automation-state';
import { sharedText } from '../daggerheart/text-catalog';
import { emptyCharacter, mockCharacter, type CharacterSheet } from '../daggerheart/data';
import type { ActiveEffect } from '../daggerheart/engine';
import { buildCharacter, creationProblems, emptyChoices } from '../daggerheart/rules';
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

/** The fixture's grouped sheet action as an automation. */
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

type Entry = { name: string; parent: string; features: { name: string; automation: Automation }[] };
const ELEMENTAL = testEntry<Entry>('classes', 'test-class-elemental-path-foundation');
const FEATURE = ELEMENTAL.features[0];
/** The element state the feature declares: its id, its allowed values and its sheet field. */
const STATE = FEATURE.automation.rules[0].steps[0] as unknown as { id: string; valueType: { enum: string[] } };
const FIELD = (FEATURE.automation as unknown as { presentation: { stateFields: Array<{ state: string; label: string; once: boolean }> } })
  .presentation.stateFields[0];
const ELEMENTS = STATE.valueType.enum;
const CHOSEN = ELEMENTS[ELEMENTS.length - 2];
const OTHER = ELEMENTS[ELEMENTS.length - 1];

describe('element choice: creation, the saved choice and the sheet field', () => {
  afterEach(() => vi.unstubAllGlobals());

  const create = (element?: string) => {
    const d = testRulesData();
    const choices = { ...emptyChoices(), className: ELEMENTAL.parent, subclass: ELEMENTAL.name, ...element && { element } };
    const testing = emptyCharacter('Elementalist');
    testing.testingCharacter = true;
    return { problems: creationProblems(d, choices), build: () => buildCharacter(d, choices, testing) };
  };

  it('requires the element at creation and saves it', () => {
    // Creation asks for the element exactly when none was chosen.
    for (const element of [undefined, CHOSEN]) {
      const v2 = create(element);
      expect(v2.problems.includes('Choose your Elementalist element.')).toBe(element === undefined);
    }
    expect(create(CHOSEN).build().element).toBe(CHOSEN);
  });

  async function field(c: CharacterSheet) {
    syncAutomationState(c);
    const { sources, problems } = sheetSources(c);
    expect(problems).toEqual([]);
    const source = sources.find(item => item.name === FEATURE.name)!;
    const [view] = await stateFieldViews(sheetContext(c, { sources }), source);
    return { view, source, ctx: sheetContext(c, { sources }) };
  }

  it('shows the saved element read-only as a line', async () => {
    const c = create(CHOSEN).build();
    const { view } = await field(c);
    expect(view).toEqual({ state: STATE.id, label: FIELD.label, optional: true, once: FIELD.once, value: CHOSEN, options: ELEMENTS });
    installFakeDom();
    const [line] = stateField(view, async () => undefined) as unknown as FakeElement[];
    expect(line.text()).toBe(sharedText('widgets.stateField.once', { label: FIELD.label, value: c.element! }));
  });

  it('lets a sheet without a choice set it once from a select, committing a setState', async () => {
    const c = create(CHOSEN).build();
    delete c.element;
    const { view, source, ctx } = await field(c);
    expect(view.value).toBeUndefined();
    installFakeDom();
    const edits: Array<string | number | undefined> = [];
    const [label] = stateField(view, async (_view, value) => { edits.push(value); return undefined; }) as unknown as FakeElement[];
    const select = label.querySelector('select')!;
    expect(select.children.map(option => (option as FakeElement).text()))
      .toEqual([sharedText('widgets.stateField.choose', { label: FIELD.label.toLowerCase() }), ...ELEMENTS]);
    select.value = '';
    await select.dispatch('change');
    expect(edits).toEqual([]);
    select.value = OTHER;
    await select.dispatch('change');
    expect(edits).toEqual([OTHER]);
    const edit = stateFieldEdit(source, view, OTHER);
    const result = await runRule(ctx, edit.source, edit.rule.id);
    expect(result.status).toBe('completed');
    if (result.status === 'completed')
      expect(result.operations).toEqual([expect.objectContaining({ type: 'setState', source: source.key, state: STATE.id, value: OTHER })]);
  });

  it('refuses a value that is not one of the elements', async () => {
    const c = create(CHOSEN).build();
    delete c.element;
    const { view, source, ctx } = await field(c);
    const edit = stateFieldEdit(source, view, 'Plasma');
    expect((await runRule(ctx, edit.source, edit.rule.id)).status).toBe('failed');
  });
});
