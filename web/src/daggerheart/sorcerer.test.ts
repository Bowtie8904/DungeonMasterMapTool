import { v1CatalogText } from '../catalog-fixtures';
import { describe, expect, it } from 'vitest';
import type { CompendiumFile } from './compendium';
import { emptyCharacter, normalizeSheet } from './data';
import { updateCharacterAutomation } from './persist';
import { buildCharacter, creationProblems, emptyChoices, type RulesData } from './rules';

const catalog: CompendiumFile = JSON.parse(v1CatalogText('classes'));

// The v1 Sorcerer actions, triggers, roll options and dialogs were retired (task M2); v2 coverage lives in the v2 suites.
describe('Sorcerer creation', () => {
  it('validates, saves and reloads the creation element', () => {
    const d: RulesData = { classes: catalog.entries, ancestries: [], communities: [], transformations: [],     cards: [], armor: [], consumables: [],
          weapons: JSON.parse(v1CatalogText('weapons')).entries,
          items: JSON.parse(v1CatalogText('items')).entries };
    const choices = { ...emptyChoices(), className: 'Sorcerer', subclass: 'Sorcerer: Elemental Origin' };
    expect(creationProblems(d, choices)).toContain('Choose your Elementalist element.');
    choices.element = 'Lightning';
    expect(creationProblems(d, choices)).not.toContain('Choose your Elementalist element.');
    const testing = emptyCharacter('Sorcerer');
    testing.testingCharacter = true;
    const c = buildCharacter(d, choices, testing);
    expect(c.element).toBe('Lightning');
    updateCharacterAutomation(c, [catalog]);
    expect(normalizeSheet(JSON.parse(JSON.stringify(c)), c.name).element).toBe('Lightning');
  });
});
