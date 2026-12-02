// I4: the Slayer and dice-selection fields stay v1 until the primitives named in the inventory notes exist. This pins the
// blockers on the real catalog rows, so a conversion that starts to work (or fails differently) is noticed and the
// inventory rows are revisited. See the I4 notes in inventory.ts.
import { describe, expect, it } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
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

function convertRow(file: string, category: Category, id: string, field: string, list: 'rollOptions' | 'rollTriggers'): string {
  const entry = (JSON.parse(v1CatalogText(file)).entries as { id: string }[]).find(item => item.id === id);
  const rows = carriers(entry, field);
  expect(rows.length, `${id} declares ${field}`).toBeGreaterThan(0);
  try {
    convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category,
      entries: [{ id: 'x', name: 'X', automation: { [list]: [rows[0]] } }] });
  } catch (error) {
    if (error instanceof CatalogValidationError) return error.diagnostics[0].message;
    throw error;
  }
  return 'converted';
}

const I4_FIELDS = 'diceResource|rerollBelow|rerollBelowProficiency|rerollResourceDice|rerollAnyDie|damageDice|damageDiceBelow';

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
  ] as const)('%s %s: %s declares %s, which is rejected', (file, category, id, field, list) => {
    // The row's first unsupported field: any I4 field may lead, since the check runs in the row's own key order.
    expect(convertRow(file, category, id, field, list))
      .toMatch(new RegExp(`^Unsupported v1 field "(?:${I4_FIELDS})"; no lossless conversion is defined$`));
  });

  it('names the I4 blocker on every unconverted field of the row', () => {
    for (const field of ['RollOption.rerollBelow', 'RollOption.rerollBelowProficiency', 'RollOption.diceResource', 'RollTrigger.damageDice',
      'RollTrigger.damageDiceBelow', 'RollTrigger.rerollAnyDie', 'RollTrigger.rerollResourceDice']) {
      expect(INVENTORY[field].converts, field).toBe(false);
      expect(INVENTORY[field].note, field).toContain('(I4)');
    }
  });
});
