import { readFileSync, writeFileSync } from 'node:fs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import type { CompendiumFile } from './compendium';
import { emptyCharacter, normalizeSheet, TRAIT_ORDER, type CharacterSheet } from './data';
import { derivedStats, syncDerived, traitTotal, type RestKind } from './engine';
import { hpHealingFloor, recoverableHp } from './death';
import { mutagenChoices, resolveRest, restSlots, type RestPick } from './rest';
import { v2RestQuestions, v2RestRule } from './rest-v2';
import { syncAutomationState } from './automation-state';
import { updateCharacterAutomation } from './persist';
import { sheetSources } from '../automation-v2/dispatch';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import { openRestDialog } from './rest-view';
import type { Automation, Rule, Step } from '../automation-v2/schema';

// Task J5: Blood Hunter's Mutagens (v1 `ActionDef.mutagens`) as a v2 downtime action with `choose`, `branch`, `applyEffect` and `spend`
// steps, and `EffectDef.lockedHp` as a generic effect field. The live catalog entry is compared with its v1 original through the rest
// (the same picks and dice leave the same sheet), including v1's rest order: the previous brew's HP lock is released before the
// healing, the brew comes after the rest's refresh (its effects survive it, its HP cost is no recovery change) and the move has a
// slot of its own beside the two moves.

const v1Catalog = JSON.parse(v1CatalogText('classes')) as CompendiumFile;
const liveCatalog = JSON.parse(liveCatalogText('classes')) as CompendiumFile;
const STAGES = ['foundation', 'specialization', 'mastery'];

function hunter(file: CompendiumFile, stages = STAGES, order = 'mutant'): CharacterSheet {
  const c = emptyCharacter('Hunter');
  c.className = 'Blood Hunter';
  c.subclass = 'Order of the Mutant';
  c.hp.slots = 7;
  c.hope.on = 6;
  c.stress.slots = 6;
  c.proficiency.on = 3;
  c.traits[0].spellcast = true;
  c.features = file.entries.filter(e => e.id === 'blood-hunter' || e.id?.startsWith(`blood-hunter-order-of-the-${order}-`) && stages.includes(e.stage!))
    .flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '',
      source: e.kind === 'class' ? 'Class feature - Blood Hunter' : `Subclass ${e.stage} - Order of the Mutant` })));
  syncAutomationState(c);
  syncDerived(c);
  return c;
}

const pair = (stages = STAGES) => ({ v1: hunter(v1Catalog, stages), v2: hunter(liveCatalog, stages) });

const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');

interface Brew { benefits: string[]; increase?: string; decrease?: string }
const V1_MOVE = 'act:feat:Mutagens|use';
const V2_MOVE = 'act:feat:Mutagens|action-use';
const brewPick = (version: 1 | 2, brew: Brew): RestPick => version === 1
  ? { move: V1_MOVE, mutagens: { increase: (brew.increase ?? 'Agility') as never, decrease: (brew.decrease ?? 'Strength') as never, benefits: brew.benefits } }
  : { move: V2_MOVE, choices: { increase: [brew.increase ?? 'Agility'], decrease: [brew.decrease ?? 'Strength'], benefits: brew.benefits } };
const rest = (version: 1 | 2, brew: Brew | undefined, moves: string[] = []): RestPick[] =>
  [{ move: moves[0] ?? '' }, { move: moves[1] ?? '' }, ...brew ? [brewPick(version, brew)] : []];

/** What a rest leaves, for comparing the two versions. */
function state(c: CharacterSheet) {
  return { hp: c.hp.on, stress: c.stress.on, hope: c.hope.on, armor: c.armorTrack.on, permanentHp: c.permanentHp, floor: hpHealingFloor(c), recoverable: recoverableHp(c),
    traits: TRAIT_ORDER.map(trait => traitTotal(c, trait)), derived: derivedStats(c),
    effects: c.effects.map(effect => ({ name: effect.name, kind: effect.kind, until: effect.until, lockedHp: effect.lockedHp ?? 0 }))
      .sort((a, b) => a.name.localeCompare(b.name)),
    shortRestsInRow: c.shortRestsInRow, longRestRevision: c.longRestRevision };
}

/** Takes the same rests on both versions with the same dice and compares the sheets after each. */
function compare(kinds: RestKind[], steps: Array<{ brew?: Brew; moves?: string[] }>, setup: (c: CharacterSheet) => void = () => undefined, stages = STAGES) {
  const { v1, v2 } = pair(stages);
  setup(v1); setup(v2);
  syncDerived(v1); syncDerived(v2);
  steps.forEach((step, i) => {
    const r1 = resolveRest(v1, kinds[i], rest(1, step.brew, step.moves), {}, () => 4);
    const r2 = resolveRest(v2, kinds[i], rest(2, step.brew, step.moves), {}, () => 4);
    expect(state(v2), `rest ${i + 1}`).toEqual(state(v1));
    expect(r2.dice, `rest ${i + 1} dice`).toEqual(r1.dice);
  });
  return { v1, v2 };
}

describe('J5: the converted Mutagens entry', () => {
  it('is a live v2 downtime action with its own slot, asked choices and the HP lock as a field', () => {
    const feature = liveCatalog.entries.find(e => e.id === 'blood-hunter-order-of-the-mutant-foundation')!.features!.find(f => f.name === 'Mutagens')!;
    expect(isV2(feature.automation)).toBe(true);
    const rule = (feature.automation as unknown as Automation).rules.find(item => item.id === 'action-use') as Rule;
    expect(rule.trigger).toEqual({ type: 'action', timing: 'downtime', visibility: 'sheet' });
    expect(rule.steps[0]).toEqual({ type: 'restConfig', additional: true, afterRefresh: true });
    expect(rule.steps.filter(step => step.type === 'choose').map(step => (step as Extract<Step, { type: 'choose' }>).as)).toEqual(['increase', 'decrease', 'benefits']);
    const toxins: unknown[] = [];
    const walk = (value: unknown): void => {
      if (Array.isArray(value)) value.forEach(walk);
      else if (value && typeof value === 'object') {
        if ((value as { key?: string }).key === 'Volatile Toxins') toxins.push(value);
        Object.values(value).forEach(walk);
      }
    };
    walk(rule.steps);
    expect(toxins).toEqual([expect.objectContaining({ name: 'Volatile Toxins', kind: 'debuff', duration: 'rest', lockedHp: 1 })]);
    // The v1 original stays converted-from: the archive holds it, the v1 catalog fixture reads it.
    const original = v1Catalog.entries.find(e => e.id === 'blood-hunter-order-of-the-mutant-foundation')!.features!.find(f => f.name === 'Mutagens')!;
    expect(isV2(original.automation)).toBe(false);
  });

  it('offers the same slots, with the brew in a slot of its own that holds only that move', () => {
    const { v1, v2 } = pair();
    const view = (c: CharacterSheet, kind: RestKind) => restSlots(c, kind).map(slot => [slot.label, slot.moves.map(move => move.label)]);
    for (const kind of ['short', 'long'] as const) expect(view(v2, kind)).toEqual(view(v1, kind));
    expect(restSlots(v2, 'long')[2].moves.map(move => move.id)).toEqual([V2_MOVE]);
    // The foundation alone: the third slot is there too, and it cannot be used by any other move.
    const foundation = hunter(liveCatalog, ['foundation']);
    expect(restSlots(foundation, 'long')).toHaveLength(3);
    expect(() => resolveRest(foundation, 'short', [{ move: '' }, { move: '' }, { move: 'prepare' }])).toThrow('not available');
  });

  it('asks the same questions as v1 offers: benefits by feature, the maximum and the trait bonus', () => {
    const base = hunter(liveCatalog, ['foundation']);
    const full = hunter(liveCatalog);
    const questions = (c: CharacterSheet) => v2RestQuestions(c, v2RestRule(c, 'feat:Mutagens|action-use')!);
    const v1Definition = hunter(v1Catalog).features.find(f => f.name === 'Mutagens')!.automation!.actions![0].mutagens!;
    for (const [c, v1c] of [[base, hunter(v1Catalog, ['foundation'])], [full, hunter(v1Catalog)]] as const) {
      const choices = mutagenChoices(v1c, v1Definition);
      const [increase, decrease, benefits] = questions(c);
      expect([increase.options.length, increase.min, increase.max]).toEqual([6, 1, 1]);
      expect([decrease.options.length, decrease.min, decrease.max]).toEqual([6, 1, 1]);
      expect(benefits.options.map(option => option.id)).toEqual(choices.benefits.map(benefit => benefit.id));
      expect([benefits.min, benefits.max]).toEqual([1, choices.maxBenefits]);
      resolveRest(c, 'long', rest(2, { benefits: [benefits.options[0].id] }), {}, () => 4);
      expect(c.effects.find(effect => effect.name === 'Mutagens')!.text).toBe(`+${choices.traitBonus} Agility, -${choices.traitBonus} Strength.`);
    }
  });
});

describe('J5: the rest brews like v1', () => {
  it.each(['short', 'long'] as const)('brews two benefits after a %s rest and releases the HP before recovery at the next rest', kind => {
    const { v1, v2 } = compare([kind, kind], [{ brew: { benefits: ['ironskin', 'steelflesh'] } }, { moves: [kind === 'long' ? 'tend-all' : 'tend'] }]);
    expect(v2.hp.on).toBe(v1.hp.on);
    expect(v2.effects).toHaveLength(0);
  });

  it.each([
    [['celerity']], [['durable']], [['hunter-senses']], [['aetherblood']], [['nerves-of-steel', 'rapidity']], [['ironskin', 'fury']], [['durable', 'aetherblood']],
  ])('brews %j like v1', benefits => {
    const { v2 } = compare(['long'], [{ brew: { benefits, increase: 'Knowledge', decrease: 'Presence' } }]);
    expect(v2.effects.map(effect => effect.name)).toContain('Mutagens');
    expect(traitTotal(v2, 'Knowledge')).toBe(2);
    expect(traitTotal(v2, 'Presence')).toBe(-2);
  });

  it('keeps the lock through the brewing rest, below permanent HP and across a healing move of that rest', () => {
    const { v2 } = compare(['long', 'short'], [{ brew: { benefits: ['durable', 'rapidity'] }, moves: ['tend-all'] }, { moves: ['tend'] }],
      c => { c.permanentHp = 1; c.hp.on = 4; });
    expect(v2.permanentHp).toBe(1);
  });

  it('brews after the rest refreshes: new effects and costs survive, old ones are gone', () => {
    const { v2 } = compare(['long', 'long'], [{ brew: { benefits: ['durable'] } }, { brew: { benefits: ['hunter-senses', 'rapidity'], increase: 'Finesse' } }]);
    expect(v2.effects.map(effect => effect.name).sort()).toEqual(["Hunter's Senses", 'Mutagens', 'Rapidity', 'Volatile Toxins']);
    expect(traitTotal(v2, 'Agility')).toBe(0);
    expect(traitTotal(v2, 'Finesse')).toBe(2);
  });

  it('takes the brew in the additional slot while both moves are used', () => {
    compare(['long'], [{ brew: { benefits: ['durable', 'rapidity'] }, moves: ['stress-all', 'repair-all'] }]);
  });

  it('does not confuse the brewing HP cost with whether the rest recovered HP', () => {
    for (const healed of [false, true]) {
      const { v1, v2 } = pair();
      for (const c of [v1, v2]) {
        c.hope.on = 2;
        c.hp.on = healed ? 1 : 0;
        c.features.push({ name: 'Rest observer', source: 'test', text: '', automation: { rest: { passives: [{
          id: 'no-recovery', label: 'No recovery', defaultOn: true, condition: 'noRecovery',
          steps: [{ op: 'gain', resource: 'hope', amount: 1 }] }] } } });
        syncAutomationState(c);
      }
      resolveRest(v1, 'long', rest(1, { benefits: ['durable', 'rapidity'] }, healed ? ['tend-all'] : []), {}, () => 4);
      resolveRest(v2, 'long', rest(2, { benefits: ['durable', 'rapidity'] }, healed ? ['tend-all'] : []), {}, () => 4);
      expect(v2.hp.on).toBe(v1.hp.on);
      expect(v2.hope.on).toBe(healed ? 2 : 3);
      expect(v2.hope.on).toBe(v1.hope.on);
    }
  });

  it('refuses invalid picks and an unaffordable HP cost atomically', () => {
    for (const benefits of [[], ['durable', 'durable'], ['durable', 'rapidity', 'aetherblood'], ['unknown']]) {
      const c = hunter(liveCatalog);
      const before = structuredClone(c);
      expect(() => resolveRest(c, 'long', rest(2, { benefits }))).toThrow('Mutagen benefits: choose 1-2 distinct available options');
      expect(c).toEqual(before);
    }
    const foundation = hunter(liveCatalog, ['foundation']);
    expect(() => resolveRest(foundation, 'long', rest(2, { benefits: ['rapidity'] }))).toThrow('choose 1 distinct available option');
    expect(() => resolveRest(foundation, 'long', rest(2, { benefits: ['durable'], increase: 'Agility', decrease: 'Agility' }))).toThrow('choose two different traits');
    expect(() => resolveRest(foundation, 'long', [{ move: '' }, { move: '' }, { move: V2_MOVE }])).toThrow('choose 1 distinct available option');
    const full = hunter(liveCatalog);
    full.hp.on = full.hp.slots;
    const untouched = structuredClone(full);
    expect(() => resolveRest(full, 'long', rest(2, { benefits: ['durable', 'rapidity'] }))).toThrow('free HP');
    expect(full).toEqual(untouched);
  });

  it('brews the benefit effects as running sources, each with its own actions and options', () => {
    const { v1, v2 } = pair();
    resolveRest(v1, 'long', rest(1, { benefits: ['celerity', 'nerves-of-steel'] }), {}, () => 4);
    resolveRest(v2, 'long', rest(2, { benefits: ['celerity', 'nerves-of-steel'] }), {}, () => 4);
    const sources = sheetSources(v2);
    expect(sources.problems).toEqual([]);
    // The trait effect folds its saved params; the benefit effects keep the rules of their catalog definitions.
    expect(sources.sources.filter(source => source.kind === 'effect').map(source => source.name).sort()).toEqual(['Celerity', 'Mutagens', 'Nerves of Steel']);
    expect(v2.effects.map(effect => [effect.name, effect.until]).sort()).toEqual(v1.effects.map(effect => [effect.name, effect.until]).sort());
  });
});

describe('J5: the HP lock is a generic effect field', () => {
  it('keeps the lock through hydrate-then-save and a catalog refresh, and the floor it raises', () => {
    const { v2 } = pair();
    resolveRest(v2, 'long', rest(2, { benefits: ['ironskin', 'steelflesh'] }), {}, () => 4);
    expect(v2.hp.on).toBe(1);
    expect(hpHealingFloor(v2)).toBe(1);
    const lock = v2.effects.find(effect => effect.name === 'Volatile Toxins')!;
    expect(lock.lockedHp).toBe(1);
    expect(lock.until).toBe('rest');
    // Hydrating a saved copy keeps the lock, and healing never goes below it.
    const loaded = normalizeSheet(JSON.parse(JSON.stringify(v2)), 'Hunter');
    expect(hpHealingFloor(loaded)).toBe(1);
    expect(loaded.effects.find(effect => effect.name === 'Volatile Toxins')!.lockedHp).toBe(1);
    // A refresh from the catalog keeps the brewed effects (their traits still fold: the instance reads the params it saved).
    updateCharacterAutomation(loaded, [liveCatalog]);
    expect(loaded.effects.map(effect => effect.name).sort()).toEqual(['Ironskin', 'Mutagens', 'Steelflesh', 'Volatile Toxins']);
    expect(traitTotal(loaded, 'Agility')).toBe(2);
    expect(traitTotal(loaded, 'Strength')).toBe(-2);
    expect(hpHealingFloor(loaded)).toBe(1);
    expect(sheetSources(loaded).problems).toEqual([]);
  });

  it('releases the previous rest\'s lock before that rest heals, and only a lock of an effect lasting until rest', () => {
    const { v2 } = pair();
    resolveRest(v2, 'long', rest(2, { benefits: ['durable', 'rapidity'] }), {}, () => 4);
    expect(v2.hp.on).toBe(1);
    resolveRest(v2, 'long', [{ move: 'tend-all' }, { move: '' }], {}, () => 4);
    expect(v2.hp.on).toBe(0);
    expect(hpHealingFloor(v2)).toBe(0);
  });
});

// The host reads the sheets of a brewed rest (OnlineSessionServerTest, AutomationBatchJ5Test on the same file): the same host stat totals
// from the v2 trait effect's saved params as from v1's effect with modifiers, the same healing floor, and the lock holds on a save.
// Regenerate with J5_FIXTURE_OUT=1 npx vitest run src/daggerheart/j5-mutagens.test.ts, then run the Java tests.
describe('J5: the sheets of a brewed rest (shared fixture)', () => {
  const FIXTURE = new URL('../../../src/test/resources/daggerheart/automation-v2/j5-mutagens-sheets.json', import.meta.url);
  const build = () => {
    const { v1, v2 } = pair();
    const benefits = ['ironskin', 'steelflesh'];
    resolveRest(v1, 'long', rest(1, { benefits, increase: 'Agility', decrease: 'Strength' }), {}, () => 4);
    resolveRest(v2, 'long', rest(2, { benefits, increase: 'Agility', decrease: 'Strength' }), {}, () => 4);
    const expected = { traits: Object.fromEntries(TRAIT_ORDER.map(trait => [trait, traitTotal(v1, trait)])), evasion: derivedStats(v1).evasion,
      major: derivedStats(v1).major, severe: derivedStats(v1).severe, floor: hpHealingFloor(v1), hpOn: v1.hp.on };
    // The host's totals come from the effects' own rules, so the sheets carry no features (smaller, and nothing else to fold).
    const plain = (c: CharacterSheet) => {
      const copy = JSON.parse(JSON.stringify({ ...c, features: [], automationState: undefined })) as CharacterSheet;
      copy.effects.forEach((effect, i) => { effect.id = `effect-${i}`; });
      return copy;
    };
    return { description: 'Written by web/src/daggerheart/j5-mutagens.test.ts: a Blood Hunter after a long rest that brewed Ironskin and '
      + 'Steelflesh (+Agility, -Strength) with v1 (effects with modifiers) and with the live catalog (v2 effects reading their saved params), '
      + 'and the totals the v1 engine derives. Asserted by j5-mutagens.test.ts and by AutomationBatchJ5Test and OnlineSessionServerTest.',
    v1: plain(v1), v2: plain(v2), expected };
  };

  if (process.env.J5_FIXTURE_OUT) writeFileSync(FIXTURE, `${JSON.stringify(build(), null, 1)}\n`);

  it('is the fixture of the sheets built here', () => {
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(build());
  });

  it('holds a v2 brew\'s totals, equal to v1\'s, with the lock in the healing floor', () => {
    const { v2, expected } = build() as { v2: CharacterSheet; expected: { traits: Record<string, number>; floor: number } };
    const loaded = normalizeSheet(structuredClone(v2), 'Hunter');
    expect(Object.fromEntries(TRAIT_ORDER.map(trait => [trait, traitTotal(loaded, trait)]))).toEqual(expected.traits);
    expect(hpHealingFloor(loaded)).toBe(expected.floor);
    expect(expected.floor).toBe(1);
  });
});

describe('J5: the rest dialog asks the downtime action\'s choices', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('offers the brew slot with its questions, enables the rest once they are answered and rests with them', async () => {
    const dom = installFakeDom();
    const c = hunter(liveCatalog);
    c.hp.on = 2;
    const done: Array<{ summary: string }> = [];
    openRestDialog(new FakeElement('div') as unknown as HTMLElement, c, 'long', summary => done.push({ summary }));
    const go = () => dom.body.buttons('Take long rest')[0];
    const control = (label: string) => dom.body.querySelectorAll('select').find(select => select.ariaLabel === label);
    const selects = () => dom.body.querySelectorAll('select');
    // Move 1, Move 2 and the brew's own slot; the brew slot offers only that move.
    expect(selects()).toHaveLength(3);
    expect(selects()[2].children.map(option => (option as FakeElement).text())).toEqual(['None', 'Mutagens: Mutagens']);
    expect(control('Trait to increase')).toBeUndefined();
    selects()[2].value = V2_MOVE;
    await selects()[2].dispatch('change');
    // The questions: two traits and the benefits; nothing answered yet, so the rest cannot be taken.
    expect(control('Trait to increase')!.children).toHaveLength(7);
    expect(control('Trait to decrease')).toBeDefined();
    expect(dom.body.querySelectorAll('label').filter(label => label.text().includes('Durable'))).toHaveLength(1);
    expect(go().disabled).toBe(true);
    const choose = async (label: string, value: string) => { const select = control(label)!; select.value = value; await select.dispatch('change'); };
    const benefit = (name: string) => dom.body.querySelectorAll('label').find(label => label.text().startsWith(name))!.querySelector('input')!;
    await choose('Trait to increase', 'Knowledge');
    await choose('Trait to decrease', 'Knowledge');
    await benefit('Durable').toggle(true);
    expect(go().disabled).toBe(false);
    // The same trait twice: the rest itself refuses it.
    await go().click();
    await settle();
    expect(done).toHaveLength(0);
    expect(dom.body.querySelector('.error')!.text()).toContain('choose two different traits');
    await choose('Trait to decrease', 'Presence');
    await benefit('Rapidity').toggle(true);
    // At most the maximum the sheet's features allow: a third benefit is disabled while two are chosen.
    expect(benefit('Aetherblood').disabled).toBe(true);
    await go().click();
    await settle();
    expect(done).toHaveLength(1);
    expect(c.effects.map(effect => effect.name).sort()).toEqual(['Durable', 'Mutagens', 'Rapidity', 'Volatile Toxins']);
    expect(traitTotal(c, 'Knowledge')).toBe(2);
    expect(traitTotal(c, 'Presence')).toBe(-2);
    expect(hpHealingFloor(c)).toBeGreaterThanOrEqual(1);
  });
});
