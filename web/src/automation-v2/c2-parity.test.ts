import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { companionWeapon } from '../daggerheart/companion';
import { emptyCharacter, type Armor, type CharacterSheet, type DomainCard, type InventoryItem, type Weapon } from '../daggerheart/data';
import {
  availableRollOptions, availableRollTriggers, effectiveAdvantage, rollAdvantageDie, rollBonus,
  rollDisadvantageDie, runAction, runActionDetailed, selectedRollBonus, sheetActions, statSources, suggestedAdvantage,
  weaponAttackBlocker, weaponWithProfile, type ActionDef, type ActiveEffect, type Automation as V1Automation,
  type RollBonus, type RollContext, type RollOption,
} from '../daggerheart/engine';
import { convertV1Catalog } from './convert-v1';
import { sheetContext } from './dispatch';
import type { RollContextData } from './evaluate';
import { collectPassive, runRule, type RuntimeSource } from './runtime';
import type { Automation as V2Automation, Category } from './schema';

const catalogDirectory = fileURLToPath(new URL('../../../dmmap-daggerheart/', import.meta.url));

function object(value: unknown): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) throw new Error('Expected catalog object');
  return value as Record<string, unknown>;
}

function entry(categoryFile: string, id: string): Record<string, unknown> {
  const catalog = object(JSON.parse(readFileSync(`${catalogDirectory}${categoryFile}`, 'utf8')));
  const entries = catalog.entries;
  if (!Array.isArray(entries)) throw new Error(`${categoryFile} has no entries`);
  const found = entries.map(object).find(candidate => candidate.id === id);
  if (!found) throw new Error(`Missing ${categoryFile} entry ${id}`);
  return found;
}

function automationOf(value: unknown): Record<string, unknown> {
  return object(object(value).automation);
}

function pick(value: Record<string, unknown>, keys: readonly string[]): Record<string, unknown> {
  return Object.fromEntries(keys.filter(key => key in value).map(key => [key, value[key]]));
}

function convertedSource(
  catalogEntry: Record<string, unknown>,
  category: Category,
  kind: RuntimeSource['kind'],
  automation: Record<string, unknown>,
): RuntimeSource {
  const id = String(catalogEntry.id);
  const name = String(catalogEntry.name);
  const converted = convertV1Catalog({
    format: 'dmmap-daggerheart', version: 1, category, label: category,
    entries: [{ id, name, automation }],
  }).entries[0].automation as V2Automation | undefined;
  if (!converted) throw new Error(`No converted automation for ${id}`);
  return { key: `c2:${id}`, kind, id, name, category, automation: converted };
}

function addCard(c: CharacterSheet, name: string, domain: string, automation: unknown): void {
  const card: DomainCard = { level: 1, domain, type: 'Ability', name, text: '', recall: 0,
    automation: automation as V1Automation };
  c.loadout.push(card);
}

function numberField(value: unknown, key: string): number {
  const result = object(value)[key];
  if (typeof result !== 'number') throw new Error(`Expected numeric ${key}`);
  return result;
}

async function staged(source: RuntimeSource, c: CharacterSheet) {
  const result = await collectPassive(sheetContext(c), [source]);
  expect(result.diagnostics).toEqual([]);
  return result.operations;
}

function realWeapon(catalogEntry: Record<string, unknown>, automation: unknown): Weapon {
  const definition = object(catalogEntry.weapon);
  const damage = object(definition.damage);
  const baseDice = String(damage.dice);
  const bonus = typeof damage.bonus === 'number' ? damage.bonus : 0;
  return {
    name: String(catalogEntry.name),
    slot: definition.slot === 'secondary' ? 'Secondary' : 'Primary',
    damageType: damage.type === 'magic' ? 'magic' : 'phys',
    trait: String(definition.trait) as Weapon['trait'],
    range: String(definition.range),
    damage: `${baseDice}${bonus > 0 ? `+${bonus}` : ''}`,
    hands: definition.burden === 'Two-Handed' ? 2 : 1,
    tier: typeof catalogEntry.tier === 'number' ? catalogEntry.tier : 1,
    automation: automation as V1Automation,
  };
}

describe('C2 real-catalog staged parity', () => {
  it('matches v1 passive modifier totals for armor gates and marked tracks', async () => {
    const cases = [
      { file: 'domain-cards.json', id: 'armorer', field: 'conditionalModifiers', stat: 'armorScore', armor: true },
      { file: 'domain-cards.json', id: 'fortified-armor', field: 'conditionalModifiers', stat: 'thresholds', armor: true },
      { file: 'domain-cards.json', id: 'blood-touched', field: 'conditionalModifiers', stat: 'evasion', armor: false },
      { file: 'domain-cards.json', id: 'eldritch-flesh', field: 'conditionalModifiers', stat: 'thresholds', armor: false },
    ] as const;
    for (const testCase of cases) {
      const catalogEntry = entry(testCase.file, testCase.id);
      const legacy = automationOf(catalogEntry);
      const subset = pick(legacy, [testCase.field]);
      const c = emptyCharacter('Parity');
      c.hp.on = 2;
      c.stress.on = 1;
      if (testCase.armor) c.activeArmor = { name: 'Test armor', score: 1, tier: 1 } satisfies Armor;
      addCard(c, String(catalogEntry.name), 'Blood', subset);
      for (let i = 1; i < 4; i++) addCard(c, `Other Blood ${i}`, 'Blood', {});
      const source = convertedSource(catalogEntry, 'domain-cards', 'card', subset);
      const operations = await staged(source, c);
      const v1Value = statSources(c, testCase.stat).reduce((sum, contribution) => sum + contribution.value, 0);
      const v2Value = operations.filter(operation => operation.type === 'modify' && operation.stat === testCase.stat)
        .reduce((sum, operation) => sum + numberField(operation, 'value'), 0);
      expect(v2Value, `${testCase.id} staged ${testCase.stat}`).toBe(v1Value);
    }

    const catalogEntry = entry('domain-cards.json', 'power-through-pain');
    const legacy = automationOf(catalogEntry);
    const subset = pick(legacy, ['conditionalModifiers']);
    const c = emptyCharacter('Parity');
    c.hp.on = 2;
    addCard(c, String(catalogEntry.name), 'Sage', subset);
    const source = convertedSource(catalogEntry, 'domain-cards', 'card', subset);
    const rule = source.automation.rules[0];
    if (rule.trigger.type !== 'roll') throw new Error('Expected a roll-triggered marked HP modifier');
    const result = await runRule(sheetContext(c), source, rule.id, { roll: { kind: 'damage', tags: ['damage'], weapon: false, magic: false } });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const expected = rollBonus(c, ['damage']).value;
    expect(result.operations.filter(operation => operation.type === 'rollModifier')
      .reduce((sum, operation) => sum + numberField(operation, 'value'), 0)).toBe(expected);
  });

  it('matches v1 weapon profiles, requirements, reloading and attachment data in staged operations', async () => {
    const cases = [
      { id: 'scepter', field: 'alternateProfiles', category: 'weapons' as const },
      { id: 'gunblade', field: 'alternateProfiles', category: 'weapons' as const },
      { id: 'ego-blade', field: 'requirement', category: 'weapons' as const },
      { id: 'blunderbuss', field: 'reloading', category: 'weapons' as const },
      { id: 'war-gods-sigil', field: 'attach', category: 'items' as const },
      { id: 'airblade-charm', field: 'attach', category: 'items' as const },
    ] as const;
    for (const testCase of cases) {
      const categoryFile = testCase.category === 'items' ? 'items.json' : 'weapons.json';
      const category = testCase.category;
      const catalogEntry = entry(categoryFile, testCase.id);
      const legacy = automationOf(catalogEntry);
      const subset = pick(legacy, [testCase.field]);
      const source = convertedSource(catalogEntry, category, category === 'weapons' ? 'weapon' : 'item', subset);
      const c = emptyCharacter('Parity');
      const v1Auto = subset as V1Automation;
      if (category === 'weapons') {
        const weapon = realWeapon(catalogEntry, v1Auto);
        c.activeWeapons.push(weapon);
        if (testCase.field === 'alternateProfiles') {
          const profiles = weaponWithProfile(weapon, String(object((legacy.alternateProfiles as unknown[])[0]).label));
          const operations = await staged(source, c);
          const profile = operations.find(operation => operation.type === 'weaponProfile');
          expect(profile).toMatchObject({ label: profiles.profile, trait: profiles.trait, range: profiles.range });
          const dice = /^(\d*)d(\d+)([+-]\d+)?$/i.exec(profiles.damage);
          if (!dice) throw new Error(`Unexpected v1 profile dice: ${profiles.damage}`);
          expect(object(profile).damage).toEqual({
            count: Number(dice[1] || 1), sides: Number(dice[2]),
            ...(dice[3] ? { bonus: Number(dice[3]) } : {}),
          });
          expect(object(profile).damageType ?? weapon.damageType).toBe(profiles.damageType);
        } else if (testCase.field === 'requirement') {
          const requirement = object(legacy.requirement);
          c.traits.find(trait => trait.name === String(requirement.trait))!.mod =
            typeof requirement.min === 'number' ? requirement.min - 1 : Number(requirement.max) + 1;
          const operations = await staged(source, c);
          expect(operations.find(operation => operation.type === 'weaponRestriction'))
            .toMatchObject(requirement);
          expect(weaponAttackBlocker(c, weapon)).toContain('Requires');
        } else {
          const operations = await staged(source, c);
          const stagedReloading = operations.find(operation => operation.type === 'reloading');
          expect(stagedReloading).toMatchObject({ fail: object(legacy.reloading).fail });
          expect(object(stagedReloading).dice).toMatchObject({ count: 1, sides: 6 });
        }
      } else {
        const operations = await staged(source, c);
        const attachment = operations.find(operation => operation.type === 'attach');
        const definition = object(legacy.attach);
        expect(attachment).toMatchObject(pick(definition, ['to', 'requires', 'feature', 'trait']));
        const nested = object(object(attachment).automation);
        const nestedRules = nested.rules;
        if (!Array.isArray(nestedRules)) throw new Error('Expected nested attachment rules');
        if (testCase.id === 'war-gods-sigil') {
          const nestedRule = object(nestedRules.find(rule => object(rule).id === 'option-herald'));
          if (!Array.isArray(nestedRule.steps)) throw new Error('Expected nested roll-option steps');
          expect(nestedRule.steps[0]).toMatchObject({ type: 'rollModifier', value: { expr: 'actor.stats.traits.Presence' } });
        } else {
          expect(nestedRules.map(rule => object(rule).id)).toContain('option-airblade');
          expect(object(attachment).requires).toMatchObject({ range: 'Melee' });
        }
      }
    }
  });

  it('matches v1 roll-option values, conditions, exclusions and advantage behavior', async () => {
    const cases = [
      { file: 'domain-cards.json', id: 'body-basher', key: 'rollOptions', target: 'damage', eventTags: ['damage'] },
      { file: 'domain-cards.json', id: 'runic-adrenaline', key: 'conditionalRollOptions', target: 'duality', eventTags: ['duality'] },
      { file: 'domain-cards.json', id: 'codex-touched', key: 'conditionalRollOptions', target: 'spellcast', eventTags: ['spellcast'] },
      { file: 'domain-cards.json', id: 'pick-and-pull', key: 'rollOptions', target: 'action', eventTags: ['action'] },
    ] as const;
    for (const testCase of cases) {
      const catalogEntry = entry(testCase.file, testCase.id);
      const legacy = automationOf(catalogEntry);
      const rawOptions = legacy[testCase.key];
      if (!Array.isArray(rawOptions) || !rawOptions.length) throw new Error(`${testCase.id} has no roll option`);
      const option = object(rawOptions[0]);
      const optionKeys = ['id', 'label', 'roll', 'traitValue', 'derivedProficiency', 'advantage', 'ignoreDisadvantage',
        'advantageDie', 'hopeDie', 'fearDie', 'condition', 'excludeRolls'];
      const subset = { [testCase.key]: [pick(option, optionKeys)] };
      const source = convertedSource(catalogEntry, 'domain-cards', 'card', subset);
      const c = emptyCharacter('Parity');
      c.hp.on = 1;
      c.traits.find(trait => trait.name === 'Strength')!.mod = 2;
      const domain = testCase.id === 'codex-touched' ? 'Codex' : 'Grace';
      addCard(c, String(catalogEntry.name), domain, pick(legacy, [testCase.key]));
      if (testCase.id === 'codex-touched')
        for (let i = 1; i < 4; i++) addCard(c, `Codex ${i}`, 'Codex', {});
      const runtimeRule = source.automation.rules[0];
      const result = await runRule(sheetContext(c), source, runtimeRule.id,
        { roll: { kind: testCase.target, tags: testCase.eventTags, weapon: false, magic: false } });
      const weapon = testCase.id === 'body-basher'
        ? { name: 'Test weapon', slot: 'Primary', damageType: 'phys', trait: 'Strength', range: 'Melee',
          damage: '1d8', hands: 1, tier: 1 } satisfies Weapon
        : undefined;
      if (weapon) c.activeWeapons.push(weapon);
      const v1Options = availableRollOptions(c, [testCase.target], weapon);
      if (testCase.id === 'runic-adrenaline') {
        expect(v1Options).toHaveLength(1);
        expect(result.status).toBe('completed');
        if (result.status !== 'completed') continue;
        const v1Die = rollAdvantageDie(v1Options);
        const v2Die = result.operations.find(operation => operation.type === 'dualityDice' && operation.operation === 'advantageDie');
        expect(numberField(v2Die, 'size')).toBe(v1Die);
      } else if (testCase.id === 'body-basher' || testCase.id === 'codex-touched') {
        expect(v1Options).toHaveLength(1);
        expect(result.status).toBe('completed');
        if (result.status !== 'completed') continue;
        const base: RollBonus = { value: 0, dice: [], applied: [], names: [], contributions: [] };
        const expected = selectedRollBonus(c, base, v1Options).value;
        const v2Value = result.operations.filter(operation => operation.type === 'rollModifier')
          .reduce((sum, operation) => sum + numberField(operation, 'value'), 0);
        expect(v2Value).toBe(expected);
      } else {
        expect(v1Options).toHaveLength(1);
        expect(result.status).toBe('completed');
        if (result.status !== 'completed') continue;
        expect(suggestedAdvantage(v1Options)).toBe(1);
        expect(result.operations.some(operation => operation.type === 'dualityDice' && operation.operation === 'advantage')).toBe(true);
      }
    }

    const entryValue = entry('domain-cards.json', 'body-basher');
    const v1Auto = automationOf(entryValue);
    const option = object((v1Auto.rollOptions as unknown[])[0]);
    const subset = { rollOptions: [pick(option, ['id', 'label', 'roll', 'excludeRolls'])] };
    const source = convertedSource(entryValue, 'domain-cards', 'card', subset);
    const c = emptyCharacter('Parity');
    addCard(c, String(entryValue.name), 'Grace', pick(v1Auto, ['rollOptions']));
    const result = await runRule(sheetContext(c), source, source.automation.rules[0].id,
      { roll: { kind: 'damage', tags: ['damage', 'spelldamage'], weapon: false, magic: true } });
    expect(availableRollOptions(c, ['damage', 'spelldamage'])).toEqual([]);
    expect(result.status).toBe('skipped');

    const goblin = entry('ancestries.json', 'goblin');
    const rawFeatures = goblin.features;
    if (!Array.isArray(rawFeatures)) throw new Error('Missing Goblin features');
    const surefooted = object(rawFeatures[0]);
    const goblinAuto = object(surefooted.automation);
    const goblinOptions = goblinAuto.rollOptions;
    if (!Array.isArray(goblinOptions)) throw new Error('Missing real Goblin roll option');
    const goblinOption = object(goblinOptions[0]);
    const ignore = { rollOptions: [pick(goblinOption, ['id', 'label', 'roll', 'ignoreDisadvantage'])] };
    const ignoreSource = convertedSource(goblin, 'ancestries', 'heritage', ignore);
    const heritage = emptyCharacter('Parity');
    heritage.heritage.push({ source: 'Ancestry - Goblin', name: String(surefooted.name), text: '', automation: goblinAuto as V1Automation });
    const selected = availableRollOptions(heritage, [String(goblinOption.roll)]);
    const ignoreResult = await runRule(sheetContext(heritage), ignoreSource, ignoreSource.automation.rules[0].id,
      { roll: { kind: 'action', tags: [String(goblinOption.roll)], weapon: false, magic: false } });
    expect(effectiveAdvantage(-1, selected)).toBe(0);
    expect(ignoreResult.status).toBe('completed');
    if (ignoreResult.status === 'completed')
      expect(ignoreResult.operations.some(operation => operation.type === 'dualityDice'
        && operation.operation === 'ignoreDisadvantage')).toBe(true);
  });

  it('matches real Hope/Fear die replacements and unmarked-HP option gating', async () => {
    const warrior = entry('classes.json', 'warrior-call-of-the-brave-specialization');
    const warriorFeatures = warrior.features;
    if (!Array.isArray(warriorFeatures)) throw new Error('Missing Warrior features');
    const feature = warriorFeatures.map(object).find(candidate => {
      const automation = candidate.automation;
      return typeof automation === 'object' && automation !== null && !Array.isArray(automation)
        && Array.isArray((automation as Record<string, unknown>).rollOptions);
    });
    if (!feature) throw new Error('Missing real unmarked-HP Hope-die option');
    const featureAutomation = object(feature.automation);
    const options = featureAutomation.rollOptions;
    if (!Array.isArray(options)) throw new Error('Missing Warrior roll options');
    const option = options.map(object).find(candidate => 'hopeDie' in candidate && 'condition' in candidate);
    if (!option) throw new Error('Missing real unmarked-HP Hope-die option');
    const subset = { rollOptions: [pick(option, ['id', 'label', 'roll', 'hopeDie', 'condition'])] };
    const source = convertedSource({ id: 'warrior-brave', name: String(feature.name) }, 'classes', 'feature', subset);
    const c = emptyCharacter('Parity');
    c.hp.slots = 4;
    c.hp.on = 2;
    c.features.push({ source: 'Class feature', name: String(feature.name), text: '',
      automation: featureAutomation as V1Automation });
    const target = String(option.roll);
    const v1Options = availableRollOptions(c, [target]);
    const result = await runRule(sheetContext(c), source, source.automation.rules[0].id,
      { roll: { kind: 'action', tags: [target], weapon: false, magic: false } });
    expect(v1Options).toHaveLength(1);
    expect(result.status).toBe('completed');
    if (result.status === 'completed') {
      expect(v1Options[0].option.hopeDie).toBe(20);
      expect(result.operations).toContainEqual(expect.objectContaining({
        type: 'dualityDice', operation: 'replaceDie', die: 'hope', size: 20,
      }));
    }

    c.hp.on = 0;
    const v1Unavailable = availableRollOptions(c, [target]);
    const unavailable = await runRule(sheetContext(c), source, source.automation.rules[0].id,
      { roll: { kind: 'action', tags: [target], weapon: false, magic: false } });
    expect(v1Unavailable).toEqual([]);
    expect(unavailable.status).toBe('skipped');

    const vampire = entry('transformations.json', 'vampire');
    const vampireFeatures = vampire.features;
    if (!Array.isArray(vampireFeatures)) throw new Error('Missing Vampire features');
    const feed = vampireFeatures.map(object).find(candidate => candidate.name === 'Feed');
    if (!feed) throw new Error('Missing real Vampire Feed feature');
    const feedAutomation = object(feed.automation);
    const feedOptions = feedAutomation.rollOptions;
    if (!Array.isArray(feedOptions)) throw new Error('Missing Vampire roll options');
    const fearOption = feedOptions.map(object).find(candidate => 'fearDie' in candidate);
    if (!fearOption) throw new Error('Missing real Fear-die option');
    const fearSubset = { rollOptions: [pick(fearOption, ['id', 'label', 'roll', 'fearDie'])] };
    const fearSource = convertedSource({ id: 'vampire-feed', name: 'Feed' }, 'transformations', 'feature', fearSubset);
    const transformed = emptyCharacter('Parity');
    transformed.features.push({ source: 'Transformation - Vampire', name: 'Feed', text: '',
      automation: feedAutomation as V1Automation });
    const fearTarget = String(fearOption.roll);
    const v1Fear = availableRollOptions(transformed, [fearTarget])
      .filter(selection => selection.option.id === fearOption.id);
    const fearResult = await runRule(sheetContext(transformed), fearSource, fearSource.automation.rules[0].id,
      { roll: { kind: 'action', tags: [fearTarget], weapon: false, magic: false } });
    expect(v1Fear).toHaveLength(1);
    expect(v1Fear[0].option.fearDie).toBe(20);
    expect(fearResult.status).toBe('completed');
    if (fearResult.status === 'completed')
      expect(fearResult.operations).toContainEqual(expect.objectContaining({
        type: 'dualityDice', operation: 'replaceDie', die: 'fear', size: 20,
      }));
  });

  it('stages the real nested disadvantage die and matches the v1 effect behavior', async () => {
    const catalogEntry = entry('consumables.json', 'phantom-fern-shoots');
    const legacy = automationOf(catalogEntry);
    const source = convertedSource(catalogEntry, 'consumables', 'item', legacy);
    source.inventory = true;
    const c = emptyCharacter('Parity');
    const item: InventoryItem = { instanceId: source.key, name: source.name, type: 'consumable', qty: 1 };
    c.inventory.push(item);
    const action = source.automation.rules.find(rule => rule.id === 'action-use');
    if (!action) throw new Error('Missing converted use action');
    const result = await runRule(sheetContext(c), source, action.id);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const applyEffect = result.operations.find(operation => operation.type === 'applyEffect');
    if (!applyEffect) throw new Error('Missing staged effect');
    const effect = object(applyEffect.effect);
    const rawActions = legacy.actions;
    if (!Array.isArray(rawActions)) throw new Error('Missing real effect action');
    const rawSteps = object(rawActions[0]).steps;
    if (!Array.isArray(rawSteps)) throw new Error('Missing real effect step');
    const v1Effect = object(rawSteps[0]).effect;
    const dieSizes = [4, 6, 8, 10, 12, 20, 100] as const;
    const v1DisadvantageDie = dieSizes.find(size => size === numberField(v1Effect, 'disadvantageDie'));
    if (v1DisadvantageDie === undefined) throw new Error('Unsupported v1 disadvantage die size');
    const active: ActiveEffect = { id: 'lightheaded', name: String(effect.name), kind: 'debuff', disadvantageDie: v1DisadvantageDie };
    c.effects.push(active);
    expect(rollDisadvantageDie(c)).toBe(v1DisadvantageDie);
    const stagedEffect = object(effect.automation);
    const rules = stagedEffect.rules;
    if (!Array.isArray(rules)) throw new Error('Expected staged effect rules');
    const dieRule = rules.map(object).find(rule => rule.id === 'effect-disadvantage-die');
    expect(dieRule).toMatchObject({ steps: [{ type: 'dualityDice', operation: 'disadvantageDie', size: v1DisadvantageDie }] });
  });

  it('runs a real nested effect action with the same staged Stress result as the v1 engine', async () => {
    const catalogEntry = entry('consumables.json', 'henrys-sugar');
    const legacy = automationOf(catalogEntry);
    const source = convertedSource(catalogEntry, 'consumables', 'item', legacy);
    source.inventory = true;
    const c = emptyCharacter('Parity');
    c.inventory.push({ instanceId: source.key, name: source.name, type: 'consumable', qty: 1 });
    const use = source.automation.rules.find(rule => rule.id === 'action-use');
    if (!use) throw new Error('Missing converted consumable action');
    const applied = await runRule(sheetContext(c), source, use.id);
    if (applied.status !== 'completed') throw new Error(JSON.stringify(applied));
    const effectOperation = applied.operations.find(operation => operation.type === 'applyEffect');
    if (!effectOperation) throw new Error('Missing staged effect');
    const effect = object(effectOperation.effect);
    const nestedAutomation = object(effect.automation) as unknown as V2Automation;
    const nestedSource: RuntimeSource = {
      key: 'effect:henrys-sugar', kind: 'effect', id: 'henrys-sugar', name: String(effect.name),
      category: 'consumables', automation: nestedAutomation,
    };
    const nestedRule = nestedAutomation.rules.find(rule => rule.id === 'action-see');
    if (!nestedRule) throw new Error('Missing converted nested action');
    const nestedResult = await runRule(sheetContext(emptyCharacter('Parity')), nestedSource, nestedRule.id);
    if (nestedResult.status !== 'completed') throw new Error(JSON.stringify(nestedResult));

    const rawActions = legacy.actions;
    if (!Array.isArray(rawActions)) throw new Error("Missing Henry's Sugar use action");
    const rawSteps = object(rawActions[0]).steps;
    if (!Array.isArray(rawSteps)) throw new Error('Missing Henry’s Sugar effect step');
    const v1Effect = object(object(rawSteps[0]).effect);
    const rawEffectActions = v1Effect.actions;
    if (!Array.isArray(rawEffectActions)) throw new Error('Missing v1 nested effect action');
    const v1Automation = { actions: rawEffectActions } as unknown as V1Automation;
    const v1Action = sheetActions(v1Automation)[0];
    if (!v1Action) throw new Error('The v1 engine did not expose the nested effect action');
    const v1Character = emptyCharacter('Parity');
    runAction(v1Character, 'effect:henrys-sugar', v1Automation, v1Action, v1Action.label);
    expect(nestedResult.state.actors.self.tracks.stress.marked).toBe(v1Character.stress.on);
    expect(nestedResult.state.actors.self.tracks.stress.marked).toBe(1);
  });
});

type CallerIdentity = Partial<Pick<RollContextData, 'damageSource' | 'spellCard' | 'spellDomain'>>;
interface SelectedWeapon { weapon: Weapon; own: boolean }

/** The `event.roll` context a producer supplies for a v1 roll: the selected weapon after its profile, and `magic`. */
function producerRoll(kind: string, tags: readonly string[], selected?: SelectedWeapon,
  identity: CallerIdentity = {}): Record<string, unknown> {
  const magic = tags.includes('magicdamage') || tags.includes('spelldamage')
    || !!selected?.own && selected.weapon.damageType === 'magic';
  return { kind, tags: [...tags], weapon: !!selected, magic,
    ...selected && { weaponName: selected.weapon.name, weaponRange: selected.weapon.range, ownWeapon: selected.own },
    ...identity };
}

const DUALITY_RESULT = { total: 12, hasDuality: true, hope: 5, fear: 3, critical: false, outcome: 'hope',
  successKnown: false, success: false, difficulty: 0, dice: [] };
const CRITICAL_RESULT = { ...DUALITY_RESULT, total: 14, hope: 6, fear: 6, critical: true };
const DAMAGE_RESULT = { total: 8, hasDuality: false, hope: 0, fear: 0, critical: false, outcome: '',
  successKnown: false, success: false, difficulty: 0, dice: [] };

function v1Roll(tags: readonly string[], weapon?: Weapon, extra: Partial<RollContext> = {}): RollContext {
  return { source: tags.join(','), hope: 5, fear: 3, total: 12, kind: 'duality', ...weapon && { weapon: weapon.name }, ...extra };
}

function v1Option(c: CharacterSheet, tags: string[], id: string, weapon?: Weapon): boolean {
  return availableRollOptions(c, tags, weapon).some(selection => selection.option.id === id);
}

function v1Trigger(c: CharacterSheet, roll: RollContext, id: string): boolean {
  return availableRollTriggers(c, roll).some(selection => selection.trigger.id === id);
}

async function v2Applies(c: CharacterSheet, source: RuntimeSource, roll: Record<string, unknown>): Promise<boolean> {
  const result = await runRule(sheetContext(c), source, source.automation.rules[0].id, { roll });
  if (result.status === 'completed') return true;
  if (result.status === 'skipped') return false;
  throw new Error(JSON.stringify(result));
}

function listOf(value: unknown, key: string): Record<string, unknown>[] {
  const list = object(value)[key];
  if (!Array.isArray(list)) throw new Error(`Missing ${key}`);
  return list.map(object);
}

function featureNamed(catalogEntry: Record<string, unknown>, name: string): Record<string, unknown> {
  const found = listOf(catalogEntry, 'features').find(feature => feature.name === name);
  if (!found) throw new Error(`Missing ${String(catalogEntry.id)} feature ${name}`);
  return found;
}

function testWeapon(name: string, range: string, damageType: Weapon['damageType'] = 'phys'): Weapon {
  return { name, slot: 'Primary', damageType, trait: 'Strength', range, damage: '1d8', hands: 1, tier: 1 };
}

/** Adds the real Beastbound companion rules and a companion; returns the v1 companion weapon. */
function addCompanion(c: CharacterSheet): Weapon {
  const rules = featureNamed(entry('classes.json', 'ranger-beastbound-foundation'), 'Companion');
  c.features.push({ source: 'Class', name: 'Companion', text: '', automation: object(rules.automation) as V1Automation });
  c.companion = { name: 'Rook', animal: 'Wolf', attack: 'Bite', damageType: 'phys', experiences: [], experienceStats: [],
    training: [], stress: { slots: 3, total: 6, on: 0 }, evasion: 10, damage: 'd6', range: 'Melee' };
  const weapon = companionWeapon(c);
  if (!weapon) throw new Error('The v1 engine did not expose the companion weapon');
  return weapon;
}

function gunblade(): Weapon {
  const catalogEntry = entry('weapons.json', 'gunblade');
  return realWeapon(catalogEntry, pick(automationOf(catalogEntry), ['alternateProfiles']));
}

describe('C2 roll-identity and report parity', () => {
  it('matches v1 option weaponRange on real armor, including case and companion weapons', async () => {
    for (const id of ['spiked-plate-armor', 'grudgeplate']) {
      const armor = entry('armor.json', id);
      const legacy = automationOf(armor);
      const optionId = String(listOf(legacy, 'rollOptions')[0].id);
      const source = convertedSource(armor, 'armor', 'armor', legacy);
      const c = emptyCharacter('Parity');
      c.activeArmor = { name: String(armor.name), score: 1, tier: 1, automation: legacy as V1Automation };
      const melee = testWeapon('Sword', 'Melee');
      const lower = testWeapon('Dagger', 'melee');
      const far = testWeapon('Longbow', 'Far');
      c.activeWeapons.push(melee, lower, far);
      const companion = addCompanion(c);
      const cases: Array<[SelectedWeapon | undefined, boolean]> = [
        [{ weapon: melee, own: true }, true], [{ weapon: lower, own: true }, true], [{ weapon: far, own: true }, false],
        [undefined, false], [{ weapon: companion, own: false }, true],
      ];
      for (const [selected, expected] of cases) {
        const label = `${id} with ${selected?.weapon.name ?? 'no weapon'}`;
        expect(v1Option(c, ['damage'], optionId, selected?.weapon), `v1 ${label}`).toBe(expected);
        expect(await v2Applies(c, source, producerRoll('damage', ['damage'], selected)), `v2 ${label}`).toBe(expected);
      }
    }
  });

  it('matches v1 trigger weaponRange with profiles, case and companion weapons', async () => {
    const armor = entry('armor.json', 'terrorscale-armor');
    const legacy = automationOf(armor);
    const triggerId = String(listOf(legacy, 'rollTriggers')[0].id);
    const source = convertedSource(armor, 'armor', 'armor', legacy);
    const c = emptyCharacter('Parity');
    c.activeArmor = { name: String(armor.name), score: 1, tier: 1, automation: legacy as V1Automation };
    const melee = testWeapon('Sword', 'Melee');
    const upper = testWeapon('Maul', 'MELEE');
    const far = testWeapon('Longbow', 'Far');
    const blade = gunblade();
    c.activeWeapons.push(melee, upper, far, blade);
    const companion = addCompanion(c);
    const versatile = weaponWithProfile(blade, 'Versatile');
    expect([blade.range, versatile.range]).toEqual(['Far', 'Melee']);
    const cases: Array<[SelectedWeapon | undefined, string[], boolean]> = [
      [{ weapon: melee, own: true }, [], true],
      [{ weapon: upper, own: true }, [], true],
      [{ weapon: far, own: true }, [], false],
      [{ weapon: blade, own: true }, [], false],
      [{ weapon: versatile, own: true }, ['weaponProfile:Versatile'], true],
      [{ weapon: companion, own: false }, [], true],
      [undefined, [], false],
    ];
    for (const [selected, profile, expected] of cases) {
      const tags = ['attack', 'action', 'trait:Strength', ...profile];
      const label = `${selected?.weapon.name ?? 'no weapon'} ${profile.join('')}`;
      expect(v1Trigger(c, v1Roll(tags, selected?.weapon), triggerId), `v1 ${label}`).toBe(expected);
      expect(await v2Applies(c, source, { ...producerRoll('action', tags, selected), ...DUALITY_RESULT }), `v2 ${label}`)
        .toBe(expected);
    }
  });

  it('matches v1 trigger weaponRanges on Spirit Weapon, which ignores companion weapons', async () => {
    const spirit = featureNamed(entry('classes.json', 'seraph-divine-wielder-foundation'), 'Spirit Weapon');
    const legacy = object(spirit.automation);
    const triggerId = String(listOf(legacy, 'rollTriggers')[0].id);
    const source = convertedSource({ id: 'seraph-spirit-weapon', name: 'Spirit Weapon' }, 'classes', 'feature', legacy);
    const c = emptyCharacter('Parity');
    c.features.push({ source: 'Class', name: 'Spirit Weapon', text: '', automation: legacy as V1Automation });
    const close = testWeapon('Spear', 'Close');
    const veryClose = testWeapon('Whip', 'very close');
    const far = testWeapon('Longbow', 'Far');
    c.activeWeapons.push(close, veryClose, far);
    const companion = addCompanion(c);
    const cases: Array<[SelectedWeapon | undefined, boolean]> = [
      [{ weapon: close, own: true }, true], [{ weapon: veryClose, own: true }, true], [{ weapon: far, own: true }, false],
      [{ weapon: companion, own: false }, false], [undefined, false],
    ];
    for (const [selected, expected] of cases) {
      const tags = ['attack', 'action', 'trait:Strength'];
      const label = selected?.weapon.name ?? 'no weapon';
      expect(v1Trigger(c, v1Roll(tags, selected?.weapon), triggerId), `v1 ${label}`).toBe(expected);
      expect(await v2Applies(c, source, { ...producerRoll('action', tags, selected), ...DUALITY_RESULT }), `v2 ${label}`)
        .toBe(expected);
    }
  });

  it('matches v1 option weaponRanges for selected weapons, spell damage and companions', async () => {
    const spirit = featureNamed(entry('classes.json', 'seraph-divine-wielder-foundation'), 'Spirit Weapon');
    const ranges = listOf(spirit.automation, 'rollTriggers')[0].weaponRanges;
    const automation = { rollOptions: [{ id: 'ranged', label: 'Spirit Weapon ranges', roll: 'damage', value: 1, weaponRanges: ranges }] };
    const source = convertedSource({ id: 'ranged-option', name: 'Ranged option' }, 'classes', 'feature', automation);
    const c = emptyCharacter('Parity');
    c.features.push({ source: 'Class', name: 'Ranged option', text: '', automation: automation as V1Automation });
    const close = testWeapon('Spear', 'Close');
    const far = testWeapon('Longbow', 'Far');
    c.activeWeapons.push(close, far);
    const companion = addCompanion(c);
    const cases: Array<[SelectedWeapon | undefined, string[], boolean]> = [
      [{ weapon: close, own: true }, ['damage'], true],
      [{ weapon: close, own: true }, ['damage', 'spelldamage'], false],
      [{ weapon: far, own: true }, ['damage'], false],
      [{ weapon: companion, own: false }, ['damage'], true],
      [undefined, ['damage'], false],
    ];
    for (const [selected, tags, expected] of cases) {
      const label = `${selected?.weapon.name ?? 'no weapon'} ${tags.join(',')}`;
      expect(v1Option(c, tags, 'ranged', selected?.weapon), `v1 ${label}`).toBe(expected);
      expect(await v2Applies(c, source, producerRoll('damage', tags, selected)), `v2 ${label}`).toBe(expected);
    }
  });

  it('matches v1 option weaponName on the real Claws of Yifang stored-damage option', async () => {
    const claws = entry('weapons.json', 'claws-of-yifang');
    const stored = object(listOf(automationOf(claws), 'mitigation')[0].storeHalvedDamage);
    const option = listOf(stored, 'rollOptions')[0];
    const subset = pick(option, ['id', 'label', 'roll', 'value', 'weaponName']);
    const source = convertedSource({ id: 'claws-of-yifang-channeling', name: String(stored.name) }, 'weapons', 'effect',
      { rollOptions: [subset] });
    const clawsWeapon = realWeapon(claws, {});
    const sword = testWeapon('Sword', 'Melee');
    const character = (weapons: Weapon[]) => {
      const c = emptyCharacter('Parity');
      c.activeWeapons.push(...weapons);
      c.effects.push({ id: 'channeling', name: String(stored.name), kind: 'buff', rollOptions: [subset as unknown as RollOption] });
      return c;
    };
    const cases: Array<[Weapon[], SelectedWeapon | undefined, boolean]> = [
      [[clawsWeapon, sword], { weapon: clawsWeapon, own: true }, true],
      [[clawsWeapon, sword], { weapon: sword, own: true }, false],
      [[clawsWeapon, sword], undefined, false],
      [[sword], { weapon: clawsWeapon, own: false }, false],
    ];
    for (const [weapons, selected, expected] of cases) {
      const c = character(weapons);
      const label = `${selected?.weapon.name ?? 'no weapon'} own=${String(selected?.own)}`;
      expect(v1Option(c, ['damage'], String(option.id), selected?.weapon), `v1 ${label}`).toBe(expected);
      expect(await v2Applies(c, source, producerRoll('damage', ['damage'], selected)), `v2 ${label}`).toBe(expected);
    }
  });

  it('matches v1 trigger weapon names exactly on the real Vampire Feed trigger', async () => {
    const feed = featureNamed(entry('transformations.json', 'vampire'), 'Feed');
    const trigger = listOf(feed.automation, 'rollTriggers')[0];
    const subset = { rollTriggers: [pick(trigger, ['id', 'label', 'texts', 'on', 'weapon', 'rollSection', 'cost'])] };
    const source = convertedSource({ id: 'vampire-feed', name: 'Feed' }, 'transformations', 'feature', subset);
    const c = emptyCharacter('Parity');
    c.features.push({ source: 'Transformation - Vampire', name: 'Feed', text: '', automation: subset as unknown as V1Automation });
    const fangs = testWeapon(String(trigger.weapon), 'Melee');
    const lower = testWeapon(String(trigger.weapon).toLowerCase(), 'Melee');
    const sword = testWeapon('Sword', 'Melee');
    c.activeWeapons.push(fangs, lower, sword);
    const cases: Array<[SelectedWeapon | undefined, boolean]> = [
      [{ weapon: fangs, own: true }, true], [{ weapon: lower, own: true }, false], [{ weapon: sword, own: true }, false],
      [undefined, false],
    ];
    for (const [selected, expected] of cases) {
      const tags = ['attack', 'action', 'trait:Strength'];
      const label = selected?.weapon.name ?? 'no weapon';
      expect(v1Trigger(c, v1Roll(tags, selected?.weapon), String(trigger.id)), `v1 ${label}`).toBe(expected);
      expect(await v2Applies(c, source, { ...producerRoll('action', tags, selected), ...DUALITY_RESULT }), `v2 ${label}`)
        .toBe(expected);
    }
  });

  it('matches v1 damageSource on the real Siphon Essence heal trigger', async () => {
    const siphon = entry('domain-cards.json', 'siphon-essence');
    const heal = listOf(automationOf(siphon), 'conditionalRollTriggers').find(trigger => trigger.id === 'heal');
    if (!heal) throw new Error('Missing real Siphon Essence heal trigger');
    const subset = { conditionalRollTriggers: [pick(heal, ['id', 'label', 'on', 'damageSource', 'usesSource'])] };
    const source = convertedSource(siphon, 'domain-cards', 'card', subset);
    const c = emptyCharacter('Parity');
    addCard(c, String(siphon.name), String(siphon.domain), subset);
    const name = String(heal.damageSource);
    const cases: Array<[RollContext, Record<string, unknown>, boolean]> = [
      [v1Roll(['damage'], undefined, { kind: 'damage', hope: 0, fear: 0, total: 8, damageSource: name }),
        { ...producerRoll('damage', ['damage'], undefined, { damageSource: name }), ...DAMAGE_RESULT }, true],
      [v1Roll(['damage'], undefined, { kind: 'damage', hope: 0, fear: 0, total: 8, damageSource: 'Chain Lightning' }),
        { ...producerRoll('damage', ['damage'], undefined, { damageSource: 'Chain Lightning' }), ...DAMAGE_RESULT }, false],
      [v1Roll(['damage'], undefined, { kind: 'damage', hope: 0, fear: 0, total: 8 }),
        { ...producerRoll('damage', ['damage']), ...DAMAGE_RESULT }, false],
      [v1Roll(['damage'], undefined, { damageSource: name }),
        { ...producerRoll('action', ['damage'], undefined, { damageSource: name }), ...DUALITY_RESULT }, false],
    ];
    for (const [legacyRoll, roll, expected] of cases) {
      const label = `${String(legacyRoll.kind)} from ${legacyRoll.damageSource ?? 'nothing'}`;
      expect(v1Trigger(c, legacyRoll, String(heal.id)), `v1 ${label}`).toBe(expected);
      expect(await v2Applies(c, source, roll), `v2 ${label}`).toBe(expected);
    }
  });

  it('matches v1 spellDomain on the real Fane of the Wilds critical trigger', async () => {
    const fane = entry('domain-cards.json', 'fane-of-the-wilds');
    const crit = listOf(automationOf(fane), 'conditionalRollTriggers').find(trigger => trigger.id === 'crit');
    if (!crit) throw new Error('Missing real Fane of the Wilds critical trigger');
    const subset = { conditionalRollTriggers: [pick(crit, ['id', 'label', 'on', 'criticalOnly', 'spellDomain'])] };
    const source = convertedSource(fane, 'domain-cards', 'card', subset);
    const c = emptyCharacter('Parity');
    addCard(c, String(fane.name), String(fane.domain), subset);
    const sage = entry('domain-cards.json', 'conjure-swarm');
    const arcana = entry('domain-cards.json', 'arcana-touched');
    for (const card of [sage, arcana]) addCard(c, String(card.name), String(card.domain), {});
    expect(sage.domain).toBe(crit.spellDomain);
    const cases: Array<[Record<string, unknown> | undefined, boolean]> = [[sage, true], [arcana, false], [undefined, false]];
    for (const [card, expected] of cases) {
      const tags = ['spellcast', 'action', 'trait:Instinct', ...card ? [`card:${String(card.name)}`] : []];
      const identity = card ? { spellCard: String(card.id), spellDomain: String(card.domain) } : {};
      const label = card ? String(card.id) : 'no card';
      expect(v1Trigger(c, v1Roll(tags, undefined, { hope: 6, fear: 6, total: 14 }), String(crit.id)), `v1 ${label}`)
        .toBe(expected);
      expect(await v2Applies(c, source, { ...producerRoll('action', tags, undefined, identity), ...CRITICAL_RESULT }),
        `v2 ${label}`).toBe(expected);
    }
  });

  it('matches v1 magicAction for spellcasts, magic attacks, physical attacks and non-attack magic damage', async () => {
    const sorcerer = entry('classes.json', 'sorcerer-primal-origin-foundation');
    const feature = listOf(sorcerer, 'features')[0];
    const trigger = listOf(feature.automation, 'rollTriggers').find(candidate => candidate.magicAction === true);
    if (!trigger) throw new Error('Missing real magic-action trigger');
    const staff = testWeapon('Arcane staff', 'Far', 'magic');
    const sword = testWeapon('Sword', 'Melee');
    const blade = gunblade();
    const versatile = weaponWithProfile(blade, 'Versatile');
    expect([blade.damageType, versatile.damageType]).toEqual(['magic', 'phys']);
    const run = async (subset: Record<string, unknown>, cases: Array<[string, string[], SelectedWeapon | undefined, boolean]>) => {
      const source = convertedSource(sorcerer, 'classes', 'feature', subset);
      const c = emptyCharacter('Parity');
      c.activeWeapons.push(staff, sword, blade);
      c.features.push({ source: 'Class', name: String(feature.name), text: '', automation: subset as V1Automation });
      for (const [kind, tags, selected, expected] of cases) {
        const label = `${tags.join(',')} with ${selected?.weapon.name ?? 'no weapon'}`;
        const damage = kind === 'damage';
        const legacyRoll = v1Roll(tags, selected?.weapon, damage ? { kind: 'damage', hope: 0, fear: 0, total: 8 } : {});
        expect(v1Trigger(c, legacyRoll, String(trigger.id)), `v1 ${label}`).toBe(expected);
        expect(await v2Applies(c, source, { ...producerRoll(kind, tags, selected), ...damage ? DAMAGE_RESULT : DUALITY_RESULT }),
          `v2 ${label}`).toBe(expected);
      }
    };
    await run({ rollTriggers: [pick(trigger, ['id', 'label', 'on', 'magicAction'])] }, [
      ['action', ['spellcast', 'action', 'trait:Instinct'], undefined, true],
      ['action', ['attack', 'action', 'trait:Strength'], { weapon: staff, own: true }, true],
      ['action', ['attack', 'action', 'trait:Strength'], { weapon: sword, own: true }, false],
      ['action', ['attack', 'action', 'trait:Agility'], { weapon: blade, own: true }, true],
      ['action', ['attack', 'action', 'trait:Agility', 'weaponProfile:Versatile'], { weapon: versatile, own: true }, false],
      ['action', ['action', 'trait:Strength'], undefined, false],
    ]);
    // A damage-roll variant isolates the magicAction gate: magic damage alone is neither an attack nor a spellcast.
    await run({ rollTriggers: [{ ...pick(trigger, ['id', 'label', 'magicAction']), on: 'damage' }] }, [
      ['damage', ['damage'], { weapon: staff, own: true }, false],
      ['damage', ['damage', 'magicdamage'], undefined, false],
      ['damage', ['damage', 'spelldamage', 'spellcast'], undefined, true],
    ]);
  });

  it('matches v1 report text for resource, dice and trait amounts on roll triggers and options', async () => {
    const hunger = featureNamed(entry('classes.json', 'summoner-necromancy-foundation'), 'Hunger of the Grave');
    const resourceTrigger = listOf(hunger.automation, 'rollTriggers')[0];
    const resourceReport = object(resourceTrigger.report);
    const corpses = String(resourceReport.resource);
    const protection = featureNamed(entry('classes.json', 'druid-warden-of-renewal-specialization'), 'Warden’s Protection');
    const clarity = featureNamed(entry('classes.json', 'druid-warden-of-renewal-foundation'), 'Clarity of Nature');
    const cases = [
      { name: 'resource', report: resourceReport, cost: object(resourceTrigger.cost) },
      { name: 'dice', report: object(listOf(protection.automation, 'actions')[0].report) },
      { name: 'amount', report: object(listOf(clarity.automation, 'actions')[0].report) },
    ];
    for (const testCase of cases) for (const kind of ['trigger', 'option'] as const) {
      const definition = { id: 'report', label: 'Report', ...kind === 'trigger' ? { on: 'attack' } : { roll: 'damage' },
        ...testCase.cost && { cost: testCase.cost }, report: testCase.report };
      const automation = { resources: [{ id: corpses, label: 'Shambling Corpses', initial: 0 }],
        [kind === 'trigger' ? 'rollTriggers' : 'rollOptions']: [definition] };
      const source = convertedSource({ id: `report-${testCase.name}`, name: 'Report source' }, 'classes', 'feature', automation);
      const c = emptyCharacter('Parity');
      c.traits.find(trait => trait.name === 'Instinct')!.mod = 2;
      c.resources = { [corpses]: 3 };
      c.features.push({ source: 'Class', name: 'Report source', text: '', automation: automation as V1Automation });
      const v1Log = runActionDetailed(c, 'feat:Report source', automation as V1Automation,
        definition as unknown as ActionDef, 'Report source', () => 3);
      if (!v1Log) throw new Error(`v1 blocked the ${testCase.name} ${kind} report`);
      // The converted resource is the character pool of its ID (task N2), read from the sheet's resources map, which the
      // v1 run has just paid from: restore the value v1 started with.
      const v1After = c.resources[corpses];
      c.resources[corpses] = 3;
      const ctx = sheetContext(c, { rollDie: () => 3 });
      const roll = kind === 'trigger'
        ? { ...producerRoll('action', ['attack', 'action', 'trait:Strength']), ...DUALITY_RESULT }
        : producerRoll('damage', ['damage']);
      const result = await runRule(ctx, source, `${kind}-${definition.id}`, { roll });
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      const label = `${testCase.name} ${kind}`;
      expect(result.reports, label).toEqual([v1Log[v1Log.length - 1]]);
      expect(result.state.pools?.[corpses] ?? 3, label).toBe(v1After);
    }
  });

  it('matches v1 sheet conditions for markedHp, feature, stressFull and unmarkedHp boundaries', async () => {
    const runic = entry('domain-cards.json', 'runic-adrenaline');
    const runicOption = listOf(automationOf(runic), 'conditionalRollOptions')[0];
    const runicSubset = { conditionalRollOptions: [pick(runicOption, ['id', 'label', 'roll', 'condition', 'advantageDie'])] };
    const runicSource = convertedSource(runic, 'domain-cards', 'card', runicSubset);
    for (const marked of [0, 1, 2]) {
      const c = emptyCharacter('Parity');
      c.hp.on = marked;
      addCard(c, String(runic.name), String(runic.domain), runicSubset);
      const expected = marked >= numberField(runicOption.condition, 'markedHp');
      expect(v1Option(c, ['action', 'trait:Strength'], String(runicOption.id)), `v1 marked ${marked}`).toBe(expected);
      expect(await v2Applies(c, runicSource, producerRoll('action', ['action', 'trait:Strength'])), `v2 marked ${marked}`)
        .toBe(expected);
    }

    const voice = entry('domain-cards.json', 'voice-of-reason');
    const voiceOption = listOf(automationOf(voice), 'conditionalRollOptions').find(option => option.id === 'damage');
    if (!voiceOption) throw new Error('Missing real Voice of Reason damage option');
    expect(voiceOption.condition).toEqual({ stressFull: true });
    const voiceSubset = { conditionalRollOptions: [pick(voiceOption, ['id', 'label', 'roll', 'condition', 'defaultOn'])] };
    const voiceSource = convertedSource(voice, 'domain-cards', 'card', voiceSubset);
    for (const [slots, marked, expected] of [[6, 6, true], [6, 5, false], [0, 0, false]] as const) {
      const c = emptyCharacter('Parity');
      c.stress.slots = slots;
      c.stress.on = marked;
      addCard(c, String(voice.name), String(voice.domain), voiceSubset);
      const label = `Stress ${marked}/${slots}`;
      expect(v1Option(c, ['damage'], 'damage'), `v1 ${label}`).toBe(expected);
      expect(await v2Applies(c, voiceSource, producerRoll('damage', ['damage'])), `v2 ${label}`).toBe(expected);
    }

    // Crimson Rite's real cost condition combines both; each half is tested separately.
    const crimson = featureNamed(entry('classes.json', 'blood-hunter'), 'Crimson Rite');
    const realCondition = listOf(listOf(crimson.automation, 'actions')[0], 'costConditions')[0];
    const chasing = featureNamed(entry('classes.json', 'blood-hunter-order-of-the-ghost-slayer-foundation'), String(realCondition.feature));
    const featureAutomation = { rollOptions: [{ id: 'chasing', label: 'Chasing Death', roll: 'damage', value: 1,
      condition: pick(realCondition, ['feature']) }] };
    const featureSource = convertedSource({ id: 'chasing-option', name: 'Chasing option' }, 'classes', 'feature', featureAutomation);
    for (const [where, expected] of [['features', true], ['heritage', true], ['none', false]] as const) {
      const c = emptyCharacter('Parity');
      c.features.push({ source: 'Class', name: 'Chasing option', text: '', automation: featureAutomation as V1Automation });
      const owned = { source: 'Subclass', name: String(chasing.name), text: '' };
      if (where === 'features') c.features.push(owned);
      if (where === 'heritage') c.heritage.push(owned);
      expect(v1Option(c, ['damage'], 'chasing'), `v1 feature in ${where}`).toBe(expected);
      expect(await v2Applies(c, featureSource, producerRoll('damage', ['damage'])), `v2 feature in ${where}`).toBe(expected);
    }

    const warrior = featureNamed(entry('classes.json', 'warrior-call-of-the-brave-specialization'), 'Rise to the Challenge');
    const challenge = listOf(warrior.automation, 'rollOptions')[0];
    const ranges = [
      { id: 'challenge', condition: challenge.condition, expected: [true, true, true, false, false] },
      { id: 'rite', condition: pick(realCondition, ['unmarkedHp']), expected: [false, true, true, true, false] },
    ];
    for (const range of ranges) {
      const automation = { rollOptions: [{ id: range.id, label: 'Unmarked HP', roll: 'duality', advantage: 'advantage',
        condition: range.condition }] };
      const source = convertedSource({ id: `unmarked-${range.id}`, name: 'Unmarked option' }, 'classes', 'feature', automation);
      for (let unmarked = 0; unmarked <= 4; unmarked++) {
        const c = emptyCharacter('Parity');
        c.hp.slots = 4;
        c.hp.on = 4 - unmarked;
        c.features.push({ source: 'Class', name: 'Unmarked option', text: '', automation: automation as V1Automation });
        const label = `${range.id} with ${unmarked} unmarked`;
        expect(v1Option(c, ['action', 'trait:Strength'], range.id), `v1 ${label}`).toBe(range.expected[unmarked]);
        expect(await v2Applies(c, source, producerRoll('action', ['action', 'trait:Strength'])), `v2 ${label}`)
          .toBe(range.expected[unmarked]);
      }
    }
  });
});
