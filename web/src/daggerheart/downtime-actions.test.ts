import { describe, expect, it } from 'vitest';
import { emptyCharacter, type CharacterSheet } from './data';
import { availableMoves, resolveRest, restPassives, restSlots } from './rest';
import { restStart } from './rest-rules';
import { syncAutomationState } from './automation-state';
import { sharedPlural, sharedText } from './text-catalog';
import { dice, lookup, catalogFiles, nameOf, optionsFor, picksFor, ruleLabel, ruleLine, sheet, trackChange, uses, type Pick } from '../test-support/rest';
import { withTexts } from '../test-support/automation-texts';

// Automation rest choices and downtime actions in the rest dialog, on test catalog entries (one per mechanism). The rest's order
// (extra-move benefits, moves and their benefits, the other benefits, the rest's own loss, expiry and resets, then the rest.ended
// benefits) is checked on one sheet holding a benefit of every point.

const BREW = { slot: 'consumable', category: 'consumables', id: 'test-downtime-brew' } as const;
const PURGE = { slot: 'item', category: 'items', id: 'test-purge-charm' } as const;
const REPAIR = { slot: 'armor', category: 'armor', id: 'test-repair-downtime-armor' } as const;
const KIT = { slot: 'item', category: 'items', id: 'test-ingredient-kit' } as const;
const CONDITIONS = { slot: 'armor', category: 'armor', id: 'test-rest-condition-armor' } as const;
const MENDING = { slot: 'heritage', category: 'communities', id: 'test-community', feature: 'Test Rest Mending' } as const;
const VIGIL = { slot: 'item', category: 'items', id: 'test-vigil-periapt' } as const;
const POTION = { slot: 'consumable', category: 'consumables', id: 'test-extra-move-potion' } as const;
const EXTRA_MOVE = { slot: 'heritage', category: 'ancestries', id: 'test-rest-ancestry', feature: 'Test Extra Move' } as const;

/** An instance of an effect a source applied. */
const pushEffect = (c: CharacterSheet, name: string, source: string) => {
  c.effects.push({ id: `e-${name}`, key: name, name, kind: 'debuff', stacking: 'replaceKey', until: 'manual', text: 'x', source } as never);
};
/** The downtime move of the picked entry's rule `ruleId` in the first slot. */
const moveOf = (c: CharacterSheet, pick: Pick, ruleId: string) => availableMoves(c, 'short').find(move => move.id.endsWith(`|${ruleId}`)
  && move.label.startsWith(`${nameOf(pick)}: `));

describe('downtime actions in the rest dialog', () => {
  it('runs the steps of a downtime action and reports them under its source and label', () => {
    // An effect until the next rest and the item used up.
    const brewer = sheet([BREW]);
    const brew = moveOf(brewer, BREW, 'action-brew')!;
    expect(brew.label).toBe(`${nameOf(BREW)}: ${ruleLabel(BREW, 'action-brew')}`);
    const r = resolveRest(brewer, 'short', [{ move: brew.id }], {}, dice(2));
    expect(r.lines).toEqual([ruleLine(nameOf(BREW), ruleLabel(BREW, 'action-brew'), sharedText('report.effect.gained', { effect: 'Test Brew Effect' }))]);
    expect(brewer.effects.map(effect => [effect.name, effect.until, effect.source])).toEqual([['Test Brew Effect', 'rest', nameOf(BREW)]]);
    expect(brewer.inventory[0].qty).toBe(1);
    // A let, a clear of a whole track, a report reading the let and a debuff on the resting character.
    const c = emptyCharacter('Sleeper');
    c.mancer = { done: true };
    c.stress.slots = 6; c.stress.on = 4;
    c.features.push({ source: 'Test', name: 'Slumber', text: '', automation: withTexts({ rules: [{ id: 'action-sleep', label: 'Sleep',
      trigger: { type: 'action', timing: 'downtime' }, steps: [{ type: 'let', as: 'reportAmount', value: 3 },
        { type: 'change', operation: 'clear', resource: { track: 'stress' }, amount: 'all' },
        { type: 'report', text: 'Slept {amount}.', values: { amount: { expr: 'results.reportAmount' } } },
        { type: 'applyEffect', effect: { key: 'Groggy', name: 'Groggy', kind: 'debuff', duration: 'rest', stacking: 'replaceKey', text: 'Groggy.' } }] }] },
      'Slumber') } as never);
    syncAutomationState(c);
    const sleep = availableMoves(c, 'short').find(move => move.id === 'act:feat:Slumber|action-sleep')!;
    expect(resolveRest(c, 'short', [{ move: sleep.id }]).lines).toEqual([ruleLine('Slumber', 'Sleep', trackChange('clear', 4, 'stress'), 'Slept 3.',
      sharedText('report.effect.afflicted', { effect: 'Groggy' }))]);
    expect(c.stress.on).toBe(0);
    expect(c.effects.map(effect => [effect.name, effect.kind])).toEqual([['Groggy', 'debuff']]);
  });

  it('rolls a downtime table: the repeat roll with its evaluated dice, then one result per count, items named for the report', () => {
    const c = sheet([KIT]);
    const move = moveOf(c, KIT, 'action-ingredients')!;
    const r = resolveRest(c, 'short', [{ move: move.id }], {}, dice(3, 1, 6, 4, 2, 5));
    const table = (lookup(catalogFiles, KIT).automation as unknown as { rules: Array<{ steps: Array<{ table: { outcomes: Array<string | { item: string }> } }> }> })
      .rules[0].steps[0].table;
    const outcome = (face: number) => { const entry = table.outcomes[face - 1]; return typeof entry === 'string' ? entry : entry.item; };
    const name = nameOf(KIT);
    // The repeat dice add the Instinct of the sheet (2).
    expect(r.lines).toEqual([ruleLine(name, ruleLabel(KIT, 'action-ingredients')),
      sharedPlural('rest.table.repeat', 3, { source: name, dice: '1d4+2', result: '3', count: 3 }),
      ...[1, 6, 4].map(face => sharedText('rest.table.result', { source: name, dice: '1d6', result: String(face), text: outcome(face) }))]);
    expect(r.dice!.map(die => [die.line, die.expression, die.value])).toEqual([[1, '1d4+2', 3], [2, '1d6', 1], [3, '1d6', 6], [4, '1d6', 4]]);
    // The fourth outcome is an item: its line is reported for the host to link.
    expect(r.items).toEqual([{ line: 4, name: 'Test Plain Item' }]);
  });

  it('offers a move only while its requirement is met and refuses it once it is not', () => {
    const c = sheet([REPAIR]);
    expect(moveOf(c, REPAIR, 'action-repair')).toBeUndefined();
    pushEffect(c, 'Test Cracked', nameOf(REPAIR));
    const move = moveOf(c, REPAIR, 'action-repair')!;
    expect(move.label).toBe(`${nameOf(REPAIR)}: ${ruleLabel(REPAIR, 'action-repair')}`);
    const r = resolveRest(c, 'short', [{ move: move.id }]);
    expect(r.lines).toEqual([ruleLine(nameOf(REPAIR), ruleLabel(REPAIR, 'action-repair'), sharedText('report.effect.ended', { effect: 'Test Cracked' }))]);
    expect(c.effects.some(effect => effect.name === 'Test Cracked')).toBe(false);
    expect(() => resolveRest(c, 'short', [{ move: move.id }])).toThrow(sharedText('rest.blocked.moveUnavailable', { slot: sharedText('rest.slot.move', { number: 1 }) }));
  });

  it('lists and runs the downtime actions of an active effect (the hook of a party grant)', () => {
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
    expect(result.lines).toContain(ruleLine('Martial Preparation', 'Prepare', trackChange('clear', 1, 'stress')));
    expect(c.stress.on).toBe(1);
  });

  it('consumes a consumable downtime move and offers none once it is used up', () => {
    const c = sheet([BREW], c => { c.inventory[0].qty = 1; });
    const move = moveOf(c, BREW, 'action-brew')!;
    resolveRest(c, 'short', [{ move: move.id }]);
    expect(c.inventory[0].qty).toBe(0);
    expect(c.effects.map(effect => effect.name)).toContain('Test Brew Effect');
    expect(moveOf(c, BREW, 'action-brew')).toBeUndefined();
  });
});

describe('rest-created effects and limited uses', () => {
  it('keeps a rest-duration effect a downtime move applies until the next rest, expiring it then', () => {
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

  it('spends a long-rest use with a downtime move and refreshes it on a long rest', () => {
    const c = sheet([PURGE], c => pushEffect(c, 'Test Residue', 'Test'));
    const move = moveOf(c, PURGE, 'action-purge')!;
    resolveRest(c, 'short', [{ move: move.id }]);
    expect(uses(c)).toEqual({ [`item:${nameOf(PURGE)}`]: 1 });
    expect(c.effects.some(effect => effect.name === 'Test Residue')).toBe(false);
    // Spent, the move is not offered until a long rest refreshes it.
    expect(moveOf(c, PURGE, 'action-purge')).toBeUndefined();
    resolveRest(c, 'long', []);
    expect(uses(c)).toEqual({});
    expect(moveOf(c, PURGE, 'action-purge')).toBeDefined();
  });
});

describe('rest choices in the rest dialog', () => {
  it('reads a choice\'s condition on the sheet after the moves, or on the rest start, and lets the player switch it off', () => {
    const patch = (amount: number) => ruleLine(nameOf(CONDITIONS), ruleLabel(CONDITIONS, 'rest-patch'), trackChange('clear', amount, 'armor'));
    const calm = (amount: number) => ruleLine(nameOf(CONDITIONS), ruleLabel(CONDITIONS, 'rest-calm'), trackChange('clear', amount, 'stress'));
    for (const kind of ['short', 'long'] as const) {
      const fresh = sheet([CONDITIONS]);
      expect(restPassives(fresh, kind).map(item => [item.label, item.defaultOn])).toEqual([
        [`${nameOf(CONDITIONS)}: ${ruleLabel(CONDITIONS, 'rest-patch')}`, true], [`${nameOf(CONDITIONS)}: ${ruleLabel(CONDITIONS, 'rest-calm')}`, true]]);
      // Marked Armor: the patch clears one more, the calm (no Armor marked as the rest started) does not apply.
      const marked = sheet([CONDITIONS], c => { c.armorTrack.on = 2; c.stress.on = 2; });
      expect(resolveRest(marked, kind, [], {}, dice(1)).lines).toEqual([patch(1)]);
      expect([marked.armorTrack.on, marked.stress.on]).toEqual([1, 2]);
      // Repairing all Armor first: the patch finds none marked, the calm still reads the start.
      const repaired = sheet([CONDITIONS], c => { c.armorTrack.on = 1; c.stress.on = 2; });
      expect(resolveRest(repaired, 'long', picksFor(repaired, 'long', ['repair-all']), {}, dice(1)).lines.slice(1)).toEqual([]);
      // Unmarked as the rest started: the calm clears 1 Stress.
      const unmarked = sheet([CONDITIONS], c => { c.armorTrack.on = 0; c.stress.on = 2; });
      expect(resolveRest(unmarked, kind, [], {}, dice(1)).lines).toEqual([calm(1)]);
      expect(unmarked.stress.on).toBe(1);
      // Switched off, neither applies.
      const off = sheet([CONDITIONS], c => { c.armorTrack.on = 0; c.stress.on = 2; });
      const o = optionsFor(off, kind, Object.fromEntries(restPassives(off, kind).map(item => [item.label, false])));
      expect(resolveRest(off, kind, [], o, dice(1)).lines).toEqual([]);
      expect(off.stress.on).toBe(2);
    }
  });

  it('resolves the rest order: extra moves, moves, the other benefits, the resets, then rest.ended', () => {
    // The armor's patch clears a marked Armor Slot only after the moves (Repair Armor first), the potion and the ancestry feature
    // add a slot each, and the vigil reads HP and Stress after the rest's resets.
    const picks = [CONDITIONS, MENDING, VIGIL, POTION, EXTRA_MOVE] as Pick[];
    const setup = (c: CharacterSheet) => { c.hp.on = 2; c.stress.on = 2; c.armorTrack.on = 2; c.hope.on = 2; };
    const potion = `${nameOf(POTION)}: ${ruleLabel(POTION, 'rest-drink')}`;
    const drink = ruleLine(nameOf(POTION), ruleLabel(POTION, 'rest-drink'));
    const mending = (amount: number) => ruleLine(nameOf(MENDING), ruleLabel(MENDING, 'rest-recovery'), trackChange('clear', amount, 'hp'));
    const patch = ruleLine(nameOf(CONDITIONS), ruleLabel(CONDITIONS, 'rest-patch'), trackChange('clear', 1, 'armor'));
    for (const kind of ['short', 'long'] as const) {
      const c = sheet(picks, setup);
      const o = optionsFor(c, kind, { [potion]: true });
      expect(restSlots(c, kind, o)).toHaveLength(4);
      const moves = kind === 'short' ? ['repair', 'stress', 'prepare', 'tend'] : ['stress-all', 'prepare', 'project', ''];
      const r = resolveRest(c, kind, picksFor(c, kind, moves, o), o, dice(1));
      if (kind === 'short') {
        // The potion first, the four moves, then the heritage's and the armor's benefits (source order); the vigil does not apply.
        expect(r.lines[0]).toBe(drink);
        expect(r.lines.slice(5)).toEqual([mending(1), patch]);
        expect([c.hp.on, c.stress.on, c.armorTrack.on, c.hope.on]).toEqual([0, 1, 0, 3]);
      } else {
        // No move clears HP or Armor: the mending clears 1 HP and the patch a marked Armor Slot after the moves.
        expect(r.lines[0]).toBe(drink);
        expect(r.lines.slice(4)).toEqual([mending(1), patch]);
        expect([c.hp.on, c.stress.on, c.armorTrack.on, c.hope.on]).toEqual([1, 0, 1, 3]);
      }
      expect(c.effects.map(effect => effect.name)).not.toContain('Test Vigil Effect');
      // Nothing cleared: the vigil applies after the resets (its effect outlives this rest) and reports last.
      const calm = sheet(picks, c => { setup(c); c.hp.on = 0; c.stress.on = 0; c.armorTrack.on = 0; });
      const quiet = resolveRest(calm, kind, picksFor(calm, kind, ['prepare']), {}, dice(1));
      expect(calm.effects.map(effect => [effect.name, effect.until])).toEqual([['Test Vigil Effect', 'rest']]);
      expect(quiet.lines.at(-1)).toBe(ruleLine(nameOf(VIGIL), ruleLabel(VIGIL, 'rest-vigil'), sharedText('report.effect.gained', { effect: 'Test Vigil Effect' })));
      expect(quiet.lines).toContain(mending(0));
    }
  });

  it('reads the rest start every rest event receives', () => {
    const c = sheet([CONDITIONS], c => { c.hp.on = 2; c.stress.on = 1; c.armorTrack.on = 3; c.hope.on = 4; });
    expect(restStart(c)).toEqual({ hp: 2, stress: 1, armor: 3, hope: 4 });
  });
});
