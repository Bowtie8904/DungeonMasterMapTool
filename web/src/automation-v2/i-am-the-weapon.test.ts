// "I Am The Weapon" after the one-time data migration (task Q3 follow-up). v1 kept the generated weapon's +1 Evasion as a held
// buff effect (source "Brawler unarmed weapon"); the v2 feature gives it as the generatedWeapon step's own modifier. The migration
// converts the held buff into a v2 effect instance, which the browser drops on load (the v2 step gives the +1 instead); until now
// nothing showed the buff afterwards. The sheet now shows the v2 weapon's modifiers as a display-only buff with v1's name, kind and
// text, on a migrated and on a freshly built character. The sheet is a copy of an affected character as it was stored before the
// migration. Host parity: IAmTheWeaponHostTest reads i-am-the-weapon-host.json, which this file writes (I_AM_THE_WEAPON_FIXTURE=1)
// and checks.
import { cpSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { afterAll, describe, expect, it, vi } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { loadCompendiumFile } from '../daggerheart/catalog-loader';
import { normalizeSheet, type CharacterSheet, type Weapon } from '../daggerheart/data';
import { derivedStats, statBreakdown, syncDerived } from '../daggerheart/engine';
import { GENERATED_WEAPON_EFFECT, V1_EFFECT_SOURCE } from '../daggerheart/generated-weapon';
import { updateCharacterAutomation } from '../daggerheart/persist';
import { planMigration, resolveReferences, type MigrationOptions } from './data-migration';
import { CATALOG_DIRECTORY } from './rewrite-catalogs';

vi.setConfig({ testTimeout: 120_000 });

type Row = Record<string, any>;
const resource = (name: string) => fileURLToPath(new URL(`../../../src/test/resources/daggerheart/automation-v2/${name}`, import.meta.url));
const HOST_FIXTURE = resource('i-am-the-weapon-host.json');
/** The affected character as stored before the migration (v1 held buff "I Am The Weapon"). */
const storedSheet = (): Row => JSON.parse(readFileSync(resource('i-am-the-weapon-v1-sheet.json'), 'utf8')) as Row;
const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'];
const catalogFiles = (text: (category: string) => string) => CATEGORIES.map(category => {
  const raw = text(category);
  return { name: `${category}.json`, path: `${category}.json`, text: raw, json: JSON.parse(raw) as Row, category };
});
const v2Catalogs = catalogFiles(liveCatalogText);
const v1Catalogs = catalogFiles(v1CatalogText);

/** The sheet as the browser loads it (references resolved, compendium refresh, state sync, derived sync). */
function load(raw: Row, catalogs: typeof v2Catalogs): CharacterSheet {
  const sheet = structuredClone(raw);
  resolveReferences(sheet, catalogs as never);
  const c = normalizeSheet(sheet as unknown as CharacterSheet, 'Bram');
  updateCharacterAutomation(c, catalogs.map(file => loadCompendiumFile(file.json, file.category).file));
  expect(syncAutomationState(c)).toBeUndefined();
  syncDerived(c);
  return c;
}

/** The sheet as the host holds it after its catalog hydration, before any browser sync. */
function hydrated(raw: Row): Row {
  const sheet = structuredClone(raw);
  resolveReferences(sheet, v2Catalogs as never);
  return sheet;
}

const roots: string[] = [];
afterAll(() => {
  for (const root of roots) {
    try { rmSync(root, { recursive: true, force: true, maxRetries: 10, retryDelay: 100 }); } catch { /* left in the OS temp folder */ }
  }
});

/** Plans the migration of a data folder holding only this sheet (with the shipped catalogs); returns the character's plan. */
function migrated(sheet: Row) {
  const root = mkdtempSync(join(tmpdir(), 'dmmt-iatw-'));
  roots.push(root);
  const catalogs = join(root, 'dmmap-daggerheart');
  mkdirSync(catalogs, { recursive: true });
  for (const category of CATEGORIES) cpSync(join(CATALOG_DIRECTORY, `${category}.json`), join(catalogs, `${category}.json`));
  const campaigns = join(root, 'dmmap-campaigns');
  mkdirSync(join(campaigns, 'camp', 'sheets'), { recursive: true });
  writeFileSync(join(campaigns, 'camp', 'campaign.json'), JSON.stringify({ id: 'camp', name: 'Camp', system: 'Daggerheart',
    actors: [{ id: 'bram', name: 'Bram' }], players: [] }));
  writeFileSync(join(campaigns, 'camp', 'sheets', 'bram.json'), `${JSON.stringify(sheet, null, 2)}\n`);
  const options: MigrationOptions = { campaigns, catalogs, backups: join(root, 'backups'), now: new Date('2026-12-03T12:00:00Z') };
  const plan = planMigration(options);
  expect(plan.blockers).toEqual([]);
  return plan.characters.find(item => item.name === 'Bram')!;
}

const weaponBuff = (c: CharacterSheet) => c.effects.filter(effect => effect.name === 'I Am The Weapon')
  .map(({ name, kind, text, until }) => ({ name, kind, text, until }));
const dagger: Weapon = { name: 'Dagger', slot: 'Primary', damageType: 'phys', trait: 'Finesse', range: 'Melee', damage: 'd8+1', hands: 1, tier: 1 };

describe('I Am The Weapon after the data migration', () => {
  const v1 = load(storedSheet(), v1Catalogs);
  const v1Effect = (storedSheet().effects as Row[]).find(effect => effect.source === V1_EFFECT_SOURCE)!;

  it('v1 gives the held buff and +1 Evasion (the reference)', () => {
    expect(derivedStats(v1).evasion).toBe(11);
    expect(weaponBuff(v1)).toEqual([{ name: v1Effect.name, kind: 'buff', text: v1Effect.text, until: 'manual' }]);
  });

  it('a freshly built v2 character gives v1\'s buff and exactly v1\'s Evasion, once', () => {
    const fresh = storedSheet();
    fresh.effects = (fresh.effects as Row[]).filter(effect => effect.source !== V1_EFFECT_SOURCE);
    const c = load(fresh, v2Catalogs);
    expect(derivedStats(c).evasion).toBe(derivedStats(v1).evasion);
    expect(weaponBuff(c)).toEqual(weaponBuff(v1));
    expect(statBreakdown(c).evasion.filter(part => part.label === 'I Am The Weapon').map(part => part.value)).toEqual([1]);
    // The buff is display only: it carries no modifiers or automation, so no fold counts it.
    const buff = c.effects.find(effect => effect.id === GENERATED_WEAPON_EFFECT)!;
    expect(buff.modifiers).toBeUndefined();
    expect((buff as { automation?: unknown }).automation).toBeUndefined();
    // Equipping a real weapon ends the weapon, its +1 and its buff, as in v1; unequipping brings them back.
    c.activeWeapons.push(structuredClone(dagger));
    syncDerived(c);
    expect(derivedStats(c).evasion).toBe(10);
    expect(weaponBuff(c)).toEqual([]);
    c.activeWeapons = [];
    syncDerived(c);
    expect(derivedStats(c).evasion).toBe(11);
    expect(weaponBuff(c)).toEqual(weaponBuff(v1));
  });

  it('the migrated sheet, once loaded, shows v1\'s buff with exactly v1\'s Evasion (the converted mirror is replaced, not added)', () => {
    const plan = migrated(storedSheet());
    expect(plan.verified).toBe(true);
    const c = load(JSON.parse(plan.after!) as Row, v2Catalogs);
    expect(derivedStats(c).evasion).toBe(derivedStats(v1).evasion);
    expect(weaponBuff(c)).toEqual(weaponBuff(v1));
    expect(c.effects.some(effect => effect.source === V1_EFFECT_SOURCE)).toBe(false);
    // Saving and loading again keeps one buff in place.
    const again = load(JSON.parse(JSON.stringify(c)) as Row, v2Catalogs);
    expect(again.effects).toEqual(c.effects);
  });

  it('keeps the host fixture equal to what the migration and the browser produce today', () => {
    expect(JSON.parse(readFileSync(HOST_FIXTURE, 'utf8'))).toEqual(JSON.parse(hostFixtureText()));
  });
});

/** Host parity cases: the sheet the host holds and the browser's Evasion for it. */
function hostFixture() {
  const written = JSON.parse(migrated(storedSheet()).after!) as Row;
  const saved = load(written, v2Catalogs);
  const armed = load(written, v2Catalogs);
  armed.activeWeapons.push(structuredClone(dagger));
  syncDerived(armed);
  const cases = [
    { name: 'migrated, as written (not opened in the browser since)', sheet: hydrated(written), evasion: derivedStats(saved).evasion },
    { name: 'as the browser saves it (with the display-only buff)', sheet: JSON.parse(JSON.stringify(saved)) as Row, evasion: derivedStats(saved).evasion },
    { name: 'a real weapon is active', sheet: JSON.parse(JSON.stringify(armed)) as Row, evasion: derivedStats(armed).evasion },
  ];
  return { description: 'Written by web/src/automation-v2/i-am-the-weapon.test.ts (I_AM_THE_WEAPON_FIXTURE=1) from a copy of an affected '
    + 'character (i-am-the-weapon-v1-sheet.json) migrated with the shipped catalogs: the sheet the host holds and the browser\'s Evasion. '
    + 'Asserted by IAmTheWeaponHostTest.', cases };
}
const hostFixtureText = () => `${JSON.stringify(hostFixture(), null, 1)}\n`;
if (process.env.I_AM_THE_WEAPON_FIXTURE === '1') writeFileSync(HOST_FIXTURE, hostFixtureText());
