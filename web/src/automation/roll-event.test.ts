import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, type DomainCard, type Weapon } from '../daggerheart/data';
import { rollSourceFor } from '../daggerheart/roll-source';
import { selectedWeapon, sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { checkRollContext } from './evaluate';
import { rollEventContext, rollEventData, rollKind } from './roll-event';

const weapon = (overrides: Partial<Weapon> = {}): Weapon => ({ name: 'Longbow', slot: 'Primary', trait: 'Agility',
  damageType: 'phys', damage: '1d8+3', range: 'Very Far', hands: 2, tier: 1, ...overrides });

describe('roll-event producer', () => {
  it('derives the roll kind from tags with damage, reaction and action precedence', () => {
    expect(rollKind(['damage', 'reaction', 'action'])).toBe('damage');
    expect(rollKind(['reaction', 'action'])).toBe('reaction');
    expect(rollKind(['trait:Agility', 'action'])).toBe('action');
    expect(rollKind(['trait:Agility'])).toBe('plain');
  });

  it('fills every before-roll field from a weapon roll', () => {
    expect(rollEventContext({ kind: 'action', tags: ['attack', 'action'], damageSource: 'Ignored',
      weapon: { name: 'Longbow', range: 'Very Far', damageType: 'phys', own: true } })).toEqual({
      kind: 'action', tags: ['attack', 'action'], weapon: true, magic: false, weaponName: 'Longbow', weaponRange: 'Very Far',
      ownWeapon: true, damageSource: '', spellCard: '', spellDomain: '', attackOutcome: '' });
  });

  it('carries the outcome of the attack a damage roll follows, and nothing on other rolls', () => {
    const weapon = { name: 'Longbow', range: 'Very Far', damageType: 'phys', own: true };
    expect(rollEventContext({ kind: 'damage', tags: ['damage'], weapon, attackOutcome: 'hope' }).attackOutcome).toBe('hope');
    expect(rollEventContext({ kind: 'damage', tags: ['damage'], weapon, attackOutcome: 'critical' }).attackOutcome).toBe('critical');
    expect(rollEventContext({ kind: 'damage', tags: ['damage'], weapon }).attackOutcome).toBe('');
    expect(rollEventContext({ kind: 'action', tags: ['attack'], weapon, attackOutcome: 'hope' }).attackOutcome).toBe('');
    expect(() => checkRollContext({ ...rollEventContext({ kind: 'plain', tags: [] }), attackOutcome: 'hope' }, 'roll')).toThrow(/damage roll/);
    expect(() => checkRollContext({ ...rollEventContext({ kind: 'damage', tags: ['damage'] }), attackOutcome: 'maybe' }, 'roll')).toThrow(/hope, fear, critical/);
  });

  it('reports magic from magic tags or an own magic weapon, but not from a companion weapon', () => {
    const magic = (tags: string[], own: boolean, damageType = 'magic') =>
      rollEventContext({ kind: 'damage', tags, weapon: { name: 'Staff', range: 'Far', damageType, own } }).magic;
    expect(magic(['damage'], true)).toBe(true);
    expect(magic(['damage'], false)).toBe(false);
    expect(magic(['damage', 'magicdamage'], false, 'phys')).toBe(true);
    expect(magic(['damage', 'spelldamage'], false, 'phys')).toBe(true);
    expect(magic(['damage'], true, 'phys')).toBe(false);
  });

  it('sets the damage source only for damage rolls and the spell card pair only when both parts are known', () => {
    const damage = rollEventContext({ kind: 'damage', tags: ['damage', 'spelldamage'], damageSource: 'Book of Ava',
      spellCard: { id: 'book-of-ava', domain: 'Codex' } });
    expect(damage).toMatchObject({ weapon: false, magic: true, weaponName: '', weaponRange: '', ownWeapon: false,
      damageSource: 'Book of Ava', spellCard: 'book-of-ava', spellDomain: 'Codex' });
    expect(rollEventContext({ kind: 'action', tags: ['action'], damageSource: 'Book of Ava' }).damageSource).toBe('');
    expect(rollEventContext({ kind: 'action', tags: ['spellcast'], spellCard: { id: 'book-of-ava', domain: '' } }))
      .toMatchObject({ spellCard: '', spellDomain: '' });
  });

  it('adds Duality, outcome, success and dice fields after the roll', () => {
    const context = rollEventContext({ kind: 'action', tags: ['action'] });
    const dice = [{ face: 7, sides: 12, kept: true, source: 'Hope die', pool: 'hope' }];
    expect(rollEventData(context, { total: 14, duality: { hope: 7, fear: 4 }, difficulty: 13, dice })).toEqual({
      ...context, total: 14, hasDuality: true, hope: 7, fear: 4, critical: false, outcome: 'hope', successKnown: true,
      success: true, difficulty: 13, dice });
    expect(rollEventData(context, { total: 9, duality: { hope: 2, fear: 5 }, difficulty: 10 }))
      .toMatchObject({ outcome: 'fear', critical: false, successKnown: true, success: false, difficulty: 10, dice: [] });
    expect(rollEventData(context, { total: 8, duality: { hope: 4, fear: 4 }, difficulty: 15 }))
      .toMatchObject({ outcome: 'hope', critical: true, success: true });
    expect(rollEventData(context, { total: 30, duality: { hope: 9, fear: 3 } }))
      .toMatchObject({ successKnown: false, success: false, difficulty: 0 });
    expect(rollEventData(rollEventContext({ kind: 'damage', tags: ['damage'] }), { total: 11 })).toMatchObject({
      total: 11, hasDuality: false, hope: 0, fear: 0, critical: false, outcome: '', successKnown: false, success: false });
  });

  it('rejects inconsistent producer input instead of inventing identity', () => {
    expect(() => rollEventData(rollEventContext({ kind: 'action', tags: [] }), { total: Number.NaN })).toThrow();
  });
});

describe('sheet roll events', () => {
  it('describes the selected own weapon after its profile and identifies its slot and instance', () => {
    const c = emptyCharacter('Hero');
    c.activeWeapons = [weapon({ name: 'Versatile Spear', slot: 'Secondary', range: 'Melee', instanceId: 'weapon-1' })];
    const profiled = { ...c.activeWeapons[0], profile: 'Versatile', range: 'Very Close', damageType: 'magic' as const };
    const event = sheetRollEvent(c, { tags: ['damage', 'magicdamage', 'weaponProfile:Versatile'], weapon: profiled,
      rollSource: rollSourceFor(c, 'weapon:Versatile Spear') }, 'hero');
    expect(event.roll).toEqual({ kind: 'damage', tags: ['damage', 'magicdamage', 'weaponProfile:Versatile'], weapon: true, magic: true,
      weaponName: 'Versatile Spear', weaponRange: 'Very Close', ownWeapon: true, damageSource: 'Versatile Spear', spellCard: '', spellDomain: '', attackOutcome: '' });
    expect(event.meta).toEqual({ actor: 'hero', weapon: { slot: 'secondary', source: 'weapon-1' } });
  });

  it('marks companion and feature weapon profiles as not own and gives them no weapon slot', () => {
    const c = emptyCharacter('Hero');
    for (const generated of ['companion', 'feature']) {
      const event = sheetRollEvent(c, { tags: ['damage'], weapon: weapon({ name: 'Bite', generated, damageType: 'magic' }) });
      expect(event.roll).toMatchObject({ weapon: true, ownWeapon: false, magic: false, weaponName: 'Bite' });
      expect(event.meta).toEqual({ actor: 'self' });
    }
    expect(selectedWeapon(weapon({ generated: 'replacement' })).own).toBe(true);
  });

  it('identifies the casting domain card from card tags, spell sources and grimoire spells', () => {
    const c = emptyCharacter('Caster');
    const card = (name: string, extra: Partial<DomainCard> = {}): DomainCard => ({ level: 1, domain: 'Arcana', type: 'Spell', name,
      text: '', recall: 0, catalog: { category: 'domain-cards', id: name.toLowerCase().replace(/ /g, '-'), values: {} }, ...extra });
    c.loadout = [card('Rune Ward'), card('Book of Ava', { domain: 'Codex', type: 'Grimoire', spells: [{ name: 'Power Push', text: '' }] })];
    syncAutomationState(c);
    expect(sheetRollEvent(c, { tags: ['spellcast', 'trait:Instinct', 'card:Rune Ward'] }).roll)
      .toMatchObject({ kind: 'plain', spellCard: 'rune-ward', spellDomain: 'Arcana' });
    expect(sheetRollEvent(c, { tags: ['spellcast', 'featureAction:card:Rune Ward:ward'] }).roll)
      .toMatchObject({ spellCard: 'rune-ward', spellDomain: 'Arcana' });
    const spell = sheetRollEvent(c, { tags: ['damage', 'spelldamage'], rollSource: rollSourceFor(c, 'card:Book of Ava/Power Push'),
      weapon: weapon({ name: 'Power Push', generated: 'feature', range: '' }) });
    expect(spell.roll).toMatchObject({ kind: 'damage', magic: true, weaponName: 'Power Push', weaponRange: '', ownWeapon: false,
      damageSource: 'Power Push', spellCard: 'book-of-ava', spellDomain: 'Codex' });
    expect(spell.meta).toEqual({ actor: 'self' });
    expect(sheetRollEvent(c, { tags: ['action', 'card:Rune Ward'] }).roll).toMatchObject({ spellCard: '', spellDomain: '' });
    c.vault = c.loadout.splice(0);
    expect(sheetRollEvent(c, { tags: ['spellcast', 'card:Rune Ward'] }).roll).toMatchObject({ spellCard: '', spellDomain: '' });
  });
});
