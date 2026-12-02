// D2-c2: v1/v2 parity of the roll-option fields `linkedDamageTrait`, `linkedDamageMultiplier`, `allResourceDice` and `combo`
// on the real sheet and its roll dialogs, including composition with the D2-c1 outgoing damage fields.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import type { Category } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type Weapon } from './data';
import { advancementLeft } from './rules';
import type { Automation } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';


function converted(automation: Automation, category: Category = 'domain-cards'): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'host', name: 'Host', automation }] }).entries[0].automation as unknown as Automation;
}

const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '1d8', hands: 1, tier: 1 };

interface Hosts { combo?: boolean; multipliers?: boolean }

interface Spec {
  roll: 'attack' | 'damage';
  weapon?: Weapon;
  pool?: number;
  hosts?: Hosts;
  /** Option indexes to tick; every selectable option by default. */
  pick?: number[];
  quantity?: string;
  critical?: boolean;
  strength?: number;
}

/** Plays one roll with the given options and records everything a player can observe. */
async function play(options: object[], version: 1 | 2, spec: Spec) {
  const { body } = installFakeDom();
  const automation = { resources: [{ id: 'pool', label: 'Pool', initial: 0 }], rollOptions: options.map(option => ({ ...option })) } as unknown as Automation;
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.stress.on = 2; c.hope.slots = 6; c.stress.slots = 6;
  c.proficiency.on = 2;
  c.traits.find(trait => trait.name === 'Strength')!.mod = spec.strength ?? 3;
  c.loadout = [{ name: 'Ward', level: 1, domain: 'Splendor', type: 'Ability', recall: 0, text: '',
    automation: version === 1 ? automation : converted(automation) }];
  c.activeWeapons.push({ ...(spec.weapon ?? SWORD) });
  c.resources = { pool: spec.pool ?? 0 };
  expect(syncAutomationState(c)).toBeUndefined();
  const before = { stress: c.stress.on, pool: c.resources.pool };
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const bus = new SheetBus();
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onV2Commit: commit,
    supportsRollMultipliers: () => spec.hosts?.multipliers ?? true, supportsBrawlerRolls: () => spec.hosts?.combo ?? true }) as unknown as FakeElement;
  await settle();
  if (spec.roll === 'damage') expect(bus.damage?.((spec.weapon ?? SWORD).name, spec.critical)).toBe(true);
  else {
    await root.buttons('Equipment')[0].click();
    await settle();
    await root.buttons().find(button => button.text().startsWith('Attack '))!.click();
  }
  await settle();
  const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
  const rows = dialog.querySelectorAll('div.dh-roll-option-row');
  const states = rows.map(row => { const box = row.querySelector('input[type="checkbox"]')!; return [row.text(), box.disabled, box.title]; });
  for (const [index, row] of rows.entries()) {
    if (spec.pick && !spec.pick.includes(index)) continue;
    const box = row.querySelector('input[type="checkbox"]')!;
    if (!box.checked && !box.disabled) await box.toggle(true);
    const amount = row.querySelector('input[type="number"]');
    if (amount && spec.quantity !== undefined) { amount.value = spec.quantity; await amount.dispatch('input'); }
  }
  await settle();
  const preview = dialog.querySelectorAll('div.muted').map(node => node.text()).find(text => /\d+d\d+|Modifier/.test(text));
  const send = dialog.buttons('Roll to chat')[0];
  const blocker = send.disabled ? dialog.querySelector('div.error')?.text() : undefined;
  if (!send.disabled) { await send.click(); await settle(); }
  let net: { stress: number; pool: number };
  if (version === 1) net = { stress: c.stress.on - before.stress, pool: c.resources.pool };
  else {
    net = { stress: 0, pool: before.pool };
    for (const op of commit.mock.calls.flatMap(call => call[0].runs).flatMap(run => run.result.operations)) {
      const ref = op.resource as { track?: string; resource?: { track?: string; resource?: string; pool?: string } } | undefined;
      const track = ref?.track ?? ref?.resource?.track;
      if (op.type === 'spend' && track === 'stress' && typeof op.amount === 'number') net.stress += op.amount;
      // The converted resource is the character pool of its ID (task N2).
      if (ref?.resource?.pool === 'pool' && typeof op.after === 'number') net.pool = op.after;
    }
  }
  const [request] = rolls;
  return { states, preview, blocker, sent: rolls.length, net,
    request: request && { label: request.label, source: request.source, expression: request.expression, damageRules: request.damageRules,
      weaponDamage: request.weaponDamage, contributions: request.contributions?.map(part => [part.label, part.expression, part.notes]) } };
}

async function same(options: object[], spec: Spec) {
  const v1 = await play(options, 1, spec);
  const v2 = await play(options, 2, spec);
  expect(v2).toEqual(v1);
  return v1;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const tags = (source: string | undefined) => (source ?? '').split(',');

describe('D2-c2 linkedDamageTrait and linkedDamageMultiplier', () => {
  const rage = { id: 'rage', label: 'Rage Up', roll: 'attack', linkedDamageTrait: 'Strength', cost: { stress: 1 } };

  it.each([
    ['the default multiplier of two', [rage], 6],
    ['an explicit multiplier', [{ ...rage, linkedDamageMultiplier: 3 }], 9],
    ['two options added together', [rage, { ...rage, id: 'rage2', label: 'Rage Again', linkedDamageMultiplier: 1 }], 9],
    ['another trait', [{ ...rage, linkedDamageTrait: 'Agility' }], 0],
  ] as const)('carries %s on the attack to its damage dialog', async (_name, options, linked) => {
    const result = await same([...options], { roll: 'attack' });
    expect(tags(result.request?.source)).toContain(`linkedDamage:${linked}`);
  });

  it.each([
    ['one use', '1', 6], ['two uses', '2', 12], ['three uses', '3', 18],
  ])('scales the multiplier by the chosen quantity: %s', async (_name, quantity, linked) => {
    const option = { ...rage, cost: { stress: 1 }, quantity: { resource: 'stress', label: 'Rage Up uses', max: 3 } };
    const result = await same([option], { roll: 'attack', quantity });
    expect(tags(result.request?.source)).toContain(`linkedDamage:${linked}`);
    expect(result.net.stress).toBe(Number(quantity));
  });

  it('keeps an attack tag of zero or a negative trait, as v1 does', async () => {
    for (const strength of [0, -2]) {
      const result = await same([rage], { roll: 'attack', strength });
      expect(tags(result.request?.source)).toContain(`linkedDamage:${2 * strength}`);
    }
  });

  it('carries nothing unless the option is ticked', async () => {
    const result = await same([rage], { roll: 'attack', pick: [] });
    expect(tags(result.request?.source).some(tag => tag.startsWith('linkedDamage'))).toBe(false);
  });

  it('is ignored on a damage roll like v1', async () => {
    const result = await same([{ ...rage, roll: 'damage' }], { roll: 'damage' });
    expect(result.request?.source ?? '').not.toContain('linkedDamage');
  });

  it('composes with Proficiency, a damage die and a quantity on the same attack', async () => {
    const result = await same([{ ...rage, proficiency: 1, damageDie: 12, quantity: { resource: 'stress', label: 'Uses', max: 2 }, linkedDamageMultiplier: 1 },
      { id: 'big', label: 'Devastating', roll: 'attack', damageDie: 20, proficiency: 2 }], { roll: 'attack', quantity: '2' });
    expect(tags(result.request?.source)).toEqual(expect.arrayContaining(['proficiency:3', 'damageDie:20', 'linkedDamage:6']));
  });

  it.each([
    ['a multiplier without a trait', { id: 'o', label: 'O', roll: 'attack', linkedDamageMultiplier: 2 }, /only beside linkedDamageTrait/],
    ['a fractional multiplier', { id: 'o', label: 'O', roll: 'attack', linkedDamageTrait: 'Strength', linkedDamageMultiplier: 1.5 }, /whole number from 1 to 100/],
    ['a zero multiplier', { id: 'o', label: 'O', roll: 'attack', linkedDamageTrait: 'Strength', linkedDamageMultiplier: 0 }, /whole number from 1 to 100/],
    ['an unknown trait', { id: 'o', label: 'O', roll: 'attack', linkedDamageTrait: 'Luck' }, /Luck|one of/],
  ])('rejects %s instead of approximating it', (_name, option, message) => {
    expect(() => converted({ rollOptions: [option] } as unknown as Automation)).toThrow(message);
  });
});

describe('D2-c2 allResourceDice', () => {
  const sigil = { id: 'damage', label: 'Sigil: roll ALL d8s', roll: 'damage', allResourceDice: { resource: 'pool', sides: 8 },
    steps: [{ op: 'clear', resource: 'pool', amount: 'all' }] };

  it.each([1, 3, 7])('rolls and empties a pool of %i dice', async pool => {
    const result = await same([sigil], { roll: 'damage', pool });
    expect(result.request?.expression).toContain(`${pool}d8`);
    expect(result.net.pool).toBe(0);
  });

  it('adds the pool to the weapon damage with its own breakdown line', async () => {
    const result = await same([sigil], { roll: 'damage', pool: 3 });
    expect(result.request?.expression).toBe('2d8+3d8');
    expect(result.request?.contributions?.some(part => part[1] === '0+3d8' && String(part[0]).includes('Sigil'))).toBe(true);
  });

  it('shows an empty pool unusable, where v1 lets the row be ticked and then blocks the send (documented difference)', async () => {
    const v1 = await play([sigil], 1, { roll: 'damage', pool: 0 });
    const v2 = await play([sigil], 2, { roll: 'damage', pool: 0 });
    // v1: the row is ticked and the send is blocked. v2: the row cannot be ticked, so the plain weapon damage is all that can be sent.
    expect(v1.blocker).toBe('Ward: no dice left');
    expect(v1.sent).toBe(0);
    expect(v1.states[0][0]).toContain('Sigil: roll ALL d8s');
    expect(v2.states[0]).toEqual(['Ward - Sigil: roll ALL d8sWard: no dice left', true, '']);
    expect(v2.sent).toBe(1);
    expect(v2.request?.expression).toBe('2d8');
    for (const result of [v1, v2]) expect(result.net.pool).toBe(0);
  });

  it.each([
    ['a flat bonus', { value: 2 }],
    ['doubling', { multiplier: 2 }],
    ['Proficiency dice and magic', { proficiency: 1, magicDamage: true }],
    ['a cost', { cost: { stress: 1 } }],
    ['a trait value', { traitValue: 'Strength' }],
  ])('composes with %s', async (_name, extra) => {
    const result = await same([{ ...sigil, ...extra }], { roll: 'damage', pool: 2 });
    expect(result.sent).toBe(1);
  });

  it('keeps a critical hit like v1', async () => {
    const result = await same([sigil], { roll: 'damage', pool: 2, critical: true });
    expect(result.sent).toBe(1);
  });

  it('works on an attack too, where the dice join the bonus', async () => {
    const result = await same([{ ...sigil, roll: 'attack' }], { roll: 'attack', pool: 2 });
    expect(result.request?.expression).toContain('2d8');
  });

  it.each([
    ['another dice field', { dice: '1d6' }, /instead of dice/],
    ['a quantity', { quantity: { resource: 'stress', label: 'Uses' } }, /instead of quantity/],
    ['die sizes', { dieSizes: [4, 6] }, /instead of dieSizes/],
    ['Secondary weapon die', { secondaryWeaponDie: true }, /instead of secondaryWeaponDie/],
    ['too few sides', { allResourceDice: { resource: 'pool', sides: 1 } }, /2-1000 sides/],
    ['a core track', { allResourceDice: { resource: 'hp', sides: 6 } }, /reads a custom pool/],
  ])('rejects %s instead of approximating it', (_name, extra, message) => {
    expect(() => converted({ resources: [{ id: 'pool', label: 'Pool', initial: 0 }], rollOptions: [{ ...sigil, ...extra }] } as unknown as Automation))
      .toThrow(message);
  });
});

describe('D2-c2 combo', () => {
  const combo = { id: 'stress', label: 'Combo Strike', roll: 'damage', weaponRange: 'Melee', combo: true, cost: { stress: 1 } };
  const focus = { id: 'focus', label: 'Flow State: Combo Strike', roll: 'damage', weaponRange: 'Melee', combo: true, cost: { stress: 1 } };

  it('sends the Combo die with the damage and pays its cost', async () => {
    const result = await same([combo], { roll: 'damage' });
    expect(result.request?.damageRules).toMatchObject({ comboDie: expect.any(Number) });
    expect(result.net.stress).toBe(1);
  });

  it('offers the option on Melee weapons only', async () => {
    const ranged = { ...SWORD, name: 'Bow', range: 'Far' };
    const result = await same([combo], { roll: 'damage', weapon: ranged });
    expect(result.states).toEqual([]);
    expect(result.request?.damageRules).toBeUndefined();
  });

  it('blocks two Combo Strike costs together like v1', async () => {
    const result = await same([combo, focus], { roll: 'damage' });
    expect(result.blocker).toBe('Choose only one Combo Strike cost');
    expect(result.sent).toBe(0);
  });

  it('allows either of two Combo options on its own', async () => {
    for (const pick of [[0], [1]]) {
      const result = await same([combo, focus], { roll: 'damage', pick });
      expect(result.sent).toBe(1);
    }
  });

  it.each([false, true])('needs a host that rolls Combo Strike (supported: %s)', async supported => {
    const result = await same([combo], { roll: 'damage', hosts: { combo: supported } });
    expect(result.sent).toBe(supported ? 1 : 0);
    if (!supported) expect(result.blocker).toBe('Update the host to roll Combo Strike or Exacting damage.');
  });

  it('composes with doubling, magic damage and Proficiency dice', async () => {
    const result = await same([{ ...combo, multiplier: 2, magicDamage: true, proficiency: 1 }], { roll: 'damage' });
    expect(result.request?.damageRules).toMatchObject({ comboDie: expect.any(Number) });
    expect(result.request?.source).toContain('magicdamage');
  });

  it('carries the half-Proficiency weapon damage options the host re-checks', async () => {
    const result = await same([combo], { roll: 'damage', weapon: { ...SWORD, name: 'Fists' } });
    expect(result.sent).toBe(1);
  });

  it('is ignored on an attack, like v1', async () => {
    const result = await same([{ ...combo, roll: 'attack' }], { roll: 'attack' });
    expect(result.request?.damageRules).toBeUndefined();
  });

  it('keeps offering the Combo advancement for a converted feature', () => {
    const feature = { source: 'Class', name: 'Brawler', text: '', automation: undefined as unknown as Automation };
    for (const version of [1, 2] as const) {
      const c = emptyCharacter('Hero');
      const automation = { rollOptions: [combo] } as unknown as Automation;
      c.features = [{ ...feature, automation: version === 1 ? automation : converted(automation, 'classes') }];
      expect(advancementLeft(c, 'combo', 2)).toBe(1);
      const { combo: _flag, ...plain } = combo;
      const without = { rollOptions: [plain] } as unknown as Automation;
      c.features = [{ ...feature, automation: version === 1 ? without : converted(without, 'classes') }];
      expect(advancementLeft(c, 'combo', 2)).toBe(0);
    }
  });

  it('rejects a combo of false only when it carries no other effect', () => {
    expect(() => converted({ rollOptions: [{ ...combo, combo: 'yes' }] } as unknown as Automation)).toThrow(/boolean/);
  });
});

describe('D2-c2 hopeDice on roll options and triggers is a no-op, as in v1', () => {
  const option = { id: 'o', label: 'Bonus', roll: 'attack', value: 2, cost: { stress: 1 } };

  it('plays an option with hopeDice exactly like one without it, in v1 and in v2', async () => {
    const plain = await same([option], { roll: 'attack' });
    const dice = await same([{ ...option, hopeDice: { sides: 6, type: 'magic' } }], { roll: 'attack' });
    expect(dice).toEqual(plain);
  });

  it('converts an option or trigger with hopeDice to the same rule as without it, and rejects a malformed value', () => {
    const withDice = converted({ rollOptions: [{ ...option, hopeDice: { sides: 6, type: 'magic' } }],
      rollTriggers: [{ id: 't', label: 'T', on: 'attack', hopeDice: { sides: 6, type: 'physical' } }] } as unknown as Automation);
    const without = converted({ rollOptions: [option], rollTriggers: [{ id: 't', label: 'T', on: 'attack' }] } as unknown as Automation);
    expect(withDice).toEqual(without);
    expect(() => converted({ rollOptions: [{ ...option, hopeDice: { sides: 1, type: 'magic' } }] } as unknown as Automation)).toThrow(/2-1000/);
    expect(() => converted({ rollTriggers: [{ id: 't', label: 'T', on: 'attack', hopeDice: { sides: 6 } }] } as unknown as Automation)).toThrow(/hopeDice/);
  });

  it('rejects required beside allResourceDice, where v1 blocks the whole roll and v2 would leave the row out', () => {
    expect(() => converted({ resources: [{ id: 'pool', label: 'Pool', initial: 0 }], rollOptions: [{ id: 'o', label: 'O', roll: 'damage', required: true,
      allResourceDice: { resource: 'pool', sides: 8 } }] } as unknown as Automation)).toThrow(/Remove required/);
  });
});
