import { readFileSync } from 'node:fs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AUTOMATION_STATE_VERSION, syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import type { Automation } from '../automation/schema';
import { renderSheetView, SheetBus, type RollRequest, type SheetViewOptions } from './view';
import type { SentSheetRoll } from './sheet/sheet-bus';
import { COMMIT_UNAVAILABLE } from './automation/interactions';
import { hostCommit, type AutomationBatch } from './automation/batch';
import { sheetSources } from './automation/dispatch';
import type { Rule, Step } from '../automation/schema';
import { FOLDED_OPERATIONS, perText, type CommitRequest } from './automation/surfaces';
import { FakeElement, installFakeDom, openDialog, settle } from '../test-support/fake-dom';
import { resourceReadOnly } from './automation/widgets';
import type { RollMessage, RollSource } from '../protocol';
import { renderLogEntry } from '../chat';
import { withTexts } from '../test-support/automation-texts';
import { postedRoll } from './sheet/posted-roll';
import { sharedText } from './text-catalog';
import { noUsesLeftText, trackCountText } from './texts';

// One configured feature from the reviewed fixture, rendered by the generic automation surfaces. The path has no feature-specific
// view code.

const fixture = (name: string) => JSON.parse(readFileSync(
  new URL(`../../../src/test/resources/daggerheart/automation-v2/${name}.json`, import.meta.url), 'utf8')) as {
  entries: { id: string; features: { name: string; text: string; automation: unknown }[] }[] };
const resolve = () => fixture('v2-core').entries.find(entry => entry.id === 'trail-guide')!
  .features.find(feature => feature.name === 'Resolve')!;

function sheet(): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  const feature = resolve();
  c.features = [{ source: 'Class', name: feature.name, text: feature.text, automation: feature.automation as Automation }];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: CharacterSheet, options: Partial<SheetViewOptions> = {}) {
  const logs: [string, RollSource | undefined][] = [];
  const rolls: RollRequest[] = [];
  const root = renderSheetView({ character: c, onRoll: roll => { rolls.push(roll); return true; },
    onLog: (text, rollSource) => logs.push([text, rollSource]), ...options }) as unknown as FakeElement;
  return { root, logs, rolls };
}

// Shown texts are the test texts in use (test-setup.ts), filled as the sheet fills them.
/** A cost part of a source resource ("1 Charge"). */
const costPart = (amount: number, resource: string) => sharedText('cost.part', { amount, resource });
/** A button or option text with its cost. */
const withCost = (text: string, cost: string) => sharedText('cost.withCost', { text, cost });
/** The report line of a run's leading spends. */
const spentLine = (amount: number, resource: string) => sharedText('report.spent', { cost: costPart(amount, resource) });
/** The report line of a later spend. */
const spendLine = (amount: number, resource: string) => sharedText('report.spend', { amount, resource });
/** A per-rest counter ("1/1 per rest"). */
const restCounter = (uses: number, usesMax: number) => sharedText('counter.text', { uses, usesMax, period: perText('rest') });
/** The sheet button of the action labelled `label`, written with its cost when it has one. */
const actionButton = (root: FakeElement, label: string, cost?: string) =>
  root.querySelectorAll('button').find(button => button.text() === (cost ? withCost(label, cost) : label));
/** The head of a template's text before `placeholder` (for a "never shows this message" check of a text with runtime parts). */
const textHead = (key: string, placeholder: string) => sharedText(key, { [placeholder]: '\u0000' }).split('\u0000')[0];
const mendButton = () => withCost('Mend', trackCountText('hope', 1));
const releaseButton = () => withCost('Release resolve', costPart(1, 'Resolve'));

const resolveRow = (root: FakeElement) =>
  root.querySelectorAll('div.row.actions').find(row => row.buttons().some(button => button.text() === mendButton()))!;

/** Structure, classes, text and control state; automation resource inputs are additionally read-only. */
function shape(node: FakeElement | string): unknown {
  if (typeof node === 'string') return node;
  return { tag: node.tag, class: node.className, ...node.ariaLabel && { label: node.ariaLabel },
    ...node.tag === 'button' && { disabled: node.disabled, title: node.title },
    ...node.tag === 'input' && { type: node.type, value: node.value, checked: node.checked, disabled: node.disabled },
    ...node.children.some(child => typeof child !== 'string') ? { children: node.children.map(shape) } : { text: node.text() } };
}

/** Commit stub that applies staged source state, like a host commit would. */
function applyingCommit(c: CharacterSheet) {
  return vi.fn(async (request: CommitRequest) => {
    c.automationState = { version: AUTOMATION_STATE_VERSION, sources: structuredClone(request.runs.at(-1)!.result.state.sources) };
    // Shared pools live in the sheet's resources map, as the host batch writes them.
    Object.assign(c.resources ??= {}, request.runs.at(-1)!.result.state.pools);
    return true;
  });
}

afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('configured v2 feature on the live sheet', () => {
  it('shows grouped v2 resources in the header as read-only and omits card-only resources', async () => {
    installFakeDom();
    const c = customSheet([{ id: 'resources', trigger: { type: 'passive' }, steps: [
      { type: 'resource', id: 'first', label: 'First', initial: 2, max: 4, group: 'Charges' },
      { type: 'resource', id: 'second', label: 'Second', initial: 1, max: 3, group: 'Charges' },
      { type: 'resource', id: 'card', label: 'Card token', initial: 1, cardOnly: true },
    ] }]);
    const { root } = render(c);
    await settle();
    const group = root.querySelector('.v2-header-resources')!.querySelector('[aria-label="Charges"]')!;
    expect(group.querySelectorAll('input').map(input => [input.value, input.readOnly])).toEqual([['2', true], ['1', true]]);
    expect(root.querySelector('.v2-header-resources')!.text()).not.toContain('Card token');
  });

  it('honors hideProseControls for v2 domain-card sources', async () => {
    installFakeDom();
    const c = emptyCharacter('Caster');
    c.mancer = { done: true };
    c.traits.find(trait => trait.name === 'Instinct')!.spellcast = true;
    c.loadout = [{ level: 1, domain: 'Arcana', type: 'Spell', name: 'Quiet Ward', text: 'Make a Spellcast roll.',
      recall: 0, spellcast: 'Instinct', catalog: { category: 'domain-cards', id: 'quiet-ward', values: {} },
      automation: { rules: [], presentation: { hideProseControls: true } } as unknown as Automation } as DomainCard];
    expect(syncAutomationState(c)).toBeUndefined();
    const { root } = render(c);
    await settle();
    await root.querySelectorAll('button').find(button => button.text() === sharedText('sheet.tab.cards'))!.click();
    expect(root.querySelectorAll('button').some(button => button.text() === sharedText('sheet.cards.spellcast'))).toBe(false);
  });

  it('renders the Resolve row without a feature-specific view', async () => {
    installFakeDom();
    const v2 = render(sheet());
    await settle();
    const row = resolveRow(v2.root);
    expect(row.buttons().map(button => button.text())).toEqual([mendButton(), releaseButton()]);
    expect(row.all().find(node => node.ariaLabel === sharedText('widgets.limitedActionsAria', { label: 'Resolve' }))!.text()).toBe(releaseButton() + restCounter(1, 1));
    const input = row.querySelector('input')!;
    expect([input.value, input.readOnly, input.title]).toEqual(['3', true, resourceReadOnly()]);
  });

  it('uses Release with its report, roll source, cost and limit once the injected commit applies it', async () => {
    installFakeDom();
    const c = sheet();
    const commit = applyingCommit(c);
    const v2 = render(c, { onCommit: commit });
    await settle();
    await resolveRow(v2.root).buttons(releaseButton())[0].click();
    await settle();

    expect(commit).toHaveBeenCalledOnce();
    const request = commit.mock.calls[0][0];
    expect([request.runs.length, request.runs[0].rule, request.label, request.runs[0].report.lines]).toEqual([1, 'action-release', 'Release resolve',
      [spentLine(1, 'Resolve'), spendLine(2, 'Resolve'), 'Released 6 points.']]);
    expect(v2.logs).toHaveLength(1);
    expect(v2.logs[0][0]).toContain('Released 6 points.');

    const release = resolveRow(v2.root).buttons(releaseButton())[0];
    expect([release.disabled, release.title]).toEqual([true, noUsesLeftText('rest')]);
    expect(resolveRow(v2.root).text()).toContain(restCounter(0, 1));
  });

  it('shows the staged result in an in-app notice and changes nothing while applying is unavailable', async () => {
    const { body } = installFakeDom();
    const c = sheet();
    const { root, logs } = render(c);
    await settle();
    const before = structuredClone(c);
    void resolveRow(root).buttons(releaseButton())[0].click();
    await settle();
    const notice = openDialog(body, 'Release resolve')!;
    expect(notice.classList.contains('app-message-dialog')).toBe(true);
    expect(notice.querySelector('p')!.text()).toBe(COMMIT_UNAVAILABLE);
    expect(notice.querySelectorAll('li').map(item => item.text())).toEqual([spentLine(1, 'Resolve'), spendLine(2, 'Resolve'), 'Released 6 points.']);
    await notice.buttons('OK')[0].click();
    await settle();
    expect(logs).toEqual([]);
    expect(c).toEqual(before);
    expect(resolveRow(root).text()).toContain(restCounter(1, 1));
  });

  it('disables v2 controls on read-only sheets and never runs them', async () => {
    installFakeDom();
    const c = sheet();
    const commit = vi.fn(async () => true);
    const { root } = render(c, { readOnly: () => true, onCommit: commit });
    await settle();
    const row = resolveRow(root);
    const controls = row.querySelectorAll('button, input');
    expect(controls).toHaveLength(3);
    expect(controls.every(control => control.disabled)).toBe(true);
    const release = row.buttons(releaseButton())[0];
    release.disabled = false;
    await release.click();
    await settle();
    expect(commit).not.toHaveBeenCalled();
  });
});

describe('configured v2 roll option in the roll dialog', () => {
  async function openAgility(root: FakeElement, body: FakeElement) {
    await root.querySelector('div.trait')!.click();
    await settle();
    const dialog = body.querySelector('dialog.dh-roll-dialog')!;
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(item => item.text().includes('Guide Die'))!;
    return { dialog, row };
  }

  it('offers Guide Die and folds its staged modifier, cost and limit into the sent roll', async () => {
    const { body } = installFakeDom();
    const c = sheet();
    const commit = applyingCommit(c);
    const v2 = render(c, { onCommit: commit });
    const { dialog, row } = await openAgility(v2.root, body);
    // The option row, asserted as a literal (its cost and uses as the texts in use write them).
    const optionText = ` - Guide Die (+1) +1d6 (${costPart(1, 'Resolve')})`;
    const usesText = `Only while guiding others. ${sharedText('option.usesLeft', { uses: 2, usesMax: 2 })}`;
    expect(shape(row)).toEqual({ tag: 'div', class: 'dh-roll-option-row', children: [{ tag: 'label', class: 'dh-roll-option', children: [
      { tag: 'input', class: '', type: 'checkbox', value: '', checked: false, disabled: false, text: '' },
      { tag: 'span', class: '', children: [{ tag: 'b', class: '', text: 'Resolve' }, optionText,
        { tag: 'small', class: 'muted', text: usesText }] },
    ] }] });
    expect(row.text()).toBe(`Resolve${optionText}${usesText}`);
    const input = row.querySelector('input')!;
    expect([input.checked, input.disabled]).toEqual([false, false]);
    await input.toggle(true);
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();

    expect(v2.rolls).toHaveLength(1);
    const v2Part = v2.rolls[0].contributions!.find(part => part.label.includes('Guide Die'))!;
    // The label is the fixture's texts.applied, written with the class as origin as a class feature row shows it (this
    // fake row's source "Class" names no class).
    expect(v2Part).toEqual({ label: 'Trail Guide - Resolve - Guide Die', expression: '1+1d6', rollSource: { name: 'Resolve',
      text: 'An original fixture for resource, cost, limit and roll contracts.', source: 'Class' } });
    expect(v2.rolls[0].expression.endsWith('+1+1d6')).toBe(true);
    expect(v2.rolls[0].label).toBe('Agility');

    expect(commit).toHaveBeenCalledOnce();
    const request = commit.mock.calls[0][0];
    const key = c.features[0].instanceId!;
    expect(request.runs).toHaveLength(1);
    const [run] = request.runs;
    expect([run.rule, run.phase, request.label]).toEqual(['option-guide-die', 'before', 'Guide Die']);
    expect(run.result.operations.some(operation => operation.type === 'rollModifier')).toBe(false);
    expect(run.folded.some(operation => operation.type === 'rollModifier')).toBe(true);
    expect(run.event).toMatchObject({ roll: { kind: 'action', tags: expect.arrayContaining(['trait:Agility', 'action']) } });
    expect(run.result.state.pools?.resolve).toBe(2); // Resolve after paying the option
    expect(run.result.state.sources[key].counters?.['option-guide-die']).toMatchObject({ used: 1 });
    expect(body.querySelector('dialog.dh-roll-dialog')).toBeNull();
  });

  it('sends the roll first and says why its v2 costs were not applied while applying v2 results is unavailable', async () => {
    const { body } = installFakeDom();
    const c = sheet();
    const v2 = render(c);
    const before = structuredClone(c.automationState);
    const { dialog, row } = await openAgility(v2.root, body);
    await row.querySelector('input')!.toggle(true);
    void dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(v2.rolls).toHaveLength(1);
    const notice = openDialog(body, 'Guide Die')!;
    expect(notice.querySelector('p')!.text()).toBe(COMMIT_UNAVAILABLE);
    await notice.buttons('OK')[0].click();
    await settle();
    expect(c.automationState).toEqual(before);
    expect(dialog.parentElement).toBeNull();
  });

  it('sends rolls without selected v2 options unchanged', async () => {
    const { body } = installFakeDom();
    const commit = vi.fn(async () => true);
    const v2 = render(sheet(), { onCommit: commit });
    const { dialog } = await openAgility(v2.root, body);
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(v2.rolls).toHaveLength(1);
    expect(v2.rolls[0].contributions!.some(part => part.label.includes('Guide Die'))).toBe(false);
    expect(commit).not.toHaveBeenCalled();
  });
});

/** A sheet with one feature carrying the given rules. */
function customSheet(rules: Rule[], setup: (c: CharacterSheet) => void = () => undefined): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  setup(c);
  c.features = [{ source: 'Class', name: 'Drills', text: 'Test feature.', automation: withTexts({ rules }, 'Drills', 'Class') as unknown as Automation }];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}
const beforeAction = (id: string, label: string, steps: Step[], extra: Partial<Rule> = {}): Rule =>
  ({ id, label, trigger: { type: 'roll', phase: 'before', on: 'action', activation: 'optional' }, steps, ...extra });
const spendCharge: Step = { type: 'spend', resource: { resource: 'charge' }, amount: 1 };
const chargePool: Rule = { id: 'pool', trigger: { type: 'passive' },
  steps: [{ type: 'resource', id: 'charge', label: 'Charge', initial: 3, max: 3 }] };

describe('v2 roll options: staging, folding and committing', () => {
  async function openAgility(root: FakeElement, body: FakeElement) {
    await root.querySelector('div.trait')!.click();
    await settle();
    const dialog = body.querySelector('dialog.dh-roll-dialog')!;
    const row = (text: string) => dialog.querySelectorAll('div.dh-roll-option-row').find(item => item.text().includes(text));
    return { dialog, row, roll: () => dialog.buttons(sharedText('rollDialog.go'))[0].click() };
  }

  it('chains selected and hidden rules into one commit whose runs never carry folded operations', async () => {
    const { body } = installFakeDom();
    const c = customSheet([chargePool,
      beforeAction('first', 'First', [{ type: 'rollModifier', value: 1 }, spendCharge]),
      beforeAction('second', 'Second', [{ type: 'rollModifier', value: 2 }, spendCharge, { type: 'rollDifficulty', value: 13 }]),
      { ...beforeAction('auto', 'Auto', [spendCharge, { type: 'dualityDice', operation: 'advantageDie', size: 8 }]),
        trigger: { type: 'roll', phase: 'before', on: 'action', activation: 'required' }, presentation: { hidden: true } },
    ]);
    const commit = applyingCommit(c);
    const v2 = render(c, { onCommit: commit });
    const { dialog, row, roll } = await openAgility(v2.root, body);
    expect([!!row('First'), !!row('Second'), !!row('Auto')]).toEqual([true, true, false]);
    await row('First')!.querySelector('input')!.toggle(true);
    await row('Second')!.querySelector('input')!.toggle(true);
    await roll();
    await settle();

    expect(commit).toHaveBeenCalledOnce();
    const request = commit.mock.calls[0][0];
    const key = c.features[0].instanceId!;
    expect([request.label, request.runs.map(run => run.rule)]).toEqual(['First, Second, Auto', ['first', 'second', 'auto']]);
    expect(request.runs[1].before).toEqual(request.runs[0].result.state);
    expect(request.runs[2].before).toEqual(request.runs[1].result.state);
    expect(request.runs.map(run => run.result.state.sources[key].resources?.charge)).toEqual([2, 1, 0]);
    for (const run of request.runs) {
      expect(run.phase).toBe('before');
      expect(run.result.operations.filter(op => FOLDED_OPERATIONS.has(op.type))).toEqual([]);
    }
    expect(request.runs.map(run => run.folded.map(op => op.type)))
      .toEqual([['rollModifier'], ['rollModifier', 'rollDifficulty'], ['dualityDice']]);

    expect(v2.rolls).toHaveLength(1);
    const sent = v2.rolls[0];
    expect(sent.difficulty).toBe(13);
    expect(sent.expression.endsWith('+1+2')).toBe(true);
    expect(sent.contributions!.slice(-2).map(part => part.expression)).toEqual(['1', '2']);
    expect(c.automationState!.sources[key].resources?.charge).toBe(0);
    expect(dialog.querySelector('[role="alert"]')!.text()).toBe('');
  });

  it('applies folded difficulty, die sizes, ignored disadvantage and d20 Duality dice without a commit when nothing changes', async () => {
    const { body } = installFakeDom();
    const c = customSheet([beforeAction('steady', 'Steady', [{ type: 'rollDifficulty', value: 15 },
      { type: 'dualityDice', operation: 'ignoreDisadvantage' }, { type: 'dualityDice', operation: 'disadvantageDie', size: 10 },
      { type: 'dualityDice', operation: 'replaceDie', die: 'hope', size: 20 },
      { type: 'dualityDice', operation: 'replaceDie', die: 'fear', size: 20 }])]);
    const commit = vi.fn(async () => true);
    const v2 = render(c, { onCommit: commit });
    const { dialog, row, roll } = await openAgility(v2.root, body);
    await dialog.buttons(sharedText('rollDialog.disadvantage', { die: 6 }))[0].click();
    await row('Steady')!.querySelector('input')!.toggle(true);
    await roll();
    await settle();

    expect(commit).not.toHaveBeenCalled();
    expect(v2.rolls).toHaveLength(1);
    const sent = v2.rolls[0];
    expect(sent.difficulty).toBe(15);
    expect(sent.expression).toMatch(/^1d20\+1d20(?![-+]1d10)/);
    const parts = sent.contributions!;
    expect(parts.slice(0, 2).map(part => part.expression)).toEqual(['1d20', '1d20']);
    expect(parts.some(part => part.label === sharedText('roll.breakdown.disadvantage'))).toBe(false);
    expect(parts.find(part => part.label === sharedText('roll.breakdown.disadvantageIgnored'))!.notes)
      .toEqual([{ label: 'Steady', impact: sharedText('roll.breakdown.disadvantageNotRolled') }]);
  });

  it('suggests advantage from v2 votes and rolls the folded advantage die size', async () => {
    const { body } = installFakeDom();
    const c = customSheet([beforeAction('rally', 'Rally', [{ type: 'dualityDice', operation: 'advantage' },
      { type: 'dualityDice', operation: 'advantageDie', size: 8 }])]);
    const v2 = render(c, { onCommit: vi.fn(async () => true) });
    const { dialog, row, roll } = await openAgility(v2.root, body);
    const advantage = () => dialog.buttons().find(button => button.className.split(' ').includes('adv'))!;
    expect(advantage().classList.contains('on')).toBe(false);
    await row('Rally')!.querySelector('input')!.toggle(true);
    expect([advantage().classList.contains('on'), advantage().text()]).toEqual([true, sharedText('rollDialog.advantage', { die: 8 })]);
    await row('Rally')!.querySelector('input')!.toggle(false);
    expect([advantage().classList.contains('on'), advantage().text()]).toEqual([false, sharedText('rollDialog.advantage', { die: 6 })]);
    await row('Rally')!.querySelector('input')!.toggle(true);
    await roll();
    await settle();
    expect(v2.rolls[0].expression).toMatch(/^2d12\+1d8/);
  });

  describe.each([
    { operation: 'advantageDie', vote: 'advantage', label: 'Advantage', button: 'rollDialog.advantage', part: 'roll.breakdown.advantage', className: 'adv', sign: '+' },
    { operation: 'disadvantageDie', vote: 'disadvantage', label: 'Disadvantage', button: 'rollDialog.disadvantage', part: 'roll.breakdown.disadvantage', className: 'dis', sign: '-' },
  ] as const)('$label die overrides', ({ operation, vote, button: buttonKey, part, className, sign }) => {
    it.each([[4, 4]] as const)('uses explicit sizes (v2 %s => d%s), not the d6 fallback', async (size, expected) => {
      const { body } = installFakeDom();
      const c = customSheet([beforeAction('die', 'Small die', [
        { type: 'dualityDice', operation: vote }, { type: 'dualityDice', operation, size },
      ])]);
      const commit = vi.fn(async () => true);
      const v2 = render(c, { onCommit: commit });
      const { dialog, row, roll } = await openAgility(v2.root, body);
      const button = () => dialog.buttons().find(button => button.className.split(' ').includes(className))!;
      expect(button().text()).toBe(sharedText(buttonKey, { die: 6 }));
      await row('Small die')!.querySelector('input')!.toggle(true);
      expect([button().text(), button().classList.contains('on')]).toEqual([sharedText(buttonKey, { die: expected }), true]);
      await row('Small die')!.querySelector('input')!.toggle(false);
      expect(button().text()).toBe(sharedText(buttonKey, { die: 6 }));
      await row('Small die')!.querySelector('input')!.toggle(true);
      await roll();
      expect(v2.rolls[0].expression.startsWith(`2d12${sign}1d${expected}`)).toBe(true);
      expect(v2.rolls[0].contributions).toContainEqual({ label: sharedText(part), expression: `${sign === '-' ? '-' : ''}1d${expected}` });
      expect(commit).not.toHaveBeenCalled();
    });
  });

  it.each(['declined', 'failed'])('sends the roll before committing, and a %s commit leaves the roll in chat without a retry', async status => {
    const { body } = installFakeDom();
    const c = sheet();
    const rolls: RollRequest[] = [];
    const commit = vi.fn(async () => {
      expect(rolls).toHaveLength(1);
      if (status === 'failed') throw new Error('Commit failed.');
      return false;
    });
    const { root } = render(c, { onCommit: commit, onRoll: roll => rolls.push(roll) > 0 });
    const { dialog, row, roll } = await openAgility(root, body);
    const before = structuredClone(c.automationState);
    await row('Guide Die')!.querySelector('input')!.toggle(true);
    void roll();
    await settle();
    expect(rolls).toHaveLength(1);
    expect(commit).toHaveBeenCalledOnce();
    expect(commit.mock.calls[0]).toEqual([expect.objectContaining({ rollSent: true })]);
    // A declined commit is explained by the commit callback; a thrown one by the dialog, once the roll is in chat.
    if (status === 'failed')
      expect(openDialog(body, 'Agility')!.text()).toContain(sharedText('rollDialog.costsNotApplied', { problem: 'Commit failed.' }));
    else expect(openDialog(body)).toBeUndefined();
    expect(c.automationState).toEqual(before);
    expect(dialog.parentElement).toBeNull();
  });

  it.each(['disconnected', 'rejected'])('commits nothing when sending is %s, and commits once after the send of a retry', async status => {
    const { body } = installFakeDom();
    const c = sheet();
    const commit = applyingCommit(c);
    const rolls: RollRequest[] = [];
    let attempts = 0;
    const { root } = render(c, { onCommit: commit, onRoll: roll => {
      if (++attempts > 1) return rolls.push(roll) > 0;
      if (status === 'rejected') return Promise.reject(new Error('Send failed.'));
      return false;
    } });
    const { dialog, row, roll } = await openAgility(root, body);
    const input = row('Guide Die')!.querySelector('input')!;
    await input.toggle(true);
    await roll();
    await settle();
    expect([commit.mock.calls.length, rolls.length]).toEqual([0, 0]);
    expect(dialog.querySelector('[role="alert"]')!.text()).toBe(status === 'rejected' ? 'Send failed.'
      : sharedText('rollDialog.notConnected'));
    expect(input.disabled).toBe(false);
    await roll();
    await settle();
    expect([commit.mock.calls.length, rolls.length]).toEqual([1, 1]);
    expect(rolls[0].contributions!.filter(part => part.label.includes('Guide Die'))).toHaveLength(1);
    expect(rolls[0].expression.endsWith('+1+1d6')).toBe(true);
  });

  it('sends the roll while its option commit never resolves, with nothing host-bound before the dice', async () => {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, beforeAction('steady', 'Steady', [spendCharge, { type: 'rollModifier', value: 2 }])]);
    const commit = vi.fn(() => new Promise<boolean>(() => undefined));
    const send = vi.fn<(request: RollRequest) => boolean | Promise<boolean>>(() => true);
    const { root } = render(c, { onCommit: commit, onRoll: send });
    const { dialog, row, roll } = await openAgility(root, body);
    await row('Steady')!.querySelector('input')!.toggle(true);
    void roll();
    await settle();
    expect(send).toHaveBeenCalledOnce();
    expect(send.mock.calls[0][0].expression.endsWith('+2')).toBe(true);
    expect(commit).toHaveBeenCalledOnce();
    expect(send.mock.invocationCallOrder[0]).toBeLessThan(commit.mock.invocationCallOrder[0]);
    // The dialog closed with the roll; the commit goes on in the background.
    expect(dialog.parentElement).toBeNull();
  });

  it('locks roll mode while staging and sending, and re-stages after a failed send', async () => {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, beforeAction('steady', 'Steady', [
      { type: 'requestAmount', prompt: 'How much?', min: 1, max: 1, as: 'amount' },
      spendCharge, { type: 'rollModifier', value: 2 },
    ])]);
    const commit = applyingCommit(c);
    let finishSend!: (sent: boolean) => void;
    const sent = new Promise<boolean>(resolve => { finishSend = resolve; });
    const send = vi.fn<(request: RollRequest) => boolean | Promise<boolean>>().mockReturnValueOnce(sent).mockReturnValueOnce(true);
    const { root } = render(c, { onCommit: commit, onRoll: send });
    const { dialog, row, roll } = await openAgility(root, body);
    const input = row('Steady')!.querySelector('input')!;
    const normal = dialog.buttons(sharedText('rollDialog.mode.normal'))[0];
    const reaction = dialog.buttons(sharedText('rollDialog.mode.reaction'))[0];
    const assertLocked = async () => {
      expect([normal.disabled, reaction.disabled]).toEqual([true, true]);
      // Even an event dispatched directly must not replace the panel holding the in-flight stage.
      await reaction.dispatch('click');
      expect(normal.classList.contains('on')).toBe(true);
      expect(row('Steady')!.querySelector('input')).toBe(input);
    };
    await input.toggle(true);
    const pending = roll();
    await settle();
    await assertLocked();
    await openDialog(body, 'Steady')!.buttons(sharedText('dialog.continue'))[0].click();
    await settle();
    // Staged locally, then sent at once: no commit comes before the dice.
    expect(send).toHaveBeenCalledOnce();
    expect(commit).not.toHaveBeenCalled();
    await assertLocked();
    finishSend(false);
    await pending;
    expect(commit).not.toHaveBeenCalled();
    expect(input.disabled).toBe(false);
    expect(dialog.buttons(sharedText('rollDialog.go'))[0].disabled).toBe(false);
    const retry = roll();
    await settle();
    await openDialog(body, 'Steady')!.buttons(sharedText('dialog.continue'))[0].click();
    await retry;
    await settle();
    expect(send).toHaveBeenCalledTimes(2);
    expect(commit).toHaveBeenCalledOnce();
    for (const [request] of send.mock.calls) {
      expect(request.source?.split(',')).toContain('action');
      expect(request.source?.split(',')).not.toContain('reaction');
      expect(request.contributions!.filter(part => part.label.includes('Steady'))).toHaveLength(1);
    }
    expect(c.automationState!.sources[c.features[0].instanceId!].resources?.charge).toBe(2);
    expect(body.querySelector('dialog.dh-roll-dialog')).toBeNull();
  });

  it('waits for hidden automatic rules when rolled immediately after opening the dialog', async () => {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, beforeAction('auto', 'Automatic', [spendCharge, { type: 'rollModifier', value: 2 }], {
      trigger: { type: 'roll', phase: 'before', on: 'action', activation: 'automatic' }, presentation: { hidden: true },
    })]);
    const commit = applyingCommit(c);
    const { root, rolls } = render(c, { onCommit: commit });
    const opened = root.querySelector('div.trait')!.click();
    const dialog = body.querySelector('dialog.dh-roll-dialog')!;
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await opened;
    expect(dialog.querySelectorAll('div.dh-roll-option-row')).toEqual([]);
    expect(commit).toHaveBeenCalledOnce();
    expect(commit.mock.calls[0][0].runs.map(run => run.rule)).toEqual(['auto']);
    expect(rolls).toHaveLength(1);
    expect(rolls[0].contributions!.at(-1)?.expression).toBe('2');
  });

  it('blocks combined selected costs before submission and applies nothing', async () => {
    const { body } = installFakeDom();
    const cost: Step = { ...spendCharge, amount: 2 };
    const c = customSheet([chargePool, beforeAction('first', 'First', [cost]), beforeAction('second', 'Second', [cost])]);
    const commit = applyingCommit(c);
    const { root, rolls } = render(c, { onCommit: commit });
    const { dialog, row, roll } = await openAgility(root, body);
    const before = structuredClone(c);
    await row('First')!.querySelector('input')!.toggle(true);
    await row('Second')!.querySelector('input')!.toggle(true);
    expect(dialog.buttons(sharedText('rollDialog.go'))[0].disabled).toBe(true);
    await roll();
    expect(commit).not.toHaveBeenCalled();
    expect(rolls).toEqual([]);
    expect(c).toEqual(before);
    expect(dialog.querySelector('[role="alert"]')!.text()).toContain(sharedText('blocked.notEnough', { resource: 'Charge' }));
    expect([sharedText('rollDialog.mode.normal'), sharedText('rollDialog.mode.reaction')].map(text => dialog.buttons(text)[0].disabled)).toEqual([false, false]);
  });

  it('still rejects a cost that becomes unavailable after the option preview', async () => {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, beforeAction('first', 'First', [{ ...spendCharge, amount: 2 }])],
      sheet => { sheet.resources = { charge: 3 }; });
    const commit = applyingCommit(c);
    const { root, rolls } = render(c, { onCommit: commit });
    const { dialog, row, roll } = await openAgility(root, body);
    await row('First')!.querySelector('input')!.toggle(true);
    expect(dialog.buttons(sharedText('rollDialog.go'))[0].disabled).toBe(false);
    c.automationState!.sources[c.features[0].instanceId!].resources!.charge = 1;
    await roll();
    expect(dialog.querySelector('[role="alert"]')!.text())
      .toBe(sharedText('v2sheet.couldNotUse', { label: 'First', problem: 'Cannot pay 2 charge: only 1 available' }));
    expect(commit).not.toHaveBeenCalled();
    expect(rolls).toEqual([]);
    expect(c.automationState!.sources[c.features[0].instanceId!].resources!.charge).toBe(1);
  });

  it('adds passive v2 damage dice rules to weapon damage rolls, labelled with their source', async () => {
    const { body } = installFakeDom();
    const c = customSheet([{ id: 'brutal', trigger: { type: 'passive' }, steps: [{ type: 'damageRules', extraDice: 1, onesAs: 2, label: 'Brutal' }] }],
      sheet => { sheet.activeWeapons = [{ name: 'Sword', slot: 'Primary', trait: 'Agility', range: 'Melee', damage: 'd8', damageType: 'phys', hands: 1, tier: 1 }]; });
    const commit = vi.fn(async () => true);
    const v2 = render(c, { onCommit: commit });
    await v2.root.buttons(sharedText('sheet.tab.equipment'))[0].click();
    await v2.root.querySelector('button.weapon-damage')!.click();
    await settle();
    const dialog = body.querySelector('dialog.dh-roll-dialog')!;
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();

    expect(commit).not.toHaveBeenCalled();
    expect(v2.rolls).toHaveLength(1);
    const sent = v2.rolls[0];
    const brutal = sent.contributions!.find(part => part.label === 'Brutal')!;
    expect(brutal.expression).toBe('1d8');
    expect(sent.damageRules?.weaponRules).toEqual({ onesAs: 2, label: 'Brutal', rollSource: brutal.rollSource });
    expect(brutal.rollSource).toBeDefined();
  });
});
/** A Duality roll as the host posts it back; unique id/time so client-local claims never collide across tests. */
let nextMessage = 7000;
function postedMessage(extra: Partial<RollMessage> = {}): RollMessage {
  const id = nextMessage++;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Agility', expression: '1d12+1d12+2',
    rolls: [8, 4], total: 14, difficulty: 12, source: 'trait:Agility,action',
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [8], total: 8 }, { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 }],
    ...extra };
}

describe('v2 requested rolls', () => {
  const scout: Rule = { id: 'scout', label: 'Scout', trigger: { type: 'action' }, texts: { roll: 'Scout the ridge' }, steps: [
    spendCharge, { type: 'requestRoll', trait: 'Agility', difficulty: 12, as: 'r' },
    { type: 'report', text: 'Rolled {total} with {outcome}.', values: { total: { expr: 'results.r.total' }, outcome: { expr: 'results.r.outcome' } } }] };

  async function start(rule: Rule = scout, extra: Rule[] = [], options: Partial<SheetViewOptions> = {}) {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, ...extra, rule]);
    const commit = applyingCommit(c);
    const bus = new SheetBus();
    const sheet = render(c, { bus, onCommit: commit, ...options });
    await settle();
    void actionButton(sheet.root, 'Scout', rule.steps[0] === spendCharge ? costPart(1, 'Charge') : undefined)!.click();
    await settle();
    const dialog = body.querySelector('dialog.dh-roll-dialog')!;
    return { ...sheet, c, body, bus, commit, dialog };
  }

  /** Order of commits and posts: each commit notes how many rolls were posted before it. */
  const ordered = (commit: ReturnType<typeof applyingCommit>, rolls: RollRequest[]) => {
    const order: string[] = [];
    const apply = commit.getMockImplementation()!;
    commit.mockImplementation(async request => { order.push(`commit after ${rolls.length} roll(s)`); return apply(request); });
    return order;
  };
  const charge = (c: CharacterSheet) => c.automationState!.sources[c.features[0].instanceId!]?.resources?.charge;

  it('posts the requested roll first, then commits the staged prefix and the rest with the report, in order', async () => {
    const { dialog, rolls, bus, commit, logs, c } = await start();
    const order = ordered(commit, rolls);
    expect(dialog.text()).toContain('Scout the ridge');
    expect(dialog.buttons(sharedText('rollDialog.mode.reaction'))).toEqual([]);
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect([rolls[0].source!.split(',').sort(), rolls[0].difficulty, typeof rolls[0].ref]).toEqual([['action', 'feat:Drills', 'trait:Agility'], 12, 'string']);
    expect(order).toEqual(['commit after 1 roll(s)']);
    const prefix = commit.mock.calls[0][0];
    expect(prefix.rollSent).toBe(true);
    expect([prefix.reports, prefix.runs[0].result.operations.map(op => [op.type, op.before, op.after])]).toEqual([[], [['spend', 3, 2]]]);
    expect(charge(c)).toBe(2);

    bus.deliverRoll(postedMessage({ ref: 'someone-else' }));
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref, total: 15 }));
    await settle();
    expect(commit).toHaveBeenCalledTimes(2);
    const rest = commit.mock.calls[1][0];
    expect(rest.runs[0].result.operations.map(op => op.type)).toEqual(['requestRoll', 'report']);
    expect(rest.runs[0].before).toEqual(prefix.runs[0].result.state);
    expect(rest.runs[0].report.lines).toEqual([spentLine(1, 'Charge'), 'Rolled 15 with hope.']);
    expect(logs.at(-1)![0]).toContain('Rolled 15 with hope.');
    expect(rolls[0].rollSource).toBeDefined();
  });

  it('cancels the run when the roll dialog is closed without rolling', async () => {
    const { dialog, rolls, commit, c } = await start();
    const before = structuredClone(c.automationState);
    await dialog.buttons(sharedText('dialog.cancel'))[0].click();
    await settle();
    expect(rolls).toEqual([]);
    expect(commit).not.toHaveBeenCalled();
    expect(c.automationState).toEqual(before);
  });

  it('keeps the paid prefix and the posted roll when the connection closes before the roll arrives', async () => {
    const { dialog, rolls, bus, commit, c } = await start();
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    bus.deliverRoll(null);
    await settle();
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref }));
    await settle();
    expect(rolls).toHaveLength(1);
    expect(commit).toHaveBeenCalledOnce();
    expect(charge(c)).toBe(2);
  });

  it('locks the requested reaction setting in the roll dialog', async () => {
    const rule: Rule = { ...scout, steps: [spendCharge, { type: 'requestRoll', trait: 'Agility', reaction: true, as: 'r' },
      { type: 'report', text: 'Rolled {total}.', values: { total: { expr: 'results.r.total' } } }] };
    const { dialog, rolls } = await start(rule);
    expect(dialog.buttons(sharedText('rollDialog.mode.reaction'))).toEqual([]);
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(rolls[0].source!.split(',')).toContain('reaction');
    expect(dialog.parentElement).toBeNull();
  });

  it('pays the options joined in the requested roll with the run\'s prefix, in one batch, after the roll is sent', async () => {
    const option = beforeAction('pay', 'Pay option', [spendCharge, { type: 'rollModifier', value: 1 }]);
    const { dialog, rolls, bus, commit, c } = await start(scout, [option]);
    const order = ordered(commit, rolls);
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Pay option'))!;
    // Previews and costs start from the requesting run's staged state: one Charge is already spent by Scout.
    await row.querySelector('input')!.toggle(true);
    await settle();
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect(rolls[0].expression).toMatch(/\+1$/);
    expect(order).toEqual(['commit after 1 roll(s)']);
    const prefix = commit.mock.calls[0][0].runs[0].result.operations;
    expect(prefix.filter(op => op.type === 'spend').map(op => [op.before, op.after])).toEqual([[3, 2], [2, 1]]);
    expect(prefix.some(op => FOLDED_OPERATIONS.has(op.type))).toBe(false);
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref, total: 15 }));
    await settle();
    expect(commit).toHaveBeenCalledTimes(2);
    expect(commit.mock.calls[1][0].runs[0].report.lines).toEqual([spentLine(2, 'Charge'), 'Rolled 15 with hope.']);
    expect(charge(c)).toBe(1);
  });

  it('keeps the sent roll in chat when the prefix commit is declined, and applies nothing more of the run', async () => {
    const option = beforeAction('pay', 'Pay option', [spendCharge]);
    const { dialog, rolls, bus, commit, c } = await start(scout, [option]);
    commit.mockImplementationOnce(async () => false);
    const before = structuredClone(c.automationState);
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Pay option'))!;
    await row.querySelector('input')!.toggle(true);
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect(commit).toHaveBeenCalledOnce();
    expect(commit.mock.calls[0][0].runs[0].result.operations.filter(op => op.type === 'spend')).toHaveLength(2);
    expect(dialog.parentElement).toBeNull();
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref, total: 15 }));
    await settle();
    // The rest is not applied on its own (its starting state was never paid); the commit callback told the player.
    expect(commit).toHaveBeenCalledOnce();
    expect(c.automationState).toEqual(before);
  });

  it('sends the requested roll while its prefix commit never resolves', async () => {
    const { dialog, rolls, commit } = await start();
    commit.mockImplementation(() => new Promise<boolean>(() => undefined));
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect(commit).toHaveBeenCalledOnce();
    expect(dialog.parentElement).toBeNull();
  });

  it.each([
    ['a cancelled prompt', { type: 'choose', prompt: 'Which?', options: [{ id: 'a', label: 'A' }], min: 1, max: 1, as: 'pick' } as Step],
    ['a failing step', { type: 'spend', resource: { resource: 'charge' }, amount: 99 } as Step],
  ])('leaves the paid prefix and the posted roll, and commits nothing more, after %s following the roll', async (_name, later) => {
    const rule: Rule = { ...scout, steps: [spendCharge, { type: 'requestRoll', trait: 'Agility', as: 'r' }, later] };
    const { dialog, rolls, bus, commit, c, body, root } = await start(rule);
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref }));
    await settle();
    const prompt = openDialog(body, 'Scout');
    if (later.type === 'choose') { await prompt!.buttons(sharedText('dialog.cancel'))[0].click(); await settle(); }
    expect(rolls).toHaveLength(1);
    expect(commit).toHaveBeenCalledOnce();
    expect(charge(c)).toBe(2);
    // The player is told that the costs up to the roll stay paid, once (a notice, not also the row's message).
    expect(openDialog(body)?.text()).toContain(sharedText('v2sheet.prefixPaid'));
    expect(root.text()).not.toContain(textHead('notice.couldNotUse', 'label'));
    expect(root.text()).not.toContain(textHead('v2sheet.couldNotUse', 'label'));
  });

  it('tells the player the roll was posted when a later step fails, even if nothing before the roll was paid', async () => {
    const rule: Rule = { ...scout, steps: [{ type: 'requestRoll', trait: 'Agility', as: 'r' },
      { type: 'spend', resource: { resource: 'charge' }, amount: 99 }] };
    const { dialog, rolls, bus, commit, body, root } = await start(rule);
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref }));
    await settle();
    expect(commit).not.toHaveBeenCalled();
    const notice = openDialog(body)!.text();
    expect(notice).toContain(sharedText('v2sheet.rollPosted'));
    expect(notice).not.toContain(sharedText('v2sheet.prefixPaid'));
    expect(root.text()).not.toContain(textHead('notice.couldNotUse', 'label'));
    expect(root.text()).not.toContain(textHead('v2sheet.couldNotUse', 'label'));
  });

  it('keeps the paid prefix and reports it when no matching post arrives before the timeout', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    const { dialog, rolls, bus, commit, body } = await start();
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    vi.advanceTimersByTime(30000);
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    expect(openDialog(body, 'Scout the ridge')?.text()).toContain(sharedText('sheet.requestedRoll.timeout'));
    expect(body.text()).toContain(sharedText('v2sheet.prefixPaid'));
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref }));
    await settle();
    expect(commit).toHaveBeenCalledOnce();
  });

  it('commits nothing and cancels the run when the requested roll could not be sent', async () => {
    const { dialog, body, commit, c } = await start(scout, [], { onRoll: () => false });
    const before = structuredClone(c.automationState);
    void dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(dialog.parentElement).toBeNull();
    expect(openDialog(body, 'Scout the ridge')?.text()).toContain(sharedText('sheet.requestedRoll.rejected'));
    expect(commit).not.toHaveBeenCalled();
    expect(c.automationState).toEqual(before);
  });

  describe('through the host batch', () => {
    const ok = () => new Response(JSON.stringify({ ok: true }), { status: 200 });
    const conflict = () => new Response(JSON.stringify({ error: 'The resource changed while this workflow was running. Reopen the action and try again.' }), { status: 409 });
    const lost = () => { throw new TypeError('Failed to fetch'); };
    async function hosted(replies: Array<() => Response>, confirm?: () => Promise<boolean>) {
      const transport = vi.fn(async (_url: string, _init?: RequestInit) => replies.shift()!());
      const notify = vi.fn();
      const commit = hostCommit({ actors: () => ({ self: 'hero' }), notify, transport, ...confirm && { confirm } });
      const started = await start(scout, [], { onCommit: commit, commitPostsReports: true });
      const batches = () => transport.mock.calls.map(call => JSON.parse(String(call[1]!.body)) as AutomationBatch);
      return { ...started, transport, notify, batches };
    }

    it('keeps the sent roll and tells the player its costs were not applied when the prefix batch is stale or lost', async () => {
      for (const reply of [conflict, lost]) {
        const { dialog, rolls, notify, transport } = await hosted([reply]);
        await dialog.buttons(sharedText('rollDialog.go'))[0].click();
        await settle();
        expect(transport).toHaveBeenCalledOnce();
        expect(rolls).toHaveLength(1);
        expect(notify).toHaveBeenCalledOnce();
        expect(notify.mock.calls[0][0]).toContain(textHead(reply === conflict ? 'v2sheet.costsNotApplied' : 'commit.unknownRollSent', 'problem'));
      }
    });

    it('resends the same prefix request after a lost answer, with the roll already sent', async () => {
      const { dialog, rolls, batches } = await hosted([lost, ok], async () => { expect(rolls).toHaveLength(1); return true; });
      await dialog.buttons(sharedText('rollDialog.go'))[0].click();
      await settle();
      expect(batches()).toHaveLength(2);
      expect(batches()[1].requestId).toBe(batches()[0].requestId);
      expect(rolls).toHaveLength(1);
    });

    it('keeps the paid prefix and the posted roll when the rest is stale or lost', async () => {
      for (const reply of [conflict, lost]) {
        const { dialog, rolls, bus, notify, batches } = await hosted([ok, reply]);
        await dialog.buttons(sharedText('rollDialog.go'))[0].click();
        await settle();
        bus.deliverRoll(postedMessage({ ref: rolls[0].ref, total: 15 }));
        await settle();
        expect(rolls).toHaveLength(1);
        expect(batches().map(batch => batch.operations.map(op => op.type))).toEqual([['spend'], ['requestRoll', 'report']]);
        expect(batches()[1].reports).toEqual([expect.objectContaining({ lines: [spentLine(1, 'Charge'), 'Rolled 15 with hope.'] })]);
        expect(batches()[1].sources[Object.keys(batches()[1].sources)[0]].expected).toMatchObject({ resources: { charge: 2 } });
        expect(notify).toHaveBeenCalledOnce();
        // The prefix applied, so a rejected rest never claims that nothing was applied.
        expect(notify.mock.calls[0][0]).not.toContain(sharedText('commit.nothingApplied'));
        if (reply === conflict)
          expect(notify.mock.calls[0][0]).toContain(sharedText('commit.nothingMoreApplied', { partial: sharedText('v2sheet.prefixPaidPartial') }));
      }
    });
  });
});

describe('v2 after-roll triggers on chat cards', () => {
  const after = (id: string, label: string, steps: Step[], trigger: Record<string, unknown> = {}, extra: Partial<Rule> = {}): Rule =>
    ({ id, label, trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional', ...trigger }, steps, ...extra } as Rule);
  const report = (text: string): Step => ({ type: 'report', text });

  async function setup(rules: Rule[], override?: (request: CommitRequest) => Promise<boolean>,
    prepare: (c: CharacterSheet) => void = () => undefined) {
    const env = installFakeDom();
    const c = customSheet([chargePool, ...rules], prepare);
    const commit = vi.fn(override ?? applyingCommit(c));
    const bus = new SheetBus();
    const sheet = render(c, { bus, onCommit: commit });
    await settle();
    return { ...sheet, ...env, c, bus, commit };
  }

  it('offers the optional self and any triggers on the sheet\'s own roll, in their sections', async () => {
    const { bus } = await setup([
      after('spark', 'Spark', [spendCharge, report('Sparked.')], {}, { texts: { chatButton: 'Spark it' }, presentation: { chatButton: 'primary' } }),
      after('push', 'Push', [report('Pushed.')], {}, { presentation: { chatButton: 'tertiary' } }),
      after('ally', 'Ally help', [report('Helped.')], { audience: 'ally' }),
      after('anyone', 'Anyone', [report('Anyone.')], { audience: 'any' }),
      after('auto', 'Auto', [report('Auto.')], { activation: 'automatic' }),
    ]);
    const actions = await bus.rollActions!(postedMessage());
    expect(actions.map(action => [action.section, (action.element as unknown as FakeElement).buttons()[0].text()]))
      .toEqual([['result', withCost('Spark it', costPart(1, 'Charge'))], ['other', 'Push'], [expect.any(String), 'Anyone']]);
    expect(await bus.rollActions!(postedMessage({ deathMove: 'avoid' }))).toEqual([]);
  });

  it('reconstructs the roller identity from saved request details and falls back to the chat message', () => {
    const c = customSheet([]);
    const featureWeapon = { name: 'Inactive feature weapon', slot: 'Primary' as const, trait: 'Agility' as const,
      damageType: 'magic' as const, damage: '1d8', range: 'Far', hands: 1 as const, tier: 1, generated: 'feature' };
    const rollSource: RollSource = { name: featureWeapon.name, text: '', source: 'feature' };
    const sent: SentSheetRoll = { request: { label: 'Spell damage', expression: '1d8', source: 'damage,spelldamage',
      weapon: featureWeapon.name, rollSource }, input: { tags: ['damage', 'spelldamage'], weapon: featureWeapon, rollSource } };
    const message = postedMessage({ kind: 'plain', source: 'damage,spelldamage', weapon: featureWeapon.name, rolls: [] });
    expect(postedRoll(c, message, sent)?.roll).toMatchObject({
      kind: 'damage', weaponName: featureWeapon.name, ownWeapon: false, magic: true, damageSource: featureWeapon.name,
    });

    expect(postedRoll(c, message)?.roll).toMatchObject({ weapon: false, weaponName: '', ownWeapon: false });
  });

  it('gives each dice term of a breakdown detail its own sides and keep/drop rule', () => {
    const c = customSheet([]);
    const damage = (expression: string, rolls: number[]) => postedRoll(c, postedMessage({ kind: 'plain', source: 'damage',
      expression, rolls, total: 0, breakdown: [{ label: 'Brawler damage', expression, rolls, total: 0 }] }))!.roll.dice;
    const die = (face: number, sides: number, kept = true) => ({ face, sides, kept, source: 'Brawler damage', pool: 'damage' });

    expect(damage('2d8+2d6', [7, 3, 5, 2])).toEqual([die(7, 8), die(3, 8), die(5, 6), die(2, 6)]);
    expect(damage('2d8kh1+2d6', [7, 3, 5, 2])).toEqual([die(7, 8), die(3, 8, false), die(5, 6), die(2, 6)]);
    expect(damage('2d6+2d8kl1', [1, 2, 7, 3])).toEqual([die(1, 6), die(2, 6), die(7, 8, false), die(3, 8)]);
    expect(damage('(2d8kh1+2d6)*2', [7, 3, 5, 2])).toEqual([die(7, 8), die(3, 8, false), die(5, 6), die(2, 6)]);
    expect(damage('1d8+1d6', [4, 6, 2])).toEqual([die(4, 8), die(6, 6)]);

    const duality = postedRoll(c, postedMessage({ breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [8], total: 8 },
      { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 }, { label: 'Advantage', expression: '1d6', rolls: [5], total: 5 }] }))!;
    expect(duality.roll.dice).toEqual([{ face: 8, sides: 12, kept: true, source: 'Hope die', pool: 'hope' },
      { face: 4, sides: 12, kept: true, source: 'Fear die', pool: 'fear' }, { face: 5, sides: 6, kept: true, source: 'Advantage', pool: 'dice' }]);
  });

  it('keeps malformed chat rolls trigger-free', async () => {
    const { bus } = await setup([after('safe', 'Safe trigger', [report('Triggered.')])]);
    expect(await bus.rollActions!(postedMessage({ rolls: [8] }))).toEqual([]);
    expect(await bus.rollActions!(postedMessage({ total: Number.NaN }))).toEqual([]);
  });

  it('reuses an in-progress action element across repaint and leaves its failed status visible', async () => {
    let finish!: (applied: boolean) => void;
    const pending = new Promise<boolean>(resolve => { finish = resolve; });
    const commit = vi.fn(() => pending);
    const { bus } = await setup([after('slow', 'Slow action', [spendCharge])], commit);
    const message = postedMessage();
    const [first] = await bus.rollActions!(message);
    const wrapper = first.element as unknown as FakeElement;
    const claim = wrapper.buttons()[0];
    void claim.click();
    await settle();
    const [repainted] = await bus.rollActions!(message);
    expect(repainted.element).toBe(first.element);
    await claim.click();
    finish(false);
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    expect(wrapper.querySelector('[role="alert"]')!.text()).toBe(sharedText('v2sheet.notApplied', { label: 'Slow action' }));
    expect(wrapper.buttons()[0].disabled).toBe(false);
  });

  it('applies a trigger through the commit once, then claims it for that roll', async () => {
    const { bus, commit, logs } = await setup([after('spark', 'Spark', [spendCharge, report('Sparked.')])]);
    const message = postedMessage();
    const [action] = await bus.rollActions!(message);
    const wrapper = action.element as unknown as FakeElement;
    const holder = new FakeElement('div');
    holder.append(wrapper);
    await wrapper.buttons()[0].click();
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    const run = commit.mock.calls[0][0].runs[0];
    expect([run.rule, run.phase, run.event?.roll && (run.event.roll as { total: number }).total]).toEqual(['spark', 'after', 14]);
    expect(holder.children).toEqual([]);
    expect(logs.at(-1)![0]).toContain('Sparked.');
    expect(await bus.rollActions!(message)).toEqual([]);
    expect(await bus.rollActions!(postedMessage())).toHaveLength(1);
  });

  it('hands a change of the posted roll to the commit with the roll it changes, for the host to apply', async () => {
    const { bus, commit } = await setup([after('boost', 'Boost', [spendCharge, { type: 'rollModifier', value: 2 }])]);
    const message = postedMessage();
    const [action] = await bus.rollActions!(message);
    await (action.element as unknown as FakeElement).buttons()[0].click();
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    const run = commit.mock.calls[0][0].runs[0];
    expect(run.result.operations.map(op => op.type)).toEqual(['spend', 'rollModifier']);
    expect(run.folded).toEqual([]);
    expect(run.roll).toEqual({ id: message.id, ts: message.ts, rolls: [8, 4], total: 14, dice: [0, 1] });
  });

  it('posts a repeat of the roll before its run commits', async () => {
    const { bus, commit, rolls } = await setup([after('again', 'Again', [spendCharge, { type: 'dualityDice', operation: 'repeat', die: 'duality' }])]);
    const apply = commit.getMockImplementation()!;
    commit.mockImplementation(async request => { expect([rolls.length, request.rollSent]).toEqual([1, true]); return apply(request); });
    const [action] = await bus.rollActions!(postedMessage());
    await (action.element as unknown as FakeElement).buttons()[0].click();
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    const run = commit.mock.calls[0][0].runs[0];
    expect([run.result.operations.map(op => op.type), run.folded.map(op => op.operation), run.roll]).toEqual([['spend'], ['repeat'], expect.objectContaining({ total: 14 })]);
    expect(rolls.map(roll => [roll.label, roll.expression, roll.source])).toEqual([['Agility - Again', '1d12+1d12+2', 'trait:Agility,action,reroll']]);
  });

  it('posts the repeat while the run\'s commit never resolves, and a second click posts nothing', async () => {
    const { bus, commit, rolls } = await setup([after('again', 'Again', [spendCharge, { type: 'dualityDice', operation: 'repeat', die: 'duality' }])],
      () => new Promise<boolean>(() => undefined));
    const message = postedMessage();
    const [action] = await bus.rollActions!(message);
    const button = (action.element as unknown as FakeElement).buttons()[0];
    void button.click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect(commit).toHaveBeenCalledOnce();
    void button.click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect(commit).toHaveBeenCalledOnce();
    // A repaint keeps the same in-flight control, which still posts nothing.
    const [repainted] = await bus.rollActions!(message);
    expect(repainted.element).toBe(action.element);
    void (repainted.element as unknown as FakeElement).buttons()[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect(commit).toHaveBeenCalledOnce();
  });

  it('keeps the posted repeat and says its costs were not applied when the host rejects the claim', async () => {
    const transport = vi.fn(async () => new Response(JSON.stringify({ error: 'This feature was already used on this roll.' }), { status: 409 }));
    const notify = vi.fn();
    const host = hostCommit({ actors: () => ({ self: 'hero' }), notify, transport });
    const { bus, rolls, c } = await setup([after('again', 'Again', [spendCharge, { type: 'dualityDice', operation: 'repeat', die: 'duality' }])], host);
    const before = structuredClone(c.automationState);
    const message = postedMessage();
    const [action] = await bus.rollActions!(message);
    await (action.element as unknown as FakeElement).buttons()[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect(transport).toHaveBeenCalledOnce();
    expect(notify).toHaveBeenCalledOnce();
    expect(notify.mock.calls[0][0]).toBe(sharedText('v2sheet.costsNotApplied', { problem: 'This feature was already used on this roll.' }));
    expect(c.automationState).toEqual(before);
    // The repeat is in chat, so the trigger stays taken.
    expect((await bus.rollActions!(message)).length).toBe(0);
  });

  it('commits nothing and releases the trigger when the repeat could not be sent', async () => {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, after('again', 'Again', [spendCharge, { type: 'dualityDice', operation: 'repeat', die: 'duality' }])]);
    const commit = applyingCommit(c);
    const bus = new SheetBus();
    let online = false;
    render(c, { bus, onCommit: commit, onRoll: () => online });
    await settle();
    const message = postedMessage();
    const [action] = await bus.rollActions!(message);
    void (action.element as unknown as FakeElement).buttons()[0].click();
    await settle();
    expect(commit).not.toHaveBeenCalled();
    expect(openDialog(body, 'Again')?.text()).toContain(sharedText('v2sheet.rerollNotSent'));
    await openDialog(body, 'Again')!.buttons('OK')[0].click();
    await settle();
    online = true;
    await (action.element as unknown as FakeElement).buttons()[0].click();
    await settle();
    expect(commit).toHaveBeenCalledOnce();
  });

  it('runs automatic triggers once for the sheet\'s own sent roll and reports blocked changes', async () => {
    const { root, body, bus, commit, rolls, logs } = await setup([
      after('auto', 'Auto', [spendCharge, report('Auto spent.')], { activation: 'automatic' }),
      after('autoBoost', 'Auto boost', [{ type: 'rollModifier', value: 1 }], { activation: 'automatic' }),
    ]);
    expect((await bus.rollActions!(postedMessage())).length).toBe(0);
    bus.deliverRoll(postedMessage({ ref: 'not-from-this-sheet' }));
    await settle();
    expect(commit).not.toHaveBeenCalled();

    await root.querySelector('div.trait')!.click();
    await settle();
    await body.querySelector('dialog.dh-roll-dialog')!.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    const message = postedMessage({ ref: rolls[0].ref });
    bus.deliverRoll(message);
    await settle();
    bus.deliverRoll(message);
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    const runs = commit.mock.calls[0][0].runs;
    expect(runs.map(run => [run.rule, run.phase, run.roll?.total])).toEqual([['auto', 'after', 14], ['autoBoost', 'after', 14]]);
    expect(logs.some(([text]) => text.includes('Auto spent.'))).toBe(true);
    expect(openDialog(body, 'Automatic roll triggers')).toBeUndefined();
  });

  it('runs hidden automatic triggers without a button, and does nothing when no automatic rule matches', async () => {
    const hiddenAuto = { ...after('hiddenAuto', 'Hidden auto', [spendCharge], { activation: 'automatic' }),
      presentation: { hidden: true } };
    const { bus, root, body, rolls, commit } = await setup([hiddenAuto]);
    expect(await bus.rollActions!(postedMessage())).toEqual([]);
    await root.querySelector('div.trait')!.click();
    await settle();
    await body.querySelector('dialog.dh-roll-dialog')!.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    const message = postedMessage({ ref: rolls[0].ref });
    bus.deliverRoll(message);
    await settle();
    bus.deliverRoll(message);
    await settle();
    expect(commit).toHaveBeenCalledOnce();

    const none = await setup([]);
    await none.root.querySelector('div.trait')!.click();
    await settle();
    await none.body.querySelector('dialog.dh-roll-dialog')!.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    none.bus.deliverRoll(postedMessage({ ref: none.rolls[0].ref }));
    await settle();
    expect(none.commit).not.toHaveBeenCalled();
  });

  it('registers a plain item damage roll for automatic after-roll triggers', async () => {
    const { bus, root, rolls, commit } = await setup([
      { ...after('itemAuto', 'Item damage auto', [spendCharge], { activation: 'automatic' }),
        trigger: { type: 'roll', phase: 'after', on: 'damage', activation: 'automatic' } },
    ], undefined, c => { c.inventory = [{ name: 'Blast vial', type: 'consumable', qty: 1, use: '1d6' }]; });
    await root.querySelectorAll('button').find(button => button.text() === sharedText('sheet.tab.loot'))!.click();
    const use = root.querySelectorAll('button').find(button => button.text() === sharedText('sheet.loot.use'));
    expect(use).toBeDefined();
    await use!.click();
    expect(rolls[0].ref).toBeDefined();
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref, kind: 'plain', source: 'damage', rolls: [] }));
    await settle();
    expect(commit).toHaveBeenCalledOnce();
  });
});

describe('the sheet commit path', () => {
  const host = (replies: Array<() => Response>) => {
    const transport = vi.fn(async (_url: string, _init?: RequestInit) => replies.shift()!());
    const notify = vi.fn();
    return { transport, notify, commit: hostCommit({ actors: () => ({ self: 'hero' }), notify, transport }),
      batches: () => transport.mock.calls.map(call => JSON.parse(String(call[1]!.body)) as AutomationBatch) };
  };
  const ok = () => new Response(JSON.stringify({ ok: true }), { status: 200 });
  const stale = () => new Response(JSON.stringify({ error: 'The automation source "Drills" changed while this workflow was running. Reopen the action and try again.' }), { status: 409 });

  it('commits several selected roll options as one host batch after the send; a stale batch leaves the roll with a notice', async () => {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, beforeAction('first', 'First', [{ type: 'rollModifier', value: 1 }, spendCharge]),
      beforeAction('second', 'Second', [{ type: 'rollModifier', value: 2 }, spendCharge])]);
    const before = structuredClone(c.automationState);
    const { transport, notify, commit, batches } = host([stale, ok]);
    const v2 = render(c, { onCommit: commit, commitPostsReports: true });
    await settle();
    await v2.root.querySelector('div.trait')!.click();
    await settle();
    const dialog = body.querySelector('dialog.dh-roll-dialog')!;
    for (const row of dialog.querySelectorAll('div.dh-roll-option-row')) await row.querySelector('input')!.toggle(true);
    await settle();
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(v2.rolls).toHaveLength(1);
    expect(v2.rolls[0].expression.endsWith('+1+2')).toBe(true);
    expect(transport).toHaveBeenCalledOnce();
    expect(batches()[0]).toMatchObject({ actorId: 'hero', rule: 'first', label: 'First, Second', reports: [] });
    expect(batches()[0].operations.map(op => [op.type, op.before, op.after])).toEqual([['spend', 3, 2], ['spend', 2, 1]]);
    expect(c.automationState).toEqual(before);
    // The roll stays in chat; the player learns its costs were not applied, once, and nothing is retried.
    expect(notify).toHaveBeenCalledOnce();
    expect(notify).toHaveBeenCalledWith(expect.stringContaining(sharedText('v2sheet.costsNotApplied', { problem: 'The automation source "Drills" changed' })), 'First, Second');
    expect(dialog.parentElement).toBeNull();
    expect(openDialog(body)).toBeUndefined();
  });

  it('hands the run report to a commit that posts it, and logs it itself otherwise', async () => {
    const mend: Rule = { id: 'mend', label: 'Mend', trigger: { type: 'action' }, steps: [spendCharge, { type: 'report', text: 'Mended.' }] };
    for (const posts of [true, false]) {
      installFakeDom();
      const c = customSheet([chargePool, mend]);
      const commit = applyingCommit(c);
      const v2 = render(c, { onCommit: commit, commitPostsReports: posts });
      await settle();
      await actionButton(v2.root, 'Mend', costPart(1, 'Charge'))!.click();
      await settle();
      expect(commit.mock.calls[0][0].reports!.map(report => [report.title, report.lines])).toEqual([['Class - Drills - Mend', [spentLine(1, 'Charge'), 'Mended.']]]);
      expect(v2.logs).toHaveLength(posts ? 0 : 1);
      if (!posts) expect(v2.logs[0][0]).toBe(`ACTION USED\nClass - Drills - Mend\nHero\n• ${spentLine(1, 'Charge')}\n• Mended.`);
    }
  });

  it('sets a v2 resource by hand through the commit path, clamped to its maximum and group room, with no report', async () => {
    const { body: _body } = installFakeDom();
    const pools: Rule = { id: 'pools', trigger: { type: 'passive' }, steps: [
      { type: 'resource', id: 'first', label: 'First', initial: 2, max: 4, group: 'Charges', groupMax: 4 },
      { type: 'resource', id: 'second', label: 'Second', initial: 1, max: 3, group: 'Charges' }] };
    const c = customSheet([pools]);
    const commit = applyingCommit(c);
    const v2 = render(c, { onCommit: commit });
    await settle();
    const input = v2.root.querySelector('.v2-header-resources')!.querySelectorAll('input')[0];
    expect(input.readOnly).toBe(false);
    // The room First's own groupMax (4) leaves beside Second (1); Second declares no groupMax, so only its maximum counts.
    expect(v2.root.querySelector('.v2-header-resources')!.querySelectorAll('input').map(item => item.max)).toEqual(['3', '3']);
    input.value = '9';
    await input.dispatch('change');
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    const [request] = commit.mock.calls[0];
    expect(request.reports).toEqual([]);
    expect(request.runs[0].result.operations).toEqual([expect.objectContaining({ type: 'change', operation: 'set', amount: 1, before: 2, after: 3 })]);
    expect(c.automationState!.sources[c.features[0].instanceId!].resources).toMatchObject({ first: 3 });
    expect(v2.logs).toEqual([]);
    await settle();
    const second = v2.root.querySelector('.v2-header-resources')!.querySelectorAll('input')[1];
    second.value = '9';
    await second.dispatch('change');
    await settle();
    expect(commit.mock.calls[1][0].runs[0].result.operations).toEqual([expect.objectContaining({ operation: 'set', before: 1, after: 3 })]);

    // A local resource's group is its own source's local resources (the runtime's capacity rule): another
    // source's local resource of the same group name is not a member.
    const shared = customSheet([pools], sheet => {
      sheet.heritage = [{ source: 'Ancestry', name: 'Kin', text: '', automation: { rules: [{ id: 'kin', trigger: { type: 'passive' },
        steps: [{ type: 'resource', id: 'third', label: 'Third', initial: 2, group: 'Charges' }] }] } as unknown as Automation }];
    });
    const sharedCommit = applyingCommit(shared);
    const other = render(shared, { onCommit: sharedCommit });
    await settle();
    const firstShared = other.root.querySelector('.v2-header-resources')!.querySelectorAll('input')[0];
    expect(firstShared.max).toBe('3');
    firstShared.value = '4';
    await firstShared.dispatch('change');
    await settle();
    expect(sharedCommit.mock.calls[0][0].runs[0].result.operations).toEqual([expect.objectContaining({ operation: 'set', before: 2, after: 3 })]);

    const readOnly = render(customSheet([pools]), { onCommit: commit, readOnly: () => true });
    await settle();
    expect(readOnly.root.querySelector('.v2-header-resources')!.querySelectorAll('input').map(item => item.readOnly)).toEqual([true, true]);
  });

  it('joins the damage dialog\'s v2 options to its damage action and commits both as one batch after the roll is sent', async () => {
    const { body } = installFakeDom();
    // Hope costs: the damage dialog checks the action's own cost through the option blocker, which sees core tracks.
    const spendHope: Step = { type: 'spend', resource: { track: 'hope' }, amount: 1 };
    const strike: Rule = { id: 'strike', label: 'Strike', trigger: { type: 'action' }, presentation: { noReport: true },
      steps: [spendHope, { type: 'requestDamage', dice: { count: 1, sides: 8 } }] };
    const boost: Rule = { id: 'boost', label: 'Boost', trigger: { type: 'roll', phase: 'before', on: 'damage', activation: 'optional' },
      steps: [spendHope, { type: 'rollModifier', value: 2 }] };
    const c = customSheet([strike, boost], sheet => { sheet.hope.on = 4; });
    const order: string[] = [];
    const rolls: RollRequest[] = [];
    const commit = vi.fn(async (request: CommitRequest) => { order.push(`commit after ${rolls.length} roll(s)`); return applyingCommit(c)(request); });
    const root = renderSheetView({ character: c, bus: new SheetBus(), onCommit: commit,
      onRoll: request => { order.push('roll'); rolls.push(request); return true; } }) as unknown as FakeElement;
    await settle();
    void actionButton(root, 'Strike', trackCountText('hope', 1))!.click();
    await settle();
    const dialog = body.querySelector('dialog.dh-roll-dialog')!;
    await dialog.querySelectorAll('div.dh-roll-option-row').find(row => row.text().includes('Boost'))!.querySelector('input')!.toggle(true);
    await settle();
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(order).toEqual(['roll', 'commit after 1 roll(s)']);
    const [request] = commit.mock.calls[0];
    expect(request.rollSent).toBe(true);
    expect(request.runs).toHaveLength(1);
    expect(request.runs[0].result.operations.filter(op => op.type === 'spend').map(op => [op.before, op.after])).toEqual([[4, 3], [3, 2]]);
    expect(request.reports).toEqual([]);
    expect(rolls[0].expression).toMatch(/\+2$/);
  });

  it('joins a table option of a damage action\'s dialog to the action, which commits it after the send in one batch', async () => {
    const { body } = installFakeDom();
    const strike: Rule = { id: 'strike', label: 'Strike', trigger: { type: 'action' }, presentation: { noReport: true },
      steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }, { type: 'requestDamage', dice: { count: 1, sides: 8 } }] };
    const omen: Rule = { id: 'omen', label: 'Omen', trigger: { type: 'roll', phase: 'before', on: 'damage', activation: 'optional' },
      steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }, { type: 'table', dice: { count: 1, sides: 2 }, outcomes: [{ min: 1, max: 2, text: 'Calm',
        steps: [{ type: 'change', resource: { track: 'stress' }, operation: 'clear', amount: 1 }] }] }] };
    const c = customSheet([strike, omen], sheet => { sheet.hope.on = 4; sheet.stress.on = 2; });
    const order: string[] = [];
    const rolls: RollRequest[] = [];
    const commit = vi.fn(async (request: CommitRequest) => { order.push(`${request.runs[0].rule} after ${rolls.length} roll(s)`); return true; });
    const root = renderSheetView({ character: c, bus: new SheetBus(), onCommit: commit,
      onRoll: request => { order.push('roll'); rolls.push(request); return true; } }) as unknown as FakeElement;
    await settle();
    void actionButton(root, 'Strike', trackCountText('hope', 1))!.click();
    await settle();
    const dialog = body.querySelector('dialog.dh-roll-dialog')!;
    await dialog.querySelectorAll('div.dh-roll-option-row').find(row => row.text().includes('Omen'))!.querySelector('input')!.toggle(true);
    await settle();
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(order).toEqual(['roll', 'strike after 1 roll(s)']);
    // The option's cost and its table (run after the send) both joined the action, which commits once.
    const operations = commit.mock.calls[0][0].runs[0].result.operations;
    expect(operations.filter(op => op.type === 'spend').map(op => [op.before, op.after])).toEqual([[4, 3], [3, 2]]);
    expect(operations.map(op => op.type)).toEqual(expect.arrayContaining(['table', 'change']));
    expect(commit.mock.calls[0][0].reports).toEqual([]);
  });
});

describe('send-first edges', () => {
  const scoutRule = (steps: Step[]): Rule => ({ id: 'scout', label: 'Scout', trigger: { type: 'action' }, steps });
  const afterRule = (id: string, label: string, steps: Step[]): Rule =>
    ({ id, label, trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional' }, steps } as Rule);
  const echo: Step = { type: 'requestChatRoll', label: 'Echo', count: 1, sides: 6 } as Step;

  async function requested(rules: Rule[], commit: (c: CharacterSheet) => (request: CommitRequest) => Promise<boolean>,
    onRoll?: (roll: RollRequest) => boolean) {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, ...rules]);
    const stub = vi.fn(commit(c));
    const bus = new SheetBus();
    const rolls: RollRequest[] = [];
    const logs: string[] = [];
    const root = renderSheetView({ character: c, bus, onCommit: stub, onLog: text => logs.push(text),
      onRoll: roll => { const sent = onRoll?.(roll) ?? true; if (sent) rolls.push(roll); return sent; } }) as unknown as FakeElement;
    await settle();
    void actionButton(root, 'Scout', costPart(1, 'Charge'))!.click();
    await settle();
    await body.querySelector('dialog.dh-roll-dialog')!.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    return { body, c, bus, rolls, logs, commit: stub };
  }

  it('keeps a running trigger\'s button through a second click, and offers it again once its prompt is cancelled', async () => {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, afterRule('pick', 'Pick', [{ type: 'choose', prompt: 'Which?',
      options: [{ id: 'a', label: 'A' }], min: 1, max: 1, as: 'x' } as Step, spendCharge])]);
    const commit = applyingCommit(c);
    const bus = new SheetBus();
    render(c, { bus, onCommit: commit });
    await settle();
    const message = postedMessage();
    const [action] = await bus.rollActions!(message);
    const wrapper = action.element as unknown as FakeElement;
    body.append(wrapper);
    const button = wrapper.buttons()[0];
    void button.click();
    await settle();
    expect(openDialog(body, 'Pick')).toBeDefined();
    // Bypasses the button's own busy guard, as a repaint or a second card could.
    await button.dispatch('click');
    await settle();
    expect(wrapper.parentElement).toBe(body);
    await openDialog(body, 'Pick')!.buttons(sharedText('dialog.cancel'))[0].click();
    await settle();
    expect(wrapper.parentElement).toBe(body);
    expect(commit).not.toHaveBeenCalled();
    const [again] = await bus.rollActions!(message);
    expect(again?.element).toBe(action.element);
  });

  it('posts none of the run\'s chat rolls when its prefix commit was rejected', async () => {
    const { bus, rolls, commit } = await requested([scoutRule([spendCharge, { type: 'requestRoll', trait: 'Agility', as: 'r' }, echo])],
      c => { const apply = applyingCommit(c); let first = true; return async request => { if (first) { first = false; return false; } return apply(request); }; });
    expect(rolls).toHaveLength(1);
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref }));
    await settle();
    expect(rolls).toHaveLength(1);
    expect(commit).toHaveBeenCalledOnce();
  });

  it('says the costs up to the requested roll were paid when the run\'s later chat roll is not sent', async () => {
    let sends = 0;
    const { bus, rolls, logs, commit } = await requested([scoutRule([spendCharge, { type: 'requestRoll', trait: 'Agility', as: 'r' }, echo])],
      applyingCommit, () => ++sends === 1);
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref }));
    await settle();
    expect(sends).toBe(2);
    expect(commit).toHaveBeenCalledOnce();
    expect(logs.at(-1)).toBe(sharedText('sheet.notConnected.rollNotSentPaid'));
  });

  it('makes a clicked trigger on a requested roll wait for the requesting run\'s commits before it builds its batch', async () => {
    const gates: Array<() => void> = [];
    const { bus, rolls, commit, c } = await requested([
      scoutRule([spendCharge, { type: 'requestRoll', trait: 'Agility', as: 'r' }, spendCharge]), afterRule('boost', 'Boost', [spendCharge])],
      sheet => { const apply = applyingCommit(sheet); return request => new Promise<boolean>(resolve => { gates.push(() => { void apply(request).then(resolve); }); }); });
    expect(rolls).toHaveLength(1);
    const message = postedMessage({ ref: rolls[0].ref });
    bus.deliverRoll(message);
    await settle();
    const [action] = await bus.rollActions!(message);
    const button = (action.element as unknown as FakeElement).buttons()[0];
    void button.click();
    await settle();
    // The prefix is in flight: the trigger waits, busy, and has built nothing.
    expect(button.disabled).toBe(true);
    expect(commit.mock.calls.map(call => call[0].runs[0].rule)).toEqual(['scout']);
    gates.shift()!();
    await settle();
    expect(commit.mock.calls.map(call => call[0].runs[0].rule)).toEqual(['scout', 'scout']);
    gates.shift()!();
    await settle();
    expect(commit.mock.calls.map(call => call[0].runs[0].rule)).toEqual(['scout', 'scout', 'boost']);
    expect(commit.mock.calls[2][0].runs[0].before.sources[c.features[0].instanceId!].resources).toEqual({ charge: 1 });
    gates.shift()!();
    await settle();
    expect(c.automationState!.sources[c.features[0].instanceId!].resources).toEqual({ charge: 0 });
  });
});

describe('gated requested rolls, trigger order and group room', () => {
  it('rejects requestRoll outside action rules, so roll options and after-roll triggers never post an unpaid roll', () => {
    for (const trigger of [{ type: 'roll', phase: 'before', on: 'action', activation: 'optional' },
      { type: 'roll', phase: 'after', on: 'action', activation: 'optional' }]) {
      const c = emptyCharacter('Hero');
      c.mancer = { done: true };
      c.features = [{ source: 'Class', name: 'Drills', text: '', automation: { rules: [{ id: 'ask', label: 'Ask', trigger,
        steps: [{ type: 'requestRoll', trait: 'Agility', as: 'r' }] }] } as unknown as Automation }];
      syncAutomationState(c);
      const { sources, problems } = sheetSources(c);
      expect(sources).toEqual([]);
      expect(problems.map(problem => problem.message).join(' ')).toContain('requestRoll can only run in an action rule');
    }
  });

  it('commits the requesting run\'s rest before the roll\'s automatic triggers, so neither batch is stale', async () => {
    const { body } = installFakeDom();
    const scout: Rule = { id: 'scout', label: 'Scout', trigger: { type: 'action' }, steps: [spendCharge,
      { type: 'requestRoll', trait: 'Agility', as: 'r' }, spendCharge] };
    const auto: Rule = { id: 'auto', label: 'Auto', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'automatic' },
      steps: [spendCharge] };
    const c = customSheet([chargePool, scout, auto]);
    const commit = applyingCommit(c);
    const bus = new SheetBus();
    const sheet = render(c, { bus, onCommit: commit });
    await settle();
    void actionButton(sheet.root, 'Scout', costPart(1, 'Charge'))!.click();
    await settle();
    await body.querySelector('dialog.dh-roll-dialog')!.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    const message = postedMessage({ ref: sheet.rolls[0].ref });
    // The host delivers the roll to the bus's watchers and to the posted-roll hook at the same time.
    bus.deliverRoll(message);
    bus.rollPosted?.(message);
    await settle();
    const spends = commit.mock.calls.map(call => [call[0].runs[0].rule, ...call[0].runs[0].result.operations
      .filter(op => op.type === 'spend').map(op => `${op.before}->${op.after}`)]);
    expect(spends).toEqual([['scout', '3->2'], ['scout', '2->1'], ['auto', '1->0']]);
    expect(c.automationState!.sources[c.features[0].instanceId!].resources).toEqual({ charge: 0 });
  });

  it('holds the roll\'s automatic triggers until the requesting run\'s slow commits settle, though the roll is already sent', async () => {
    const { body } = installFakeDom();
    const scout: Rule = { id: 'scout', label: 'Scout', trigger: { type: 'action' }, steps: [spendCharge,
      { type: 'requestRoll', trait: 'Agility', as: 'r' }, spendCharge] };
    const auto: Rule = { id: 'auto', label: 'Auto', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'automatic' },
      steps: [spendCharge] };
    const c = customSheet([chargePool, scout, auto]);
    const apply = applyingCommit(c);
    const gates: Array<() => void> = [];
    // Every commit waits until the test releases it, like a slow host.
    const commit = vi.fn((request: CommitRequest) => new Promise<boolean>(resolve => { gates.push(() => { void apply(request).then(resolve); }); }));
    const bus = new SheetBus();
    const sheet = render(c, { bus, onCommit: commit });
    await settle();
    void actionButton(sheet.root, 'Scout', costPart(1, 'Charge'))!.click();
    await settle();
    await body.querySelector('dialog.dh-roll-dialog')!.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(sheet.rolls).toHaveLength(1);
    expect(commit).toHaveBeenCalledOnce();
    const message = postedMessage({ ref: sheet.rolls[0].ref });
    bus.deliverRoll(message);
    bus.rollPosted?.(message);
    await settle();
    // The prefix is still in flight: neither the rest nor the automatic trigger has committed.
    expect(commit.mock.calls.map(call => call[0].runs[0].rule)).toEqual(['scout']);
    gates.shift()!();
    await settle();
    expect(commit.mock.calls.map(call => call[0].runs[0].rule)).toEqual(['scout', 'scout']);
    gates.shift()!();
    await settle();
    expect(commit.mock.calls.map(call => call[0].runs[0].rule)).toEqual(['scout', 'scout', 'auto']);
    expect(commit.mock.calls[2][0].runs[0].before.sources[c.features[0].instanceId!].resources).toEqual({ charge: 1 });
    gates.shift()!();
    await settle();
    expect(c.automationState!.sources[c.features[0].instanceId!].resources).toEqual({ charge: 0 });
  });

  it('uses the runtime\'s group room for a shared pool: a pool shared twice counted once', async () => {
    installFakeDom();
    const pools: Rule = { id: 'pools', trigger: { type: 'passive' }, steps: [
      { type: 'resource', id: 'first', label: 'First', initial: 1, max: 6, group: 'Charges', groupMax: 5, pool: 'first' } as Step,
      { type: 'resource', id: 'second', label: 'Second', initial: 1, group: 'Charges', pool: 'second' } as Step] };
    const c = customSheet([pools], sheet => {
      sheet.heritage = [{ source: 'Ancestry', name: 'Kin', text: '', automation: { rules: [{ id: 'kin', trigger: { type: 'passive' }, steps: [
        { type: 'resource', id: 'second', label: 'Second', initial: 1, group: 'Charges', pool: 'second' }] }] } as unknown as Automation }];
    });
    const v2 = render(c, { onCommit: applyingCommit(c) });
    await settle();
    const header = v2.root.querySelector('.v2-header-resources')!;
    // 5 - Second (1, shared by two sources but one value).
    const input = header.querySelectorAll('input').find(item => item.ariaLabel === 'First')!;
    expect(input.max).toBe('4');
  });
});

describe('posted-roll changes and shared pools through the host batch', () => {
  const ok = () => new Response(JSON.stringify({ ok: true }), { status: 200 });
  const stale = () => new Response(JSON.stringify({ error: 'The roll changed in chat. Reopen the action and try again.' }), { status: 409 });
  const afterRule = (id: string, label: string, steps: Step[], activation = 'optional'): Rule =>
    ({ id, label, trigger: { type: 'roll', phase: 'after', on: 'action', activation }, steps } as Rule);
  function hosted(replies: Array<() => Response>) {
    const transport = vi.fn(async (_url: string, _init?: RequestInit) => replies.shift()!());
    const notify = vi.fn();
    return { transport, notify, commit: hostCommit({ actors: () => ({ self: 'hero' }), notify, transport }),
      batches: () => transport.mock.calls.map(call => JSON.parse(String(call[1]!.body)) as AutomationBatch) };
  }

  it('sends an after-roll trigger\'s change of the posted roll with the roll reference, its report and a request ID', async () => {
    for (const reply of [ok, stale]) {
      installFakeDom();
      const c = customSheet([chargePool, afterRule('boost', 'Boost', [spendCharge, { type: 'rollModifier', value: 2 }])]);
      const host = hosted([reply]);
      const bus = new SheetBus();
      const sheet = render(c, { bus, onCommit: host.commit, commitPostsReports: true });
      await settle();
      const message = postedMessage();
      const [action] = await bus.rollActions!(message);
      await (action.element as unknown as FakeElement).buttons()[0].click();
      await settle();
      const [batch] = host.batches();
      expect(batch.roll).toEqual({ id: message.id, ts: message.ts, rolls: [8, 4], total: 14 });
      expect(batch.operations.map(op => op.type)).toEqual(['spend', 'rollModifier']);
      expect(batch.reports).toHaveLength(1);
      expect(batch.requestId).toMatch(/^[A-Za-z0-9_-]{8,128}$/);
      expect(batch.runs).toBeUndefined();
      expect(sheet.logs).toEqual([]);
      if (reply === stale) expect(host.notify.mock.calls[0][0]).toMatch(/roll changed in chat/);
      if (reply === stale) expect(host.notify.mock.calls[0][0]).toContain(sharedText('commit.nothingApplied'));
    }
  });

  it('commits two automatic triggers changing the same roll as one batch, with one run per rule', async () => {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, afterRule('autoBoost', 'Auto boost', [spendCharge, { type: 'rollModifier', value: 1 }], 'automatic')]);
    c.features.push({ source: 'Class', name: 'Ward', text: '', automation: withTexts({ rules: [
      afterRule('autoSwap', 'Auto swap', [{ type: 'dualityDice', operation: 'swap' }], 'automatic')] }, 'Ward', 'Class') as unknown as Automation });
    expect(syncAutomationState(c)).toBeUndefined();
    const host = hosted([ok]);
    const bus = new SheetBus();
    const sheet = render(c, { bus, onCommit: host.commit, commitPostsReports: true });
    await settle();
    await sheet.root.querySelector('div.trait')!.click();
    await settle();
    await body.querySelector('dialog.dh-roll-dialog')!.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    bus.deliverRoll(postedMessage({ ref: sheet.rolls[0].ref }));
    await settle();
    expect(host.transport).toHaveBeenCalledOnce();
    const [batch] = host.batches();
    expect(batch.roll).toMatchObject({ rolls: [8, 4], total: 14 });
    expect(batch.operations.map(op => op.type)).toEqual(['spend', 'rollModifier', 'dualityDice']);
    expect(batch.runs).toEqual([
      { source: c.features[0].instanceId, rule: 'autoBoost', operations: 2, label: 'Auto boost' },
      { source: c.features[1].instanceId, rule: 'autoSwap', operations: 1, label: 'Auto swap' }]);
    expect(batch.reports).toHaveLength(2);
  });

  it('pays a shared-pool cost in the prefix and continues the rest from the paid pool value', async () => {
    const { body } = installFakeDom();
    const pool: Rule = { id: 'pool', trigger: { type: 'passive' },
      steps: [{ type: 'resource', id: 'favor', label: 'Favor', initial: 3, max: 5, pool: 'favor' } as Step] };
    const spendFavor: Step = { type: 'spend', resource: { resource: 'favor' }, amount: 1 };
    const scout: Rule = { id: 'scout', label: 'Scout', trigger: { type: 'action' }, steps: [spendFavor,
      { type: 'requestRoll', trait: 'Agility', as: 'r' }, spendFavor] };
    const c = customSheet([pool, scout]);
    const host = hosted([ok, ok]);
    const bus = new SheetBus();
    const sheet = render(c, { bus, onCommit: host.commit, commitPostsReports: true });
    await settle();
    void actionButton(sheet.root, 'Scout', costPart(1, 'Favor'))!.click();
    await settle();
    await body.querySelector('dialog.dh-roll-dialog')!.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    bus.deliverRoll(postedMessage({ ref: sheet.rolls[0].ref }));
    await settle();
    const [prefix, rest] = host.batches();
    const favor = (batch: AutomationBatch) => batch.operations.filter(op => op.type === 'spend')
      .map(op => [(op.resource as { resource: { pool?: string } }).resource.pool, op.before, op.after]);
    expect(favor(prefix)).toEqual([['favor', 3, 2]]);
    expect(favor(rest)).toEqual([['favor', 2, 1]]);
    expect(rest.operations.map(op => op.type)).toEqual(['requestRoll', 'spend']);
  });
  it('sets a shared pool by hand through the host batch', async () => {
    installFakeDom();
    const pool: Rule = { id: 'pool', trigger: { type: 'passive' },
      steps: [{ type: 'resource', id: 'favor', label: 'Favor', initial: 3, max: 5, pool: 'favor' } as Step] };
    const c = customSheet([pool]);
    const host = hosted([ok]);
    const sheet = render(c, { onCommit: host.commit, commitPostsReports: true });
    await settle();
    const input = sheet.root.querySelector('.v2-header-resources')!.querySelectorAll('input').find(item => item.ariaLabel === 'Favor')!;
    input.value = '5';
    await input.dispatch('change');
    await settle();
    const [batch] = host.batches();
    expect(batch.operations).toEqual([expect.objectContaining({ type: 'change', operation: 'set', before: 3, after: 5,
      resource: { resource: { actor: 'hero', pool: 'favor' } } })]);
    expect(batch.reports).toEqual([]);
  });
});

describe('v2 chat action buttons show their source on hover', () => {
  it('previews the source feature on an after-roll v2 trigger button', async () => {
    installFakeDom();
    const afterAction: Rule = { id: 'wind', label: 'Second Wind', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional' },
      steps: [{ type: 'report', text: 'Caught a breath.' }] };
    const c = customSheet([afterAction]);
    c.features[0].text = 'Drills text: catch your breath.';
    const bus = new SheetBus();
    renderSheetView({ character: c, bus, onRoll: () => true, onCommit: applyingCommit(c) });
    await settle();
    const actions = await bus.rollActions!(postedMessage({ source: 'trait:Agility,action,feat:Drills' }));
    expect(actions).toHaveLength(1);
    const element = actions[0].element as unknown as FakeElement;
    const anchor = element.querySelectorAll('div').find(node => node.className.includes('action-source-anchor'))!;
    const preview = anchor.querySelectorAll('div').find(node => node.className.includes('roll-source-preview'))!;
    expect(anchor.buttons()[0].text()).toContain('Second Wind');
    expect(preview.text()).toContain('Drills');
    expect(preview.text()).toContain('catch your breath');
  });
});

describe('v2 posted action reports carry their source for the chat hover', () => {
  it('posts a v2 action report with the source text and shows it on hover in chat', async () => {
    installFakeDom();
    const wind: Rule = { id: 'wind', label: 'Second Wind', trigger: { type: 'action' }, steps: [{ type: 'report', text: 'Caught a breath.' }] };
    const c = customSheet([wind]);
    c.features[0].name = 'Second Wind';
    c.features[0].text = 'Once per rest, catch your breath.';
    expect(syncAutomationState(c)).toBeUndefined();
    const commit = applyingCommit(c);
    const { root } = render(c, { onCommit: commit });
    await settle();
    await root.querySelectorAll('button').find(button => button.text().includes('Second Wind'))!.click();
    await settle();
    const report = commit.mock.calls[0][0].reports![0];
    expect(report.rollSource).toMatchObject({ name: 'Second Wind', text: 'Once per rest, catch your breath.' });
    const message = { id: 1, ts: 1, fromId: 'me', from: 'Hero', type: 'chat' as const,
      text: ['ACTION USED', report.title, 'Hero', '- Caught a breath.'].join('\n'), rollSource: report.rollSource };
    const card = renderLogEntry({ kind: 'chat', m: message } as never, 'me') as unknown as FakeElement;
    const preview = card.querySelectorAll('div').find(node => node.className.includes('roll-source-preview'))!;
    expect(preview.text()).toContain('catch your breath');
  });
});
