// G2a: posted-roll changes. Field conversions of the RollTrigger rows G2a converts, the runtime's posted-roll operations, the
// batch's roll reference, and end-to-end v1/v2 parity of the maintained entries G2a completes: the rerolls (faerie, gnome, katari,
// birdfolk, Fairy Silk Robes, Axe of Fortunis, Bladed Star) on the real sheet and chat card, and the Duality swaps (Nemesis,
// Arcana-Touched) through to the host batch. The host side is in AutomationBatchPostedRollTest and OnlineSessionServerTest.
// v1 is retired (task M2): the v1 side of the parity tests is kept as the literal values v1 produced.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { v1CatalogText } from '../catalog-fixtures';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { buildBatch } from '../automation-v2/batch';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { runRule, type RuntimeContext, type RuntimeSource } from '../automation-v2/runtime';
import type { Automation as V2Automation, Category, Rule } from '../automation-v2/schema';
import { rollTriggerViews, type PostedRollRef, type V2CommitRequest } from '../automation-v2/surfaces';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type Weapon } from './data';
import type { Automation } from '../automation-v2/v1-types';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import { postedRoll } from './v2-sheet';
import { convertedFor } from '../automation-v2/test-texts';

const parityFixture = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/posted-roll-parity.json', import.meta.url));

type Entry = { id: string; name: string; automation?: Automation; features?: { name: string; text?: string; automation?: Automation }[] };
function entry(file: string, id: string): Entry {
  const found = (JSON.parse(v1CatalogText(file)).entries as Entry[]).find(item => item.id === id);
  if (!found) throw new Error(`Missing ${file} ${id}`);
  return found;
}

function convert(automation: unknown, category: Category = 'classes'): V2Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, entries: [{ id: 'x', name: 'X', automation }] })
    .entries[0].automation as V2Automation;
}

function rejection(automation: unknown): string {
  try { convert(automation); } catch (error) {
    if (error instanceof CatalogValidationError) return `${error.diagnostics[0].path.replace('/entries/0/automation', '')}: ${error.diagnostics[0].message}`;
    throw error;
  }
  return 'converted';
}

const trigger = (fields: Record<string, unknown>) => ({ rollTriggers: [{ id: 't', label: 'T', on: 'action', ...fields }] });
const rule = (automation: V2Automation) => automation.rules.find(item => item.id === 'trigger-t')!;

let nextId = 1;
function message(extra: Partial<RollMessage> = {}): RollMessage {
  const id = nextId++;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Agility', expression: '1d12+1d12+2',
    rolls: [8, 4], total: 14, source: 'trait:Agility,action', actorId: 'hero',
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [8], total: 8 }, { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 },
      { label: 'Agility', expression: '2', rolls: [], total: 2 }], ...extra };
}

describe('G2a field conversion', () => {
  it('converts a Duality swap to a host-applied dualityDice swap offered on different Hope and Fear dice', () => {
    const converted = rule(convert(trigger({ swapDuality: true })));
    expect(converted.steps).toEqual([{ type: 'dualityDice', operation: 'swap' }]);
    expect(converted.condition).toEqual({ expr: '(event.roll.hasDuality && event.roll.hope != event.roll.fear)' });
  });

  it('converts Duality die rerolls and bonuses after a leading Duality-roll requirement', () => {
    expect(rule(convert(trigger({ rerollDualityDie: 'fear', cost: { hope: 1 } }))).steps).toEqual([
      { type: 'require', when: { expr: 'event.roll.hasDuality' }, unavailable: 'Choose a Hope or Fear die from a Duality roll.' },
      { type: 'spend', resource: { track: 'hope' }, amount: 1 },
      { type: 'dualityDice', operation: 'reroll', die: 'fear' }]);
    expect(rule(convert(trigger({ dualityDieBonus: { die: 'hope', value: 3 } }))).steps).toEqual([
      { type: 'require', when: { expr: 'event.roll.hasDuality' }, unavailable: 'This feature requires a Duality roll.' },
      { type: 'dualityDice', operation: 'bonus', die: 'hope', value: 3 }]);
  });

  it('converts a reroll to a repeat posted after the costs, with advantage or disadvantage', () => {
    expect(rule(convert(trigger({ reroll: 'duality', advantage: true, cost: { armor: 1 } }))).steps).toEqual([
      { type: 'require', when: { expr: 'event.roll.hasDuality' }, unavailable: 'This feature requires a Duality roll.' },
      { type: 'spend', resource: { track: 'armor' }, amount: 1 },
      { type: 'dualityDice', operation: 'repeat', die: 'duality', withAdvantage: true }]);
    expect(rule(convert(trigger({ reroll: 'duality', disadvantage: true }))).steps.at(-1))
      .toEqual({ type: 'dualityDice', operation: 'repeat', die: 'duality', withDisadvantage: true });
    expect(rule(convert(trigger({ reroll: 'hope', advantage: false }))).steps.at(-1)).toEqual({ type: 'dualityDice', operation: 'repeat', die: 'hope' });
  });

  it('converts containsDie and weaponDamage to conditions on the posted roll', () => {
    expect(rule(convert(trigger({ containsDie: 6 }))).condition).toEqual({ expr: '(contains(event.roll.faces, 6))' });
    expect(rule(convert(trigger({ on: 'damage', weaponDamage: true }))).condition)
      .toEqual({ expr: '(event.roll.kind == "damage" && event.roll.weapon && !contains(event.roll.tags, "spelldamage"))' });
    expect(rule(convert(trigger({ weaponDamage: false }))).condition).toBeUndefined();
  });

  it('rejects the forms v1 reads differently or ignores', () => {
    expect(rejection(trigger({ reroll: 'fear' }))).toBe('/rollTriggers/0/reroll: v1 repeats the whole roll for reroll "fear"; write "duality"');
    expect(rejection(trigger({ advantage: true }))).toBe('/rollTriggers/0/advantage: v1 reads this only beside reroll "duality"; remove it');
    expect(rejection(trigger({ reroll: 'hope', disadvantage: true }))).toBe('/rollTriggers/0/disadvantage: v1 rolls only a new Hope die and ignores this; remove it');
    expect(rejection(trigger({ reroll: 'duality', advantage: true, disadvantage: true })))
      .toBe('/rollTriggers/0/disadvantage: v1 rerolls with advantage and ignores disadvantage beside it; remove one of them');
    expect(rejection(trigger({ dualityDieBonus: { die: 'hope', value: 101 } }))).toBe('/rollTriggers/0/dualityDieBonus/value: A Duality die bonus must be a whole number from 1 to 100');
    expect(rejection(trigger({ containsDie: 0 }))).toBe('/rollTriggers/0/containsDie: containsDie must be a whole number from 1 to 1000');
    // G2c converts hostRollAction (beside reroll duality only) and halfProficiencyDamage.
    expect(rejection(trigger({ reroll: 'hope', hostRollAction: true }))).toMatch(/^\/rollTriggers\/0\/hostRollAction: v1 rerolls a posted roll on the host only/);
    // I4b converts damageDice and damageDiceBelow (selectDice + editDice).
    expect(rejection(trigger({ damageDice: 'reroll', damageDiceBelow: 3 }))).toBe('converted');
  });
});

/** A sheet with one feature (v1, or converted to v2) and its runtime source. */
function featureSheet(automation: Automation, v2: boolean, setup: (c: CharacterSheet) => void = () => undefined) {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 5; c.hope.slots = 6;
  c.features = [{ source: 'Class', name: 'Trick', text: '', automation: (v2 ? convert(automation) : automation) as Automation }];
  setup(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function eventRoll(c: CharacterSheet, m: RollMessage) {
  return postedRoll(c, m)!;
}

describe('G2a runtime posted-roll operations', () => {
  const edit = (where: string, extra: Record<string, unknown> = {}): V2Automation => ({ rules: [{ id: 'e', label: 'E',
    trigger: { type: 'roll', phase: 'after', on: 'damage', activation: 'optional' },
    steps: [{ type: 'editDice', roll: { expr: 'event.roll' }, operation: 'reroll', where: { expr: where }, ...extra }] }] } as V2Automation);
  const damage = message({ kind: 'plain', source: 'damage', expression: '3d6kh2', rolls: [1, 6, 2], total: 8,
    breakdown: [{ label: 'Damage', expression: '3d6kh2', rolls: [1, 6, 2], total: 8 }] });

  async function run(automation: V2Automation, m: RollMessage, rolled: (sides: number) => number = () => 1) {
    const c = emptyCharacter('Hero');
    const source: RuntimeSource = { key: 'src', kind: 'feature', id: 'x', name: 'X', category: 'classes', automation };
    const ctx: RuntimeContext = { ...sheetContext(c, { sources: [source] }), rollDie: rolled };
    return runRule(ctx, source, automation.rules[0].id, { roll: eventRoll(c, m).roll });
  }

  it('selects dice of the posted roll, kept and dropped alike, and leaves the faces to the host', async () => {
    const result = await run(edit('die.face < 3'), damage, () => { throw new Error('The run must not roll'); });
    expect(result.status === 'completed' && result.operations).toEqual([
      { type: 'editDice', source: 'src', from: 'event-roll', operation: 'reroll', dice: [0, 2] }]);
    const faces = await run({ rules: [{ ...edit('true').rules[0], condition: { expr: 'contains(event.roll.faces, 1)' } }] }, damage);
    expect(faces.status).toBe('completed');
    expect((await run({ rules: [{ ...edit('true').rules[0], condition: { expr: 'contains(event.roll.faces, 5)' } }] }, damage)).status).toBe('skipped');
  });

  it('fails an edit of the posted roll that binds a result, removes dice, selects nothing or a Duality die', async () => {
    const failure = (result: Awaited<ReturnType<typeof run>>) => result.status === 'failed' ? result.diagnostics[0].message : result.status;
    expect(failure(await run(edit('true', { as: 'edited' }), damage)))
      .toBe('The host applies dice edits of the posted roll, so their result is not available to later steps');
    expect(failure(await run({ rules: [{ ...edit('true').rules[0], steps: [{ ...edit('true').rules[0].steps[0], operation: 'remove' }] }] } as V2Automation, damage)))
      .toBe('Dice cannot be removed from a posted roll');
    expect(failure(await run(edit('die.face > 6'), damage))).toBe('No die of the posted roll matches this edit');
    const duality = { rules: [{ ...edit('true').rules[0], trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional' } }] } as V2Automation;
    expect(failure(await run(duality, message()))).toBe('Die 0 is the Hope die; edit Duality dice with dualityDice');
  });

  it('offers only the dice the host edits: no Combo Strike or subtracted dice, and doubles exactly one die', async () => {
    const failure = async (automation: V2Automation, m: RollMessage) => {
      const result = await run(automation, m);
      return result.status === 'failed' ? result.diagnostics[0].message : result.status;
    };
    const combo = message({ kind: 'plain', source: 'damage', expression: '1d8+2d6', rolls: [5, 3, 1], total: 9,
      breakdown: [{ label: 'Damage', expression: '1d8', rolls: [5], total: 5 }, { label: 'Combo Strike (d6)', expression: '2d6', rolls: [3, 1], total: 4 }] });
    expect(await failure(edit('die.sides == 6'), combo)).toBe('Combo Dice cannot be modified.');
    expect(await failure(edit('die.pool == "damage"'), combo)).toBe('completed');
    const subtracted = message({ kind: 'plain', source: 'damage', expression: '1d8-1d6', rolls: [5, -3], total: 2,
      breakdown: [{ label: 'Damage', expression: '1d8-1d6', rolls: [5, -3], total: 2 }] });
    expect(eventRoll(emptyCharacter('Hero'), subtracted).roll.dice.map(die => die.pool)).toEqual(['damage', 'subtracted']);
    expect(await failure(edit('true'), subtracted)).toBe('Die 1 is subtracted from the roll and cannot be edited');
    const doubled = (where: string) => ({ rules: [{ ...edit(where).rules[0], steps: [{ ...edit(where).rules[0].steps[0], operation: 'double' }] }] }) as V2Automation;
    expect(await failure(doubled('true'), damage)).toBe('Doubling edits exactly one die of the posted roll; this edit selects 3');
    expect(await failure(doubled('die.face == 6'), damage)).toBe('completed');
  });

  it('fails an edit of the event roll inside a template, which the host would not authorize', async () => {
    const automation = { rules: [{ id: 'e', label: 'E', trigger: { type: 'roll', phase: 'after', on: 'damage', activation: 'optional' },
      steps: [{ type: 'call', template: 'edit', args: { target: { expr: 'event.roll' } } }] }] } as V2Automation;
    const c = emptyCharacter('Hero');
    const source: RuntimeSource = { key: 'src', kind: 'feature', id: 'x', name: 'X', category: 'classes', automation };
    const ctx: RuntimeContext = { ...sheetContext(c, { sources: [source] }), templates: [{ id: 'edit', parameters: { target: 'roll' },
      steps: [{ type: 'editDice', roll: { expr: 'params.target' }, operation: 'reroll', where: { expr: 'true' } }] }] };
    const result = await runRule(ctx, source, 'e', { roll: eventRoll(c, damage).roll });
    expect(result.status === 'failed' && result.diagnostics[0].message)
      .toBe('The host applies dice edits of the roll in chat only from a rule\'s own steps, not from a template');
  });

  it('reads Help Ally\'s stored dropped dice and every face of the message', () => {
    const help = message({ expression: '1d12+1d12+2+1d6+1d6', rolls: [9, 4, 4, 2], total: 19,
      breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [9], total: 9 }, { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 },
        { label: 'Modifier', expression: '2', rolls: [], total: 2 },
        { label: 'Advantage', expression: '1d6', rolls: [4], total: 4, dropped: [] } as RollMessage['breakdown'] extends (infer D)[] | undefined ? D : never,
        { label: 'Help - Ally', expression: '1d6', rolls: [2], total: 0, dropped: [0] } as RollMessage['breakdown'] extends (infer D)[] | undefined ? D : never] });
    expect(eventRoll(emptyCharacter('Hero'), help).roll.dice.map(die => die.kept)).toEqual([true, true, true, false]);
    const odd = message({ kind: 'plain', source: 'damage', expression: '1d8', rolls: [3, 7], total: 3,
      breakdown: [{ label: 'Damage', expression: '1d8', rolls: [3, 7], total: 3 }] });
    const roll = eventRoll(emptyCharacter('Hero'), odd).roll;
    expect([roll.dice.length, roll.faces]).toEqual([1, [3, 7]]);
    const bare = message({ breakdown: undefined, expression: '1d12+1d12+1d6', rolls: [9, 4, 6], total: 19 });
    expect(eventRoll(emptyCharacter('Hero'), bare).roll.faces).toEqual([9, 4, 6]);
  });

  it('fails Duality dice changes on a roll without Duality dice and checks an after-roll bonus', async () => {
    const after = (step: Record<string, unknown>): V2Automation => ({ rules: [{ id: 'd', label: 'D',
      trigger: { type: 'roll', phase: 'after', on: 'any', activation: 'optional' }, steps: [{ type: 'dualityDice', ...step }] }] } as V2Automation);
    const failure = async (step: Record<string, unknown>, m: RollMessage) => {
      const result = await run(after(step), m);
      return result.status === 'failed' ? result.diagnostics[0].message : result.status;
    };
    expect(await failure({ operation: 'swap' }, damage)).toBe('swap changes the Duality dice, and this roll has none');
    expect(await failure({ operation: 'repeat', die: 'duality' }, damage)).toBe('Only a Duality roll can be repeated');
    expect(await failure({ operation: 'bonus', die: 'hope', value: { expr: '0' } }, message())).toBe('A Duality die bonus after the roll must be a whole number from 1 to 100');
    expect(await failure({ operation: 'bonus', die: 'hope', value: { expr: '1 + 1' } }, message())).toBe('completed');
  });
});

describe('G2a batch roll reference', () => {
  const swap: V2Automation = { rules: [{ id: 's', label: 'S', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional' },
    steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }, { type: 'dualityDice', operation: 'swap' }] }] };
  const options = (ref?: PostedRollRef) => ({
    actor: 'self', actors: { self: 'hero' }, source: { key: 'src', kind: 'feature' as const, id: 'x', name: 'X', category: 'classes', automation: swap },
    rule: 's', ...ref && { roll: ref } });

  async function completed(automation: V2Automation, m: RollMessage) {
    const c = emptyCharacter('Hero');
    c.hope.on = 3;
    const source: RuntimeSource = { key: 'src', kind: 'feature', id: 'x', name: 'X', category: 'classes', automation };
    const ctx = sheetContext(c, { sources: [source] });
    const result = await runRule(ctx, source, automation.rules[0].id, { roll: postedRoll(c, m)!.roll });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    return { before: ctx.state, result };
  }

  it('names the posted roll for every after-roll run and needs it for posted-roll changes', async () => {
    const m = message();
    const { before, result } = await completed(swap, m);
    const ref = postedRoll(emptyCharacter('Hero'), m)!.ref;
    expect(buildBatch(before, result, options(ref)).roll).toEqual({ id: m.id, ts: m.ts, rolls: [8, 4], total: 14 });
    expect(() => buildBatch(before, result, options())).toThrow('Changes to a roll in chat need the roll they change.');
    const spendOnly = { ...result, operations: result.operations.filter(op => op.type === 'spend') };
    // G2b: an after-roll run names its roll even without a change of it, so the host records the rule's per-roll claim.
    expect(buildBatch(before, spendOnly, options(ref)).roll).toEqual({ id: m.id, ts: m.ts, rolls: [8, 4], total: 14 });
    expect(buildBatch(before, spendOnly, options()).roll).toBeUndefined();
    const repeat = { ...result, operations: [...spendOnly.operations, { type: 'dualityDice', source: 'src', operation: 'repeat', die: 'duality' }] };
    expect(() => buildBatch(before, repeat, options(ref))).toThrow(/posted by the roll owner/);
  });

  it('addresses the faces of the roll message, not the reconstructed dice', async () => {
    const m = message({ kind: 'plain', source: 'damage', expression: '1d8+2+1d6', rolls: [3, 1], total: 6,
      breakdown: [{ label: 'Flat', expression: '2', rolls: [], total: 2 }, { label: 'Odd', expression: '5', rolls: [9], total: 9 },
        { label: 'Damage', expression: '1d8+1d6', rolls: [3, 1], total: 4 }] });
    const reroll: V2Automation = { rules: [{ id: 's', label: 'S', trigger: { type: 'roll', phase: 'after', on: 'damage', activation: 'optional' },
      steps: [{ type: 'editDice', roll: { expr: 'event.roll' }, operation: 'reroll', where: { expr: 'die.sides == 6' } }] }] };
    const { before, result } = await completed(reroll, m);
    expect(result.operations[0].dice).toEqual([1]);
    const ref = postedRoll(emptyCharacter('Hero'), m)!.ref;
    expect(ref.dice).toEqual([1, 2]);
    expect(buildBatch(before, result, { ...options(ref), source: { ...options().source, automation: reroll } }).operations[0].dice).toEqual([2]);
  });
});

// ---- end-to-end entry parity ----

const LUCKY: Weapon = { name: 'Axe of Fortunis', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '1d10+2', hands: 2, tier: 3 };

interface RerollCase {
  id: string;
  /** Places the source on a sheet; `automation` is v1 or converted. */
  place: (c: CharacterSheet, automation: Automation) => void;
  automation: () => Automation;
  category: Category;
  message: () => RollMessage;
  /** A roll the trigger is not offered on. */
  other: () => RollMessage;
}

const attack = (extra: Partial<RollMessage> = {}) => message({ label: 'Attack', source: 'attack,action,trait:Strength', weapon: LUCKY.name, ...extra });
const REROLLS: RerollCase[] = [
  ...([['ancestries.json', 'gnome', 'Finesse'], ['ancestries.json', 'katari', 'Agility']] as const).map(([file, id, trait]) => ({
    id, category: 'ancestries' as Category, automation: () => entry(file, id).features![0].automation!,
    place: (c: CharacterSheet, automation: Automation) => { c.heritage = [{ source: 'Ancestry', name: entry(file, id).features![0].name, text: '', automation }]; },
    message: () => message({ label: trait, source: `trait:${trait},action` }), other: () => message({ label: 'Presence', source: 'trait:Presence,action' }) })),
  { id: 'birdfolk', category: 'ancestries', automation: () => entry('ancestries.json', 'birdfolk').features![0].automation!,
    place: (c, automation) => { c.heritage = [{ source: 'Ancestry', name: entry('ancestries.json', 'birdfolk').features![0].name, text: '', automation }]; },
    message: () => attack(), other: () => message() },
  { id: 'fairy-silk-robes', category: 'armor', automation: () => entry('armor.json', 'fairy-silk-robes').automation!,
    place: (c, automation) => { c.activeArmor = { name: 'Fairy Silk Robes', score: 3, major: 5, severe: 11, tier: 1, automation }; },
    message: () => message({ label: 'Agility Reaction', source: 'trait:Agility,reaction' }), other: () => message() },
  ...(['axe-of-fortunis', 'bladed-star'] as const).map(id => ({ id, category: 'weapons' as Category,
    automation: () => entry('weapons.json', id).automation!,
    place: (c: CharacterSheet, automation: Automation) => { c.activeWeapons.push({ ...LUCKY, name: entry('weapons.json', id).name, automation }); },
    message: () => attack({ weapon: entry('weapons.json', id).name }), other: () => message() })),
];

afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals(); });

function sheetWith(test: RerollCase, v2: boolean): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 5; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  c.armorTrack = { ...c.armorTrack, slots: 3, on: 0 };
  const v1 = test.automation();
  test.place(c, v2 ? convert(v1, test.category) as unknown as Automation : v1);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

function shapeOf(request: RollRequest) {
  return { label: request.label, expression: request.expression, source: request.source, kind: request.kind, weapon: request.weapon,
    contributions: request.contributions?.map(part => [part.label, part.expression]) };
}

/** v2: the real sheet's chat-card control, the committed spends, and the repeat the sheet posts after the commit. */
async function v2Reroll(test: RerollCase, m: RollMessage) {
  installFakeDom();
  const c = sheetWith(test, true);
  const bus = new SheetBus();
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  renderSheetView({ character: c, bus, onRoll: roll => { rolls.push(roll); return true; }, onV2Commit: commit });
  await settle();
  const [action] = await bus.v2RollActions!(m);
  if (!action) return undefined;
  const button = (action.element as unknown as FakeElement).buttons()[0];
  const label = button.text().replace(/ \([^)]*\)$/, '');
  const random = vi.spyOn(Math, 'random').mockReturnValue(0.5);
  await button.click();
  await settle();
  random.mockRestore();
  const run = commit.mock.calls[0]?.[0].runs[0];
  const cost: Record<string, number> = {};
  for (const op of run?.result.operations ?? []) {
    const track = (op.resource as { resource?: { track?: string } } | undefined)?.resource?.track;
    if (op.type === 'spend' && track) cost[track] = op.amount as number;
  }
  return { label, blocked: button.disabled ? button.title : null, cost, request: rolls[0] && shapeOf(rolls[0]),
    batched: run?.result.operations.map(op => op.type) ?? [], roll: run?.roll };
}

/** What v1's chat card offered, charged and posted for each reroll (v1 retired, task M2). */
const hopeDieReroll = (name: string, label: string, weapon?: string) => ({ label: `${name}: reroll Hope Die`, blocked: null, cost: { hope: 2 },
  request: { label: `${label} - ${name}: reroll Hope Die`, expression: '1d12', source: 'reroll', ...weapon && { weapon } } });
const dualityParts = [['Hope die', '1d12'], ['Fear die', '1d12'], ['Agility', '2']];
const V1_REROLLS: Record<string, unknown> = {
  gnome: hopeDieReroll('Nimble Fingers', 'Finesse'),
  katari: hopeDieReroll('Feline Instincts', 'Agility'),
  birdfolk: hopeDieReroll('Hawkeye', 'Attack', 'Axe of Fortunis'),
  'fairy-silk-robes': { label: "Trickster's Step: reroll with advantage", blocked: null, cost: { armor: 1 },
    request: { label: "Agility Reaction - Trickster's Step: reroll with advantage", expression: '1d12+1d12+2+1d6', source: 'trait:Agility,reaction,reroll',
      kind: 'duality', contributions: [...dualityParts, ['Advantage - Fairy Silk Robes', '1d6']] } },
  'axe-of-fortunis': { label: 'Lucky: reroll the failed attack', blocked: null, cost: { stress: 1 },
    request: { label: 'Attack - Lucky: reroll the failed attack', expression: '1d12+1d12+2', source: 'attack,action,trait:Strength,reroll',
      kind: 'duality', weapon: 'Axe of Fortunis', contributions: dualityParts } },
  'bladed-star': { label: 'Rebounding: reroll with disadvantage', blocked: null, cost: {},
    request: { label: 'Attack - Rebounding: reroll with disadvantage', expression: '1d12+1d12+2-1d6', source: 'attack,action,trait:Strength,reroll',
      kind: 'duality', weapon: 'Bladed Star', contributions: [...dualityParts, ['Disadvantage - Bladed Star', '-1d6']] } },
};

describe('G2a entry parity: rerolls on the real sheet and chat card', () => {
  it.each(REROLLS.map(test => [test.id, test] as const))('%s offers, charges and posts the reroll v1 did', async (_id, test) => {
    const m = test.message();
    const v2 = (await v2Reroll(test, m))!;
    const v1 = V1_REROLLS[test.id] as { label: string; blocked: string | null; cost: Record<string, number>; request: unknown };
    expect(v2.batched.filter(type => type !== 'use')).toEqual(Object.keys(v1.cost).map(() => 'spend'));
    // The repeat is not a change of the posted roll; the run still names the roll for its per-roll claim (G2b).
    expect(v2.roll).toEqual(expect.objectContaining({ id: m.id, ts: m.ts }));
    expect({ label: v2.label, blocked: v2.blocked, cost: v2.cost, request: v2.request }).toEqual(v1);
    expect(await v2Reroll(test, test.other())).toBeUndefined();
  });

  it('faerie (any audience) charges 3 Hope and repeats the roll in the converted rule', async () => {
    const feature = entry('ancestries.json', 'faerie').features![0];
    const m = message({ label: 'Instinct', source: 'trait:Instinct,action' });
    const c2 = featureSheet(feature.automation!, true);
    const source = sheetSources(c2).sources[0];
    const result = await runRule(sheetContext(c2, { sources: [source] }), source, 'trigger-reroll', { roll: postedRoll(c2, m)!.roll });
    expect(result.status === 'completed' && result.operations.filter(op => op.type !== 'use').map(op => [op.type, op.amount ?? op.operation]))
      .toEqual([['spend', 3], ['dualityDice', 'repeat']]);
    expect(source.automation.rules.find(item => item.id === 'trigger-reroll')!.trigger).toMatchObject({ audience: 'any' });
  });
});

interface SwapCase { id: string; v1: () => Automation; category: Category; key: string; setup: (c: CharacterSheet, v2: boolean, automation: Automation) => void; blocked: (c: CharacterSheet) => void }
const nemesis = () => entry('classes.json', 'guardian-vengeance-mastery').features![0];
const arcana = () => entry('domain-cards.json', 'arcana-touched');
const SWAPS: SwapCase[] = [
  { id: 'guardian-vengeance-mastery', key: 'feat:Nemesis', category: 'classes', v1: () => nemesis().automation!,
    setup: (c, _v2, automation) => {
      c.features = [{ source: 'Class', name: nemesis().name, text: '', automation }];
      c.effects = [{ id: 'prioritized', name: 'Prioritized', kind: 'buff', until: 'manual', source: 'Nemesis', key: 'Prioritized' } as unknown as CharacterSheet['effects'][number]];
    },
    blocked: c => { c.effects = []; } },
  { id: 'arcana-touched', key: 'card:Arcana-Touched', category: 'domain-cards', v1: () => arcana().automation!,
    setup: (c, _v2, automation) => {
      c.loadout = ['Arcana-Touched', 'Rune Ward', 'Unleash Chaos', 'Wall Walk'].map(name => ({ name, level: 1, domain: 'Arcana', type: 'Spell' as const, recall: 0, text: '',
        ...name === 'Arcana-Touched' && { automation } }));
    },
    blocked: c => { c.loadout = c.loadout.slice(0, 3); } },
];

function swapSheet(test: SwapCase, v2: boolean, blocked = false) {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  const v1 = test.v1();
  test.setup(c, v2, v2 ? convert(v1, test.category) as unknown as Automation : v1);
  if (blocked) test.blocked(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

describe('G2a entry parity: Duality swaps through to the host batch', () => {
  const rolls = [message(), message({ rolls: [5, 5], breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [5], total: 5 },
    { label: 'Fear die', expression: '1d12', rolls: [5], total: 5 }], total: 12 }), message({ label: 'Attack', source: 'attack,action,trait:Strength' })];

  // The rolls v1 offered each swap on, unblocked and blocked: only different Hope and Fear dice, Nemesis only on an attack
  // (v1 retired, task M2).
  const V1_OFFERED: Record<string, boolean[][]> = {
    'guardian-vengeance-mastery': [[false, false, true], [false, false, false]],
    'arcana-touched': [[true, false, true], [false, false, false]],
  };

  it.each(SWAPS.map(test => [test.id, test] as const))('%s offers the swap on the rolls v1 did and sends the host the same change', async (_id, test) => {
    for (const [b, blocked] of [false, true].entries())
      for (const [i, m] of rolls.entries()) {
        const offered1 = V1_OFFERED[test.id][b][i];
        const c2 = swapSheet(test, true, blocked);
        const source = sheetSources(c2).sources.find(item => item.automation.rules.some(rule => rule.steps.some(step => step.type === 'dualityDice')))!;
        const rule = source.automation.rules.find(item => item.steps.some(step => step.type === 'dualityDice'))! as Rule;
        const ctx = sheetContext(c2, { sources: sheetSources(c2).sources });
        const posted = postedRoll(c2, m)!;
        const views = await rollTriggerViews(ctx, sheetSources(c2).sources, posted.roll, posted.meta, () => ({ actor: 'Hero' }));
        const offered2 = views.some(view => view.rule.id === rule.id && !view.blocker);
        expect(offered2, `${test.id} ${m.source} ${m.rolls} blocked=${blocked}`).toBe(offered1);
        if (!offered2) continue;
        const result = await runRule(ctx, source, rule.id, { roll: posted.roll });
        if (result.status !== 'completed') continue;
        const batch = buildBatch(ctx.state, result, { actor: ctx.actor, actors: { [ctx.actor]: 'hero' }, source, sources: sheetSources(c2).sources,
          rule: rule.id, roll: posted.ref });
        expect([batch.operations.filter(op => op.type !== 'use'), batch.roll]).toEqual([[{ type: 'dualityDice', source: source.key, operation: 'swap' }],
          { id: m.id, ts: m.ts, rolls: m.rolls, total: m.total }]);
      }
  });

  it('matches the shared host fixture: the converted Nemesis rule and the batch the host applies', async () => {
    const fixture = JSON.parse(readFileSync(parityFixture, 'utf8')) as { nemesis: { automation: unknown; batch: { rule: string; operations: unknown[] } } };
    // Task TX3a: converted with the texts the maintained Nemesis shows (a Vengeance subclass feature).
    expect(convertedFor(nemesis().automation, 'classes', { source: 'Nemesis', origin: 'Vengeance' })).toEqual(fixture.nemesis.automation);
    const c = swapSheet(SWAPS[0], true);
    const source = sheetSources(c).sources[0];
    const ctx = sheetContext(c, { sources: [source] });
    const result = await runRule(ctx, source, fixture.nemesis.batch.rule, { roll: postedRoll(c, message({ source: 'attack,action,trait:Strength' }))!.roll });
    expect(result.status === 'completed' && result.operations.map(op => ({ ...op, source: 'nemesis' })))
      .toEqual(fixture.nemesis.batch.operations);
  });
});

