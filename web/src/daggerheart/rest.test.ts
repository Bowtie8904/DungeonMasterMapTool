import { describe, expect, it } from 'vitest';
import type { Automation } from '../automation/schema';
import { mockCharacter } from './data';
import {
  availableMoves, moveBlocker, resolveRest, restPassives, restSlots, restSummary, shortRestBlocker,
} from './rest';
import { parseRestReport } from './rest-summary';
import { sharedPlural, sharedText } from './text-catalog';
import { testEntry } from '../test-support/test-catalogs';
import FIXTURES from '../test-support/fixtures/daggerheart/rest.json';
import { REST_ALLY, restAllyContext } from '../test-support/rest';

const fixed = (n: number) => () => n;
interface Entry { name: string; automation?: Automation; features?: Array<{ name: string; automation?: Automation }> }
/** A fresh copy of the automation of a test catalog entry (or of its feature `feature`). */
function rules(category: string, id: string, feature?: string): Automation {
  const entry = testEntry<Entry>(category, id);
  const source = feature ? entry.features?.find(item => item.name === feature) : entry;
  if (!source?.automation) throw new Error(`Missing automation: ${category}/${id}${feature ? `/${feature}` : ''}`);
  return structuredClone(source.automation);
}
/** A hand-written automation source (a fresh copy). */
const fixture = (name: keyof typeof FIXTURES) => structuredClone(FIXTURES[name]) as unknown as Automation;
/** A heritage feature holding a copy of the test catalog feature `name` of entry `id`. */
const feature = (id: string, name: string, category = 'ancestries') => ({ source: 'test', name, text: '', automation: rules(category, id, name) });
const EXTRA_MOVE = () => feature('test-rest-ancestry', 'Test Extra Move');
const LONG_MOVES = () => feature('test-rest-ancestry', 'Test Long Moves');
const card = (id: string) => ({ name: testEntry<Entry>('domain-cards', id).name, automation: rules('domain-cards', id) }) as never;
const item = (category: string, id: string, type: 'gear' | 'consumable', qty = 1) =>
  ({ name: testEntry<Entry>(category, id).name, type, qty, automation: rules(category, id) });

describe('daggerheart rests', () => {
  it('uses metadata for renamed/homebrew sources, never names or prose', () => {
    const c = mockCharacter();
    c.heritage.push({ source: 'test', name: 'Unlisted ancestry', text: '', automation: fixture('unlistedAncestry') });
    c.hp.on = 5; c.hope.on = 0;
    expect(restSlots(c, 'short')).toHaveLength(3);
    const ritual = availableMoves(c, 'short').find((m) => m.id === 'act:feat:Unlisted ancestry|action-meditate');
    expect(ritual).toBeTruthy();
    resolveRest(c, 'short', [{ move: ritual!.id }]);
    expect(c.hp.on).toBe(3);
    expect(c.hope.on).toBe(2);
    const d = mockCharacter();
    d.heritage.push({ source: 'test', name: 'Efficient', text: 'As a downtime move, heal.' });
    d.inventory.push({ name: 'Premium Bedroll', type: 'gear', qty: 1 });
    expect(availableMoves(d, 'short').some((m) => m.id === 'tend-all')).toBe(false);
    expect(restPassives(d, 'short')).toEqual([]);
    expect(availableMoves(d, 'short').some((m) => m.id.startsWith('act:'))).toBe(false);
  });

  it('adds downtime options without granting slots and resolves configured roll tables', () => {
    const c = mockCharacter();
    c.loadout.push(card('test-forage-card'));
    const kit = item('items', 'test-ingredient-kit', 'gear');
    c.inventory.push(kit);
    const slots = restSlots(c, 'short');
    expect(slots).toHaveLength(2);
    const forage = 'act:card:Test Forage Card|action-forage';
    const ingredients = `act:item:${kit.name}|action-ingredients`;
    for (const slot of slots) {
      expect(slot.moves.map((m) => m.id)).toEqual(expect.arrayContaining([forage, ingredients, 'tend']));
    }
    expect(restSlots(c, 'long')).toHaveLength(2);
    expect(() => resolveRest(c, 'short', [{ move: forage }, { move: ingredients }, { move: 'prepare' }])).toThrow(sharedText('rest.error.tooManyMoves'));
    const hp = c.hp.on, stress = c.stress.on;
    const result = resolveRest(c, 'short', [{ move: forage }, { move: ingredients }], {}, () => 1);
    expect(result.lines.some((l) => l.includes(sharedText('rest.line.forage', { source: 'Test Forage Card' })))).toBe(true);
    // A move with no steps of its own reports that it was used.
    expect(result.lines).toContain(sharedText('rest.ruleLine', { title: sharedText('rest.ruleTitle', { source: 'Test Forage Card', label: 'Test Forage' }),
      lines: sharedText('report.used') }));
    // A table roll of 1 reads the first outcome.
    const table = (kit.automation.rules[0].steps[0] as unknown as { table: { outcomes: string[] } }).table;
    expect(result.lines.some((l) => l.includes(table.outcomes[0]))).toBe(true);
    expect([c.hp.on, c.stress.on]).toEqual([hp, stress]);
    c.heritage.push(EXTRA_MOVE());
    expect(restSlots(c, 'short')).toHaveLength(3);
    expect(restSlots(c, 'short')[2].moves.map((m) => m.id)).toEqual(expect.arrayContaining([forage, ingredients]));
  });

  it('only applies configured equipment benefits while equipped', () => {
    const c = mockCharacter();
    c.activeWeapons[0].automation = rules('weapons', 'test-rest-recovery-blade');
    c.hp.on = 4;
    resolveRest(c, 'short', []);
    expect(c.hp.on).toBe(3);
    c.carriedWeapons.push(...c.activeWeapons);
    c.activeWeapons = [];
    resolveRest(c, 'short', []);
    expect(c.hp.on).toBe(3);
  });

  it('applies configured move modifiers and only consumes a benefit when its move is chosen', () => {
    const c = mockCharacter();
    c.hp.on = 4; c.stress.on = 4;
    c.loadout.push(card('test-ally-tend-bonus-card'));
    const weed = item('consumables', 'test-stress-bonus-weed', 'consumable', 2);
    c.inventory.push(weed);
    const o = { passives: { [`item:${weed.name}|rest-smoke`]: true } };
    const result = resolveRest(c, 'short', [{ move: 'tend', ally: REST_ALLY }], o, () => 2, restAllyContext());
    expect(c.hp.on).toBe(2);
    expect(result.lines[0]).toContain(sharedText('rest.line.bonus', { amount: 1, sources: 'Test Ally Tend Bonus Card' }));
    expect(c.inventory.find((i) => i.name === weed.name)!.qty).toBe(2);
    resolveRest(c, 'short', [{ move: 'stress' }], o, () => 2);
    expect(c.stress.on).toBe(1);
    expect(c.inventory.find((i) => i.name === weed.name)!.qty).toBe(1);
  });

  it('keeps an existing extra-move effect free, adds a consumed extra move and expires the effect after rest', () => {
    const c = mockCharacter();
    c.hope.on = 2;
    c.loadout.push(card('test-shelter-cast-card'));
    c.effects.push({ id: 'shelter', key: 'Test Shelter', name: 'Test Shelter', kind: 'buff', until: 'rest', stacking: 'replaceSource', source: 'Test Shelter Cast Card',
      automation: { rules: [{ id: 'rest-config', trigger: { type: 'passive' }, steps: [{ type: 'restConfig', extraMoves: 1 }] }] } } as never);
    const potion = item('consumables', 'test-extra-move-potion', 'consumable');
    c.inventory.push(potion);
    const o = { passives: { 'card:Test Shelter Cast Card|rest-shelter': true, [`item:${potion.name}|rest-drink`]: true } };
    // The cast choice is not offered while its effect is active; the effect and the potion each add a slot.
    expect(restPassives(c, 'short').map(p => p.id)).toEqual([`item:${potion.name}|rest-drink`]);
    expect(restSlots(c, 'short', o)).toHaveLength(4);
    const before = structuredClone(c);
    expect(() => resolveRest(c, 'short', [{ move: 'tend' }, { move: 'no-such-move' }], o)).toThrow();
    expect(c).toEqual(before);
    resolveRest(c, 'short', [], o);
    expect(c.hope.on).toBe(2);
    expect(c.effects.some(e => e.name === 'Test Shelter')).toBe(false);
    expect(c.inventory.find((i) => i.name === potion.name)!.qty).toBe(0);
  });

  // A rest.started choice whose restConfig cast names its action refuses an uncast rest.
  it('requires host casting before a cast rest choice can be resolved', () => {
    const c = mockCharacter();
    c.hope.on = 2;
    c.loadout.push(card('test-shelter-cast-card'));
    const options = { passives: { 'card:Test Shelter Cast Card|rest-shelter': true } };
    expect(restSlots(c, 'short', options)).toHaveLength(3);
    expect(() => resolveRest(c, 'short', [], options)).toThrow(sharedText('rest.error.uncast', { source: 'Test Shelter Cast Card' }));
    expect(c.hope.on).toBe(2);
  });

  it('enforces configured rest kinds and rolls back a failure after an earlier move', () => {
    const c = mockCharacter();
    c.hope.on = 3;
    c.features.push({ source: 'test', name: 'Homebrew', text: '', automation: fixture('homebrew') });
    expect(availableMoves(c, 'short').some((m) => m.id.endsWith('|action-long'))).toBe(false);
    expect(availableMoves(c, 'long').some((m) => m.id.endsWith('|action-long'))).toBe(true);
    const before = structuredClone(c);
    expect(() => resolveRest(c, 'short', [{ move: 'act:feat:Homebrew|action-first' }, { move: 'act:feat:Homebrew|action-second' }])).toThrow();
    expect(c).toEqual(before);
  });

  it('offers two moves, short moves in a short rest and long moves in a long rest', () => {
    const c = mockCharacter();
    expect(restSlots(c, 'short')).toHaveLength(2);
    const short = availableMoves(c, 'short').map((m) => m.id);
    expect(short).toContain('tend');
    expect(short).not.toContain('tend-all');
    const long = availableMoves(c, 'long').map((m) => m.id);
    expect(long).toContain('tend-all');
    expect(long).not.toContain('tend');
  });

  it('lets a passive longMovesInShort feature or card take long moves in a short rest', () => {
    const c = mockCharacter();
    c.heritage.push(LONG_MOVES());
    expect(availableMoves(c, 'short').map((m) => m.id)).toContain('stress-all');
    const d = mockCharacter();
    d.loadout.push(card('test-ally-long-move-card'));
    expect(availableMoves(d, 'short').map((m) => m.id)).toContain('repair-all');
  });

  it('allows choosing the same move twice', () => {
    const c = mockCharacter();
    c.stress.on = 5;
    expect(moveBlocker('short', [{ move: 'stress' }, { move: '' }], 1, 'stress')).toBeNull();
    const once = structuredClone(c);
    resolveRest(once, 'short', [{ move: 'stress' }], {}, fixed(1));
    resolveRest(c, 'short', [{ move: 'stress' }, { move: 'stress' }], {}, fixed(1));
    expect(c.stress.on).toBe(5 - 2 * (5 - once.stress.on));
  });

  it('allows only one long-rest move in a short rest', () => {
    const c = mockCharacter();
    c.heritage.push(LONG_MOVES());
    c.hp.on = 5; c.stress.on = 5;
    expect(() => resolveRest(c, 'short', [{ move: 'tend-all' }, { move: 'stress-all' }])).toThrow(sharedText('rest.blocked.oneLongMove'));
    resolveRest(c, 'short', [{ move: 'tend-all' }, { move: 'stress' }], {}, fixed(1));
    expect(c.hp.on).toBe(0);
  });

  it('adds extra move slots', () => {
    const c = mockCharacter();
    c.heritage.push(EXTRA_MOVE());
    c.inventory.push(item('items', 'test-extra-move-pendant', 'gear'));
    expect(restSlots(c, 'short')).toHaveLength(4);
    expect(restSlots(c, 'short').slice(2).map(slot => slot.label)).toEqual([sharedText('rest.slot.extra', { source: 'Test Extra Move' }),
      sharedText('rest.slot.extra', { source: 'Test Extra Move Pendant' })]);
  });

  it('prepares alone for 1 Hope and with others for 2', () => {
    const c = mockCharacter();
    c.hope.on = 0;
    resolveRest(c, 'short', [{ move: 'prepare' }], {}, fixed(1));
    expect(c.hope.on).toBe(1);
    c.shortRestsInRow = 0; c.hope.on = 0;
    resolveRest(c, 'short', [{ move: 'prepare-group' }], {}, fixed(1));
    expect(c.hope.on).toBe(2);
  });

  it('clears HP and Stress by 1d4+Tier', () => {
    const c = mockCharacter();
    c.hp.on = 5; c.stress.on = 5;
    const picks = [{ move: 'tend' }, { move: 'stress' }];
    const r = resolveRest(c, 'short', picks, {}, fixed(2));
    expect(c.hp.on).toBe(3);
    expect(c.stress.on).toBe(3);
    expect(r.lines).toHaveLength(2);
  });

  it('lets players untick a default-on rest benefit', () => {
    const make = () => { const c = mockCharacter(); c.hp.on = 3; c.heritage.push(feature('test-community', 'Test Rest Mending', 'communities')); return c; };
    const a = make();
    const [passive] = restPassives(a, 'short');
    expect(passive).toMatchObject({ id: 'feat:Test Rest Mending|rest-recovery', defaultOn: true });
    resolveRest(a, 'short', []);
    expect(a.hp.on).toBe(2);
    const b = make();
    resolveRest(b, 'short', [], { passives: { [passive.id]: false } });
    expect(b.hp.on).toBe(3);
  });

  it('records downtime dice for explicit reroll reactions instead of automatically rerolling', () => {
    const c = mockCharacter();
    c.heritage.push(feature('test-reroll-community', 'Test Reroll', 'communities'));
    c.hp.on = 6;
    const rolls = [1, 4];
    const result = resolveRest(c, 'short', [{ move: 'tend' }], {}, () => rolls.shift()!);
    expect(c.hp.on).toBe(5);
    expect(rolls).toEqual([4]);
    expect(result.dice).toEqual([{ line: 0, expression: '1d4+2', value: 1, resource: 'hp', recovery: 5, cleared: 1 }]);
    // A rest.reported rule is a reaction to the posted report, not a switch of the dialog.
    expect(restPassives(c, 'short')).toEqual([]);
  });

  it('records capped and configured recovery dice for later rest reactions', () => {
    const c = mockCharacter();
    c.hp.on = 1;
    const capped = resolveRest(c, 'short', [{ move: 'tend' }], {}, () => 4);
    expect(capped.dice?.[0]).toMatchObject({ resource: 'hp', cleared: 1, recovery: 0 });
    c.hp.on = 5;
    c.features.push({ source: 'Custom', name: 'Recovery ritual', text: '', automation: fixture('recoveryRitual') });
    const custom = resolveRest(c, 'short', [{ move: 'act:feat:Recovery ritual|action-heal' }], {}, () => 2);
    expect(custom.dice?.[0]).toMatchObject({ expression: '1d4', value: 2, resource: 'hp', cleared: 2, recovery: 3 });
    expect(c.hp.on).toBe(3);
  });

  it('formats the chat report so it can be recognised and parsed', () => {
    const c = mockCharacter();
    const picks = [{ move: 'prepare' }];
    const text = restSummary(c, 'long', picks, { lines: ['A', 'B'] });
    expect(text.startsWith('LONG REST\n')).toBe(true);
    expect(parseRestReport('\u{1F3D5}️ SHORT REST\nsub')?.kind).toBe('short');
    expect(text.length).toBeLessThan(1000);
    expect(parseRestReport(text)).toEqual({ kind: 'long', subtitle: sharedPlural('rest.summary.subtitle', 1, { name: c.name, count: 1 }), lines: ['A', 'B'] });
    expect(parseRestReport('hello there')).toBeNull();
  });
  it('long rest clears everything', () => {
    const c = mockCharacter();
    c.hp.on = 6; c.stress.on = 4;
    resolveRest(c, 'long', [{ move: 'tend-all' }, { move: 'stress-all' }]);
    expect([c.hp.on, c.stress.on]).toEqual([0, 0]);
  });

  it('forces a long rest after three short rests', () => {
    const c = mockCharacter();
    for (let i = 0; i < 3; i++) resolveRest(c, 'short', []);
    expect(shortRestBlocker(c, 'short')).toBe(sharedText('rest.blocked.shortRestsInRow', { amount: 3 }));
    expect(() => resolveRest(c, 'short', [])).toThrow(sharedText('rest.blocked.shortRestsInRow', { amount: 3 }));
    resolveRest(c, 'long', []);
    expect(shortRestBlocker(c, 'short')).toBeNull();
  });

  it('offers a downtime move that gains a pool resource', () => {
    const c = mockCharacter();
    c.features.push({
      source: 'Class', name: 'Favor', text: '',
      automation: fixture('favor'),
    });
    const move = availableMoves(c, 'short').find((m) => m.id.startsWith('act:feat:Favor'));
    expect(move).toBeTruthy();
    const r = resolveRest(c, 'short', [{ move: move!.id }]);
    expect(r.lines[0]).toContain('Downtime tribute');
    expect(c.resources?.favor).toBe(5);
  });

  it('resolves configured downtime crafting and consumes downtime consumables only during a rest', () => {
    const c = mockCharacter();
    c.stress.on = 0;
    const recipe = item('items', 'test-craft-recipe', 'gear');
    const brew = item('consumables', 'test-downtime-brew', 'consumable');
    c.inventory.push(recipe, brew);
    const moves = availableMoves(c, 'short');
    const craft = moves.find((m) => m.id === `act:item:${recipe.name}|action-use`);
    const brewing = moves.find((m) => m.id === `act:item:${brew.name}|action-brew`);
    expect(craft).toBeTruthy();
    expect(brewing).toBeTruthy();
    expect(moves.some((m) => m.id === `nar:${recipe.name}`)).toBe(false);
    const r = resolveRest(c, 'short', [{ move: craft!.id }, { move: brewing!.id }]);
    expect(r.lines.some((l) => l.includes(sharedText('rest.line.craft', { source: recipe.name })))).toBe(true);
    expect(c.stress.on).toBe(1);
    expect(c.inventory.find((i) => i.name === brew.name)!.qty).toBe(0);
    expect(c.effects.some((e) => e.name === 'Test Brew Effect' && e.source === brew.name)).toBe(true);
    resolveRest(c, 'short', []);
    expect(c.effects.some((e) => e.name === 'Test Brew Effect')).toBe(false);
  });

  it('applies a rest.ended benefit only when nothing was cleared', () => {
    const c = mockCharacter();
    c.hp.on = 0; c.stress.on = 0;
    c.inventory.push(item('items', 'test-vigil-periapt', 'gear'));
    resolveRest(c, 'short', []);
    expect(c.effects.map((e) => e.name)).toContain('Test Vigil Effect');
    const d = mockCharacter();
    d.hp.on = 2; d.stress.on = 0;
    d.inventory.push(item('items', 'test-vigil-periapt', 'gear'));
    resolveRest(d, 'short', [{ move: 'tend' }], {}, fixed(1));
    expect(d.effects.map((e) => e.name)).not.toContain('Test Vigil Effect');
  });
});
