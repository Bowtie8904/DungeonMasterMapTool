import { afterEach, describe, expect, it, vi } from 'vitest';
import { syncAutomationState } from '../automation-state';
import { emptyCharacter, type Feature } from '../data';
import { sheetContext, sheetSources } from './dispatch';
import { COMMIT_UNAVAILABLE, dialogInteractions, ROLL_REQUEST_UNAVAILABLE, unavailableCommit } from './interactions';
import { CANCELLED } from '../../automation/runtime';
import type { Automation } from '../../automation/schema';
import { withTexts } from '../../test-support/automation-texts';
import { runAndCommit, type CommitRequest } from './surfaces';
import { type FakeElement, installFakeDom, openDialog, settle } from '../../test-support/fake-dom';
import { sharedJoin, sharedText } from '../text-catalog';
import { chosenLabels, findChoice, optionLabels, pickChoice } from '../../test-support/choice';
import { trackCountText } from '../texts';

/** The report line of the Rally cost: 1 Hope and `charge` Charge. */
const spent = (charge: number) => sharedText('report.spent', { cost: [trackCountText('hope', 1), sharedText('cost.part', { amount: charge, resource: 'Charge' })].join(sharedJoin('cost.join')) });

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

async function answer(body: FakeElement, title: string, act: (dialog: FakeElement) => unknown, button = sharedText('dialog.continue')): Promise<void> {
  await settle();
  const dialog = openDialog(body, title);
  if (!dialog) throw new Error(`No open "${title}" dialog`);
  await act(dialog);
  await dialog.buttons(button)[0].click();
}

describe('dialog interactions', () => {
  it('answers choices, targets, entities and amounts from themed dialogs', async () => {
    const { body } = installFakeDom();
    const ui = dialogInteractions({ title: 'Rally' });
    const choice = ui.choose!({ prompt: 'Pick a boon', options: [{ id: 'a', label: 'Ash' }, { id: 'b', label: 'Birch' }], min: 1, max: 1 });
    await answer(body, 'Rally', async dialog => {
      const picker = findChoice(dialog, 'Pick a boon')!;
      expect([optionLabels(picker), chosenLabels(picker)]).toEqual([['Ash', 'Birch'], ['Ash']]);
      await pickChoice(picker, 'Birch');
    });
    expect(await choice).toEqual(['b']);

    const targets = ui.selectTargets!({ prompt: 'Who?', candidates: [{ id: 'p1', name: 'Ava' }, { id: 'p2', name: 'Bo' }], min: 0, max: 2 });
    await answer(body, 'Rally', async dialog => {
      const picker = findChoice(dialog, 'Who?')!;
      expect([optionLabels(picker), chosenLabels(picker)]).toEqual([['Ava', 'Bo'], []]);
      await pickChoice(picker, 'Ava');
      await pickChoice(picker, 'Bo');
    });
    expect(await targets).toEqual(['p1', 'p2']);

    const entities = ui.selectEntities!({ prompt: 'Which?', candidates: [{ id: 'e1', kind: 'token', name: 'Wisp' }], min: 1, max: 1 });
    // An entity row shows its initial and name only; a single answer starts on the first candidate.
    await answer(body, 'Rally', dialog => expect(findChoice(dialog, 'Which?')!.querySelector('.choice-person')!.text()).toBe('WWisp'));
    expect(await entities).toEqual(['e1']);

    const amount = ui.requestAmount!({ prompt: 'How much?', min: 0, max: 4 });
    await answer(body, 'Rally', async dialog => {
      const input = dialog.querySelector('input')!;
      input.value = '4';
      await input.dispatch('change');
    });
    expect(await amount).toBe(4);
  });

  it('returns CANCELLED for every cancelled prompt', async () => {
    const { body } = installFakeDom();
    const ui = dialogInteractions({ title: 'Rally' });
    const prompts = [
      () => ui.choose!({ prompt: 'Pick', options: [{ id: 'a', label: 'Ash' }], min: 1, max: 1 }),
      () => ui.selectTargets!({ prompt: 'Who?', candidates: [{ id: 'p1', name: 'Ava' }], min: 1, max: 1 }),
      () => ui.selectEntities!({ prompt: 'Which?', candidates: [], min: 1, max: 1 }),
      () => ui.requestAmount!({ prompt: 'How much?', min: 1, max: 2 }),
    ];
    for (const prompt of prompts) {
      const pending = prompt();
      await answer(body, 'Rally', () => {}, sharedText('dialog.cancel'));
      expect(await pending).toBe(CANCELLED);
    }
  });

  it('shows an in-app notice for requested rolls until a roll provider is connected, and passes rolls through otherwise', async () => {
    const { body } = installFakeDom();
    const pending = dialogInteractions({ title: 'Rally' }).requestRoll!({ trait: 'agility', attack: false, reaction: true });
    await settle();
    const notice = openDialog(body, 'Rally')!;
    expect([notice.className, notice.querySelector('p')!.text()]).toEqual(['modal app-message-dialog', ROLL_REQUEST_UNAVAILABLE]);
    await notice.buttons('OK')[0].click();
    expect(await pending).toBe(CANCELLED);

    const performRoll = vi.fn(async () => ({ total: 12 }));
    const rollSource = { name: 'Banner', text: '', source: 'feature' };
    const ui = dialogInteractions({ title: 'Rally', rollSource, performRoll });
    const request = { trait: 'agility', attack: false, reaction: true, difficulty: 10 };
    expect(await ui.requestRoll!(request)).toEqual({ total: 12 });
    expect(performRoll).toHaveBeenCalledWith(request, 'Rally', rollSource, undefined);
    performRoll.mockResolvedValueOnce(undefined as never);
    expect(await ui.requestRoll!(request)).toBe(CANCELLED);
    await dialogInteractions({ title: 'Rally', rollTitle: 'Rally Roll', rollSource, performRoll }).requestRoll!(request);
    expect(performRoll).toHaveBeenLastCalledWith(request, 'Rally Roll', rollSource, undefined);
  });
});

// With the required texts, as "Banner" shows them with the labels these runs pass (no origin).
const workflow: Automation = withTexts({ rules: [
  { id: 'setup', trigger: { type: 'passive' }, steps: [{ type: 'resource', id: 'charge', label: 'Charge', initial: 3, max: 5 }] },
  { id: 'rally', label: 'Rally', trigger: { type: 'action' }, steps: [
    { type: 'spend', resource: { track: 'hope' }, amount: 1 },
    { type: 'choose', prompt: 'Pick a boon', options: [{ id: 'swift', label: 'Swift' }, { id: 'sure', label: 'Sure' }], min: 1, max: 1, as: 'boon' },
    { type: 'requestAmount', prompt: 'Charge to spend', min: 1, max: { expr: 'resources.charge' }, maxLimit: 5, as: 'amount' },
    { type: 'spend', resource: { resource: 'charge' }, amount: { expr: 'results.amount' } },
    { type: 'selectTargets', prompt: 'Who joins?', from: 'allActors', includeSelf: true, min: 1, max: 1, as: 'targets' },
    { type: 'report', text: 'Rallied with {amount} charge.', values: { amount: { expr: 'results.amount' } } },
  ] },
] }, 'Banner');

function setup() {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.features = [{ source: 'Class', name: 'Banner', text: '', automation: workflow } satisfies Feature];
  expect(syncAutomationState(c)).toBeUndefined();
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return { c, sources, source: sources[0], rule: workflow.rules[1] };
}

describe('runtime prompts through dialogs', () => {
  it('drives a configured workflow and hands the staged result to the injected commit', async () => {
    const { body } = installFakeDom();
    const { c, sources, source, rule } = setup();
    const before = structuredClone(c);
    const ctx = sheetContext(c, { sources, interactions: dialogInteractions({ title: 'Rally' }) });
    const commit = vi.fn(async (_request: CommitRequest) => true);
    const outcome = runAndCommit(ctx, sources, source, rule, { actor: c.name }, commit);
    await answer(body, 'Rally', async dialog => {
      expect(dialog.querySelector('.choice-caption')!.text()).toBe('Pick a boon');
      await pickChoice(findChoice(dialog, 'Pick a boon')!, 'Sure');
    });
    await answer(body, 'Rally', async dialog => {
      const input = dialog.querySelector('input')!;
      expect([input.min, input.max]).toEqual(['1', '3']);
      input.value = '2';
      await input.dispatch('change');
    });
    await answer(body, 'Rally', dialog => expect(dialog.querySelectorAll('.choice-person b').map(label => label.text())).toEqual(['Hero']));
    const done = await outcome;
    expect(done.status).toBe('applied');
    const request = commit.mock.calls[0][0];
    expect([request.actor, request.label, request.runs.length]).toEqual(['self', 'Rally', 1]);
    const [run] = request.runs;
    expect([run.rule, run.source.key, run.folded]).toEqual(['rally', source.key, []]);
    expect(run.result.results).toMatchObject({ boon: ['sure'], amount: 2, targets: [{ actor: 'self' }] });
    expect(run.result.state.sources[source.key].resources).toEqual({ charge: 1 });
    expect(run.result.state.actors.self.tracks.hope.current).toBe(1);
    expect(run.report).toEqual({ title: 'Banner - Rally', lines: [spent(2), 'Rallied with 2 charge.'] });
    expect(c).toEqual(before);
  });

  it('stages nothing when a prompt is cancelled', async () => {
    const { body } = installFakeDom();
    const { c, sources, source, rule } = setup();
    const commit = vi.fn(async () => true);
    const outcome = runAndCommit(sheetContext(c, { sources, interactions: dialogInteractions({ title: 'Rally' }) }),
      sources, source, rule, { actor: c.name }, commit);
    await answer(body, 'Rally', () => {}, sharedText('dialog.cancel'));
    expect(await outcome).toEqual({ status: 'cancelled' });
    expect(commit).not.toHaveBeenCalled();
  });

  it('by default shows the staged report with a not-yet-available message and reports nothing applied', async () => {
    const { body } = installFakeDom();
    const { c, sources, source, rule } = setup();
    const before = structuredClone(c);
    const interactions = { choose: () => ['swift'], requestAmount: () => 1, selectTargets: () => ['self'] };
    const outcome = runAndCommit(sheetContext(c, { sources, interactions }), sources, source, rule, { actor: c.name }, unavailableCommit);
    await settle();
    const notice = openDialog(body, 'Rally')!;
    expect(notice.querySelector('h3')!.text()).toBe('Rally');
    expect(notice.querySelectorAll('p').map(p => p.text())).toEqual([COMMIT_UNAVAILABLE, 'Banner - Rally']);
    expect(notice.querySelectorAll('li').map(li => li.text())).toEqual([spent(1), 'Rallied with 1 charge.']);
    expect(notice.buttons().map(button => button.text())).toEqual(['OK']);
    await notice.buttons('OK')[0].click();
    expect((await outcome).status).toBe('notApplied');
    expect(c).toEqual(before);
  });
});
