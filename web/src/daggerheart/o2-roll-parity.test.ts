// O2: v2 passive roll modifiers fold into roll bonuses, defaults, previews, dialog rows and breakdowns with v1 parity.
// Each scenario builds a v1-only sheet, then the same sheet with every subset of sources converted to v2 through
// convert-v1.ts, and compares the roll bonus (value, dice, labels, order, chat sources) of every kind of roll and the
// rendered roll dialog (heading, applied line, preview, sent expression and breakdown).
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { passiveRollModifierValues } from '../automation-v2/dispatch';
import type { Automation as V2Automation, Category, Rule } from '../automation-v2/schema';
import { installFakeDom, settle, type FakeElement } from '../automation-v2/test-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import { rollBonus, setGmFear, withDerivedValues, type ActiveEffect, type Automation } from './engine';
import { sheetRollEvent } from './sheet-roll-event';
import { renderSheetView, SheetBus, type RollRequest } from './view';

afterEach(() => { setGmFear(0); vi.unstubAllGlobals(); vi.restoreAllMocks(); });

type Row = { name: string; automation?: Automation; modifiers?: unknown };
interface SourceRef { id: string; category: Category; row: (c: CharacterSheet) => Row | undefined; effect?: boolean }

const SOURCES: SourceRef[] = [
  { id: 'feature', category: 'classes', row: c => c.features[0] },
  { id: 'formula', category: 'classes', row: c => c.features[1] },
  { id: 'heritage', category: 'ancestries', row: c => c.heritage[0] },
  { id: 'card', category: 'domain-cards', row: c => c.loadout[0] },
  { id: 'armor', category: 'armor', row: c => c.activeArmor ?? undefined },
  { id: 'primary', category: 'weapons', row: c => c.activeWeapons[0] },
  { id: 'secondary', category: 'weapons', row: c => c.activeWeapons[1] },
  { id: 'item', category: 'items', row: c => c.inventory[0] },
  { id: 'empty-item', category: 'items', row: c => c.inventory[1] },
  { id: 'vault', category: 'domain-cards', row: c => c.vault[0] },
  { id: 'carried', category: 'weapons', row: c => c.carriedWeapons[0] },
  { id: 'rage', category: 'classes', row: c => c.effects.find(e => e.name === 'Rage'), effect: true },
  { id: 'ward', category: 'classes', row: c => c.effects.find(e => e.name === 'Ward'), effect: true },
];

function card(name: string, domain: string, automation?: Automation): DomainCard {
  return { level: 1, domain, type: 'Ability', name, text: '', recall: 0, ...(automation ? { automation } : {}) };
}

interface Scenario { hope: number; hpMarked: number; stressMarked: number; armorMarked: number; rage: boolean; blades: number;
  armor: boolean; level: number }

/** A v1 sheet with unconditional, conditional, effect-gated, weapon-scoped, dice and inactive roll modifiers. */
function v1Sheet(s: Scenario): CharacterSheet {
  const c = emptyCharacter('Parity');
  c.mancer = { done: true };
  c.className = 'Guardian';
  c.level = s.level;
  c.hp = { slots: 6, total: 12, on: s.hpMarked };
  c.stress = { slots: 6, total: 12, on: s.stressMarked };
  c.hope.on = s.hope;
  c.traits.find(t => t.name === 'Agility')!.mod = 2;
  c.traits.find(t => t.name === 'Strength')!.mod = 1;
  c.traits.find(t => t.name === 'Knowledge')!.mod = 3;
  c.traits.find(t => t.name === 'Knowledge')!.spellcast = true;
  c.features = [
    { source: 'Class', name: 'Steady Footing', text: '', automation: {
      modifiers: [{ roll: 'attack', value: 2 }, { roll: 'trait:Agility', value: 1, dice: '1d4' }],
      conditionalModifiers: [{ roll: 'action', value: 3, hopeMin: 3 }, { roll: 'damage', value: '@tier', requiresArmor: true }],
    } },
    { source: 'Subclass', name: 'Reckoning', text: '', automation: {
      modifiers: [{ roll: 'spellcast', traitValue: 'Knowledge' }, { roll: 'attack', value: '@hope', max: 2 },
        { roll: 'reaction', markedStressMultiplier: 1 }, { roll: 'trait:Strength', value: 1, dice: '1d6', diceByLevel: { '3': '2d6' } },
        { roll: 'damage', markedHpDivisor: 2 }],
    } },
  ];
  c.heritage = [{ source: 'Ancestry', name: 'Thick Hide', text: '', automation: {
    modifiers: [{ roll: 'damage', value: 2 }, { roll: 'trait:Presence', value: '@level', divisor: 3, round: 'up' }],
  } }];
  c.loadout = [
    card('Battle Focus', 'Blade', { conditionalModifiers: [{ roll: 'attack', value: 1, requiresEffect: 'Rage' },
      { roll: 'damage', value: 1, loadoutDomain: { domain: 'blade', min: 2 } }] }),
    ...Array.from({ length: s.blades }, (_, i) => card(`Blade ${i + 1}`, 'Blade')),
  ];
  c.vault = [card('Stored Power', 'Bone', { modifiers: [{ roll: 'attack', value: 10 }] })];
  if (s.armor) c.activeArmor = { name: 'Chain Mail', score: 4, major: 7, severe: 15, tier: 1,
    automation: { modifiers: [{ roll: 'attack', value: -1 }], conditionalModifiers: [{ roll: 'action', value: 1, armorFull: true }] } };
  c.armorTrack = { slots: s.armor ? 5 : 0, total: 12, on: Math.min(s.armorMarked, s.armor ? 5 : 0) };
  c.activeWeapons = [
    { name: 'Rapier', slot: 'Primary', damageType: 'phys', trait: 'Agility', range: 'Melee', damage: 'd8', hands: 1, tier: 1,
      feature: { name: 'Quick', text: '' },
      automation: { modifiers: [{ roll: 'attack', value: 1 }, { roll: 'damage', value: 2 }, { roll: 'damage', value: 5, weapon: 'secondary' }] } },
    { name: 'Dagger', slot: 'Secondary', damageType: 'phys', trait: 'Finesse', range: 'Melee', damage: 'd6', hands: 1, tier: 1,
      automation: { modifiers: [{ roll: 'damage', value: 3 }, { roll: 'attack', value: 4, weapon: 'primary' }] } },
  ];
  c.carriedWeapons = [{ name: 'Spare Blade', slot: 'Primary', damageType: 'phys', trait: 'Agility', range: 'Melee', damage: 'd6',
    hands: 1, tier: 1, automation: { modifiers: [{ roll: 'attack', value: 10 }, { roll: 'damage', value: 10 }] } }];
  c.inventory = [
    { name: 'Charm', note: '', type: 'gear', qty: 1, automation: { modifiers: [{ roll: 'damage', markedHpMultiplier: 1 }] } },
    { name: 'Spent Charm', note: '', type: 'gear', qty: 0, automation: { modifiers: [{ roll: 'attack', value: 10 }] } },
  ] as CharacterSheet['inventory'];
  if (s.rage) c.effects.push({ id: 'rage-1', name: 'Rage', kind: 'buff', until: 'scene',
    modifiers: [{ roll: 'attack', value: 2 }, { roll: 'trait:Strength', value: 1, hopeMin: 2 }, { roll: 'damage', value: 1 }] } as ActiveEffect);
  c.effects.push({ id: 'ward-1', name: 'Ward', kind: 'buff', until: 'manual',
    modifiers: [{ roll: 'action', value: 1 }, { roll: 'attack', value: -1, dice: '1d4' }] } as ActiveEffect);
  return c;
}

function withV2(c: CharacterSheet, convert: ReadonlySet<string>): CharacterSheet {
  for (const ref of SOURCES) {
    if (!convert.has(ref.id)) continue;
    const row = ref.row(c);
    if (!row) continue;
    if (ref.effect) {
      (row as { automation?: unknown }).automation = convertV1Automation({ modifiers: row.modifiers }, ref.category, `/effects/${ref.id}`);
      delete row.modifiers;
    } else {
      row.automation = convertV1Automation(row.automation, ref.category, `/${ref.id}`) as unknown as Automation;
    }
  }
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** Every kind of roll the sheet makes, as `[targets, tags, weapon slot]`. */
const ROLLS: Array<{ name: string; targets: string[]; tags?: string[]; weapon?: 0 | 1 }> = [
  { name: 'trait roll', targets: ['action', 'trait:Agility'] },
  { name: 'Strength roll', targets: ['action', 'trait:Strength'] },
  { name: 'Presence roll', targets: ['action', 'trait:Presence'] },
  { name: 'reaction roll', targets: ['reaction', 'trait:Strength'] },
  { name: 'primary attack', targets: ['action', 'trait:Agility', 'attack'], weapon: 0 },
  { name: 'secondary attack', targets: ['action', 'trait:Finesse', 'attack'], weapon: 1 },
  { name: 'spellcast', targets: ['action', 'trait:Knowledge', 'spellcast'] },
  { name: 'primary damage', targets: ['damage'], tags: ['damage'], weapon: 0 },
  { name: 'secondary damage', targets: ['damage'], tags: ['damage'], weapon: 1 },
  { name: 'spell damage', targets: ['spelldamage'], tags: ['damage', 'spelldamage'] },
];

function bonusView(c: CharacterSheet) {
  return Object.fromEntries(ROLLS.map(roll => {
    const weapon = roll.weapon === undefined ? undefined : c.activeWeapons[roll.weapon];
    const bonus = rollBonus(c, roll.targets, weapon, false, { tags: roll.tags ?? roll.targets });
    return [roll.name, { value: bonus.value, dice: bonus.dice, names: bonus.names, contributions: bonus.contributions,
      applied: bonus.applied, problems: bonus.problems }];
  }));
}

const SCENARIOS: Scenario[] = [
  { hope: 1, hpMarked: 0, stressMarked: 0, armorMarked: 0, rage: false, blades: 0, armor: true, level: 1 },
  { hope: 3, hpMarked: 3, stressMarked: 2, armorMarked: 5, rage: true, blades: 1, armor: true, level: 3 },
  { hope: 6, hpMarked: 5, stressMarked: 6, armorMarked: 2, rage: true, blades: 3, armor: false, level: 5 },
  { hope: 2, hpMarked: 1, stressMarked: 1, armorMarked: 5, rage: false, blades: 2, armor: true, level: 8 },
];

const SUBSETS: ReadonlyArray<readonly string[]> = [
  SOURCES.map(ref => ref.id),
  ...SOURCES.map(ref => [ref.id]),
  SOURCES.filter((_, i) => i % 2 === 0).map(ref => ref.id),
  SOURCES.filter((_, i) => i % 2 === 1).map(ref => ref.id),
];

describe('O2 v2 passive roll modifiers in roll bonuses', () => {
  it.each(SCENARIOS.map((scenario, i) => ({ i, scenario })))('matches the v1-only roll bonus for every v1/v2 mix (scenario $i)', ({ scenario }) => {
    const expected = bonusView(withV2(v1Sheet(scenario), new Set()));
    for (const subset of SUBSETS) {
      const c = withV2(v1Sheet(scenario), new Set(subset));
      expect(bonusView(c), `v2 sources: ${subset.join(', ')}`).toEqual(expected);
    }
  });

  it('includes conditional, effect-gated, weapon-scoped and dice modifiers in the compared bonuses', () => {
    const all = new Set(SOURCES.map(ref => ref.id));
    const on = bonusView(withV2(v1Sheet(SCENARIOS[1]), all)) as Record<string, { value: number; names: string[]; dice: string[] }>;
    const off = bonusView(withV2(v1Sheet(SCENARIOS[0]), all)) as typeof on;
    // Hope (hopeMin), full Armor (armorFull), Rage (effect gate) and the Blade count (loadout gate) all switch on.
    expect(on['trait roll'].names).toContain('Steady Footing +3');
    expect(off['trait roll'].names).not.toContain('Steady Footing +3');
    expect(on['primary attack'].names).toContain('Battle Focus +1');
    expect(off['primary attack'].names).not.toContain('Battle Focus +1');
    expect(on['primary damage'].names).toContain('Battle Focus +1');
    // Level 3 raises the Reckoning Strength die from 1d6 to 2d6 through diceByLevel.
    expect(on['Strength roll'].dice).toEqual(['2d6']);
    expect(on['Strength roll'].names).toContain('Reckoning +2d6');
    expect(off['Strength roll'].names).toContain('Reckoning +1d6');
    expect(on['Strength roll'].names).toContain('Rage +1');
    expect(off['Strength roll'].names).not.toContain('Rage +1');
    expect(on['trait roll'].dice).toEqual(['1d4']);
    // Weapon sources count only for their own weapon (or the slot they name).
    expect(on['primary damage'].names).toContain('Rapier - Quick +2');
    expect(on['primary damage'].names).not.toContain('Dagger +3');
    expect(on['secondary damage'].names).toContain('Dagger +3');
    expect(on['secondary damage'].names).toContain('Rapier - Quick +5');
    expect(on['primary attack'].names).toContain('Dagger +4');
    expect(on['primary attack'].names).not.toContain('Spare Blade +10');
    expect(on['primary attack'].names).not.toContain('Stored Power +10');
    expect(on['spell damage'].names).toContain('Thick Hide +2');
    // Effects come first in v1 order, then gear, features, heritage, cards and items.
    expect(on['primary attack'].names.slice(0, 2)).toEqual(['Rage +2', 'Ward +1']);
    expect(on['primary attack'].names).toContain('Ward +1d4');
    expect(on['primary attack'].names.indexOf('Chain Mail -1')).toBeGreaterThan(on['primary attack'].names.indexOf('Ward +1d4'));
  });
});

/** A native v2 feature on a sheet, with its source name. */
function v2Feature(c: CharacterSheet, name: string, rules: Rule[]): V2Automation {
  const automation: V2Automation = { rules };
  c.features.push({ source: 'Class', name, text: '', automation: automation as unknown as Automation });
  return automation;
}

const passiveRoll = (id: string, steps: Rule['steps'], condition?: Rule['condition'], on = 'action' as const): Rule =>
  ({ id, trigger: { type: 'roll', phase: 'before', on, activation: 'automatic' }, ...(condition ? { condition } : {}), steps });

describe('O2 native passive roll modifiers and failures', () => {
  const roll = (c: CharacterSheet) => rollBonus(c, ['action', 'trait:Agility'], undefined, false);

  it('folds native automatic roll modifier rules, including expressions that read the roll and the sheet', () => {
    const c = emptyCharacter('Native');
    c.hope.on = 4;
    v2Feature(c, 'Gifted', [
      passiveRoll('flat', [{ type: 'rollModifier', value: 2 }]),
      passiveRoll('hope', [{ type: 'rollModifier', value: { expr: 'actor.tracks.hope.current' } }], { expr: 'contains(event.roll.tags, "trait:Agility")' }),
      passiveRoll('other', [{ type: 'rollModifier', value: 5 }], { expr: 'contains(event.roll.tags, "trait:Strength")' }),
      passiveRoll('die', [{ type: 'rollModifier', dice: { count: 2, sides: 6 } }]),
    ]);
    expect(syncAutomationState(c)).toBeUndefined();
    const bonus = roll(c);
    expect(bonus.value).toBe(6);
    expect(bonus.dice).toEqual(['2d6']);
    expect(bonus.names).toEqual(['Gifted +2', 'Gifted +4', 'Gifted +2d6']);
    expect(bonus.contributions.map(part => [part.label, part.expression])).toEqual([['Gifted', '2'], ['Gifted', '4'], ['Gifted', '0+2d6']]);
    expect(bonus.problems).toBeUndefined();
  });

  it('leaves rules with presentation, labels or other steps as dialog options, not roll bonuses', () => {
    const c = emptyCharacter('Options');
    v2Feature(c, 'Showy', [
      { ...passiveRoll('labelled', [{ type: 'rollModifier', value: 1 }]), label: 'Showy bonus' },
      { ...passiveRoll('hidden', [{ type: 'rollModifier', value: 1 }]), presentation: { hidden: true } },
      passiveRoll('mixed', [{ type: 'rollModifier', value: 1 }, { type: 'changeFear', operation: 'gain', amount: 1 }]),
      { id: 'optional', trigger: { type: 'roll', phase: 'before', on: 'action', activation: 'optional' }, steps: [{ type: 'rollModifier', value: 1 }] },
    ]);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(roll(c)).toMatchObject({ value: 0, names: [], contributions: [] });
  });

  it('reports a modifier that cannot be evaluated, or is not whole, instead of dropping it silently', () => {
    const c = emptyCharacter('Broken');
    v2Feature(c, 'Divider', [passiveRoll('div', [{ type: 'rollModifier', value: { expr: '6 / actor.tracks.hp.marked' } }])]);
    v2Feature(c, 'Third', [passiveRoll('third', [{ type: 'rollModifier', value: { expr: 'actor.level / 3' } }])]);
    v2Feature(c, 'Fine', [passiveRoll('ok', [{ type: 'rollModifier', value: 2 }])]);
    c.level = 4;
    expect(syncAutomationState(c)).toBeUndefined();
    const bonus = roll(c);
    expect(bonus.value).toBe(2);
    expect(bonus.names).toEqual(['Fine +2']);
    expect(bonus.problems).toEqual([
      { label: 'Divider', problem: expect.stringContaining('/rules/0/steps/0/value could not be evaluated: Division by zero') },
      { label: 'Third', problem: expect.stringMatching(/whole number, got 1\.33/) }]);
  });

  it('reports a v2 source without an instance ID and does not serve a stale cache after the sheet changes', () => {
    const c = emptyCharacter('Late');
    c.hope.on = 1;
    const automation = v2Feature(c, 'Hopeful', [passiveRoll('h', [{ type: 'rollModifier', value: { expr: 'actor.tracks.hope.current' } }])]);
    expect(roll(c).problems).toEqual([{ label: 'Hopeful', problem: expect.stringMatching(/no instance ID/) }]);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(roll(c).value).toBe(1);
    c.hope.on = 5;
    expect(roll(c).value).toBe(5);
    const { roll: event, meta } = sheetRollEvent(c, { tags: ['action'] });
    expect(withDerivedValues(c, () => [passiveRollModifierValues(c, [automation], event, meta), passiveRollModifierValues(c, [automation], event, meta)])
      .map(values => values.get(automation)!.terms)).toEqual([[{ value: 5 }], [{ value: 5 }]]);
    c.hope.on = 2;
    expect(roll(c).value).toBe(2);
  });

  it('reads derived stats lazily, so a modifier may depend on another folded stat', () => {
    const c = emptyCharacter('Stats');
    c.evasion = 8;
    v2Feature(c, 'Tough', [{ id: 'm', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 2 }] },
      passiveRoll('r', [{ type: 'rollModifier', value: { expr: 'actor.stats.evasion - 8' } }])]);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(roll(c).value).toBe(2);
  });
});

describe('O2 rendered roll dialogs', () => {
  async function dialogView(c: CharacterSheet, open: (root: FakeElement) => Promise<unknown>) {
    const { body } = installFakeDom();
    const rolls: RollRequest[] = [];
    const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
      onLog: () => {}, supportsWeaponAutomation: () => true }) as unknown as FakeElement;
    await settle();
    await open(root);
    await settle();
    const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
    const view = {
      heading: dialog.querySelector('h4')!.text(),
      text: dialog.text(),
      options: dialog.querySelectorAll('div.dh-roll-option-row').map(row => row.text()),
      preview: dialog.querySelectorAll('div.muted').find(node => node.text().startsWith('Modifier') || /\d/.test(node.text()) && node.text().includes('d'))?.text(),
    };
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    expect(rolls).toHaveLength(1);
    const { ref: _ref, ...sent } = rolls[0];
    return { ...view, sent };
  }

  const traitTile = (name: string) => (root: FakeElement) => root.querySelectorAll('div.trait').find(tile => tile.text().includes(name))!.click();

  it.each([[1, 'Agility'], [1, 'Strength'], [3, 'Strength'], [6, 'Agility']])(
    'shows the same heading, applied line, preview and sent roll for a %i-Hope %s roll with every source in v2', async (hope, trait) => {
      const scenario = { ...SCENARIOS[1], hope, level: hope === 3 ? 3 : 4 };
      const v1 = await dialogView(withV2(v1Sheet(scenario), new Set()), traitTile(trait));
      expect(v1.text).toContain('Applied:');
      for (const subset of [SOURCES.map(ref => ref.id), SOURCES.filter((_, i) => i % 2 === 1).map(ref => ref.id)]) {
        const v2 = await dialogView(withV2(v1Sheet(scenario), new Set(subset)), traitTile(trait));
        expect(v2.options).toEqual(v1.options);
        expect(v2.sent.contributions).toEqual(v1.sent.contributions);
        expect(v2.sent.expression).toEqual(v1.sent.expression);
        expect({ ...v2, sent: undefined }).toEqual({ ...v1, sent: undefined });
        expect(v2.sent).toEqual(v1.sent);
      }
    });

  it('shows the same weapon attack and damage dialogs', async () => {
    for (const name of ['Attack', 'Damage']) for (const weapon of [0, 1]) for (const scenario of [SCENARIOS[0], SCENARIOS[1]]) {
      const open = async (root: FakeElement) => {
        await root.buttons('Equipment')[0].click();
        await root.querySelectorAll('button').filter(button => button.text().startsWith(name))[weapon].click();
      };
      const v1 = await dialogView(withV2(v1Sheet(scenario), new Set()), open);
      for (const subset of [SOURCES.map(ref => ref.id), SOURCES.filter((_, i) => i % 2 === 0).map(ref => ref.id)]) {
        const v2 = await dialogView(withV2(v1Sheet(scenario), new Set(subset)), open);
        expect(v2, `${name} ${weapon}`).toEqual(v1);
      }
    }
  });

  it('shows a visible problem line when a v2 roll modifier cannot be evaluated', async () => {
    const c = emptyCharacter('Broken');
    c.mancer = { done: true };
    v2Feature(c, 'Divider', [passiveRoll('div', [{ type: 'rollModifier', value: { expr: '6 / actor.tracks.hp.marked' } }])]);
    expect(syncAutomationState(c)).toBeUndefined();
    const view = await dialogView(c, traitTile('Agility'));
    expect(view.text).toMatch(/Divider: .*could not be evaluated.* Its roll modifiers are not applied./);
  });
});

describe('O2 reaction buttons and feature-action rolls', () => {
  // `rollDuality` seeds a reaction button's first bonus with tags ['reaction', ..., 'action'], and v1 modifiers match any
  // target tag, so `roll: 'action'` modifiers apply to that first bonus. The v2 passive fold sees the same tags and
  // matches action, reaction and damage targets by tag as well, so both agree before and after the dialog recomputes.
  it('applies action-scoped modifiers to the first bonus of a reaction button alike in v1 and v2, and agrees after recompute', async () => {
    const seeded = ['reaction', 'action'];
    const recomputed = ['reaction'];
    const v1 = withV2(v1Sheet(SCENARIOS[1]), new Set());
    for (const subset of [SOURCES.map(ref => ref.id), SOURCES.filter((_, i) => i % 2 === 1).map(ref => ref.id)]) {
      const v2 = withV2(v1Sheet(SCENARIOS[1]), new Set(subset));
      expect(rollBonus(v1, seeded, undefined, false).names).toContain('Ward +1');
      expect(rollBonus(v2, seeded, undefined, false, { tags: seeded })).toEqual(rollBonus(v1, seeded, undefined, false));
      expect(rollBonus(v2, recomputed, undefined, false)).toEqual(rollBonus(v1, recomputed, undefined, false));
    }
    // The rendered reaction button sends the same roll immediately.
    const sent = async (c: CharacterSheet) => {
      const { body } = installFakeDom();
      const rolls: RollRequest[] = [];
      const bus = new SheetBus();
      renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onLog: () => {} });
      await settle();
      bus.reactionRoll!('Reaction', 'Strength');
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      expect(dialog).toBeTruthy();
      const heading = dialog.querySelector('h4')!.text();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      const { ref: _ref, ...request } = rolls[0];
      return { heading, text: dialog.text(), request };
    };
    const expected = await sent(withV2(v1Sheet(SCENARIOS[1]), new Set()));
    expect(expected.heading).toContain('Reaction (+');
    expect(expected.text).toContain('Ward +1');
    expect(await sent(withV2(v1Sheet(SCENARIOS[1]), new Set(SOURCES.map(ref => ref.id))))).toEqual(expected);
  });

  it('gives a feature action roll the same weapon in its first bonus, the panel and recomputes', async () => {
    const strike = async (damage: boolean) => {
      const { body } = installFakeDom();
      const c = emptyCharacter('Striker');
      c.mancer = { done: true };
      c.features = [{ source: 'Class', name: 'Strike', text: '', automation: {
        actions: [{ id: 'strike', label: 'Strike', actionRoll: { trait: 'Agility', attack: true } },
          ...damage ? [{ id: 'hit', label: 'Hit', damage: { dice: '1d6', type: 'physical' as const } }] : []],
      } as Automation }];
      v2Feature(c, 'Weapon Lore', [passiveRoll('lore', [{ type: 'rollModifier', value: 5 }], { expr: 'event.roll.weapon' })]);
      expect(syncAutomationState(c)).toBeUndefined();
      const rolls: RollRequest[] = [];
      const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: request => { rolls.push(request); return true; },
        onLog: () => {} }) as unknown as FakeElement;
      await settle();
      await root.buttons('Strike')[0].click();
      await settle();
      const dialog = body.querySelector('div.dh-rolldlg-backdrop')!;
      return { heading: dialog.querySelector('h4')!.text(), text: dialog.text() };
    };
    // With damage the action rolls as a feature weapon, so the first bonus, the panel and later recomputes all see it.
    expect((await strike(true)).text).toContain('Applied: Weapon Lore +5.');
    expect((await strike(false)).text).not.toContain('Weapon Lore');
  });
});

describe('O2 invalid dice and single-use modifiers', () => {
  const roll = (c: CharacterSheet) => rollBonus(c, ['action', 'trait:Agility'], undefined, false);

  it('reports dice with no whole positive count, and a non-numeric value, instead of folding them', () => {
    const c = emptyCharacter('Dice');
    c.level = 2;
    v2Feature(c, 'Zero', [passiveRoll('z', [{ type: 'rollModifier', dice: { count: { expr: 'actor.level - 2' }, sides: 4 } }])]);
    v2Feature(c, 'Half', [passiveRoll('h', [{ type: 'rollModifier', dice: { count: { expr: 'actor.level / 4' }, sides: 4 } }])]);
    v2Feature(c, 'Fine', [passiveRoll('f', [{ type: 'rollModifier', dice: { count: { expr: 'actor.level' }, sides: 4 } }])]);
    expect(syncAutomationState(c)).toBeUndefined();
    const bonus = roll(c);
    expect(bonus.dice).toEqual(['2d4']);
    expect(bonus.names).toEqual(['Fine +2d4']);
    expect(bonus.problems?.map(item => item.label)).toEqual(['Zero', 'Half']);
    expect(bonus.problems?.[0].problem).toMatch(/dice must be a whole number of dice.*0d4/);
  });

  it('rejects single-use (consume) roll modifiers in the converter and never folds them', () => {
    expect(() => convertV1Automation({ modifiers: [{ roll: 'attack', value: 1, consume: true }] }, 'classes', '/f'))
      .toThrow('Consumable/prepared modifiers');
    const c = emptyCharacter('Prepared');
    c.effects.push({ id: 'p', name: 'Potion', kind: 'buff', until: 'manual', modifiers: [{ roll: 'attack', value: 3, consume: true }] } as ActiveEffect);
    expect(rollBonus(c, ['action', 'attack'], undefined, false)).toMatchObject({ value: 0, names: [], applied: [] });
    expect(rollBonus(c, ['action', 'attack'], undefined, true)).toMatchObject({ value: 3 });
  });
});
