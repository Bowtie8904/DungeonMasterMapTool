// G2c: host-generated chat follow-ups and the roll trigger forms v1's host ran. Each pilot runs the converted maintained entry in
// the v2 runtime and compares what it asks the roll owner to roll (damage dialogs, host-rolled damage, chat rolls) and what it
// pays with what v1 rolls and pays for the same sheet: the trigger damage dialog (Blighting Strike), host-rolled fixed trigger
// damage (Chain Lightning), host-owned Spellcast damage (Summon Horror), a trigger sendRoll (Troublemaker), a host-owned
// sendRoll with Evasion (Dunamis Silkchain), a trigger resource roll (Falling Sky), the attack-plus-damage form (Ribbet's Long
// Tongue), Glancing Blow's half-Proficiency weapon damage, Mutual Suffering's deferred use and the heal amount of Siphon Essence.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { CANCELLED, runRule, type ChatRollRequest, type DamageRequest, type Interactions, type RollRequest } from '../automation-v2/runtime';
import type { Automation as V2Automation, Category, Rule } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { installFakeDom, settle, type FakeElement } from '../automation-v2/test-dom';
import type { RollMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { actionBlocker, derivedStats, traitTotal, usesLeft, type Automation } from './engine';
import { attackDamageContext, v2WeaponTag } from './rollbuttons';
import { postedRoll, v2DamageRule } from './v2-sheet';
import { renderSheetView, SheetBus, type RollRequest as SheetRollRequest } from './view';

const catalogDirectory = fileURLToPath(new URL('../../../dmmap-daggerheart/', import.meta.url));
type Entry = { id: string; name: string; domain?: string; text?: string; automation?: Automation; features?: { name: string; automation?: Automation }[] };
function entry(file: string, id: string): Entry {
  const found = (JSON.parse(readFileSync(`${catalogDirectory}${file}`, 'utf8')).entries as Entry[]).find(item => item.id === id);
  if (!found) throw new Error(`Missing ${file} ${id}`);
  return found;
}

/** The whole entry converted as the catalog converts it (the entry name is known, so a card's own roll tag is too). */
function convertEntry(file: string, id: string, category: Category): Entry {
  const raw = entry(file, id);
  return convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category, entries: [raw] }).entries[0] as unknown as Entry;
}

const rule = (automation: unknown, id: string): Rule => (automation as V2Automation).rules.find(item => item.id === id)!;

let nextId = 1;
function message(extra: Partial<RollMessage> = {}): RollMessage {
  const id = 5000 + nextId++;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Spellcast', expression: '1d12+1d12+2',
    rolls: [9, 4], total: 15, source: 'action,trait:Instinct,spellcast', actorId: 'hero',
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [9], total: 9 }, { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 },
      { label: 'Instinct', expression: '2', rolls: [], total: 2 }], ...extra };
}

function sheet(): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hope.on = 4; c.hope.slots = 6; c.stress.on = 0; c.stress.slots = 6;
  c.traits = c.traits.map(trait => trait.name === 'Instinct' ? { ...trait, mod: 3, spellcast: true } : trait);
  return c;
}

function loadout(c: CharacterSheet, found: Entry): void {
  c.loadout = [{ name: found.name, domain: found.domain ?? 'Arcana', level: 1, type: 'Spell', recall: 0, text: found.text ?? '',
    automation: found.automation } as CharacterSheet['loadout'][number]];
}

/** Runs a rule of the sheet's first v2 source, recording what it asks the roll owner for. */
async function run(c: CharacterSheet, ruleId: string, roll?: RollMessage, answers: Partial<Interactions> = {}) {
  expect(syncAutomationState(c)).toBeUndefined();
  const source = sheetSources(c).sources[0];
  const asked: { damage: DamageRequest[]; chat: ChatRollRequest[]; rolls: RollRequest[] } = { damage: [], chat: [], rolls: [] };
  const interactions: Interactions = {
    requestDamage: request => { asked.damage.push(request); return true; },
    requestChatRoll: request => { asked.chat.push(request); return true; },
    requestRoll: () => CANCELLED,
    ...answers,
  };
  const result = await runRule({ ...sheetContext(c, { sources: [source] }), interactions }, source, ruleId,
    roll ? { roll: postedRoll(c, roll)!.roll } : undefined);
  return { result, asked };
}

describe('G2c trigger damage, chat rolls and resource rolls', () => {
  it('Blighting Strike: v1 opens the spell damage dialog of the trigger (magic, critical like the roll) and pays on send', async () => {
    const card = convertEntry('domain-cards.json', 'blighting-strike', 'domain-cards');
    const v1 = entry('domain-cards.json', 'blighting-strike').automation!.conditionalRollTriggers!.find(t => t.id === 'hope-damage')!;
    expect(rule(card.automation, 'trigger-hope-damage').presentation).toEqual({ noReport: true });
    for (const [rolls, critical] of [[[9, 4], false], [[7, 7], true]] as const) {
      const c = sheet();
      loadout(c, card);
      const { result, asked } = await run(c, 'trigger-hope-damage', message({ rolls: [...rolls], source: 'card:Blighting Strike,spellcast,action,trait:Instinct' }));
      expect(result.status).toBe('completed');
      // v1 (rollbuttons): sheet.bus.spellDamage(label, {dice: 'd6+1', type: 'magic'}, critical, ...) -> featureWeapon(label, spec), spelldamage.
      expect(v1.damage).toEqual({ dice: 'd6+1', type: 'magic' });
      expect(asked.damage).toEqual([{ dice: { count: 1, sides: 6, bonus: 1 }, damageType: 'magic', critical, spell: true,
        origin: { source: sheetSources(c).sources[0].key, rule: 'trigger-hope-damage' } }]);
    }
  });

  it('Chain Lightning: v1\'s host rolls fixed trigger damage at once, as the feature\'s damage roll with its description', async () => {
    const card = convertEntry('domain-cards.json', 'chain-lightning', 'domain-cards');
    const c = sheet();
    loadout(c, card);
    const { result, asked } = await run(c, 'trigger-damage', message({ source: 'card:Chain Lightning,spellcast,action,trait:Instinct,featureAction:card:Chain Lightning:cast' }));
    expect(result.status).toBe('completed');
    // v1 (OnlineSessionServer feature action): DiceRoller.roll("2d8+4"); source "damage,magicdamage,featureAction:<key>:damage";
    // consequence "magic damage. <description>".
    expect(asked.chat).toEqual([{ label: 'Chain Lightning damage', count: 2, sides: 8, bonus: 4, damage: 'magic', action: 'damage',
      consequence: 'magic damage. Targets failing the reaction take this damage; continue the chain as described on the card.',
      origin: { source: sheetSources(c).sources[0].key, rule: 'trigger-damage' } }]);
  });

  it('Troublemaker: v1\'s host rolls the trigger\'s sendRoll (Proficiency d4, highest kept) and shows the report on the roll', async () => {
    const card = convertEntry('domain-cards.json', 'troublemaker', 'domain-cards');
    const c = sheet();
    c.proficiency.on = 2;
    loadout(c, card);
    const { result, asked } = await run(c, 'trigger-stress', message({ source: 'action,trait:Presence,featureAction:card:Troublemaker:use,card:Troublemaker' }));
    expect(result.status).toBe('completed');
    // v1: "@total_proficiencyd4kh1" with @total_proficiency = proficiencyTotal; report "{result}" is the host's total.
    expect(asked.chat).toEqual([{ label: 'Successful Troublemaker: roll target Stress', count: derivedStats(c).proficiency, sides: 4, keep: 1,
      consequence: 'The target marks {result} Stress, equal to the highest d4 rolled.', action: 'stress',
      origin: { source: sheetSources(c).sources[0].key, rule: 'trigger-stress' } }]);
    // The run uses the source's use limit like v1's host (useFeatureLimit); it posts no action report.
    expect(result.status === 'completed' && result.operations.map(op => op.type)).toEqual(['requestChatRoll', 'use']);
    expect(rule(card.automation, 'trigger-stress').presentation).toEqual({ noReport: true });
  });

  it('Falling Sky: v1 asks for the Stress, adds it to the cost and rolls that many d20 plus 2 per die as magic damage', async () => {
    const card = convertEntry('domain-cards.json', 'falling-sky', 'domain-cards');
    const c = sheet();
    loadout(c, card);
    const { result, asked } = await run(c, 'trigger-damage', message({ source: 'card:Falling Sky,spellcast,action,trait:Instinct' }),
      { requestAmount: request => { expect(request).toMatchObject({ prompt: 'Stress to mark', min: 1, max: 6 }); return 3; } });
    expect(result.status).toBe('completed');
    // v1 (ArcanaSageRules.selectAmount): damage "3d20+6", fixed, type magic; cost stress += 3.
    expect(asked.chat).toMatchObject([{ count: 3, sides: 20, bonus: 6, damage: 'magic', action: 'damage' }]);
    expect(result.status === 'completed' && result.state.actors[sheetContext(c, {}).actor].tracks.stress.marked).toBe(3);
  });
});

describe('G2c host-owned actions', () => {
  it('Summon Horror: v1\'s host rolls Spellcast-total d8 + 1 magic damage at once and pays a Stress', async () => {
    const card = convertEntry('domain-cards.json', 'summon-horror', 'domain-cards');
    const c = sheet();
    loadout(c, card);
    const { result, asked } = await run(c, 'action-use');
    expect(result.status).toBe('completed');
    // v1: count = CharacterSheetRules.spellcastTotal (Instinct 3) for "d8+1".
    expect(asked.chat).toMatchObject([{ label: 'Summon Horror', count: traitTotal(c, 'Instinct'), sides: 8, bonus: 1, damage: 'magic', action: 'use' }]);
    expect(result.status === 'completed' && result.operations.map(op => op.type)).toEqual(['requestChatRoll', 'spend', 'use']);
  });

  it('Dunamis Silkchain: v1\'s host rolls the d4 alone and names the Evasion on the roll\'s card', async () => {
    const armor = convertEntry('armor.json', 'dunamis-silkchain', 'armor');
    const c = sheet();
    c.armorTrack = { ...c.armorTrack, slots: 4, on: 0 };
    c.activeArmor = { name: armor.name, score: 4, major: 7, severe: 15, tier: 3, automation: armor.automation as Automation };
    const { result, asked } = await run(c, 'action-use');
    expect(result.status).toBe('completed');
    expect(asked.chat).toMatchObject([{ label: 'Timeslowing', count: 1, sides: 4, consequence: '+{result} Evasion against this attack.', action: 'use' }]);
    expect(asked.chat[0].base).toBeUndefined();
  });

  it('Mutual Suffering: the reaction needs a use left but leaves it to the successful trigger, as v1 does', async () => {
    const card = convertEntry('domain-cards.json', 'mutual-suffering', 'domain-cards');
    const v1 = entry('domain-cards.json', 'mutual-suffering');
    expect(rule(card.automation, 'action-react').steps).toContainEqual({ type: 'use', counter: 'source', deferred: true });
    const c = sheet();
    loadout(c, card);
    const { result } = await run(c, 'action-react', undefined, { requestRoll: () => ({ ...postedRoll(c, message())!.roll }) });
    expect(result.status === 'completed' && result.operations.some(op => op.type === 'use')).toBe(false);
    // Exhausted: v1's actionBlocker blocks the reaction; v2's deferred use fails the run with no uses left.
    const used = sheet();
    loadout(used, card);
    used.usage = { 'card:Mutual Suffering': { used: 1, per: 'rest' } };
    expect(syncAutomationState(used)).toBeUndefined();
    const v1Used = sheet();
    loadout(v1Used, v1);
    v1Used.usage = { 'card:Mutual Suffering': { used: 1, per: 'rest' } };
    expect(usesLeft(v1Used, 'card:Mutual Suffering', v1.automation!)).toBe(0);
    expect(actionBlocker(v1Used, 'card:Mutual Suffering', v1.automation!, v1.automation!.actions![0])).toMatch(/uses|rest/i);
    const blocked = await run(used, 'action-react', undefined, { requestRoll: () => ({ ...postedRoll(used, message())!.roll }) });
    expect(blocked.result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'exhausted' }] });
  });
});

describe('G2c attack damage and Glancing Blow', () => {
  it('Long Tongue: the attack carries the feature weapon of the damage action, which the chat Damage button runs', async () => {
    const ribbet = convertEntry('ancestries.json', 'ribbet', 'ancestries');
    const tongue = ribbet.features!.find(feature => feature.name === 'Long Tongue')!;
    expect(rule(tongue.automation, 'action-use').steps).toContainEqual(expect.objectContaining({ type: 'requestRoll', attack: true, weapon: 'action-damage' }));
    const c = sheet();
    c.heritage = [{ source: 'Ancestry', name: tongue.name, text: '', automation: tongue.automation }] as CharacterSheet['heritage'];
    const { result, asked } = await run(c, 'action-damage');
    expect(result.status).toBe('completed');
    // v1: openFeatureDamage(feat:Long Tongue, ..., featureWeapon('Long Tongue', {dice: 'd12', type: 'physical'})).
    expect(asked.damage).toMatchObject([{ dice: { count: 1, sides: 12 }, damageType: 'physical' }]);
  });

  it('Glancing Blow: the failed attack\'s weapon damage at half Proficiency, then a Stress', async () => {
    const card = convertEntry('domain-cards.json', 'glancing-blow', 'domain-cards');
    const c = sheet();
    c.activeWeapons = [{ name: 'Longsword', slot: 'Primary', trait: 'Agility', range: 'Melee', damage: 'd10+3', damageType: 'phys', hands: 2, tier: 1 }] as CharacterSheet['activeWeapons'];
    loadout(c, card);
    const attack = message({ label: 'Longsword', source: 'attack,trait:Agility,action', weapon: 'Longsword', rolls: [3, 9], total: 14, difficulty: 15 });
    const { result, asked } = await run(c, 'trigger-use', attack);
    expect(result.status).toBe('completed');
    expect(asked.damage).toEqual([{ weapon: 'Longsword', attackFear: 9, halfProficiency: true,
      origin: { source: sheetSources(c).sources[0].key, rule: 'trigger-use' } }]);
    expect(result.status === 'completed' && result.operations.map(op => op.type)).toEqual(['requestDamage', 'spend']);
  });

  it('Siphon Essence: the heal amount clears marked HP and is not charged', async () => {
    const card = convertEntry('domain-cards.json', 'siphon-essence', 'domain-cards');
    const c = sheet();
    c.hp.on = 4; c.hp.slots = 6;
    loadout(c, card);
    const damage = message({ kind: undefined, label: 'Siphon Essence damage', source: 'damage,magicdamage,spelldamage', rolls: [9], total: 13,
      expression: '1d12+4', breakdown: [{ label: 'Siphon Essence', expression: '1d12+4', rolls: [9], total: 13 }],
      rollSource: { name: 'Siphon Essence', text: '', source: 'Domain card' } });
    const { result } = await run(c, 'trigger-heal', damage, { requestAmount: () => 2 });
    expect(result.status === 'completed' && result.state.actors[sheetContext(c, {}).actor].tracks.hp.marked).toBe(2);
  });
});

const backdrop = (body: FakeElement) => body.querySelector('div.dh-rolldlg-backdrop');

describe('G2c chat damage on the rendered sheet', () => {
  afterEach(() => { vi.restoreAllMocks(); });

  it('the attack names its v2 damage rule by source key, so a v1 source of the same name is never run instead', async () => {
    const tongue = entry('ancestries.json', 'ribbet').features!.find(feature => feature.name === 'Long Tongue')!;
    const v2 = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'items', entries: [{ id: 'tongue', name: 'Long Tongue',
      automation: { actions: [tongue.automation!.actions![0], { ...tongue.automation!.actions![1], damage: { dice: 'd4', type: 'physical' } }] } }] })
      .entries[0].automation as unknown as Automation;
    for (const tagged of [true, false]) {
      const { body } = installFakeDom();
      const c = sheet();
      // A v1 heritage feature and a v2 item, both named "Long Tongue": the v1 one rolls d12, the v2 one d4.
      c.heritage = [{ source: 'Ancestry', name: 'Long Tongue', text: '', automation: tongue.automation }] as CharacterSheet['heritage'];
      c.inventory = [{ name: 'Long Tongue', qty: 1, type: 'gear', automation: v2 } as CharacterSheet['inventory'][number]];
      expect(syncAutomationState(c)).toBeUndefined();
      const item = sheetSources(c).sources[0];
      const tag = v2WeaponTag(item.key, 'action-damage');
      expect(attackDamageContext({ source: `attack,${tag}` })).toEqual({ v2Weapon: { source: item.key, rule: 'action-damage' } });
      const rolls: SheetRollRequest[] = [];
      const bus = new SheetBus();
      renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onV2Commit: async () => true });
      await settle();
      expect(bus.damage!('Long Tongue', false, 4, 0, undefined, undefined, 'fear', tagged ? attackDamageContext({ source: `attack,${tag}` }) : undefined)).toBe(true);
      await settle();
      await backdrop(body)!.buttons('Roll to chat')[0].click();
      await settle();
      // Tagged: exactly the v2 item's rule (d4); an untagged roll keeps v1's lookup, which finds the v1 feature (d12) first.
      expect(rolls[0].expression).toMatch(tagged ? /d4/ : /d12/);
    }
    // Two v2 sources of one name: the key picks the second, the name alone the first.
    const c = sheet();
    c.inventory = [{ name: 'Long Tongue', qty: 1, type: 'gear', automation: v2 }, { name: 'Long Tongue', qty: 1, type: 'gear', automation: structuredClone(v2), note: 'x' }] as CharacterSheet['inventory'];
    expect(syncAutomationState(c)).toBeUndefined();
    const [first, second] = sheetSources(c).sources;
    expect(v2DamageRule(c, 'Long Tongue', { source: second.key, rule: 'action-damage' })).toEqual({ sourceKey: second.key, ruleId: 'action-damage' });
    expect(v2DamageRule(c, 'Long Tongue')).toEqual({ sourceKey: first.key, ruleId: 'action-damage' });
    expect(v2DamageRule(c, 'Long Tongue', { source: second.key, rule: 'action-use' })).toBeUndefined();
  });

  it('Glancing Blow damage goes to the attack\'s recipient, as v1\'s host posted it, and pays a Stress after the send', async () => {
    const card = convertEntry('domain-cards.json', 'glancing-blow', 'domain-cards');
    for (const toId of ['dm', undefined]) {
      const { body } = installFakeDom();
      const c = sheet();
      c.activeWeapons = [{ name: 'Longsword', slot: 'Primary', trait: 'Agility', range: 'Melee', damage: 'd10+3', damageType: 'phys', hands: 2, tier: 1 }] as CharacterSheet['activeWeapons'];
      loadout(c, card);
      expect(syncAutomationState(c)).toBeUndefined();
      const rolls: SheetRollRequest[] = [];
      const commit = vi.fn(async (_request: V2CommitRequest) => true);
      const bus = new SheetBus();
      renderSheetView({ character: c, bus, onRoll: request => { rolls.push(request); return true; }, onV2Commit: commit, actorId: 'hero' });
      await settle();
      const attack = message({ label: 'Longsword', source: 'attack,trait:Agility,action', weapon: 'Longsword', rolls: [3, 9], total: 14, difficulty: 15,
        ...toId && { toId } });
      const [action] = await bus.v2RollActions!(attack);
      // The run waits in the damage dialog, so the click settles only after the send.
      const clicked = (action.element as unknown as FakeElement).buttons()[0].click();
      await settle();
      expect(commit).not.toHaveBeenCalled();
      await backdrop(body)!.buttons('Roll to chat')[0].click();
      await settle();
      await clicked;
      expect(rolls).toHaveLength(1);
      expect(rolls[0].toId).toBe(toId);
      expect(rolls[0].weapon).toBe('Longsword');
      expect(rolls[0]).not.toHaveProperty('weaponDamage');
      expect(commit).toHaveBeenCalledTimes(1);
      expect(commit.mock.calls[0][0]).toMatchObject({ rollSent: true, reports: [], runs: [{ result: { operations: [{ type: 'spend', amount: 1 }] } }] });
    }
  });
});

describe('G2c spellcast success steps', () => {
  /** v1's host (OnlineSessionServer.applyDomainSuccess): a Spellcast action roll of the card, not a reaction, succeeds when its Hope and
   * Fear dice match or its total reaches the card's spellcastDifficulty. */
  const v1Applies = (m: RollMessage, difficulty: number) => {
    const tags = m.source!.split(',');
    const [hope, fear] = m.rolls as number[];
    return m.kind === 'duality' && tags.includes('spellcast') && !tags.includes('reaction') && (hope === fear || m.total >= difficulty);
  };

  it('runs the success steps exactly on the rolls v1\'s host applied them to', async () => {
    const catalog = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [{ id: 'gift', name: 'Gift', domain: 'Arcana',
      automation: { spellcastDifficulty: 13, spellcastSuccessSteps: [{ op: 'gain', resource: 'hope', amount: 1 }] } }] });
    const card = catalog.entries[0] as unknown as Entry;
    const rolls = [
      message({ rolls: [9, 4], total: 15, source: 'card:Gift,spellcast,action,trait:Instinct' }),
      message({ rolls: [5, 4], total: 11, source: 'card:Gift,spellcast,action,trait:Instinct' }),
      message({ rolls: [2, 2], total: 6, source: 'card:Gift,spellcast,action,trait:Instinct' }),
      message({ rolls: [9, 4], total: 15, source: 'card:Gift,spellcast,reaction,trait:Instinct' }),
      message({ rolls: [8, 5], total: 13, source: 'card:Gift,spellcast,action,trait:Instinct' }),
    ];
    for (const m of rolls) {
      const c = sheet();
      c.hope.on = 2;
      loadout(c, card);
      const { result } = await run(c, 'spellcast-success', m);
      const applied = result.status === 'completed';
      expect(applied, JSON.stringify(m.rolls) + m.source).toBe(v1Applies(m, 13));
      if (applied) expect(result.state.actors[sheetContext(c, {}).actor].tracks.hope.current).toBe(3);
      else expect(result.status).toBe('skipped');
    }
  });

  it('converts Automation.spellcastSuccessSteps to an automatic after-roll rule of the card on its own successful Spellcast roll', () => {
    const automation = convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [{ id: 'gift', name: 'Gift',
      automation: { spellcastDifficulty: 13, spellcastSuccessSteps: [{ op: 'gain', resource: 'hope', amount: 1 }] } }] }).entries[0].automation as V2Automation;
    expect(rule(automation, 'spellcast-success')).toEqual({ id: 'spellcast-success', label: 'Gift',
      trigger: { type: 'roll', phase: 'after', on: 'source:card:Gift', activation: 'automatic', audience: 'self', scope: 'any' },
      condition: { expr: 'event.roll.hasDuality && contains(event.roll.tags, "spellcast") && !contains(event.roll.tags, "reaction") && (event.roll.critical || event.roll.total >= 13)' },
      steps: [{ type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 1 }], presentation: { noReport: true } });
    expect(() => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [{ id: 'gift', name: 'Gift',
      automation: { spellcastSuccessSteps: [{ op: 'gain', resource: 'hope', amount: 1 }] } }] })).toThrow(/spellcastDifficulty/);
  });
});
