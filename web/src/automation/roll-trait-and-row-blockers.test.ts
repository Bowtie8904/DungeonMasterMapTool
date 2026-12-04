// Runtime semantics of a chosen roll trait (the `rollTrait` step) and of the leading `require` blockers of a roll option.
import { describe, expect, it } from 'vitest';
import { sheetContext } from '../daggerheart/automation/dispatch';
import { emptyCharacter } from '../daggerheart/data';
import { runRule, type RuntimeSource } from './runtime';
import { emptyBeforeRollFold, foldBeforeRoll, ruleBlocker } from '../daggerheart/automation/surfaces';
import type { Automation, Rule, Step } from './schema';
import { loadCatalogSources } from './catalog';
import FIXTURES from '../test-support/fixtures/automation/roll-trait-and-row-blockers.json';
import { notEnoughTrackText } from '../daggerheart/texts';

/** A fresh copy of a frozen automation block. */
const block = (name: keyof typeof FIXTURES): Automation => structuredClone(FIXTURES[name]) as unknown as Automation;
const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;
const source = (automation: Automation): RuntimeSource => ({ key: 'd2a:host', kind: 'feature', id: 'host', name: 'Host', category: 'classes', automation });
const damage = { kind: 'damage', tags: ['damage'], weapon: true, magic: false, weaponName: 'Sword', weaponRange: 'Melee', ownWeapon: true,
  damageSource: '', spellCard: '', spellDomain: '' };
const attack = { ...damage, kind: 'action', tags: ['trait:Strength', 'attack', 'action'] };

function sheet(setup: (c: ReturnType<typeof emptyCharacter>) => void = () => undefined) {
  const c = emptyCharacter('Hero');
  c.hope.on = 3; c.stress.slots = 6; c.stress.on = 2;
  setup(c);
  return c;
}

describe('chosen roll trait', () => {
  it('runs rollTrait with the chosen trait, and fails visibly on a value that is no trait', async () => {
    const automation = block('swapTrait');
    const c = sheet();
    const ctx = (choice: string) => ({ ...sheetContext(c), interactions: { choose: () => [choice] } });
    const ok = await runRule(ctx('Finesse'), source(automation), 'option-swap', { roll: attack });
    expect(ok.status).toBe('completed');
    if (ok.status === 'completed') {
      const fold = emptyBeforeRollFold();
      expect(foldBeforeRoll(fold, ok.operations, 'Swap', true)).toBeUndefined();
      expect(fold.trait).toBe('Finesse');
    }
    const bad = block('swapTrait');
    (rule(bad, 'option-swap').steps[1] as Extract<Step, { type: 'rollTrait' }>).trait = 'Luck';
    const failed = await runRule(ctx('Finesse'), source(bad), 'option-swap', { roll: attack });
    expect(failed.status).toBe('failed');
    if (failed.status === 'failed') expect(failed.diagnostics[0].message).toBe('rollTrait must evaluate to a trait name');
  });

  it('keeps the first selected rollTrait', () => {
    const fold = emptyBeforeRollFold();
    foldBeforeRoll(fold, [{ type: 'rollTrait', source: 'a', trait: 'Presence' }, { type: 'rollTrait', source: 'b', trait: 'Agility' }], 'Swap', true);
    expect(fold.trait).toBe('Presence');
  });

  it('rejects rollTrait outside a before-roll rule with a validation diagnostic', () => {
    const catalog = { format: 'dmmap-daggerheart', version: 2, category: 'classes', label: 'x', entries: [{ id: 'host', name: 'Host',
      automation: { rules: [{ id: 'use', label: 'Use', trigger: { type: 'action' }, steps: [{ type: 'rollTrait', trait: 'Agility' }] }] } }] };
    expect(() => loadCatalogSources(catalog)).toThrow(/rollTrait requires a before-roll trigger/);
  });
});

describe('row blockers (leading require steps)', () => {
  it('reports a leading blocker before an unpayable cost, and the first failing one', async () => {
    const automation = block('blockedOption');
    const test = async (hope: number) => ruleBlocker(sheetContext(sheet(c => { c.hope.on = hope; })), source(automation), rule(automation, 'option-blocked'), { roll: damage });
    expect(await test(0)).toBe('Not enough Hope');
    expect(await test(2)).toBe('Choose this move in the rest dialog');
  });

  it('reads actor.hasSpellcast from the sheet: a Spellcast trait of 0 still counts', async () => {
    const automation = block('spellcastOption');
    const check = async (setup: (c: ReturnType<typeof emptyCharacter>) => void) =>
      ruleBlocker(sheetContext(sheet(setup)), source(automation), rule(automation, 'option-cast'), { roll: attack });
    expect(await check(() => undefined)).toBe('No Spellcast trait is available');
    expect(await check(c => { c.traits.find(trait => trait.name === 'Knowledge')!.spellcast = true; })).toBeUndefined();
  });

  it('keeps the allResourceDice pool guard behind the uses and cost blockers', async () => {
    const automation = block('allResourceDice');
    const blocker = await ruleBlocker(sheetContext(sheet(), { sources: [source(automation)] }), source(automation), rule(automation, 'option-all'), { roll: damage });
    expect(blocker).toBe(notEnoughTrackText('stress'));
  });
});
