import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { hostCommit, type AutomationBatch } from '../automation-v2/batch';
import { sheetSources, v2Actions } from '../automation-v2/dispatch';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import { TRAITS } from '../automation-v2/schema';
import { syncAutomationState } from './automation-state';
import { loadCompendiumFile } from './catalog-loader';
import { addToSheet, armorFrom, compendiumProblems, fetchCompendiumCategory, invalidateCompendium, weaponFrom, type CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import { derivedStats, rollBonus, sheetActions, statBreakdown, syncDerived, traitTotal, type Automation } from './engine';
import { refreshCharacterAutomation, updateCharacterAutomation } from './persist';
import { classEntries, loadRulesData, STAGES, subclassesOf, type RulesData } from './rules';
import { applyTestingBuild } from './testing';
import { renderSheetView } from './view';

// Task R1 end-to-end parity: the live loaders read every category through the mixed loader. Maintained content stays v1
// (no on-load conversion live), so the live sheet behaves exactly as before; a source that is v2 (authored, or converted
// by the loader's conversion mode) runs only in the v2 runtime and the F1 commit path, and a v1 source only in engine.ts.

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

/** The v2 sources of a sheet run in the v2 runtime without problems, and the v1 engine enumerates no action of theirs. */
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
      expect(sheetActions(row.automation as Automation)).toEqual([]);
    }
  }
  for (const problem of Object.values(statBreakdown(c)).flat()) expect(problem.problem).toBeUndefined();
  return sources.length;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); invalidateCompendium(); });

describe('live catalog loading (tasks R1 and M2)', () => {
  it('serves the maintained catalogs unchanged, and converts a v1 catalog on load to exactly the maintained v2 sources', async () => {
    serve(Object.fromEntries(CATEGORIES.map(category => [category, live(category)])));
    for (const category of CATEGORIES) expect(await fetchCompendiumCategory(category)).toEqual(live(category));
    expect(await loadRulesData()).toEqual(v2Data);
    // A v1 catalog (external, or the pre-R3 maintained files) is converted on load (task M2): every source as R3 wrote it.
    serve(Object.fromEntries(CATEGORIES.map(category => [category, raw(category)])));
    for (const category of CATEGORIES) expect(await fetchCompendiumCategory(category)).toEqual({ ...live(category), version: 1 });
    expect(compendiumProblems('classes')).toEqual([]);
  });

  it('refreshes a saved sheet from a v1 catalog as from its on-load conversion', async () => {
    const c = Object.assign(emptyCharacter('Tester'), { testingCharacter: true as const });
    applyTestingBuild(v1Data, c, { className: 'Guardian', subclass: subclassesOf(v1Data, 'Guardian')[0], stage: 'mastery', level: 7,
      ancestry: v1Data.ancestries[1].name, community: v1Data.communities[2].name, multiclasses: [] });
    const before = structuredClone(c);
    updateCharacterAutomation(before, CATEGORIES.map(category => loadCompendiumFile(raw(category), category).file));
    serve(Object.fromEntries(CATEGORIES.map(category => [category, raw(category)])));
    await refreshCharacterAutomation(c);
    expect(c).toEqual(before);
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
    expect(sheetActions(card.automation)).toEqual([]);
    expect(derivedStats(c)).toEqual(before.stats);
    expect(statBreakdown(c).evasion.find(row => row.label === card.name)?.problem).toContain('Invalid v2 automation');
  });
});

describe('converted maintained content keeps v1 parity end to end (live R3 catalogs against the v1 originals)', () => {
  it('builds every class and subclass at each stage with the same derived values, each source in one runtime', () => {
    let v2Sources = 0;
    let builds = 0;
    for (const [k, cls] of classEntries(v1Data).entries()) {
      for (const subclass of subclassesOf(v1Data, cls.name)) {
        STAGES.forEach((stage, s) => {
          const build = { className: cls.name, subclass, stage, level: [1, 5, 10][s], multiclasses: [],
            ancestry: v1Data.ancestries[(k + s) % v1Data.ancestries.length].name,
            community: v1Data.communities[(k + s) % v1Data.communities.length].name };
          const sheets = [v1Data, v2Data].map(d => {
            const c = Object.assign(emptyCharacter('Tester'), { testingCharacter: true as const });
            applyTestingBuild(d, c, build);
            return c;
          });
          const label = `${subclass} ${stage}`;
          expect(derived(sheets[1]), label).toEqual(derived(sheets[0]));
          v2Sources += routedOnce(sheets[1]);
          builds++;
        });
      }
    }
    expect(builds).toBeGreaterThan(50);
    expect(v2Sources).toBeGreaterThan(builds);
  });

  it('equips every armor and weapon, and carries every item and consumable, with the same derived values', () => {
    const base = () => {
      const c = emptyCharacter('Tester');
      c.mancer = { done: true };
      c.level = 4;
      c.hp.on = 3; c.stress.on = 2; c.hope.on = 2;
      return c;
    };
    let v2Sources = 0;
    for (const category of ['armor', 'weapons', 'items', 'consumables'] as const) {
      raw(category).entries.forEach((entry, i) => {
        const sheets = [entry, converted[category].entries[i]].map(item => {
          const c = base();
          if (category === 'armor') c.activeArmor = armorFrom(item);
          else if (category === 'weapons') {
            const weapon = weaponFrom(item);
            if (weapon.slot === 'Secondary') c.activeWeapons.push(weaponFrom(raw('weapons').entries.find(other => other.id === 'broadsword')!));
            c.activeWeapons.push(weapon);
          } else addToSheet(c, category, item);
          return c;
        });
        expect(derived(sheets[1]), `${category} ${entry.id}`).toEqual(derived(sheets[0]));
        v2Sources += routedOnce(sheets[1]);
      });
    }
    expect(v2Sources).toBeGreaterThan(400);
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
    // A v1 row still gains the missing v1 metadata, as before.
    expect(c.carriedArmor[0].automation).toMatchObject(v1);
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

  it('keeps a source whose v1 modifier can be fractional on v1, where it adds the fraction as before', () => {
    for (const modifier of [{ markedHpMultiplier: 0.5 }, { markedStressMultiplier: 1.5 }, { value: 0.5 }, { value: '1.5' }]) {
      const loaded = loadCompendiumFile(entry(modifier), 'classes', { convert: true });
      expect(loaded.sources.map(source => source.status), JSON.stringify(modifier)).toEqual(['legacy']);
      expect(loaded.legacy[0].diagnostics[0]).toMatchObject({ code: 'v1-unsupported', entryId: 'warden' });
      expect(evasion(loaded.file)).toBe(evasion(entry(modifier) as unknown as CompendiumFile));
    }
    expect(evasion(entry({ markedHpMultiplier: 0.5 }) as unknown as CompendiumFile)).toBe(1.5);
  });

  it('converts whole and explicitly rounded values with the v1 result', () => {
    for (const modifier of [{ markedHpMultiplier: 2 }, { value: 2 }, { value: 1.5, divisor: 1 }, { value: 3, divisor: 2, round: 'up' }]) {
      const loaded = loadCompendiumFile(entry(modifier), 'classes', { convert: true });
      expect(loaded.sources.map(source => source.status), JSON.stringify(modifier)).toEqual(['converted']);
      expect(evasion(loaded.file), JSON.stringify(modifier)).toBe(evasion(entry(modifier) as unknown as CompendiumFile));
    }
  });
});

describe('an authored v2 catalog source through the live loader, the v2 runtime and the F1 commit path', () => {
  const v2Card = { id: 'quiet-ward', name: 'Quiet Ward', domain: 'Arcana', level: 1, cardType: 'Ability', text: 'Ward yourself.',
    automation: { rules: [
      { id: 'ward', trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 1 }] },
      { id: 'mend', label: 'Mend', trigger: { type: 'action' }, steps: [
        { type: 'spend', resource: { track: 'hope' }, amount: 1 }, { type: 'report', text: 'Mended.' }] },
    ] } };
  const v1Card = { id: 'loud-ward', name: 'Loud Ward', domain: 'Arcana', level: 1, cardType: 'Ability', text: 'Ward loudly.',
    automation: { modifiers: [{ stat: 'evasion', value: 1 }], actions: [{ id: 'shout', label: 'Shout', cost: { hope: 1 } }] } };
  const catalog = { format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', label: 'Domain cards', entries: [v1Card, v2Card] };

  async function sheet() {
    serve({ 'domain-cards': catalog });
    const file = await fetchCompendiumCategory('domain-cards');
    // Task M2: the v1 card is converted on load; the v2 card is served as authored.
    expect(file.entries[1]).toEqual(v2Card);
    expect(isV2(file.entries[0].automation)).toBe(true);
    const c = emptyCharacter('Hero');
    c.mancer = { done: true };
    c.hope.on = 3;
    for (const entry of file.entries) addToSheet(c, 'domain-cards', entry);
    c.loadout = c.vault.splice(0) as DomainCard[];
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('runs the v2 card and the converted v1 card in the v2 runtime, and folds both into the sheet totals', async () => {
    const c = await sheet();
    expect(loadCompendiumFile(catalog, 'domain-cards').sources.map(source => [source.name, source.status, source.route]))
      .toEqual([['Loud Ward', 'converted', 'v2'], ['Quiet Ward', 'v2', 'v2']]);
    expect(sheetSources(c).sources.map(source => source.name)).toEqual(['Loud Ward', 'Quiet Ward']);
    expect(v2Actions(c).actions.map(action => action.rule.label)).toEqual(['Shout', 'Mend']);
    expect(sheetActions(c.loadout[0].automation)).toEqual([]);
    expect(sheetActions(c.loadout[1].automation)).toEqual([]);
    expect(derivedStats(c).evasion).toBe(c.evasion + 2);
    expect(statBreakdown(c).evasion.filter(row => row.value).map(row => [row.label, row.value, row.problem]))
      .toEqual(expect.arrayContaining([['Loud Ward', 1, undefined], ['Quiet Ward', 1, undefined]]));
    routedOnce(c);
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
