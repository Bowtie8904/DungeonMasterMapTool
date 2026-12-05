import { readFileSync } from 'node:fs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testCatalog } from '../test-support/test-catalogs';
import type { CompendiumFile } from './compendium';
import { emptyCharacter, normalizeSheet, TRAIT_ORDER, type CharacterSheet } from './data';
import { derivedStats, syncDerived, traitTotal } from './engine';
import { hpHealingFloor } from './death';
import { resolveRest, restSlots, type RestPick } from './rest';
import { restQuestions, findRestRule } from './rest-rules';
import { syncAutomationState } from './automation-state';
import { updateCharacterAutomation } from './persist';
import { sheetSources } from './automation/dispatch';
import { FakeElement, installFakeDom, settle } from '../test-support/fake-dom';
import { openRestDialog } from './rest-view';
import type { Automation, Rule, Step } from '../automation/schema';
import { sharedText } from './text-catalog';
import { notEnoughTrackText } from './texts';

// A rest brew (the Blood Hunter's Mutagens) as a downtime action with `choose`, `branch`, `applyEffect` and `spend` steps, and
// `lockedHp` as a generic effect field. The test subclass "Test Brew Class: Brew Path" declares it: its foundation's "Test Brew"
// brews a trait bonus and penalty and one benefit after a rest, "Test Improved Brew" (specialization) offers more benefits,
// "Test Double Brew" allows two of them for an HP that stays marked until the next rest, and "Test Mastered Brew" (mastery) raises
// the trait bonus and offers one more. The rest order is checked: the previous brew's HP lock is released before the healing,
// the brew comes after the rest's refresh (its effects survive it, its HP cost is no recovery change) and the move has a slot of
// its own beside the two moves.

const catalog = testCatalog<CompendiumFile>('classes');
const STAGES = ['foundation', 'specialization', 'mastery'];
const foundationEntry = catalog.entries.find(e => e.id === 'test-brew-class-brew-path-foundation')!;
const BREW = foundationEntry.features![0].name;
const brewRule = (foundationEntry.features![0].automation as unknown as Automation).rules.find(rule => rule.id === 'action-use') as Rule;
const chooseStep = (as: string) => brewRule.steps.find(step => step.type === 'choose' && step.as === as) as Extract<Step, { type: 'choose' }>;
/** The benefit options: their IDs and the names of the effects they apply (their labels). */
const BENEFITS = Object.fromEntries((chooseStep('benefits').options ?? []).map(option => [option.id, option.label]));
const BREW_LOCK = 'Test Brew Lock';
const UNAVAILABLE = (brewRule.steps.find(step => step.type === 'require') as Extract<Step, { type: 'require' }>).unavailable!;

function brewer(file: CompendiumFile, stages = STAGES): CharacterSheet {
  const c = emptyCharacter('Brewer');
  c.className = 'Test Brew Class';
  c.subclass = 'Brew Path';
  c.hp.slots = 7;
  c.hope.on = 6;
  c.stress.slots = 6;
  c.proficiency.on = 3;
  c.traits[0].spellcast = true;
  c.features = file.entries.filter(e => e.id === 'test-brew-class' || e.id?.startsWith('test-brew-class-brew-path-') && stages.includes(e.stage!))
    .flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '',
      source: e.kind === 'class' ? 'Class feature - Test Brew Class' : `Subclass ${e.stage} - Brew Path` })));
  syncAutomationState(c);
  syncDerived(c);
  return c;
}

const full = (stages = STAGES) => brewer(catalog, stages);

interface Brew { benefits: string[]; increase?: string; decrease?: string }
const MOVE = `act:feat:${BREW}|action-use`;
const brewPick = (brew: Brew): RestPick =>
  ({ move: MOVE, choices: { increase: [brew.increase ?? 'Agility'], decrease: [brew.decrease ?? 'Strength'], benefits: brew.benefits } });
const rest = (brew: Brew | undefined, moves: string[] = []): RestPick[] =>
  [{ move: moves[0] ?? '' }, { move: moves[1] ?? '' }, ...brew ? [brewPick(brew)] : []];
const effectNames = (c: CharacterSheet) => c.effects.map(effect => effect.name).sort();
/** The effects a brew of `benefits` applies: the trait effect, one per benefit and the lock for two. */
const brewed = (benefits: string[]) => [BREW, ...benefits.map(id => BENEFITS[id]), ...benefits.length > 1 ? [BREW_LOCK] : []].sort();

describe('the brew entry', () => {
  it('offers the same slots, with the brew in a slot of its own that holds only that move', () => {
    const c = full();
    for (const kind of ['short', 'long'] as const) {
      const slots = restSlots(c, kind);
      expect(slots).toHaveLength(3);
      expect(slots.slice(0, 2).map(slot => slot.label)).toEqual([sharedText('rest.slot.move', { number: 1 }), sharedText('rest.slot.move', { number: 2 })]);
      expect(slots.slice(0, 2).every(slot => !slot.moves.some(move => move.id === MOVE))).toBe(true);
      expect(slots[2].moves.map(move => move.id)).toEqual([MOVE]);
      expect(slots[2].label).toBe(sharedText('rest.slot.additional', { move: slots[2].moves[0].label }));
    }
    // The foundation alone: the third slot is there too, and it cannot be used by any other move.
    const foundation = brewer(catalog, ['foundation']);
    expect(restSlots(foundation, 'long')).toHaveLength(3);
    expect(() => resolveRest(foundation, 'short', [{ move: '' }, { move: '' }, { move: 'prepare' }])).toThrow(/^rest\.blocked\.moveUnavailable /);
  });

  it('asks the questions: benefits by feature, the maximum and the trait bonus', () => {
    const base = brewer(catalog, ['foundation']);
    const all = full();
    const questions = (c: CharacterSheet) => restQuestions(c, findRestRule(c, `feat:${BREW}|action-use`)!);
    const unconditional = (chooseStep('benefits').options ?? []).filter(option => !option.condition).map(option => option.id);
    // The benefits of the foundation, then of every stage, at most 1 and 2 of them, a +1/-1 and a +2/-2 trait swap.
    for (const [c, benefits, max, bonus] of [[base, unconditional, 1, 1], [all, Object.keys(BENEFITS), 2, 2]] as const) {
      const [increase, decrease, offered] = questions(c);
      expect([increase.options.length, increase.min, increase.max]).toEqual([6, 1, 1]);
      expect([decrease.options.length, decrease.min, decrease.max]).toEqual([6, 1, 1]);
      expect(increase.prompt).toBe(chooseStep('increase').prompt);
      expect(offered.options.map(option => option.id)).toEqual(benefits);
      expect([offered.min, offered.max]).toEqual([1, max]);
      resolveRest(c, 'long', rest({ benefits: [offered.options[0].id] }), {}, () => 4);
      expect(c.effects.find(effect => effect.name === BREW)!.text).toBe(`+${bonus} Agility, -${bonus} Strength.`);
      expect([traitTotal(c, 'Agility'), traitTotal(c, 'Strength')]).toEqual([bonus, -bonus]);
    }
  });
});

describe('the rest brews', () => {
  it.each(['short', 'long'] as const)('brews two benefits after a %s rest and releases the HP before recovery at the next rest', kind => {
    const c = full();
    resolveRest(c, kind, rest({ benefits: ['armor', 'severe'] }), {}, () => 4);
    expect(effectNames(c)).toEqual(brewed(['armor', 'severe']));
    expect([c.hp.on, hpHealingFloor(c)]).toEqual([1, 1]);
    expect(c.effects.find(effect => effect.name === BREW_LOCK)).toMatchObject({ lockedHp: 1, until: 'rest' });
    const second = resolveRest(c, kind, rest(undefined, [kind === 'long' ? 'tend-all' : 'tend']), {}, () => 4);
    expect(c.effects).toHaveLength(0);
    expect([c.hp.on, hpHealingFloor(c)]).toEqual([0, 0]);
    expect(second.dice).toEqual(kind === 'short' ? [{ line: 0, expression: '1d4+1', value: 4, resource: 'hp', recovery: 0, cleared: 1 }] : []);
  });

  it.each([
    [['plain']], [['armor']], [['action']], [['evasion']], [['severe']], [['major']], [['evasion', 'severe']], [['armor', 'major']],
  ])('brews %j with their effects, the trait swap and, for two, the HP cost', benefits => {
    const c = full();
    const before = derivedStats(c);
    resolveRest(c, 'long', rest({ benefits, increase: 'Knowledge', decrease: 'Presence' }), {}, () => 4);
    expect(effectNames(c)).toEqual(brewed(benefits));
    expect(traitTotal(c, 'Knowledge')).toBe(2);
    expect(traitTotal(c, 'Presence')).toBe(-2);
    expect([c.hp.on, hpHealingFloor(c)]).toEqual(benefits.length > 1 ? [1, 1] : [0, 0]);
    // The benefit effects' own modifiers: Armor Score +2, Evasion +1, the thresholds + Proficiency (3).
    const after = derivedStats(c);
    expect([after.armorSlots - before.armorSlots, after.evasion - before.evasion, after.severe - before.severe, after.major - before.major])
      .toEqual([benefits.includes('armor') ? 2 : 0, benefits.includes('evasion') ? 1 : 0, benefits.includes('severe') ? 3 : 0, benefits.includes('major') ? 3 : 0]);
  });

  it('keeps the lock through the brewing rest, below permanent HP and across a healing move of that rest', () => {
    const c = full();
    c.permanentHp = 1; c.hp.on = 4; syncDerived(c);
    resolveRest(c, 'long', rest({ benefits: ['armor', 'evasion'] }, ['tend-all']), {}, () => 4);
    expect([c.hp.on, c.permanentHp, hpHealingFloor(c)]).toEqual([2, 1, 2]);
    const second = resolveRest(c, 'short', rest(undefined, ['tend']), {}, () => 4);
    expect([c.hp.on, c.permanentHp, hpHealingFloor(c)]).toEqual([1, 1, 1]);
    expect(second.dice).toEqual([{ line: 0, expression: '1d4+1', value: 4, resource: 'hp', recovery: 1, cleared: 1 }]);
    expect(c.effects).toEqual([]);
  });

  it('brews after the rest refreshes: new effects and costs survive, old ones are gone', () => {
    const c = full();
    resolveRest(c, 'long', rest({ benefits: ['armor'] }), {}, () => 4);
    expect(effectNames(c)).toEqual(brewed(['armor']));
    resolveRest(c, 'long', rest({ benefits: ['plain', 'evasion'], increase: 'Finesse' }), {}, () => 4);
    expect(effectNames(c)).toEqual(brewed(['plain', 'evasion']));
    expect(c.hp.on).toBe(1);
    expect(traitTotal(c, 'Agility')).toBe(0);
    expect(traitTotal(c, 'Finesse')).toBe(2);
  });

  it('takes the brew in the additional slot while both moves are used', () => {
    const c = full();
    c.stress.on = 2;
    resolveRest(c, 'long', rest({ benefits: ['armor', 'evasion'] }, ['stress-all', 'repair-all']), {}, () => 4);
    expect(c.stress.on).toBe(0);
    expect(effectNames(c)).toEqual(brewed(['armor', 'evasion']));
    expect(c.hp.on).toBe(1);
  });

  it('refuses invalid picks and an unaffordable HP cost atomically', () => {
    const prompt = `${BREW}: ${chooseStep('benefits').prompt}`;
    for (const benefits of [[], ['armor', 'armor'], ['armor', 'evasion', 'plain'], ['unknown']]) {
      const c = full();
      const before = structuredClone(c);
      expect(() => resolveRest(c, 'long', rest({ benefits }))).toThrow(`${prompt}: choose 1-2 distinct available options`);
      expect(c).toEqual(before);
    }
    const foundation = brewer(catalog, ['foundation']);
    expect(() => resolveRest(foundation, 'long', rest({ benefits: ['evasion'] }))).toThrow(`${prompt}: choose 1 distinct available option`);
    expect(() => resolveRest(foundation, 'long', rest({ benefits: ['armor'], increase: 'Agility', decrease: 'Agility' }))).toThrow(UNAVAILABLE);
    expect(() => resolveRest(foundation, 'long', [{ move: '' }, { move: '' }, { move: MOVE }]))
      .toThrow(`${BREW}: ${chooseStep('increase').prompt}: choose 1 distinct available option`);
    const all = full();
    all.hp.on = all.hp.slots;
    const untouched = structuredClone(all);
    expect(() => resolveRest(all, 'long', rest({ benefits: ['armor', 'evasion'] }))).toThrow(notEnoughTrackText('hp'));
    expect(all).toEqual(untouched);
  });

  it('brews the benefit effects as running sources, each with its own actions and options', () => {
    const c = full();
    resolveRest(c, 'long', rest({ benefits: ['action', 'evasion'] }), {}, () => 4);
    const sources = sheetSources(c);
    expect(sources.problems).toEqual([]);
    // The trait effect folds its saved params; the benefit effects keep the rules of their catalog definitions.
    const effects = sources.sources.filter(source => source.kind === 'effect');
    expect(effects.map(source => source.name).sort()).toEqual([BENEFITS.action, BREW, BENEFITS.evasion].sort());
    expect(effects.find(source => source.name === BENEFITS.action)!.automation.rules.map(rule => rule.id)).toEqual(['action-use']);
    expect(effectNames(c)).toEqual(brewed(['action', 'evasion']));
    expect(c.effects.every(effect => effect.until === 'rest')).toBe(true);
  });
});

describe('the HP lock is a generic effect field', () => {
  it('keeps the lock through hydrate-then-save and a catalog refresh, and the floor it raises', () => {
    const c = full();
    resolveRest(c, 'long', rest({ benefits: ['severe', 'major'] }), {}, () => 4);
    expect(c.hp.on).toBe(1);
    expect(hpHealingFloor(c)).toBe(1);
    const lock = c.effects.find(effect => effect.name === BREW_LOCK)!;
    expect(lock.lockedHp).toBe(1);
    expect(lock.until).toBe('rest');
    // Hydrating a saved copy keeps the lock, and healing never goes below it.
    const loaded = normalizeSheet(JSON.parse(JSON.stringify(c)), 'Brewer');
    expect(hpHealingFloor(loaded)).toBe(1);
    expect(loaded.effects.find(effect => effect.name === BREW_LOCK)!.lockedHp).toBe(1);
    // A refresh from the catalog keeps the brewed effects (their traits still fold: the instance reads the params it saved).
    updateCharacterAutomation(loaded, [catalog]);
    expect(effectNames(loaded)).toEqual(brewed(['severe', 'major']));
    expect(traitTotal(loaded, 'Agility')).toBe(2);
    expect(traitTotal(loaded, 'Strength')).toBe(-2);
    expect(hpHealingFloor(loaded)).toBe(1);
    expect(sheetSources(loaded).problems).toEqual([]);
  });

  it('releases the previous rest\'s lock before that rest heals, and only a lock of an effect lasting until rest', () => {
    const c = full();
    resolveRest(c, 'long', rest({ benefits: ['armor', 'evasion'] }), {}, () => 4);
    expect(c.hp.on).toBe(1);
    resolveRest(c, 'long', [{ move: 'tend-all' }, { move: '' }], {}, () => 4);
    expect(c.hp.on).toBe(0);
    expect(hpHealingFloor(c)).toBe(0);
  });
});

// The host reads the sheet of a brewed rest (OnlineServerRestAndDowntimeTest on the same file): the trait effect's saved params,
// the healing floor, and the lock holds on a save.
describe('the sheet of a brewed rest (shared fixture)', () => {
  const FIXTURE = new URL('../../../src/test/resources/daggerheart/automation-v2/j5-mutagens-sheets.json', import.meta.url);
  const fixture = () => JSON.parse(readFileSync(FIXTURE, 'utf8')) as { v2: CharacterSheet; expected: { traits: Record<string, number>; floor: number } };

  it('holds a v2 brew\'s totals, with the lock in the healing floor', () => {
    const { v2, expected } = fixture();
    const loaded = normalizeSheet(structuredClone(v2), 'Hunter');
    expect(Object.fromEntries(TRAIT_ORDER.map(trait => [trait, traitTotal(loaded, trait)]))).toEqual(expected.traits);
    expect(hpHealingFloor(loaded)).toBe(expected.floor);
    expect(expected.floor).toBe(1);
  });
});

describe('the rest dialog asks the downtime action\'s choices', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('offers the brew slot with its questions, enables the rest once they are answered and rests with them', async () => {
    const dom = installFakeDom();
    const c = full();
    c.hp.on = 2;
    const moveLabel = restSlots(c, 'long')[2].moves[0].label;
    const done: Array<{ summary: string }> = [];
    openRestDialog(new FakeElement('div') as unknown as HTMLElement, c, 'long', summary => done.push({ summary }));
    const go = () => dom.body.buttons(sharedText('restDialog.go.long'))[0];
    const increasePrompt = chooseStep('increase').prompt, decreasePrompt = chooseStep('decrease').prompt;
    const control = (label: string) => dom.body.querySelectorAll('select').find(select => select.ariaLabel === label);
    const selects = () => dom.body.querySelectorAll('select');
    // Move 1, Move 2 and the brew's own slot; the brew slot offers only that move.
    expect(selects()).toHaveLength(3);
    expect(selects()[2].children.map(option => (option as FakeElement).text())).toEqual([sharedText('restDialog.none'), moveLabel]);
    expect(control(increasePrompt)).toBeUndefined();
    selects()[2].value = MOVE;
    await selects()[2].dispatch('change');
    // The questions: two traits and the benefits; nothing answered yet, so the rest cannot be taken.
    expect(control(increasePrompt)!.children).toHaveLength(7);
    expect(control(decreasePrompt)).toBeDefined();
    expect(dom.body.querySelectorAll('label').filter(label => label.text().includes(BENEFITS.armor))).toHaveLength(1);
    expect(go().disabled).toBe(true);
    const choose = async (label: string, value: string) => { const select = control(label)!; select.value = value; await select.dispatch('change'); };
    const benefit = (name: string) => dom.body.querySelectorAll('label').find(label => label.text().startsWith(name))!.querySelector('input')!;
    await choose(increasePrompt, 'Knowledge');
    await choose(decreasePrompt, 'Knowledge');
    await benefit(BENEFITS.armor).toggle(true);
    expect(go().disabled).toBe(false);
    // The same trait twice: the rest itself refuses it.
    await go().click();
    await settle();
    expect(done).toHaveLength(0);
    expect(dom.body.querySelector('.error')!.text()).toContain(UNAVAILABLE);
    await choose(decreasePrompt, 'Presence');
    await benefit(BENEFITS.evasion).toggle(true);
    // At most the maximum the sheet's features allow: a third benefit is disabled while two are chosen.
    expect(benefit(BENEFITS.major).disabled).toBe(true);
    await go().click();
    await settle();
    expect(done).toHaveLength(1);
    expect(effectNames(c)).toEqual(brewed(['armor', 'evasion']));
    expect(traitTotal(c, 'Knowledge')).toBe(2);
    expect(traitTotal(c, 'Presence')).toBe(-2);
    expect(hpHealingFloor(c)).toBeGreaterThanOrEqual(1);
  });
});
