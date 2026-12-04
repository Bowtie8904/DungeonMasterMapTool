// "I Am The Weapon": the v2 feature gives the generated weapon's +1 Evasion as the generatedWeapon step's own modifier, and the
// sheet shows that modifier as a display-only buff named and worded like the held buff the stored character carries. The sheet
// is a copy of an affected character as stored; its held buff (source "Brawler unarmed weapon") is removed, so the buff shown is
// the one the generated weapon gives.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { liveCatalogText } from '../test-support/catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { loadCompendiumFile } from '../daggerheart/catalog-loader';
import { normalizeSheet, type CharacterSheet, type Weapon } from '../daggerheart/data';
import { derivedStats, statBreakdown, syncDerived } from '../daggerheart/engine';
import { GENERATED_WEAPON_EFFECT, V1_EFFECT_SOURCE } from '../daggerheart/generated-weapon';
import { updateCharacterAutomation } from '../daggerheart/persist';
import { featureIdentity } from '../entry-editor/parts';
import { isObject } from '../core/util/json';

type Row = Record<string, any>;
const resource = (name: string) => fileURLToPath(new URL(`../../../src/test/resources/daggerheart/automation-v2/${name}`, import.meta.url));
/** The affected character as stored (with its held buff "I Am The Weapon"). */
const storedSheet = (): Row => JSON.parse(readFileSync(resource('i-am-the-weapon-v1-sheet.json'), 'utf8')) as Row;
const CATEGORIES = ['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items', 'transformations', 'weapons'];
const catalogs = CATEGORIES.map(category => ({ category, json: JSON.parse(liveCatalogText(category)) as Row }));

/** The catalog definition a stored reference links: an entry, or one of its features by its identity. */
function linkedDefinition(link: Row): Row | undefined {
  const entry = (catalogs.find(file => file.category === link.category)?.json.entries as Row[] | undefined)
    ?.find(item => isObject(item) && item.id === link.id);
  if (!entry || link.featureId === undefined) return entry;
  return (Array.isArray(entry.features) ? entry.features as Row[] : [])
    .find((feature, i) => isObject(feature) && link.featureId === featureIdentity(entry.id, feature, i));
}

/** The sheet as the host hands it out: every stored catalog reference filled from the shipped catalogs. */
function hydrate(sheet: Row): void {
  for (const list of ['features', 'heritage', 'loadout', 'vault']) for (const row of (sheet[list] ?? []) as Row[]) {
    const link = row.catalog;
    if (!isObject(link) || !Array.isArray(link._storedFields)) continue;
    const definition = linkedDefinition(link);
    if (!definition) throw new Error(`Missing catalog reference ${String(link.category)}/${String(link.id)} for ${String(row.name)}`);
    const values: Row = isObject(link.values) ? link.values : (link.values = {});
    for (const field of link._storedFields as string[]) {
      if (definition[field] !== undefined) {
        row[field] = structuredClone(definition[field]);
        values[field] = structuredClone(definition[field]);
      } else {
        delete row[field];
        delete values[field];
      }
    }
    delete link._storedFields;
  }
}

/** The sheet as the browser loads it (references resolved, compendium refresh, state sync, derived sync). */
function load(raw: Row): CharacterSheet {
  const sheet = structuredClone(raw);
  hydrate(sheet);
  const c = normalizeSheet(sheet as unknown as CharacterSheet, 'Bram');
  updateCharacterAutomation(c, catalogs.map(file => loadCompendiumFile(file.json, file.category).file));
  expect(syncAutomationState(c)).toBeUndefined();
  syncDerived(c);
  return c;
}

const weaponBuff = (c: CharacterSheet) => c.effects.filter(effect => effect.name === 'I Am The Weapon')
  .map(({ name, kind, text, until }) => ({ name, kind, text, until }));
const dagger: Weapon = { name: 'Dagger', slot: 'Primary', damageType: 'phys', trait: 'Finesse', range: 'Melee', damage: 'd8+1', hands: 1, tier: 1 };

describe('I Am The Weapon', () => {
  // The stored held buff (its name and text) and the Evasion the character had with it, 11.
  const storedEffect = (storedSheet().effects as Row[]).find(effect => effect.source === V1_EFFECT_SOURCE)!;
  const expectedEvasion = 11;
  const expectedBuff = [{ name: storedEffect.name, kind: 'buff', text: storedEffect.text, until: 'manual' }];

  it('a character without the held buff shows the same buff and exactly the same Evasion, once', () => {
    const fresh = storedSheet();
    fresh.effects = (fresh.effects as Row[]).filter(effect => effect.source !== V1_EFFECT_SOURCE);
    const c = load(fresh);
    expect(derivedStats(c).evasion).toBe(expectedEvasion);
    expect(weaponBuff(c)).toEqual(expectedBuff);
    expect(statBreakdown(c).evasion.filter(part => part.label === 'I Am The Weapon').map(part => part.value)).toEqual([1]);
    // The buff is display only: it carries no modifiers or automation, so no fold counts it.
    const buff = c.effects.find(effect => effect.id === GENERATED_WEAPON_EFFECT)!;
    expect((buff as { modifiers?: unknown }).modifiers).toBeUndefined();
    expect((buff as { automation?: unknown }).automation).toBeUndefined();
    // Equipping a real weapon ends the weapon, its +1 and its buff; unequipping brings them back.
    c.activeWeapons.push(structuredClone(dagger));
    syncDerived(c);
    expect(derivedStats(c).evasion).toBe(10);
    expect(weaponBuff(c)).toEqual([]);
    c.activeWeapons = [];
    syncDerived(c);
    expect(derivedStats(c).evasion).toBe(11);
    expect(weaponBuff(c)).toEqual(expectedBuff);
  });
});
