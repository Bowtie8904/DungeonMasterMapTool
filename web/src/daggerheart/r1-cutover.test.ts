import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import V1_ERA from '../../../src/test/resources/daggerheart/automation-v2/v1-era-entries.json';
import { hostCommit, type AutomationBatch } from '../automation-v2/batch';
import { unconvertedAutomation } from '../automation-v2/catalog';
import { sheetSources, v2Actions } from '../automation-v2/dispatch';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import { TRAITS } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { loadCompendiumFile, V1_CATALOG_SOURCE } from './catalog-loader';
import { addToSheet, armorFrom, compendiumProblems, fetchCompendiumCategory, invalidateCompendium, weaponFrom, type CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import { derivedStats, rollBonus, statBreakdown, syncDerived, traitTotal } from './engine';
import { refreshCharacterAutomation, updateCharacterAutomation } from './persist';
import { classEntries, loadRulesData, STAGES, subclassesOf, type RulesData } from './rules';
import { applyTestingBuild } from './testing';
import { renderSheetView } from './view';
import type { Automation } from '../automation-v2/v1-types';

// Task R1 end-to-end parity: the live loaders read every category through the mixed loader; a source that is v2 (authored,
// or converted by the loader) runs in the v2 runtime and the F1 commit path. v1 automation on a sheet is retired (task M2):
// the derived values the v1 originals produced are pinned in this file's snapshot instead of being recomputed from v1.

const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'];
// Since R3: `raw` is the pre-R3 v1 catalog (archived v1 originals restored) and `live` the served file, whose converting
// entries are v2 blocks. The live loader serves it unchanged (no on-load conversion), so `converted` is the live path.
const raw = (category: string): CompendiumFile => JSON.parse(v1CatalogText(category));
const live = (category: string): CompendiumFile => JSON.parse(liveCatalogText(category));
const converted = Object.fromEntries(CATEGORIES.map(category => [category, loadCompendiumFile(live(category), category).file]));
const data = (file: (category: string) => CompendiumFile): RulesData => ({
  classes: file('classes').entries, ancestries: file('ancestries').entries, communities: file('communities').entries,
  weapons: file('weapons').entries, armor: file('armor').entries, consumables: file('consumables').entries,
  cards: file('domain-cards').entries, items: file('items').entries, transformations: file('transformations').entries,
});
const v1Data = data(raw);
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

/** The v2 sources of a sheet run in the v2 runtime without problems. */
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

describe('live catalog loading (tasks R1 and M2)', () => {
  it('serves the maintained catalogs unchanged, and a v1 catalog the host serves verbatim and visibly unrunnable (task M5)', async () => {
    serve(Object.fromEntries(CATEGORIES.map(category => [category, live(category)])));
    for (const category of CATEGORIES) expect(await fetchCompendiumCategory(category)).toEqual(live(category));
    expect(await loadRulesData()).toEqual(v2Data);
    // Task M5: a v1 catalog the host serves (an old DM folder, or the pre-R3 maintained files) is not converted on load, since the
    // host runs only the catalog's own copy: its v1 sources run nowhere and report V1_CATALOG_SOURCE until the DM migrates it.
    serve(Object.fromEntries(CATEGORIES.map(category => [category, raw(category)])));
    for (const category of CATEGORIES) expect(await fetchCompendiumCategory(category)).toEqual(raw(category));
    const problems = compendiumProblems('classes');
    expect(problems.length).toBeGreaterThan(0);
    expect(problems.every(problem => problem.diagnostics[0].code === 'v1-source' && problem.diagnostics[0].message === V1_CATALOG_SOURCE)).toBe(true);
    // The one-time migration's conversion of the same files (the loader's conversion mode) gives exactly the maintained v2 sources.
    for (const category of CATEGORIES) expect(loadCompendiumFile(raw(category), category).file).toEqual({ ...live(category), version: 1 });
  });

  it('refreshes a saved sheet from a served v1 catalog without converting it (task M5)', async () => {
    const c = Object.assign(emptyCharacter('Tester'), { testingCharacter: true as const });
    applyTestingBuild(v1Data, c, { className: 'Guardian', subclass: subclassesOf(v1Data, 'Guardian')[0], stage: 'mastery', level: 7,
      ancestry: v1Data.ancestries[1].name, community: v1Data.communities[2].name, multiclasses: [] });
    const before = structuredClone(c);
    updateCharacterAutomation(before, CATEGORIES.map(category => loadCompendiumFile(raw(category), category, { convert: false }).file));
    serve(Object.fromEntries(CATEGORIES.map(category => [category, raw(category)])));
    await refreshCharacterAutomation(c);
    expect(c).toEqual(before);
    // Its v1 rows stay v1 (the sheet shows UNCONVERTED_AUTOMATION on them) and run nowhere.
    expect([...c.features, ...c.loadout].some(row => unconvertedAutomation(row.automation))).toBe(true);
  });

  it('isolates an invalid v2 source to that source: the category, sheet refresh and Mancer data still load', async () => {
    const bad = { rules: [{ id: 'bad', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: { expr: 'nope.value' } }] }] };
    const cards = live('domain-cards');
    const index = cards.entries.findIndex(entry => entry.domain === 'Valor' && entry.level === 1 && !entry.spells);
    cards.entries[index].automation = bad as unknown as Automation;
    const files: Record<string, unknown> = Object.fromEntries(CATEGORIES.map(category => [category, live(category)]));
    files['domain-cards'] = cards;
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    serve(files);
    expect(await fetchCompendiumCategory('domain-cards')).toEqual(cards);
    expect(compendiumProblems('domain-cards')).toEqual([expect.objectContaining({ path: `/entries/${index}/automation`,
      entryId: cards.entries[index].id, name: cards.entries[index].name })]);
    expect(warn).toHaveBeenCalledWith(expect.stringContaining(
      `entry "${cards.entries[index].id}" (${cards.entries[index].name}) /entries/${index}/automation/rules/0/steps/0/value/expr`));
    // The Mancer and import data load; only that card differs from the served files.
    const rules = await loadRulesData();
    expect(rules).toEqual({ ...v2Data, cards: cards.entries });

    // A saved sheet holding the card refreshes from every category; the card runs in neither runtime and the sheet says why.
    const c = Object.assign(emptyCharacter('Tester'), { testingCharacter: true as const });
    applyTestingBuild(v2Data, c, { className: 'Guardian', subclass: subclassesOf(v2Data, 'Guardian')[0], stage: 'mastery', level: 7,
      ancestry: v2Data.ancestries[1].name, community: v2Data.communities[2].name, multiclasses: [] });
    expect(c.domains).toContain('Valor');
    // The derived values without that card's automation: an invalid source contributes nothing.
    delete c.loadout.find(item => item.name === cards.entries[index].name)!.automation;
    const before = derived(c);
    await refreshCharacterAutomation(c);
    const card = c.loadout.find(item => item.name === cards.entries[index].name)!;
    expect(card.automation).toEqual(bad);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(sheetSources(c).problems).toEqual([expect.objectContaining({ name: card.name, message: expect.stringContaining('Invalid v2 automation') })]);
    expect(sheetSources(c).sources.some(source => source.name === card.name)).toBe(false);
    expect(derivedStats(c)).toEqual(before.stats);
    expect(statBreakdown(c).evasion.find(row => row.label === card.name)?.problem).toContain('Invalid v2 automation');
  });
});

describe('converted maintained content keeps v1 parity end to end (live R3 catalogs; the v1 values are snapshotted)', () => {
  it('builds every class and subclass at each stage with the derived values v1 produced, each source in one runtime', () => {
    let v2Sources = 0;
    const values: Record<string, string> = {};
    for (const [k, cls] of classEntries(v2Data).entries()) {
      for (const subclass of subclassesOf(v2Data, cls.name)) {
        STAGES.forEach((stage, s) => {
          const build = { className: cls.name, subclass, stage, level: [1, 5, 10][s], multiclasses: [],
            ancestry: v2Data.ancestries[(k + s) % v2Data.ancestries.length].name,
            community: v2Data.communities[(k + s) % v2Data.communities.length].name };
          const c = Object.assign(emptyCharacter('Tester'), { testingCharacter: true as const });
          applyTestingBuild(v2Data, c, build);
          values[`${subclass} ${stage}`] = JSON.stringify(derived(c));
          v2Sources += routedOnce(c);
        });
      }
    }
    expect(Object.keys(values).length).toBeGreaterThan(50);
    expect(v2Sources).toBeGreaterThan(Object.keys(values).length);
    expect(values).toMatchSnapshot();
  });

  it('equips every armor and weapon, and carries every item and consumable, with the derived values v1 produced', () => {
    const base = () => {
      const c = emptyCharacter('Tester');
      c.mancer = { done: true };
      c.level = 4;
      c.hp.on = 3; c.stress.on = 2; c.hope.on = 2;
      return c;
    };
    let v2Sources = 0;
    const values: Record<string, string> = {};
    for (const category of ['armor', 'weapons', 'items', 'consumables'] as const) {
      // v1 parity covers the entries v1 had; entries added since (catalog files are the source of truth) have no v1 values.
      const inV1 = new Set(V1_ERA.categories[category]);
      for (const item of converted[category].entries.filter(entry => inV1.has(entry.id))) {
        const c = base();
        if (category === 'armor') c.activeArmor = armorFrom(item);
        else if (category === 'weapons') {
          const weapon = weaponFrom(item);
          if (weapon.slot === 'Secondary') c.activeWeapons.push(weaponFrom(converted.weapons.entries.find(other => other.id === 'broadsword')!));
          c.activeWeapons.push(weapon);
        } else addToSheet(c, category, item);
        values[`${category} ${item.id}`] = JSON.stringify(derived(c));
        v2Sources += routedOnce(c);
      }
    }
    expect(v2Sources).toBeGreaterThan(400);
    expect(values).toMatchSnapshot();
  });
});

describe('refreshing saved rows across the v1/v2 boundary', () => {
  it('never merges v1 equipment metadata into a v2 row, nor reads it from a v2 entry', () => {
    const v1 = { rest: { extraMoves: 1 }, mitigation: [{ id: 'block', label: 'Block', reduce: 1 }],
      rollOptions: [{ id: 'brace', label: 'Brace', roll: 'reaction', value: 1 }] };
    const files = (automation: unknown): CompendiumFile[] => [{ format: 'dmmap-daggerheart', version: 1, category: 'armor', label: 'Armor',
      entries: [{ id: 'plate', name: 'Plate', armor: { score: 4, major: 9, severe: 19 }, automation: automation as Automation }] }];
    const c = emptyCharacter('Hero');
    c.activeArmor = { name: 'Plate', score: 4, major: 9, severe: 19, tier: 1, automation: v2Rules() as unknown as Automation };
    c.carriedArmor = [{ name: 'Plate', score: 4, major: 9, severe: 19, tier: 1, automation: {} }];
    updateCharacterAutomation(c, files(v1));
    expect(c.activeArmor.automation).toEqual(v2Rules());
    const old = structuredClone(c.carriedArmor[0].automation);
    updateCharacterAutomation(c, files(v2Rules()));
    expect(c.carriedArmor[0].automation).toEqual(old);
    expect(c.activeArmor.automation).toEqual(v2Rules());
  });
});

describe('fractional v1 modifier values (carried item O1)', () => {
  const entry = (modifier: Record<string, unknown>) => ({ format: 'dmmap-daggerheart', version: 1, category: 'classes', entries: [
    { id: 'warden', name: 'Warden', features: [{ name: 'Ward', text: '', automation: { modifiers: [{ stat: 'evasion', ...modifier }] } }] }] });
  const evasion = (file: CompendiumFile) => {
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.hp.on = 3;
    c.features = [{ source: 'Class', name: 'Ward', text: '', automation: file.entries[0].features![0].automation }];
    expect(syncAutomationState(c)).toBeUndefined();
    routedOnce(c);
    return derivedStats(c).evasion - c.evasion;
  };

  it('leaves a source whose v1 modifier can be fractional unconverted (legacy)', () => {
    for (const modifier of [{ markedHpMultiplier: 0.5 }, { markedStressMultiplier: 1.5 }, { value: 0.5 }, { value: '1.5' }]) {
      const loaded = loadCompendiumFile(entry(modifier), 'classes', { convert: true });
      expect(loaded.sources.map(source => source.status), JSON.stringify(modifier)).toEqual(['legacy']);
      expect(loaded.legacy[0].diagnostics[0]).toMatchObject({ code: 'v1-unsupported', entryId: 'warden' });
    }
  });

  it('converts whole and explicitly rounded values with the v1 result', () => {
    const cases: Array<[Record<string, unknown>, number]> = [
      [{ markedHpMultiplier: 2 }, 6], [{ value: 2 }, 2], [{ value: 1.5, divisor: 1 }, 1], [{ value: 3, divisor: 2, round: 'up' }, 2]];
    for (const [modifier, v1] of cases) {
      const loaded = loadCompendiumFile(entry(modifier), 'classes', { convert: true });
      expect(loaded.sources.map(source => source.status), JSON.stringify(modifier)).toEqual(['converted']);
      expect(evasion(loaded.file), JSON.stringify(modifier)).toBe(v1);
    }
  });
});

describe('an authored v2 catalog source through the live loader, the v2 runtime and the F1 commit path', () => {
  const v2Card = { id: 'quiet-ward', name: 'Quiet Ward', domain: 'Arcana', level: 1, cardType: 'Ability', text: 'Ward yourself.',
    automation: { rules: [
      { id: 'ward', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 1 }] },
      // Task TX2b: an authored v2 source sets its texts.
      { id: 'mend', label: 'Mend', texts: { button: 'Mend', reportTitle: 'Quiet Ward - Mend' }, trigger: { type: 'action' }, steps: [
        { type: 'spend', resource: { track: 'hope' }, amount: 1 }, { type: 'report', text: 'Mended.' }] },
    ] } };
  const v1Card = { id: 'loud-ward', name: 'Loud Ward', domain: 'Arcana', level: 1, cardType: 'Ability', text: 'Ward loudly.',
    automation: { modifiers: [{ stat: 'evasion', value: 1 }], actions: [{ id: 'shout', label: 'Shout', cost: { hope: 1 } }] } };
  const catalog = { format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', label: 'Domain cards', entries: [v1Card, v2Card] };

  async function sheet() {
    serve({ 'domain-cards': catalog });
    const file = await fetchCompendiumCategory('domain-cards');
    // Task M5: the v2 card is served as authored; the v1 card of the served catalog is not converted on load (the host would
    // refuse it), so it runs nowhere until the DM migrates the catalog.
    expect(file.entries[1]).toEqual(v2Card);
    expect(file.entries[0].automation).toEqual(v1Card.automation);
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.hope.on = 3;
    for (const entry of file.entries) addToSheet(c, 'domain-cards', entry);
    c.loadout = c.vault.splice(0) as DomainCard[];
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('runs the v2 card in the v2 runtime and reports the served v1 card as unrunnable, as the host does (task M5)', async () => {
    const c = await sheet();
    expect(loadCompendiumFile(catalog, 'domain-cards', { convert: false }).sources.map(source => [source.name, source.status, source.route]))
      .toEqual([['Loud Ward', 'v1', 'none'], ['Quiet Ward', 'v2', 'v2']]);
    expect(compendiumProblems('domain-cards').map(problem => [problem.name, problem.diagnostics[0].code, problem.diagnostics[0].message]))
      .toEqual([['Loud Ward', 'v1-source', V1_CATALOG_SOURCE]]);
    expect(sheetSources(c).sources.map(source => source.name)).toEqual(['Quiet Ward']);
    expect(unconvertedAutomation(c.loadout.find(card => card.name === 'Loud Ward')!.automation)).toBe(true);
    expect(v2Actions(c).actions.map(action => action.rule.label)).toEqual(['Mend']);
    expect(derivedStats(c).evasion).toBe(c.evasion + 1);
    // The one-time migration converts it (the loader's conversion mode), after which it runs like the v2 card.
    expect(loadCompendiumFile(catalog, 'domain-cards').sources.map(source => [source.name, source.status, source.route]))
      .toEqual([['Loud Ward', 'converted', 'v2'], ['Quiet Ward', 'v2', 'v2']]);
  });

  it('runs the v2 action from the live sheet as one host batch', async () => {
    const c = await sheet();
    installFakeDom();
    const batches: AutomationBatch[] = [];
    const transport = vi.fn(async (_url: string, init?: RequestInit) => {
      batches.push(JSON.parse(String(init!.body)) as AutomationBatch);
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    });
    const root = renderSheetView({ character: c, actorId: 'hero', onRoll: () => true, v2CommitReports: true,
      onV2Commit: hostCommit({ actors: () => ({ self: 'hero' }), notify: message => { throw new Error(message); }, transport }) }) as unknown as FakeElement;
    await settle();
    await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')?.click();
    await settle();
    const mend = root.querySelectorAll('button').find(button => button.text().startsWith('Mend'));
    expect(mend?.text()).toBe('Mend (1 Hope)');
    await mend!.click();
    await settle();
    expect(transport).toHaveBeenCalledOnce();
    expect(transport.mock.calls[0][0]).toBe('/api/automation/batch');
    expect(batches[0]).toMatchObject({ actorId: 'hero', label: 'Mend' });
    expect(batches[0].operations.filter(operation => operation.type !== 'report')
      .map(operation => [operation.type, operation.before, operation.after])).toEqual([['spend', 3, 2]]);
    expect(batches[0].reports?.map(report => report.lines)).toEqual([['spent 1 Hope', 'Mended.']]);
  });
});
