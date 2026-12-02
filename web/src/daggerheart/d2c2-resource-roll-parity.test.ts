// D2-c2: v1/v2 parity of `ActionDef.resourceRoll` and `ActionDef.hopeDice` on the real sheet and its amount dialog.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog, SEND_ROLL_PREEMPTED_BY } from '../automation-v2/convert-v1';
import { FakeElement, installFakeDom, openDialog, settle } from '../automation-v2/test-dom';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import type { Category } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { emptyCharacter } from './data';
import type { Automation } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Sheet = ReturnType<typeof emptyCharacter>;
type Host = 'item' | 'card';

const CATEGORY: Record<Host, Category> = { item: 'items', card: 'domain-cards' };

function converted(automation: Automation, category: Category): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'host', name: 'Host', automation }] }).entries[0].automation as unknown as Automation;
}

function character(automation: Automation, version: 1 | 2, host: Host = 'card'): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.stress.on = 2; c.hope.slots = 6; c.stress.slots = 6;
  const auto = version === 1 ? automation : converted(automation, CATEGORY[host]);
  if (host === 'item') c.inventory = [{ name: 'Ward', type: 'gear', qty: 1, automation: auto }];
  else c.loadout = [{ name: 'Ward', level: 1, domain: 'Splendor', type: 'Ability', recall: 0, text: '', automation: auto }];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function render(c: Sheet, send = true) {
  const rolls: RollRequest[] = [];
  const logs: Array<[string, unknown]> = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return send; },
    onLog: (text, source) => logs.push([text, source]), onV2Commit: commit }) as unknown as FakeElement;
  return { root, rolls, logs, commit };
}

/** Net Hope, Stress and used-up uses of a run: v1 mutates the sheet, v2 hands its operations to the host commit. */
function netChange(c: Sheet, before: number[], commit: ReturnType<typeof render>['commit'], version: 1 | 2): number[] {
  if (version === 1) return [c.hope.on - before[0], c.stress.on - before[1]];
  const net = [0, 0];
  for (const run of commit.mock.calls.flatMap(call => call[0].runs)) for (const op of run.result.operations) {
    const track = (op.resource as { resource?: { track?: string } } | undefined)?.resource?.track ?? (op.resource as { track?: string } | undefined)?.track;
    const index = ['hope', 'stress'].indexOf(track ?? '');
    if (index < 0 || typeof op.amount !== 'number') continue;
    // Marked Stress rises with a spend or mark and falls with a clear; Hope on hand rises with a gain and falls with a spend or clear.
    if (op.type === 'spend') net[index] += index === 0 ? -op.amount : op.amount;
    else if (op.type === 'change') net[index] += (index === 0 ? op.operation === 'gain' : op.operation !== 'clear') ? op.amount : -op.amount;
  }
  return net;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const action = (extra: Record<string, unknown>) => ({ actions: [{ id: 'go', label: 'Roar', ...extra }] }) as unknown as Automation;

interface Play {
  setup?: (c: Sheet) => void;
  host?: Host;
  amount?: string;
  cancel?: boolean;
  send?: boolean;
}

/** Plays the action once and records everything a player can observe. */
async function play(automation: Automation, version: 1 | 2, options: Play = {}) {
  const { body } = installFakeDom();
  const c = character(automation, version, options.host);
  options.setup?.(c);
  const before = [c.hope.on, c.stress.on];
  const ui = render(c, options.send ?? true);
  await settle();
  await ui.root.buttons(options.host === 'item' ? 'Loot' : 'Domain Cards')[0].click();
  await settle();
  const button = ui.root.buttons().find(candidate => candidate.text().startsWith('Roar'))!;
  const state = [button.text(), button.disabled, button.title];
  const transcript: Record<string, unknown> = { state };
  if (!button.disabled) {
    void button.click();
    await settle();
    const dialog = openDialog(body);
    if (dialog) {
      const input = dialog.querySelector('input')!;
      transcript.dialog = { className: dialog.className, text: dialog.text(), input: [input.type, input.ariaLabel, input.min, input.max, input.step, input.value],
        buttons: dialog.querySelectorAll('button').map(candidate => [candidate.text(), candidate.disabled]) };
      if (options.cancel) await dialog.buttons('Cancel')[0].click();
      else {
        input.value = options.amount ?? '1';
        const go = dialog.querySelectorAll('button').find(candidate => candidate.className.includes('primary'))!;
        await go.click();
        await settle();
        transcript.error = dialog.querySelector('div.error')?.text() || undefined;
        transcript.closedAfterSend = openDialog(body) === undefined;
      }
      await settle();
    }
  }
  transcript.rolls = ui.rolls.map(request => ({ label: request.label, source: request.source, expression: request.expression,
    rollSource: request.rollSource, kind: request.kind, contributions: request.contributions?.map(part => [part.label, part.expression, part.notes]) }));
  transcript.logs = ui.logs;
  transcript.net = netChange(c, before, ui.commit, version);
  return { transcript, c, ui };
}

async function same(automation: Automation, options: Play = {}) {
  const v1 = await play(automation, 1, options);
  const v2 = await play(automation, 2, options);
  expect(v2.transcript).toEqual(v1.transcript);
  return v1.transcript as { state: unknown[]; dialog?: { text: string; input: string[]; buttons: unknown[] }; error?: string; rolls: Array<{ label: string;
    source?: string; expression: string; contributions?: unknown[][] }>; logs: unknown[]; net: number[]; closedAfterSend?: boolean };
}

describe('D2-c2 resourceRoll and hopeDice sheet parity', () => {
  it.each([
    ['Hope, magic', { resourceRoll: { resource: 'hope', sides: 6, type: 'magic' } }, '2', 'damage,magicdamage,spelldamage', 'Roar damage', '2d6', [-2, 0]],
    ['Hope, physical', { resourceRoll: { resource: 'hope', sides: 8, type: 'physical' } }, '3', 'damage,physicaldamage', 'Roar damage', '3d8', [-3, 0]],
    ['Stress, bonus per die', { resourceRoll: { resource: 'stress', sides: 20, bonusPerDie: 2, type: 'magic' } }, '3', 'damage,magicdamage,spelldamage', 'Roar damage', '3d20+6', [0, 3]],
    ['Stress, no type', { resourceRoll: { resource: 'stress', sides: 12 } }, '2', 'card:Ward', 'Roar', '2d12', [0, 2]],
    ['Hope, no type', { resourceRoll: { resource: 'hope', sides: 6 } }, '4', 'card:Ward', 'Roar', '4d6', [-4, 0]],
    ['Hope dice, magic', { hopeDice: { sides: 6, type: 'magic' } }, '1', 'damage,magicdamage,spelldamage', 'Roar damage', '1d6', [-1, 0]],
    ['Hope dice, physical', { hopeDice: { sides: 10, type: 'physical' } }, '4', 'damage,physicaldamage', 'Roar damage', '4d10', [-4, 0]],
  ] as const)('sends and pays the same roll for %s', async (_name, spec, amount, source, label, expression, net) => {
    const transcript = await same(action({ ...spec }), { amount });
    expect(transcript.rolls).toHaveLength(1);
    expect(transcript.rolls[0]).toMatchObject({ source, label, expression });
    expect(transcript.net).toEqual(net);
    expect(transcript.logs).toEqual([]);
    expect(transcript.closedAfterSend).toBe(true);
  });

  it('renders the same amount dialog as v1 and names what was spent in the roll breakdown', async () => {
    const transcript = await same(action({ resourceRoll: { resource: 'hope', sides: 6, type: 'magic' } }), { amount: '2' });
    expect(transcript.dialog).toMatchObject({ text: 'RoarHope to spendCancelSpend Hope and roll', input: ['number', 'Hope to spend', '1', '4', '1', '1'] });
    expect(transcript.rolls[0].contributions).toEqual([['2 Hope', '2d6', undefined]]);
    const stress = await same(action({ resourceRoll: { resource: 'stress', sides: 6 } }), { amount: '1' });
    expect(stress.dialog).toMatchObject({ text: 'RoarStress to markCancelMark Stress and roll', input: ['number', 'Stress to mark', '1', '4', '1', '1'] });
    expect(stress.rolls[0].contributions).toEqual([['1 Stress', '1d6', undefined]]);
  });

  it('tags a magic roll from a domain card as spell damage and one from an item as plain magic damage, like v1', async () => {
    const card = await same(action({ resourceRoll: { resource: 'hope', sides: 6, type: 'magic' } }), { host: 'card', amount: '2' });
    expect(card.rolls[0].source).toBe('damage,magicdamage,spelldamage');
    const item = await same(action({ resourceRoll: { resource: 'hope', sides: 6, type: 'magic' } }), { host: 'item', amount: '2' });
    expect(item.rolls[0].source).toBe('damage,magicdamage');
    const plain = await same(action({ resourceRoll: { resource: 'hope', sides: 6 } }), { host: 'item', amount: '2' });
    expect(plain.rolls[0].source).toBe('item:Ward');
  });

  it.each([
    ['the whole pool', '4', [-4, 0]],
    ['one', '1', [-1, 0]],
  ])('spends %s of the resource', async (_name, amount, net) => {
    const transcript = await same(action({ resourceRoll: { resource: 'hope', sides: 6, type: 'magic' } }), { amount });
    expect(transcript.net).toEqual(net);
  });

  it.each(['0', '5', '1.5', ''])('rejects the amount "%s" without rolling or paying, like v1', async amount => {
    const transcript = await same(action({ resourceRoll: { resource: 'hope', sides: 6 } }), { amount });
    expect(transcript.rolls).toEqual([]);
    expect(transcript.net).toEqual([0, 0]);
    expect(transcript.error).toBe('Enter a whole number from 1 to 4.');
    expect(transcript.closedAfterSend).toBe(false);
  });

  it('cancels without rolling, paying or logging', async () => {
    const transcript = await same(action({ resourceRoll: { resource: 'hope', sides: 6 }, cost: { stress: 1 } }), { cancel: true });
    expect(transcript).toMatchObject({ rolls: [], logs: [], net: [0, 0] });
  });

  it('pays the chosen amount beside every other cost, and rejects a declared cost of the rolled resource', async () => {
    const transcript = await same(action({ resourceRoll: { resource: 'hope', sides: 6 }, cost: { stress: 1 } }), { amount: '3' });
    expect(transcript.net).toEqual([-3, 1]);
    expect(transcript.state[0]).toBe('Roar (1 Stress)');
    expect(() => converted(action({ resourceRoll: { resource: 'hope', sides: 6 }, cost: { hope: 1 } }), 'domain-cards')).toThrow(/remove the hope cost/);
    expect(() => converted(action({ resourceRoll: { resource: 'hope', sides: 6 }, costConditions: [{ markedHp: 1, cost: { hope: 2 } }] }), 'domain-cards'))
      .toThrow(/conditional hope cost/);
  });

  it('composes with limits, steps, a report and a table, and consumes the limit', async () => {
    for (const extra of [
      { uses: { max: 1, per: 'rest' } },
      { steps: [{ op: 'clear', resource: 'stress', amount: 1 }] },
      { report: { text: 'Remember the reflection.' } },
      { table: { dice: '1d2', outcomes: [{ min: 1, max: 2, text: 'Calm', steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }] } },
    ]) {
      const transcript = await same(action({ resourceRoll: { resource: 'hope', sides: 6, type: 'magic' }, ...extra }), { amount: '2' });
      expect(transcript.rolls).toHaveLength(1);
      expect(transcript.logs, JSON.stringify(extra)).toEqual([]);
    }
  });

  it('consumes the limit of the action once the roll was sent, and not when the dialog is cancelled', async () => {
    const auto = action({ resourceRoll: { resource: 'hope', sides: 6 }, uses: { max: 1, per: 'rest' } });
    const sent = await play(auto, 2, { amount: '1' });
    const operations = sent.ui.commit.mock.calls.flatMap(call => call[0].runs).flatMap(run => run.result.operations);
    expect(operations.filter(op => op.type === 'use')).toHaveLength(1);
    expect(Object.keys((await play(auto, 1, { amount: '1' })).c.usage)).toHaveLength(1);
    const cancelled = await play(auto, 2, { cancel: true });
    expect(cancelled.ui.commit).not.toHaveBeenCalled();
    expect(Object.keys((await play(auto, 1, { cancel: true })).c.usage)).toHaveLength(0);
  });

  it.each([
    { resource: 'hope', hope: 0, stress: 2 }, { resource: 'stress', hope: 4, stress: 6 },
  ] as const)('is blocked like v1 when no $resource is left', async ({ resource, hope, stress }) => {
    const transcript = await same(action({ resourceRoll: { resource, sides: 6 } }), { setup: c => { c.hope.on = hope; c.stress.on = stress; } });
    expect(transcript.state.slice(1)).toEqual([true, `Not enough ${resource}`]);
    expect(transcript.rolls).toEqual([]);
  });

  it('is blocked before the dialog when another cost cannot be paid, like v1', async () => {
    const transcript = await same(action({ resourceRoll: { resource: 'hope', sides: 6 }, cost: { stress: 3 } }), { setup: c => { c.stress.on = 5; } });
    expect(transcript.state[1]).toBe(true);
    expect(transcript.rolls).toEqual([]);
  });

  it('keeps the Hope dice button usable at zero Hope in v1, where v2 disables it with the reason (documented difference)', async () => {
    const auto = action({ hopeDice: { sides: 6, type: 'magic' } });
    const v1 = await play(auto, 1, { setup: c => { c.hope.on = 0; } });
    const v2 = await play(auto, 2, { setup: c => { c.hope.on = 0; } });
    // v1 opens a dialog whose confirming button is disabled; neither version can send or pay.
    expect((v1.transcript.state as unknown[]).slice(1)).toEqual([false, '']);
    expect((v1.transcript.dialog as { buttons: unknown[][] }).buttons).toEqual([['Cancel', false], ['Spend Hope and roll', true]]);
    expect((v2.transcript.state as unknown[]).slice(1)).toEqual([true, 'Not enough hope']);
    for (const run of [v1, v2]) expect(run.transcript).toMatchObject({ rolls: [], logs: [], net: [0, 0] });
  });

  it('posts before it pays, as v1 (F1b), and offers the same unpaid roll again when the post fails (documented difference from the open v1 dialog)', async () => {
    const auto = action({ resourceRoll: { resource: 'hope', sides: 6, type: 'magic' } });
    const v1 = await play(auto, 1, { amount: '2', send: false });
    expect(v1.transcript.error).toBe('Not connected. Nothing was spent.');
    expect(v1.transcript.closedAfterSend).toBe(false);
    // The roll is posted first; a commit the host then rejects leaves it in chat, unpaid (as v1 can).
    {
      const { body } = installFakeDom();
      const c = character(auto, 2);
      const rolls: RollRequest[] = [];
      const commit = vi.fn(async (request: V2CommitRequest) => { expect([rolls.length, request.rollSent]).toEqual([1, true]); return false; });
      const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
        onV2Commit: commit }) as unknown as FakeElement;
      await settle();
      await root.buttons('Domain Cards')[0].click();
      await settle();
      void root.buttons().find(candidate => candidate.text().startsWith('Roar'))!.click();
      await settle();
      const dialog = openDialog(body)!;
      dialog.querySelector('input')!.value = '2';
      await dialog.querySelectorAll('button').find(candidate => candidate.className.includes('primary'))!.click();
      await settle();
      expect(commit).toHaveBeenCalledOnce();
      expect(rolls.map(request => request.expression)).toEqual(['2d6']);
      expect(openDialog(body)).toBeUndefined();
    }
    for (const retry of [false, true]) {
      const { body } = installFakeDom();
      const c = character(auto, 2);
      let attempts = 0;
      const rolls: RollRequest[] = [];
      const commit = vi.fn(async (_request: V2CommitRequest) => true);
      const logs: string[] = [];
      const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return retry && ++attempts > 1; },
        onLog: text => logs.push(text), onV2Commit: commit }) as unknown as FakeElement;
      await settle();
      await root.buttons('Domain Cards')[0].click();
      await settle();
      void root.buttons().find(candidate => candidate.text().startsWith('Roar'))!.click();
      await settle();
      const dialog = openDialog(body)!;
      dialog.querySelector('input')!.value = '2';
      await dialog.querySelectorAll('button').find(candidate => candidate.className.includes('primary'))!.click();
      await settle();
      const notice = openDialog(body)!;
      // Nothing is committed before the post, so the retry prompt says nothing was spent; the cost commits once a post went out.
      expect(notice.text()).toContain('Not connected. Nothing was spent.');
      expect(commit).not.toHaveBeenCalled();
      await notice.buttons(retry ? 'Try again' : 'Cancel')[0].click();
      await settle();
      expect(rolls.map(request => request.expression)).toEqual(retry ? ['2d6', '2d6'] : ['2d6']);
      expect(logs).toEqual([]);
      expect(commit).toHaveBeenCalledTimes(retry ? 1 : 0);
      expect(openDialog(body)).toBeUndefined();
    }
  });

  it('keeps the send guard: resourceRoll and hopeDice preempt sendRoll in v1, so the combination rejects', () => {
    expect(SEND_ROLL_PREEMPTED_BY).toEqual(expect.arrayContaining(['resourceRoll', 'hopeDice']));
    for (const extra of [{ resourceRoll: { resource: 'hope', sides: 6 } }, { hopeDice: { sides: 6, type: 'magic' } }])
      expect(() => converted({ actions: [{ id: 'go', label: 'Roar', sendRoll: { dice: '1d6', label: 'Roar' }, ...extra }] } as unknown as Automation, 'domain-cards'))
        .toThrow(/never sends this roll/);
  });

  it('plays a gold roll like v1: handfuls of 10 coins from the gold core track (task N2)', async () => {
    const gold = action({ resourceRoll: { resource: 'gold', sides: 20, type: 'magic' } });
    const v1 = await play(gold, 1, { setup: c => { c.gold = 35; }, amount: '2' });
    const v2 = await play(gold, 2, { setup: c => { c.gold = 35; }, amount: '2' });
    expect(v2.transcript).toEqual(v1.transcript);
    expect(v1.transcript.dialog).toMatchObject({ text: 'RoarHandfuls of gold to spendCancelSpend handfuls of gold and roll',
      input: ['number', 'Handfuls of gold to spend', '1', '3', '1', '1'] });
    expect(v1.transcript.rolls).toEqual([expect.objectContaining({ source: 'damage,magicdamage,spelldamage', label: 'Roar damage',
      expression: '2d20', contributions: [['2 handfuls of gold', '2d20', undefined]] })]);
    expect(v1.c.gold).toBe(15);
    const spends = v2.ui.commit.mock.calls.flatMap(call => call[0].runs).flatMap(run => run.result.operations)
      .filter(op => op.type === 'spend');
    expect(spends).toEqual([expect.objectContaining({ resource: { resource: { actor: 'self', track: 'gold' } }, amount: 20, before: 35, after: 15 })]);
  });

  it('with 1-9 coins: v1 opens a dialog that cannot be submitted, v2 disables the button (documented minor difference)', async () => {
    const gold = action({ resourceRoll: { resource: 'gold', sides: 20, type: 'magic' } });
    const v1 = await play(gold, 1, { setup: c => { c.gold = 9; }, cancel: true });
    const v2 = await play(gold, 2, { setup: c => { c.gold = 9; }, cancel: true });
    expect(v1.transcript.state).toEqual(['Roar', false, '']);
    expect((v1.transcript.dialog as { buttons: unknown[] }).buttons).toContainEqual(['Spend handfuls of gold and roll', true]);
    expect(v2.transcript.state).toEqual(['Roar', true, 'Not enough gold']);
    for (const run of [v1, v2]) { expect(run.transcript.rolls).toEqual([]); expect(run.c.gold).toBe(9); }
  });

  it.each([
    ['an unknown resource', { resourceRoll: { resource: 'mana', sides: 6 } }, /mana|resource/i],
    ['too few sides', { resourceRoll: { resource: 'hope', sides: 1 } }, /2-1000/],
    ['a negative bonus', { resourceRoll: { resource: 'hope', sides: 6, bonusPerDie: -1 } }, /bonus per die/],
    ['both forms', { resourceRoll: { resource: 'hope', sides: 6 }, hopeDice: { sides: 6, type: 'magic' } }, /remove one/],
    ['untyped Hope dice', { hopeDice: { sides: 6 } }, /magic/],
    ['an amount selection beside it', { resourceRoll: { resource: 'hope', sides: 6 }, selectAmount: { resource: 'hope', label: 'Hope' } }, /handles selectAmount on its own path/],
    ['a confirmation beside it', { hopeDice: { sides: 6, type: 'magic' }, confirm: 'Sure?' }, /handles confirm on its own path/],
    ['an action roll beside it', { hopeDice: { sides: 6, type: 'magic' }, actionRoll: { trait: 'Agility' } }, /handles actionRoll on its own path/],
    ['a damage dialog beside it', { resourceRoll: { resource: 'hope', sides: 6 }, damage: { dice: '1d6' } }, /handles damage on its own path/],
  ])('rejects %s instead of approximating it', (_name, extra, message) => {
    expect(() => converted(action({ ...extra }), 'domain-cards')).toThrow(message);
  });

  it.each(['classes', 'ancestries', 'weapons', 'armor'] as const)('rejects the roll on a %s source, where v1 always reports an inactive card', category => {
    expect(() => converted(action({ resourceRoll: { resource: 'hope', sides: 6 } }), category)).toThrow(/domain card or an inventory item/);
    expect(() => converted(action({ hopeDice: { sides: 6, type: 'magic' } }), category)).toThrow(/domain card or an inventory item/);
  });

  it('converts a roll trigger carrying resourceRoll as v1\'s host damage roll (G2c; a roll option only disables its row, see d2a-disabled-rows)', () => {
    expect(() => converted({ rollOptions: [{ id: 'o', label: 'O', roll: 'attack', resourceRoll: { resource: 'hope', sides: 6 } }] } as unknown as Automation, 'domain-cards'))
      .not.toThrow();
    expect(() => converted({ rollTriggers: [{ id: 't', label: 'T', on: 'attack', resourceRoll: { resource: 'hope', sides: 6 } }] } as unknown as Automation, 'domain-cards'))
      .not.toThrow();
    expect(() => converted({ rollTriggers: [{ id: 't', label: 'T', on: 'attack', resourceRoll: { resource: 'gold', sides: 6 } }] } as unknown as Automation, 'domain-cards'))
      .toThrow(/resource/);
  });
});
