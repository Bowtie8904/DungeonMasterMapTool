// D2-c3: v1/v2 parity of `ActionDef.damage` on the real sheet: the damage dialog a sheet action opens, its cost and blocker, cancellation,
// confirmation order and reporting, and the maintained entries that conversion completes.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog, convertV1Effect } from '../automation-v2/convert-v1';
import { FakeElement, installFakeDom, openDialog, settle } from '../automation-v2/test-dom';
import type { Category } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type Weapon } from './data';
import type { Automation } from './engine';
import { openRollDialog, renderSheetView, SheetBus, type RollRequest } from './view';
import { v2RollPanel } from './v2-sheet';
import { rollBonus } from './engine';

type Sheet = ReturnType<typeof emptyCharacter>;

function converted(automation: Automation, category: Category = 'classes'): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'host', name: 'Host', automation }] }).entries[0].automation as unknown as Automation;
}

function character(automation: Automation, version: 1 | 2): Sheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.level = 5;
  c.hope.on = 4; c.stress.on = 2; c.hope.slots = 6; c.stress.slots = 6;
  c.proficiency.on = 3;
  c.traits.find(trait => trait.name === 'Agility')!.mod = 2;
  c.traits.find(trait => trait.name === 'Instinct')!.mod = 3;
  c.features = [{ source: 'Class', name: 'Ward', text: '', automation: version === 1 ? automation : converted(automation) }];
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

/** Net Hope, Stress and Armor change: v1 mutates the sheet, v2 hands its operations to the host commit. */
function netChange(c: Sheet, before: number[], commit: ReturnType<typeof render>['commit'], version: 1 | 2): number[] {
  if (version === 1) return [c.hope.on - before[0], c.stress.on - before[1], c.armorTrack.on - before[2]];
  const net = [0, 0, 0];
  for (const run of commit.mock.calls.flatMap(call => call[0].runs)) for (const op of run.result.operations) {
    const track = (op.resource as { resource?: { track?: string } } | undefined)?.resource?.track ?? (op.resource as { track?: string } | undefined)?.track;
    const index = ['hope', 'stress', 'armor'].indexOf(track ?? '');
    if (index >= 0 && op.type === 'spend' && typeof op.amount === 'number') net[index] += index === 0 ? -op.amount : op.amount;
  }
  return net;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const action = (damage: Record<string, unknown>, extra: Record<string, unknown> = {}) =>
  ({ actions: [{ id: 'hit', label: 'Strike', damage, ...extra }] }) as unknown as Automation;

const backdrop = (body: FakeElement) => body.querySelector('div.dh-rolldlg-backdrop');
const strike = (root: FakeElement) => root.buttons().find(candidate => candidate.text().startsWith('Strike'))!;
const requestOf = (request: RollRequest | undefined) => request && { label: request.label, expression: request.expression, source: request.source,
  rollSource: request.rollSource, weapon: request.weapon, contributions: request.contributions?.map(part => [part.label, part.expression, part.notes]) };
const dialogState = (dialog: FakeElement | null) => dialog && { heading: dialog.querySelector('h4')?.text(),
  preview: dialog.querySelectorAll('div.muted').map(node => node.text()), error: dialog.querySelector('div.error')?.text(),
  send: dialog.buttons('Roll to chat')[0]?.disabled };

describe('D2-c3 damage action: sheet and dialog parity', () => {
  it.each([
    ['one magic die', { dice: 'd8', type: 'magic' }, {}],
    ['fixed physical dice', { dice: '1d12', fixed: true, type: 'physical' }, {}],
    ['a flat bonus', { dice: 'd8+6', type: 'physical' }, {}],
    ['a negative bonus', { dice: '2d6-1', type: 'physical' }, {}],
    ['no damage type', { dice: '2d6' }, {}],
    ['extra dice', { dice: '1d6', type: 'physical', extraDice: 2 }, {}],
    ['a cost', { dice: 'd10', type: 'magic' }, { cost: { hope: 1, stress: 1 } }],
    ['a limited use', { dice: 'd10', type: 'magic' }, { uses: { max: 2, per: 'longRest' } }],
    ['a report', { dice: '3d6+2', fixed: true, type: 'physical' }, { report: { text: 'Apply only to adversaries who fail.' } }],
    ['a confirmation', { dice: 'd10', type: 'magic' }, { confirm: 'Really?' }],
  ] as const)('opens the same damage dialog and sends the same roll for %s', async (_name, damage, extra) => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(action({ ...damage }, { ...extra }), version);
      const before = [c.hope.on, c.stress.on, c.armorTrack.on];
      const ui = render(c);
      await settle();
      const button = strike(ui.root);
      const state = [button.text(), button.disabled, button.title];
      void button.click();
      await settle();
      let confirmText: string | undefined;
      if ('confirm' in extra) {
        const dialog = openDialog(body)!;
        confirmText = dialog.text();
        expect(ui.rolls).toHaveLength(0);
        expect(backdrop(body)).toBeNull();
        await dialog.buttons('Continue')[0].click();
        await settle();
      }
      const dialog = backdrop(body)!;
      const opened = dialogState(dialog);
      expect(ui.rolls).toHaveLength(0);
      expect(netChange(c, before, ui.commit, version)).toEqual([0, 0, 0]);
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      transcripts.push({ state, confirmText, opened, request: requestOf(ui.rolls[0]), logs: ui.logs, net: netChange(c, before, ui.commit, version),
        closed: backdrop(body) === null, after: [button.text(), button.disabled, button.title] });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { logs: unknown[] }).logs).toEqual([]);
  });

  it('scales dice by the Spellcast trait like v1, and blocks like v1 without it', async () => {
    for (const spellcast of [true, false]) {
      const transcripts: unknown[] = [];
      for (const version of [1, 2] as const) {
        installFakeDom();
        const { body } = installFakeDom();
        const c = character(action({ dice: 'd8+1', count: 'spellcast', type: 'magic' }, { cost: { hope: 1 } }), version);
        const trait = c.traits.find(item => item.name === 'Instinct')!;
        trait.spellcast = spellcast;
        trait.mod = spellcast ? 2 : 0;
        const ui = render(c);
        await settle();
        const button = strike(ui.root);
        const state = [button.text(), button.disabled, button.title];
        void button.click();
        await settle();
        const dialog = backdrop(body)!;
        const opened = dialogState(dialog);
        await dialog.buttons('Roll to chat')[0].click();
        await settle();
        transcripts.push({ state, opened, request: requestOf(ui.rolls[0]) });
      }
      expect(transcripts[1]).toEqual(transcripts[0]);
    }
  });

  it('pays nothing and sends nothing when the dialog is cancelled, and keeps the action available', async () => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(action({ dice: 'd10', type: 'magic' }, { cost: { hope: 1 }, uses: { max: 1, per: 'longRest' } }), version);
      const before = [c.hope.on, c.stress.on, c.armorTrack.on];
      const ui = render(c);
      await settle();
      const button = strike(ui.root);
      void button.click();
      await settle();
      await backdrop(body)!.buttons('Cancel')[0].click();
      await settle();
      expect(backdrop(body)).toBeNull();
      transcripts.push({ rolls: ui.rolls.length, logs: ui.logs, net: netChange(c, before, ui.commit, version), commits: ui.commit.mock.calls.length,
        button: [button.text(), button.disabled, button.title] });
      // The action is still usable: a second click opens the dialog again.
      void button.click();
      await settle();
      expect(backdrop(body)).not.toBeNull();
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[1] as { net: number[]; commits: number }).net).toEqual([0, 0, 0]);
    expect((transcripts[1] as { commits: number }).commits).toBe(0);
  });

  it('cancels by clicking outside the dialog like v1', async () => {
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(action({ dice: 'd10', type: 'magic' }, { cost: { hope: 1 } }), version);
      const ui = render(c);
      await settle();
      void strike(ui.root).click();
      await settle();
      await backdrop(body)!.click();
      await settle();
      expect(backdrop(body)).toBeNull();
      expect(ui.rolls).toHaveLength(0);
      expect(ui.commit.mock.calls.length).toBe(0);
    }
  });

  it('keeps the dialog open when the roll could not be sent, and pays exactly once across the retry', async () => {
    // Both pay once the roll is sent (v2 commits after the send, F1b), keep the dialog open after a lost connection with
    // nothing paid, and end with the cost paid once when a retry is sent.
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(action({ dice: 'd10', type: 'magic' }, { cost: { hope: 1 } }), version);
      const before = [c.hope.on, c.stress.on, c.armorTrack.on];
      let online = false;
      const rolls: RollRequest[] = [];
      const commit = vi.fn(async (_request: V2CommitRequest) => true);
      const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { if (online) rolls.push(request); return online; },
        onV2Commit: commit }) as unknown as FakeElement;
      await settle();
      void strike(root).click();
      await settle();
      const dialog = backdrop(body)!;
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      const failed = { open: backdrop(body) !== null, error: dialog.querySelector('div.error')?.text() ?? '', rolls: rolls.length,
        commits: commit.mock.calls.length };
      online = true;
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      transcripts.push({ failed, open: backdrop(body) !== null, rolls: rolls.length, net: netChange(c, before, commit as never, version),
        commits: commit.mock.calls.length });
    }
    expect(transcripts[0]).toMatchObject({ failed: { open: true, rolls: 0, error: expect.stringContaining('no costs were paid') },
      open: false, rolls: 1, net: [-1, 0, 0] });
    expect(transcripts[1]).toMatchObject({ failed: { open: true, rolls: 0, commits: 0,
      error: expect.stringContaining('no costs were paid') }, open: false, rolls: 1, net: [-1, 0, 0], commits: 1 });
  });

  it('sends the damage roll first, and a commit the host rejects afterwards leaves it in chat unpaid (F1b, as v1 can)', async () => {
    const { body } = installFakeDom();
    const c = character(action({ dice: 'd10', type: 'magic' }, { cost: { hope: 1 } }), 2);
    const ui = render(c);
    const before = [c.hope.on, c.stress.on, c.armorTrack.on];
    ui.commit.mockImplementationOnce(async request => { expect([ui.rolls.length, request.rollSent]).toEqual([1, true]); return false; });
    await settle();
    void strike(ui.root).click();
    await settle();
    await backdrop(body)!.buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.commit).toHaveBeenCalledOnce();
    expect(ui.rolls).toHaveLength(1);
    expect(backdrop(body)).toBeNull();
    expect(ui.logs).toEqual([]);
    expect([c.hope.on, c.stress.on, c.armorTrack.on]).toEqual(before);
  });

  it('sends the damage roll while the action\'s commit never resolves (F1b)', async () => {
    const { body } = installFakeDom();
    const c = character(action({ dice: 'd10', type: 'magic' }, { cost: { hope: 1 } }), 2);
    const ui = render(c);
    ui.commit.mockImplementation(() => new Promise<boolean>(() => undefined));
    await settle();
    void strike(ui.root).click();
    await settle();
    await backdrop(body)!.buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.commit).toHaveBeenCalledOnce();
    expect(backdrop(body)).toBeNull();
  });

  it('disables the roll while Hope is missing, and re-checks the action when the sheet changes under the open dialog', async () => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(action({ dice: 'd10', type: 'magic' }, { cost: { hope: 2 } }), version);
      const ui = render(c);
      await settle();
      void strike(ui.root).click();
      await settle();
      const dialog = backdrop(body)!;
      const open = dialogState(dialog);
      c.hope.on = 1;
      // Any change of the dialog re-evaluates it, as in v1.
      await dialog.querySelector('input[type="checkbox"]')!.toggle(true);
      await settle();
      await settle();
      const blocked = dialogState(dialog);
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      transcripts.push({ open, blocked, rolls: ui.rolls.length });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[1] as { blocked: { send: boolean } }).blocked.send).toBe(true);
    expect((transcripts[1] as { rolls: number }).rolls).toBe(0);
  });

  it('disables the action like v1 when its cost cannot be paid', async () => {
    const cases: Array<[string, Record<string, unknown>, (c: Sheet) => void]> = [
      ['unaffordable', { cost: { hope: 9 } }, () => undefined],
      ['unaffordable Stress', { cost: { stress: 9 } }, () => undefined],
    ];
    for (const [, extra, setup] of cases) {
      const transcripts: unknown[] = [];
      for (const version of [1, 2] as const) {
        const { body } = installFakeDom();
        const c = character(action({ dice: 'd10', type: 'magic' }, { ...extra }), version);
        void setup;
        const ui = render(c);
        await settle();
        const button = strike(ui.root);
        const state = button && [button.text(), button.disabled, button.title];
        if (button && !button.disabled) { void button.click(); await settle(); }
        transcripts.push({ state, opened: backdrop(body) !== null, logs: ui.logs });
      }
      expect(transcripts[1]).toEqual(transcripts[0]);
    }
  });

  it('previews and charges the selected amount like v1, and cancels at the amount dialog without a dialog or payment', async () => {
    for (const cancelAt of ['amount', 'damage', 'never']) {
      const transcripts: unknown[] = [];
      for (const version of [1, 2] as const) {
        const { body } = installFakeDom();
        const c = character(action({ dice: 'd10', type: 'magic' }, { selectAmount: { resource: 'hope', label: 'Hope to spend' }, cost: { hope: '@amount' },
          steps: [{ op: 'clear', resource: 'stress', amount: '@amount' }] }), version);
        const ui = render(c);
        await settle();
        void strike(ui.root).click();
        await settle();
        const amount = openDialog(body)!;
        if (cancelAt === 'amount') await amount.buttons('Cancel')[0].click();
        else {
          amount.querySelector('input')!.value = '2';
          await amount.buttons('Continue')[0].click();
        }
        await settle();
        const dialog = backdrop(body);
        const entry: Record<string, unknown> = { opened: dialogState(dialog) };
        if (dialog && cancelAt === 'damage') await dialog.buttons('Cancel')[0].click();
        if (dialog && cancelAt === 'never') {
          // Hope drops under the selected amount while the dialog is open: the roll is blocked, as in v1.
          c.hope.on = 1;
          await dialog.querySelector('input[type="checkbox"]')!.toggle(true);
          await settle();
          await settle();
          entry.blocked = dialogState(dialog);
          c.hope.on = 4;
          await dialog.querySelector('input[type="checkbox"]')!.toggle(false);
          await settle();
          await settle();
          await dialog.buttons('Roll to chat')[0].click();
          await settle();
        }
        const staged = ui.commit.mock.calls.flatMap(call => call[0].runs).flatMap(run => run.result.operations);
        const spent = staged.filter(op => op.type === 'spend').map(op => op.amount);
        transcripts.push({ ...entry, rolls: ui.rolls.length, logs: ui.logs, v2Spent: version === 2 ? spent : [], v1Hope: version === 1 ? c.hope.on : 4 });
      }
      const [v1, v2] = transcripts as Array<Record<string, unknown>>;
      expect({ ...v2, v2Spent: undefined, v1Hope: undefined }, cancelAt).toEqual({ ...v1, v2Spent: undefined, v1Hope: undefined });
      if (cancelAt === 'never') expect((transcripts[1] as { v2Spent: unknown[] }).v2Spent).toEqual([2]);
    }
  });

  it('opens the dice count from a source resource like v1', async () => {
    const auto = { resources: [{ id: 'jam_portions', label: 'Portions', initial: 3, max: 5 }],
      actions: [{ id: 'hit', label: 'Strike', damage: { dice: '@jam_portionsd8+4', fixed: true, type: 'physical' } }] } as unknown as Automation;
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(auto, version);
      const ui = render(c);
      await settle();
      void strike(ui.root).click();
      await settle();
      const dialog = backdrop(body)!;
      const opened = dialogState(dialog);
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      transcripts.push({ opened, request: requestOf(ui.rolls[0]) });
    }
    expect(transcripts[1]).toEqual(transcripts[0]);
    expect((transcripts[0] as { request: { expression: string } }).request.expression).toContain('3d8');
  });

  it('opens a second dialog for a second click in v1 but only one in v2, and pays once per sent roll', async () => {
    const transcripts: unknown[] = [];
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const c = character(action({ dice: 'd10', type: 'magic' }, { cost: { hope: 1 } }), version);
      const before = [c.hope.on, c.stress.on, c.armorTrack.on];
      const ui = render(c);
      await settle();
      void strike(ui.root).click();
      await settle();
      void strike(ui.root).click();
      await settle();
      const open = body.querySelectorAll('div.dh-rolldlg-backdrop').length;
      for (const dialog of body.querySelectorAll('div.dh-rolldlg-backdrop')) { await dialog.buttons('Roll to chat')[0].click(); await settle(); await settle(); }
      transcripts.push({ open, rolls: ui.rolls.length, net: netChange(c, before, ui.commit, version), logs: ui.logs });
    }
    // Known difference, not specific to damage: v1 lets a second click open a second dialog (and pay twice); v2 ignores a click while the run is open.
    const [v1, v2] = transcripts as Array<{ open: number; rolls: number }>;
    expect([v1.open, v1.rolls]).toEqual([2, 2]);
    expect([v2.open, v2.rolls]).toEqual([1, 1]);
  });

  it.each([
    [{ dice: 'd8', type: 'magic' }, { actionRoll: { trait: 'Agility' } }, /actionRoll/],
    [{ dice: 'd8', type: 'magic' }, { sendRoll: { dice: '1d6', label: 'A' } }, /sendRoll/],
    [{ dice: '@hpd8', type: 'physical' }, {}, /custom resources map/],
    [{ dice: '2d6+1+1', type: 'physical' }, {}, /dice/],
    [{ dice: 'd8', type: 'cold' }, {}, /type/],
    [{ dice: 'd8', count: 'tier' }, {}, /count/],
    [{ dice: 'd8', extraDice: -1 }, {}, /extraDice/],
    [{ dice: 'd8', bogus: true }, {}, /bogus/],
  ])('rejects the forms v1 handled differently: %j %j', (damage, extra, pattern) => {
    expect(() => converted(action({ ...damage }, { ...extra }))).toThrow(pattern);
  });

  it('a roll option\'s damage is a documented no-op (G2e); a trigger\'s damage converts (G2c)', () => {
    expect(() => converted({ rollTriggers: [{ id: 'a', label: 'A', on: 'action', damage: { dice: 'd6' } }] } as unknown as Automation)).not.toThrow();
    const option = converted({ rollOptions: [{ id: 'a', label: 'A', roll: 'action', value: 1, damage: { dice: 'd6' } }] } as unknown as Automation) as unknown as
      { rules: Array<{ id: string; steps: Array<Record<string, unknown>> }> };
    expect(option.rules.map(rule => rule.id)).toEqual(['option-a']);
    expect(option.rules[0].steps).toEqual([{ type: 'rollModifier', value: 1 }]);
    expect(() => converted({ rollOptions: [{ id: 'a', label: 'A', roll: 'action', damage: { dice: 'x' } }] } as unknown as Automation)).toThrow(/dice/i);
  });

  it('converts the damage of an effect action no attack carries (G2c), and names a pending effect an attack carries (G2e)', () => {
    expect(() => convertV1Effect({ name: 'Burning', kind: 'debuff', until: 'scene', text: 'x',
      actions: [{ id: 'hit', label: 'Hit', damage: { dice: 'd6', type: 'magic' } }] }, false)).not.toThrow();
    const automation = converted({ actions: [{ id: 'throw', label: 'Throw', actionRoll: { trait: 'Finesse', attack: true },
      steps: [{ op: 'effect', effect: { name: 'Pending', kind: 'buff', until: 'manual', text: 'x',
        actions: [{ id: 'hit', label: 'Hit', damage: { dice: 'd6' } }] } }] }] } as unknown as Automation) as unknown as
      { rules: Array<{ id: string; steps: Array<Record<string, unknown>> }> };
    expect(automation.rules.find(rule => rule.id === 'action-throw')!.steps).toContainEqual(expect.objectContaining({ type: 'requestRoll',
      attack: true, weapon: 'action-hit', weaponEffect: 'Pending' }));
  });

  it('gives a source\'s attack action roll the weapon of its damage action (G2c)', () => {
    const attack = { id: 'attack', label: 'Attack', actionRoll: { trait: 'Agility', attack: true } };
    const automation = converted({ actions: [attack, { id: 'hit', label: 'Hit', damage: { dice: 'd6', type: 'physical' } }] } as unknown as Automation) as unknown as
      { rules: Array<{ id: string; steps: Array<Record<string, unknown>> }> };
    expect(automation.rules.find(rule => rule.id === 'action-attack')!.steps).toContainEqual(expect.objectContaining({ type: 'requestRoll', weapon: 'action-hit' }));
    expect(() => converted({ actions: [{ ...attack, actionRoll: { trait: 'Agility' } }, { id: 'hit', label: 'Hit', damage: { dice: 'd6' } }] } as unknown as Automation))
      .not.toThrow();
  });
});

describe('D2-c3 damage action report', () => {
  it('marks a converted damage action noReport, and logs none, matching v1', async () => {
    const automation = converted(action({ dice: 'd10', type: 'magic' }, { cost: { hope: 1 } })) as unknown as { rules: Array<{ id: string; presentation?: { noReport?: boolean } }> };
    expect(automation.rules.find(rule => rule.id === 'action-hit')!.presentation?.noReport).toBe(true);
    for (const version of [1, 2] as const) {
      const { body } = installFakeDom();
      const ui = render(character(action({ dice: 'd10', type: 'magic' }, { cost: { hope: 1 } }), version));
      await settle();
      void strike(ui.root).click();
      await settle();
      await backdrop(body)!.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.logs).toEqual([]);
    }
  });

  it('still logs the report of a native v2 rule that requests damage without noReport', async () => {
    const native = { rules: [{ id: 'hit', label: 'Strike', trigger: { type: 'action' }, steps: [
      { type: 'requestDamage', dice: { count: 1, sides: 10 }, damageType: 'magic' },
      { type: 'spend', resource: { track: 'hope' }, amount: 1 }] }] } as unknown as Automation;
    const { body } = installFakeDom();
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.hope.on = 4; c.hope.slots = 6;
    c.features = [{ source: 'Class', name: 'Ward', text: '', automation: native }];
    expect(syncAutomationState(c)).toBeUndefined();
    const ui = render(c);
    await settle();
    void strike(ui.root).click();
    await settle();
    await backdrop(body)!.buttons('Roll to chat')[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.logs).toHaveLength(1);
    expect(ui.logs[0][0]).toContain('spent 1 Hope');
  });
});

describe('D2-c3 damage action commit batch', () => {
  const allowed = new Set([...readFileSync(fileURLToPath(new URL('../../../src/main/java/dmmt/online/AutomationBatch.java', import.meta.url)), 'utf8')
    .match(/OPERATIONS = Set\.of\(([^;]*)\);/)![1].matchAll(/"(\w+)"/g)].map(match => match[1]));

  it('commits only operations the host batch accepts, none for a free action, and logs no report', async () => {
    for (const extra of [{}, { cost: { hope: 1, stress: 1 }, uses: { max: 2, per: 'longRest' } },
      { cost: { hope: 1 }, steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }] as Array<Record<string, unknown>>) {
      const { body } = installFakeDom();
      const c = character(action({ dice: 'd10', type: 'magic' }, extra), 2);
      const ui = render(c);
      await settle();
      void strike(ui.root).click();
      await settle();
      await backdrop(body)!.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      const runs = ui.commit.mock.calls.flatMap(call => call[0].runs);
      const types = runs.flatMap(run => run.result.operations).map(op => op.type);
      expect(types.every(type => allowed.has(type)), types.join()).toBe(true);
      if (runs.length) expect(runs.flatMap(run => run.folded).map(op => op.type)).toContain('requestDamage');
      expect(types).not.toContain('requestDamage');
      expect(ui.commit.mock.calls.length).toBe(Object.keys(extra).length ? 1 : 0);
      expect(ui.logs).toEqual([]);
    }
  });
});

// ---- real entries -------------------------------------------------------------------------------------------------------------------

type CatalogEntry = { id: string; name: string; automation?: Automation; spells?: { name: string; automation?: Automation }[] };

function catalogEntry(file: string, id: string): CatalogEntry {
  const path = fileURLToPath(new URL(`../../../dmmap-daggerheart/${file}`, import.meta.url));
  const entry = (JSON.parse(readFileSync(path, 'utf8')).entries as CatalogEntry[]).find(item => item.id === id);
  if (!entry) throw new Error(`Missing ${id} in ${file}`);
  return entry;
}

const ENTRIES: Array<{ file: string; id: string; host: 'consumable' | 'card' }> = [
  ...['dripfang-poison', 'jar-of-lost-voices', 'stardrop', 'darkstone', 'storm-in-a-bottle', 'yifang-sands', 'emberite-shard',
    'arcticite-shard', 'fulgurite-shard'].map(id => ({ file: 'consumables.json', id, host: 'consumable' as const })),
  ...['blood-bind', 'book-of-korvax', 'death-grip'].map(id => ({ file: 'domain-cards.json', id, host: 'card' as const })),
];

describe('D2-c3 maintained entries completed by the damage action', () => {
  it.each(ENTRIES.map(spec => [spec.id, spec] as const))('plays %s identically in v1 and v2, completing and cancelling the dialog', async (_id, spec) => {
    const entry = catalogEntry(spec.file, spec.id);
    const raw = entry.automation ?? entry.spells!.find(spell => spell.automation?.actions?.some(item => (item as { damage?: unknown }).damage))!.automation!;
    const damaging = (raw.actions as unknown as Array<{ label: string; damage?: unknown; texts?: { button?: string } }>).find(item => item.damage)!;
    const category: Category = spec.host === 'consumable' ? 'consumables' : 'domain-cards';
    for (const finish of ['send', 'cancel'] as const) {
      const transcripts: unknown[] = [];
      for (const version of [1, 2] as const) {
        const { body } = installFakeDom();
        const automation = version === 1 ? raw : converted(raw, category);
        const c = character({}, version);
        c.features = [];
        if (spec.host === 'consumable') c.inventory = [{ name: entry.name, type: 'consumable', qty: 2, automation }];
        else c.loadout = [{ name: entry.name, level: 1, domain: 'Grace', type: 'Spell', recall: 0, text: '', automation }];
        const trait = c.traits.find(item => item.name === 'Instinct')!;
        trait.spellcast = true;
        trait.mod = 3;
        expect(syncAutomationState(c)).toBeUndefined();
        const before = [c.hope.on, c.stress.on, c.armorTrack.on];
        const ui = render(c);
        await settle();
        await ui.root.buttons(spec.host === 'consumable' ? 'Loot' : 'Domain Cards')[0].click();
        await settle();
        const wanted = damaging.texts?.button ?? damaging.label;
        const button = ui.root.buttons().find(candidate => candidate.text().startsWith(wanted))
          ?? (() => { throw new Error(`No ${wanted} button among ${ui.root.buttons().map(item => item.text()).join(' | ')}`); })();
        const state = [button.text(), button.disabled, button.title];
        void button.click();
        await settle();
        const dialog = backdrop(body)!;
        const opened = dialogState(dialog);
        await dialog.buttons(finish === 'send' ? 'Roll to chat' : 'Cancel')[0].click();
        await settle();
        const consumed = ui.commit.mock.calls.flatMap(call => call[0].runs).flatMap(run => run.result.operations)
          .reduce((sum, op) => sum + (op.type === 'consumeItem' && typeof op.amount === 'number' ? op.amount : 0), 0);
        transcripts.push({ state, opened, closed: backdrop(body) === null, logs: ui.logs, net: netChange(c, before, ui.commit, version),
          qty: c.inventory.map(item => item.qty - (version === 2 ? consumed : 0)), request: requestOf(ui.rolls[0]) });
      }
      expect(transcripts[1]).toEqual(transcripts[0]);
      expect((transcripts[0] as { request?: unknown }).request !== undefined, JSON.stringify(transcripts[0])).toBe(finish === 'send');
    }
  });
});

describe('D2-c3 carried items: Damage die control without the panel weapon', () => {
  const sword: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '2d8', hands: 1, tier: 1 };
  const maximize = { rollOptions: [{ id: 'maximum', label: 'Maximize a damage die', roll: 'damage', maximizeDie: true }] } as unknown as Automation;
  // A v1 option adds a d6 to the pool, so its dice are distinct: 3d8 from Proficiency, then 1d6.
  const addSix = { rollOptions: [{ id: 'six', label: 'Six', roll: 'damage', dice: '1d6' }] } as unknown as Automation;

  async function openMaximized(buildPanelWithWeapon: boolean) {
    const { body } = installFakeDom();
    const c = character(maximize, 2);
    c.features.push({ source: 'Class', name: 'Plain', text: '', automation: addSix });
    c.activeWeapons.push({ ...sword });
    const weapon = c.activeWeapons[0];
    const rolls: RollRequest[] = [];
    const v2 = Object.assign((tags: string[]) => v2RollPanel(c, {}, { tags, ...(buildPanelWithWeapon && { weapon }) }),
      { rollInput: (tags: string[]) => ({ tags }) });
    openRollDialog(body as unknown as HTMLElement, c, 'Sword damage', [], rollBonus(c, ['damage'], weapon),
      request => { rolls.push(request); return true; }, () => {}, ['damage'], weapon, undefined, undefined, false, undefined, () => true,
      undefined, undefined, 0, undefined, undefined, undefined, () => true, undefined, undefined, undefined, undefined, v2);
    await settle();
    const dialog = backdrop(body)!;
    for (const row of dialog.querySelectorAll('div.dh-roll-option-row')) await row.querySelector('input[type="checkbox"]')!.toggle(true);
    await settle();
    return { dialog, rolls };
  }

  it('maximizes the first die instead of sending NaN when the v2 panel was built without the weapon', async () => {
    const { dialog, rolls } = await openMaximized(false);
    expect(dialog.querySelectorAll('select').some(select => select.ariaLabel === 'Damage die to maximize')).toBe(false);
    expect(dialog.querySelector('div.error')?.text()).toBe('');
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    expect(rolls[0].expression).toBe('2d8+8+1d6');
    expect(JSON.stringify(rolls[0])).not.toContain('NaN');
  });

  it('maximizes the chosen die when the panel has the weapon', async () => {
    const { dialog, rolls } = await openMaximized(true);
    const select = dialog.querySelectorAll('select').find(item => item.ariaLabel === 'Damage die to maximize')!;
    expect(select.querySelectorAll('option').map(option => option.text())).toEqual(['Die 1 (d8)', 'Die 2 (d8)', 'Die 3 (d8)', 'Die 4 (d6)']);
    select.value = '3';
    await select.dispatch('change');
    await settle();
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(rolls[0].expression).toBe('3d8+6');
  });

  it('keeps the host-support blocker for a zero-kept damage pool: the word-boundary test is a real regex, not a stray control character', () => {
    const view = readFileSync(fileURLToPath(new URL('./view.ts', import.meta.url)), 'utf8');
    const backslash = String.fromCharCode(92);
    expect(view).toContain('/kh0' + backslash + 'b/i.test(maximizeDamageDie(');
    expect(view).not.toContain(String.fromCharCode(8));
  });
});
