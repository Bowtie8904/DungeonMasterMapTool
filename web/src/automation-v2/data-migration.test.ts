import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { afterAll, describe, expect, it, vi } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import type { CompendiumFile } from '../daggerheart/compendium';
import { updateCharacterAutomation } from '../daggerheart/persist';
import { v2RunAction } from '../daggerheart/v2-sheet';
import { sheetSources } from './dispatch';
import type { V2CommitRequest } from './surfaces';
import { armorFrom, cardFrom, weaponFrom, type CompendiumEntry } from '../daggerheart/compendium';
import { emptyCharacter, normalizeSheet, type CharacterSheet, type DomainCard } from '../daggerheart/data';
import { derivedStats, isManualOverride, removeManualOverride, setManualStat, setTrackSlots, type ActiveEffect } from '../daggerheart/engine';
import { holdBackRuleReason } from './hold-back';
import { replaceAutomationTexts } from './automation-text';
import { combine, readCategoryFolder, splitSingleFile } from './catalog-folders';
import { convertV1EffectInstance, MANUAL_OVERRIDE_SOURCE } from './convert-v1';
import { differences, featureId, main, migrate, observe, planMigration, resolveReferences, restore, type Finding, type MigrationOptions } from './data-migration';
import type { Automation } from './v1-types';

// Task Q3: the one-time migration of a user's saved data folder to v2 (data-migration.ts). The fixture is a realistic data folder:
// two campaigns, four played characters (one stored in the host's compact form) and the DM's catalog folder with Customize copies,
// covering every shape the migration converts and the cases it must leave v1 and report.

const isV2 = (automation: unknown) => typeof automation === 'object' && automation !== null && Object.hasOwn(automation, 'rules');
const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'];
type Entry = CompendiumEntry & Record<string, any>;
const v1Entries = (category: string) => (JSON.parse(v1CatalogText(category)) as { entries: Entry[] }).entries;
const liveEntries = (category: string) => (JSON.parse(liveCatalogText(category)) as { entries: Entry[] }).entries;
const v1 = (category: string, id: string): Entry => structuredClone(v1Entries(category).find(entry => entry.id === id)!);
const live = (category: string, id: string): Entry => liveEntries(category).find(entry => entry.id === id)!;
/** An entry whose v1 automation converted (R3 wrote it as v2) and whose whole entry has no nested sources. */
const rewritten = (category: string, skip: string[] = []) => v1Entries(category).find(entry => entry.automation && !isV2(entry.automation) && !entry.features && !entry.spells
  && !entry.pairedItem && !entry.pairedWeapon && !skip.includes(entry.id) && isV2(live(category, entry.id).automation))!;
/**
 * A card whose v1 automation does not convert and is not held back. Task Z5 converted the last maintained ones (Invigoration, Zone of
 * Protection), so the card's automation is a mitigation option with v1's `protectionZone` field, which no catalog source carries. The
 * card is the first with archived v1 automation (one the DM automated in the catalog editor, such as A Soldier's Bond, has none).
 */
const unconvertibleCard = { ...structuredClone(v1Entries('domain-cards').find(entry => entry.automation && !isV2(entry.automation) && !entry.spells?.length)!),
  automation: { mitigation: [{ id: 'zone', label: 'Zone', protectionZone: true }] } } as unknown as Entry;
/**
 * An item whose v1 automation does not convert (for a Customize copy that stays v1). Task Z4 converted the last maintained one
 * (Valorstone), so the copy's automation is a Zone of Protection mitigation option (`protectionZone`, still open, owner L).
 */
const unconvertibleItem = { ...structuredClone(v1Entries('items').find(entry => entry.automation)!),
  automation: { mitigation: [{ id: 'zone', label: 'Zone', protectionZone: true }] } } as unknown as Entry;

const link = <T extends Record<string, any>>(row: T, category: string, id: string): T =>
  ({ ...row, catalog: { category, id, values: structuredClone(row) } });

function played(name: string, className: string): CharacterSheet {
  const c = emptyCharacter(name);
  c.mancer = { done: true };
  c.className = className;
  c.level = 3;
  c.hp.slots = 6; c.hp.total = 12; c.stress.slots = 6; c.stress.on = 1; c.hope.on = 3;
  return c;
}

/** Saved as the host saves it: instance IDs assigned and the generic state synced (task B; a v1 source has no record, task M2c). */
const saved = (c: CharacterSheet): Record<string, any> => {
  expect(syncAutomationState(c)).toBeUndefined();
  return JSON.parse(JSON.stringify(normalizeSheet(JSON.parse(JSON.stringify(c)), c.name)));
};

const surge = v1('domain-cards', 'full-surge');
const gambeson = v1('armor', 'gambeson-armor');
const staleWeapon = rewritten('weapons');
const copyBase = rewritten('weapons', [staleWeapon.id]);
const staleItem = rewritten('items');
const potion = v1Entries('consumables').find(entry => entry.automation && isV2(live('consumables', entry.id).automation)
  && !holdBackRuleReason({ automation: entry.automation }))!;
const DM_EFFECT = (JSON.parse(readFileSync(fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/q2-stored-dm-effects.json',
  import.meta.url)), 'utf8')) as { cases: Array<{ v1: Record<string, any>; v2: unknown }> }).cases[0];

/** Aria (Westmarch): a homebrew card, linked and stale equipment, an equipment override, the Manual override, Vitality and a DM effect. */
function aria(): Record<string, any> {
  const c = played('Aria', 'Wizard');
  const card: DomainCard = { ...cardFrom(surge, c), name: 'Homebrew Surge' };
  c.loadout.push(card, link(cardFrom(surge, c), 'domain-cards', 'full-surge'));
  c.activeArmor = link(armorFrom(gambeson), 'armor', 'gambeson-armor');
  c.activeWeapons = [weaponFrom(staleWeapon)];
  delete c.activeWeapons[0].catalog;
  const override = link(armorFrom(v1('armor', 'leather-armor')), 'armor', 'leather-armor');
  override.automation = { modifiers: [{ stat: 'evasion', value: 1 }] } as Automation;
  c.carriedArmor = [override];
  c.inventory.push(link({ name: potion.name, type: 'consumable', qty: 2, note: potion.text, automation: potion.automation }, 'consumables', potion.id));
  c.usage['card:Homebrew Surge'] = { used: 1, per: 'longRest' };
  // Sheet edit mode already applied these to the base values.
  c.evasion += 1;
  c.hp.slots += 1;
  c.effects.push({ id: 'manual-1', name: 'Manual override', kind: 'buff', until: 'manual', source: MANUAL_OVERRIDE_SOURCE,
    text: 'Evasion: +1\nHP slots: +1\nArmor slots: +1', modifiers: [{ stat: 'armorScore', value: 1 }], manualChanges: { evasion: 1, hp: 1 } } as ActiveEffect);
  c.vitalityBenefits = ['stress', 'thresholds'];
  c.stress.slots += 1;
  c.effects.push({ id: 'vitality-permanent', name: 'Vitality', kind: 'buff', until: 'manual', source: 'Vitality', vitality: true,
    manualChanges: { stress: 1 }, vitalityTotalChanges: {}, text: 'Permanent benefits: +1 Stress slot, +2 to both damage thresholds.',
    modifiers: [{ stat: 'thresholds', value: 2 }] } as ActiveEffect);
  c.effects.push(structuredClone(DM_EFFECT.v1) as ActiveEffect);
  return saved(c);
}

/** Bram (Westmarch): a buff Aria's card applied to him, a DM copy, an unconvertible card, a v1-source effect, a lost provenance. */
function bram(ariaSheet: Record<string, any>): Record<string, any> {
  const c = played('Bram', 'Guardian');
  c.loadout.push({ ...cardFrom(unconvertibleCard, c), name: 'Homebrew Oddity' });
  c.activeWeapons = [link(weaponFrom({ ...copyBase, id: 'dm-copy-blade', name: `${copyBase.name} of Embers` }), 'weapons', 'dm-copy-blade')];
  const surgeRow = (ariaSheet.loadout as Array<Record<string, any>>).find(card => card.name === 'Homebrew Surge')!;
  expect(surgeRow.instanceId).toBeTruthy();
  c.effects.push({ id: 'given-1', name: 'Full Surge', kind: 'buff', until: 'rest', source: 'Homebrew Surge', sourceActorId: 'aria',
    sourceKey: 'card:Homebrew Surge', modifiers: [{ stat: 'traits', value: 2 }] } as ActiveEffect);
  c.effects.push({ id: 'oddity-1', name: 'Odd Glow', kind: 'buff', until: 'scene', source: 'Homebrew Oddity', modifiers: [{ stat: 'evasion', value: 1 }] } as ActiveEffect);
  // The unconvertible case: provenance pointing at a character who is no longer in the campaign.
  c.effects.push({ id: 'lost-1', name: 'Ward of the Lost', kind: 'buff', until: 'session', source: 'Ward', sourceActorId: 'gone',
    sourceKey: 'card:Ward', modifiers: [{ stat: 'majorThreshold', value: 1 }] } as ActiveEffect);
  return saved(c);
}

/** Cora (Westmarch): stored in the host's compact form (feature references), with a plain applied effect and a token condition. */
function cora(): Record<string, any> {
  const c = played('Cora', 'Warrior');
  const warrior = v1('classes', 'warrior');
  const index = warrior.features!.findIndex(feature => feature.automation);
  const feature = warrior.features![index];
  c.features.push({ source: 'Warrior class feature', name: feature.name, text: '', catalog: { category: 'classes', id: 'warrior',
    featureId: featureId(live('classes', 'warrior'), live('classes', 'warrior').features![index], 'features', index), values: {} } } as never);
  c.effects.push({ id: 'e-rally', name: 'Rallied', kind: 'buff', until: 'scene', source: 'Rally', counter: { value: 2, max: 3 },
    modifiers: [{ stat: 'evasion', value: 1 }] } as ActiveEffect);
  c.effects.push({ id: 'online-condition:tok-1:hidden', name: 'Hidden', kind: 'buff', text: 'Hidden.',
    onlineCondition: { tokenId: 'tok-1', id: 'hidden', iconId: 'cond_hidden' } } as ActiveEffect);
  const sheet = saved(c);
  // The host stores catalog-backed feature content as a reference (SheetReferences.compact).
  const row = (sheet.features as Array<Record<string, any>>).find(item => item.name === feature.name)!;
  delete row.text; delete row.automation;
  row.catalog._storedFields = ['text', 'automation'];
  return sheet;
}

/** Dane (Northreach): nothing left to convert (already v2), so his file must stay byte for byte. */
function dane(): Record<string, any> {
  const c = played('Dane', 'Ranger');
  c.loadout.push(cardFrom(live('domain-cards', 'full-surge'), c));
  return saved(c);
}

const write = (path: string, value: unknown) => { mkdirSync(join(path, '..'), { recursive: true }); writeFileSync(path, `${JSON.stringify(value, null, 2)}\n`); };

interface Fixture { root: string; options: MigrationOptions; sheets: Record<string, string> }

/** Writes the fixture data folder: `dmmap-campaigns` and `dmmap-daggerheart` (the shipped catalogs plus the DM's Customize copies). */
function buildDataFolder(): Fixture {
  const root = mkdtempSync(join(tmpdir(), 'dmmt-q3-'));
  const catalogs = join(root, 'dmmap-daggerheart');
  mkdirSync(catalogs, { recursive: true });
  // A DM folder the host has not converted yet (task C1): the shipped catalogs as old single files. A test below converts it to the
  // folder layout first.
  for (const category of CATEGORIES) writeFileSync(join(catalogs, `${category}.json`), liveCatalogText(category));
  const addCopies = (category: string, copies: Entry[]) => {
    const file = join(catalogs, `${category}.json`);
    const text = readFileSync(file, 'utf8');
    const json = JSON.parse(text) as { version: number; entries: Entry[] };
    json.entries.push(...copies);
    // A DM file saved before task M2 holds v1 entries, so it still has the version-1 envelope.
    json.version = 1;
    writeFileSync(file, JSON.stringify(json, null, 1));
  };
  addCopies('weapons', [{ ...copyBase, id: 'dm-copy-blade', name: `${copyBase.name} of Embers`, variantOf: copyBase.id }]);
  addCopies('items', [{ ...structuredClone(unconvertibleItem), id: 'dm-copy-odd', name: `${unconvertibleItem.name} (Odd)`, variantOf: unconvertibleItem.id },
    // The DM's own homebrew entries (no variantOf, unknown to the shipped catalogs): one converts, one cannot.
    { ...structuredClone(staleItem), id: 'homebrew-trinket', name: 'Homebrew Trinket' },
    { ...structuredClone(unconvertibleItem), id: 'homebrew-odd', name: 'Homebrew Odd Trinket' }]);
  // An outdated copy of a maintained file: one entry still holds its pre-R3 v1 automation.
  const items = join(catalogs, 'items.json');
  const json = JSON.parse(readFileSync(items, 'utf8')) as { version: number; entries: Entry[] };
  json.version = 1;
  json.entries = json.entries.map(entry => entry.id === staleItem.id ? structuredClone(staleItem) : entry);
  writeFileSync(items, JSON.stringify(json, null, 1));
  const campaigns = join(root, 'dmmap-campaigns');
  const ariaSheet = aria();
  const sheets: Record<string, string> = {
    [join(campaigns, 'westmarch', 'sheets', 'aria.json')]: JSON.stringify(ariaSheet, null, 2),
    [join(campaigns, 'westmarch', 'sheets', 'bram.json')]: JSON.stringify(bram(ariaSheet), null, 2),
    [join(campaigns, 'westmarch', 'sheets', 'cora.json')]: JSON.stringify(cora(), null, 2),
    [join(campaigns, 'northreach', 'sheets', 'dane.json')]: JSON.stringify(dane(), null, 2),
  };
  write(join(campaigns, 'westmarch', 'campaign.json'), { id: 'westmarch', name: 'Westmarch', system: 'Daggerheart',
    actors: [{ id: 'aria', name: 'Aria' }, { id: 'bram', name: 'Bram' }, { id: 'cora', name: 'Cora' }], players: [] });
  write(join(campaigns, 'northreach', 'campaign.json'), { id: 'northreach', name: 'Northreach', actors: [{ id: 'dane', name: 'Dane' }], players: [] });
  for (const [path, text] of Object.entries(sheets)) { mkdirSync(join(path, '..'), { recursive: true }); writeFileSync(path, `${text}\n`); }
  return { root, sheets, options: { campaigns, catalogs, backups: join(root, 'backups'), now: new Date('2026-12-02T12:00:00Z') } };
}

const roots: string[] = [];
// Windows can hold a just-written file briefly (indexer, antivirus) under full-suite load; a leftover temp folder must not fail the suite.
afterAll(() => {
  for (const root of roots) {
    try { rmSync(root, { recursive: true, force: true, maxRetries: 10, retryDelay: 100 }); } catch { /* left in the OS temp folder */ }
  }
});
function fixture(): Fixture {
  const built = buildDataFolder();
  roots.push(built.root);
  return built;
}

/** Every file of a folder, by relative path. */
function snapshot(folder: string): Record<string, string> {
  const out: Record<string, string> = {};
  const walk = (dir: string, prefix: string) => {
    for (const name of readdirSync(dir, { withFileTypes: true })) {
      if (name.isDirectory()) walk(join(dir, name.name), `${prefix}${name.name}/`);
      else out[`${prefix}${name.name}`] = readFileSync(join(dir, name.name), 'utf8');
    }
  };
  walk(folder, '');
  return out;
}
const dataFiles = (f: Fixture) => ({ ...snapshot(f.options.campaigns), ...Object.fromEntries(Object.entries(snapshot(f.options.catalogs))
  .map(([name, text]) => [`catalogs/${name}`, text])) });

const findings = (plan: { characters: Array<{ name: string; findings: Finding[] }>; catalogs: Array<{ file: string; findings: Finding[] }> }) =>
  [...plan.catalogs.flatMap(item => item.findings), ...plan.characters.flatMap(item => item.findings)];
const find = (all: Finding[], owner: string, where: string) => all.find(item => item.owner.includes(owner) && item.where.includes(where));

// Each test converts and verifies a whole data folder against the full catalogs; give them room on a loaded machine.
vi.setConfig({ testTimeout: 120_000 });

describe('the dry run', () => {
  it('reports per character and catalog what would change and what cannot, with reasons and owners, and writes nothing', () => {
    const f = fixture();
    const before = dataFiles(f);
    const result = migrate({ ...f.options, dryRun: true });
    expect(dataFiles(f)).toEqual(before);
    expect(existsSync(f.options.backups)).toBe(false);
    expect(result.blockers).toEqual([]);
    const all = findings(result);
    // Rows: task Q1 for an unnamed card; linked and stale equipment follow the v2 catalog copy; an override is reported.
    expect(find(all, 'Aria', 'loadout "Homebrew Surge"')).toMatchObject({ status: 'converted' });
    expect(find(all, 'Aria', 'activeArmor')).toMatchObject({ status: 'followed-catalog', reason: expect.stringMatching(/Unchanged linked copy/) });
    expect(find(all, 'Aria', `activeWeapons "${staleWeapon.name}"`)).toMatchObject({ status: 'followed-catalog', reason: expect.stringMatching(/Stale/) });
    expect(find(all, 'Aria', 'carriedArmor')).toMatchObject({ status: 'stays-v1', owners: ['M'], reason: expect.stringMatching(/Equipment override/) });
    expect(find(all, 'Aria', `inventory "${potion.name}"`)).toMatchObject({ status: 'followed-catalog' });
    // Effects: the Manual override (Q3), Vitality (I5) and a DM effect (K6/Q2).
    expect(find(all, 'Aria', 'effects "Manual override"')).toMatchObject({ status: 'converted', reason: 'Effect instance (task Q3)' });
    expect(find(all, 'Aria', 'effects "Vitality"')).toMatchObject({ status: 'converted', reason: 'Vitality effect (as task I5)' });
    expect(find(all, 'Aria', `effects "${DM_EFFECT.v1.name}"`)).toMatchObject({ status: 'converted', reason: 'DM effect (as task K6/Q2)' });
    // Bram: a cross-character provenance maps to Aria's card instance; the unconvertible cases stay v1 and are reported.
    expect(find(all, 'Bram', 'effects "Full Surge"')).toMatchObject({ status: 'converted' });
    expect(find(all, 'Bram', 'loadout "Homebrew Oddity"')).toMatchObject({ status: 'stays-v1' });
    expect(find(all, 'Bram', 'loadout "Homebrew Oddity"')!.owners!.length).toBeGreaterThan(0);
    expect(find(all, 'Bram', 'effects "Odd Glow"')).toMatchObject({ status: 'stays-v1', reason: expect.stringMatching(/Applied by "Homebrew Oddity", which is still v1/) });
    expect(find(all, 'Bram', 'effects "Ward of the Lost"')).toMatchObject({ status: 'stays-v1', owners: ['Q'] });
    expect(find(all, 'Bram', 'effects "Ward of the Lost"')!.diagnostics!.join('\n')).toMatch(/card:Ward.*character gone/);
    expect(find(all, 'Bram', 'activeWeapons')).toMatchObject({ status: 'followed-catalog' });
    // Cora (compact form): her effects convert; her referenced feature has no stored copy to convert.
    expect(find(all, 'Cora', 'effects "Rallied"')).toMatchObject({ status: 'converted' });
    expect(find(all, 'Cora', 'effects "Hidden"')).toMatchObject({ status: 'converted' });
    // Catalogs: one Customize copy converts, one cannot.
    expect(find(all, 'weapons.json', 'dm-copy-blade')).toMatchObject({ status: 'converted' });
    expect(find(all, 'items.json', 'dm-copy-odd')).toMatchObject({ status: 'stays-v1', owners: ['rejected'] });
    // Task M5: every other v1 entry of the DM's folder converts as a whole entry when the converter can convert it (an outdated
    // maintained entry, the DM's homebrew entry); one it cannot convert stays v1 with the reason and the converter's diagnostics.
    expect(find(all, 'items.json', `(${staleItem.id})`)).toMatchObject({ status: 'converted', reason: expect.stringMatching(/^Outdated copy of a maintained entry converted/) });
    expect(find(all, 'items.json', 'homebrew-trinket')).toMatchObject({ status: 'converted', reason: expect.stringMatching(/^Your own entry \(homebrew or external\) converted/) });
    const odd = find(all, 'items.json', 'homebrew-odd')!;
    expect(odd).toMatchObject({ status: 'stays-v1', reason: expect.stringMatching(/^Your own entry .* stays v1: 1 of 1 automation source\(s\) cannot convert; rewrite it as v2 by hand/) });
    expect(odd.diagnostics!.length).toBeGreaterThan(0);
    // Every character verifies; Dane has nothing to change.
    expect(result.characters.map(item => [item.name, item.verified, item.differences])).toEqual([
      ['Dane', true, []], ['Aria', true, []], ['Bram', true, []], ['Cora', true, []]]);
    expect(result.characters.find(item => item.name === 'Dane')!.after).toBeUndefined();
    expect(result.report).toMatch(/Dry run: nothing was written\./);
    expect(result.report).toMatch(/\[NOT CONVERTED\] effects "Ward of the Lost" \(lost-1\) - This effect instance cannot convert \(owner: Q\)/);
  });
});

describe('the migration', () => {
  it('backs up every file it changes, converts, verifies, and a second run changes nothing', () => {
    const f = fixture();
    const before = dataFiles(f);
    const result = migrate(f.options);
    expect(result.blockers).toEqual([]);
    expect(result.backup).toBe(join(f.options.backups, 'automation-v2-2026-12-02T12-00-00-000Z'));
    const changed = Object.keys(before).filter(name => dataFiles(f)[name] !== before[name]).sort();
    // Task M5: items.json changes too (its outdated maintained entry and the DM's convertible homebrew entry convert).
    expect(changed).toEqual(['catalogs/items.json', 'catalogs/weapons.json', 'westmarch/sheets/aria.json', 'westmarch/sheets/bram.json', 'westmarch/sheets/cora.json']);
    expect(result.written).toHaveLength(5);
    // The backup holds the exact original bytes of every changed file, and a manifest and the report.
    const manifest = JSON.parse(readFileSync(join(result.backup!, 'manifest.json'), 'utf8')) as { files: Array<{ target: string; backup: string }> };
    expect(manifest.files).toHaveLength(5);
    for (const file of manifest.files) {
      const name = Object.keys(before).find(key => file.target.replace(/\\/g, '/').endsWith(key.replace(/^catalogs\//, 'dmmap-daggerheart/')))!;
      expect(readFileSync(join(result.backup!, file.backup), 'utf8')).toBe(before[name]);
    }
    expect(readFileSync(join(result.backup!, 'report.txt'), 'utf8')).toBe(result.report);
    // Task M5: the DM's convertible entries are v2 in the file; the unconvertible one stays v1 byte for byte.
    const items = (JSON.parse(dataFiles(f)['catalogs/items.json']) as { entries: Array<Record<string, any>> }).entries;
    const itemsBefore = (JSON.parse(before['catalogs/items.json']) as { entries: Array<Record<string, any>> }).entries;
    expect(isV2(items.find(entry => entry.id === 'homebrew-trinket')!.automation)).toBe(true);
    expect(isV2(items.find(entry => entry.id === staleItem.id)!.automation)).toBe(true);
    expect(items.find(entry => entry.id === 'homebrew-odd')!.automation).toEqual(itemsBefore.find(entry => entry.id === 'homebrew-odd')!.automation);

    const sheet = (name: string) => JSON.parse(dataFiles(f)[`westmarch/sheets/${name}.json`]) as Record<string, any>;
    const aria = sheet('aria');
    expect(isV2(aria.loadout[0].automation)).toBe(true);
    expect(aria.activeArmor.automation).toEqual(live('armor', 'gambeson-armor').automation);
    expect(aria.activeArmor.catalog.values.automation).toEqual(live('armor', 'gambeson-armor').automation);
    expect(aria.activeWeapons[0].automation).toEqual(live('weapons', staleWeapon.id).automation);
    expect(isV2(aria.carriedArmor[0].automation)).toBe(false);
    const manual = aria.effects.find((effect: Record<string, any>) => effect.id === 'manual-1');
    expect(manual).toMatchObject({ key: 'Manual override', source: MANUAL_OVERRIDE_SOURCE, manualChanges: { evasion: 1, hp: 1 } });
    expect(manual.modifiers).toBeUndefined();
    expect(aria.effects.find((effect: Record<string, any>) => effect.id === 'vitality-permanent'))
      .toMatchObject({ until: 'permanent', vitality: true, permanentGrants: [{ stat: 'stress', slots: 1, total: 0 }] });
    expect(aria.effects.find((effect: Record<string, any>) => effect.dmManaged)).toEqual(DM_EFFECT.v2);
    // Saved state is untouched: the next load seeds the v2 state from it.
    expect(aria.usage).toEqual(JSON.parse(before['westmarch/sheets/aria.json']).usage);
    expect(aria.automationState).toEqual(JSON.parse(before['westmarch/sheets/aria.json']).automationState);
    const bram = sheet('bram');
    const ariaSurge = aria.loadout.find((card: Record<string, any>) => card.name === 'Homebrew Surge');
    expect(bram.effects.find((effect: Record<string, any>) => effect.id === 'given-1'))
      .toMatchObject({ key: 'Full Surge', sourceActorId: 'aria', sourceKey: ariaSurge.instanceId, source: 'Homebrew Surge' });
    expect(bram.effects.find((effect: Record<string, any>) => effect.id === 'lost-1')).toEqual(JSON.parse(before['westmarch/sheets/bram.json']).effects[2]);
    expect(isV2(bram.activeWeapons[0].automation)).toBe(true);
    const cora = sheet('cora');
    expect(cora.features[0].automation).toBeUndefined();
    expect(cora.features[0].catalog._storedFields).toEqual(['text', 'automation']);
    expect(cora.effects.find((effect: Record<string, any>) => effect.name === 'Hidden').onlineCondition).toEqual({ id: 'hidden', iconId: 'cond_hidden', tokenId: 'tok-1' });
    const weapons = JSON.parse(dataFiles(f)['catalogs/weapons.json']) as { entries: Entry[] };
    expect(isV2(weapons.entries.find(entry => entry.id === 'dm-copy-blade')!.automation)).toBe(true);
    // Only the copy's automation text changed in the catalog file; every other byte is as it was.
    const copyIndex = weapons.entries.findIndex(entry => entry.id === 'dm-copy-blade');
    expect(dataFiles(f)['catalogs/weapons.json']).toBe(replaceAutomationTexts(before['catalogs/weapons.json'],
      [{ pointer: `/entries/${copyIndex}/automation`, automation: weapons.entries[copyIndex].automation }]));
    // Task TX3b: the copy's damage rules are labelled with its own name, as the breakdown showed it (the source name).
    expect(weapons.entries[copyIndex].automation).toEqual(JSON.parse(JSON.stringify(live('weapons', copyBase.id).automation)
      .replaceAll(`"label":${JSON.stringify(copyBase.name)}`, `"label":${JSON.stringify(`${copyBase.name} of Embers`)}`)));
    // Task M5: in items.json only the converted entries' automation texts changed.
    const itemIndex = (id: string) => items.findIndex(entry => entry.id === id);
    expect(dataFiles(f)['catalogs/items.json']).toBe(replaceAutomationTexts(before['catalogs/items.json'], ['homebrew-trinket', staleItem.id]
      .map(id => ({ pointer: `/entries/${itemIndex(id)}/automation`, automation: items[itemIndex(id)].automation }))));
    expect(items[itemIndex(staleItem.id)].automation).toEqual(live('items', staleItem.id).automation);

    // Idempotent: a second run plans no change and writes nothing (not even a backup).
    const after = dataFiles(f);
    const again = migrate({ ...f.options, now: new Date('2026-12-02T13:00:00Z') });
    expect(again.written).toEqual([]);
    expect(again.backup).toBeUndefined();
    expect(again.report).toMatch(/Nothing to change\./);
    expect(dataFiles(f)).toEqual(after);
    expect(findings(again).filter(item => item.status === 'converted' || item.status === 'followed-catalog')).toEqual([]);
    expect(readdirSync(f.options.backups)).toHaveLength(1);
  });

  it('migrates a DM catalog folder in the folder layout entry file by entry file, to the same content (task C1)', () => {
    const single = fixture();
    migrate(single.options);
    const f = fixture();
    for (const category of CATEGORIES) splitSingleFile(f.options.catalogs, category, { backup: false });
    const before = dataFiles(f);
    const result = migrate(f.options);
    expect(result.blockers).toEqual([]);
    const after = dataFiles(f);
    const changed = Object.keys(before).filter(name => after[name] !== before[name]).sort();
    // Only the converted entries' files: the DM's Customize copy, the outdated maintained entry and the convertible homebrew entry.
    expect(changed.filter(name => name.startsWith('catalogs/'))).toEqual(['catalogs/items/homebrew-trinket.json',
      `catalogs/items/${staleItem.id}.json`, 'catalogs/weapons/dm-copy-blade.json'].sort());
    expect(result.written.filter(file => file.startsWith(f.options.catalogs))).toHaveLength(3);
    for (const category of CATEGORIES)
      expect(combine(readCategoryFolder(join(f.options.catalogs, category))), category)
        .toEqual(JSON.parse(readFileSync(join(single.options.catalogs, `${category}.json`), 'utf8')));
    // Each changed entry file is backed up on its own and restores exactly.
    const restored = restore(result.backup!);
    expect(restored.skipped).toEqual([]);
    expect(dataFiles(f)).toEqual(before);
  });

  it('verifies every converted character with the browser engine: derived values, uses, pools and state are equal', () => {
    const f = fixture();
    const catalogsBefore = snapshot(f.options.catalogs);
    const result = migrate(f.options);
    for (const character of result.characters) {
      expect(character.verified, character.name).toBe(true);
      if (!character.after) continue;
      const files = (texts: Record<string, string>) => Object.entries(texts).map(([name, text]) => {
        const json = JSON.parse(text);
        return { name, path: name, text, json, category: json.category as string };
      });
      const beforeObserved = observe(JSON.parse(character.before), files(catalogsBefore), character.name);
      const afterObserved = observe(JSON.parse(character.after), files(snapshot(f.options.catalogs)), character.name);
      expect(afterObserved, character.name).toEqual(beforeObserved);
      expect(afterObserved.problems, character.name).toEqual([]);
    }
  });

  it('catches a changed derived value, use, DM use or effect counter (the comparison it verifies with)', () => {
    const f = fixture();
    const plan = planMigration(f.options);
    const files = Object.entries(snapshot(f.options.catalogs)).map(([name, text]) => {
      const json = JSON.parse(text);
      return { name, path: name, text, json, category: json.category as string };
    });
    const aria = plan.characters.find(item => item.name === 'Aria')!;
    const cora = plan.characters.find(item => item.name === 'Cora')!;
    const migrated = JSON.parse(aria.after!);
    const base = observe(migrated, files, 'Aria');
    expect(base.state).toMatchObject({ 'effect Rally Die (dm-q2-rally)': 'until scene; DM uses 1/3', 'effect Vitality (vitality-permanent)': 'until manual' });
    expect(Object.values(base.state).some(value => value.startsWith('uses 1/longRest'))).toBe(true);
    const tampered = structuredClone(migrated);
    tampered.effects.find((effect: Record<string, any>) => effect.id === 'manual-1').automation.rules[0].steps[0].value = 2;
    // The converted card seeds its use counter from the saved `usage` on load.
    tampered.usage['card:Homebrew Surge'].used = 0;
    const dm = tampered.effects.find((effect: Record<string, any>) => effect.dmManaged);
    dm.automation.rules[0].steps[0].initial = 2;
    const changes = differences(base, observe(tampered, files, 'Aria'));
    expect(changes).toEqual(expect.arrayContaining([expect.stringMatching(/^armorScore: 4 before, 5 after/),
      expect.stringMatching(/Homebrew Surge.*uses 1\/longRest.*before, uses 0\/longRest/), expect.stringMatching(/Rally Die.*DM uses 1\/3 before.*DM uses 2\/3 after/)]));
    const coraSheet = JSON.parse(cora.after!);
    const rally = coraSheet.effects.find((effect: Record<string, any>) => effect.id === 'e-rally');
    expect(observe(coraSheet, files, 'Cora').state['effect Rallied (e-rally)']).toBe('until scene; counter 2');
    rally.automation.rules[0].steps[0].initial = 1;
    expect(differences(observe(JSON.parse(cora.after!), files, 'Cora'), observe(coraSheet, files, 'Cora')))
      .toEqual(['effect Rallied (e-rally): until scene; counter 2 before, until scene; counter 1 after']);
  });

  it('restores the backup exactly, and refuses to overwrite a file changed since the migration', () => {
    const f = fixture();
    const before = dataFiles(f);
    const result = migrate(f.options);
    const bram = Object.keys(f.sheets).find(path => path.endsWith('bram.json'))!;
    writeFileSync(bram, '{"edited": true}');
    const partial = restore(result.backup!);
    expect(partial.skipped).toEqual([bram]);
    expect(partial.restored).toHaveLength(4);
    const forced = restore(result.backup!, true);
    expect(forced.skipped).toEqual([]);
    expect(dataFiles(f)).toEqual(before);
  });

  it('leaves a character whose verification differs unchanged, and stops on an unfinished sheet transaction', () => {
    const f = fixture();
    // A sheet that cannot be verified (its compact reference names an entry no catalog has) is never written.
    const cora = Object.keys(f.sheets).find(path => path.endsWith('cora.json'))!;
    const sheet = JSON.parse(readFileSync(cora, 'utf8'));
    sheet.features[0].catalog.id = 'no-such-class';
    writeFileSync(cora, JSON.stringify(sheet));
    const plan = planMigration(f.options);
    const character = plan.characters.find(item => item.name === 'Cora')!;
    expect(character.verified).toBe(false);
    expect(character.after).toBeUndefined();
    expect(character.differences[0]).toMatch(/cannot verify: Missing catalog reference classes\/no-such-class/);
    // ...and it blocks the whole run: nothing is written, not even the catalog.
    const before = dataFiles(f);
    expect(plan.blockers.join(' | ')).toMatch(/Cora.*cannot be verified.*Missing catalog reference/);
    const stopped = migrate(f.options);
    expect(stopped.written).toEqual([]);
    expect(dataFiles(f)).toEqual(before);
    writeFileSync(join(f.options.campaigns, 'westmarch', 'sheet-transfer.json'), '{}');
    const blocked = migrate(f.options);
    expect(blocked.blockers.join(' | ')).toMatch(/unfinished sheet transaction/);
    expect(blocked.written).toEqual([]);
  });

  it('resolves a sheet whose learned feature the GM removed without it, as the host does, and still refuses a missing entry', () => {
    const classes = { name: 'classes.json', path: '', text: '', category: 'classes', json: { category: 'classes', entries: [
      { id: 'bard', name: 'Bard', kind: 'class', features: [{ name: 'Song', text: 'Sing.', _catalogFeatureId: 'song-id' }] }] } };
    const link = (featureId: string) => ({ category: 'classes', id: 'bard', featureId, values: {}, _storedFields: ['text'] });
    const sheet: Record<string, any> = {
      usage: { 'feat:Gift': { used: 1, per: 'rest' }, 'feat:Gift:roll': { used: 1, per: 'rest' }, 'feat:Song': { used: 1, per: 'rest' } },
      resources: { 'Gift/notes': 2, 'Song/notes': 1 },
      automationState: { version: 1, sources: { 'feat-1': { source: { kind: 'feature', name: 'Gift' } },
        'feat-1/training:x': { source: { kind: 'training', name: 'X' } }, 'feat-2': { source: { kind: 'feature', name: 'Song' } } } },
      features: [{ name: 'Gift', instanceId: 'feat-1', catalog: link('gift-id') }, { name: 'Song', instanceId: 'feat-2', catalog: link('song-id') }],
      heritage: [], loadout: [], vault: [],
    };
    const missing = structuredClone(sheet);
    expect(resolveReferences(sheet, [classes])).toEqual(['Gift']);
    expect(sheet.features.map((row: { name: string }) => row.name)).toEqual(['Song']);
    expect(sheet.features[0].text).toBe('Sing.');
    expect(Object.keys(sheet.usage)).toEqual(['feat:Song']);
    expect(Object.keys(sheet.resources)).toEqual(['Song/notes']);
    expect(Object.keys(sheet.automationState.sources)).toEqual(['feat-2']);
    // The whole entry missing still refuses, and changes nothing.
    const before = JSON.stringify(missing);
    expect(() => resolveReferences(missing, [{ ...classes, json: { category: 'classes', entries: [] } }]))
      .toThrow(/Missing catalog reference classes\/bard/);
    expect(JSON.stringify(missing)).toBe(before);
  });

  it('blocks when no characters are found, or a campaign has sheets but no campaign.json', () => {
    const none = fixture();
    for (const path of Object.keys(none.sheets)) rmSync(path);
    expect(planMigration(none.options).blockers.join(' | ')).toMatch(/No characters found/);
    const orphan = fixture();
    rmSync(join(orphan.options.campaigns, 'northreach', 'campaign.json'));
    const result = migrate(orphan.options);
    expect(result.blockers.join(' | ')).toMatch(/Campaign northreach has 1 character sheet\(s\) but no campaign\.json/);
    expect(result.written).toEqual([]);
  });

  it('blocks on a duplicate entry id in a catalog file it would change', () => {
    const f = fixture();
    const file = join(f.options.catalogs, 'weapons.json');
    const json = JSON.parse(readFileSync(file, 'utf8')) as { entries: Entry[] };
    json.entries.push(structuredClone(json.entries.find(entry => entry.id === 'dm-copy-blade')!));
    writeFileSync(file, JSON.stringify(json, null, 1));
    const before = dataFiles(f);
    const result = migrate(f.options);
    expect(result.blockers.join(' | ')).toMatch(/weapons\.json: the entry id "dm-copy-blade" appears more than once/);
    expect(dataFiles(f)).toEqual(before);
  });

  it('refuses a restore whose backup file no longer matches the manifest, and writes through a temporary file', () => {
    const f = fixture();
    const result = migrate(f.options);
    const manifest = JSON.parse(readFileSync(join(result.backup!, 'manifest.json'), 'utf8')) as { files: Array<{ backup: string }> };
    const after = dataFiles(f);
    const backupFile = join(result.backup!, manifest.files[1].backup);
    const original = readFileSync(backupFile, 'utf8');
    writeFileSync(backupFile, `${original} `);
    expect(() => restore(result.backup!, true)).toThrow(/does not match the manifest; nothing was restored/);
    expect(dataFiles(f)).toEqual(after);
    writeFileSync(backupFile, original);
    restore(result.backup!);
    expect(Object.keys(dataFiles(f)).filter(name => name.endsWith('.migration.tmp'))).toEqual([]);
  });

  it('names the backup folder and the restore command when a write fails, and leaves no temporary file', () => {
    const f = fixture();
    // A directory where the temporary file belongs makes the first write fail (as a file the host holds open would).
    const first = Object.keys(f.sheets).find(path => path.endsWith('aria.json'))!;
    const catalogs = join(f.options.catalogs, 'weapons.json');
    mkdirSync(`${catalogs}.migration.tmp`);
    const out: string[] = [];
    expect(main([f.root], text => { out.push(text); })).toBe(1);
    expect(out.join('')).toMatch(/Migration failed:.*already written\. The backup is in .*automation-v2-.*--restore ".*automation-v2-/s);
    expect(readFileSync(first, 'utf8')).toBe(`${f.sheets[first]}${'\n'}`);
    expect(existsSync(join(f.root, 'automation-v2-migration-backups'))).toBe(true);
  });

  it('keeps an effect v1 when any source of the applier name is v1, and reports an ambiguous key', () => {
    const f = fixture();
    const bramFile = Object.keys(f.sheets).find(path => path.endsWith('bram.json'))!;
    const sheet = JSON.parse(readFileSync(bramFile, 'utf8')) as Record<string, any>;
    const oddity = sheet.loadout.find((card: Record<string, any>) => card.name === 'Homebrew Oddity');
    sheet.loadout.push({ ...structuredClone(oddity), instanceId: 'dup-oddity' });
    sheet.effects.push({ id: 'dup-1', name: 'Odd Dup', kind: 'buff', until: 'scene', source: 'Homebrew Oddity', sourceKey: 'card:Homebrew Oddity',
      modifiers: [{ stat: 'evasion', value: 1 }] });
    writeFileSync(bramFile, JSON.stringify(sheet, null, 2));
    const all = findings(planMigration(f.options));
    expect(find(all, 'Bram', 'effects "Odd Dup"')).toMatchObject({ status: 'stays-v1', reason: expect.stringMatching(/still v1/) });
  });

  it('runs from the command line: a dry run first, then the migration and a restore', () => {
    const f = fixture();
    const out: string[] = [];
    const log = (text: string) => { out.push(text); };
    expect(main(['--', f.root, '--dry-run'], log)).toBe(0);
    expect(out.join('')).toMatch(/Dry run: nothing was written\./);
    expect(main([f.root], log)).toBe(0);
    const backup = readdirSync(join(f.root, 'automation-v2-migration-backups'));
    expect(backup).toHaveLength(1);
    expect(main(['--restore', join(f.root, 'automation-v2-migration-backups', backup[0])], log)).toBe(0);
    expect(main(['--bogus'], log)).toBe(2);
  });
});

describe('convertV1EffectInstance (task Q3 rows)', () => {
  it('keeps provenance, maps the v1 source key and keeps the Manual override\'s recorded changes', () => {
    expect(convertV1EffectInstance({ id: 'e1', name: 'Bless', kind: 'buff', until: 'scene', source: 'Bless', sourceActorId: 'a2',
      sourceKey: 'card:Bless', modifiers: [{ stat: 'evasion', value: 1 }] }, { sourceKey: key => key === 'card:Bless' ? 'card-3' : undefined }))
      .toMatchObject({ key: 'Bless', id: 'e1', until: 'scene', source: 'Bless', sourceActorId: 'a2', sourceKey: 'card-3',
        automation: { rules: [{ trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: 1 }] }] } });
    expect(convertV1EffectInstance({ id: 'm', name: 'Manual override', kind: 'buff', until: 'manual', source: MANUAL_OVERRIDE_SOURCE,
      modifiers: [], manualChanges: { 'trait.Agility': -1, proficiency: 1 } })).toMatchObject({ manualChanges: { 'trait.Agility': -1, proficiency: 1 } });
  });

  it('creates a Manual override in the v2 form a converted v1 one has, and sheet edit mode keeps editing it there (task M2)', () => {
    const c = played('Edit', 'Wizard');
    c.activeArmor = armorFrom(live('armor', 'gambeson-armor'));
    const base = { evasion: c.evasion, armor: derivedStats(c).armorSlots, hp: c.hp.slots };
    setManualStat(c, 'evasion', c.evasion + 1);
    setTrackSlots(c, 'armor', derivedStats(c).armorSlots + 2);
    const manual = c.effects.find(isManualOverride)!;
    // The instance v1's edit mode would have saved, converted as the data migration converts it (task Q3).
    const v1 = { id: manual.id, name: 'Manual override', kind: 'buff', until: 'manual', source: MANUAL_OVERRIDE_SOURCE, text: manual.text,
      modifiers: [{ stat: 'armorScore', value: 2 }], manualChanges: { evasion: 1 } };
    expect(JSON.parse(JSON.stringify(manual))).toEqual(convertV1EffectInstance(v1));
    expect(derivedStats(c).armorSlots).toBe(base.armor + 2);
    setTrackSlots(c, 'armor', derivedStats(c).armorSlots - 1);
    setTrackSlots(c, 'hp', c.hp.slots + 1);
    expect(c.effects.find(isManualOverride)).toMatchObject({ key: 'Manual override', manualChanges: { evasion: 1, hp: 1 },
      automation: { rules: [{ steps: [{ type: 'modify', stat: 'armorScore', value: 1 }] }] } });
    expect(manual.modifiers).toBeUndefined();
    setTrackSlots(c, 'armor', derivedStats(c).armorSlots - 1);
    expect((manual as unknown as { automation: Automation & { rules: unknown[] } }).automation.rules).toEqual([]);
    removeManualOverride(c, c.effects.find(isManualOverride)!);
    expect(c.effects.some(isManualOverride)).toBe(false);
    expect({ evasion: c.evasion, hp: c.hp.slots, armor: derivedStats(c).armorSlots }).toEqual(base);
  });

  it('rejects what it cannot represent: an unmapped source key, recorded changes elsewhere, unknown stats and authored instance data', () => {
    const code = (value: unknown) => { try { convertV1EffectInstance(value); return 'converted'; } catch (error) { return (error as { diagnostics: Array<{ path: string }> }).diagnostics[0].path; } };
    expect(code({ id: 'e', name: 'X', kind: 'buff', sourceKey: 'feat:X' })).toBe('/effect/sourceKey');
    expect(code({ id: 'e', name: 'X', kind: 'buff', manualChanges: { hp: 1 } })).toBe('/effect/manualChanges');
    expect(code({ id: 'e', name: 'X', kind: 'buff', source: MANUAL_OVERRIDE_SOURCE, manualChanges: { luck: 1 } })).toBe('/effect/manualChanges/luck');
    expect(code({ id: 'e', key: 'X', name: 'X', kind: 'buff' })).toBe('/effect/key');
    expect(code({ id: 'e', name: 'X', kind: 'buff', hpMaintenance: 1 })).toBe('/effect/hpMaintenance');
  });
});

// Shared with the host: Q3DataMigrationTest hydrates each character's stored and migrated sheets against the converted fixture
// catalogs and checks that the host's totals are equal and match the browser's. Regenerate with
// Q3_FIXTURE_OUT=1 npx vitest run src/automation-v2/data-migration.test.ts after a converter change.
// Task Z3: a Seraph saved with the v1 class entry and held v1 Prayer Dice (as v1's rollDicePool left them on the sheet).
function seraSheet(): Record<string, any> {
  const entry = v1('classes', 'seraph');
  const c = played('Sera', 'Seraph');
  c.hope.slots = 6; c.hope.on = 2;
  c.traits = c.traits.map(trait => trait.name === 'Strength' ? { ...trait, mod: 2, spellcast: true } : trait);
  c.features = entry.features!.map((feature, i) => ({ source: 'Class feature - Seraph', name: feature.name, text: '',
    automation: structuredClone(feature.automation), catalog: { category: 'classes', id: entry.id,
      featureId: featureId(entry, feature, 'features', i), values: {} } })) as never;
  c.effects = [
    { id: 'e1', name: 'Prayer Dice 1 (4)', dicePool: 'prayer', kind: 'buff', until: 'session', counter: { value: 4, max: 4 } },
    { id: 'e2', name: 'Prayer Dice 2 (2)', dicePool: 'prayer', kind: 'buff', until: 'session', counter: { value: 2, max: 4 } },
  ] as never;
  c.usage[`feat:Prayer Dice`] = { used: 1, per: 'session' };
  return saved(c);
}

function withSera(): { f: Fixture; path: string } {
  const f = fixture();
  const path = join(f.options.campaigns, 'westmarch', 'sheets', 'sera.json');
  writeFileSync(path, `${JSON.stringify(seraSheet(), null, 2)}\n`);
  const campaign = join(f.options.campaigns, 'westmarch', 'campaign.json');
  const json = JSON.parse(readFileSync(campaign, 'utf8')) as { actors: Array<{ id: string; name: string }> };
  json.actors.push({ id: 'sera', name: 'Sera' });
  writeFileSync(campaign, JSON.stringify(json, null, 2));
  return { f, path };
}

describe('held Prayer Dice of a v1 Seraph (task Z3)', () => {
  it('migrate to usable v2 dice: verified, same faces and lifetime, and a die can still be spent for Hope', async () => {
    const { f, path } = withSera();
    const plan = planMigration(f.options);
    expect(plan.blockers).toEqual([]);
    const sera = plan.characters.find(item => item.name === 'Sera')!;
    expect(sera.differences).toEqual([]);
    expect(sera.verified).toBe(true);
    expect(sera.findings.filter(item => item.where.startsWith('effects ')).map(item => item.status)).toEqual(['converted', 'converted']);
    const result = migrate(f.options);
    expect(result.blockers).toEqual([]);
    const stored = JSON.parse(readFileSync(path, 'utf8')) as Record<string, any>;
    expect((stored.effects as Array<Record<string, any>>).map(effect => [effect.id, effect.key, effect.name, effect.until, effect.params]))
      .toEqual([['e1', 'Prayer Dice', 'Prayer Dice 1 (4)', 'session', { n: 1, value: 4 }], ['e2', 'Prayer Dice', 'Prayer Dice 2 (2)', 'session', { n: 2, value: 2 }]]);
    // Loaded as the browser loads it, the dice are v2 sources of the v2 pool: spending one for Hope commits like a freshly rolled die.
    const c = normalizeSheet(structuredClone(stored) as never, 'Sera');
    updateCharacterAutomation(c, [JSON.parse(liveCatalogText('classes')) as CompendiumFile]);
    expect(syncAutomationState(c)).toBeUndefined();
    expect(sheetSources(c).problems).toEqual([]);
    const commit = vi.fn(async (request: V2CommitRequest) => {
      for (const op of request.runs.flatMap(run => run.result.operations)) {
        if (op.type === 'removeEffect') c.effects = c.effects.filter(effect => effect.id !== op.id);
        if (op.type === 'change') c.hope.on = op.after as number;
      }
      return true;
    });
    expect(await v2RunAction(c, { commit }, { sourceKey: 'effect:e1', ruleId: 'action-hope', changed: 'Spend', rowLabel: 'Prayer Dice' })).toBe('');
    expect(commit.mock.calls[0][0].runs[0].result.operations.map(op => op.type)).toEqual(['removeEffect', 'change', 'report']);
    expect(c.hope.on).toBe(6);
    expect(c.effects.map(effect => effect.id)).toEqual(['e2']);
  });

  it('verification still catches a die whose face changed', () => {
    const { f } = withSera();
    const plan = planMigration(f.options);
    const files = Object.entries(snapshot(f.options.catalogs)).map(([name, text]) => {
      const json = JSON.parse(text);
      return { name, path: name, text, json, category: json.category as string };
    });
    const migrated = JSON.parse(plan.characters.find(item => item.name === 'Sera')!.after!);
    const base = observe(migrated, files, 'Sera');
    expect(base.state['effect Prayer Dice 1 (4) (e1)']).toBe('until session; die 4');
    const changed = structuredClone(migrated);
    changed.effects[0].params.value = 3;
    expect(differences(base, observe(changed, files, 'Sera'))).toEqual(['effect Prayer Dice 1 (4) (e1): until session; die 4 before, until session; die 3 after']);
  });
});

/** Task Z5: a caster with an active v1 Zone of Protection (Protection 3, v1's marker) and an ally holding v1's zone effect. */
function withZone(): { f: Fixture; caster: string; ally: string } {
  const f = fixture();
  const zed = played('Zed', 'Seraph');
  zed.loadout.push(link(cardFrom(v1('domain-cards', 'zone-of-protection'), zed), 'domain-cards', 'zone-of-protection'));
  zed.resources = { protection: 3 };
  zed.effects.push({ id: 'zone-act', name: 'Zone of Protection source', kind: 'buff', until: 'longRest', sourceKey: 'card:Zone of Protection',
    protectionZoneSource: true } as unknown as ActiveEffect);
  const yan = played('Yan', 'Guardian');
  yan.effects.push({ id: 'zone-1', name: 'Zone of Protection', kind: 'buff', until: 'manual', sourceActorId: 'zed', sourceKey: 'card:Zone of Protection',
    protectionZone: true, activationId: 'zone-act', requiresSourceEffect: 'Zone of Protection source',
    text: 'Reduce damage by the shared Protection value; each use increases it.',
    mitigation: [{ id: 'protection', label: 'Zone of Protection', reduce: 3, defaultOn: true, protectionZone: true }] } as unknown as ActiveEffect);
  const caster = join(f.options.campaigns, 'westmarch', 'sheets', 'zed.json');
  const ally = join(f.options.campaigns, 'westmarch', 'sheets', 'yan.json');
  writeFileSync(caster, `${JSON.stringify(saved(zed), null, 2)}\n`);
  writeFileSync(ally, `${JSON.stringify(saved(yan), null, 2)}\n`);
  const campaign = join(f.options.campaigns, 'westmarch', 'campaign.json');
  const json = JSON.parse(readFileSync(campaign, 'utf8')) as { actors: Array<{ id: string; name: string }> };
  json.actors.push({ id: 'zed', name: 'Zed' }, { id: 'yan', name: 'Yan' });
  writeFileSync(campaign, JSON.stringify(json, null, 2));
  return { f, caster, ally };
}

describe('an active v1 Zone of Protection (task Z5)', () => {
  it('ends with the migration instead of being read as remaining steps: marker, pool and allies\' zone effects, reported', () => {
    const { f, caster, ally } = withZone();
    const plan = planMigration(f.options);
    expect(plan.blockers).toEqual([]);
    const zed = plan.characters.find(item => item.name === 'Zed')!;
    const yan = plan.characters.find(item => item.name === 'Yan')!;
    expect(zed.differences).toEqual([]);
    expect(yan.differences).toEqual([]);
    expect(zed.verified && yan.verified).toBe(true);
    expect(zed.findings.filter(item => item.where.startsWith('effects ') || item.where.startsWith('pool ')).map(item => [item.where, item.status, item.reason])).toEqual([
      ['effects "Zone of Protection source" (zone-act)', 'converted', 'Active v1 Zone of Protection ended (its caster casts it again with the converted card)'],
      ['pool protection', 'converted', 'Zone of Protection\'s Protection value 3 reset to 0 with the ended zone (the converted card counts remaining steps)']]);
    expect(yan.findings.filter(item => item.where.includes('zone-1')).map(item => item.status)).toEqual(['converted']);
    expect(migrate(f.options).blockers).toEqual([]);
    const storedCaster = JSON.parse(readFileSync(caster, 'utf8')) as Record<string, any>;
    const storedAlly = JSON.parse(readFileSync(ally, 'utf8')) as Record<string, any>;
    expect(storedCaster.resources.protection).toBe(0);
    expect(storedCaster.effects).toEqual([]);
    expect(storedAlly.effects).toEqual([]);
    // The card is v2 now: a cast starts a new zone.
    expect(isV2(storedCaster.loadout[0].automation ?? live('domain-cards', 'zone-of-protection').automation)).toBe(true);
    // A second run changes nothing.
    expect(planMigration(f.options).characters.filter(item => item.after && ['Zed', 'Yan'].includes(item.name))).toEqual([]);
  });
});

/**
 * Task M2: paired Torch weapons saved with v1 automation (the shape the user's data held after the Q3 run): an unlinked torch whose
 * v1 copy only repeats the catalog's light, as the paired-equipment sync generated it from the v1 item, and one with its own light.
 */
function withTorches(): { f: Fixture; path: string } {
  const f = fixture();
  const tess = played('Tess', 'Ranger');
  const torch = live('weapons', 'torch');
  const v1Light = v1('weapons', 'torch').automation as Record<string, any>;
  const { catalog: _link, ...generated } = weaponFrom(torch);
  tess.inventory.push(link({ name: 'Torch', note: 'An ordinary torch for lighting your way.', type: 'gear', qty: 2, capped: false,
    pairedWeapon: 'torch' } as never, 'items', 'torch'));
  tess.carriedWeapons.push({ ...structuredClone(generated), automation: structuredClone(v1Light) } as never,
    { ...structuredClone(generated), automation: { ...structuredClone(v1Light), tokenLightSettings: { ...v1Light.tokenLightSettings, rangeTiles: 3 } } } as never);
  const path = join(f.options.campaigns, 'westmarch', 'sheets', 'tess.json');
  writeFileSync(path, `${JSON.stringify(saved(tess), null, 2)}\n`);
  const campaign = join(f.options.campaigns, 'westmarch', 'campaign.json');
  const json = JSON.parse(readFileSync(campaign, 'utf8')) as { actors: Array<{ id: string; name: string }> };
  json.actors.push({ id: 'tess', name: 'Tess' });
  writeFileSync(campaign, JSON.stringify(json, null, 2));
  return { f, path };
}

describe('paired Torch weapons saved with v1 automation (task M2)', () => {
  it('come out v2 in a dry run: the catalog copy for a plain torch, its own converted copy for an overridden light', () => {
    const { f, path } = withTorches();
    const before = readFileSync(path, 'utf8');
    const plan = planMigration({ ...f.options, dryRun: true });
    expect(plan.blockers).toEqual([]);
    const tess = plan.characters.find(item => item.name === 'Tess')!;
    expect(tess.verified).toBe(true);
    expect(tess.differences).toEqual([]);
    expect(tess.findings.filter(item => item.where.includes('"Torch"')).map(item => [item.where, item.status])).toEqual([
      ['carriedWeapons "Torch"', 'followed-catalog'], ['carriedWeapons "Torch"', 'converted']]);
    expect(tess.findings.some(item => item.status === 'stays-v1')).toBe(false);
    const after = JSON.parse(tess.after!) as Record<string, any>;
    const [plain, own] = after.carriedWeapons as Array<Record<string, any>>;
    expect(plain.automation).toEqual(live('weapons', 'torch').automation);
    expect(isV2(own.automation)).toBe(true);
    expect(JSON.stringify(own.automation)).toContain('"rangeTiles":3');
    // A dry run writes nothing.
    expect(readFileSync(path, 'utf8')).toBe(before);
  });

  it('come out v2 when the browser loads the sheet (paired-equipment sync), whatever light the row carries', () => {
    const { path } = withTorches();
    const c = normalizeSheet(JSON.parse(readFileSync(path, 'utf8')) as never, 'Tess');
    updateCharacterAutomation(c, CATEGORIES.map(category => JSON.parse(liveCatalogText(category)) as CompendiumFile));
    expect(c.carriedWeapons.filter(weapon => weapon.name === 'Torch').map(weapon => isV2(weapon.automation))).toEqual([true, true]);
  });
});

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/q3-data-migration.json', import.meta.url));
function fixtureContent() {
  const f = fixture();
  const result = migrate(f.options);
  const catalogs = snapshot(f.options.catalogs);
  const files = Object.entries(catalogs).map(([name, text]) => { const json = JSON.parse(text); return { name, path: name, text, json, category: json.category as string }; });
  return {
    description: 'Task Q3, written by web/src/automation-v2/data-migration.test.ts: each fixture character as stored (stored), as the one-time '
      + 'migration wrote it (migrated), and the browser\'s derived values of the migrated sheet. The Customize copy the migration converted is '
      + '"weaponCopy" (append it to weapons.json); "seraph" is a Seraph with held Prayer Dice migrated on its own. Asserted by data-migration.test.ts and Q3DataMigrationTest.',
    weaponCopy: (JSON.parse(catalogs['weapons.json']) as { entries: Entry[] }).entries.find(entry => entry.id === 'dm-copy-blade'),
    characters: result.characters.filter(character => character.after).map(character => ({ name: character.name,
      stored: JSON.parse(character.before), migrated: JSON.parse(character.after!),
      browser: observe(JSON.parse(character.after!), files, character.name).stats })),
    // Task Z3: a v1 Seraph with held Prayer Dice, migrated in its own data folder (the dice become v2 die effects).
    seraph: (() => {
      const { f: folder } = withSera();
      const sera = migrate(folder.options).characters.find(character => character.name === 'Sera')!;
      return { name: sera.name, stored: JSON.parse(sera.before), migrated: JSON.parse(sera.after!) };
    })(),
  };
}
if (process.env.Q3_FIXTURE_OUT) writeFileSync(FIXTURE, `${JSON.stringify(fixtureContent(), null, 1)}\n`);

describe('the host fixture', () => {
  it('holds what the migration writes today', () => {
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(fixtureContent())));
  });
});

describe('the party downtime grant of a held Martial Preparation (task RD3, the J5 follow-up)', () => {
  /** Eve holds the Slayer mastery's feature as the stored v1 copy; the host applies the grant only when the feature is gained. */
  function withEve(): Fixture {
    const f = fixture();
    const entry = live('classes', 'warrior-call-of-the-slayer-mastery');
    const c = played('Eve', 'Warrior');
    c.features.push({ source: 'Warrior subclass feature', name: entry.features![0].name, text: '', catalog: { category: 'classes',
      id: entry.id, featureId: featureId(entry, entry.features![0], 'features', 0), values: {} } } as never);
    const sheet = saved(c);
    const row = (sheet.features as Array<Record<string, any>>).find(item => item.name === 'Martial Preparation')!;
    row.automation = structuredClone(v1('classes', entry.id).features![0].automation);
    const path = join(f.options.campaigns, 'westmarch', 'sheets', 'eve.json');
    writeFileSync(path, `${JSON.stringify(sheet, null, 2)}\n`);
    const campaign = join(f.options.campaigns, 'westmarch', 'campaign.json');
    const json = JSON.parse(readFileSync(campaign, 'utf8')) as { actors: Array<{ id: string; name: string }> };
    json.actors.push({ id: 'eve', name: 'Eve' });
    writeFileSync(campaign, JSON.stringify(json, null, 2));
    return f;
  }

  it('records the grant effect on the sheet that already holds the feature, once', () => {
    const f = withEve();
    const plan = planMigration(f.options);
    expect(plan.blockers).toEqual([]);
    const eve = plan.characters.find(item => item.name === 'Eve')!;
    expect(eve.findings.find(item => item.where.includes('party grant'))).toMatchObject({ status: 'converted' });
    const result = migrate(f.options);
    expect(result.blockers).toEqual([]);
    const stored = JSON.parse(readFileSync(join(f.options.campaigns, 'westmarch', 'sheets', 'eve.json'), 'utf8')) as Record<string, any>;
    const grants = (stored.effects as Array<Record<string, any>>).filter(effect => effect.key === 'Martial Preparation (party)');
    expect(grants).toHaveLength(1);
    const feature = (stored.features as Array<Record<string, any>>).find(item => item.name === 'Martial Preparation')!;
    expect(grants[0]).toMatchObject({ until: 'manual', source: 'Martial Preparation', sourceActorId: 'eve', sourceKey: feature.instanceId, params: {},
      linked: { to: 'party' } });
    expect(grants[0].id).toMatch(/^watch-/);
    // A second run adds nothing.
    const again = planMigration(f.options);
    expect(again.characters.find(item => item.name === 'Eve')!.findings.some(item => item.where.includes('party grant'))).toBe(false);
  });
});
