import { readFileSync } from 'node:fs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AUTOMATION_STATE_VERSION, syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import type { Automation } from './engine';
import { renderSheetView, SheetBus, type RollRequest, type SheetViewOptions } from './view';
import { postedRoll, type SentSheetRoll } from './v2-sheet';
import { COMMIT_UNAVAILABLE } from '../automation-v2/interactions';
import type { Rule, Step } from '../automation-v2/schema';
import { FOLDED_OPERATIONS, type V2CommitRequest } from '../automation-v2/surfaces';
import { FakeElement, installFakeDom, openDialog, settle } from '../automation-v2/test-dom';
import { RESOURCE_READ_ONLY } from '../automation-v2/widgets';
import type { RollMessage, RollSource } from '../protocol';

// One configured feature from the reviewed conversion fixture, rendered by the generic v2 surfaces and by the
// v1 sheet code, must look and behave the same. The v2 path has no feature-specific view code.

type Version = 'v1' | 'v2';
const fixture = (name: string) => JSON.parse(readFileSync(
  new URL(`../../../src/test/resources/daggerheart/automation-v2/${name}.json`, import.meta.url), 'utf8')) as {
  entries: { id: string; features: { name: string; text: string; automation: unknown }[] }[] };
const resolve = (version: Version) => fixture(`${version}-core`).entries.find(entry => entry.id === 'trail-guide')!
  .features.find(feature => feature.name === 'Resolve')!;

function sheet(version: Version): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  const feature = resolve(version);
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

const resolveRow = (root: FakeElement) =>
  root.querySelectorAll('div.row.actions').find(row => row.buttons().some(button => button.text().startsWith('Mend')))!;

/** Structure, classes, text and control state; v2 resource inputs are additionally read-only. */
function shape(node: FakeElement | string): unknown {
  if (typeof node === 'string') return node;
  return { tag: node.tag, class: node.className, ...node.ariaLabel && { label: node.ariaLabel },
    ...node.tag === 'button' && { disabled: node.disabled, title: node.title },
    ...node.tag === 'input' && { type: node.type, value: node.value, checked: node.checked, disabled: node.disabled },
    ...node.children.some(child => typeof child !== 'string') ? { children: node.children.map(shape) } : { text: node.text() } };
}

/** Commit stub that applies staged source state, like a host commit would. */
function applyingCommit(c: CharacterSheet) {
  return vi.fn(async (request: V2CommitRequest) => {
    c.automationState = { version: AUTOMATION_STATE_VERSION, sources: structuredClone(request.runs.at(-1)!.result.state.sources) };
    // Shared pools (converted v1 resources, task N2) live in the sheet's resources map, as the host batch writes them.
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
    await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
    expect(root.querySelectorAll('button').some(button => button.text() === 'Spellcast roll')).toBe(false);
  });

  it('renders the converted Resolve row like its v1 row, without a feature-specific view', async () => {
    installFakeDom();
    const v1 = render(sheet('v1'));
    const v2 = render(sheet('v2'));
    await settle();
    const row = resolveRow(v2.root);
    expect(shape(row)).toEqual(shape(resolveRow(v1.root)));
    expect(row.buttons().map(button => button.text())).toEqual(['Mend (1 Hope)', 'Release resolve (1 Resolve)']);
    expect(row.all().find(node => node.ariaLabel === 'Resolve limited actions')!.text()).toBe('Release resolve (1 Resolve)1/1 per rest');
    const input = row.querySelector('input')!;
    expect([input.value, input.readOnly, input.title]).toEqual(['3', true, RESOURCE_READ_ONLY]);
  });

  it('uses Release with the v1 report, roll source, cost and limit once the injected commit applies it', async () => {
    installFakeDom();
    const v1Sheet = sheet('v1');
    const v1 = render(v1Sheet);
    await resolveRow(v1.root).buttons('Release resolve (1 Resolve)')[0].click();

    const c = sheet('v2');
    const commit = applyingCommit(c);
    const v2 = render(c, { onV2Commit: commit });
    await settle();
    await resolveRow(v2.root).buttons('Release resolve (1 Resolve)')[0].click();
    await settle();

    expect(commit).toHaveBeenCalledOnce();
    const request = commit.mock.calls[0][0];
    expect([request.runs.length, request.runs[0].rule, request.label, request.runs[0].report.lines]).toEqual([1, 'action-release', 'Release resolve',
      ['spent 1 Resolve', 'spent 2 Resolve', 'Released 6 points.']]);
    expect(v2.logs).toEqual(v1.logs);
    expect(v2.logs).toHaveLength(1);
    expect(v2.logs[0][0]).toContain('Released 6 points.');

    expect(v1Sheet.resources?.resolve).toBe(0);
    expect(shape(resolveRow(v2.root))).toEqual(shape(resolveRow(v1.root)));
    const release = resolveRow(v2.root).buttons('Release resolve (1 Resolve)')[0];
    expect([release.disabled, release.title]).toEqual([true, 'No uses left until a rest']);
    expect(resolveRow(v2.root).text()).toContain('0/1 per rest');
  });

  it('shows the staged result in an in-app notice and changes nothing while applying is unavailable', async () => {
    const { body } = installFakeDom();
    const c = sheet('v2');
    const { root, logs } = render(c);
    await settle();
    const before = structuredClone(c);
    void resolveRow(root).buttons('Release resolve (1 Resolve)')[0].click();
    await settle();
    const notice = openDialog(body, 'Release resolve')!;
    expect(notice.className).toBe('app-message-dialog');
    expect(notice.querySelector('p')!.text()).toBe(COMMIT_UNAVAILABLE);
    expect(notice.querySelectorAll('li').map(item => item.text())).toEqual(['spent 1 Resolve', 'spent 2 Resolve', 'Released 6 points.']);
    await notice.buttons('OK')[0].click();
    await settle();
    expect(logs).toEqual([]);
    expect(c).toEqual(before);
    expect(resolveRow(root).text()).toContain('1/1 per rest');
  });

  it('disables v2 controls on read-only sheets and never runs them', async () => {
    installFakeDom();
    const c = sheet('v2');
    const commit = vi.fn(async () => true);
    const { root } = render(c, { readOnly: () => true, onV2Commit: commit });
    await settle();
    const row = resolveRow(root);
    const controls = row.querySelectorAll('button, input');
    expect(controls).toHaveLength(3);
    expect(controls.every(control => control.disabled)).toBe(true);
    const release = row.buttons('Release resolve (1 Resolve)')[0];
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
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(item => item.text().includes('Guide Die'))!;
    return { dialog, row };
  }

  it('offers Guide Die like v1 and folds its staged modifier, cost and limit into the sent roll', async () => {
    const v1Dom = installFakeDom();
    const v1Sheet = sheet('v1');
    const v1 = render(v1Sheet);
    const v1Dialog = await openAgility(v1.root, v1Dom.body);
    const v1Row = shape(v1Dialog.row);
    await v1Dialog.row.querySelector('input')!.toggle(true);
    await v1Dialog.dialog.buttons('Roll to chat')[0].click();
    await settle();
    vi.unstubAllGlobals();

    const { body } = installFakeDom();
    const c = sheet('v2');
    const commit = applyingCommit(c);
    const v2 = render(c, { onV2Commit: commit });
    const { dialog, row } = await openAgility(v2.root, body);
    expect(shape(row)).toEqual(v1Row);
    expect(row.text()).toBe('Resolve - Guide Die (+1) +1d6 (1 Resolve)Only while guiding others. (2/2 left)');
    const input = row.querySelector('input')!;
    expect([input.checked, input.disabled]).toEqual([false, false]);
    await input.toggle(true);
    await dialog.buttons('Roll to chat')[0].click();
    await settle();

    expect(v1.rolls).toHaveLength(1);
    expect(v2.rolls).toHaveLength(1);
    const v1Part = v1.rolls[0].contributions!.find(part => part.label.includes('Guide Die'))!;
    const v2Part = v2.rolls[0].contributions!.find(part => part.label.includes('Guide Die'))!;
    expect(v2Part).toEqual(v1Part);
    expect(v2.rolls[0].expression.endsWith('+1+1d6')).toBe(true);
    expect(v2.rolls[0].label).toBe(v1.rolls[0].label);

    expect(commit).toHaveBeenCalledOnce();
    const request = commit.mock.calls[0][0];
    const key = c.features[0].instanceId!;
    expect(request.runs).toHaveLength(1);
    const [run] = request.runs;
    expect([run.rule, run.phase, request.label]).toEqual(['option-guide-die', 'before', 'Guide Die']);
    expect(run.result.operations.some(operation => operation.type === 'rollModifier')).toBe(false);
    expect(run.folded.some(operation => operation.type === 'rollModifier')).toBe(true);
    expect(run.event).toMatchObject({ roll: { kind: 'action', tags: expect.arrayContaining(['trait:Agility', 'action']) } });
    expect(run.result.state.pools?.resolve).toBe(v1Sheet.resources!.resolve);
    expect(run.result.state.sources[key].counters?.['option-guide-die']).toMatchObject({ used: 1 });
    expect(body.querySelector('div.dh-rolldlg-backdrop')).toBeNull();
  });

  it('does not send the roll while applying v2 results is unavailable, and says why', async () => {
    const { body } = installFakeDom();
    const c = sheet('v2');
    const v2 = render(c);
    const before = structuredClone(c);
    const { dialog, row } = await openAgility(v2.root, body);
    await row.querySelector('input')!.toggle(true);
    void dialog.buttons('Roll to chat')[0].click();
    await settle();
    const notice = openDialog(body, 'Guide Die')!;
    expect(notice.querySelector('p')!.text()).toBe(COMMIT_UNAVAILABLE);
    await notice.buttons('OK')[0].click();
    await settle();
    expect(v2.rolls).toEqual([]);
    expect(dialog.querySelector('[role="alert"]')!.text()).toBe('The roll was not sent because Guide Die was not applied.');
    expect(c).toEqual(before);
  });

  it('sends rolls without selected v2 options unchanged', async () => {
    const { body } = installFakeDom();
    const commit = vi.fn(async () => true);
    const v2 = render(sheet('v2'), { onV2Commit: commit });
    const { dialog } = await openAgility(v2.root, body);
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(v2.rolls).toHaveLength(1);
    expect(v2.rolls[0].contributions!.some(part => part.label.includes('Guide Die'))).toBe(false);
    expect(commit).not.toHaveBeenCalled();
  });
});

/** A sheet with one feature carrying the given v2 rules. */
function customSheet(rules: Rule[], setup: (c: CharacterSheet) => void = () => undefined): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  setup(c);
  c.features = [{ source: 'Class', name: 'Drills', text: 'Test feature.', automation: { rules } as unknown as Automation }];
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
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    const row = (text: string) => dialog.querySelectorAll('div.dh-roll-option-row').find(item => item.text().includes(text));
    return { dialog, row, roll: () => dialog.buttons('Roll to chat')[0].click() };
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
    const v2 = render(c, { onV2Commit: commit });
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
    const v2 = render(c, { onV2Commit: commit });
    const { dialog, row, roll } = await openAgility(v2.root, body);
    await dialog.buttons().find(button => button.text().startsWith('Disadvantage'))!.click();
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
    expect(parts.some(part => part.label === 'Disadvantage')).toBe(false);
    expect(parts.find(part => part.label === 'Disadvantage ignored')!.notes)
      .toEqual([{ label: 'Steady', impact: 'Disadvantage die not rolled' }]);
  });

  it('suggests advantage from v2 votes and rolls the folded advantage die size', async () => {
    const { body } = installFakeDom();
    const c = customSheet([beforeAction('rally', 'Rally', [{ type: 'dualityDice', operation: 'advantage' },
      { type: 'dualityDice', operation: 'advantageDie', size: 8 }])]);
    const v2 = render(c, { onV2Commit: vi.fn(async () => true) });
    const { dialog, row, roll } = await openAgility(v2.root, body);
    const advantage = () => dialog.buttons().find(button => button.text().startsWith('Advantage'))!;
    expect(advantage().classList.contains('on')).toBe(false);
    await row('Rally')!.querySelector('input')!.toggle(true);
    expect([advantage().classList.contains('on'), advantage().text()]).toEqual([true, 'Advantage (+d8)']);
    await row('Rally')!.querySelector('input')!.toggle(false);
    expect([advantage().classList.contains('on'), advantage().text()]).toEqual([false, 'Advantage (+d6)']);
    await row('Rally')!.querySelector('input')!.toggle(true);
    await roll();
    await settle();
    expect(v2.rolls[0].expression).toMatch(/^2d12\+1d8/);
  });

  describe.each([
    { operation: 'advantageDie', vote: 'advantage', label: 'Advantage', sign: '+' },
    { operation: 'disadvantageDie', vote: 'disadvantage', label: 'Disadvantage', sign: '-' },
  ] as const)('$label die overrides', ({ operation, vote, label, sign }) => {
    it.each([
      [undefined, 4, 4], [4, 4, 4], [6, 4, 6], [8, 4, 8], [4, 8, 8],
    ] as const)('uses explicit sizes (v1 %s, v2 %s => d%s), not the d6 fallback', async (legacy, size, expected) => {
      const { body } = installFakeDom();
      const c = customSheet([beforeAction('die', 'Small die', [
        { type: 'dualityDice', operation: vote }, { type: 'dualityDice', operation, size },
      ])]);
      if (legacy !== undefined) {
        if (operation === 'advantageDie') c.features.push({ source: 'Custom', name: 'Legacy die', text: '', automation: {
          rollOptions: [{ id: 'legacy', label: 'Legacy die', roll: 'action', required: true, advantageDie: legacy }],
        } });
        else c.effects.push({ id: 'legacy', name: 'Legacy die', kind: 'buff', until: 'scene', disadvantageDie: legacy });
      }
      const commit = vi.fn(async () => true);
      const v2 = render(c, { onV2Commit: commit });
      const { dialog, row, roll } = await openAgility(v2.root, body);
      const button = () => dialog.buttons().find(button => button.text().startsWith(`${label} (`))!;
      expect(button().text()).toBe(`${label} (${sign}d${legacy ?? 6})`);
      await row('Small die')!.querySelector('input')!.toggle(true);
      expect([button().text(), button().classList.contains('on')]).toEqual([`${label} (${sign}d${expected})`, true]);
      await row('Small die')!.querySelector('input')!.toggle(false);
      expect(button().text()).toBe(`${label} (${sign}d${legacy ?? 6})`);
      await row('Small die')!.querySelector('input')!.toggle(true);
      await roll();
      expect(v2.rolls[0].expression.startsWith(`2d12${sign}1d${expected}`)).toBe(true);
      expect(v2.rolls[0].contributions).toContainEqual({ label, expression: `${sign === '-' ? '-' : ''}1d${expected}` });
      expect(commit).not.toHaveBeenCalled();
    });
  });

  it.each(['declined', 'failed'])('re-stages after a %s commit and sends only once the commit applies', async status => {
    const { body } = installFakeDom();
    const c = sheet('v2');
    const applying = applyingCommit(c);
    const commit = vi.fn(async (request: V2CommitRequest) => {
      if (commit.mock.calls.length > 1) return applying(request);
      if (status === 'failed') throw new Error('Commit failed.');
      return false;
    });
    const v2 = render(c, { onV2Commit: commit });
    const { dialog, row, roll } = await openAgility(v2.root, body);
    const before = structuredClone(c);
    await row('Guide Die')!.querySelector('input')!.toggle(true);
    await roll();
    await settle();
    expect(v2.rolls).toEqual([]);
    expect(dialog.querySelector('[role="alert"]')!.text()).toBe(status === 'failed' ? 'Commit failed.'
      : 'The roll was not sent because Guide Die was not applied.');
    expect(c).toEqual(before);
    expect(dialog.buttons().filter(button => /^(Normal|Reaction) roll$/.test(button.text())).map(button => button.disabled)).toEqual([false, false]);
    await roll();
    await settle();
    expect(commit).toHaveBeenCalledTimes(2);
    expect(commit.mock.calls[1][0].runs[0].before).toEqual(commit.mock.calls[0][0].runs[0].before);
    expect(v2.rolls).toHaveLength(1);
  });

  it.each(['disconnected', 'rejected'])('never commits twice when sending is %s and is retried', async status => {
    const { body } = installFakeDom();
    const c = sheet('v2');
    const commit = applyingCommit(c);
    const rolls: RollRequest[] = [];
    let attempts = 0;
    const { root } = render(c, { onV2Commit: commit, onRoll: roll => {
      if (++attempts > 1) return rolls.push(roll) > 0;
      if (status === 'rejected') return Promise.reject(new Error('Send failed.'));
      return false;
    } });
    const { dialog, row, roll } = await openAgility(root, body);
    const input = row('Guide Die')!.querySelector('input')!;
    await input.toggle(true);
    await roll();
    await settle();
    expect([commit.mock.calls.length, rolls.length]).toEqual([1, 0]);
    expect(dialog.querySelector('[role="alert"]')!.text()).toBe(status === 'rejected' ? 'Send failed.'
      : 'Not connected. The roll was not sent. Automation v2 costs were already applied and are not paid again when you retry.');
    expect(input.disabled).toBe(true);
    expect(dialog.buttons().filter(button => /^(Normal|Reaction) roll$/.test(button.text())).map(button => button.disabled)).toEqual([true, true]);
    await roll();
    await settle();
    expect([commit.mock.calls.length, rolls.length]).toEqual([1, 1]);
    expect(rolls[0].contributions!.filter(part => part.label.includes('Guide Die'))).toHaveLength(1);
    expect(rolls[0].expression.endsWith('+1+1d6')).toBe(true);
  });

  it('locks roll mode throughout staging, commit and send, preserving the committed stage on retry', async () => {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, beforeAction('steady', 'Steady', [
      { type: 'requestAmount', prompt: 'How much?', min: 1, max: 1, as: 'amount' },
      spendCharge, { type: 'rollModifier', value: 2 },
    ])]);
    let finishCommit!: (apply: boolean) => void;
    const decision = new Promise<boolean>(resolve => { finishCommit = resolve; });
    const apply = applyingCommit(c);
    const commit = vi.fn(async (request: V2CommitRequest) => await decision && apply(request));
    let finishSend!: (sent: boolean) => void;
    const sent = new Promise<boolean>(resolve => { finishSend = resolve; });
    const send = vi.fn<(request: RollRequest) => boolean | Promise<boolean>>().mockReturnValueOnce(sent).mockReturnValueOnce(true);
    const { root } = render(c, { onV2Commit: commit, onRoll: send });
    const { dialog, row, roll } = await openAgility(root, body);
    const input = row('Steady')!.querySelector('input')!;
    const normal = dialog.buttons('Normal roll')[0];
    const reaction = dialog.buttons('Reaction roll')[0];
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
    expect(commit).not.toHaveBeenCalled();
    await assertLocked();
    await openDialog(body, 'Steady')!.buttons('Continue')[0].click();
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    expect(send).not.toHaveBeenCalled();
    await assertLocked();
    finishCommit(true);
    await settle();
    expect(send).toHaveBeenCalledOnce();
    await assertLocked();
    finishSend(false);
    await pending;
    await assertLocked();
    expect(input.disabled).toBe(true);
    expect(dialog.buttons('Roll to chat')[0].disabled).toBe(false);
    await roll();
    expect(commit).toHaveBeenCalledOnce();
    expect(send).toHaveBeenCalledTimes(2);
    for (const [request] of send.mock.calls) {
      expect(request.source?.split(',')).toContain('action');
      expect(request.source?.split(',')).not.toContain('reaction');
      expect(request.contributions!.filter(part => part.label.includes('Steady'))).toHaveLength(1);
    }
    expect(c.automationState!.sources[c.features[0].instanceId!].resources?.charge).toBe(2);
    expect(body.querySelector('div.dh-rolldlg-backdrop')).toBeNull();
  });

  it('waits for hidden automatic rules when rolled immediately after opening the dialog', async () => {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, beforeAction('auto', 'Automatic', [spendCharge, { type: 'rollModifier', value: 2 }], {
      trigger: { type: 'roll', phase: 'before', on: 'action', activation: 'automatic' }, presentation: { hidden: true },
    })]);
    const commit = applyingCommit(c);
    const { root, rolls } = render(c, { onV2Commit: commit });
    const opened = root.querySelector('div.trait')!.click();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    await dialog.buttons('Roll to chat')[0].click();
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
    const { root, rolls } = render(c, { onV2Commit: commit });
    const { dialog, row, roll } = await openAgility(root, body);
    const before = structuredClone(c);
    await row('First')!.querySelector('input')!.toggle(true);
    await row('Second')!.querySelector('input')!.toggle(true);
    expect(dialog.buttons('Roll to chat')[0].disabled).toBe(true);
    await roll();
    expect(commit).not.toHaveBeenCalled();
    expect(rolls).toEqual([]);
    expect(c).toEqual(before);
    expect(dialog.querySelector('[role="alert"]')!.text()).toContain('Not enough Charge');
    expect(dialog.buttons().filter(button => /^(Normal|Reaction) roll$/.test(button.text())).map(button => button.disabled)).toEqual([false, false]);
  });

  it('still rejects a cost that becomes unavailable after the option preview', async () => {
    const { body } = installFakeDom();
    const c = customSheet([chargePool, beforeAction('first', 'First', [{ ...spendCharge, amount: 2 }])],
      sheet => { sheet.resources = { charge: 3 }; });
    const commit = applyingCommit(c);
    const { root, rolls } = render(c, { onV2Commit: commit });
    const { dialog, row, roll } = await openAgility(root, body);
    await row('First')!.querySelector('input')!.toggle(true);
    expect(dialog.buttons('Roll to chat')[0].disabled).toBe(false);
    c.automationState!.sources[c.features[0].instanceId!].resources!.charge = 1;
    await roll();
    expect(dialog.querySelector('[role="alert"]')!.text()).toContain('Could not use First');
    expect(commit).not.toHaveBeenCalled();
    expect(rolls).toEqual([]);
    expect(c.automationState!.sources[c.features[0].instanceId!].resources!.charge).toBe(1);
  });

  it('adds passive v2 damage dice rules to weapon damage rolls, labelled with their source', async () => {
    const { body } = installFakeDom();
    const c = customSheet([{ id: 'brutal', trigger: { type: 'passive' }, steps: [{ type: 'damageRules', extraDice: 1, onesAs: 2, label: 'Brutal' }] }],
      sheet => { sheet.activeWeapons = [{ name: 'Sword', slot: 'Primary', trait: 'Agility', range: 'Melee', damage: 'd8', damageType: 'phys', hands: 1, tier: 1 }]; });
    const commit = vi.fn(async () => true);
    const v2 = render(c, { onV2Commit: commit, supportsWeaponAutomation: () => true });
    await v2.root.buttons('Equipment')[0].click();
    await v2.root.buttons('Damage')[0].click();
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    await dialog.buttons('Roll to chat')[0].click();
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
    const sheet = render(c, { bus, onV2Commit: commit, ...options });
    await settle();
    void sheet.root.querySelectorAll('button').find(button => button.text().startsWith('Scout'))!.click();
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    return { ...sheet, c, body, bus, commit, dialog };
  }

  it('opens the roll dialog titled by texts.roll and resolves with the roller\'s own posted roll', async () => {
    const { dialog, rolls, bus, commit, logs, c } = await start();
    expect(dialog.text()).toContain('Scout the ridge');
    expect(dialog.buttons().some(button => button.text().includes('Reaction roll'))).toBe(false);
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect([rolls[0].source!.split(',').sort(), rolls[0].difficulty, typeof rolls[0].ref]).toEqual([['action', 'feat:Drills', 'trait:Agility'], 12, 'string']);

    bus.deliverRoll(postedMessage({ ref: 'someone-else' }));
    await settle();
    expect(commit).not.toHaveBeenCalled();
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref, total: 15 }));
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    expect(commit.mock.calls[0][0].runs[0].report.lines).toEqual(['spent 1 Charge', 'Rolled 15 with hope.']);
    expect(c.automationState!.sources).toBeDefined();
    expect(logs.at(-1)![0]).toContain('Rolled 15 with hope.');
    expect(rolls[0].rollSource).toBeDefined();
  });

  it('cancels the run when the roll dialog is closed without rolling', async () => {
    const { dialog, rolls, commit, c } = await start();
    const before = structuredClone(c.automationState);
    await dialog.buttons('Cancel')[0].click();
    await settle();
    expect(rolls).toEqual([]);
    expect(commit).not.toHaveBeenCalled();
    expect(c.automationState).toEqual(before);
  });

  it('cancels the run when the connection closes before the roll arrives', async () => {
    const { dialog, rolls, bus, commit } = await start();
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    bus.deliverRoll(null);
    await settle();
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref }));
    await settle();
    expect(rolls).toHaveLength(1);
    expect(commit).not.toHaveBeenCalled();
  });

  it('locks the requested reaction setting in the roll dialog', async () => {
    const rule: Rule = { ...scout, steps: [spendCharge, { type: 'requestRoll', trait: 'Agility', reaction: true, as: 'r' },
      { type: 'report', text: 'Rolled {total}.', values: { total: { expr: 'results.r.total' } } }] };
    const { dialog, rolls } = await start(rule);
    expect(dialog.buttons().some(button => button.text().includes('Reaction roll'))).toBe(false);
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(rolls[0].source!.split(',')).toContain('reaction');
    expect(dialog.parentElement).toBeNull();
  });

  it('blocks state-changing roll options inside a requested roll without committing either batch', async () => {
    const option = beforeAction('pay', 'Pay option', [spendCharge]);
    const { dialog, rolls, commit } = await start(scout, [option]);
    const row = dialog.querySelectorAll('div.dh-roll-option-row').find(node => node.text().includes('Pay option'))!;
    await row.querySelector('input')!.toggle(true);
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(rolls).toEqual([]);
    expect(commit).not.toHaveBeenCalled();
    expect(dialog.querySelector('[role="alert"]')!.text()).toContain('State-changing roll options are blocked');
  });

  it('cancels and reports a requested roll that receives no matching post before timeout', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    const { dialog, rolls, bus, commit, body } = await start();
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    vi.advanceTimersByTime(30000);
    await settle();
    expect(commit).not.toHaveBeenCalled();
    expect(openDialog(body, 'Scout the ridge')?.text()).toContain('timeout');
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref }));
    await settle();
    expect(commit).not.toHaveBeenCalled();
  });

  it('closes and cancels when the host rejects the requested roll', async () => {
    const { dialog, body, commit } = await start(scout, [], { onRoll: () => false });
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(commit).not.toHaveBeenCalled();
    expect(dialog.parentElement).toBeNull();
    expect(openDialog(body, 'Scout the ridge')?.text()).toContain('rejected');
  });
});

describe('v2 after-roll triggers on chat cards', () => {
  const after = (id: string, label: string, steps: Step[], trigger: Record<string, unknown> = {}, extra: Partial<Rule> = {}): Rule =>
    ({ id, label, trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional', ...trigger }, steps, ...extra } as Rule);
  const report = (text: string): Step => ({ type: 'report', text });

  async function setup(rules: Rule[], override?: (request: V2CommitRequest) => Promise<boolean>,
    prepare: (c: CharacterSheet) => void = () => undefined) {
    const env = installFakeDom();
    const c = customSheet([chargePool, ...rules], prepare);
    const commit = vi.fn(override ?? applyingCommit(c));
    const bus = new SheetBus();
    const sheet = render(c, { bus, onV2Commit: commit });
    await settle();
    return { ...sheet, ...env, c, bus, commit };
  }

  it('offers only the optional triggers that react to the sheet\'s own roll, in their sections', async () => {
    const { bus } = await setup([
      after('spark', 'Spark', [spendCharge, report('Sparked.')], { section: 'result' }, { texts: { chatButton: 'Spark it' } }),
      after('push', 'Push', [report('Pushed.')], { section: 'other' }),
      after('ally', 'Ally help', [report('Helped.')], { audience: 'ally' }),
      after('anyone', 'Anyone', [report('Anyone.')], { audience: 'any' }),
      after('auto', 'Auto', [report('Auto.')], { activation: 'automatic' }),
    ]);
    const actions = await bus.v2RollActions!(postedMessage());
    expect(actions.map(action => [action.section, (action.element as unknown as FakeElement).buttons()[0].text()]))
      .toEqual([['result', 'Spark it (1 Charge)'], ['other', 'Push']]);
    expect(await bus.v2RollActions!(postedMessage({ deathMove: 'avoid' }))).toEqual([]);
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
    expect(await bus.v2RollActions!(postedMessage({ rolls: [8] }))).toEqual([]);
    expect(await bus.v2RollActions!(postedMessage({ total: Number.NaN }))).toEqual([]);
  });

  it('reuses an in-progress action element across repaint and leaves its failed status visible', async () => {
    let finish!: (applied: boolean) => void;
    const pending = new Promise<boolean>(resolve => { finish = resolve; });
    const commit = vi.fn(() => pending);
    const { bus } = await setup([after('slow', 'Slow action', [spendCharge])], commit);
    const message = postedMessage();
    const [first] = await bus.v2RollActions!(message);
    const wrapper = first.element as unknown as FakeElement;
    const claim = wrapper.buttons()[0];
    void claim.click();
    await settle();
    const [repainted] = await bus.v2RollActions!(message);
    expect(repainted.element).toBe(first.element);
    await claim.click();
    finish(false);
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    expect(wrapper.querySelector('[role="alert"]')!.text()).toContain('was not applied');
    expect(wrapper.buttons()[0].disabled).toBe(false);
  });

  it('applies a trigger through the commit once, then claims it for that roll', async () => {
    const { bus, commit, logs } = await setup([after('spark', 'Spark', [spendCharge, report('Sparked.')])]);
    const message = postedMessage();
    const [action] = await bus.v2RollActions!(message);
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
    expect(await bus.v2RollActions!(message)).toEqual([]);
    expect(await bus.v2RollActions!(postedMessage())).toHaveLength(1);
  });

  it('hands a change of the posted roll to the commit with the roll it changes, for the host to apply (G2a)', async () => {
    const { bus, commit } = await setup([after('boost', 'Boost', [spendCharge, { type: 'rollModifier', value: 2 }])]);
    const message = postedMessage();
    const [action] = await bus.v2RollActions!(message);
    await (action.element as unknown as FakeElement).buttons()[0].click();
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    const run = commit.mock.calls[0][0].runs[0];
    expect(run.result.operations.map(op => op.type)).toEqual(['spend', 'rollModifier']);
    expect(run.folded).toEqual([]);
    expect(run.roll).toEqual({ id: message.id, ts: message.ts, rolls: [8, 4], total: 14, dice: [0, 1] });
  });

  it('posts a repeat of the roll after its run was committed, as v1 sends a trigger reroll', async () => {
    const { bus, commit, rolls } = await setup([after('again', 'Again', [spendCharge, { type: 'dualityDice', operation: 'repeat', die: 'duality' }])]);
    const [action] = await bus.v2RollActions!(postedMessage());
    await (action.element as unknown as FakeElement).buttons()[0].click();
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    const run = commit.mock.calls[0][0].runs[0];
    expect([run.result.operations.map(op => op.type), run.folded.map(op => op.operation), run.roll]).toEqual([['spend'], ['repeat'], undefined]);
    expect(rolls.map(roll => [roll.label, roll.expression, roll.source])).toEqual([['Agility - Again', '1d12+1d12+2', 'trait:Agility,action,reroll']]);
  });

  it('runs automatic triggers once for the sheet\'s own sent roll and reports blocked changes', async () => {
    const { root, body, bus, commit, rolls, logs } = await setup([
      after('auto', 'Auto', [spendCharge, report('Auto spent.')], { activation: 'automatic' }),
      after('autoBoost', 'Auto boost', [{ type: 'rollModifier', value: 1 }], { activation: 'automatic' }),
    ]);
    expect((await bus.v2RollActions!(postedMessage())).length).toBe(0);
    bus.deliverRoll(postedMessage({ ref: 'not-from-this-sheet' }));
    await settle();
    expect(commit).not.toHaveBeenCalled();

    await root.querySelector('div.trait')!.click();
    await settle();
    await body.querySelector('div.dh-rolldlg-backdrop')!.buttons('Roll to chat')[0].click();
    await settle();
    const message = postedMessage({ ref: rolls[0].ref });
    bus.deliverRoll(message);
    await settle();
    bus.deliverRoll(message);
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    const runs = commit.mock.calls[0][0].runs;
    expect(runs.map(run => [run.rule, run.phase, run.roll?.total])).toEqual([['auto', 'after', undefined], ['autoBoost', 'after', 14]]);
    expect(logs.some(([text]) => text.includes('Auto spent.'))).toBe(true);
    expect(openDialog(body, 'Automatic roll triggers')).toBeUndefined();
  });

  it('runs hidden automatic triggers without a button, and does nothing when no automatic rule matches', async () => {
    const hiddenAuto = { ...after('hiddenAuto', 'Hidden auto', [spendCharge], { activation: 'automatic' }),
      presentation: { hidden: true } };
    const { bus, root, body, rolls, commit } = await setup([hiddenAuto]);
    expect(await bus.v2RollActions!(postedMessage())).toEqual([]);
    await root.querySelector('div.trait')!.click();
    await settle();
    await body.querySelector('div.dh-rolldlg-backdrop')!.buttons('Roll to chat')[0].click();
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
    await none.body.querySelector('div.dh-rolldlg-backdrop')!.buttons('Roll to chat')[0].click();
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
    await root.querySelectorAll('button').find(button => button.text() === 'Loot')!.click();
    const use = root.querySelectorAll('button').find(button => button.text() === 'Use');
    expect(use).toBeDefined();
    await use!.click();
    expect(rolls[0].ref).toBeDefined();
    bus.deliverRoll(postedMessage({ ref: rolls[0].ref, kind: 'plain', source: 'damage', rolls: [] }));
    await settle();
    expect(commit).toHaveBeenCalledOnce();
  });
});
