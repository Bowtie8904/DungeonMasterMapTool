import { afterEach, describe, expect, it, vi } from 'vitest';
import { CATEGORIES } from '../automation/catalog-folders';
import { testCatalog, testEntry } from '../test-support/test-catalogs';
import { hostCommit, type AutomationBatch } from './automation/batch';
import { UNSUPPORTED_SOURCE, unsupportedAutomation } from '../automation/catalog';
import { sheetSources, sheetActions } from './automation/dispatch';
import { FakeElement, installFakeDom, settle } from '../test-support/fake-dom';
import { TRAITS, type Automation } from '../automation/schema';
import { syncAutomationState } from './automation-state';
import { loadCompendiumFile } from './catalog-loader';
import { addToSheet, armorFrom, compendiumProblems, fetchCompendiumCategory, invalidateCompendium, weaponFrom, type CompendiumEntry,
  type CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import { derivedStats, rollBonus, statBreakdown, syncDerived, traitTotal } from './engine';
import { refreshCharacterAutomation, updateCharacterAutomation } from './persist';
import { classEntries, loadRulesData, STAGES, subclassesOf, type RulesData } from './rules';
import { sharedText } from './text-catalog';
import { trackCountText } from './texts';
import { applyTestingBuild } from './testing';
import { renderSheetView } from './view';

// End to end through the loaders, over the test catalogs: every category is served as it is; an automation source runs in the
// runtime and the host commit path, and automation without rules runs nowhere. Built and equipped sheets route every source
// once, and a passive modifier of a built feature, an equipped armor or a carried item reaches the derived values.

// The served file; the loader serves it unchanged, so `converted` is the served path.
const served = (category: string): CompendiumFile => testCatalog(category);
const converted = Object.fromEntries(CATEGORIES.map(category => [category, loadCompendiumFile(served(category), category).file]));
const data = (file: (category: string) => CompendiumFile): RulesData => ({
  classes: file('classes').entries, ancestries: file('ancestries').entries, communities: file('communities').entries,
  weapons: file('weapons').entries, armor: file('armor').entries, consumables: file('consumables').entries,
  cards: file('domain-cards').entries, items: file('items').entries, transformations: file('transformations').entries,
});
const v2Data = data(category => converted[category]);

function serve(files: Record<string, unknown>) {
  const fetch = vi.fn(async (url: string) => {
    const category = url.startsWith('/api/compendium/') ? decodeURIComponent(url.slice('/api/compendium/'.length)) : undefined;
    const body = url === '/api/compendium' ? { categories: Object.keys(files).map(name => ({ category: name, label: name, count: 0 })) }
      : category !== undefined ? files[category] : undefined;
    return body === undefined ? new Response('{}', { status: 404 }) : new Response(JSON.stringify(body), { status: 200 });
  });
  vi.stubGlobal('fetch', fetch);
  invalidateCompendium();
  return fetch;
}

const v2Rules = () => ({ rules: [{ id: 'ward', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 1 }] }] });
const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');
/** The values of an entry's unconditional passive `modify` steps on `stat`, summed. */
const passiveModify = (automation: unknown, stat: string): number => !isV2(automation) ? 0
  : (automation as { rules: Array<{ trigger: { type: string }; condition?: unknown; steps: Array<{ type: string; stat?: string; value?: unknown }> }> }).rules
    .filter(rule => rule.trigger.type === 'passive' && rule.condition === undefined)
    .flatMap(rule => rule.steps).filter(step => step.type === 'modify' && step.stat === stat && typeof step.value === 'number')
    .reduce((sum, step) => sum + (step.value as number), 0);

/** Every derived value a passive modifier can reach, after the sheet's automation state is synced as on load. */
function derived(c: CharacterSheet) {
  expect(syncAutomationState(c)).toBeUndefined();
  syncDerived(c);
  const weapon = c.activeWeapons[0];
  return {
    stats: derivedStats(c), hp: c.hp.slots, stress: c.stress.slots, armor: c.armorTrack.slots,
    traits: TRAITS.map(trait => traitTotal(c, trait)),
    rolls: ['action', 'reaction', 'attack', 'damage', 'spellcast'].map(roll => {
      const bonus = rollBonus(c, [roll], roll === 'attack' || roll === 'damage' ? weapon : undefined);
      return [bonus.value, [...bonus.dice].sort()];
    }),
  };
}

/** The automation sources of a sheet run in the runtime without problems. */
function routedOnce(c: CharacterSheet) {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  const v2 = new Set(sources.map(source => source.automation as object));
  const rows: Array<{ automation?: unknown }> = [...c.features, ...c.heritage, ...c.loadout, ...c.vault, ...c.activeWeapons,
    ...c.carriedWeapons, ...c.carriedArmor, ...c.inventory, ...c.activeArmor ? [c.activeArmor] : []];
  for (const row of rows) {
    if (row.automation === undefined) continue;
    expect(v2.has(row.automation as object)).toBe(isV2(row.automation));
    if (isV2(row.automation)) {
      expect(Object.keys(row.automation as object).every(key => ['rules', 'notes', 'texts', 'presentation'].includes(key))).toBe(true);
    }
  }
  for (const problem of Object.values(statBreakdown(c)).flat()) expect(problem.problem).toBeUndefined();
  return sources.length;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); invalidateCompendium(); });

describe('catalog loading', () => {
  it('serves the catalogs unchanged', async () => {
    serve(Object.fromEntries(CATEGORIES.map(category => [category, served(category)])));
    for (const category of CATEGORIES) expect(await fetchCompendiumCategory(category)).toEqual(served(category));
    expect(await loadRulesData()).toEqual(v2Data);
  });

  it('isolates an invalid v2 source to that source: the category, sheet refresh and Mancer data still load', async () => {
    const bad = { rules: [{ id: 'bad', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: { expr: 'nope.value' } }] }] };
    const cards = served('domain-cards');
    const plain = testEntry('domain-cards', 'test-plain-card');
    const index = cards.entries.findIndex(entry => entry.id === plain.id);
    cards.entries[index].automation = bad as unknown as Automation;
    const files: Record<string, unknown> = Object.fromEntries(CATEGORIES.map(category => [category, served(category)]));
    files['domain-cards'] = cards;
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    serve(files);
    expect(await fetchCompendiumCategory('domain-cards')).toEqual(cards);
    expect(compendiumProblems('domain-cards')).toEqual([expect.objectContaining({ path: `/entries/${index}/automation`,
      entryId: plain.id, name: plain.name })]);
    expect(warn).toHaveBeenCalledWith(expect.stringContaining(
      `entry "${plain.id}" (${plain.name}) /entries/${index}/automation/rules/0/steps/0/value/expr`));
    // The Mancer and import data load; only that card differs from the served files.
    const rules = await loadRulesData();
    expect(rules).toEqual({ ...v2Data, cards: cards.entries });

    // A saved sheet holding the card refreshes from every category; the card runs in neither runtime and the sheet says why.
    const cls = testEntry('classes', 'test-class');
    expect(cls.domains).toContain(plain.domain);
    const c = Object.assign(emptyCharacter('Tester'), { testingCharacter: true as const });
    applyTestingBuild(v2Data, c, { className: cls.name, subclass: subclassesOf(v2Data, cls.name)[0], stage: 'mastery', level: 7,
      ancestry: v2Data.ancestries[0].name, community: v2Data.communities[0].name, multiclasses: [] });
    expect(c.domains).toContain(plain.domain);
    // The derived values without that card's automation: an invalid source contributes nothing.
    delete c.loadout.find(item => item.name === plain.name)!.automation;
    const before = derived(c);
    await refreshCharacterAutomation(c);
    const card = c.loadout.find(item => item.name === plain.name)!;
    expect(card.automation).toEqual(bad);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(sheetSources(c).problems).toEqual([expect.objectContaining({ name: card.name, message: expect.stringContaining('Invalid v2 automation') })]);
    expect(sheetSources(c).sources.some(source => source.name === card.name)).toBe(false);
    expect(derivedStats(c)).toEqual(before.stats);
    expect(statBreakdown(c).evasion.find(row => row.label === card.name)?.problem).toContain('Invalid v2 automation');
  });
});

describe('catalog content through built and equipped sheets', () => {
  const build = (className: string, subclass: string, s: number, k: number) => {
    const c = Object.assign(emptyCharacter('Tester'), { testingCharacter: true as const });
    applyTestingBuild(v2Data, c, { className, subclass, stage: STAGES[s], level: [1, 5, 10][s], multiclasses: [],
      ancestry: v2Data.ancestries[(k + s) % v2Data.ancestries.length].name,
      community: v2Data.communities[(k + s) % v2Data.communities.length].name });
    return c;
  };

  it('builds every class and subclass at each stage, each source in one runtime', () => {
    let builds = 0;
    let v2Sources = 0;
    for (const [k, cls] of classEntries(v2Data).entries()) {
      for (const subclass of subclassesOf(v2Data, cls.name)) {
        STAGES.forEach((_, s) => {
          const c = build(cls.name, subclass, s, k);
          derived(c);
          v2Sources += routedOnce(c);
          builds++;
        });
      }
    }
    expect(builds).toBeGreaterThan(0);
    expect(v2Sources).toBeGreaterThan(builds);
  });

  it('applies a built subclass feature\'s passive modifier to the derived values', () => {
    const foundation = testEntry('classes', 'test-class-test-path-foundation');
    const feature = foundation.features!.find(item => passiveModify(item.automation, 'thresholds') !== 0)!;
    const bonus = passiveModify(feature.automation, 'thresholds');
    const c = build(foundation.parent!, foundation.name, 0, 0);
    const row = c.features.find(item => item.name === feature.name)!;
    expect(row.automation).toEqual(feature.automation);
    const withFeature = derived(c);
    delete row.automation;
    const without = derived(c);
    expect([withFeature.stats.major - without.stats.major, withFeature.stats.severe - without.stats.severe]).toEqual([bonus, bonus]);
  });

  const base = () => {
    const c = emptyCharacter('Tester');
    c.mancer = { done: true };
    c.level = 4;
    c.hp.on = 3; c.stress.on = 2; c.hope.on = 2;
    return c;
  };
  const primary = () => converted.weapons.entries.find(entry => weaponFrom(entry).slot === 'Primary' && entry.automation === undefined)!;
  /** A sheet equipping or carrying the entry, as the sheet's add buttons do. */
  const equip = (category: 'armor' | 'weapons' | 'items' | 'consumables', item: CompendiumEntry) => {
    const c = base();
    if (category === 'armor') c.activeArmor = armorFrom(item);
    else if (category === 'weapons') {
      const weapon = weaponFrom(item);
      if (weapon.slot === 'Secondary') c.activeWeapons.push(weaponFrom(primary()));
      c.activeWeapons.push(weapon);
    } else addToSheet(c, category, item);
    return c;
  };

  it('equips every armor and weapon, and carries every item and consumable, each source in one runtime', () => {
    let v2Sources = 0;
    let automated = 0;
    for (const category of ['armor', 'weapons', 'items', 'consumables'] as const) {
      for (const item of converted[category].entries) {
        const c = equip(category, item);
        derived(c);
        v2Sources += routedOnce(c);
        if (isV2(item.automation)) automated++;
      }
    }
    expect(automated).toBeGreaterThan(0);
    expect(v2Sources).toBeGreaterThanOrEqual(automated);
  });

  it('derives the armor slots and thresholds from equipped armor and applies its passive modifier', () => {
    const plain = testEntry('armor', 'test-armor');
    const c = equip('armor', plain);
    const stats = derived(c).stats;
    const without = derived(base()).stats;
    expect(stats.armorSlots).toBe(plain.armor!.score);
    expect([stats.major - plain.armor!.major, stats.severe - plain.armor!.severe]).toEqual([c.level, c.level]);
    expect(stats.evasion).toBe(without.evasion);

    const heavy = testEntry('armor', 'test-evasion-modifier-armor');
    expect(derived(equip('armor', heavy)).stats.evasion - without.evasion).toBe(passiveModify(heavy.automation, 'evasion'));
  });

  it('applies the passive modifier of a carried item', () => {
    const charm = testEntry('items', 'test-evasion-modifier-charm');
    const c = equip('items', charm);
    expect(c.inventory.map(item => item.name)).toContain(charm.name);
    expect(derived(c).stats.evasion - derived(base()).stats.evasion).toBe(passiveModify(charm.automation, 'evasion'));
  });
});

describe('refreshing saved rows against catalog automation without rules', () => {
  it('never merges automation without rules into a v2 row, nor replaces the data of such a row from a v2 entry', () => {
    const noRules = { rest: { extraMoves: 1 }, mitigation: [{ id: 'block', label: 'Block', reduce: 1 }],
      rollOptions: [{ id: 'brace', label: 'Brace', roll: 'reaction', value: 1 }] };
    const files = (automation: unknown): CompendiumFile[] => [{ format: 'dmmap-daggerheart', version: 1, category: 'armor', label: 'Armor',
      entries: [{ id: 'plate', name: 'Plate', armor: { score: 4, major: 9, severe: 19 }, automation: automation as Automation }] }];
    const c = emptyCharacter('Hero');
    c.activeArmor = { name: 'Plate', score: 4, major: 9, severe: 19, tier: 1, automation: v2Rules() as unknown as Automation };
    c.carriedArmor = [{ name: 'Plate', score: 4, major: 9, severe: 19, tier: 1, automation: {} as Automation }];
    updateCharacterAutomation(c, files(noRules));
    expect(c.activeArmor.automation).toEqual(v2Rules());
    const old = structuredClone(c.carriedArmor[0].automation);
    updateCharacterAutomation(c, files(v2Rules()));
    expect(c.carriedArmor[0].automation).toEqual(old);
    expect(c.activeArmor.automation).toEqual(v2Rules());
  });
});

describe('an authored v2 catalog source through the loader, the v2 runtime and the host commit path', () => {
  const v2Card = { id: 'quiet-ward', name: 'Quiet Ward', domain: 'Arcana', level: 1, cardType: 'Ability', text: 'Ward yourself.',
    automation: { rules: [
      { id: 'ward', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 1 }] },
      // An authored automation source sets its texts.
      { id: 'mend', label: 'Mend', texts: { button: 'Mend', reportTitle: 'Quiet Ward - Mend' }, trigger: { type: 'action' }, steps: [
        { type: 'spend', resource: { track: 'hope' }, amount: 1 }, { type: 'report', text: 'Mended.' }] },
    ] } };
  const noRulesCard = { id: 'loud-ward', name: 'Loud Ward', domain: 'Arcana', level: 1, cardType: 'Ability', text: 'Ward loudly.',
    automation: { modifiers: [{ stat: 'evasion', value: 1 }], actions: [{ id: 'shout', label: 'Shout', cost: { hope: 1 } }] } };
  const catalog = { format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', label: 'Domain cards', entries: [noRulesCard, v2Card] };

  async function sheet() {
    serve({ 'domain-cards': catalog });
    const file = await fetchCompendiumCategory('domain-cards');
    // The automation card is served as authored; the card without rules is served verbatim and runs nowhere.
    expect(file.entries[1]).toEqual(v2Card);
    expect(file.entries[0].automation).toEqual(noRulesCard.automation);
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.hope.on = 3;
    for (const entry of file.entries) addToSheet(c, 'domain-cards', entry);
    c.loadout = c.vault.splice(0) as DomainCard[];
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('runs the v2 card in the v2 runtime and reports the served card without rules as unrunnable, as the host does', async () => {
    const c = await sheet();
    expect(loadCompendiumFile(catalog, 'domain-cards').sources.map(source => [source.name, source.status, source.route]))
      .toEqual([['Loud Ward', 'v1', 'none'], ['Quiet Ward', 'v2', 'v2']]);
    expect(compendiumProblems('domain-cards').map(problem => [problem.name, problem.diagnostics[0].code, problem.diagnostics[0].message]))
      .toEqual([['Loud Ward', 'v1-source', UNSUPPORTED_SOURCE]]);
    expect(sheetSources(c).sources.map(source => source.name)).toEqual(['Quiet Ward']);
    expect(unsupportedAutomation(c.loadout.find(card => card.name === 'Loud Ward')!.automation)).toBe(true);
    expect(sheetActions(c).actions.map(action => action.rule.label)).toEqual(['Mend']);
    expect(derivedStats(c).evasion).toBe(c.evasion + 1);
  });

  it('runs the v2 action from the sheet as one host batch', async () => {
    const c = await sheet();
    installFakeDom();
    const batches: AutomationBatch[] = [];
    const transport = vi.fn(async (_url: string, init?: RequestInit) => {
      batches.push(JSON.parse(String(init!.body)) as AutomationBatch);
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    });
    const root = renderSheetView({ character: c, actorId: 'hero', onRoll: () => true, commitPostsReports: true,
      onCommit: hostCommit({ actors: () => ({ self: 'hero' }), notify: message => { throw new Error(message); }, transport }) }) as unknown as FakeElement;
    await settle();
    await root.querySelectorAll('button').find(button => button.text() === sharedText('sheet.tab.cards'))?.click();
    await settle();
    const label = sharedText('cost.withCost', { text: 'Mend', cost: trackCountText('hope', 1) });
    const mend = root.querySelectorAll('button').find(button => button.text() === label);
    expect(mend).toBeDefined();
    await mend!.click();
    await settle();
    expect(transport).toHaveBeenCalledOnce();
    expect(transport.mock.calls[0][0]).toBe('/api/automation/batch');
    expect(batches[0]).toMatchObject({ actorId: 'hero', label: 'Mend' });
    expect(batches[0].operations.filter(operation => operation.type !== 'report')
      .map(operation => [operation.type, operation.before, operation.after])).toEqual([['spend', 3, 2]]);
    expect(batches[0].reports?.map(report => report.lines)).toEqual([[sharedText('report.spent', { cost: trackCountText('hope', 1) }), 'Mended.']]);
  });
});
