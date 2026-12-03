// I8: v1/v2 parity of the alternative roll rewards (v1 `Automation.hopeReward`, v2 `rollReward {instead: true}`), on the real roll
// card: the second button beside the Hope claim ("Remove 1 Fear instead", "Gain 1 Favor instead of Hope", "Gain a Slayer Die instead
// of Hope") is offered by v2 (the sheet's after-roll controls) on the rolls v1 (rollbuttons.ts) offered it on, kept as literals since
// v1 is retired (task M2), and running it commits the reward together with the claim. The host side (the claim closed in the batch's transaction) is AutomationBatchI8Test and
// OnlineSessionServerTest.v2EtherealVisageRemovesFearInsteadOfHopeInTheClaimTransactionAndCannotClaimBoth.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import type { Automation as V2Automation, Category } from '../automation-v2/schema';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import type { Automation } from './engine';
import { rollButtons, type RollButtonHost } from './rollbuttons';
import { renderSheetView, SheetBus } from './view';

type Entry = { id: string; features?: { name: string; automation?: Automation }[]; automation?: Automation };
function featureAutomation(id: string, name: string): Automation {
  const entry = (JSON.parse(v1CatalogText('classes.json')).entries as Entry[]).find(item => item.id === id)!;
  return entry.features!.find(item => item.name === name)!.automation!;
}

function convert(automation: unknown, category: Category = 'classes'): V2Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, entries: [{ id: 'x', name: 'X', automation }] })
    .entries[0].automation as V2Automation;
}
const rule = (automation: V2Automation, id: string) => automation.rules.find(item => item.id === id)!;
// Each roll gets its own identity: the sheet remembers per-roll controls and claims by it.
let nextRoll = 100;
const message = (extra: Partial<RollMessage> = {}): RollMessage => ({ id: nextRoll++, ts: 1000 + nextRoll, fromId: 'player-b', from: 'Bob', kind: 'duality',
  label: 'Presence', expression: '2d12+2', rolls: [10, 3], total: 15, actorId: 'actor-b', source: 'action,trait:Presence', rewardClaimed: false,
  breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [10], total: 10 }, { label: 'Fear die', expression: '1d12', rolls: [3], total: 3 },
    { label: 'Presence', expression: '2', rolls: [], total: 2 }], ...extra });

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('I8 hopeReward conversion', () => {
  it('converts the Seraph Fear alternative to an optional after-roll rule that closes the claim', () => {
    const converted = convert(featureAutomation('seraph-winged-sentinel-specialization', 'Ethereal Visage'));
    expect(rule(converted, 'hope-reward-fear')).toEqual({ id: 'hope-reward-fear',
      trigger: { type: 'roll', phase: 'after', on: 'trait:Presence', activation: 'optional', audience: 'self', scope: 'any', section: 'result' },
      condition: { expr: '!event.roll.critical && (!event.roll.successKnown || event.roll.success)' },
      label: 'Remove 1 Fear instead', texts: { chatButton: 'Remove 1 Fear instead', reportTitle: '{source}' },
      steps: [{ type: 'require', when: { expr: 'gm.fear >= 1' }, unavailable: 'There is not enough GM Fear to remove.' },
        { type: 'rollReward', instead: true }, { type: 'changeFear', operation: 'clear', amount: 1 },
        { type: 'report', text: 'Instead of gaining Hope from this roll.' }] });
  });

  it('converts the Warlock Favor alternative to a gain of the Favor pool the feature declares', () => {
    const converted = convert(featureAutomation('warlock', 'Favor'));
    expect(rule(converted, 'hope-reward-favor')).toMatchObject({ label: 'Gain 1 Favor instead of Hope',
      trigger: { on: 'action', activation: 'optional', section: 'result' },
      condition: { expr: '!event.roll.critical && (!event.roll.successKnown || event.roll.success)' },
      texts: { chatButton: 'Gain 1 Favor instead of Hope', reportTitle: 'Favor' },
      steps: [{ type: 'rollReward', instead: true }, { type: 'change', resource: { resource: 'favor' }, operation: 'gain', amount: 1 },
        { type: 'report', text: 'Instead of gaining Hope from the successful action roll.' }] });
  });

  it('converts the Slayer pool alternative, unavailable while the pool is full, with no difficulty check', () => {
    const slayer = featureAutomation('warrior-call-of-the-slayer-foundation', 'Slayer');
    const { session: _session, sessionHope: _sessionHope, ...pool } = (slayer.resources as unknown as Record<string, unknown>[])[0];
    const converted = convert({ ...slayer, resources: [pool] });
    expect(rule(converted, 'hope-reward-pool')).toMatchObject({ label: 'Gain a Slayer Die instead of Hope', condition: { expr: '!event.roll.critical' },
      texts: { reportTitle: 'Slayer' } });
    expect(rule(converted, 'hope-reward-pool').steps.map(step => step.type)).toEqual(['require', 'rollReward', 'change', 'report']);
    expect(rule(converted, 'hope-reward-pool').steps[0]).toMatchObject({ type: 'require', unavailable: 'The Slayer Dice pool is full.' });
  });

  it.each([
    ['both rewards', { removeFear: 1, favor: 1, roll: 'action' }, /exactly one/],
    ['no reward', { roll: 'action' }, /exactly one/],
    ['another pool', { resource: 'rage', amount: 1, roll: 'action' }, /slayer-dice/],
    ['a zero amount', { removeFear: 0, roll: 'action' }, /whole number from 1 to 100/],
    ['an unknown field', { removeFear: 1, roll: 'action', extra: 1 }, /extra/],
  ])('rejects %s', (_name, hopeReward, message) => {
    try { convert({ hopeReward, resources: [{ id: 'slayer-dice', label: 'Slayer Dice', initial: 0 }] }); } catch (error) {
      expect(error).toBeInstanceOf(CatalogValidationError);
      expect((error as CatalogValidationError).diagnostics[0].message).toMatch(message);
      return;
    }
    throw new Error('converted');
  });
});

interface Case { name: string; automation: () => Automation; alternative: RegExp; pool?: [string, number] }
const CASES: Case[] = [
  { name: 'Ethereal Visage', automation: () => featureAutomation('seraph-winged-sentinel-specialization', 'Ethereal Visage'), alternative: /Remove 1 Fear instead/ },
  { name: 'Favor', automation: () => featureAutomation('warlock', 'Favor'), alternative: /Favor instead of Hope/ },
  { name: 'Slayer', alternative: /Slayer Die instead of Hope/, pool: ['slayer-dice', 1],
    automation: () => {
      const slayer = featureAutomation('warrior-call-of-the-slayer-foundation', 'Slayer');
      const { session: _session, sessionHope: _sessionHope, ...pool } = (slayer.resources as unknown as Record<string, unknown>[])[0];
      return { ...slayer, resources: [pool] } as unknown as Automation;
    } },
];

function sheet(test: Case, v2: boolean, pool?: number): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 2; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  const v1 = test.automation();
  c.features = [{ source: 'Class', name: test.name, text: '', automation: v2 ? convert(v1) as unknown as Automation : v1 }];
  if (test.pool) c.resources = { [test.pool[0]]: pool ?? test.pool[1] };
  if (test.name === 'Favor') c.resources = { favor: 2 };
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

interface Played { buttons: Array<{ text: string; disabled: boolean }>; commits: V2CommitRequest[]; box: FakeElement; message: RollMessage }

/** The chat card of a roll for a sheet in v1 or v2: its buttons, and the v2 commits clicks produce. */
async function card(test: Case, v2: boolean, m: RollMessage, options: { fear?: number; pool?: number } = {}): Promise<Played> {
  installFakeDom();
  const c = sheet(test, v2, options.pool);
  const bus = new SheetBus();
  const commits: V2CommitRequest[] = [];
  renderSheetView({ character: c, bus, onRoll: () => true, actorId: 'actor-b', gmFear: () => options.fear ?? 3,
    onV2Commit: async request => { commits.push(request); return true; } });
  await settle();
  const host: RollButtonHost = { actorIds: () => ['actor-b'], targetActors: () => [], send: () => true, log: () => undefined, toast: vi.fn(),
    sheet: async () => ({ character: c, bus, save: Object.assign(() => undefined, { flush: async () => undefined }) }),
    playerId: 'player-b', supportsRollRewards: () => true, supportsSeraphAutomation: () => true, supportsWarlockAutomation: () => true,
    supportsWarriorAutomation: () => true };
  const box = rollButtons(m, host) as unknown as FakeElement;
  await settle();
  return { box, commits, message: m, buttons: box.buttons().map(button => ({ text: button.text(), disabled: button.disabled })) };
}

const ROLLS: Array<[string, Partial<RollMessage>]> = [
  ['a successful Hope roll', {}],
  ['a reaction', { source: 'reaction,trait:Presence' }],
  ['a critical', { rolls: [10, 10] }],
  ['a failed roll', { difficulty: 99 }],
  ['a roll with Fear', { rolls: [3, 10], outcome: 'fear' }],
  ['a claimed roll', { rewardClaimed: true }],
  ['another kind of roll', { source: 'action,trait:Agility' }],
  ['a roll without a known difficulty', { difficulty: undefined }],
];

/** The rolls (of ROLLS) v1's roll card offered each alternative on, and whether it was disabled (a Slayer pool of 1 is full). */
const V1_ALTERNATIVES: Record<string, Array<[string, boolean]>> = {
  'Ethereal Visage': [['a successful Hope roll', false], ['a roll without a known difficulty', false]],
  Favor: [['a successful Hope roll', false], ['another kind of roll', false], ['a roll without a known difficulty', false]],
  Slayer: [['a successful Hope roll', true], ['a failed roll', true], ['another kind of roll', true], ['a roll without a known difficulty', true]],
};
const v1Alternative = (test: Case, what: string) => V1_ALTERNATIVES[test.name].filter(([roll]) => roll === what)
  .map(([, disabled]) => ({ text: CASES_TEXT[test.name], disabled }));
const CASES_TEXT: Record<string, string> = { 'Ethereal Visage': 'Remove 1 Fear instead', Favor: 'Gain 1 Favor instead of Hope',
  Slayer: 'Gain a Slayer Die instead of Hope' };

describe('I8 the roll card offers the alternative reward on the same rolls in v1 and v2', () => {
  it.each(CASES.map(test => [test.name, test] as const))('%s', async (_name, test) => {
    for (const [what, extra] of ROLLS) {
      const v2 = await card(test, true, message(extra));
      const alt = (played: Played) => played.buttons.filter(button => test.alternative.test(button.text));
      // Slayer ignores the difficulty and the other kinds of roll are matched by their own tag, as v1.
      expect(alt(v2), `${test.name} on ${what}`).toEqual(v1Alternative(test, what));
    }
    expect((await card(test, true, message({ source: test.name === 'Ethereal Visage' ? 'action,trait:Presence' : 'action' }))).buttons
      .some(button => test.alternative.test(button.text))).toBe(true);
  });

  it('shows the Hope claim and the alternative together and removes both once the roll is claimed', async () => {
    const played = await card(CASES[0], true, message());
    expect(played.buttons.map(button => button.text)).toEqual(expect.arrayContaining(['Gain 1 Hope', 'Remove 1 Fear instead']));
    const claimed = await card(CASES[0], true, message({ rewardClaimed: true }));
    expect(claimed.buttons.map(button => button.text)).not.toContain('Remove 1 Fear instead');
  });

  it('disables the pool reward of a full Slayer pool and the Fear reward without GM Fear, like v1 (pool) and with its reason (Fear)', async () => {
    const full = await card(CASES[2], true, message({ source: 'action' }), { pool: 3 });
    // v1 also disabled it.
    expect(full.buttons.find(button => CASES[2].alternative.test(button.text))!.disabled).toBe(true);
    const none = await card(CASES[0], true, message(), { fear: 0 });
    expect(none.buttons.find(button => CASES[0].alternative.test(button.text))!.disabled).toBe(true);
  });
});

describe('I8 running the alternative reward', () => {
  it.each([
    ['Ethereal Visage', 'Remove 1 Fear instead', ['rollReward', 'changeFear', 'report']],
    ['Favor', 'Gain 1 Favor instead of Hope', ['rollReward', 'change', 'report']],
  ] as const)('%s commits the claim marker with the reward, once, in one run on the posted roll', async (name, label, kinds) => {
    const test = CASES.find(item => item.name === name)!;
    const played = await card(test, true, message());
    const button = (played.box.buttons() as FakeElement[]).find(item => item.text() === label)!;
    await button.click();
    await settle();
    expect(played.commits).toHaveLength(1);
    const run = played.commits[0].runs[0];
    expect(run.phase).toBe('after');
    expect(run.roll).toMatchObject({ id: played.message.id, ts: played.message.ts });
    const operations = run.result.operations.map(op => op.type);
    expect(operations).toEqual(kinds);
    expect(run.result.operations[0]).toMatchObject({ type: 'rollReward', instead: true });
    expect(run.report.lines.at(-1)).toMatch(/^Instead of gaining Hope/);
    expect(run.report.title).toBe(name === 'Favor' ? 'Favor' : 'Ethereal Visage');
  });
});
