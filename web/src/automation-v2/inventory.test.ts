import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import ts from 'typescript';
import { v1CatalogText } from '../catalog-fixtures';
import { INVENTORY_DOC, renderInventory } from './inventory-doc';
import { INVENTORY, OVERRIDES, PARENTS, ROOT, UNDECLARED, inspectAutomation, owningTasks, resolveField, unconverted, type FieldMapping } from './inventory';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';

const here = (relative: string): string => fileURLToPath(new URL(relative, import.meta.url));
// Task M5: the v1 automation shapes moved from engine.ts to v1-types.ts; engine.ts keeps SheetCondition.
const SOURCES = [here('./v1-types.ts'), ...['engine.ts', 'damage.ts', 'companion.ts'].map(file => here(`../daggerheart/${file}`))];
const SCHEMA = JSON.parse(readFileSync(here('../../../src/main/resources/daggerheart/automation-v2.schema.json'), 'utf8')) as Record<string, any>;
const CATALOG_DIR = here('../../../dmmap-daggerheart/');
const INVENTORIED = [
  'Modifier', 'EffectDef', 'ChatBenefit', 'Step', 'ActionDef', 'ResourceDef', 'RollOption', 'RollTrigger', 'Automation', 'AttachmentDef',
  'WeaponProfile', 'BeastformDef', 'RestBenefit', 'RestMoveModifier', 'SheetCondition', 'MitigationWhen', 'MitigationRoll', 'MitigationOption',
  'CompanionRules', 'CompanionOption',
];

interface ParsedInterface { name: string; properties: string[]; extends: string[] }

function parseInterfaces(): Map<string, ParsedInterface> {
  const result = new Map<string, ParsedInterface>();
  for (const file of SOURCES) {
    const source = ts.createSourceFile(file, readFileSync(file, 'utf8'), ts.ScriptTarget.Latest, true);
    source.forEachChild(node => {
      if (!ts.isInterfaceDeclaration(node)) return;
      const properties: string[] = [];
      for (const member of node.members) {
        if (!ts.isPropertySignature(member) && !ts.isMethodSignature(member)) continue;
        const name = member.name;
        if (ts.isIdentifier(name) || ts.isStringLiteral(name)) properties.push(name.text);
      }
      const extended = (node.heritageClauses ?? []).flatMap(clause => clause.types.map(type => type.expression.getText(source)));
      result.set(node.name.text, { name: node.name.text, properties, extends: extended });
    });
  }
  return result;
}

const interfaces = parseInterfaces();
const entries = Object.entries(INVENTORY);

describe('v1 inventory completeness', () => {
  it('finds every inventoried interface in the v1 sources', () => {
    expect(INVENTORIED.filter(name => !interfaces.has(name))).toEqual([]);
  });

  it('has an entry for every own property of every inventoried interface and no stale entries', () => {
    const expected = new Set(INVENTORIED.flatMap(name => interfaces.get(name)!.properties.map(property => `${name}.${property}`)));
    const missing = [...expected].filter(key => !(key in INVENTORY));
    const stale = Object.keys(INVENTORY).filter(key => !expected.has(key));
    expect({ missing, stale }).toEqual({ missing: [], stale: [] });
  });

  it('keeps PARENTS in line with the interface extends clauses', () => {
    const actual: Record<string, string> = {};
    for (const name of INVENTORIED) {
      const parents = interfaces.get(name)!.extends;
      if (parents.length > 1) throw new Error(`${name} extends several interfaces: ${parents.join(', ')}`);
      if (parents.length === 1 && INVENTORIED.includes(parents[0])) actual[name] = parents[0];
    }
    expect(PARENTS).toEqual(actual);
    for (const parent of Object.values(PARENTS)) expect(INVENTORIED).toContain(parent);
  });

  it('keeps the root interface inventoried', () => {
    expect(INVENTORIED).toContain(ROOT);
  });

  it('keeps inherited overrides and undeclared fields consistent', () => {
    const inherited = (type: string, property: string): boolean => {
      for (let parent = PARENTS[type]; parent; parent = PARENTS[parent]) if (`${parent}.${property}` in INVENTORY) return true;
      return false;
    };
    for (const key of Object.keys(OVERRIDES)) {
      const [type, property] = key.split('.');
      expect(type in PARENTS, `${key} overrides a field of a type without a parent`).toBe(true);
      expect(key in INVENTORY, `${key} is declared and must not be an override`).toBe(false);
      expect(inherited(type, property), `${key} does not override an inherited field`).toBe(true);
    }
    for (const key of Object.keys(UNDECLARED)) {
      expect(key in INVENTORY || key in OVERRIDES, `${key} is not undeclared`).toBe(false);
      const [type, property] = key.split('.');
      expect(INVENTORIED, `${key} belongs to an unknown interface`).toContain(type);
      expect(interfaces.get(type)!.properties, `${key} is declared by the interface`).not.toContain(property);
    }
  });

  it('resolves inherited properties through PARENTS and redeclared ones to their own entry', () => {
    expect(resolveField('RollOption', 'cost')?.key).toBe('ActionDef.cost');
    expect(resolveField('RollTrigger', 'steps')?.key).toBe('ActionDef.steps');
    expect(resolveField('RollOption', 'description')?.key).toBe('RollOption.description');
    expect(resolveField('RollOption', 'noSuchField')).toBeUndefined();
    expect(resolveField('RollOption', 'timing')?.mapping.converts).toBe(true);
    expect(resolveField('RollTrigger', 'table')?.mapping.converts).toBe(true);
    // Task RD1 converts a rest benefit's table (as an action's); its other inherited fields wait for RD2.
    expect(resolveField('RestBenefit', 'table')?.mapping.converts).toBe(true);
    expect(resolveField('RestBenefit', 'requiresEffect')?.mapping.converts).toBe(true);
    // Task Z2: the benefit and modifier fields of a rest request with cross-actor operations and of a pre-rest cast convert.
    for (const key of ['chooseAlly', 'castBeforeRest']) expect(resolveField('RestBenefit', key)?.mapping.converts, key).toBe(true);
    expect(resolveField('RestMoveModifier', 'repairAllies')?.mapping.converts).toBe(true);
    expect(resolveField('RestMoveModifier', 'bonus')?.mapping.converts).toBe(true);
  });
});

function schemaSets() {
  const defs = SCHEMA.$defs as Record<string, any>;
  const keys = (name: string): Set<string> => new Set(Object.keys(defs[name]?.properties ?? {}));
  const events = new Set<string>();
  const collect = (node: unknown): void => {
    if (Array.isArray(node)) node.forEach(collect);
    else if (node && typeof node === 'object') {
      const record = node as Record<string, any>;
      if (Array.isArray(record.properties?.event?.enum)) for (const name of record.properties.event.enum) events.add(name);
      Object.values(record).forEach(collect);
    }
  };
  collect(defs.trigger);
  return {
    step: new Set<string>(defs.step?.properties?.type?.enum ?? []),
    trigger: new Set<string>(defs.trigger?.properties?.type?.enum ?? []),
    events,
    effect: keys('effect'),
    resource: new Set([...keys('resourceStep'), 'reset', 'loss', 'group', 'groupMax', 'cardOnly']),
    rule: keys('rule'),
    rulePresentation: keys('rulePresentation'),
    automation: keys('automation'),
    automationPresentation: keys('automationPresentation'),
  };
}

const EXPRESSIONS = new Set(['weaponDie', 'weaponName', 'weaponRange', 'hasEffectTag', 'companionAvailable', 'companionTraining', 'effectState',
  'actor', 'source', 'gm', 'resources', 'params', 'results', 'locals', 'event', 'state', 'entities', 'modes', 'character', 'equipped', 'hasCard',
  'inLoadout', 'hasFeature', 'hasEffect', 'hasPool', 'loadoutCount', 'cardCount', 'track', 'resource', 'sum', 'minOf', 'maxOf', 'anyOf', 'allOf', 'present',
  'coalesce', 'first', 'at', 'entityStat', 'min', 'max', 'floor', 'ceil', 'abs', 'clamp', 'count', 'contains', 'lower', 'optionTag',
  // Task I6: the ancestry catalog collections.
  'ancestries', 'ancestryFeatures',
  // Task Z3: the largest numbers of an array.
  'highest',
]);
const TYPES = new Set(['enum', 'optional', 'definition', 'catalog']);
const NAME = /^[a-z][a-z0-9-]*$/;

function invalidToken(token: string, sets: ReturnType<typeof schemaSets>): string | undefined {
  const separator = token.search(/[:.]/);
  if (separator < 0) return 'no namespace';
  const space = token.slice(0, separator + 1);
  const rest = token.slice(separator + 1);
  const known = (set: Set<string>, value: string): string | undefined => (set.has(value) ? undefined : `unknown ${space}${value}`);
  switch (space) {
    case 'step:': return known(sets.step, rest);
    case 'trigger:': return known(sets.trigger, rest);
    case 'event:': return known(sets.events, rest);
    case 'expr:': return known(EXPRESSIONS, rest);
    case 'type:': return known(TYPES, rest);
    case 'handler:': case 'core:': case 'none:': return NAME.test(rest) ? undefined : `bad name ${token}`;
    case 'effect.': return known(sets.effect, rest);
    case 'resource.': return known(sets.resource, rest);
    case 'rule.':
      return rest.startsWith('presentation.') ? known(sets.rulePresentation, rest.slice('presentation.'.length)) : known(sets.rule, rest);
    case 'automation.':
      return rest.startsWith('presentation.') ? known(sets.automationPresentation, rest.slice('presentation.'.length)) : known(sets.automation, rest);
    default: return `unknown namespace ${space}`;
  }
}

const everyMapping: Array<[string, FieldMapping]> = [...entries, ...Object.entries(OVERRIDES), ...Object.entries(UNDECLARED)];

describe('v1 inventory vocabulary', () => {
  it('uses only v2 tokens that exist in the schema or the documented vocabulary', () => {
    const sets = schemaSets();
    for (const [name, set] of Object.entries(sets)) expect(set.size, `schema vocabulary "${name}" could not be loaded`).toBeGreaterThan(0);
    const failures: string[] = [];
    for (const [key, mapping] of everyMapping)
      for (const token of mapping.target.split(' + ')) {
        const problem = invalidToken(token.trim(), sets);
        if (problem) failures.push(`${key}: ${token} (${problem})`);
      }
    expect(failures).toEqual([]);
  });

  it('keeps mapsTo consistent with the target tokens', () => {
    const failures: string[] = [];
    for (const [key, mapping] of everyMapping) {
      const tokens = mapping.target.split(' + ').map(token => token.trim());
      const has = (prefix: string): boolean => tokens.some(token => token.startsWith(prefix));
      if (mapping.mapsTo === 'handler' && !has('handler:')) failures.push(`${key}: handler needs a handler: token`);
      if (mapping.mapsTo === 'core' && !has('core:')) failures.push(`${key}: core needs a core: token`);
      if (mapping.mapsTo === 'primitive' && (has('handler:') || has('core:'))) failures.push(`${key}: primitive must not use handler:/core:`);
      if (!/^[A-Z][A-Za-z]+\.[A-Za-z]+$/.test(key)) failures.push(`${key}: malformed key`);
    }
    expect(failures).toEqual([]);
  });

  it('keeps ownership and conversion flags consistent', () => {
    const failures: string[] = [];
    const handlerOwners = new Set(['F', 'H', 'I', 'J', 'K', 'L', 'L2']);
    for (const [key, mapping] of everyMapping) {
      if (mapping.converts) {
        if (mapping.mapsTo !== 'primitive') failures.push(`${key}: converting fields must map to primitives`);
        if (mapping.owner !== 'A2') failures.push(`${key}: converting fields are owned by A2`);
      }
      if (mapping.mapsTo === 'handler' && !handlerOwners.has(mapping.owner) && !mapping.note)
        failures.push(`${key}: handler owner ${mapping.owner} needs a justification in the note`);
    }
    expect(failures).toEqual([]);
  });

  it('has no fields left owned by finished tasks', () => {
    for (const finished of ['B', 'C', 'E'])
      expect(everyMapping.filter(([, mapping]) => mapping.owner === finished).map(([key]) => key), finished).toEqual([]);
  });

  it('leaves no field owned by D2 or F once F2, F3 and F4 converted theirs', () => {
    expect(everyMapping.filter(([, mapping]) => mapping.owner === 'D').map(([key]) => key)).toEqual([]);
    expect(everyMapping.filter(([, mapping]) => mapping.owner === 'F').map(([key]) => key)).toEqual([]);
    expect(everyMapping.filter(([, mapping]) => mapping.convertedBy === 'F').map(([key]) => key).sort()).toEqual([
      'ActionDef.refocus', 'ActionDef.shiftStance', 'Automation.criticalMelee', 'Automation.stances', 'Automation.unarmedWeapon',
      'EffectDef.damageTypeChoice', 'EffectDef.stance']);
    expect(everyMapping.find(([key]) => key === 'RollOption.table')?.[1]).toMatchObject({ converts: true, owner: 'A2' });
  });

  it('assigns finished task A2 exactly the fields that convert', () => {
    const mismatched = everyMapping.filter(([, mapping]) => (mapping.owner === 'A2') !== (mapping.converts === true))
      .map(([key, mapping]) => `${key}: owner ${mapping.owner}, converts ${mapping.converts}`);
    expect(mismatched).toEqual([]);
  });

  it('attributes D2-delivered conversions to D2, including the re-triaged pre-send and cost fields', () => {
    const attributed = everyMapping.filter(([, mapping]) => mapping.convertedBy === 'D');
    // D2, G2 and N2 (Banish difficulty) attribute the conversions they delivered.
    expect(everyMapping.filter(([, mapping]) => mapping.convertedBy)
      .every(([, mapping]) => mapping.converts && ['D', 'G2', 'G3', 'N', 'F', 'K', 'I', 'H', 'J', 'L', 'L2', 'Q'].includes(mapping.convertedBy!))).toBe(true);
    // Task J0 (entities and summons), J1 (transformation forms), J4 (card vaulting, chosen effects) and J5 (paired mutagens, locked HP) rows.
    expect(everyMapping.filter(([, mapping]) => mapping.convertedBy === 'J').map(([key]) => key).sort())
      .toEqual(['ActionDef.assumeBeastform', 'ActionDef.beastform', 'ActionDef.channelRawPower', 'ActionDef.chooseEffects', 'ActionDef.codexSwap', 'ActionDef.companion', 'ActionDef.copycat', 'ActionDef.evolution', 'ActionDef.mutagens', 'ActionDef.requiresCompanion', 'ActionDef.summon', 'ActionDef.vaultSource', 'Automation.beastformFree', 'Automation.beastforms', 'Automation.companion',
        'Automation.companionTraining', 'Automation.entity', 'EffectDef.beastform', 'EffectDef.features', 'EffectDef.lockedHp', 'EffectDef.requiresCompanion', 'EffectDef.weapon',
        ...['advantages', 'bonus', 'damage', 'evasion', 'evolved', 'examples', 'features', 'hybrid', 'name', 'range', 'tier', 'trait']
          .map(key => `BeastformDef.${key}`),
        // Task J2 (companion lifecycle) rows.
        ...['automation', 'choose', 'id', 'max', 'name', 'stat', 'text', 'value'].map(key => `CompanionOption.${key}`),
        ...['damage', 'dice', 'evasion', 'maxStress', 'options', 'range', 'ranges', 'stress'].map(key => `CompanionRules.${key}`),
        'MitigationOption.companionArmored', 'MitigationOption.companionIntercept'].sort());
    // Task L1 (mitigation framework): the core MitigationOption fields, every MitigationWhen field, the option texts (L2b) and
    // the Automation containers (L2c), taken early so the converted options reach the catalogs. Task L2a: stored rolls and
    // effect-coupled options (every MitigationRoll field).
    // Task L2c: entry-level mitigation (an effect's options, the unarmored base, damage rewards) and effect preservation.
    // Task L3: the counterfactual end, stored rolls and stored halved damage.
    expect(everyMapping.filter(([, mapping]) => mapping.convertedBy === 'L').map(([key]) => key).sort()).toEqual([
      'Automation.conditionalMitigation', 'Automation.mitigation',
      'Automation.conditionalDamageRewards', 'Automation.unarmoredBase', 'EffectDef.mitigation',
      'MitigationOption.preserveAfterIncomingDamage', 'MitigationOption.preserveEffect',
      'MitigationOption.endEffectIfNoHp', 'MitigationOption.storeHalvedDamage', 'MitigationOption.storeRoll',
      // Task Z3: dice pools.
      'ActionDef.rollDicePool', 'Automation.dicePool', 'EffectDef.dicePool',
      ...['armorBlocked', 'armorCost', 'armorSeverity', 'armorSlots', 'cost', 'defaultOn', 'description', 'double', 'finalSevere',
        'halve', 'hp', 'id', 'insteadOfArmor', 'label', 'markedHpOnly', 'negate', 'passive', 'reduce', 'replaceHp', 'saveArmor',
        'severity', 'texts', 'thresholds', 'uses', 'when',
        'effect', 'endEffect', 'excludesEffect', 'followUp', 'requiresEffect', 'roll', 'storeDamage',
        // Task L2b (protectionZone stays open with a named blocker).
        'clearStress', 'consumeItem', 'destroyResourceOnMax', 'gainHope', 'gainTokens', 'giveFear', 'hiddenRoll', 'loadoutDomain',
        'markStress', 'patronDice', 'quantity', 'recoveryChoice', 'reflectHp', 'report', 'reportRoll'].map(key => `MitigationOption.${key}`),
      ...['count', 'each', 'sides', 'success'].map(key => `MitigationRoll.${key}`),
      ...['armor', 'armorFull', 'avoidsAll', 'hpUnmarkedMax', 'lastArmor', 'lastHp', 'markingHp', 'min', 'minMarkedHp', 'severity',
        'type'].map(key => `MitigationWhen.${key}`)].sort());
    // Task Q3 (effect-instance data, converted by the one-time data migration): Q owns no row any more.
    expect(everyMapping.filter(([, mapping]) => mapping.convertedBy === 'Q').map(([key]) => key).sort())
      .toEqual(['EffectDef.manualChanges', 'EffectDef.sourceActorId', 'EffectDef.sourceKey']);
    expect(everyMapping.filter(([, mapping]) => mapping.owner === 'Q').map(([key]) => key)).toEqual([]);
    // Tasks I3 (Druid and effect groups), I4b (dice selection, dice of a pool and damage rerolls), I8 (hopeReward), I5 (special card actions and
    // Vitality) and I7 (effect tags, weapon expressions).
    expect(everyMapping.filter(([, mapping]) => mapping.convertedBy === 'I').map(([key]) => key).sort())
      .toEqual(['ActionDef.ancestryChoice', 'ActionDef.aura', 'ActionDef.channel', 'ActionDef.menacingReach', 'ActionDef.specialAction', 'Automation.channelBenefit',
        'Automation.elementChoice', 'Automation.hopeReward', 'EffectDef.group', 'EffectDef.vitality', 'EffectDef.vitalityTotalChanges',
        'RestBenefit.ancestryChoice', 'RollOption.diceResource', 'RollOption.rerollBelow', 'RollOption.rerollBelowProficiency', 'RollTrigger.damageDice',
        'RollTrigger.damageDiceBelow', 'RollTrigger.rerollAnyDie', 'RollTrigger.rerollResourceDice']);
    // Task H1 (multi-target dice) rows.
    expect(everyMapping.filter(([, mapping]) => mapping.convertedBy === 'H').map(([key]) => key).sort())
      .toEqual(['EffectDef.deathrun', 'EffectDef.deathrunRemaining', 'EffectDef.deathrunRoll', 'RollOption.deathrun', 'RollTrigger.deathrunResult']);
    expect(everyMapping.filter(([, mapping]) => mapping.owner === 'H').map(([key]) => key)).toEqual([]);
    // Task K5 (reactive armor) and K6 (DM custom effect) rows.
    expect(everyMapping.filter(([, mapping]) => mapping.convertedBy === 'K').map(([key]) => key).sort())
      .toEqual(['ActionDef.helpAlly', 'ActionDef.splendorAction', 'Automation.armorFullEffect', 'Automation.armorFullHeldEffect', 'Automation.armorHalfEffect',
        // Task K4 (feature grants).
        'Automation.grantsFeatures', 'Automation.groupGrantedFeatures', 'Automation.partyDowntime', 'EffectDef.partyDowntimeGrant',
        // Task K1 (Help an Ally).
        'Automation.helpAllyDie', 'Automation.helpAllyEvasion', 'Automation.helpAllyExperience',
        'EffectDef.dmConsumeOnRoll', 'EffectDef.dmManaged', 'EffectDef.dmUsesMax', 'EffectDef.dmUsesRemaining',
        // Task K2 (source ends).
        'EffectDef.endOnSourceSevere', 'EffectDef.helpAlly', 'RollOption.helpAllyDie',
        // Task K7 (host-linked actors).
        'ActionDef.distributeHope', 'ActionDef.excludeSourceActor', 'ActionDef.target', 'ActionDef.transferHope',
        // Task K8 (remaining host-linked workflows).
        'ActionDef.otherPlayerOnly', 'EffectDef.exclusiveSource',
        // Task K9 (Witch and linked leftovers).
        'ActionDef.benefitsPerAmount', 'Automation.lunarPhases', 'Automation.zeroHopeClearArmor', 'EffectDef.requiresSourceEffect',
        // Task Z4 (the armor.cleared event).
        'Automation.overflowHope',
        // Task Z1 (Witch items and linked pools).
        'ActionDef.witchAction', 'EffectDef.linkedTokenResource', 'EffectDef.witchGrant'].sort());
    expect(everyMapping.filter(([, mapping]) => mapping.convertedBy === 'N').map(([key]) => key).sort())
      .toEqual(['Automation.banishDifficulty', 'RollTrigger.banishDifficulty']);
    expect(attributed.map(([key]) => key)).toEqual(expect.arrayContaining([
      'Automation.spellcastDifficulty', 'ActionDef.costConditions', 'RollOption.diceByFeature', 'RollOption.quantity',
      'RollOption.dieSizes', 'RollOption.input',
      'RollOption.experience', 'Automation.experienceRefund']));
    expect(INVENTORY['Automation.spellcastDifficulty'].note).toMatch(/D2.*not edit a posted roll/);
    expect(INVENTORY['ActionDef.costConditions'].note).toMatch(/D2/);
    expect(everyMapping.filter(([key, mapping]) => mapping.convertedBy && !key.startsWith('ActionDef.')
      && !key.startsWith('RollOption.') && !key.startsWith('RollTrigger.') && !key.startsWith('Automation.') && !key.startsWith('EffectDef.')
      // Task G3a converted the prepared-bonus modifier and the effect-bound resource; G3b2 the chat benefits; G3h the step fallback effect.
      && key !== 'Modifier.consume' && key !== 'ResourceDef.whileEffect' && !key.startsWith('ChatBenefit.')
      && key !== 'Step.fallbackEffect' && !key.startsWith('Mitigation') && !key.startsWith('Companion')
      // Task J1 converted the Beastform categories.
      && !key.startsWith('BeastformDef.')
      // Task RD1 converted the rest benefits (RestBenefit, inherited fields included).
      && !key.startsWith('RestBenefit.') && !key.startsWith('RestMoveModifier.')
      // Task RD3 converted the session and rest reset fields of a resource.
      && !['ResourceDef.session', 'ResourceDef.sessionReset', 'ResourceDef.sessionHope', 'ResourceDef.resetValue', 'ResourceDef.minimumReset'].includes(key))).toEqual([]);
    expect(['RollOption.costConditions', 'RollOption.chatOnly', 'RollTrigger.chatOnly']
      .filter(key => OVERRIDES[key].convertedBy !== 'D')).toEqual([]);
    // Task RD1 delivered the rest benefit's inherited costConditions (D2 delivered the action's).
    for (const key of ['RestBenefit.costConditions'])
      expect(OVERRIDES[key].convertedBy, key).toBe('L2');
  });

  it('attributes the posted-roll conversions of G2a, the claim and trigger rows of G2b, the option rows of G2d and the chat follow-up rows of G2c and G2e to G2', () => {
    expect(everyMapping.filter(([, mapping]) => mapping.convertedBy === 'G2').map(([key]) => key).sort()).toEqual([
      'ActionDef.chatDamage', 'ActionDef.deferSourceUse', 'ActionDef.followUpAction', 'ActionDef.hostOwned', 'ActionDef.hostRollAction',
      'Automation.spellcastSuccessSteps', 'RollOption.damage', 'RollOption.effect', 'RollOption.expendOn', 'RollOption.extraHopeDie',
      'RollOption.keepItem', 'RollOption.matchingDice', 'RollOption.requiresRollOutcome',
      'RollTrigger.actionRoll', 'RollTrigger.advantage', 'RollTrigger.choices', 'RollTrigger.confirm', 'RollTrigger.containsDie',
      'RollTrigger.costConditions', 'RollTrigger.damage', 'RollTrigger.disadvantage', 'RollTrigger.dualityDieBonus', 'RollTrigger.endEffect',
      'RollTrigger.exclusiveRollGroup', 'RollTrigger.halfProficiencyDamage', 'RollTrigger.keepItem', 'RollTrigger.repeatable',
      'RollTrigger.reroll', 'RollTrigger.rerollDualityDie', 'RollTrigger.resourceRoll',
      'RollTrigger.selectAmount', 'RollTrigger.sendRoll', 'RollTrigger.spendHopeAmount', 'RollTrigger.swapDuality', 'RollTrigger.table',
      'RollTrigger.tokenGain', 'RollTrigger.weaponDamage']);
  });

  it('describes every child reference with an inventoried interface', () => {
    const failures: string[] = [];
    for (const [key, mapping] of everyMapping)
      for (const ref of [...(mapping.child ? [mapping.child] : []), ...(mapping.more ?? [])])
        if (!INVENTORIED.includes(ref.type)) failures.push(`${key}: unknown child type ${ref.type}`);
    expect(failures).toEqual([]);
  });
});

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function catalogAutomations(): Array<{ file: string; entry: string; automation: unknown }> {
  const found: Array<{ file: string; entry: string; automation: unknown }> = [];
  for (const file of readdirSync(CATALOG_DIR).filter(name => name.endsWith('.json')).sort()) {
    // The v1 fields the catalogs use, including the v1 originals of the sources R3 rewrote as v2.
    const catalog = JSON.parse(v1CatalogText(file)) as { entries?: unknown[] };
    const visit = (node: unknown, entry: string): void => {
      if (Array.isArray(node)) { node.forEach(item => visit(item, entry)); return; }
      if (!isRecord(node)) return;
      for (const [key, value] of Object.entries(node)) {
        if (key === 'automation' && isRecord(value)) found.push({ file, entry, automation: value });
        else visit(value, entry);
      }
    };
    for (const entry of catalog.entries ?? []) visit(entry, isRecord(entry) ? String(entry.id ?? entry.name) : '?');
  }
  return found;
}

describe('v1 inventory against the real catalogs', () => {
  const automations = catalogAutomations();
  const findings = automations.flatMap(item => inspectAutomation(item.automation).map(finding => ({ ...item, finding })));

  it('finds automation blocks in all nine catalogs', () => {
    expect(new Set(automations.map(item => item.file)).size).toBe(9);
    expect(automations.length).toBeGreaterThan(100);
  });

  it('maps every field path used by the shipped catalogs', () => {
    const unknown = new Map<string, string>();
    for (const { file, entry, finding } of findings)
      if (!finding.mapping && !unknown.has(finding.path)) unknown.set(finding.path, `${file}:${entry}`);
    expect([...unknown].map(([path, where]) => `${path} (first in ${where})`)).toEqual([]);
  });

  it('reports unconverted fields and their owning tasks', () => {
    const all = findings.map(item => item.finding);
    const open = unconverted(all);
    expect(open.every(finding => !finding.mapping || !finding.mapping.converts)).toBe(true);
    const owners = owningTasks(all);
    expect([...owners].sort()).toEqual(owners);
    expect(new Set(owners).size).toBe(owners.length);
  });
});

/**
 * Task M5: a minimal v1 automation that carries the field `key` (`Interface.property`) in its interface's place, with the value
 * `true`; undefined for an interface this does not place.
 */
function carrying(key: string): unknown {
  const [type, field] = key.split('.');
  const action = (extra: Record<string, unknown>) => ({ id: 'a', label: 'A', ...extra });
  switch (type) {
    case 'EffectDef': return { actions: [action({ steps: [{ op: 'effect', effect: { name: 'E', kind: 'buff', [field]: true } }] })] };
    case 'Step': return { actions: [action({ steps: [{ op: 'inventory', [field]: true }] })] };
    case 'RollOption': return { rollOptions: [action({ [field]: true })] };
    case 'RollTrigger': return { rollTriggers: [action({ [field]: true })] };
    case 'RestBenefit': return { rest: { passives: [action({ defaultOn: true, [field]: true })] } };
    case 'RestMoveModifier': return { rest: { modifiers: [{ move: 'Tend to Wounds', bonus: 1, [field]: true }] } };
    case 'MitigationOption': return { mitigation: [action({ [field]: true })] };
    default: return undefined;
  }
}

describe('rejected inventory rows (task M5)', () => {
  const rejected = everyMapping.filter(([, mapping]) => !mapping.converts);

  it('leaves no non-converting row with an open owner: each is rejected with a visible diagnostic', () => {
    expect(rejected.length).toBeGreaterThan(0);
    expect(rejected.filter(([, mapping]) => mapping.owner !== 'rejected').map(([key]) => key)).toEqual([]);
  });

  it('is rejected by the converter on the field itself, so a v1 source using it reports a visible diagnostic', () => {
    const failures: string[] = [];
    for (const [key] of rejected) {
      const automation = carrying(key);
      if (automation === undefined) { failures.push(`${key}: no fixture places this interface`); continue; }
      try {
        convertV1Automation(automation, 'domain-cards', '/automation');
        failures.push(`${key}: converts`);
      } catch (error) {
        if (!(error instanceof CatalogValidationError)) throw error;
        const field = key.split('.')[1];
        if (!error.diagnostics.some(diagnostic => diagnostic.path.endsWith(`/${field}`)))
          failures.push(`${key}: rejected elsewhere (${error.diagnostics.map(diagnostic => `${diagnostic.path} ${diagnostic.code}`).join('; ')})`);
      }
    }
    expect(failures).toEqual([]);
  });
});

describe('inspectAutomation', () => {
  it('walks nested arrays, maps and child objects with index-free paths', () => {
    const findings = inspectAutomation({
      actions: [{ id: 'a', label: 'A', actionRoll: { trait: 'agility' }, steps: [{ op: 'gain', resource: 'r', amount: 1 }] }],
      resources: [{ id: 'r', label: 'R', initial: 1, max: 2, resetOn: 'rest' }],
      bogus: true,
    });
    const byPath = new Map(findings.map(finding => [finding.path, finding]));
    expect(byPath.get('automation.actions[].id')?.mapping?.converts).toBe(true);
    expect(byPath.get('automation.actions[].actionRoll')?.key).toBe('ActionDef.actionRoll');
    expect(byPath.get('automation.actions[].actionRoll')?.mapping?.converts).toBe(true);
    expect(byPath.get('automation.actions[].steps[].op')?.key).toBe('Step.op');
    expect(byPath.get('automation.resources[].resetOn')?.mapping?.converts).toBe(true);
    expect(byPath.get('automation.bogus')?.mapping).toBeUndefined();
    expect(unconverted(findings).map(finding => finding.path).sort())
      .toEqual(['automation.bogus']);
    expect(owningTasks(findings)).not.toContain('A2');
  });
});

describe('v1 inventory document', () => {
  it('matches docs/AUTOMATION_V2_INVENTORY.md', () => {
    const committed = readFileSync(INVENTORY_DOC, 'utf8').replace(/\r\n/g, '\n');
    expect(
      renderInventory() === committed,
      'docs/AUTOMATION_V2_INVENTORY.md is out of date. Regenerate it with `npm run automation:inventory` in the `web` directory.',
    ).toBe(true);
  });
});
