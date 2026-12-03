import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation } from '../automation-v2/convert-v1';
import { armorFrom, cardFrom, type CompendiumEntry, type CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet } from './data';
import { addEffect, syncDerived, type RestKind } from './engine';
import { availableMoves, resolveRest, restPassives, restSlots, type RestOptions } from './rest';
import { restStart } from './rest-v2';
import { syncAutomationState } from './automation-state';
import { sheetSources } from '../automation-v2/dispatch';

// Task RD1: v2 rest choices and downtime actions in the rest dialog. Every maintained entry RD1 makes live is compared with its v1
// original: the rest dialog offers the same moves, switches and slots (by label), and resolving the same picks with the same dice
// leaves the same sheet and the same report lines. The rest's order (v1 resolveRestOnSheet: extra-move benefits, moves and their
// benefits, the other benefits, the rest's own loss, expiry and resets, then the noRecovery benefits) is checked on one sheet holding
// a benefit of every point.

const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'weapons'];
const v1Files = CATEGORIES.map(category => JSON.parse(v1CatalogText(category)) as CompendiumFile);
const liveFiles = CATEGORIES.map(category => JSON.parse(liveCatalogText(category)) as CompendiumFile);
const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

type Slot = 'heritage' | 'feature' | 'card' | 'armor' | 'weapon' | 'item' | 'consumable';
interface Pick { slot: Slot; category: string; id: string; feature?: string }

function lookup(files: CompendiumFile[], pick: Pick): CompendiumEntry {
  const entry = files.find(file => file.category === pick.category)!.entries.find(item => item.id === pick.id)!;
  expect(entry, pick.id).toBeTruthy();
  if (!pick.feature) return structuredClone(entry);
  const feature = (entry as { features?: CompendiumEntry[] }).features?.find(item => item.name === pick.feature);
  expect(feature, `${pick.id}/${pick.feature}`).toBeTruthy();
  return structuredClone(feature!);
}

function place(c: CharacterSheet, pick: Pick, entry: CompendiumEntry): void {
  switch (pick.slot) {
    case 'heritage': c.heritage.push({ source: `Ancestry - ${pick.id}`, name: entry.name, text: '', automation: entry.automation }); break;
    case 'feature': c.features.push({ source: `Class feature - ${pick.id}`, name: entry.name, text: '', automation: entry.automation }); break;
    case 'card': c.loadout.push(cardFrom(entry, c)); break;
    case 'armor': c.activeArmor = armorFrom(entry); break;
    case 'weapon': c.activeWeapons = [{ ...c.activeWeapons[0], name: entry.name, automation: entry.automation }]; break;
    case 'item': c.inventory.push({ name: entry.name, note: '', type: 'gear', qty: 2, automation: entry.automation }); break;
    case 'consumable': c.inventory.push({ name: entry.name, note: '', type: 'consumable', qty: 2, capped: true, automation: entry.automation }); break;
  }
}

/** The same character twice: holding the v1 originals, and holding the live catalog copies. */
function sheets(picks: Pick[], setup: (c: CharacterSheet) => void = () => undefined): { v1: CharacterSheet; v2: CharacterSheet } {
  const make = (files: CompendiumFile[]) => {
    const c = emptyCharacter('Rester');
    c.mancer = { done: true };
    c.level = 5;
    c.traits = c.traits.map(trait => ({ ...trait, mod: trait.name === 'Instinct' ? 2 : 1, spellcast: trait.name === 'Instinct' }));
    c.hp.slots = 6; c.stress.slots = 6; c.hope.slots = 6; c.armorTrack.slots = 4;
    for (const pick of picks) place(c, pick, lookup(files, pick));
    setup(c);
    syncAutomationState(c);
    syncDerived(c);
    return c;
  };
  const v1 = make(v1Files);
  const v2 = make(liveFiles);
  return { v1, v2 };
}

/** Rolls a fixed cycle of faces, whatever the dice expression. */
const dice = (...faces: number[]) => { let i = 0; return () => faces[i++ % faces.length]; };

/**
 * The limited uses a sheet holds, by v1 usage key: v1's `usage` and the v2 counters of its automation state (each mapped onto the
 * source's legacy key, as the state migration maps them), so a v1 use and the v2 counter it became compare as one.
 */
function uses(c: CharacterSheet): Record<string, number> {
  const out: Record<string, number> = {};
  for (const [key, entry] of Object.entries(c.usage ?? {})) if (entry.used) out[key] = entry.used;
  for (const source of sheetSources(c).sources) {
    const counters = c.automationState?.sources[source.key]?.counters ?? {};
    for (const [counter, entry] of Object.entries(counters)) if (entry.used) {
      const key = counter === 'source' ? source.legacyKey ?? source.key : `${source.legacyKey ?? source.key}:${counter.replace(/^action-/, 'action:')}`;
      out[key] = entry.used;
    }
  }
  return out;
}

/** The v2 local resources (not shared pools) of the sheet's sources, by source name. */
function localResources(c: CharacterSheet): Record<string, Record<string, number>> {
  const out: Record<string, Record<string, number>> = {};
  for (const source of sheetSources(c).sources) {
    const values = c.automationState?.sources[source.key]?.resources;
    if (values && Object.keys(values).length) out[source.name] = values;
  }
  return out;
}

/** The comparable state a rest leaves. */
function state(c: CharacterSheet) {
  return { uses: uses(c), localResources: localResources(c), hp: c.hp.on, stress: c.stress.on, armor: c.armorTrack.on, hope: c.hope.on, gold: c.gold,
    resources: Object.fromEntries(Object.entries(c.resources ?? {}).sort()),
    inventory: c.inventory.map(item => [item.name, item.qty]),
    effects: c.effects.map(effect => [effect.name, effect.kind, effect.until]).sort(),
    shortRestsInRow: c.shortRestsInRow, longRestRevision: c.longRestRevision };
}

/** Picks the moves named by label in each sheet's own move IDs. */
function picksFor(c: CharacterSheet, kind: RestKind, labels: string[], options: RestOptions = {}) {
  const slots = restSlots(c, kind, options);
  return labels.map((label, i) => {
    if (!label) return { move: '' };
    const move = slots[i].moves.find(item => item.label === label);
    expect(move, `${label} in ${slots[i].label}`).toBeTruthy();
    return { move: move!.id };
  });
}

/** Switch overrides by label, in each sheet's own switch IDs. */
function optionsFor(c: CharacterSheet, kind: RestKind, switches: Record<string, boolean>): RestOptions {
  const passives = restPassives(c, kind);
  const out: Record<string, boolean> = {};
  for (const [label, on] of Object.entries(switches)) {
    const found = passives.find(item => item.label === label);
    expect(found, label).toBeTruthy();
    out[found!.id] = on;
  }
  return { passives: out };
}

function compare(picks: Pick[], kind: RestKind, moves: string[], options: { switches?: Record<string, boolean>; faces?: number[];
  setup?: (c: CharacterSheet) => void; lines?: (line: string) => string } = {}) {
  const { v1, v2 } = sheets(picks, options.setup);
  for (const pick of picks) expect(isV2(lookup(liveFiles, pick).automation), pick.id).toBe(true);
  // The dialog offers the same moves, switches and slots.
  const view = (c: CharacterSheet) => ({ slots: restSlots(c, kind).map(slot => [slot.label, slot.moves.map(move => move.label)]),
    passives: restPassives(c, kind).map(item => [item.label, item.defaultOn]) });
  expect(view(v2)).toEqual(view(v1));
  const faces = options.faces ?? [3, 5, 2];
  const o1 = optionsFor(v1, kind, options.switches ?? {});
  const o2 = optionsFor(v2, kind, options.switches ?? {});
  expect(restSlots(v2, kind, o2).map(slot => slot.label)).toEqual(restSlots(v1, kind, o1).map(slot => slot.label));
  const r1 = resolveRest(v1, kind, picksFor(v1, kind, moves, o1), o1, dice(...faces));
  const r2 = resolveRest(v2, kind, picksFor(v2, kind, moves, o2), o2, dice(...faces));
  const normalize = options.lines ?? (line => line);
  expect(r2.lines.map(normalize)).toEqual(r1.lines.map(normalize));
  expect(r2.dice).toEqual(r1.dice);
  expect(state(v2)).toEqual(state(v1));
  return { v1, v2, r1, r2 };
}

const warlock = { slot: 'feature', category: 'classes', id: 'warlock', feature: 'Favor' } as const;

describe('v2 downtime actions in the rest dialog (RD1)', () => {
  it('runs every newly live downtime move like its v1 original', () => {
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
      { pick: { slot: 'armor', category: 'armor', id: 'resonant-harness' },
        setup: c => { addEffect(c, { name: 'Vitreous Cracked', kind: 'debuff', until: 'manual', text: '-5', modifiers: [{ stat: 'thresholds', value: -5 }] }, 'Resonant Harness'); } },
      { pick: { slot: 'item', category: 'items', id: 'witherroot-charm' },
        setup: c => { addEffect(c, { name: 'Psychic Residue', kind: 'debuff', until: 'manual', text: 'Disadvantage.' }, 'Witherroot Charm'); } },
    ];
    for (const item of cases) for (const kind of [item.kind ?? 'short', 'long'] as const) {
      const { v1 } = sheets([item.pick], item.setup);
      const own = restSlots(v1, kind)[0].moves.filter(move => move.id.startsWith('act:'));
      expect(own.length, item.pick.id).toBeGreaterThan(0);
      compare([item.pick], kind, [own[0].label], { setup: item.setup });
    }
  });

  it('rolls a downtime table like v1 (the repeat line shows its evaluated dice)', () => {
    const kit = { slot: 'item', category: 'items', id: 'potioncraft-kit' } as const;
    const { v1 } = sheets([kit]);
    const move = restSlots(v1, 'short')[0].moves.find(item => item.id.startsWith('act:'))!;
    // v1 writes the repeat as authored ("1d4+@instinct"); v2 as evaluated ("1d4+2").
    const { r2 } = compare([kit], 'short', [move.label], { faces: [3, 1, 6, 4, 2, 5],
      lines: line => line.replace('1d4+@instinct', '1d4+2') });
    expect(r2.lines).toContain('Potioncraft Kit: 1d4+2 = 3; 3 results');
  });

  it('offers a move only while its requirement is met and refuses it once it is not', () => {
    const harness = { slot: 'armor', category: 'armor', id: 'resonant-harness' } as const;
    const { v2 } = sheets([harness]);
    expect(availableMoves(v2, 'short').some(move => move.id.startsWith('act:'))).toBe(false);
    addEffect(v2, { name: 'Vitreous Cracked', kind: 'debuff', until: 'manual', text: '-5' }, 'Resonant Harness');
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
      source: 'Ally', automation: { rules: [{ id: 'action-prepare', label: 'Prepare', trigger: { type: 'action', timing: 'downtime' },
        steps: [{ type: 'restConfig', rest: 'short' }, { type: 'change', operation: 'clear', resource: { track: 'stress' }, amount: 1 }] }] } } as never);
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
    c.features.push({ source: 'Test', name: 'Brewing', text: '', automation: { rules: [{ id: 'action-brew', label: 'Brew',
      trigger: { type: 'action', timing: 'downtime' }, steps: [{ type: 'applyEffect', effect: { key: 'Brew', name: 'Brew', kind: 'buff',
        duration: 'rest', stacking: 'replaceKey', text: 'Brewed.', automation: { rules: [{ id: 'expired', trigger: { type: 'event', event: 'effect.expired' },
          steps: [{ type: 'report', text: 'The brew wears off.' }] }] } } }] }] } } as never);
    syncAutomationState(c);
    const move = availableMoves(c, 'short').find(item => item.label === 'Brewing: Brew')!;
    const first = resolveRest(c, 'short', [{ move: move.id }]);
    expect(c.effects.map(effect => effect.name)).toEqual(['Brew']);
    expect(first.lines.some(line => line.includes('wears off'))).toBe(false);
    const second = resolveRest(c, 'short', []);
    expect(c.effects).toEqual([]);
    expect(second.lines).toContain('The brew wears off.');
  });

  it("spends Witherroot Charm's long-rest use with its purge like v1 and refreshes it on a long rest", () => {
    const charm = { slot: 'item', category: 'items', id: 'witherroot-charm' } as const;
    const residue = (c: CharacterSheet) => {
      addEffect(c, { name: 'Psychic Residue', kind: 'debuff', until: 'manual', text: 'Disadvantage.' }, 'Witherroot Charm');
    };
    const { v1 } = compare([charm], 'short', ['Witherroot Charm: Purge the charm'], { setup: residue });
    expect(uses(v1)).toEqual({ 'item:Witherroot Charm': 1 });
    const both = sheets([charm], residue);
    for (const c of [both.v1, both.v2]) {
      const move = availableMoves(c, 'short').find(item => item.label === 'Witherroot Charm: Purge the charm')!;
      resolveRest(c, 'short', [{ move: move.id }]);
    }
    expect(uses(both.v2)).toEqual(uses(both.v1));
    expect(uses(both.v2)).toEqual({ 'item:Witherroot Charm': 1 });
    for (const c of [both.v1, both.v2]) resolveRest(c, 'long', []);
    expect(uses(both.v2)).toEqual({});
    expect(uses(both.v1)).toEqual({});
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

  it('applies every newly live rest choice like its v1 original, on and off', () => {
    const wounded = (c: CharacterSheet) => { c.hp.on = 3; c.stress.on = 3; c.armorTrack.on = 2; };
    for (const pick of [sigil, bastion, troll, frost, anlace, bedroll, periapt, sanctuary, pendant, trance] as Pick[])
      for (const kind of ['short', 'long'] as const) {
        compare([pick], kind, ['', ''], { setup: wounded });
        compare([pick], kind, ['', ''], { setup: c => { c.hp.on = 0; c.stress.on = 0; c.armorTrack.on = 0; } });
        const { v1 } = sheets([pick], wounded);
        for (const passive of restPassives(v1, kind))
          compare([pick], kind, ['', ''], { setup: wounded, switches: { [passive.label]: !passive.defaultOn } });
      }
  });

  it('resolves v1\'s rest order: extra moves, moves, the other benefits, the resets, then noRecovery', () => {
    // Patchwork Bastion clears a marked Armor Slot only after the moves (Repair Armor first), Dormant Sigil reads the Armor marked as
    // the rest started, the Elf's and the sanctuary's extra moves take a slot each, and the Periapt reads HP and Stress after the
    // rest's resets.
    const picks = [bastion, frost, bedroll, periapt, sanctuary, trance] as Pick[];
    const setup = (c: CharacterSheet) => { c.hp.on = 2; c.stress.on = 2; c.armorTrack.on = 1; c.hope.on = 2; };
    const { v1 } = sheets(picks, setup);
    expect(restSlots(v1, 'short', optionsFor(v1, 'short', { 'Temporal Sanctuary: resting in the temporal sanctuary: +1 downtime move': true })))
      .toHaveLength(4);
    for (const kind of ['short', 'long'] as const) {
      const moves = kind === 'short' ? ['Repair Armor (1d4+Tier Armor Slots)', 'Clear Stress (1d4+Tier)', 'Prepare (alone): gain 1 Hope', 'Tend to Wounds (1d4+Tier HP)']
        : ['Repair All Armor', 'Clear All Stress', 'Prepare (alone): gain 1 Hope', 'Work on a Project'];
      compare(picks, kind, moves, { setup, switches: { 'Temporal Sanctuary: resting in the temporal sanctuary: +1 downtime move': true } });
      // Nothing cleared: the Periapt's benefit applies after the resets (its effect outlives this rest).
      const { v2 } = compare(picks, kind, ['Prepare (alone): gain 1 Hope'], { setup: c => { setup(c); c.hp.on = 0; c.stress.on = 0; c.armorTrack.on = 0; } });
      expect(v2.effects.map(effect => effect.name)).toContain('Attack and Damage +2');
    }
    // Dormant Sigil's switch reads the Armor marked as the rest started, not after the moves.
    compare([sigil], 'long', ['Repair All Armor'], { setup: c => { c.armorTrack.on = 1; c.stress.on = 2; } });
    compare([sigil], 'long', ['Repair All Armor'], { setup: c => { c.armorTrack.on = 0; c.stress.on = 2; } });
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
    expect(live.automation).toEqual(convertV1Automation(v1.automation, 'classes', '/automation', new Map(), 'Favor'));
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
    expect(() => convert({ rest: { passives: [{ id: 'x', label: 'X', defaultOn: true, chooseAlly: true }] } })).toThrow(/chooseAlly/);
    expect(() => convert({ rest: { modifiers: [{ move: 'repair', repairAllies: 1 }] } })).toThrow(/modifiers/);
  });
});
