import { describe, expect, it } from 'vitest';
import { testCatalog, testRulesData } from '../test-support/test-catalogs';
import { emptyCharacter, normalizeSheet } from './data';
import { updateCharacterAutomation } from './persist';
import { buildCharacter, creationProblems, emptyChoices } from './rules';

// A subclass whose foundation declares the optional enum state `element` (the Sorcerer's Elemental Origin does) asks for the
// element at creation. The test subclass "Test Class: Elemental Path" declares it.
describe('creation element choice', () => {
  it('validates, saves and reloads the creation element', () => {
    const d = testRulesData();
    const choices = { ...emptyChoices(), className: 'Test Class', subclass: 'Test Class: Elemental Path' };
    expect(creationProblems(d, choices)).toContain('Choose your Elementalist element.');
    choices.element = 'Lightning';
    expect(creationProblems(d, choices)).not.toContain('Choose your Elementalist element.');
    expect(creationProblems(d, { ...choices, subclass: 'Test Class: Test Path', element: undefined })).not.toContain('Choose your Elementalist element.');
    const testing = emptyCharacter('Elementalist');
    testing.testingCharacter = true;
    const c = buildCharacter(d, choices, testing);
    expect(c.element).toBe('Lightning');
    updateCharacterAutomation(c, [testCatalog('classes')]);
    expect(normalizeSheet(JSON.parse(JSON.stringify(c)), c.name).element).toBe('Lightning');
  });
});
