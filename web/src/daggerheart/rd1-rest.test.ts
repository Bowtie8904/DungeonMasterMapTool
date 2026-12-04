import { describe, expect, it } from 'vitest';
import { compactAutomation, convertV1Automation } from '../automation-v2/convert-v1';
import { emptyCharacter, type CharacterSheet } from './data';
import { type RestKind } from './engine';
import { availableMoves, resolveRest, restPassives, restSlots } from './rest';
import { restStart } from './rest-v2';
import { syncAutomationState } from './automation-state';

// Task RD1: v2 rest choices and downtime actions in the rest dialog. Every maintained entry RD1 made live was compared with its v1
// original; since v1 rest automation is retired (task M2) the live side alone is rested and its dialog, report lines and sheet are
// pinned by snapshot (recorded from the v2 results the parity tests had matched against v1). The rest's order (v1
// resolveRestOnSheet: extra-move benefits, moves and their benefits, the other benefits, the rest's own loss, expiry and resets, then
// the noRecovery benefits) is checked on one sheet holding a benefit of every point.

import { dice, liveFiles, lookup, optionsFor, picksFor, sheets, state, uses, v1Files, type Pick } from './rest-parity-support';
import { withTexts } from '../automation-v2/test-texts';

const warlock = { slot: 'feature', category: 'classes', id: 'warlock', feature: 'Favor' } as const;

/** Rests the live (v2) sheet with the picks and dice and returns what the v1 parity compared. */
function rest(picks: Pick[], kind: RestKind, moves: string[], options: { switches?: Record<string, boolean>; faces?: number[];
  setup?: (c: CharacterSheet) => void } = {}) {
  const c = sheets(picks, options.setup).v2;
  const view = { slots: restSlots(c, kind).map(slot => `${slot.label}: ${slot.moves.map(move => move.label).join(' | ')}`),
    passives: restPassives(c, kind).map(item => [item.label, item.defaultOn]) };
  const o = optionsFor(c, kind, options.switches ?? {});
  const slots = restSlots(c, kind, o).map(slot => slot.label);
  const r = resolveRest(c, kind, picksFor(c, kind, moves, o), o, dice(...options.faces ?? [3, 5, 2]));
  return { c, r, snapshot: { view, slots, lines: r.lines, dice: r.dice, state: state(c) } };
}

/** A v2 instance of an effect a source applied (the retired v1 addEffect's shape). */
const pushEffect = (c: CharacterSheet, name: string, source: string, text: string, automation?: unknown) => {
  c.effects.push({ id: `e-${name}`, key: name, name, kind: 'debuff', stacking: 'replaceKey', until: 'manual', text, source,
    ...automation ? { automation } : {} } as never);
};
const vitreous = (c: CharacterSheet) => pushEffect(c, 'Vitreous Cracked', 'Resonant Harness', '-5',
  { rules: [{ id: 'modifiers-0', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'thresholds', value: -5 }] }] });
const residue = (c: CharacterSheet) => pushEffect(c, 'Psychic Residue', 'Witherroot Charm', 'Disadvantage.');

describe('v2 downtime actions in the rest dialog (RD1)', () => {
  it('runs every newly live downtime move as its v1 original did', () => {
    const cases: Array<{ pick: Pick; setup?: (c: CharacterSheet) => void; kind?: RestKind }> = [
      { pick: warlock, setup: c => { c.resources = { favor: 1 }; } },
      { pick: { slot: 'consumable', category: 'consumables', id: 'arcane-stuffing' } },
      { pick: { slot: 'consumable', category: 'consumables', id: 'gyre-cap' } },
      { pick: { slot: 'consumable', category: 'consumables', id: 'martyrs-grass' }, setup: c => { c.stress.on = 4; } },
      { pick: { slot: 'consumable', category: 'consumables', id: 'mucin-of-slipperiness' } },
      { pick: { slot: 'item', category: 'items', id: 'paragons-chain' } },
      { pick: { slot: 'item', category: 'items', id: 'alconite-crystal' }, setup: c => { c.resources = { alconite: 0 }; } },
      { pick: { slot: 'item', category: 'items', id: 'superior-alconite-crystal' }, setup: c => { c.resources = { superior_alconite: 0 }; } },
      { pick: { slot: 'item', category: 'items', id: 'croakroot-pad' } },
      { pick: { slot: 'item', category: 'items', id: 'quill-of-memory' } },
      { pick: { slot: 'item', category: 'items', id: 'tome-of-ancient-knowledge' } },
      { pick: { slot: 'item', category: 'items', id: 'minor-stamina-potion-recipe' } },
      { pick: { slot: 'item', category: 'items', id: 'vial-of-darksmoke-recipe' } },
      { pick: { slot: 'card', category: 'domain-cards', id: 'forager' } },
      { pick: { slot: 'armor', category: 'armor', id: 'resonant-harness' }, setup: vitreous },
      { pick: { slot: 'item', category: 'items', id: 'witherroot-charm' }, setup: residue },
    ];
    for (const item of cases) for (const kind of [item.kind ?? 'short', 'long'] as const) {
      const { v2 } = sheets([item.pick], item.setup);
      const own = restSlots(v2, kind)[0].moves.filter(move => move.id.startsWith('act:'));
      expect(own.length, item.pick.id).toBeGreaterThan(0);
      expect(rest([item.pick], kind, [own[0].label], { setup: item.setup }).snapshot).toMatchSnapshot(`${item.pick.id} ${kind}`);
    }
  });

  it('rolls a downtime table as v1 did (the repeat line shows its evaluated dice)', () => {
    const kit = { slot: 'item', category: 'items', id: 'potioncraft-kit' } as const;
    const { v2 } = sheets([kit]);
    const move = restSlots(v2, 'short')[0].moves.find(item => item.id.startsWith('act:'))!;
    const { r, snapshot } = rest([kit], 'short', [move.label], { faces: [3, 1, 6, 4, 2, 5] });
    expect(r.lines).toContain('Potioncraft Kit: 1d4+2 = 3; 3 results');
    expect(snapshot).toMatchSnapshot();
  });

  it('offers a move only while its requirement is met and refuses it once it is not', () => {
    const harness = { slot: 'armor', category: 'armor', id: 'resonant-harness' } as const;
    const { v2 } = sheets([harness]);
    expect(availableMoves(v2, 'short').some(move => move.id.startsWith('act:'))).toBe(false);
    vitreous(v2);
    const move = availableMoves(v2, 'short').find(item => item.id.startsWith('act:'))!;
    expect(move.label).toBe('Resonant Harness: Repair Vitreous armor');
    resolveRest(v2, 'short', [{ move: move.id }]);
    expect(v2.effects.some(effect => effect.name === 'Vitreous Cracked')).toBe(false);
    expect(() => resolveRest(v2, 'short', [{ move: move.id }])).toThrow('that move is not available');
  });

  it('lists and runs the downtime actions of an active v2 effect (the hook of a party grant, K4)', () => {
    const c = emptyCharacter('Granted');
    c.mancer = { done: true };
    c.level = 3;
    c.stress.slots = 6; c.stress.on = 2;
    c.effects.push({ id: 'grant', key: 'Martial Preparation', name: 'Martial Preparation', kind: 'buff', until: 'manual', text: 'Granted.',
      source: 'Ally', automation: withTexts({ rules: [{ id: 'action-prepare', label: 'Prepare', trigger: { type: 'action', timing: 'downtime' },
        steps: [{ type: 'restConfig', rest: 'short' }, { type: 'change', operation: 'clear', resource: { track: 'stress' }, amount: 1 }] }] },
        'Martial Preparation') } as never);
    syncAutomationState(c);
    expect(availableMoves(c, 'long').some(move => move.label === 'Martial Preparation: Prepare')).toBe(false);
    const move = availableMoves(c, 'short').find(item => item.label === 'Martial Preparation: Prepare');
    expect(move).toBeTruthy();
    const result = resolveRest(c, 'short', [{ move: move!.id }]);
    expect(result.lines).toContain('Martial Preparation: Prepare: cleared 1 Stress');
    expect(c.stress.on).toBe(1);
  });

  it('consumes a consumable downtime move and offers none once it is used up', () => {
    const tea = { slot: 'consumable', category: 'consumables', id: 'gyre-cap' } as const;
    const { v2 } = sheets([tea], c => { c.inventory[0].qty = 1; });
    const move = availableMoves(v2, 'short').find(item => item.id.startsWith('act:'))!;
    resolveRest(v2, 'short', [{ move: move.id }]);
    expect(v2.inventory[0].qty).toBe(0);
    expect(v2.effects.map(effect => effect.name)).toContain('Gyre Cap Tea');
    expect(availableMoves(v2, 'short').some(item => item.id.startsWith('act:'))).toBe(false);
  });
});

describe('rest-created effects and limited uses (RD1)', () => {
  it('keeps a rest-duration v2 effect a downtime move applies until the next rest, expiring it then', () => {
    const c = emptyCharacter('Brewer');
    c.mancer = { done: true };
    c.level = 3;
    c.features.push({ source: 'Test', name: 'Brewing', text: '', automation: withTexts({ rules: [{ id: 'action-brew', label: 'Brew',
      trigger: { type: 'action', timing: 'downtime' }, steps: [{ type: 'applyEffect', effect: { key: 'Brew', name: 'Brew', kind: 'buff',
        duration: 'rest', stacking: 'replaceKey', text: 'Brewed.', automation: { rules: [{ id: 'expired', trigger: { type: 'event', event: 'effect.expired' },
          steps: [{ type: 'report', text: 'The brew wears off.' }] }] } } }] }] }, 'Brewing', 'Test') } as never);
    syncAutomationState(c);
    const move = availableMoves(c, 'short').find(item => item.label === 'Brewing: Brew')!;
    const first = resolveRest(c, 'short', [{ move: move.id }]);
    expect(c.effects.map(effect => effect.name)).toEqual(['Brew']);
    expect(first.lines.some(line => line.includes('wears off'))).toBe(false);
    const second = resolveRest(c, 'short', []);
    expect(c.effects).toEqual([]);
    expect(second.lines).toContain('The brew wears off.');
  });

  it("spends Witherroot Charm's long-rest use with its purge as v1 did and refreshes it on a long rest", () => {
    const charm = { slot: 'item', category: 'items', id: 'witherroot-charm' } as const;
    const { c } = rest([charm], 'short', ['Witherroot Charm: Purge the charm'], { setup: residue });
    expect(uses(c)).toEqual({ 'item:Witherroot Charm': 1 });
    expect(c.effects.some(effect => effect.name === 'Psychic Residue')).toBe(false);
    resolveRest(c, 'long', []);
    expect(uses(c)).toEqual({});
  });
});

describe('v2 rest choices in the rest dialog (RD1)', () => {
  const sigil = { slot: 'armor', category: 'armor', id: 'dormant-sigil-armor' } as const;
  const bastion = { slot: 'armor', category: 'armor', id: 'patchwork-bastion' } as const;
  const troll = { slot: 'armor', category: 'armor', id: 'trollhide-cuirass' } as const;
  const frost = { slot: 'heritage', category: 'communities', id: 'frostborne', feature: 'Hardy' } as const;
  const anlace = { slot: 'weapon', category: 'weapons', id: 'blessed-anlace' } as const;
  const bedroll = { slot: 'item', category: 'items', id: 'premium-bedroll' } as const;
  const periapt = { slot: 'item', category: 'items', id: 'insomniacs-periapt' } as const;
  const sanctuary = { slot: 'item', category: 'items', id: 'temporal-sanctuary' } as const;
  const pendant = { slot: 'item', category: 'items', id: 'timekeepers-pendant' } as const;
  const trance = { slot: 'heritage', category: 'ancestries', id: 'elf', feature: 'Celestial Trance' } as const;

  it('applies every newly live rest choice as its v1 original did, on and off', () => {
    const wounded = (c: CharacterSheet) => { c.hp.on = 3; c.stress.on = 3; c.armorTrack.on = 2; };
    for (const pick of [sigil, bastion, troll, frost, anlace, bedroll, periapt, sanctuary, pendant, trance] as Pick[])
      for (const kind of ['short', 'long'] as const) {
        expect(rest([pick], kind, ['', ''], { setup: wounded }).snapshot).toMatchSnapshot(`${pick.id} ${kind} wounded`);
        expect(rest([pick], kind, ['', ''], { setup: c => { c.hp.on = 0; c.stress.on = 0; c.armorTrack.on = 0; } }).snapshot)
          .toMatchSnapshot(`${pick.id} ${kind} unhurt`);
        const { v2 } = sheets([pick], wounded);
        for (const passive of restPassives(v2, kind))
          expect(rest([pick], kind, ['', ''], { setup: wounded, switches: { [passive.label]: !passive.defaultOn } }).snapshot)
            .toMatchSnapshot(`${pick.id} ${kind} ${passive.label} ${!passive.defaultOn}`);
      }
  });

  it('resolves v1\'s rest order: extra moves, moves, the other benefits, the resets, then noRecovery', () => {
    // Patchwork Bastion clears a marked Armor Slot only after the moves (Repair Armor first), Dormant Sigil reads the Armor marked as
    // the rest started, the Elf's and the sanctuary's extra moves take a slot each, and the Periapt reads HP and Stress after the
    // rest's resets.
    const picks = [bastion, frost, bedroll, periapt, sanctuary, trance] as Pick[];
    const setup = (c: CharacterSheet) => { c.hp.on = 2; c.stress.on = 2; c.armorTrack.on = 1; c.hope.on = 2; };
    const { v2 } = sheets(picks, setup);
    expect(restSlots(v2, 'short', optionsFor(v2, 'short', { 'Temporal Sanctuary: resting in the temporal sanctuary: +1 downtime move': true })))
      .toHaveLength(4);
    for (const kind of ['short', 'long'] as const) {
      const moves = kind === 'short' ? ['Repair Armor (1d4+Tier Armor Slots)', 'Clear Stress (1d4+Tier)', 'Prepare (alone): gain 1 Hope', 'Tend to Wounds (1d4+Tier HP)']
        : ['Repair All Armor', 'Clear All Stress', 'Prepare (alone): gain 1 Hope', 'Work on a Project'];
      expect(rest(picks, kind, moves, { setup, switches: { 'Temporal Sanctuary: resting in the temporal sanctuary: +1 downtime move': true } }).snapshot)
        .toMatchSnapshot(`all ${kind}`);
      // Nothing cleared: the Periapt's benefit applies after the resets (its effect outlives this rest).
      const { c, snapshot } = rest(picks, kind, ['Prepare (alone): gain 1 Hope'], { setup: c => { setup(c); c.hp.on = 0; c.stress.on = 0; c.armorTrack.on = 0; } });
      expect(c.effects.map(effect => effect.name)).toContain('Attack and Damage +2');
      expect(snapshot).toMatchSnapshot(`nothing cleared ${kind}`);
    }
    // Dormant Sigil's switch reads the Armor marked as the rest started, not after the moves.
    expect(rest([sigil], 'long', ['Repair All Armor'], { setup: c => { c.armorTrack.on = 1; c.stress.on = 2; } }).snapshot).toMatchSnapshot('sigil marked');
    expect(rest([sigil], 'long', ['Repair All Armor'], { setup: c => { c.armorTrack.on = 0; c.stress.on = 2; } }).snapshot).toMatchSnapshot('sigil unmarked');
  });

  it('reads the rest start every rest event receives', () => {
    const { v2 } = sheets([sigil], c => { c.hp.on = 2; c.stress.on = 1; c.armorTrack.on = 3; c.hope.on = 4; });
    expect(restStart(v2)).toEqual({ hp: 2, stress: 1, armor: 3, hope: 4 });
  });
});

describe('the live Warlock Favor reward (RD1 released the class entry)', () => {
  it('is the conversion of its v1 original, whose roll card offers and refusals i8-parity.test.ts compares with v1', () => {
    const v1 = lookup(v1Files, warlock);
    const live = lookup(liveFiles, warlock);
    expect(live.automation).toEqual(compactAutomation(convertV1Automation(v1.automation, 'classes', '/automation', new Map(), 'Favor')));
  });
});

describe('the RD1 conversion of rest benefits and downtime metadata', () => {
  const convert = (automation: unknown, category: Parameters<typeof convertV1Automation>[1] = 'items') =>
    convertV1Automation(automation, category, '/automation', new Map());

  it('places each rest benefit at v1\'s point of the rest and declares what the rest reads', () => {
    const converted = convert({ rest: { extraMoves: 1, longMovesInShort: true, passives: [
      { id: 'extra', label: 'Extra', defaultOn: false, extraMoves: 2, rest: 'long', cost: { hope: 1 } },
      { id: 'move', label: 'Move', defaultOn: true, move: 'stress', bonus: 1 },
      { id: 'armor', label: 'Armor', defaultOn: true, condition: 'armorMarked', steps: [{ op: 'clear', resource: 'armor', amount: 1 }] },
      { id: 'none', label: 'None', defaultOn: true, condition: 'noRecovery', steps: [{ op: 'gain', resource: 'hope', amount: 1 }] },
      { id: 'twice', label: 'Twice', defaultOn: false, reroll: true },
    ] } });
    expect(converted.rules.map(rule => [rule.id, rule.trigger])).toEqual([
      ['rest-config', { type: 'passive' }],
      ['rest-extra', { type: 'event', event: 'rest.started', activation: 'optional' }],
      ['rest-move', { type: 'event', event: 'rest.move', activation: 'optional', defaultOn: true }],
      ['rest-armor', { type: 'event', event: 'rest.completed', activation: 'optional', defaultOn: true }],
      ['rest-none', { type: 'event', event: 'rest.ended', activation: 'optional', defaultOn: true }],
      ['rest-twice', { type: 'event', event: 'rest.started', activation: 'optional' }],
    ]);
    expect(converted.rules[0].steps).toEqual([{ type: 'restConfig', extraMoves: 1, longMovesInShort: true }]);
    expect(converted.rules[1].steps[0]).toEqual({ type: 'restConfig', rest: 'long', extraMoves: 2 });
    expect(converted.rules[2].steps).toEqual([{ type: 'restConfig', move: 'stress', bonus: 1 }]);
    expect(converted.rules[3].condition).toEqual({ expr: 'actor.tracks.armor.marked > 0' });
    expect(converted.rules[4].condition).toEqual({ expr: 'actor.tracks.hp.marked == event.rest.start.hp && actor.tracks.stress.marked == event.rest.start.stress' });
    expect(converted.rules[5].steps).toEqual([{ type: 'restConfig', reroll: true }]);
  });

  it('converts downtime metadata to the rule\'s restConfig and rejects what v1 never reads', () => {
    const converted = convert({ actions: [
      { id: 'brew', label: 'Brew', timing: 'downtime', downtime: { rest: 'long', additional: true, consumeItem: true,
        table: { expression: '1d6', repeat: '1d4+@instinct', outcomes: ['A', 'B'] } } },
      { id: 'craft', label: 'Craft', timing: 'downtime', downtime: { craft: 'minor-health-potion' } },
    ] });
    expect(converted.rules[0].steps).toEqual([
      { type: 'restConfig', rest: 'long', additional: true, table: { dice: { count: 1, sides: 6 }, outcomes: ['A', 'B'],
        repeat: { count: 1, sides: 4, bonus: { expr: 'actor.base.traits.Instinct' } } } },
      { type: 'consumeItem', amount: 1 },
    ]);
    expect(converted.rules[1].steps).toEqual([{ type: 'restConfig', craft: 'minor-health-potion' }]);
    expect(() => convert({ actions: [{ id: 'x', label: 'X', downtime: { rest: 'short' } }] })).toThrow(/downtime timing/);
    expect(() => convert({ actions: [{ id: 'x', label: 'X', timing: 'downtime', downtime: { craft: 'y' } }] }, 'classes')).toThrow(/inventory recipe/);
    expect(() => convert({ actions: [{ id: 'x', label: 'X', timing: 'downtime', downtime: { table: { expression: '1d6', outcomes: ['A'], forage: true } } }] }))
      .toThrow(/loadout card/);
    expect(() => convert({ rest: { passives: [{ id: 'x', label: 'X', defaultOn: true, extraMoves: 1, move: 'stress' }] } })).toThrow(/different points/);
    expect(() => convert({ rest: { passives: [{ id: 'x', label: 'X', defaultOn: true, reroll: true, steps: [] }] } })).toThrow(/reroll benefit/);
    // Task Z2: an ally benefit converts only as v1's host grants it (a short rest, with steps); an ally repair beside other fields rejects.
    expect(() => convert({ rest: { passives: [{ id: 'x', label: 'X', defaultOn: true, chooseAlly: true }] } })).toThrow(/long rest/);
    expect(() => convert({ rest: { modifiers: [{ move: 'repair', repairAllies: 1, bonus: 1 }] } })).toThrow(/bonus/);
  });
});
