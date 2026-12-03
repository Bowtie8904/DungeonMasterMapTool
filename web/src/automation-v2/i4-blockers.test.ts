// I4 / I4b: the Slayer and dice-selection fields. I4b delivered selectDice, rollModifier.diceResource and
// outgoingDamage.rerollBelow, so every I4 row of the real catalogs converts on its own. This pins that, and pins the other
// owners' fields that still keep some of the target entries v1, so a change in either is noticed and the rows are revisited.
import { describe, expect, it } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
import { loadCatalogSources } from './catalog';
import { convertV1Catalog } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { INVENTORY } from './inventory';

type Category = 'classes' | 'consumables' | 'domain-cards';
type Row = Record<string, unknown>;

/** Every object of the entry (at any depth) that declares `field`. */
function carriers(value: unknown, field: string, found: Row[] = []): Row[] {
  if (Array.isArray(value)) value.forEach(item => carriers(item, field, found));
  else if (value && typeof value === 'object') {
    if (field in value) found.push(value as Row);
    Object.values(value).forEach(item => carriers(item, field, found));
  }
  return found;
}

function entryOf(file: string, id: string): Row {
  return (JSON.parse(v1CatalogText(file)).entries as Row[]).find(item => item.id === id)!;
}

function convertRow(file: string, category: Category, id: string, field: string, list: 'rollOptions' | 'rollTriggers'): string {
  const rows = carriers(entryOf(file, id), field);
  expect(rows.length, `${id} declares ${field}`).toBeGreaterThan(0);
  try {
    convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
      entries: [{ id: 'x', name: 'X', automation: { [list]: rows.map(row => {
        // Only the rows themselves: endEffect names an effect the trimmed entry no longer applies, which is not an I4 field.
        const { endEffect: _ended, ...rest } = row;
        return rest;
      }) } }] });
  } catch (error) {
    if (error instanceof CatalogValidationError) return error.diagnostics[0].message;
    throw error;
  }
  return 'converted';
}

describe('I4 blockers', () => {
  it.each([
    ['classes.json', 'classes', 'warrior-call-of-the-slayer-foundation', 'diceResource', 'rollOptions'],
    ['classes.json', 'classes', 'warrior-call-of-the-slayer-mastery', 'diceResource', 'rollOptions'],
    ['classes.json', 'classes', 'warrior-call-of-the-slayer-specialization', 'rerollResourceDice', 'rollTriggers'],
    ['classes.json', 'classes', 'warlock-pact-of-the-wrathful-mastery', 'damageDice', 'rollTriggers'],
    ['classes.json', 'classes', 'sorcerer-primal-origin-foundation', 'damageDice', 'rollTriggers'],
    ['classes.json', 'classes', 'sorcerer', 'damageDice', 'rollTriggers'],
    ['classes.json', 'classes', 'druid', 'rerollBelowProficiency', 'rollOptions'],
    ['consumables.json', 'consumables', 'foraged-charm', 'rerollAnyDie', 'rollTriggers'],
    ['domain-cards.json', 'domain-cards', 'not-good-enough', 'damageDiceBelow', 'rollTriggers'],
  ] as const)('%s %s: the rows declaring %s convert (I4b)', (file, category, id, field, list) => {
    expect(convertRow(file, category, id, field, list)).toBe('converted');
  });

  it.each([
    // [file, entry, the first unconverted field, its inventory owner]
    // I8 converted hopeReward; the pool's session reset (ResourceDef.session, L2) still holds the foundation.
    ['classes.json', 'warrior-call-of-the-slayer-foundation', 'session', 'L2'],
  ] as const)('%s %s stays v1 for %s (owner %s), not for an I4 field', (file, id, field, owner) => {
    const raw = JSON.parse(v1CatalogText(file)) as Row;
    const { legacy } = loadCatalogSources({ ...raw, entries: [entryOf(file, id)] });
    expect(legacy.length).toBeGreaterThan(0);
    expect(legacy[0].diagnostics[0].message).toBe(`Unsupported v1 field "${field}"; no lossless conversion is defined`);
    expect(legacy.flatMap(source => source.owners)).toContain(owner);
  });

  it('converts the I4 entries that no other owner holds', () => {
    for (const [file, id] of [['classes.json', 'sorcerer-primal-origin-foundation'], ['classes.json', 'warrior-call-of-the-slayer-specialization'],
      // Task K4 converted partyDowntime: Martial Preparation converts (it stays v1 by a hold-back rule, see k4-party-downtime.test.ts).
      ['classes.json', 'warrior-call-of-the-slayer-mastery'],
      // Fearsome Attack's card: I2 converted Deathless Embrace's patronDice.
      ['classes.json', 'warlock-pact-of-the-wrathful-mastery'],
      ['consumables.json', 'foraged-charm'], ['domain-cards.json', 'not-good-enough'],
      // Volatile Magic: J4 converted the sorcerer class entry's channelRawPower.
      ['classes.json', 'sorcerer'],
      // Task J1 converted the Beastform rows and K1 Help an Ally; L2c the Armored Sentry form's Retracted Shell mitigation effect;
      // G3x Cannonball's featureAction (an effect-granted feature's action inside a Beastform).
      ['classes.json', 'druid']] as const) {
      const raw = JSON.parse(v1CatalogText(file)) as Row;
      expect(loadCatalogSources({ ...raw, entries: [entryOf(file, id)] }).legacy, id).toEqual([]);
    }
  });

  it('marks every I4 field as converted by task I', () => {
    for (const field of ['RollOption.rerollBelow', 'RollOption.rerollBelowProficiency', 'RollOption.diceResource', 'RollTrigger.damageDice',
      'RollTrigger.damageDiceBelow', 'RollTrigger.rerollAnyDie', 'RollTrigger.rerollResourceDice']) {
      expect(INVENTORY[field].converts, field).toBe(true);
      expect(INVENTORY[field].convertedBy, field).toBe('I');
    }
  });
});
