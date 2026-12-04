// I4b: v1/v2 parity of the dice fields I4b converts, on the real sheet, chat card and roll dialog. Each maintained v1 row's
// conversion is played on the real sheet (the v2 chat card button with the selectDice picker, the roll dialog's v2 options); what
// the player sees, picks and pays, and what reaches the host, is asserted as what v1's own code produced (v1 retired, task M2:
// the v1 side is kept as literals). The host side (the same picked dice edited
// by v1's editDamageDice and WarriorAutomation and by the v2 batch) is AutomationBatchI4bTest.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { FakeElement, installFakeDom, openDialog, settle } from '../automation-v2/test-dom';
import type { Automation as V2Automation, Category, Step } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type Weapon } from './data';
import { derivedStats } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import type { Automation, RollTrigger } from '../automation-v2/v1-types';

import { convertedFor } from '../automation-v2/test-texts';
type Row = Record<string, unknown>;
type Entry = Row & { id: string; features?: { name: string; automation?: Automation }[]; automation?: Automation };

function entry(file: string, id: string): Entry {
  const found = (JSON.parse(v1CatalogText(file)).entries as Entry[]).find(item => item.id === id);
  if (!found) throw new Error(`Missing ${file} ${id}`);
  return found;
}

function converted(automation: Automation, category: Category): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, entries: [{ id: 'host', name: 'Host', automation }] })
    .entries[0].automation as unknown as Automation;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

let nextId = 1;
function message(extra: Partial<RollMessage>): RollMessage {
  const id = nextId++;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', actorId: 'hero', expression: '', rolls: [], total: 0, ...extra };
}

/** A magic damage roll: two kept d8s, a keep-highest pair, a Combo Strike die and a flat bonus. */
const magicDamage = () => message({ kind: 'plain', label: 'Staff damage (magic)', source: 'damage,magicdamage', weapon: 'Staff',
  expression: '2d8+2d6kh1+1d6+3', rolls: [1, 7, 2, 5, 2], total: 17,
  breakdown: [{ label: 'Staff', expression: '2d8+2d6kh1', rolls: [1, 7, 2, 5], total: 13 },
    { label: 'Combo Strike (d6)', expression: '1d6', rolls: [2], total: 2 }, { label: 'Bonus', expression: '3', rolls: [], total: 3 }] });
/** A physical damage roll without a die below 3, outside the Combo die. */
const highDamage = () => message({ kind: 'plain', label: 'Sword damage', source: 'damage,physicaldamage', weapon: 'Sword',
  expression: '1d8+1d6', rolls: [6, 1], total: 7,
  breakdown: [{ label: 'Sword', expression: '1d8', rolls: [6], total: 6 }, { label: 'Combo Strike (d6)', expression: '1d6', rolls: [1], total: 1 }] });
/** An attack: Hope 3, Fear 9, a subtracted disadvantage die and a flat bonus. */
const attack = () => message({ kind: 'duality', label: 'Attack', source: 'attack,action,trait:Strength', weapon: 'Sword',
  expression: '1d12+1d12-1d6+2', rolls: [3, 9, -4], total: 10, outcome: 'fear',
  breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [3], total: 3 }, { label: 'Fear die', expression: '1d12', rolls: [9], total: 9 },
    { label: 'Disadvantage', expression: '-1d6', rolls: [-4], total: -4 }, { label: 'Strength', expression: '2', rolls: [], total: 2 }] });

interface DiceCase {
  id: string;
  category: Category;
  automation: () => Automation;
  place: (c: CharacterSheet, automation: Automation, v2: boolean) => void;
  /** Which dice to pick, by their position in the dialog. */
  picks: number[];
}

const feature = (file: string, id: string, name: string) => () => entry(file, id).features!.find(item => item.name === name)!.automation!;
const asFeature = (name: string) => (c: CharacterSheet, automation: Automation) => {
  c.features = [{ source: 'Class', name, text: '', automation }];
};

const CASES: DiceCase[] = [
  { id: 'not-good-enough', category: 'domain-cards', automation: () => entry('domain-cards.json', 'not-good-enough').automation!, picks: [0, 1],
    place: (c, automation) => { c.loadout = [{ name: 'Not Good Enough', level: 1, domain: 'Blade', type: 'Ability', recall: 1, text: '', automation }]; } },
  { id: 'manipulate-magic', category: 'classes', automation: feature('classes.json', 'sorcerer-primal-origin-foundation', 'Manipulate Magic'), picks: [1],
    place: asFeature('Manipulate Magic') },
  { id: 'volatile-magic', category: 'classes', automation: feature('classes.json', 'sorcerer', 'Volatile Magic'), picks: [0, 2],
    place: asFeature('Volatile Magic') },
  // Fearsome Attack's own automation (its subclass card stays v1 for Deathless Embrace's patronDice); Favor declared as a resource.
  { id: 'fearsome-attack', category: 'classes', picks: [3],
    automation: () => ({ ...feature('classes.json', 'warlock-pact-of-the-wrathful-mastery', 'Fearsome Attack')(),
      resources: [{ id: 'favor', label: 'Favor', initial: 2, max: 10 }] } as Automation),
    place: asFeature('Fearsome Attack') },
];

function sheet(test: DiceCase, v2: boolean): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 5; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  const v1 = test.automation();
  test.place(c, v2 ? converted(v1, test.category) : v1, v2);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** What a dice dialog shows and what the player picks in it. */
async function pick(body: FakeElement, picks: number[]) {
  const dialog = openDialog(body)!;
  const buttons = dialog.querySelectorAll('button.roll-die');
  const shown = { title: dialog.querySelector('h4')?.text(), prompt: dialog.querySelector('p.muted')?.text(),
    dice: buttons.map(button => [button.ariaLabel, button.text(), button.className]) };
  for (const index of new Set(picks.map(index => index % buttons.length))) await buttons[index].click();
  await dialog.buttons('Apply')[0].click();
  await settle();
  return shown;
}

/** v2: the sheet's chat card button runs the converted rule; its dice picker and the committed batch run. */
async function v2Play(test: DiceCase, m: RollMessage) {
  const { body } = installFakeDom();
  const c = sheet(test, true);
  const bus = new SheetBus();
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  renderSheetView({ character: c, bus, onRoll: () => true, onV2Commit: commit });
  await settle();
  const actions = await bus.v2RollActions!(m);
  const button = actions.flatMap(action => (action.element as unknown as FakeElement).buttons()).find(item => !item.disabled);
  if (!button) return { offered: false };
  void button.click();
  await settle();
  const shown = await pick(body, test.picks);
  const run = commit.mock.calls[0]?.[0].runs[0];
  const edit = run?.result.operations.find(op => op.type === 'editDice');
  const cost: Record<string, number> = {};
  for (const op of run?.result.operations ?? []) {
    // A core track is {resource: {track}}, a source resource {resource: {source, resource}} or a pool {resource: {pool}}.
    const ref = (op.resource as { resource?: Record<string, unknown> } | undefined)?.resource ?? {};
    const key = [ref.track, ref.resource, ref.pool].find((value): value is string => typeof value === 'string')?.replace(/^.*:/, '');
    if (op.type === 'spend' && key) cost[key] = op.amount as number;
  }
  return { offered: true, ...shown, operation: edit?.operation,
    dice: (edit?.dice as number[] | undefined)?.map(index => run!.roll!.dice![index]), cost };
}

// ---- what v1 produced (v1 retired, task M2) ----
const notOffered = { offered: false };
const rerollAny = (title: string, dice: number[], cost: Record<string, number>) => ({ offered: true, title,
  prompt: 'Select any number of damage dice to reroll. New results replace the selected dice, even if lower.', dice, operation: 'reroll', cost });
const doubleOne = (dice: number[]) => ({ offered: true, title: 'Manipulate Magic: double a die', prompt: 'Select one damage die to double its value.',
  dice, operation: 'double', cost: { stress: 1 } });
/** Per case and roll (by label): what v1's chat card offered, its dialog showed, the picked dice the host got and the cost. */
const V1_DICE: Record<string, Record<string, unknown>> = {
  'not-good-enough': { 'Staff damage (magic)': { offered: true, title: 'Not Good Enough: reroll 1s and 2s',
    prompt: 'Select any number of damage dice below 3 to reroll. New results replace the selected dice, even if lower.', dice: [0, 2],
    operation: 'reroll', cost: {} }, 'Sword damage': notOffered, Attack: notOffered },
  'manipulate-magic': { 'Staff damage (magic)': doubleOne([1]), 'Sword damage': notOffered, Attack: notOffered },
  'volatile-magic': { 'Staff damage (magic)': rerollAny('Volatile Magic', [0, 2], { hope: 3 }), 'Sword damage': notOffered, Attack: notOffered },
  'fearsome-attack': { 'Staff damage (magic)': rerollAny('Fearsome Attack', [3], { favor: 1 }),
    'Sword damage': rerollAny('Fearsome Attack', [0], { favor: 1 }), Attack: notOffered },
};
const V1_MAXIMIZED: Record<string, unknown> = {
  'manipulate-magic': doubleOne([0]),
  'fearsome-attack': rerollAny('Fearsome Attack', [0], { favor: 1 }),
};
const V1_CHARM = { title: 'Use foraged luck charm: reroll a die', prompt: 'Select one die to reroll, keeping the new result.' };
/** The dice v1 sent the host for the picked subtracted (Attack) and Combo Strike (magic damage) die. */
const V1_CHARM_PICKED: Record<string, number[]> = { Attack: [2], 'Staff damage (magic)': [4] };
/** v1 offered Weapon Specialist on a Slayer Dice attack with a 1 only: not without a 1, off an attack or without the pool note. */
const V1_SPECIALIST_OFFERED = [true, false, false, false];
const proficiencyDice = ['Sword damage (Proficiency 3)', '3d8', [{ label: 'Base Proficiency', impact: '3 dice' }]];
const V1_SLAYER_REQUEST = { label: 'Sword damage', expression: '3d8+1d6', contributions: [proficiencyDice,
  ['Class - Trick - Slayer Dice', '0+1d6', [{ label: 'Dice resource', impact: 'slayer-dice' }]]] };
const V1_RAPTOR_REQUEST = { label: 'Sword damage', expression: '3d8', damageRules: { rerollBelow: 3 }, contributions: [proficiencyDice,
  ['Class - Trick - Deadly Raptor: reroll dice below Proficiency', '0', []]] };

describe('I4b damageDice and damageDiceBelow: the chat card dice dialog through to the host', () => {
  it.each(CASES.map(test => [test.id, test] as const))('%s offers, shows, picks and pays the same in v1 and v2', async (_id, test) => {
    for (const m of [magicDamage(), highDamage(), attack()]) {
      const v2 = await v2Play(test, m);
      expect(v2, `${test.id} on ${m.label}`).toEqual(V1_DICE[test.id][m.label!]);
    }
  });

  it('never shows the Combo Strike die and hides Not Good Enough without a die below 3 (v1 parity)', async () => {
    const shown = await v2Play(CASES[0], magicDamage());
    expect(shown).toMatchObject({ offered: true, dice: [0, 2] });
    expect(((shown as { dice?: unknown }).dice)).toEqual([0, 2]);
    expect((await v2Play(CASES[0], highDamage())).offered).toBe(false);
  });

  it('never offers a die a feature maximized (task H1), which v1 never lists either', async () => {
    // The weapon entry carries an option tag and one maximized d8 (a constant of its expression, listed after the faces).
    const maximized = () => message({ kind: 'plain', label: 'Staff damage (magic)', source: 'damage,magicdamage', weapon: 'Staff',
      expression: '1d8+8', rolls: [2], total: 10,
      breakdown: [{ label: 'Staff', expression: '1d8+8', rolls: [2], total: 10, option: 'option:feat:Trick:max', maximized: [8] } as never] });
    for (const test of [CASES[1], CASES[3]]) {
      const v2 = await v2Play(test, maximized());
      expect(v2).toEqual(V1_MAXIMIZED[test.id]);
      expect((v2 as { dice?: number[] }).dice).toEqual([0]);
    }
  });
});

// ---- Foraged Luck Charm (rerollAnyDie) ----

const charm = () => {
  const action = entry('consumables.json', 'foraged-charm').automation!.actions![0];
  return action.steps![0].effect! as unknown as Row & { rollTriggers: RollTrigger[] };
};

function charmSheet(v2: boolean): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  if (v2) {
    const automation = converted(entry('consumables.json', 'foraged-charm').automation!, 'consumables') as unknown as V2Automation;
    const apply = automation.rules[0].steps.find((step): step is Extract<Step, { type: 'applyEffect' }> => step.type === 'applyEffect')!;
    const { duration, ...effect } = apply.effect;
    c.effects = [{ ...effect, id: 'charm-1', until: duration, source: 'Foraged Luck Charm', sourceKey: 'item:Foraged Luck Charm' } as never];
  } else c.effects = [{ ...charm(), id: 'charm-1', until: 'manual', source: 'Foraged Luck Charm' } as never];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

describe('I4b rerollAnyDie (Foraged Luck Charm)', () => {
  async function v2Charm(m: RollMessage, picks: number[]) {
    const { body } = installFakeDom();
    const c = charmSheet(true);
    const bus = new SheetBus();
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    renderSheetView({ character: c, bus, onRoll: () => true, onV2Commit: commit });
    await settle();
    const button = (await bus.v2RollActions!(m)).flatMap(action => (action.element as unknown as FakeElement).buttons())
      .find(item => item.text().startsWith('Use foraged luck charm'))!;
    void button.click();
    await settle();
    const shown = await pick(body, picks);
    const run = commit.mock.calls[0][0].runs[0];
    return { ...shown, run, ops: run.result.operations.filter(op => ['editDice', 'dualityDice', 'removeEffect'].includes(op.type)) };
  }

  it('shows every die of any roll, Hope, Fear, Combo and subtracted dice included, as v1 does', async () => {
    for (const m of [attack(), magicDamage()]) {
      const { title, prompt, dice } = await v2Charm(m, [0]);
      expect({ title, prompt }).toEqual(V1_CHARM);
      expect(dice).toHaveLength((m.rolls as number[]).length);
    }
  });

  it('rerolls a picked Hope or Fear die with dualityDice and any other die (subtracted or Combo) with an anyPool edit', async () => {
    const hope = await v2Charm(attack(), [0]);
    expect(hope.ops.map(op => [op.type, op.operation, op.die ?? op.dice])).toEqual([['dualityDice', 'reroll', 'hope'], ['removeEffect', undefined, undefined]]);
    const fear = await v2Charm(attack(), [1]);
    expect(fear.ops[0]).toMatchObject({ type: 'dualityDice', operation: 'reroll', die: 'fear' });
    for (const [m, index] of [[attack(), 2], [magicDamage(), 4]] as const) {
      const other = await v2Charm(m, [index]);
      const edit = other.ops.find(op => op.type === 'editDice')!;
      expect(edit).toMatchObject({ operation: 'reroll', anyPool: true });
      expect((edit.dice as number[]).map(i => other.run.roll!.dice![i])).toEqual(V1_CHARM_PICKED[m.label!]);
    }
  });
});

// ---- Weapon Specialist (rerollResourceDice) ----

describe('I4b rerollResourceDice (Weapon Specialist)', () => {
  const specialist = feature('classes.json', 'warrior-call-of-the-slayer-specialization', 'Weapon Specialist');
  const slayerRoll = (faces: number[], source = 'attack,action,trait:Strength') => message({ kind: 'duality', label: 'Attack', source, weapon: 'Sword',
    expression: `1d12+1d12+${faces.length}d6`, rolls: [6, 8, ...faces], total: 14 + faces.reduce((a, b) => a + b, 0), outcome: 'fear',
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [6], total: 6 }, { label: 'Fear die', expression: '1d12', rolls: [8], total: 8 },
      { label: 'Slayer Dice', expression: `${faces.length}d6`, rolls: faces, total: faces.reduce((a, b) => a + b, 0),
        notes: [{ label: 'Dice resource', impact: 'slayer-dice' }] }] });

  function specialistSheet(v2: boolean, used = false) {
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.features = [{ source: 'Class', name: 'Weapon Specialist', text: '', automation: v2 ? converted(specialist(), 'classes') : specialist() }];
    if (used) c.usage['feat:Weapon Specialist'] = { used: 1, per: 'longRest' } as never;
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  async function v2Offer(m: RollMessage, used = false) {
    installFakeDom();
    const c = specialistSheet(true, used);
    const bus = new SheetBus();
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    renderSheetView({ character: c, bus, onRoll: () => true, onV2Commit: commit });
    await settle();
    const button = (await bus.v2RollActions!(m)).flatMap(action => (action.element as unknown as FakeElement).buttons())
      .find(item => item.text().startsWith('Reroll Slayer Dice'));
    if (!button) return undefined;
    await button.click();
    await settle();
    const run = commit.mock.calls[0][0].runs[0];
    return { ops: run.result.operations.map(op => op.type), dice: (run.result.operations.find(op => op.type === 'editDice')!.dice as number[]).map(i => run.roll!.dice![i]) };
  }

  it('is offered on exactly the rolls v1 offers it on and rerolls every pool die showing 1', async () => {
    const rolls = [slayerRoll([1, 4, 1]), slayerRoll([3, 4]), slayerRoll([1], 'trait:Agility,action'),
      { ...slayerRoll([1]), breakdown: slayerRoll([1]).breakdown!.map(detail => ({ ...detail, notes: [] })) }];
    // v1 offered it on a Slayer Dice roll with a die showing 1 only (v1 retired, task M2).
    for (const [i, m] of rolls.entries()) {
      const v2 = await v2Offer(m);
      expect(!!v2, `${m.source} ${String(m.rolls)}`).toBe(V1_SPECIALIST_OFFERED[i]);
    }
    expect(await v2Offer(slayerRoll([1, 4, 1]))).toEqual({ ops: ['use', 'editDice'], dice: [2, 4] });
    // v1 leaves it off the card once its long-rest use is spent.
    expect(await v2Offer(slayerRoll([1, 4, 1]), true)).toBeUndefined();
  });
});

// ---- the roll dialog: Slayer Dice (diceResource) and Deadly Raptor (rerollBelowProficiency) ----

const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '1d8', hands: 1, tier: 1 };

/** Plays one damage roll on the real sheet with every option row ticked; returns the request sent to the host. */
async function damageRoll(automation: Automation, v2: boolean, setup: (c: CharacterSheet) => void = () => undefined) {
  const { body } = installFakeDom();
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.proficiency.on = 3;
  // Task TX3a: the texts named as this row ("Trick", a class feature) shows them.
  c.features = [{ source: 'Class', name: 'Trick', text: '', automation: v2 ? convertedFor<Automation>(automation, 'classes', { source: 'Trick', origin: 'Class' }) : automation }];
  c.activeWeapons.push({ ...SWORD });
  setup(c);
  expect(syncAutomationState(c)).toBeUndefined();
  const rolls: RollRequest[] = [];
  const bus = new SheetBus();
  renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onV2Commit: async () => true,
    supportsDruidAutomation: () => true });
  await settle();
  expect(bus.damage?.('Sword', false)).toBe(true);
  await settle();
  const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
  for (const row of dialog.querySelectorAll('div.dh-roll-option-row')) {
    const box = row.querySelector('input[type="checkbox"]')!;
    if (!box.checked && !box.disabled) await box.toggle(true);
  }
  await settle();
  await dialog.buttons('Roll to chat')[0].click();
  await settle();
  const [request] = rolls;
  return { c, request: request && { label: request.label, expression: request.expression, damageRules: request.damageRules,
    contributions: request.contributions?.map(part => [part.label, part.expression, part.notes ?? []]) } };
}

describe('I4b roll options: dice of a pool and damage rerolls', () => {
  it('Slayer Dice: the converted option marks its dice with v1\'s "Dice resource" note', async () => {
    const slayer = entry('classes.json', 'warrior-call-of-the-slayer-foundation').features![0].automation! as Row;
    // The Slayer feature itself stays v1 (hopeReward, session dice); its options and pool convert on their own.
    const automation = { resources: [{ id: 'slayer-dice', label: 'Slayer Dice', initial: 2, max: 3 }],
      rollOptions: (slayer.rollOptions as Row[]).filter(option => option.roll === 'damage') } as unknown as Automation;
    const v2 = await damageRoll(automation, true);
    expect(v2.request).toEqual(V1_SLAYER_REQUEST);
    expect(v2.request!.contributions!.some(part => JSON.stringify(part[2]) === JSON.stringify([{ label: 'Dice resource', impact: 'slayer-dice' }]))).toBe(true);
  });

  it('Deadly Raptor: the weapon damage request carries damageRules.rerollBelow at the character\'s Proficiency, as v1', async () => {
    const druid = entry('classes.json', 'druid') as Row;
    const raptor = JSON.stringify(druid).match(/\{"id":"raptor"[^]*?"texts":\{"option":"[^"]*"\}\}/)![0];
    const automation = { rollOptions: [JSON.parse(raptor)] } as Automation;
    const v2 = await damageRoll(automation, true);
    expect(v2.request).toEqual(V1_RAPTOR_REQUEST);
    expect(v2.request!.damageRules).toEqual({ rerollBelow: derivedStats(v2.c).proficiency });
    expect(derivedStats(v2.c).proficiency).toBe(3);
  });
});
