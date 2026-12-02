// G2d: v1/v2 parity of the roll-option fields `effect`, `keepItem`, `matchingDice` and `requiresRollOutcome` on the real sheet and
// its roll dialogs. The same option is played through v1 (the engine) and through its conversion (the v2 runtime); everything a
// player can observe, and what is paid, must match.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import type { Category } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type Weapon } from './data';
import type { Automation } from './engine';
import { renderSheetView, SheetBus, type RollRequest } from './view';

function converted(automation: Automation, category: Category): Automation {
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
    entries: [{ id: 'host', name: 'Host', automation }] }).entries[0].automation as unknown as Automation;
}

const SWORD: Weapon = { name: 'Sword', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee', damage: '1d8', hands: 1, tier: 1 };

interface Spec {
  roll: 'attack' | 'damage';
  place?: 'card' | 'item';
  /** Effects (by name) that are active before the roll. */
  effects?: string[];
  outcome?: 'hope' | 'fear' | 'critical';
  /** Play a damage roll without the attack's chat card (no outcome). */
  stress?: number;
  hope?: number;
  /** Untick every row before sending. */
  untick?: boolean;
  qty?: number;
  /** The source limits its uses to one until a rest; `used` marks that use as spent. */
  uses?: boolean;
  used?: boolean;
}

/** Plays one roll with the given options and records everything a player can observe. */
async function play(options: object[], version: 1 | 2, spec: Spec) {
  const { body } = installFakeDom();
  const place = spec.place ?? 'card';
  const automation = { ...(spec.uses && { uses: { max: 1, per: 'rest' } }), rollOptions: options.map(option => ({ ...option })) } as unknown as Automation;
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = spec.hope ?? 4; c.stress.on = spec.stress ?? 2; c.hope.slots = 6; c.stress.slots = 6;
  c.proficiency.on = 2;
  c.traits.find(trait => trait.name === 'Strength')!.mod = 3;
  const source = version === 1 ? automation : converted(automation, place === 'item' ? 'consumables' : 'domain-cards');
  if (place === 'card') c.loadout = [{ name: 'Ward', level: 1, domain: 'Splendor', type: 'Ability', recall: 0, text: '', automation: source }];
  else c.inventory = [{ name: 'Bulb', type: 'consumable', qty: spec.qty ?? 2, automation: source }];
  c.activeWeapons.push({ ...SWORD });
  for (const name of spec.effects ?? [])
    c.effects.push({ id: `e-${name}`, name, kind: 'buff', until: 'scene', text: '', ...(version === 2 && { key: name }) } as never);
  if (spec.used) c.usage[place === 'card' ? 'card:Ward' : 'item:Bulb'] = { used: 1, per: 'rest' } as never;
  expect(syncAutomationState(c)).toBeUndefined();
  const before = { stress: c.stress.on, hope: c.hope.on, qty: c.inventory[0]?.qty ?? 0, effects: c.effects.map(effect => effect.name) };
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: V2CommitRequest) => true);
  const bus = new SheetBus();
  const root = renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onV2Commit: commit,
    supportsSeraphAutomation: () => true, supportsRollMultipliers: () => true }) as unknown as FakeElement;
  await settle();
  if (spec.roll === 'damage') expect(bus.damage?.('Sword', false, undefined, 0, 0, undefined, spec.outcome)).toBe(true);
  else {
    await root.buttons('Equipment')[0].click();
    await settle();
    await root.buttons().find(button => button.text().startsWith('Attack '))!.click();
  }
  await settle();
  const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
  const rows = dialog.querySelectorAll('div.dh-roll-option-row');
  const states = rows.map(row => { const box = row.querySelector('input[type="checkbox"]')!; return [row.text(), box.disabled, box.checked, box.title]; });
  for (const row of rows) {
    const box = row.querySelector('input[type="checkbox"]')!;
    if (spec.untick) { if (box.checked && !box.disabled) await box.toggle(false); }
    else if (!box.checked && !box.disabled) await box.toggle(true);
  }
  await settle();
  const send = dialog.buttons('Roll to chat')[0];
  const blocker = send.disabled ? dialog.querySelector('div.error')?.text() : undefined;
  if (!send.disabled) { await send.click(); await settle(); }
  const net = { stress: 0, hope: 0, qty: 0, applied: [] as string[] };
  if (version === 1) {
    net.stress = c.stress.on - before.stress;
    net.hope = before.hope - c.hope.on;
    net.qty = c.inventory[0] ? before.qty - c.inventory[0].qty : 0;
    net.applied = c.effects.map(effect => effect.name).filter(name => !before.effects.includes(name));
  } else {
    for (const op of commit.mock.calls.flatMap(call => call[0].runs).flatMap(run => run.result.operations)) {
      const ref = op.resource as { track?: string; resource?: { track?: string } } | undefined;
      const track = ref?.track ?? ref?.resource?.track;
      if (op.type === 'spend' && typeof op.amount === 'number') { if (track === 'stress') net.stress += op.amount; if (track === 'hope') net.hope += op.amount; }
      if (op.type === 'consumeItem' && typeof op.amount === 'number') net.qty += op.amount;
      if (op.type === 'applyEffect') net.applied.push(String((op.effect as { name: string }).name));
    }
  }
  const [request] = rolls;
  return { states, blocker, sent: rolls.length, net,
    request: request && { label: request.label, source: request.source, expression: request.expression, damageRules: request.damageRules,
      contributions: request.contributions?.map(part => [part.label, part.expression]) } };
}

async function same(options: object[], spec: Spec) {
  const v1 = await play(options, 1, spec);
  const v2 = await play(options, 2, spec);
  expect(v2).toEqual(v1);
  return v1;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const ignition = { id: 'ignition', label: 'Ignition', roll: 'damage', weapon: 'primary', dice: '1d6', cost: { stress: 1 },
  effect: { name: 'Ignition', kind: 'buff', until: 'scene', text: 'Your primary weapon is ablaze.' }, description: 'Lasts until the end of the scene.' };
const noMercy = { id: 'no-mercy', label: 'No Mercy', roll: 'attack', value: 1, cost: { hope: 3 },
  effect: { name: 'No Mercy', kind: 'buff', until: 'rest', text: '+1 bonus to attack rolls.' } };
const clove = { id: 'cloves', label: 'Toxilily clove', roll: 'damage', value: '@proficiency', consumeItem: true,
  texts: { option: 'Add your Proficiency to weapon damage', applied: '{source} - Toxilily clove' },
  effect: { name: 'Coated Weapon Damage +Proficiency', kind: 'buff', until: 'rest', text: 'Proficiency is added to the coated weapon’s damage rolls.' } };

describe('G2d RollOption.effect', () => {
  it('pays and starts the effect on the first selection, as v1 does', async () => {
    const result = await same([ignition], { roll: 'damage' });
    expect(result.net).toEqual({ stress: 1, hope: 0, qty: 0, applied: ['Ignition'] });
    expect(result.request?.expression).toContain('1d6');
  });

  it('shows the active option ticked and free, contributes its dice and starts nothing again', async () => {
    const result = await same([ignition], { roll: 'damage', effects: ['Ignition'] });
    expect(result.net).toEqual({ stress: 0, hope: 0, qty: 0, applied: [] });
    expect(result.states).toHaveLength(1);
    expect(result.states[0][2]).toBe(true);
    expect(result.request?.expression).toContain('1d6');
  });

  it('lets the player untick an active option, and a first selection stay unticked', async () => {
    const active = await same([ignition], { roll: 'damage', effects: ['Ignition'], untick: true });
    expect(active.net).toEqual({ stress: 0, hope: 0, qty: 0, applied: [] });
    expect(active.request?.expression).not.toContain('1d6');
    const first = await same([ignition], { roll: 'damage', untick: true });
    expect(first.net).toEqual({ stress: 0, hope: 0, qty: 0, applied: [] });
  });

  it('disables the first selection while its cost cannot be paid and never blocks the active one', async () => {
    const blocked = await same([ignition], { roll: 'damage', stress: 6 });
    expect(blocked.states[0][1]).toBe(true);
    // Documented difference: v1 builds the active row enabled but disables it again (still ticked) on its first refresh while the
    // cost cannot be paid (view.ts `check.disabled = !!actionBlocker`), so the player cannot untick it; v2 leaves it enabled.
    const spec: Spec = { roll: 'damage', stress: 6, effects: ['Ignition'] };
    const v1 = await play([ignition], 1, spec);
    const v2 = await play([ignition], 2, spec);
    expect(v1.states[0][1]).toBe(true);
    expect(v2.states[0][1]).toBe(false);
    expect({ ...v2, states: v2.states.map(row => [row[0], row[2], row[3]]) }).toEqual({ ...v1, states: v1.states.map(row => [row[0], row[2], row[3]]) });
    expect(v2.sent).toBe(1);
  });

  it('never charges or checks the source’s uses for an active selection', async () => {
    const first = await same([ignition], { roll: 'damage', uses: true });
    expect(first.net.applied).toEqual(['Ignition']);
    // Same documented v1 refresh quirk as above (the active row is disabled again, still ticked, and shows "(0/1 left)").
    const spec: Spec = { roll: 'damage', uses: true, used: true, effects: ['Ignition'] };
    const v1 = await play([ignition], 1, spec);
    const active = await play([ignition], 2, spec);
    expect({ ...active, states: [] }).toEqual({ ...v1, states: [] });
    expect(active.states[0].slice(1, 3)).toEqual([false, true]);
    expect(active.net).toEqual({ stress: 0, hope: 0, qty: 0, applied: [] });
    expect(active.request?.expression).toContain('1d6');
    const exhausted = await same([ignition], { roll: 'damage', uses: true, used: true });
    expect(exhausted.states[0][1]).toBe(true);
  });

  it('applies to an attack option with a flat bonus and a Hope cost', async () => {
    expect((await same([noMercy], { roll: 'attack' })).net).toEqual({ stress: 0, hope: 3, qty: 0, applied: ['No Mercy'] });
    expect((await same([noMercy], { roll: 'attack', effects: ['No Mercy'] })).net).toEqual({ stress: 0, hope: 0, qty: 0, applied: [] });
    expect((await same([noMercy], { roll: 'attack', hope: 2 })).states[0][1]).toBe(true);
  });

  it('uses up the item with the first selection only', async () => {
    const first = await same([clove], { roll: 'damage', place: 'item' });
    expect(first.net).toEqual({ stress: 0, hope: 0, qty: 1, applied: ['Coated Weapon Damage +Proficiency'] });
    const active = await same([clove], { roll: 'damage', place: 'item', effects: ['Coated Weapon Damage +Proficiency'] });
    expect(active.net).toEqual({ stress: 0, hope: 0, qty: 0, applied: [] });
  });

  it('keeps the active option of an item whose last unit was used up', async () => {
    const result = await same([clove], { roll: 'damage', place: 'item', qty: 0, effects: ['Coated Weapon Damage +Proficiency'] });
    expect(result.sent).toBe(1);
    expect(result.net.qty).toBe(0);
  });
});

describe('G2d RollOption.keepItem', () => {
  it('is a no-op on a roll option: v1 consumes an option’s item through consumeItem only', async () => {
    const consume = { id: 'use', label: 'Use', roll: 'damage', value: 1, consumeItem: true };
    const plain = await same([consume], { roll: 'damage', place: 'item' });
    const kept = await same([{ ...consume, keepItem: true }], { roll: 'damage', place: 'item' });
    expect(kept).toEqual(plain);
    expect(kept.net.qty).toBe(1);
    const free = await same([{ id: 'free', label: 'Free', roll: 'damage', value: 1, keepItem: true }], { roll: 'damage', place: 'item' });
    expect(free.net.qty).toBe(0);
  });
});

describe('G2d RollOption.matchingDice', () => {
  const resonance = { id: 'resonance', label: 'Sacred Resonance', roll: 'damage', weapon: 'any', matchingDice: true, defaultOn: true,
    weaponRanges: ['Melee', 'Very Close', 'Close'], texts: { option: 'Double matching damage dice' } };

  it('sends the same damage rules and contribution as v1', async () => {
    const result = await same([resonance], { roll: 'damage' });
    expect(result.request?.damageRules).toEqual({ matchingDice: true });
    expect(result.sent).toBe(1);
  });

  it('sends nothing while it is unticked', async () => {
    const result = await same([resonance], { roll: 'damage', untick: true });
    expect(result.request?.damageRules).toBeUndefined();
  });

  it('does not offer the option on an attack', async () => {
    expect((await same([resonance], { roll: 'attack' })).states).toEqual([]);
  });
});

describe('G2d RollOption.requiresRollOutcome', () => {
  const push = { id: 'push', label: 'Forceful Push', roll: 'damage', dice: '1d6', requiresRollOutcome: 'hopeOrCritical' };

  it.each([
    ['hope', 1], ['critical', 1], ['fear', 0], [undefined, 0],
  ] as const)('offers a damage option after an attack with outcome %s: %i row(s)', async (outcome, rows) => {
    const result = await same([push], { roll: 'damage', outcome });
    expect(result.states).toHaveLength(rows);
    if (rows) expect(result.request?.expression).toContain('1d6');
  });
});
