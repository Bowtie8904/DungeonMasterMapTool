import { afterEach, describe, expect, it, vi } from 'vitest';
import { AUTOMATION_STATE_VERSION, syncAutomationState } from '../automation-state';
import { emptyCharacter, type Feature } from '../data';
import { sheetContext, sheetSources } from './dispatch';
import { rollEventContext, rollEventData } from '../../automation/roll-event';
import type { Automation, Reset } from '../../automation/schema';
import { withTexts } from '../../test-support/automation-texts';
import { actionReport, rollOptionViews, rollTriggerViews, sourceView } from './surfaces';
import { runRule } from '../../automation/runtime';
import { FakeElement, installFakeDom, openDialog } from '../../test-support/fake-dom';
import { amountDialog, inlineMessage, optionRowText, reportView, resourceReadOnly, rollOptionRow, rollTriggerButton,
  choiceDialog, diceSelectionDialog, selectionDialog, sourceRow } from './widgets';
import { chosenLabels, findChoice, pickChoice } from '../../test-support/choice';
import { sharedText } from '../text-catalog';
import { noUsesLeftText, notEnoughTrackText, periodText, trackCountText } from '../texts';

// The shown texts, built from the texts in use.
const withCost = (text: string, cost: string) => sharedText('cost.withCost', { text, cost });
const hope = trackCountText('hope', 1);
const charge = (amount: number) => sharedText('cost.part', { amount, resource: 'Charge' });
const counterText = (uses: number, usesMax: number, per: Reset) => sharedText('counter.text', { uses, usesMax, period: periodText(per) });
const usesLeft = (uses: number, usesMax: number) => sharedText('option.usesLeft', { uses, usesMax });
const spentPrefixed = (reason: string) => sharedText('blocked.withPrefix', { prefix: 'Spent:', reason });
const sentence = (text: string) => text[0].toUpperCase() + text.slice(1);

const spark: Automation = { rules: [
  { id: 'setup', trigger: { type: 'passive' }, steps: [
    { type: 'resource', id: 'charge', label: 'Charge', initial: 2, max: 3 },
    { type: 'counter', id: 'burst', max: 1, per: 'longRest' },
    { type: 'counter', id: 'boost', max: 2, per: 'session' },
  ] },
  { id: 'focus', label: 'Focus', trigger: { type: 'action' }, steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }] },
  { id: 'burst', label: 'Burst', texts: { button: 'Unleash {label}', blocked: 'Spent:' }, trigger: { type: 'action', visibility: 'both' },
    steps: [{ type: 'spend', resource: { resource: 'charge' }, amount: 2 }, { type: 'use', counter: 'burst' }] },
  { id: 'secret', label: 'Secret', presentation: { hidden: true }, trigger: { type: 'action' }, steps: [] },
  { id: 'chat', label: 'Chat only', trigger: { type: 'action', visibility: 'chat' }, steps: [] },
  { id: 'camp', label: 'Camp', trigger: { type: 'action', timing: 'rest' }, steps: [] },
  { id: 'gated', label: 'Gated', condition: { expr: 'resources.charge > 5' }, trigger: { type: 'action' }, steps: [] },
  { id: 'boost', label: 'Boost', description: 'When it matters.', trigger: { type: 'roll', phase: 'before', on: 'action',
    activation: 'optional', defaultOn: true }, steps: [{ type: 'rollModifier', value: 2, dice: { count: 1, sides: 4 } },
    { type: 'spend', resource: { resource: 'charge' }, amount: 1 }, { type: 'use', counter: 'boost' }] },
  { id: 'steady', label: 'Steady', texts: { name: '{label}', option: 'Hold firm' }, trigger: { type: 'roll', phase: 'before', on: 'action',
    activation: 'required' }, steps: [{ type: 'rollModifier', value: -1 }] },
  { id: 'damage-only', label: 'Damage only', trigger: { type: 'roll', phase: 'before', on: 'damage', activation: 'optional' },
    steps: [{ type: 'rollModifier', value: 1 }] },
  { id: 'recover', label: 'Recover', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional' },
    presentation: { chatButton: 'primary' }, steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }] },
  { id: 'after-feature', label: 'Echo', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional' }, steps: [] },
] };

// The rules carry their required texts, as the feature row shows them with the labels these tests pass (no origin).
const feature = (name: string, automation: Automation): Feature =>
  ({ source: 'Class', name, text: '', automation: withTexts(automation, name) });

function setup(automation: Automation = spark, configure?: (c: ReturnType<typeof emptyCharacter>) => void) {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 2;
  c.features = [feature('Spark', automation)];
  expect(syncAutomationState(c)).toBeUndefined();
  configure?.(c);
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return { c, sources, source: sources[0], ctx: sheetContext(c, { sources }) };
}

function setUsed(c: ReturnType<typeof emptyCharacter>, counter: string, used: number, per: Reset): void {
  const state = c.automationState ??= { version: AUTOMATION_STATE_VERSION, sources: {} };
  const key = c.features[0].instanceId!;
  const source = state.sources[key] ??= { source: { kind: 'feature', name: c.features[0].name } };
  source.counters = { ...source.counters, [counter]: { used, per } };
}

const texts = (node: FakeElement) => node.children.map(child => typeof child === 'string' ? child : child.text());

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('v2 source rows', () => {
  it('lays out resources, free actions, counter groups and roll-only counters from rule data and hides non-sheet rules', async () => {
    installFakeDom();
    const { c, ctx, source } = setup();
    const view = await sourceView(ctx, source, { actor: c.name });
    const row = sourceRow(view, 'Spark', async () => {}) as unknown as FakeElement;
    expect(row.className).toBe('row actions');
    expect(row.children).toHaveLength(4);
    const [resource, focus, group, boost] = row.children as FakeElement[];
    // A counter only a roll option spends shows its uses at the row end.
    expect([boost.text(), boost.className]).toEqual([counterText(2, 2, 'session'), 'muted usage-counter']);
    const input = resource.querySelector('input')!;
    expect([resource.text(), input.value, input.max, input.readOnly, input.title, input.ariaLabel])
      .toEqual(['Charge', '2', '3', true, resourceReadOnly(), 'Charge']);
    expect([focus.tag, focus.className, focus.text(), focus.disabled]).toEqual(['button', 'small primary', withCost('Focus', hope), false]);
    expect(group.ariaLabel).toBe(sharedText('widgets.limitedActionsAria', { label: 'Spark' }));
    expect(texts(group)).toEqual([withCost('Unleash Burst', charge(2)), counterText(1, 1, 'longRest')]);
    expect((group.children[1] as FakeElement).className).toBe('muted usage-counter');
  });

  it('puts a counter shared by every sheet action at the row end, like a source-wide use limit', async () => {
    installFakeDom();
    const { c, ctx, source } = setup({ rules: [
      { id: 'limit', trigger: { type: 'passive' }, steps: [{ type: 'counter', id: 'source', max: 2, per: 'shortRest' }] },
      { id: 'a', label: 'Strike', trigger: { type: 'action' }, steps: [{ type: 'use', counter: 'source' }] },
      { id: 'b', label: 'Parry', trigger: { type: 'action' }, steps: [{ type: 'use', counter: 'source' }] },
    ] });
    const row = sourceRow(await sourceView(ctx, source, { actor: c.name }), 'Spark', async () => {}) as unknown as FakeElement;
    expect(texts(row)).toEqual(['Strike', 'Parry', counterText(2, 2, 'shortRest')]);
  });

  it('collapses the actions of a button menu into one menu button and styles sheet buttons', async () => {
    const dom = installFakeDom();
    const { c, ctx, source } = setup({ presentation: { actionMenus: [{ id: 'mend', label: 'Mend', style: 'secondary' },
      { id: 'solo', label: 'Solo menu' }] }, rules: [
      { id: 'limit', trigger: { type: 'passive' }, steps: [{ type: 'counter', id: 'greater', max: 1, per: 'longRest' }] },
      { id: 'a', label: 'Small', presentation: { menu: 'mend' }, trigger: { type: 'action' }, steps: [] },
      { id: 'b', label: 'Great', presentation: { menu: 'mend' }, trigger: { type: 'action' }, steps: [{ type: 'use', counter: 'greater' }] },
      { id: 'c', label: 'Other', presentation: { sheetButton: 'tertiary' }, trigger: { type: 'action' }, steps: [] },
      { id: 'd', label: 'Alone', presentation: { menu: 'solo' }, trigger: { type: 'action' }, steps: [] },
    ] }, sheet => setUsed(sheet, 'greater', 1, 'longRest'));
    const run = vi.fn(async () => {});
    const row = sourceRow(await sourceView(ctx, source, { actor: c.name }), 'Spark', run) as unknown as FakeElement;
    const [other, alone, group] = row.children as FakeElement[];
    // A menu with one shown action is that action's own button; a counter one menu action uses groups the whole menu.
    expect([other.className, other.text(), alone.className, alone.text()]).toEqual(['small related', 'Other', 'small primary', 'Alone']);
    const menu = group.children[0] as FakeElement;
    expect([menu.className, menu.text(), menu.getAttribute('aria-haspopup')]).toEqual(['small action-menu-button', 'Mend▾', 'menu']);
    expect(texts(group).slice(1)).toEqual([counterText(0, 1, 'longRest')]);
    await menu.click();
    const items = dom.body.querySelector('.popup-menu')!.buttons();
    expect(items.map(item => [item.querySelector('.popup-menu-label')!.text(), item.getAttribute('aria-disabled'),
      item.querySelector('.popup-menu-reason')?.text()])).toEqual([['Small', null, undefined], ['Great', 'true', noUsesLeftText('longRest')]]);
    await items[1].click();
    expect(run).not.toHaveBeenCalled();
    await items[0].click();
    expect(run).toHaveBeenCalledWith(expect.objectContaining({ text: 'Small' }));
  });

  it('returns null without touching the row when a source has nothing for the sheet', async () => {
    installFakeDom();
    const { c, ctx, source } = setup({ rules: [{ id: 'calm', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 1 }] }] });
    const existing = new FakeElement('div');
    existing.append('kept');
    expect(sourceRow(await sourceView(ctx, source, { actor: c.name }), 'Spark', async () => {}, existing as unknown as HTMLElement)).toBeNull();
    expect(existing.text()).toBe('kept');
  });

  it('disables blocked actions with the blocker wording and the configured tooltip prefix', async () => {
    installFakeDom();
    const { c, ctx, source } = setup(spark, sheet => {
      sheet.hope.on = 0;
      setUsed(sheet, 'burst', 1, 'longRest');
    });
    const view = await sourceView(ctx, source, { actor: c.name });
    expect(view.actions.map(action => [action.text, action.blocker, action.title])).toEqual([
      [withCost('Focus', hope), notEnoughTrackText('hope'), notEnoughTrackText('hope')],
      [withCost('Unleash Burst', charge(2)), noUsesLeftText('longRest'), spentPrefixed(noUsesLeftText('longRest'))],
    ]);
    const run = vi.fn(async () => {});
    const row = sourceRow(view, 'Spark', run) as unknown as FakeElement;
    const buttons = row.buttons();
    expect(buttons.map(button => [button.disabled, button.title])).toEqual([
      [true, notEnoughTrackText('hope')], [true, spentPrefixed(noUsesLeftText('longRest'))]]);
    expect(texts(row.querySelector('span')!)).toContain(counterText(0, 1, 'longRest'));
    buttons[0].disabled = false;
    await buttons[0].click();
    expect(run).not.toHaveBeenCalled();
  });

  it('runs an action once at a time and re-enables it afterwards', async () => {
    installFakeDom();
    const { c, ctx, source } = setup();
    let release!: () => void;
    const run = vi.fn(() => new Promise<void>(resolve => { release = resolve; }));
    const row = sourceRow(await sourceView(ctx, source, { actor: c.name }), 'Spark', run) as unknown as FakeElement;
    const focus = row.buttons(withCost('Focus', hope))[0];
    const first = focus.click();
    expect(focus.disabled).toBe(true);
    focus.disabled = false;
    void focus.click();
    expect(run).toHaveBeenCalledOnce();
    expect(run.mock.calls[0]).toEqual([expect.objectContaining({ text: withCost('Focus', hope) })]);
    release();
    await first;
    expect(focus.disabled).toBe(false);
  });
});

describe('v2 roll rows', () => {
  const event = () => rollEventContext({ kind: 'action', tags: ['trait:Agility', 'action'] });

  it('renders matching before-roll options with the row text, cost, uses and activation', async () => {
    installFakeDom();
    const { c, ctx, sources } = setup();
    const views = await rollOptionViews(ctx, sources, event(), { actor: ctx.actor }, () => ({ actor: c.name }));
    expect(views.map(view => [view.name, optionRowText(view), view.detail, view.checked, view.disabled])).toEqual([
      ['Spark', ` - Boost (+2) +1d4 (${charge(1)})`, `When it matters. ${usesLeft(2, 2)}`, true, false],
      ['Steady', ' - Hold firm (-1)', sentence(sharedText('option.note.required')), true, true],
    ]);
    const changes: boolean[] = [];
    const { row, input } = rollOptionRow(views[0], checked => changes.push(checked));
    const fake = row as unknown as FakeElement;
    expect(fake.className).toBe('dh-roll-option-row');
    expect(fake.querySelector('b')!.text()).toBe('Spark');
    expect(fake.querySelector('small')!.text()).toBe(`When it matters. ${usesLeft(2, 2)}`);
    await (input as unknown as FakeElement).toggle(false);
    expect(changes).toEqual([false]);
    expect((rollOptionRow(views[1]).input as unknown as FakeElement).disabled).toBe(true);
  });

  it('shows an exhausted option unchecked and disabled with its blocker', async () => {
    installFakeDom();
    const { c, ctx, sources } = setup(spark, sheet => setUsed(sheet, 'boost', 2, 'session'));
    const [boost] = await rollOptionViews(ctx, sources, event(), { actor: ctx.actor }, () => ({ actor: c.name }));
    expect([boost.checked, boost.disabled, boost.blocker, boost.detail]).toEqual([false, true, noUsesLeftText('session'), `When it matters. ${usesLeft(0, 2)}`]);
    const row = rollOptionRow(boost).row as unknown as FakeElement;
    expect(row.querySelectorAll('small').map(node => [node.className, node.text()])).toEqual([
      ['muted', `When it matters. ${usesLeft(0, 2)}`], ['error', noUsesLeftText('session')]]);
  });

  it('shows an inline choice compactly: a pill toggle for up to three options, a select for more, the prompt as its name', async () => {
    installFakeDom();
    const { c, ctx, sources } = setup();
    const [boost] = await rollOptionViews(ctx, sources, event(), { actor: ctx.actor }, () => ({ actor: c.name }));
    const traits = (ids: string[]) => ids.map((id, i) => ({ id, label: id, detail: i - 1 }));
    const changes: boolean[] = [];
    const few = rollOptionRow({ ...boost, choices: [{ binding: 'trait', label: 'Damage bonus trait', ariaLabel: 'Damage bonus trait',
      value: 'Agility', options: traits(['Finesse', 'Agility']) }] }, (_checked, control) => changes.push(control));
    const fewRow = few.row as unknown as FakeElement;
    expect(fewRow.querySelectorAll('.choice-caption')).toHaveLength(0);
    const toggle = fewRow.querySelector('.choice-seg')!;
    expect(toggle.getAttribute('aria-label')).toBe('Damage bonus trait');
    expect(chosenLabels(fewRow.querySelector('.choice')!)).toEqual(['Agility +0']);
    await pickChoice(fewRow.querySelector('.choice')!, 'Finesse -1');
    expect([few.choices.get('trait')!.value, changes]).toEqual(['Finesse', [true]]);
    const many = rollOptionRow({ ...boost, choices: [{ binding: 'trait', label: 'Weapon trait', ariaLabel: 'Weapon trait',
      value: 'Agility', options: traits(['Agility', 'Strength', 'Finesse', 'Instinct']) }] }).row as unknown as FakeElement;
    const select = many.querySelector('.dh-roll-option-control select')!;
    expect([select.getAttribute('aria-label'), many.querySelectorAll('.choice-seg').length]).toEqual(['Weapon trait', 0]);
    expect(chosenLabels(many.querySelector('.choice')!)).toEqual(['Agility -1']);
    // Long labels never become pills, which do not wrap and would squeeze the option text beside them.
    const long = rollOptionRow({ ...boost, choices: [{ binding: 'experience', label: 'Helper Experience', ariaLabel: 'Helper Experience',
      value: 'none', options: [{ id: 'none', label: 'No Experience' }, { id: 'experience-0', label: 'Tactician: Testing experience (+2)' }] }] })
      .row as unknown as FakeElement;
    expect([long.querySelectorAll('.dh-roll-option-control select').length, long.querySelectorAll('.choice-seg').length]).toEqual([1, 0]);
  });

  it('renders after-roll triggers as section-styled buttons with costs', async () => {
    installFakeDom();
    const { c, ctx, sources } = setup();
    const roll = rollEventData(event(), { total: 9, duality: { hope: 3, fear: 6 } });
    const views = await rollTriggerViews(ctx, sources, roll, { actor: ctx.actor }, () => ({ actor: c.name }));
    const run = vi.fn(async () => {});
    const buttons = views.map(view => rollTriggerButton(view, run) as unknown as FakeElement);
    expect(buttons.map(button => [button.className, button.text()])).toEqual([['small primary', withCost('Recover', hope)], ['small related', 'Echo']]);
    await buttons[0].click();
    expect(run).toHaveBeenCalledWith(views[0]);
  });
});

describe('v2 dialogs and messages', () => {
  it('reports results and messages as accessible in-app elements', () => {
    installFakeDom();
    const report = reportView({ title: 'Spark - Burst', lines: ['spent 2 Charge', 'Done.'] }) as unknown as FakeElement;
    expect(report.querySelector('b')!.text()).toBe('Spark - Burst');
    expect(report.querySelectorAll('li').map(item => item.text())).toEqual(['spent 2 Charge', 'Done.']);
    const message = inlineMessage('Could not use Burst') as unknown as FakeElement;
    expect([message.className, message.role, message.text()]).toEqual(['error', 'alert', 'Could not use Burst']);
  });

  it('selects one target with radio rows and several with validated checkbox rows', async () => {
    const { body } = installFakeDom();
    const items = [{ id: 'a', label: 'Ash' }, { id: 'b', label: 'Birch', detail: 'tree' }, { id: 'c', label: 'Cedar' }];
    const single = selectionDialog({ title: 'Pick', prompt: 'Choose one', items, min: 1, max: 1 });
    let dialog = openDialog(body, 'Pick')!;
    let picker = findChoice(dialog, 'Choose one')!;
    expect(dialog.querySelector('.choice-caption')!.text()).toBe('Choose one');
    expect(picker.querySelectorAll('.choice-person').map(row => [row.getAttribute('role'), row.getAttribute('aria-checked')]))
      .toEqual([['radio', 'true'], ['radio', 'false'], ['radio', 'false']]);
    await pickChoice(picker, 'Birch');
    await dialog.buttons(sharedText('dialog.continue'))[0].click();
    expect(await single).toEqual(['b']);
    expect(openDialog(body)).toBeUndefined();

    const several = selectionDialog({ title: 'Pick', prompt: 'Choose two', items, min: 2, max: 2 });
    dialog = openDialog(body, 'Pick')!;
    picker = findChoice(dialog, 'Choose two')!;
    expect(picker.querySelectorAll('.choice-person').map(row => row.getAttribute('role'))).toEqual(['checkbox', 'checkbox', 'checkbox']);
    await pickChoice(picker, 'Ash');
    await dialog.buttons(sharedText('dialog.continue'))[0].click();
    expect(dialog.querySelector('[role="alert"]')!.text()).toBe(sharedText('widgets.select.count', { count: sharedText('widgets.count.exactly', { min: 2 }) }));
    expect(dialog.open).toBe(true);
    await pickChoice(picker, 'Cedar');
    expect(chosenLabels(picker)).toEqual(['Ash', 'Cedar']);
    await dialog.buttons(sharedText('dialog.continue'))[0].click();
    expect(await several).toEqual(['a', 'c']);
  });

  it('resolves undefined when a selection is cancelled and blocks impossible selections', async () => {
    const { body } = installFakeDom();
    const cancelled = selectionDialog({ title: 'Pick', prompt: 'Choose', items: [{ id: 'a', label: 'Ash' }], min: 1, max: 1 });
    await openDialog(body)!.buttons(sharedText('dialog.cancel'))[0].click();
    expect(await cancelled).toBeUndefined();
    const empty = selectionDialog({ title: 'Pick', prompt: 'Choose', items: [], min: 1, max: 1 });
    const dialog = openDialog(body)!;
    expect(dialog.text()).toContain(sharedText('widgets.select.nothing'));
    expect(dialog.buttons(sharedText('dialog.continue'))[0].disabled).toBe(true);
    dialog.close();
    expect(await empty).toBeUndefined();
  });

  it('answers a choice with the shared picker, enabling Continue only for a valid count', async () => {
    const { body } = installFakeDom();
    const items = [{ id: 'a', label: 'Ash' }, { id: 'b', label: 'Birch' }, { id: 'c', label: 'Cedar' }];
    const single = choiceDialog({ title: 'Pick', prompt: 'Choose one', items, min: 1, max: 1 });
    let dialog = openDialog(body, 'Pick')!;
    let picker = findChoice(dialog, 'Choose one')!;
    expect([dialog.querySelector('.choice-caption')!.text(), chosenLabels(picker)]).toEqual(['Choose one', ['Ash']]);
    // More than two plain options with one answer: a dropdown.
    expect(picker.querySelector('select')).not.toBeNull();
    await pickChoice(picker, 'Birch');
    await dialog.buttons(sharedText('dialog.continue'))[0].click();
    expect(await single).toEqual(['b']);

    const several = choiceDialog({ title: 'Pick', prompt: 'Choose two', items, min: 2, max: 2 });
    dialog = openDialog(body, 'Pick')!;
    picker = findChoice(dialog, 'Choose two')!;
    const go = dialog.buttons(sharedText('dialog.continue'))[0];
    // Several answers keep the toggle buttons.
    expect([picker.querySelector('select'), picker.querySelector('.choice-seg') !== null]).toEqual([null, true]);
    expect([chosenLabels(picker), go.disabled]).toEqual([[], true]);
    await pickChoice(picker, 'Cedar');
    expect(go.disabled).toBe(true);
    await pickChoice(picker, 'Ash');
    expect(go.disabled).toBe(false);
    await go.click();
    expect(await several).toEqual(['a', 'c']);

    // Options with a detail line keep the card picker; two plain options keep the toggle buttons.
    const detailed = choiceDialog({ title: 'Pick', prompt: 'Choose a tree', items: items.map(item => ({ ...item, detail: 'Tall' })), min: 1, max: 1 });
    dialog = openDialog(body, 'Pick')!;
    expect(findChoice(dialog, 'Choose a tree')!.querySelector('.choice-cards')).not.toBeNull();
    await dialog.buttons(sharedText('dialog.cancel'))[0].click();
    expect(await detailed).toBeUndefined();
    const pair = choiceDialog({ title: 'Pick', prompt: 'Choose a pair', items: items.slice(0, 2), min: 1, max: 1 });
    dialog = openDialog(body, 'Pick')!;
    expect(findChoice(dialog, 'Choose a pair')!.querySelector('.choice-seg')).not.toBeNull();
    await dialog.buttons(sharedText('dialog.cancel'))[0].click();
    expect(await pair).toBeUndefined();

    const empty = choiceDialog({ title: 'Pick', prompt: 'Choose', items: [], min: 1, max: 1 });
    dialog = openDialog(body, 'Pick')!;
    expect([dialog.text().includes(sharedText('widgets.select.nothing')), dialog.buttons(sharedText('dialog.continue'))[0].disabled]).toEqual([true, true]);
    await dialog.buttons(sharedText('dialog.cancel'))[0].click();
    expect(await empty).toBeUndefined();
  });

  it('keeps the amount a whole number within the requested bounds', async () => {
    const { body } = installFakeDom();
    const amount = amountDialog({ title: 'Spend', prompt: 'How many tokens?', min: 1, max: 3 });
    const dialog = openDialog(body, 'Spend')!;
    const input = dialog.querySelector('input')!;
    expect([input.value, input.min, input.max, input.getAttribute('aria-label')]).toEqual(['1', '1', '3', 'How many tokens?']);
    const named = (label: string) => dialog.querySelectorAll('button').find(button => button.getAttribute('aria-label') === label)!;
    expect(named('Decrease How many tokens?').disabled).toBe(true);
    // A typed amount is clamped to the bounds and snapped to a whole number; anything else reverts.
    for (const [typed, shown] of [['4', '3'], ['1.4', '1'], ['', '1']]) {
      input.value = typed;
      await input.dispatch('change');
      expect(input.value).toBe(shown);
    }
    await named('Increase How many tokens?').click();
    await named('Increase How many tokens?').click();
    await dialog.buttons(sharedText('dialog.continue'))[0].click();
    expect(dialog.querySelector('[role="alert"]')!.text()).toBe('');
    expect(await amount).toBe(3);
    const cancelled = amountDialog({ title: 'Spend', prompt: 'How many?', min: 0, max: 0 });
    await openDialog(body)!.buttons(sharedText('dialog.cancel'))[0].click();
    expect(await cancelled).toBeUndefined();
  });

  it('picks dice as toggle buttons: one replaces the other when only one may be picked, several are bounded', async () => {
    const { body } = installFakeDom();
    const dice = [{ index: 0, sides: 12, face: 3, kept: true, source: 'Hope' }, { index: 1, sides: 12, face: 9, kept: true, source: 'Fear' },
      { index: 2, sides: 6, face: 2, kept: false, source: 'Advantage' }];
    const single = diceSelectionDialog({ title: 'Reroll', prompt: 'Pick a die', dice, min: 1, max: 1 });
    let dialog = openDialog(body, 'Reroll')!;
    let buttons = dialog.querySelectorAll('button.roll-die');
    expect(buttons.map(button => button.ariaLabel)).toEqual(['Hope, die 1: d12, rolled 3', 'Fear, die 2: d12, rolled 9',
      'Advantage, die 3: d6, rolled 2, discarded']);
    expect(dialog.buttons(sharedText('dialog.apply'))[0].disabled).toBe(true);
    await buttons[0].click();
    await buttons[1].click();
    expect(buttons.map(button => button.getAttribute('aria-pressed'))).toEqual(['false', 'true', 'false']);
    await dialog.buttons(sharedText('dialog.apply'))[0].click();
    expect(await single).toEqual([1]);

    const several = diceSelectionDialog({ title: 'Reroll', prompt: 'Pick two', dice, min: 2, max: 2 });
    dialog = openDialog(body, 'Reroll')!;
    buttons = dialog.querySelectorAll('button.roll-die');
    await buttons[2].click();
    await buttons[0].click();
    await buttons[1].click();
    expect(buttons.map(button => button.getAttribute('aria-pressed'))).toEqual(['true', 'false', 'true']);
    await buttons[2].click();
    expect(dialog.buttons(sharedText('dialog.apply'))[0].disabled).toBe(true);
    await buttons[1].click();
    await dialog.buttons(sharedText('dialog.apply'))[0].click();
    expect(await several).toEqual([0, 1]);

    const cancelled = diceSelectionDialog({ title: 'Reroll', prompt: 'Pick', dice, min: 1, max: 1 });
    await openDialog(body)!.buttons(sharedText('dialog.cancel'))[0].click();
    expect(await cancelled).toBeUndefined();
  });
});

describe('v2 mode display and mode reports', () => {
  /** A native mode feature with other names, a different mode group and costs: no feature-specific code reads any of it. */
  const attunement: Automation = { rules: [
    { id: 'attune', label: 'Attune', trigger: { type: 'action' }, steps: [
      { type: 'spend', resource: { track: 'hope' }, amount: 1 },
      { type: 'choose', prompt: 'Element', options: [{ id: 'Fire', label: 'Fire' }, { id: 'Frost', label: 'Frost' }], min: 1, max: 1, as: 'element' },
      { type: 'branch', condition: { expr: 'contains(results.element, "Fire")' }, then: [{ type: 'setMode', group: 'elemental_form', mode: 'Fire',
        effect: { key: 'blaze', name: 'Blazing Form', kind: 'buff', duration: 'scene', stacking: 'replaceKey' } }] },
      { type: 'branch', condition: { expr: 'contains(results.element, "Frost")' }, then: [{ type: 'setMode', group: 'elemental_form', mode: 'Frost',
        effect: { key: 'rime', name: 'Rime Form', kind: 'buff', duration: 'scene', stacking: 'replaceKey' } }] },
    ] },
    { id: 'release', label: 'Release', trigger: { type: 'action' }, steps: [{ type: 'clearMode', group: 'elemental_form' }] },
  ] };

  it('shows no mode until one is entered, then the mode effect name under the group name', async () => {
    installFakeDom();
    const { c, source, ctx } = setup(attunement);
    expect((await sourceView(ctx, source, { actor: c.name })).modes).toEqual([]);
    const result = await runRule({ ...ctx, createId: () => 'fx-1', interactions: { choose: () => ['Fire'] } }, source, 'attune');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.sources[source.key].modes).toEqual({ elemental_form: { mode: 'Fire', effect: 'fx-1' } });
    const after = { ...ctx, state: result.state };
    const view = await sourceView(after, source, { actor: c.name });
    expect(view.modes).toEqual([{ group: 'elemental_form', mode: 'Fire', label: 'Blazing Form' }]);
    const row = sourceRow(view, 'Attunement', async () => {}) as unknown as FakeElement;
    const field = row.querySelectorAll('.mode-field')[0];
    expect(field.text()).toBe('Elemental formBlazing Form');
    expect(field.querySelectorAll('output')[0].ariaLabel).toBe('Elemental form');
    expect(actionReport(ctx, source, attunement.rules[0], result, { actor: c.name }).lines)
      .toEqual([sharedText('report.spent', { cost: hope }), sharedText('report.mode.entered', { effect: 'Blazing Form' })]);
  });

  it('reports leaving the previous mode when switching and when cleared', async () => {
    const { c, source, ctx } = setup(attunement);
    let n = 0;
    const run = async (state: typeof ctx.state, rule: string, element?: string) => {
      const result = await runRule({ ...ctx, state, createId: () => `fx-${++n}`, interactions: { choose: () => [element!] } }, source, rule);
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      return result;
    };
    const fire = await run(ctx.state, 'attune', 'Fire');
    const frost = await run(fire.state, 'attune', 'Frost');
    expect(actionReport({ ...ctx, state: fire.state }, source, attunement.rules[0], frost, { actor: c.name }).lines)
      .toEqual([sharedText('report.spent', { cost: hope }), sharedText('report.effect.left', { effect: 'Blazing Form' }),
        sharedText('report.mode.entered', { effect: 'Rime Form' })]);
    const released = await run(frost.state, 'release');
    expect(actionReport({ ...ctx, state: frost.state }, source, attunement.rules[1], released, { actor: c.name }).lines).toEqual([sharedText('report.effect.left', { effect: 'Rime Form' })]);
    expect(released.state.sources[source.key].modes).toEqual({});
    expect(await sourceView({ ...ctx, state: released.state }, source, { actor: c.name })).toMatchObject({ modes: [] });
  });

  it('reports only the cost and the explicit report steps of an explicitReport action', async () => {
    const explicit: Automation = { rules: [{ ...attunement.rules[0], presentation: { explicitReport: true },
      steps: [...attunement.rules[0].steps, { type: 'report', text: 'Attuned to {element}', values: { element: { expr: 'results.element' } } }] }] };
    const { c, source, ctx } = setup(explicit);
    const result = await runRule({ ...ctx, createId: () => 'fx', interactions: { choose: () => ['Frost'] } }, source, 'attune');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(actionReport(ctx, source, explicit.rules[0], result, { actor: c.name }).lines).toEqual([sharedText('report.spent', { cost: hope }), 'Attuned to Frost']);
  });
});
