import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { runSheetRule, sheetContext, sheetSources } from '../automation-v2/dispatch';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { assignInstanceIds, hasUnassignedV2Row, readAutomationState, syncAutomationState } from './automation-state';
import { addToSheet, armorFrom, cardFrom, type CompendiumEntry, type CompendiumFile } from './compendium';
import { emptyCharacter, normalizeSheet, type CharacterSheet } from './data';
import { addEffect, derivedStats, runAction, statBreakdown, syncDerived, traitTotal, type Automation } from './engine';
import { updateCharacterAutomation } from './persist';
import { subclassesOf, type RulesData } from './rules';
import { applyTestingBuild } from './testing';

// Task R3: a character saved before R3 holds v1 copies of the sources R3 rewrote as v2, and their v1 state (uses spent,
// resource values, active effects with their counters). Loading it against the rewritten catalogs hydrates each row to the
// v2 catalog copy, and task B's legacy mapping carries the state over. The host's side is R3SavedSheetsTest.

const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'];
const v1Files = CATEGORIES.map(category => JSON.parse(v1CatalogText(category)) as CompendiumFile);
const liveFiles = CATEGORIES.map(category => JSON.parse(liveCatalogText(category)) as CompendiumFile);
const entry = (files: CompendiumFile[], category: string, id: string): CompendiumEntry =>
  structuredClone(files.find(file => file.category === category)!.entries.find(item => item.id === id)!);
const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');
const fixed = () => 4;

/** A level-5 Wizard as saved before R3: every row holds the v1 copy of a source that R3 rewrote, and has been played. */
function preR3Sheet(): CharacterSheet {
  const c = emptyCharacter('Saved');
  c.mancer = { done: true };
  c.className = 'Wizard';
  c.level = 5;
  c.stress.on = 0; c.stress.slots = 6; c.hope.on = 4;
  const wizard = entry(v1Files, 'classes', 'wizard');
  const strange = wizard.features!.find(feature => feature.name === 'Strange Patterns')!;
  c.features.push({ source: 'Class feature - Wizard', name: strange.name, text: strange.text ?? '', automation: strange.automation });
  const stoneskin = entry(v1Files, 'ancestries', 'earthkin').features!.find(feature => feature.name === 'Stoneskin')!;
  c.heritage.push({ source: 'Ancestry - Earthkin (first)', name: stoneskin.name, text: stoneskin.text ?? '', automation: stoneskin.automation });
  for (const id of ['full-surge', 'sigil-of-retribution', 'flight']) c.loadout.push(cardFrom(entry(v1Files, 'domain-cards', id), c));
  c.activeArmor = armorFrom(entry(v1Files, 'armor', 'gambeson-armor'));
  addToSheet(c, 'consumables', entry(v1Files, 'consumables', 'boomberry-jam'));
  for (const row of [...c.features, ...c.heritage, ...c.loadout, c.activeArmor, ...c.inventory])
    expect(isV2(row.automation), row.name).toBe(false);
  syncAutomationState(c);
  syncDerived(c);

  // Play with the v1 engine: Full Surge spends its once-per-long-rest use and 3 Stress and applies its +2 traits effect;
  // two portions of jam are eaten; the Wizard picked a Strange Patterns number; three Sigil dice are stored.
  const surge = c.loadout.find(card => card.name === 'Full Surge')!;
  const surgeAuto = surge.automation as Automation;
  expect(runAction(c, 'card:Full Surge', surgeAuto, surgeAuto.actions![0], 'Full Surge', fixed)).toBeTruthy();
  const jam = c.inventory.find(item => item.name === 'Boomberry Jam')!;
  const eat = (jam.automation as Automation).actions!.find(action => action.id === 'eat')!;
  for (let i = 0; i < 2; i++) expect(runAction(c, 'item:Boomberry Jam', jam.automation as Automation, eat, 'Boomberry Jam', fixed)).toBeTruthy();
  c.resources = { ...c.resources, 'strange-pattern': 7, retribution: 3 };
  // Flight was cast: its token-counted effect is active with 3 of its tokens left.
  const flight = c.loadout.find(card => card.name === 'Flight')!.automation as Automation;
  const flightEffect = flight.spellcastSuccessSteps!.find(step => step.effect)!.effect!;
  addEffect(c, flightEffect, 'Flight');
  c.resources.flight = 3;
  syncAutomationState(c);
  syncDerived(c);
  return c;
}

/** The values a player sees that the migrated sources feed. */
function observed(c: CharacterSheet) {
  syncDerived(c);
  return {
    stats: derivedStats(c), stress: c.stress.on, hope: c.hope.on, traits: (['Agility', 'Strength', 'Knowledge'] as const).map(trait => traitTotal(c, trait)),
    effects: c.effects.map(effect => ({ name: effect.name, until: effect.until })),
  };
}

/** The browser's load path (persist.ts `loadCharacter`): normalize, refresh rows from the compendium, sync state. */
function loadInBrowser(saved: unknown, files: CompendiumFile[], hostHydrated = false): CharacterSheet {
  const c = normalizeSheet(JSON.parse(JSON.stringify(saved)), 'Saved');
  updateCharacterAutomation(c, files);
  // Online, the host hydrates the sheet before it sends it (CatalogSheets, OnlineSessionServer.preferCatalogCopies,
  // R3SavedSheetsTest): equipment rows the pre-R3 host linked to their catalog entry (every row of a sheet it saved) then
  // arrive as v2 as well. A never-linked equipment row with a differing copy is kept as a GM override and stays v1.
  if (hostHydrated) for (const [category, rows] of [['armor', [c.activeArmor!]], ['consumables', c.inventory]] as const)
    for (const row of rows) {
      const catalog = files.find(file => file.category === category)!.entries.find(item => item.name === row.name);
      if (catalog && isV2(catalog.automation)) row.automation = structuredClone(catalog.automation);
    }
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

// The saved sheet is a shared fixture: R3SavedSheetsTest hydrates the same file on the host against the real catalogs.
// Regenerate it with R3_FIXTURE_OUT=1 npx vitest run src/daggerheart/r3-saved-sheets.test.ts (effect IDs are random).
const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/r3-saved-sheet.json', import.meta.url));
if (process.env.R3_FIXTURE_OUT) {
  const sheet = JSON.parse(JSON.stringify(preR3Sheet()));
  const values = observed(normalizeSheet(structuredClone(sheet), 'Saved'));
  writeFileSync(FIXTURE, `${JSON.stringify({ description: 'Task R3, written by web/src/daggerheart/r3-saved-sheets.test.ts: a '
    + 'character saved before R3 (v1 copies of rewritten sources, spent uses, pool values, active effects) and the browser\'s '
    + 'derived values for it. Asserted by r3-saved-sheets.test.ts and R3SavedSheetsTest.', sheet,
  browser: { evasion: values.stats.evasion, armorScore: values.stats.armorSlots, majorThreshold: values.stats.major,
    severeThreshold: values.stats.severe, proficiency: values.stats.proficiency, traits: values.traits } }, null, 1)}\n`);
}

describe('a saved sheet from before R3', () => {
  const fixture = JSON.parse(readFileSync(FIXTURE, 'utf8'));
  const saved = fixture.sheet;
  const before = observed(normalizeSheet(structuredClone(saved), 'Saved'));

  it('is the fixture the host test reads, with the browser values it pins', () => {
    expect(before.stats).toMatchObject({ evasion: fixture.browser.evasion, armorSlots: fixture.browser.armorScore,
      major: fixture.browser.majorThreshold, severe: fixture.browser.severeThreshold, proficiency: fixture.browser.proficiency });
    expect(before.traits).toEqual(fixture.browser.traits);
    // The fixture holds what preR3Sheet() builds today, apart from random effect IDs.
    const fresh = JSON.parse(JSON.stringify(preR3Sheet()));
    const scrub = (sheet: { effects: Array<{ id?: string }> }) => ({ ...sheet, effects: sheet.effects.map(({ id: _id, ...effect }) => effect) });
    expect(scrub(fresh)).toEqual(scrub(saved));
  });

  it('was played with v1 state: a spent use, resource values and an active effect', () => {
    expect(saved.usage['card:Full Surge']).toMatchObject({ used: 1, per: 'longRest' });
    expect(saved.resources).toMatchObject({ 'strange-pattern': 7, retribution: 3 });
    expect(saved.effects.map((effect: { name: string }) => effect.name)).toEqual(expect.arrayContaining(['Full Surge', 'Flight']));
    expect(before.stress).toBe(3);
  });

  it('hydrates its feature, heritage and card rows to the v2 catalog copies and keeps their state', async () => {
    const c = loadInBrowser(saved, liveFiles);
    for (const row of [...c.features, ...c.heritage, ...c.loadout]) {
      const category = c.loadout.includes(row as never) ? 'domain-cards' : c.heritage.includes(row as never) ? 'ancestries' : 'classes';
      expect(isV2(row.automation), row.name).toBe(true);
      const file = liveFiles.find(item => item.category === category)!;
      const catalog = file.entries.flatMap(item => [item, ...(item.features ?? [])]).find(item => item.name === row.name)!;
      expect(row.automation, row.name).toEqual(catalog.automation);
    }
    const state = readAutomationState(c)!;
    const record = (name: string) => Object.values(state.sources).find(source => source.source?.name === name)!;
    // Uses spent: the v1 `card:Full Surge` usage becomes the v2 source's counter, still spent.
    expect(record('Full Surge').legacy).toBeUndefined();
    expect(Object.values(record('Full Surge').counters ?? {})).toEqual([expect.objectContaining({ used: 1, per: 'longRest' })]);
    // Resource values: these v1 resources are character pools (`resource` steps with `pool`), which keep living in the sheet's
    // `resources` map, so the v2 runtime reads the saved values.
    const surge = c.loadout.find(card => card.name === 'Full Surge')!;
    const run = await runSheetRule(c, surge.instanceId!, 'action-use');
    expect(sheetContext(c).state.pools).toMatchObject({ 'strange-pattern': 7, retribution: 3, flight: 3 });
    // The active Flight effect keeps its token counter (the `flight` pool its tokenResource names).
    expect(c.effects.find(effect => effect.name === 'Flight')).toMatchObject({ tokenResource: 'flight' });
    // The spent use blocks the v2 action as it blocked the v1 one.
    expect(run.status).not.toBe('completed');
    expect(JSON.stringify(run)).toMatch(/use|Use/);
    // Active effects keep running, and every derived value is unchanged.
    expect(sheetSources(c).problems).toEqual([]);
    expect(observed(c)).toEqual(before);
    for (const rows of Object.values(statBreakdown(c))) for (const row of rows) expect(row.problem, row.label).toBeUndefined();
  });

  it("migrates its equipment rows too once the host hydrates them, with the jam portions left", async () => {
    const c = loadInBrowser(saved, liveFiles, true);
    expect(isV2(c.activeArmor!.automation)).toBe(true);
    const jam = c.inventory.find(item => item.name === 'Boomberry Jam')!;
    expect(isV2(jam.automation)).toBe(true);
    // Two of five portions were eaten under v1; the v2 action eats the fourth from three.
    const run = await runSheetRule(c, jam.instanceId!, 'action-eat');
    expect(run.status).toBe('completed');
    expect(run.status === 'completed' && run.operations).toEqual([expect.objectContaining({ type: 'spend', amount: 1, before: 3, after: 2 })]);
    expect(sheetSources(c).problems).toEqual([]);
    expect(observed(c)).toEqual(before);
  });

  it('round-trips the migrated sheet through a save and a reload without losing state', () => {
    const first = loadInBrowser(saved, liveFiles, true);
    const again = loadInBrowser(JSON.parse(JSON.stringify(first)), liveFiles, true);
    expect(again.automationState).toEqual(first.automationState);
    expect(observed(again)).toEqual(before);
  });

  it('keeps loading unchanged against v1 catalogs (an external or older compendium)', () => {
    const c = loadInBrowser(saved, v1Files);
    for (const row of [...c.features, ...c.heritage, ...c.loadout]) expect(isV2(row.automation), row.name).toBe(false);
    expect(observed(c)).toEqual(before);
  });
});

describe('a Copycat card borrowing a rewritten (v2) card', () => {
  it('counts as a row the render must give an instance ID before the derived values', () => {
    const c = emptyCharacter('Copier');
    const surge = entry(liveFiles, 'domain-cards', 'full-surge');
    c.loadout = [{ name: 'Copycat', domain: 'Midnight', type: 'Ability', level: 1, recall: 0, text: '', automation: { uses: { max: 1, per: 'rest' } },
      borrowedCard: { card: cardFrom(surge, c) } } as never];
    expect(hasUnassignedV2Row(c)).toBe(true);
    assignInstanceIds(c);
    expect(hasUnassignedV2Row(c)).toBe(false);
    c.loadout[0].borrowedCard!.card = cardFrom(entry(v1Files, 'domain-cards', 'full-surge'), c);
    delete c.loadout[0].instanceId;
    expect(hasUnassignedV2Row(c)).toBe(false);
  });
});

describe('reapplying a testing build on the live (partly v2) catalogs', () => {
  const file = (category: string) => liveFiles.find(item => item.category === category)!.entries;
  const data: RulesData = { classes: file('classes'), ancestries: file('ancestries'), communities: file('communities'),
    weapons: file('weapons'), armor: file('armor'), consumables: file('consumables'), cards: file('domain-cards'),
    items: file('items'), transformations: file('transformations') };

  it('keeps each retained row\'s instance ID and v2 state, and no new row inherits old state', () => {
    const c = Object.assign(emptyCharacter('Tester'), { testingCharacter: true as const });
    const build = { className: 'Wizard', subclass: subclassesOf(data, 'Wizard')[0], stage: 'foundation' as const, level: 1,
      ancestry: 'Earthkin', community: data.communities[0].name, multiclasses: [] };
    applyTestingBuild(data, c, build);
    const rows = () => [...c.features, ...c.heritage, ...c.loadout];
    const v2Rows = rows().filter(row => isV2(row.automation));
    expect(v2Rows.length).toBeGreaterThan(1);
    // Mark state on every v2 source of the first build: a probe counter each retained record must keep.
    const state = readAutomationState(c) ?? { version: 1, sources: {} };
    // A sheet with history: its rows hold IDs from a later point of the sequence, in another order.
    rows().forEach((row, i) => {
      const id = `${row.instanceId!.split('-')[0]}-${300 - i}`;
      if (state.sources[row.instanceId!]) { state.sources[id] = state.sources[row.instanceId!]; delete state.sources[row.instanceId!]; }
      row.instanceId = id;
    });
    c.nextInstanceId = 301;
    for (const row of v2Rows) state.sources[row.instanceId!] = { ...state.sources[row.instanceId!],
      source: state.sources[row.instanceId!]?.source ?? { kind: 'feature', name: row.name }, counters: { probe: { used: 1, per: 'rest' } } };
    c.automationState = state;
    const before = new Map(rows().map(row => [row.name, row.instanceId]));
    const oldKeys = new Set(Object.keys(state.sources));

    // The same build again, then a later stage that adds rows.
    for (const next of [build, { ...build, stage: 'specialization' as const, level: 5 }]) {
      applyTestingBuild(data, c, next);
      const after = readAutomationState(c)!;
      for (const row of rows()) {
        expect(row.instanceId, row.name).toBeTruthy();
        if (before.has(row.name)) {
          expect(row.instanceId, row.name).toBe(before.get(row.name));
          if (isV2(row.automation)) expect(after.sources[row.instanceId!]?.counters?.probe, row.name).toEqual({ used: 1, per: 'rest' });
        } else {
          expect(oldKeys.has(row.instanceId!), `${row.name} must not take an old state key`).toBe(false);
          expect(after.sources[row.instanceId!]?.counters?.probe, row.name).toBeUndefined();
        }
      }
      expect(new Set(rows().map(row => row.instanceId)).size).toBe(rows().length);
    }
  });
});
