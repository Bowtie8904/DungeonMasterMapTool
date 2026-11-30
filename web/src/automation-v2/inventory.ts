// Machine-checkable inventory: every property of every v1 automation interface and its v2 destination.
// Edit conventions:
//  - One entry per line, keyed "Interface.property". The first helper argument is the plain boolean `converts`;
//    flip it from false to true in the same commit that makes convert-v1.ts convert the field losslessly.
//    A converting entry is always owned by A2 (the helper forces it).
//  - p = expressible with v2 primitives, h = needs a reusable code-backed handler, c = code-owned core rule or integration.
//  - kid(...) says the property value is (an array/map of) another inventoried interface so catalog walking can descend.
//  - OVERRIDES refines inherited ActionDef fields for descendants that do not accept them yet.
//  - UNDECLARED lists data-only fields that no TypeScript interface declares.
// Inline anonymous object types (for example Automation.damage or ActionDef.selectAmount) are mapped by their parent
// property only; their nested keys are not walked.

export type Owner = 'A2' | 'B' | 'C' | 'D' | 'E' | 'F' | 'G' | 'H' | 'I' | 'J' | 'K' | 'L' | 'M';
export type MapsTo = 'primitive' | 'handler' | 'core';
export type Shape = 'object' | 'array' | 'map';

/**
 * Where the child objects of a property live. `path` navigates inside the property value (property names and `[]`
 * for "each array element") and `shape` describes what is found there: one object, an array of objects, or a
 * string-keyed map whose values are objects or arrays of objects (e.g. Record<string, ChatBenefit[]>; the map keys are
 * walked as `*`). `ignore` names container-only keys the walk must not flag as fields of the child type.
 */
export interface ChildRef { type: string; shape: Shape; path?: string; ignore?: readonly string[] }

export interface FieldMapping {
  mapsTo: MapsTo;
  target: string;
  owner: Owner;
  converts: boolean;
  child?: ChildRef;
  more?: readonly ChildRef[];
  note?: string;
}

const make = (mapsTo: MapsTo, converts: boolean, target: string, owner: Owner, note?: string): FieldMapping =>
  ({ mapsTo, target, owner: converts ? 'A2' : owner, converts, ...(note ? { note } : {}) });
const p = (converts: boolean, target: string, owner: Owner, note?: string) => make('primitive', converts, target, owner, note);
const h = (converts: boolean, target: string, owner: Owner, note?: string) => make('handler', converts, target, owner, note);
const c = (converts: boolean, target: string, owner: Owner, note?: string) => make('core', converts, target, owner, note);
const kid = (m: FieldMapping, type: string, shape: Shape = 'object', path?: string, ignore?: readonly string[]): FieldMapping => {
  const ref: ChildRef = { type, shape, ...(path ? { path } : {}), ...(ignore ? { ignore } : {}) };
  return m.child ? { ...m, more: [...(m.more ?? []), ref] } : { ...m, child: ref };
};

const DAMAGE_BEFORE = 'trigger:event + event:damage.before + step:adjustDamage';
const DEATH = 'core:death-resolution';
const WILDSHAPE = 'handler:wildshape-transformation';
const COMPANION = 'handler:companion-lifecycle';
const STANCE = 'handler:stance-focus';
const LINKED = 'handler:linked-grant';
const HOST_ROLL = 'handler:host-roll-modifier';
const PARTY = 'handler:party-grant';
const REACTIVE = 'handler:reactive-armor';
const DM_EFFECT = 'handler:dm-custom-effect';
const MULTI_DICE = 'handler:multi-target-dice';
const SPLENDOR = 'handler:splendor-workflow';
const MUTAGEN = 'handler:paired-mutagen';
const VAULT = 'handler:card-vaulting';
const REST_PASSIVE_NOTE = 'Rest benefits become rest.started rules; rest.move modifiers become rest.move rules.';

export const ROOT = 'Automation';

/** Interfaces that extend another; property lookup walks this chain. */
export const PARENTS: Readonly<Record<string, string>> = {
  RollOption: 'ActionDef',
  RollTrigger: 'ActionDef',
  RestBenefit: 'ActionDef',
};

export const INVENTORY: Readonly<Record<string, FieldMapping>> = {
  // ---- Modifier -------------------------------------------------------------------------------------------------
  'Modifier.min': p(true, 'step:modify + expr:max', 'A2'),
  'Modifier.max': p(true, 'step:modify + expr:min', 'A2'),
  'Modifier.divisor': p(true, 'step:modify + expr:floor', 'A2'),
  'Modifier.round': p(true, 'step:modify + expr:ceil + expr:floor', 'A2'),
  'Modifier.hopeMin': p(true, 'rule.condition + expr:actor', 'A2'),
  'Modifier.requiresArmor': p(false, 'rule.condition + expr:equipped', 'C', 'Requires testing for any active armor; equipped() currently requires a specific catalog ID.'),
  'Modifier.markedHpDivisor': p(false, 'step:modify + expr:actor + expr:floor', 'C', 'floor(marked HP / divisor); reads actor.hp.marked.'),
  'Modifier.markedHpMultiplier': p(false, 'step:modify + expr:actor', 'C', 'marked HP x multiplier; reads actor.hp.marked.'),
  'Modifier.markedStressMultiplier': p(false, 'step:modify + expr:actor', 'C', 'marked Stress x multiplier; reads actor.stress.marked.'),
  'Modifier.loadoutDomain': p(true, 'rule.condition + expr:loadoutCount', 'A2'),
  'Modifier.traitValue': p(true, 'step:modify + expr:actor', 'A2'),
  'Modifier.stat': p(true, 'step:modify', 'A2'),
  'Modifier.roll': p(true, 'trigger:roll + step:rollModifier', 'A2'),
  'Modifier.value': p(true, 'step:modify + step:rollModifier', 'A2'),
  'Modifier.dice': p(true, 'step:rollModifier', 'A2'),
  'Modifier.diceByLevel': p(true, 'step:rollModifier + expr:actor', 'A2'),
  'Modifier.consume': p(false, 'step:rollModifier + step:removeEffect', 'C', 'Not converted: the modifier is removed after it was applied to a matching roll.'),
  'Modifier.requiresEffect': p(true, 'rule.condition + expr:hasEffect', 'A2'),
  'Modifier.armorFull': p(true, 'rule.condition + expr:track', 'A2'),
  'Modifier.weapon': p(true, 'rule.condition + expr:equipped', 'A2'),

  // ---- EffectDef ------------------------------------------------------------------------------------------------
  'EffectDef.helpAlly': h(false, HOST_ROLL, 'K', 'Host-owned roll modification for an ally (Help Ally).'),
  'EffectDef.disadvantageDie': p(false, 'effect.automation + step:dualityDice', 'C', 'dualityDice operation disadvantageDie inside an effect roll rule.'),
  'EffectDef.dmManaged': h(false, DM_EFFECT, 'K'),
  'EffectDef.dmUsesRemaining': h(false, DM_EFFECT, 'K'),
  'EffectDef.dmUsesMax': h(false, DM_EFFECT, 'K'),
  'EffectDef.dmConsumeOnRoll': h(false, DM_EFFECT, 'K'),
  'EffectDef.unloadedWeapon': p(false, 'step:reloading + effect.automation', 'C', 'Host-created Reloading debuff; v2 reloading step applies it.'),
  'EffectDef.endOnAction': p(false, 'effect.ends', 'C', 'End condition on event action.used.'),
  'EffectDef.surgeResource': p(false, 'trigger:watch + step:removeEffect + step:change', 'C', 'Wild Surge: ends when the pool exceeds 6, resets it and marks Stress.'),
  'EffectDef.maintainOnAction': p(false, 'effect.ends + expr:results', 'C', 'Retains the effect only when the named action option was selected (Force of Nature).'),
  'EffectDef.endOnAttack': p(false, 'effect.ends', 'C', 'End condition on event attack.made.'),
  'EffectDef.deathrun': h(false, MULTI_DICE, 'H'),
  'EffectDef.deathrunRoll': h(false, MULTI_DICE, 'H', 'Saved dice pools of the activation.'),
  'EffectDef.deathrunRemaining': h(false, MULTI_DICE, 'H'),
  'EffectDef.consumeLongRestMove': p(false, 'step:restConfig + effect.ends', 'L', 'Recovery: allows one long-rest move in a short rest, then ends on event rest.move.'),
  'EffectDef.vitality': p(false, 'step:grant', 'I', 'Vitality effect.'),
  'EffectDef.vitalityTotalChanges': p(false, 'step:grant', 'I', 'Hit Point / Stress slot totals granted by Vitality.'),
  'EffectDef.onlineCondition': c(false, 'core:token-condition', 'G', 'Host token status icon bound to the effect.'),
  'EffectDef.manualChanges': c(false, 'core:manual-effect', 'B', 'Recorded sheet-edit deltas; never added as stat modifiers.'),
  'EffectDef.rest': kid(kid(p(false, 'step:restConfig + trigger:event + event:rest.started + event:rest.move', 'L', REST_PASSIVE_NOTE), 'RestBenefit', 'array', 'passives'), 'RestMoveModifier', 'array', 'modifiers'),
  'EffectDef.exclusiveSource': h(false, LINKED, 'K'),
  'EffectDef.endOnMarkedHpCount': p(false, 'effect.ends', 'C', 'End condition on event hp.marked with a count.'),
  'EffectDef.witchGrant': h(false, LINKED, 'K'),
  'EffectDef.witchLinked': h(false, LINKED, 'K'),
  'EffectDef.activationId': h(false, LINKED, 'K', 'Host-stamped activation that ties a recipient effect to its caster effect.'),
  'EffectDef.requiresSourceEffect': h(false, LINKED, 'K'),
  'EffectDef.resources': kid(p(false, 'step:resource + effect.automation', 'C', 'Effect-owned pools.'), 'ResourceDef', 'array'),
  'EffectDef.tokenResource': p(false, 'trigger:watch + step:removeEffect + expr:resource', 'C', 'Effect disappears when the named token resource reaches 0.'),
  'EffectDef.linkedTokenResource': h(false, LINKED, 'K', 'Host-owned tokens on the caster source card (Invisibility).'),
  'EffectDef.endOnMarkedHp': p(false, 'effect.ends', 'C', 'End condition on event hp.marked.'),
  'EffectDef.endOnDealtDamage': p(false, 'effect.ends', 'C', 'End condition on event damage.dealt.'),
  'EffectDef.partyDowntimeGrant': h(false, PARTY, 'K'),
  'EffectDef.dicePool': p(false, 'expr:state', 'B', 'References the pool of Automation.dicePool by id; faces persist as number-array state pool-<id> on the declaring source.'),
  'EffectDef.requiresCompanion': h(false, COMPANION, 'J'),
  'EffectDef.counter': p(false, 'step:state + effect.automation', 'B', 'Persisted as effect-owned number state counter; max and maxByLevel are derived, not saved.'),
  'EffectDef.earthAuraGrant': p(false, 'step:applyEffect + step:selectTargets', 'I', 'Druid Aura grant.'),
  'EffectDef.group': p(false, 'effect.stacking', 'C', 'Applying an effect replaces non-DM-managed effects with the same group.'),
  'EffectDef.requiresEffect': p(false, 'effect.ends + expr:hasEffect', 'C', 'The effect is removed when its parent effect is gone.'),
  'EffectDef.endOnDamage': p(false, 'effect.ends', 'C', 'End condition on event damage.after with a minimum severity.'),
  'EffectDef.endAfterIncomingDamage': p(false, 'effect.ends', 'C', 'End condition on event damage.after.'),
  'EffectDef.beastform': h(false, WILDSHAPE, 'J'),
  'EffectDef.features': kid(p(false, 'effect.automation', 'C', 'Features granted while the effect is active; their automation becomes effect rules.'), 'Automation', 'object', '[].automation'),
  'EffectDef.weapon': kid(h(false, WILDSHAPE, 'J', 'Replacement weapon (beastform attack).'), 'Automation', 'object', 'automation'),
  'EffectDef.stance': h(false, 'step:setMode + ' + STANCE, 'F', 'Marks a Brawler stance effect; setMode owns the mode, the handler owns Focus.'),
  'EffectDef.mitigation': kid(p(false, DAMAGE_BEFORE, 'L'), 'MitigationOption', 'array'),
  'EffectDef.damage': p(false, 'step:damageRules', 'C', 'Passive weapon damage rules carried by an effect.'),
  'EffectDef.name': p(true, 'effect.name', 'A2'),
  'EffectDef.kind': p(true, 'effect.kind', 'A2'),
  'EffectDef.until': p(true, 'effect.duration', 'A2'),
  'EffectDef.text': p(true, 'effect.text', 'A2'),
  'EffectDef.modifiers': kid(p(true, 'effect.automation + step:modify', 'A2'), 'Modifier', 'array'),
  'EffectDef.blocksMovement': c(false, 'core:token-movement', 'G', 'Host prevents token movement while active.'),
  'EffectDef.unconsciousHp': c(false, DEATH, 'L'),
  'EffectDef.spectralHp': c(false, DEATH, 'L'),
  'EffectDef.phaseMovement': c(false, DEATH, 'L', 'Spectral Form wall phasing is a host token rule.'),
  'EffectDef.lifeWard': c(false, DEATH, 'L'),
  'EffectDef.endOnSourceSevere': p(false, 'effect.ends', 'K', 'End condition with actor source: the caster takes Severe damage.'),
  'EffectDef.sourceActorId': c(false, 'core:effect-instance', 'B', 'Runtime provenance (expr:source); never authored.'),
  'EffectDef.sourceKey': c(false, 'core:effect-instance', 'B', 'Runtime provenance (expr:source); never authored.'),
  'EffectDef.unique': p(false, 'effect.stacking', 'C', 'Re-applying replaces the existing effect.'),
  'EffectDef.lockedHp': h(false, MUTAGEN, 'J', 'HP cost of extra mutagen benefits; also raises the core healing floor.'),
  'EffectDef.die': kid(p(false, 'step:rollModifier', 'C', 'Die the buff offers (dice, diceByLevel, diceByFeature).'), 'RollOption'),
  'EffectDef.rollOptions': kid(p(false, 'effect.automation + trigger:roll + step:rollModifier', 'C'), 'RollOption', 'array'),
  'EffectDef.rollTriggers': kid(p(false, 'effect.automation + trigger:roll', 'C'), 'RollTrigger', 'array'),
  'EffectDef.actions': kid(p(false, 'effect.automation + trigger:action', 'C'), 'ActionDef', 'array'),

  // ---- ChatBenefit ----------------------------------------------------------------------------------------------
  'ChatBenefit.texts': p(false, 'rule.texts', 'G'),
  'ChatBenefit.cost': p(false, 'step:spend', 'G'),
  'ChatBenefit.sourceOnly': p(false, 'rule.condition + expr:source', 'G', 'Restricts the claim to the source actor.'),
  'ChatBenefit.report': p(false, 'step:report', 'G'),
  'ChatBenefit.transferStress': p(false, 'step:selectTargets + step:change', 'G', 'Host-validated exclusive paired-sheet Stress transaction.'),
  'ChatBenefit.id': p(false, 'rule.id', 'G'),
  'ChatBenefit.label': p(false, 'rule.label', 'G'),
  'ChatBenefit.steps': kid(p(false, 'rule.steps', 'G'), 'Step', 'array'),
  'ChatBenefit.featureAction': p(false, 'rule.id + expr:source', 'G', 'Source tag featureAction:<key>:<id>; becomes the originating rule reference.'),
  'ChatBenefit.exclusiveClaim': p(false, 'step:selectTargets + step:change', 'G', 'Only one claimant per invitation; host validates the claim.'),

  // ---- Step -----------------------------------------------------------------------------------------------------
  'Step.itemId': c(false, 'core:rest-lifecycle', 'L', 'Host adds an approved consumable to the inventory (rest-chat craft); no catalog uses it.'),
  'Step.minimumAmount': p(true, 'step:change + expr:max', 'A2'),
  'Step.fallbackEffect': kid(p(false, 'step:branch + step:applyEffect', 'C', 'Effect applied when the resource is not available.'), 'EffectDef'),
  'Step.op': p(true, 'step:change + step:applyEffect', 'A2', 'Converts clear, gain, mark and effect; the inventory op (see itemId) is not converted.'),
  'Step.resource': p(true, 'step:change', 'A2'),
  'Step.amount': p(true, 'step:change', 'A2'),
  'Step.effect': kid(p(true, 'step:applyEffect', 'A2'), 'EffectDef'),

  // ---- ActionDef ------------------------------------------------------------------------------------------------
  'ActionDef.helpAlly': h(false, HOST_ROLL, 'K'),
  'ActionDef.texts': p(true, 'rule.texts', 'A2'),
  'ActionDef.requiresResource': p(true, 'rule.condition + expr:resource', 'A2'),
  'ActionDef.resourceEmpty': p(true, 'rule.condition + expr:resource', 'A2'),
  'ActionDef.summon': p(false, 'step:createEntity + step:requestAmount', 'C', 'Adds up to count Entities to unlocked circles within the group maximum.'),
  'ActionDef.table': kid(p(false, 'step:table', 'C', 'Roll dice, pick the outcome by range and run its steps.'), 'Step', 'array', 'outcomes[].steps'),
  'ActionDef.minimumHope': p(true, 'rule.condition + expr:actor', 'A2'),
  'ActionDef.refreshUses': p(false, 'resource.reset + step:change', 'L', 'Refreshes rest-limited uses as if a rest had been taken.'),
  'ActionDef.portions': p(false, 'step:resource + step:consumeItem', 'C', 'Consume the unit only when the portion pool is empty, then refill it.'),
  'ActionDef.keepItem': p(true, 'rule.presentation.keepItem', 'A2'),
  'ActionDef.doomsday': kid(p(false, 'step:forEach + step:roll + step:applyEffect', 'C', 'Rolls each Hope slot, scars below 12 and grants the effect on the first 12.'), 'EffectDef', 'object', 'effect'),
  'ActionDef.splendorAction': h(false, SPLENDOR, 'K'),
  'ActionDef.otherPlayerOnly': h(false, SPLENDOR, 'K'),
  'ActionDef.benefitsPerAmount': h(false, SPLENDOR, 'K'),
  'ActionDef.excludeSourceActor': h(false, SPLENDOR, 'K'),
  'ActionDef.selectAmount': p(false, 'step:requestAmount', 'C', 'Inline {resource,label,min,store,base,addToRoll,heal}; the chosen amount is a named result.'),
  'ActionDef.castTokens': p(false, 'step:requestAmount + step:spend + expr:results', 'C', 'Uncertain: spends tokens and keeps the count on the roll for spentTokenDamage.'),
  'ActionDef.selectedAmount': p(false, 'expr:results', 'C', 'Runtime value of the chosen amount; never authored.'),
  'ActionDef.spentTokenDamage': p(false, 'step:damageRoll + expr:results', 'C', 'Damage dice per token spent by castTokens.'),
  'ActionDef.layerRoll': p(false, 'step:forEach + step:chatRoll + step:branch', 'C', 'One d6 per layer; any 5 or higher prevents the attack.'),
  'ActionDef.hostOwned': c(false, 'core:host-batch', 'G', 'Selects the host-transactional endpoint; v2 batches are atomic for every action.'),
  'ActionDef.removeFear': p(false, 'step:changeFear', 'C'),
  'ActionDef.bloodAutomation': c(false, 'core:host-batch', 'G', 'Host capability flag for the Bloodbath workflow.'),
  'ActionDef.deferSourceUse': p(false, 'step:use', 'C', 'Checks the source use limit at the roll and consumes it in a later step.'),
  'ActionDef.hostRollAction': c(false, 'core:host-batch', 'G', 'Host-owned cast through the transactional endpoint.'),
  'ActionDef.specialAction': p(false, 'step:grant + step:selectTargets + step:changeFear + step:chatRoll', 'I', 'Uncertain: vitality (I), massDisguise and nightTerror are bespoke card actions expressible with generic steps.'),
  'ActionDef.toggleEffect': kid(p(false, 'step:branch + step:applyEffect + step:removeEffect', 'C', 'Adds the effect, or removes it when already active.'), 'EffectDef'),
  'ActionDef.copycat': h(false, 'handler:card-borrowing', 'J'),
  'ActionDef.giveFear': p(false, 'step:changeFear', 'C'),
  'ActionDef.chatDamage': p(false, 'step:damageRoll', 'C', 'Damage posted to chat from the action.'),
  'ActionDef.excludesEffect': p(true, 'rule.condition + expr:hasEffect', 'A2'),
  'ActionDef.vaultSource': h(false, VAULT, 'J'),
  'ActionDef.resourceRoll': p(false, 'step:requestAmount + step:spend + step:damageRoll', 'C', 'Spend N of a resource (gold counts handfuls of 10) and roll N dice.'),
  'ActionDef.codexSwap': h(false, VAULT, 'J', 'Uncertain: swaps a vaulted/codex card; grouped with card vaulting.'),
  'ActionDef.requiresZeroHope': p(true, 'rule.condition + expr:actor', 'A2'),
  'ActionDef.loadoutDomain': p(true, 'rule.condition + expr:loadoutCount', 'A2'),
  'ActionDef.hopeDice': p(false, 'step:requestAmount + step:spend + step:damageRoll', 'C', 'Spend N Hope and roll N dice.'),
  'ActionDef.witchAction': h(false, LINKED, 'K'),
  'ActionDef.patronDice': p(false, 'step:resource + step:chatRoll + step:change', 'I', 'Warlock Patron Dice (heal, vengeance, ire).'),
  'ActionDef.spendFavor': p(false, 'step:spend + step:resource', 'I', 'Warlock Favor.'),
  'ActionDef.menacingReach': p(false, 'step:applyEffect', 'I', 'Warlock progression feature.'),
  'ActionDef.usesSource': p(true, 'step:use', 'A2'),
  'ActionDef.magicOnly': p(false, 'rule.condition + expr:event', 'C', 'Restricts the option or trigger to magic damage.'),
  'ActionDef.channelRawPower': kid(p(false, 'step:applyEffect', 'I', 'Druid Channel: Raw Power effect.'), 'EffectDef'),
  'ActionDef.chooseEffects': kid(p(false, 'step:choose + step:applyEffect', 'C', 'count options, each with its effect and optional trait choice.'), 'EffectDef', 'object', 'options[].effect'),
  'ActionDef.rollDicePool': p(false, 'step:roll + step:setState', 'B', 'Rolls the persisted dice pool (Prayer Dice).'),
  'ActionDef.weaponRanges': p(false, 'rule.condition + expr:equipped', 'C'),
  'ActionDef.requiresCompanion': h(false, COMPANION, 'J'),
  'ActionDef.confirm': p(false, 'rule.presentation.confirm', 'D'),
  'ActionDef.companion': h(false, COMPANION, 'J', 'comfortHope / comfortStress companion actions.'),
  'ActionDef.beastform': h(false, WILDSHAPE, 'J'),
  'ActionDef.assumeBeastform': h(false, WILDSHAPE, 'J', 'Item transformation into a fixed Beastform category.'),
  'ActionDef.evolution': h(false, WILDSHAPE, 'J'),
  'ActionDef.channel': p(false, 'step:choose + step:setState', 'I', 'Druid Channel.'),
  'ActionDef.aura': p(false, 'step:applyEffect + step:selectTargets', 'I', 'Druid Aura.'),
  'ActionDef.report': p(true, 'step:report', 'A2'),
  'ActionDef.weaponRange': p(false, 'rule.condition + expr:equipped', 'C'),
  'ActionDef.shiftStance': h(false, 'step:setMode + ' + STANCE, 'F'),
  'ActionDef.refocus': h(false, 'step:setMode + ' + STANCE, 'F'),
  'ActionDef.requiresFeature': p(true, 'rule.condition + expr:hasFeature', 'A2'),
  'ActionDef.excludesFeature': p(true, 'rule.condition + expr:hasFeature', 'A2'),
  'ActionDef.deathMove': c(false, DEATH, 'L', 'Chooses a death move (risk or avoid); resolution stays code-owned.'),
  'ActionDef.id': p(true, 'rule.id', 'A2'),
  'ActionDef.label': p(true, 'rule.label', 'A2'),
  'ActionDef.timing': p(true, 'trigger:action', 'A2'),
  'ActionDef.chatOnly': p(true, 'trigger:action', 'A2'),
  'ActionDef.followUpAction': p(false, 'step:call', 'C', 'Points at a chatOnly action that opens an action roll.'),
  'ActionDef.downtime': c(false, 'core:rest-lifecycle + trigger:event + event:rest.move + step:table', 'L', 'Downtime move metadata (rest kind, additional, consumeItem, host-added craft recipe, table).'),
  'ActionDef.cost': p(true, 'step:spend', 'A2'),
  'ActionDef.costConditions': kid(p(false, 'step:branch + step:spend + expr:actor', 'C', 'Conditional cost replacement.'), 'SheetCondition', 'array', undefined, ['cost']),
  'ActionDef.mutagens': kid(h(false, MUTAGEN, 'J', 'Paired mutagen choices; benefits[].effect is walked.'), 'EffectDef', 'object', 'benefits[].effect'),
  'ActionDef.steps': kid(p(true, 'rule.steps', 'A2'), 'Step', 'array'),
  'ActionDef.uses': p(true, 'step:use + resource.reset', 'A2'),
  'ActionDef.sendRoll': p(false, 'step:chatRoll', 'C', 'Plain roll posted to chat, optionally added to Evasion.'),
  'ActionDef.actionRoll': p(false, 'step:requestRoll', 'C', 'Opens the Duality/attack/spellcast roll dialog.'),
  'ActionDef.ancestryChoice': p(false, 'step:choose + step:setState', 'I', 'Character-creation ancestry or feature choice.'),
  'ActionDef.endEffect': p(false, 'step:removeEffect', 'C'),
  'ActionDef.requiresEffect': p(true, 'rule.condition + expr:hasEffect', 'A2'),
  'ActionDef.damage': p(false, 'step:damageRoll', 'C', 'Damage dice, proficiency or fixed, damage type.'),
  'ActionDef.target': p(false, 'step:selectTargets', 'G', 'actor, anyActor, party or allActors targeting.'),
  'ActionDef.chatBenefits': kid(p(false, 'trigger:action + step:selectTargets', 'G', 'Chat-claimed benefits.'), 'ChatBenefit', 'array'),
  'ActionDef.allowSourceOwner': p(false, 'step:selectTargets', 'G'),
  'ActionDef.transferHope': p(false, 'step:selectTargets + step:requestAmount + step:change', 'G', 'Ask for an ally and a positive amount.'),
  'ActionDef.distributeHope': p(false, 'step:selectTargets + step:requestAmount + step:change', 'G', 'Host-validated allocation of 1 to N Hope among PCs.'),
  'ActionDef.check': p(false, 'step:roll + step:branch + step:change', 'C', 'Inline {dice,unless,mark,success,gain}; gain focus belongs to the Brawler (F).'),

  // ---- ResourceDef ----------------------------------------------------------------------------------------------
  'ResourceDef.sessionReset': p(false, 'resource.reset', 'C', 'Reset per session to this value.'),
  'ResourceDef.resetValue': p(false, 'resource.reset', 'C', 'Rest regeneration value (reset.to).'),
  'ResourceDef.minimumReset': p(false, 'resource.reset', 'C', 'reset.minimum.'),
  'ResourceDef.cardOnly': p(true, 'resource.cardOnly', 'A2'),
  'ResourceDef.group': p(true, 'resource.group', 'A2'),
  'ResourceDef.groupMax': p(true, 'resource.groupMax', 'A2'),
  'ResourceDef.whileEffect': p(false, 'trigger:watch + expr:hasEffect + step:resource', 'C', 'Value is 0 unless the named effect is active.'),
  'ResourceDef.sessionHope': p(false, 'resource.reset + trigger:event + event:session.started + step:change', 'I', 'Slayer Dice: unspent dice convert into capped Hope before the new session.'),
  'ResourceDef.id': p(true, 'step:resource', 'A2'),
  'ResourceDef.label': p(true, 'step:resource', 'A2'),
  'ResourceDef.initial': p(true, 'resource.initial', 'A2'),
  'ResourceDef.max': p(true, 'resource.max', 'A2'),
  'ResourceDef.session': p(false, 'resource.reset', 'C', 'reset.per = session.'),
  'ResourceDef.longRestLoss': p(true, 'resource.loss', 'A2'),
  'ResourceDef.resetOn': p(true, 'resource.reset', 'A2'),

  // ---- RollOption (extends ActionDef) ---------------------------------------------------------------------------
  'RollOption.helpAllyDie': h(false, HOST_ROLL, 'K'),
  'RollOption.dieSizes': p(false, 'step:choose + step:rollModifier', 'C', 'Die size dropdown replacing dice.'),
  'RollOption.expendOn': p(false, 'trigger:roll + step:branch + step:resource', 'C', 'When the die shows this face the requiresResource pool is emptied and reported.'),
  'RollOption.deathrun': h(false, MULTI_DICE, 'H'),
  'RollOption.traitChoices': p(false, 'step:choose + step:rollModifier', 'C', 'Dropdown of traits.'),
  'RollOption.requiresRollOutcome': p(false, 'rule.condition + expr:event', 'C'),
  'RollOption.chooseTrait': p(false, 'step:choose', 'C'),
  'RollOption.maximizeDie': p(false, 'step:editDice', 'C'),
  'RollOption.linkedDamageTrait': p(false, 'step:damageRoll + expr:actor', 'C'),
  'RollOption.linkedDamageMultiplier': p(false, 'step:damageRoll + expr:actor', 'C'),
  'RollOption.allResourceDice': p(false, 'step:damageRoll + expr:resource', 'C', 'Roll every die of the resource pool.'),
  'RollOption.advantageDie': p(false, 'step:dualityDice', 'C'),
  'RollOption.magicDamage': p(false, 'step:damageRoll', 'C', 'Changes weapon damage to magic.'),
  'RollOption.rerollBelow': p(false, 'step:editDice', 'C', 'Declared but unused by the catalogs.'),
  'RollOption.resourceMultiplier': p(false, 'step:rollModifier + expr:resource', 'C'),
  'RollOption.traitValue': p(false, 'step:rollModifier + expr:actor', 'C'),
  'RollOption.derivedProficiency': p(false, 'step:rollModifier + expr:actor', 'C', 'Uses current Proficiency including bonuses.'),
  'RollOption.experience': p(false, 'step:spend + step:rollModifier', 'C', 'Pay Stress for an Experience-based bonus.'),
  'RollOption.preserveEffect': p(false, 'step:spend + step:removeEffect', 'C', 'Pays to keep an effect that would end.'),
  'RollOption.condition': kid(p(false, 'rule.condition + expr:actor', 'C'), 'SheetCondition'),
  'RollOption.secondaryWeaponDie': p(false, 'step:damageRoll + expr:equipped', 'C'),
  'RollOption.diceResource': p(false, 'step:rollModifier + step:spend + expr:resource', 'I', 'Slayer Dice: dice come from the resource.'),
  'RollOption.matchingDice': p(false, 'step:damageRules', 'C', 'Sacred Resonance damage rules.'),
  'RollOption.effectValue': p(false, 'step:rollModifier + expr:state', 'C', 'Option value is the effect counter value.'),
  'RollOption.rerollBelowProficiency': p(false, 'step:editDice', 'I', 'Slayer Dice reroll.'),
  'RollOption.exclusive': p(false, 'step:choose', 'C', 'Mutually exclusive options.'),
  'RollOption.combo': p(false, 'step:rollModifier', 'C', 'Uncertain: attack combo option.'),
  'RollOption.proficiency': p(false, 'step:rollModifier + step:damageRoll', 'C', 'Attack-only bonus carried to that attack Damage button.'),
  'RollOption.roll': p(true, 'trigger:roll', 'A2'),
  'RollOption.value': p(true, 'step:rollModifier', 'A2'),
  'RollOption.dice': p(true, 'step:rollModifier', 'A2'),
  'RollOption.diceByLevel': p(true, 'step:rollModifier + expr:actor', 'A2'),
  'RollOption.diceByFeature': p(false, 'step:rollModifier + expr:hasFeature', 'C'),
  'RollOption.diceConditions': kid(p(false, 'step:rollModifier + rule.condition', 'C'), 'SheetCondition', 'array', undefined, ['dice', 'dieSize']),
  'RollOption.excludeRolls': p(false, 'rule.condition + expr:event', 'C', 'The converter reads excludeRolls only on triggers.'),
  'RollOption.multiplier': p(false, 'step:rollModifier', 'C', 'multiplier 2 doubles the total.'),
  'RollOption.description': p(true, 'rule.description', 'A2'),
  'RollOption.uses': p(true, 'step:use + resource.reset', 'A2'),
  'RollOption.consumeItem': p(true, 'step:consumeItem', 'A2'),
  'RollOption.effect': kid(p(false, 'step:applyEffect + rule.condition + expr:hasEffect', 'C', 'Started by the first roll selecting the option; pre-selects and frees it while active.'), 'EffectDef'),
  'RollOption.weapon': p(true, 'rule.condition + expr:equipped', 'A2'),
  'RollOption.defaultOn': p(true, 'trigger:roll', 'A2'),
  'RollOption.advantage': p(false, 'step:dualityDice', 'C'),
  'RollOption.ignoreDisadvantage': p(false, 'step:dualityDice', 'C'),
  'RollOption.requiresEffect': p(true, 'rule.condition + expr:hasEffect', 'A2'),
  'RollOption.hopeDie': p(false, 'step:dualityDice', 'C', 'Replaces the Hope die with a d20.'),
  'RollOption.extraHopeDie': p(false, 'step:dualityDice + step:resource', 'C', 'Extra Hope die kept when higher; dismissed when the resource is empty.'),
  'RollOption.fearDie': p(false, 'step:dualityDice', 'C', 'Replaces the Fear die with a d20.'),
  'RollOption.input': p(false, 'step:requestAmount', 'C', 'Inline {label,default,min,max,source}.'),
  'RollOption.quantity': p(false, 'step:requestAmount', 'C', 'Inline {resource,label,max}.'),
  'RollOption.required': p(true, 'trigger:roll', 'A2'),
  'RollOption.damageDie': p(false, 'step:damageRoll', 'C', 'Attack damage uses a die of this size for the weapon dice.'),
  'RollOption.weaponName': p(false, 'rule.condition + expr:equipped', 'C'),

  // ---- RollTrigger (extends ActionDef) --------------------------------------------------------------------------
  'RollTrigger.damageSource': p(false, 'rule.condition + expr:event', 'C'),
  'RollTrigger.rerollAnyDie': p(false, 'step:editDice', 'C'),
  'RollTrigger.spellDomain': p(false, 'rule.condition + expr:hasCard', 'C'),
  'RollTrigger.weaponDamage': p(false, 'rule.condition + expr:event', 'C'),
  'RollTrigger.containsDie': p(false, 'step:editDice', 'C'),
  'RollTrigger.deathrunResult': h(false, MULTI_DICE, 'H'),
  'RollTrigger.damageDiceBelow': p(false, 'step:editDice', 'C'),
  'RollTrigger.halfProficiencyDamage': p(false, 'step:damageRoll + step:editDice', 'C', 'Glancing Blow: half Proficiency damage.'),
  'RollTrigger.rerollDualityDie': p(false, 'step:dualityDice', 'C'),
  'RollTrigger.criticalOnly': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.exclusiveRollGroup': p(false, 'rule.condition + expr:event', 'C', 'Only one trigger of the group may run per roll.'),
  'RollTrigger.successIfKnown': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.banishDifficulty': p(false, 'step:rollDifficulty + expr:state', 'B', 'Reads the difficulty stored on the loadout card.'),
  'RollTrigger.spendHopeAmount': p(false, 'step:requestAmount + step:spend', 'C'),
  'RollTrigger.automatic': p(true, 'trigger:roll', 'A2'),
  'RollTrigger.failedOnly': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.rerollResourceDice': p(false, 'step:editDice', 'I', 'Slayer Dice reroll.'),
  'RollTrigger.primaryWeapon': p(true, 'trigger:roll', 'A2'),
  'RollTrigger.repeatable': p(false, 'rule.condition + expr:event', 'C', 'May run more than once per roll.'),
  'RollTrigger.magicAction': p(false, 'rule.condition + expr:event', 'C'),
  'RollTrigger.damageDice': p(false, 'step:editDice', 'I', 'Reroll or double the damage dice (Slayer).'),
  'RollTrigger.disadvantage': p(false, 'step:dualityDice', 'C', 'Rebounding: reroll with an added disadvantage die.'),
  'RollTrigger.choices': kid(p(false, 'step:choose + step:applyEffect', 'C', 'Choices carry id, label, texts, addDice and steps.'), 'Step', 'array', '[].steps'),
  'RollTrigger.dualityDieBonus': p(false, 'step:dualityDice', 'C'),
  'RollTrigger.advanceEffect': p(false, 'step:counter + step:removeEffect', 'C', 'Uncertain: Guardian roll that advances the named effect.'),
  'RollTrigger.swapDuality': p(false, 'step:dualityDice', 'C'),
  'RollTrigger.addDice': p(true, 'step:rollModifier', 'A2'),
  'RollTrigger.on': p(true, 'trigger:roll', 'A2'),
  'RollTrigger.excludeRolls': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.when': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.difficulty': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.die': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.matchResource': p(true, 'rule.condition + expr:resource', 'A2'),
  'RollTrigger.reroll': p(false, 'step:dualityDice', 'C'),
  'RollTrigger.advantage': p(false, 'step:dualityDice', 'C'),
  'RollTrigger.requiresEffect': p(true, 'rule.condition + expr:hasEffect', 'A2'),
  'RollTrigger.endEffect': p(false, 'step:removeEffect', 'C'),
  'RollTrigger.description': p(true, 'rule.description', 'A2'),
  'RollTrigger.audience': p(true, 'trigger:roll', 'A2'),
  'RollTrigger.outcome': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.weapon': p(false, 'rule.condition + expr:equipped', 'C', 'Named attack weapon; the converter reads weapon only on options.'),
  'RollTrigger.weaponAttack': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.anyWeapon': p(true, 'trigger:roll', 'A2'),
  'RollTrigger.tokenGain': p(false, 'step:requestAmount + step:resource', 'C', 'Asks a positive amount up to max and gains tokens.'),
  'RollTrigger.rollSection': p(true, 'trigger:roll', 'A2'),

  // ---- Automation -----------------------------------------------------------------------------------------------
  'Automation.tokenLight': c(false, 'core:token-light', 'G'),
  'Automation.tokenLightSettings': c(false, 'core:token-light', 'G'),
  'Automation.helpAllyEvasion': h(false, HOST_ROLL, 'K'),
  'Automation.helpAllyExperience': h(false, HOST_ROLL, 'K'),
  'Automation.helpAllyDie': h(false, HOST_ROLL, 'K'),
  'Automation.texts': p(true, 'automation.texts', 'A2'),
  'Automation.attach': kid(p(false, 'step:attach', 'C', 'Attachable item payload.'), 'AttachmentDef'),
  'Automation.hideSpellcast': p(false, 'automation.presentation.hideProseControls', 'D'),
  'Automation.spellcastSuccessSteps': kid(p(false, 'trigger:roll + step:rollOutcome', 'C', 'Steps run on a successful spellcast.'), 'Step', 'array'),
  'Automation.unarmoredBase': c(false, 'core:unarmored-base', 'L', 'Inline {score,trait,thresholdsByTier}.'),
  'Automation.conditionalDamageRewards': p(false, 'trigger:event + event:damage.after + step:change', 'L', 'Hope or Armor clear after damage under HP and Armor conditions.'),
  'Automation.banishDifficulty': p(false, 'step:requestAmount + step:setState', 'B', 'Stores a difficulty on the loadout card.'),
  'Automation.spellcastDifficulty': p(false, 'step:rollDifficulty', 'C', 'In a roll-before rule.'),
  'Automation.automaticRestUse': p(false, 'trigger:event + event:rest.started + step:use', 'L'),
  'Automation.automaticRestUseOnAttempt': p(false, 'trigger:event + event:rest.started + step:use', 'L'),
  'Automation.conditionalRollTriggers': kid(p(true, 'rule.condition', 'A2'), 'RollTrigger', 'array'),
  'Automation.conditionalModifiers': kid(p(true, 'rule.condition', 'A2'), 'Modifier', 'array'),
  'Automation.conditionalRollOptions': kid(p(true, 'rule.condition', 'A2'), 'RollOption', 'array'),
  'Automation.conditionalActions': kid(p(true, 'rule.condition', 'A2'), 'ActionDef', 'array'),
  'Automation.conditionalMitigation': kid(p(false, DAMAGE_BEFORE + ' + rule.condition', 'L'), 'MitigationOption', 'array'),
  'Automation.experienceRefund': p(false, 'trigger:event + event:action.used + step:roll + step:branch + step:change', 'C', 'Roll dice; on the minimum or more refund the Experience cost.'),
  'Automation.lunarPhases': kid(h(false, LINKED, 'K', 'Witch lunar roll faces to effects; may reduce to step:table + step:applyEffect.'), 'EffectDef', 'object', '[].effect'),
  'Automation.ignoreWeaponBurden': c(false, 'core:weapon-burden', 'L', 'Core equipment rule toggle.'),
  'Automation.partyDowntime': h(false, PARTY, 'K'),
  'Automation.classResourceOnly': p(false, 'rule.presentation.cardOnly', 'D', 'Shows only the class resource widget.'),
  'Automation.entity': kid(p(false, 'step:createEntity', 'C', 'Names the Entity held by a circle resource; steps run when summoned.'), 'Step', 'array', 'steps'),
  'Automation.elementChoice': p(false, 'step:choose + step:setState', 'I', 'Druid Channel element choice.'),
  'Automation.dicePool': p(false, 'step:roll + step:setState', 'B', 'Persisted pool of rolled dice (Prayer Dice).'),
  'Automation.hopeReward': p(false, 'trigger:roll + step:changeFear + step:change', 'I', 'Slayer: reward on a roll.'),
  'Automation.companion': kid(h(false, COMPANION, 'J'), 'CompanionRules'),
  'Automation.companionTraining': h(false, COMPANION, 'J'),
  'Automation.effectCounters': p(false, 'step:counter + rule.presentation.cardOnly', 'D', 'Counter widgets bound to effects.'),
  'Automation.beastforms': kid(h(false, WILDSHAPE, 'J'), 'BeastformDef', 'array'),
  'Automation.beastformFree': h(false, WILDSHAPE, 'J'),
  'Automation.channelBenefit': kid(p(false, 'step:applyEffect', 'I', 'Druid Channel element benefit.'), 'EffectDef', 'object', 'effect'),
  'Automation.unarmedWeapon': p(false, 'step:weaponProfile', 'F', 'Brawler unarmed weapon row.'),
  'Automation.stances': kid(h(false, 'step:setMode + ' + STANCE, 'F'), 'EffectDef', 'object', '[].effect'),
  'Automation.criticalMelee': p(false, 'trigger:roll + step:change + step:modify', 'F', 'Brawler critical melee Hope, Stress and Proficiency.'),
  'Automation.grantsFeatures': h(false, PARTY, 'K'),
  'Automation.groupGrantedFeatures': h(false, PARTY, 'K'),
  'Automation.usesOverrides': p(false, 'resource.max + expr:state', 'C', 'Another source raises the maximum uses of the named source.'),
  'Automation.actionBenefits': kid(p(false, 'trigger:action + step:selectTargets', 'G', 'Map from action key to chat benefits (map keys are walked as *).'), 'ChatBenefit', 'map'),
  'Automation.deathMove': p(false, 'step:deathMove', 'L', 'Death-state resolution stays code-owned (core:death-resolution).'),
  'Automation.restReroll': p(false, 'trigger:event + event:rest.move + step:rollOutcome', 'L', 'Reroll a downtime die and keep the higher result.'),
  'Automation.rest': kid(kid(p(false, 'step:restConfig + trigger:event + event:rest.started + event:rest.move + event:rest.completed', 'L', REST_PASSIVE_NOTE), 'RestBenefit', 'array', 'passives'), 'RestMoveModifier', 'array', 'modifiers'),
  'Automation.rollTriggers': kid(p(true, 'trigger:roll', 'A2'), 'RollTrigger', 'array'),
  'Automation.modifiers': kid(p(true, 'step:modify', 'A2'), 'Modifier', 'array'),
  'Automation.uses': p(true, 'step:use + resource.reset', 'A2'),
  'Automation.actions': kid(p(true, 'trigger:action', 'A2'), 'ActionDef', 'array'),
  'Automation.resources': kid(p(true, 'step:resource', 'A2'), 'ResourceDef', 'array'),
  'Automation.creation': c(false, 'core:sheet-creation', 'L', 'Creation defaults for HP, Stress, Evasion, cards and domains.'),
  'Automation.rollOptions': kid(p(true, 'trigger:roll', 'A2'), 'RollOption', 'array'),
  'Automation.damage': p(true, 'step:damageRules', 'A2', 'Inline {extraDice,dropLowest,maximumOnes,proficiencyOnly,onesAs,onesBonus,explode,label}.'),
  'Automation.mitigation': kid(p(false, DAMAGE_BEFORE, 'L'), 'MitigationOption', 'array'),
  'Automation.alternateProfiles': kid(p(false, 'step:weaponProfile', 'C'), 'WeaponProfile', 'array'),
  'Automation.damageTypeChoice': p(true, 'step:damageRules', 'A2', 'damageRules typeChoice.'),
  'Automation.requirement': p(false, 'step:weaponRestriction', 'C'),
  'Automation.reloading': p(false, 'step:reloading', 'C'),
  'Automation.overflowHope': h(false, 'handler:resource-overflow', 'K', 'Armor clear that exceeds the marked slots gains Hope.'),
  'Automation.equipEffect': kid(p(false, 'trigger:watch + step:applyEffect + step:removeEffect + expr:equipped', 'C', 'Effect while the armor is equipped.'), 'EffectDef'),
  'Automation.armorFullEffect': kid(h(false, REACTIVE, 'K', 'Declarative surface is trigger:watch + step:applyEffect; host enforces it.'), 'EffectDef'),
  'Automation.armorHalfEffect': kid(h(false, REACTIVE, 'K'), 'EffectDef'),
  'Automation.armorFullHeldEffect': kid(h(false, REACTIVE, 'K'), 'EffectDef'),
  'Automation.zeroHopeClearArmor': h(false, REACTIVE, 'K', 'Armor Slots cleared when Hope drops to 0.'),

  // ---- AttachmentDef --------------------------------------------------------------------------------------------
  'AttachmentDef.to': p(false, 'step:attach', 'C'),
  'AttachmentDef.requires': p(false, 'step:attach', 'C'),
  'AttachmentDef.feature': p(false, 'step:attach', 'C'),
  'AttachmentDef.automation': kid(p(false, 'step:attach', 'C'), 'Automation'),
  'AttachmentDef.trait': p(false, 'step:attach', 'C'),

  // ---- WeaponProfile --------------------------------------------------------------------------------------------
  'WeaponProfile.label': p(false, 'step:weaponProfile', 'C'),
  'WeaponProfile.trait': p(false, 'step:weaponProfile', 'C'),
  'WeaponProfile.range': p(false, 'step:weaponProfile', 'C'),
  'WeaponProfile.damage': p(false, 'step:weaponProfile', 'C'),
  'WeaponProfile.damageType': p(false, 'step:weaponProfile', 'C'),

  // ---- BeastformDef ---------------------------------------------------------------------------------------------
  'BeastformDef.name': h(false, WILDSHAPE, 'J'),
  'BeastformDef.tier': h(false, WILDSHAPE, 'J'),
  'BeastformDef.examples': h(false, WILDSHAPE, 'J'),
  'BeastformDef.trait': h(false, WILDSHAPE, 'J'),
  'BeastformDef.bonus': h(false, WILDSHAPE, 'J'),
  'BeastformDef.evasion': h(false, WILDSHAPE, 'J'),
  'BeastformDef.damage': h(false, WILDSHAPE, 'J'),
  'BeastformDef.range': h(false, WILDSHAPE, 'J'),
  'BeastformDef.advantages': h(false, WILDSHAPE, 'J'),
  'BeastformDef.features': kid(h(false, WILDSHAPE, 'J'), 'Automation', 'object', '[].automation'),
  'BeastformDef.evolved': h(false, WILDSHAPE, 'J'),
  'BeastformDef.hybrid': h(false, WILDSHAPE, 'J'),

  // ---- RestBenefit (extends ActionDef) --------------------------------------------------------------------------
  'RestBenefit.chooseAlly': p(false, 'trigger:event + event:rest.started + step:selectTargets', 'L'),
  'RestBenefit.castBeforeRest': p(false, 'trigger:event + event:rest.started + step:call', 'L', 'Names the host action to perform before the rest.'),
  'RestBenefit.defaultOn': p(false, 'trigger:event + event:rest.started', 'L', 'Event trigger defaultOn.'),
  'RestBenefit.rest': p(false, 'trigger:event + event:rest.started + rule.condition', 'L', 'Short, long or any rest.'),
  'RestBenefit.extraMoves': p(false, 'step:restConfig', 'L'),
  'RestBenefit.reroll': p(false, 'trigger:event + event:rest.move + step:rollOutcome', 'L'),
  'RestBenefit.consumeItem': p(false, 'trigger:event + event:rest.started + step:consumeItem', 'L'),
  'RestBenefit.move': p(false, 'trigger:event + event:rest.move', 'L'),
  'RestBenefit.bonus': p(false, 'trigger:event + event:rest.started + step:modify', 'L'),
  'RestBenefit.condition': p(false, 'rule.condition + expr:track', 'L', 'noRecovery, armorMarked or noArmorMarked.'),
  'RestBenefit.minHope': p(false, 'rule.condition + expr:actor', 'L', 'Skipped with a report when Hope is lower.'),

  // ---- RestMoveModifier -----------------------------------------------------------------------------------------
  'RestMoveModifier.repairAllies': p(false, 'trigger:event + event:rest.move + step:selectTargets + step:change', 'L', 'Clears marked Armor Slots on eligible allies.'),
  'RestMoveModifier.move': p(false, 'trigger:event + event:rest.move', 'L'),
  'RestMoveModifier.rest': p(false, 'trigger:event + event:rest.move + rule.condition', 'L'),
  'RestMoveModifier.target': p(false, 'trigger:event + event:rest.move + step:selectTargets', 'L'),
  'RestMoveModifier.bonus': p(false, 'trigger:event + event:rest.move + step:modify', 'L'),
  'RestMoveModifier.steps': kid(p(false, 'trigger:event + event:rest.move + rule.steps', 'L'), 'Step', 'array'),
  'RestMoveModifier.note': p(false, 'rule.description', 'L'),

  // ---- SheetCondition -------------------------------------------------------------------------------------------
  'SheetCondition.markedHp': p(false, 'rule.condition + expr:actor', 'C'),
  'SheetCondition.feature': p(false, 'rule.condition + expr:hasFeature', 'C'),
  'SheetCondition.unmarkedHp': p(false, 'rule.condition + expr:actor', 'C'),
  'SheetCondition.stressFull': p(false, 'rule.condition + expr:track', 'C'),

  // ---- MitigationWhen (damage.ts) -------------------------------------------------------------------------------
  'MitigationWhen.type': p(false, 'rule.condition + expr:event', 'L'),
  'MitigationWhen.severity': p(false, 'rule.condition + expr:event', 'L'),
  'MitigationWhen.armor': p(false, 'rule.condition + expr:event', 'L'),
  'MitigationWhen.lastArmor': p(false, 'rule.condition + expr:event', 'L'),
  'MitigationWhen.armorFull': p(false, 'rule.condition + expr:track', 'L'),
  'MitigationWhen.lastHp': p(false, 'rule.condition + expr:event', 'L'),
  'MitigationWhen.hpUnmarkedMax': p(false, 'rule.condition + expr:actor', 'L'),
  'MitigationWhen.min': p(false, 'rule.condition + expr:actor', 'L', 'Inline {value,at}.'),
  'MitigationWhen.markingHp': p(false, 'rule.condition + expr:event', 'L'),
  'MitigationWhen.minMarkedHp': p(false, 'rule.condition + expr:event', 'L'),
  'MitigationWhen.avoidsAll': p(false, 'rule.condition + expr:event', 'L'),

  // ---- MitigationRoll (damage.ts) -------------------------------------------------------------------------------
  'MitigationRoll.count': p(false, 'step:adjustDamage + step:roll', 'L'),
  'MitigationRoll.sides': p(false, 'step:adjustDamage + step:roll', 'L'),
  'MitigationRoll.success': p(false, 'step:adjustDamage + step:roll', 'L'),
  'MitigationRoll.each': p(false, 'step:adjustDamage + step:roll', 'L'),

  // ---- MitigationOption (damage.ts) -----------------------------------------------------------------------------
  'MitigationOption.texts': p(false, 'rule.texts', 'L'),
  'MitigationOption.protectionZone': p(false, 'step:adjustDamage + step:createEntity', 'L', 'Uncertain: creates a protection zone.'),
  'MitigationOption.destroyResourceOnMax': p(false, 'step:adjustDamage + step:resource', 'L'),
  'MitigationOption.reportRoll': p(false, 'step:report', 'L'),
  'MitigationOption.giveFear': p(false, 'step:changeFear', 'L'),
  'MitigationOption.clearStress': p(false, 'step:change', 'L'),
  'MitigationOption.hiddenRoll': p(false, 'step:adjustDamage + step:roll', 'L'),
  'MitigationOption.gainTokens': p(false, 'step:change', 'L', 'Inline {resource,perHp,amount}.'),
  'MitigationOption.endEffectIfNoHp': p(false, 'step:removeEffect + rule.condition', 'L'),
  'MitigationOption.loadoutDomain': p(false, 'rule.condition + expr:loadoutCount', 'L'),
  'MitigationOption.preserveEffect': p(false, 'step:spend + step:removeEffect', 'L'),
  'MitigationOption.preserveAfterIncomingDamage': p(false, 'step:spend + step:removeEffect', 'L'),
  'MitigationOption.patronDice': p(false, 'step:adjustDamage + step:resource', 'I', 'Warlock Patron Dice (vengeance).'),
  'MitigationOption.companionIntercept': h(false, COMPANION, 'J'),
  'MitigationOption.companionArmored': h(false, COMPANION, 'J'),
  'MitigationOption.markedHpOnly': p(false, 'rule.condition + expr:event', 'L'),
  'MitigationOption.reflectHp': p(false, 'step:adjustDamage', 'L', 'Uncertain: reflects the marked HP.'),
  'MitigationOption.finalSevere': p(false, 'step:adjustDamage', 'L', 'Uncertain: forces the final severity.'),
  'MitigationOption.recoveryChoice': p(false, 'step:choose', 'L'),
  'MitigationOption.insteadOfArmor': p(false, 'step:adjustDamage', 'L', 'Replaces marking an Armor Slot.'),
  'MitigationOption.id': p(false, 'rule.id', 'L'),
  'MitigationOption.label': p(false, 'rule.label', 'L'),
  'MitigationOption.description': p(false, 'rule.description', 'L'),
  'MitigationOption.passive': p(false, 'trigger:event', 'L', 'Event trigger activation automatic.'),
  'MitigationOption.defaultOn': p(false, 'trigger:event', 'L', 'Event trigger defaultOn for damage.before.'),
  'MitigationOption.requiresEffect': p(false, 'rule.condition + expr:hasEffect', 'L'),
  'MitigationOption.endEffect': p(false, 'step:removeEffect', 'L'),
  'MitigationOption.when': kid(p(false, 'rule.condition', 'L'), 'MitigationWhen'),
  'MitigationOption.cost': p(false, 'step:spend', 'L', '"@hp" is the HP the damage would mark.'),
  'MitigationOption.uses': p(false, 'step:use', 'L', 'Own limit or "source" for the source uses.'),
  'MitigationOption.consumeItem': p(false, 'step:consumeItem', 'L'),
  'MitigationOption.quantity': p(false, 'step:requestAmount', 'L'),
  'MitigationOption.halve': p(false, 'step:adjustDamage', 'L', 'operation halve.'),
  'MitigationOption.double': p(false, 'step:adjustDamage', 'L', 'operation double.'),
  'MitigationOption.effect': kid(p(false, 'step:applyEffect', 'L'), 'EffectDef'),
  'MitigationOption.excludesEffect': p(false, 'rule.condition + expr:hasEffect', 'L'),
  'MitigationOption.reduce': p(false, 'step:adjustDamage', 'L', 'operation reduce.'),
  'MitigationOption.negate': p(false, 'step:adjustDamage', 'L', 'operation negate.'),
  'MitigationOption.thresholds': p(false, 'step:adjustDamage', 'L', 'operation thresholds.'),
  'MitigationOption.severity': p(false, 'step:adjustDamage', 'L', 'operation severity.'),
  'MitigationOption.hp': p(false, 'step:adjustDamage', 'L', 'operation hp.'),
  'MitigationOption.replaceHp': p(false, 'step:adjustDamage', 'L', 'operation replaceHp.'),
  'MitigationOption.armorSlots': p(false, 'step:adjustDamage', 'L', 'operation armorSlots or anyArmorSlots.'),
  'MitigationOption.armorSeverity': p(false, 'step:adjustDamage', 'L', 'operation armorSeverity.'),
  'MitigationOption.armorCost': p(false, 'step:adjustDamage + step:spend', 'L'),
  'MitigationOption.armorBlocked': p(false, 'step:adjustDamage', 'L', 'operation blockArmor.'),
  'MitigationOption.saveArmor': p(false, 'step:adjustDamage', 'L', 'operation saveArmor.'),
  'MitigationOption.roll': kid(p(false, 'step:adjustDamage + step:roll', 'L'), 'MitigationRoll'),
  'MitigationOption.followUp': p(false, 'step:chatRoll', 'L', 'Inline {dice,text}.'),
  'MitigationOption.storeHalvedDamage': kid(p(false, 'step:applyEffect + step:setState', 'L', 'Channeling: stores the halved damage in the named effect.'), 'EffectDef'),
  'MitigationOption.storeRoll': kid(p(false, 'step:applyEffect + step:setState', 'L', 'Capacitor: stores the rolled reduction as the stored roll option value.'), 'EffectDef'),
  'MitigationOption.storeDamage': p(false, 'step:resource + expr:event', 'L', 'Lightning Scarab: adds the incoming damage to a custom pool.'),
  'MitigationOption.gainHope': p(false, 'step:change', 'L'),
  'MitigationOption.report': p(false, 'step:report', 'L'),
  'MitigationOption.markStress': p(false, 'step:change', 'L', 'Stress that cannot be marked marks HP instead.'),

  // ---- CompanionRules / CompanionOption (companion.ts) ----------------------------------------------------------
  'CompanionRules.evasion': h(false, COMPANION, 'J'),
  'CompanionRules.stress': h(false, COMPANION, 'J'),
  'CompanionRules.maxStress': h(false, COMPANION, 'J'),
  'CompanionRules.damage': h(false, COMPANION, 'J'),
  'CompanionRules.range': h(false, COMPANION, 'J'),
  'CompanionRules.dice': h(false, COMPANION, 'J'),
  'CompanionRules.ranges': h(false, COMPANION, 'J'),
  'CompanionRules.options': kid(h(false, COMPANION, 'J'), 'CompanionOption', 'array'),
  'CompanionOption.id': h(false, COMPANION, 'J'),
  'CompanionOption.name': h(false, COMPANION, 'J'),
  'CompanionOption.text': h(false, COMPANION, 'J'),
  'CompanionOption.max': h(false, COMPANION, 'J'),
  'CompanionOption.choose': h(false, COMPANION, 'J'),
  'CompanionOption.stat': h(false, COMPANION, 'J'),
  'CompanionOption.value': h(false, COMPANION, 'J'),
  'CompanionOption.automation': kid(h(false, COMPANION, 'J'), 'Automation'),
};

/** Fields that appear in catalog data (and in the converter) but are not declared by any v1 TypeScript interface. */
export const UNDECLARED: Readonly<Record<string, FieldMapping>> = {
  'Automation.manual': p(true, 'automation.notes', 'A2', 'Prose notes shown with the source; not declared in the v1 interface.'),
  'ActionDef.description': p(true, 'rule.description', 'A2', 'Action tooltip text; catalog data only (RollOption and RollTrigger declare their own).'),
};

const ONLY_ACTIONS = 'The v1 converter accepts this ActionDef field only on actions.';
const NOT_CONVERTED_REST = 'Rest benefits are not converted yet; the inherited ActionDef mapping applies once Automation.rest converts.';

/**
 * Inherited ActionDef fields that a descendant does not accept yet although ActionDef converts them. Derived from the
 * ActionDef entries so that they stay in step when ActionDef fields are flipped.
 */
export const OVERRIDES: Readonly<Record<string, FieldMapping>> = (() => {
  const result: Record<string, FieldMapping> = {};
  for (const type of ['RollOption', 'RollTrigger'])
    for (const key of ['timing', 'chatOnly', 'keepItem', 'report'])
      result[`${type}.${key}`] = { ...INVENTORY[`ActionDef.${key}`], converts: false, owner: 'C', note: ONLY_ACTIONS };
  for (const [key, mapping] of Object.entries(INVENTORY))
    if (key.startsWith('ActionDef.') && mapping.converts)
      result[`RestBenefit.${key.slice('ActionDef.'.length)}`] = { ...mapping, converts: false, owner: 'L', note: NOT_CONVERTED_REST };
  return result;
})();

function refsOf(mapping: FieldMapping): ChildRef[] {
  return [...(mapping.child ? [mapping.child] : []), ...(mapping.more ?? [])];
}

export function resolveField(type: string, key: string): { key: string; mapping: FieldMapping } | undefined {
  for (let t: string | undefined = type; t; t = PARENTS[t]) {
    const id = `${t}.${key}`;
    const mapping = INVENTORY[id] ?? OVERRIDES[id] ?? UNDECLARED[id];
    if (mapping) return { key: id, mapping };
  }
  return undefined;
}

export interface FieldFinding { path: string; key: string; mapping: FieldMapping | undefined }

const TOKENS = /[^.[\]]+|\[\]/g;
const isRecord = (value: unknown): value is Record<string, unknown> => typeof value === 'object' && value !== null && !Array.isArray(value);

/** Calls `visit` for every object reached by following `ref` from the property value `value`. */
function descend(value: unknown, ref: ChildRef, path: string, visit: (object: Record<string, unknown>, path: string) => void): void {
  const step = (v: unknown, tokens: string[], at: string): void => {
    const [token, ...rest] = tokens;
    if (token === undefined) return arrive(v, at);
    if (token === '[]') {
      if (Array.isArray(v)) for (const item of v) step(item, rest, `${at}[]`);
    } else if (isRecord(v) && v[token] !== undefined) step(v[token], rest, `${at}.${token}`);
  };
  const arrive = (v: unknown, at: string): void => {
    if (ref.shape === 'object') {
      if (isRecord(v)) visit(v, at);
    } else if (ref.shape === 'array') {
      if (Array.isArray(v)) for (const item of v) if (isRecord(item)) visit(item, `${at}[]`);
    } else if (isRecord(v)) {
      for (const entry of Object.values(v)) {
        if (Array.isArray(entry)) { for (const item of entry) if (isRecord(item)) visit(item, `${at}.*[]`); }
        else if (isRecord(entry)) visit(entry, `${at}.*`);
      }
    }
  };
  step(value, ref.path?.match(TOKENS) ?? [], path);
}

/** Walks a v1 automation object and reports one finding per distinct field path (no array indices). */
export function inspectAutomation(automation: unknown, root = ROOT): FieldFinding[] {
  const findings = new Map<string, FieldFinding>();
  const walk = (object: Record<string, unknown>, type: string, path: string, ignore: readonly string[] = []): void => {
    for (const [property, value] of Object.entries(object)) {
      if (ignore.includes(property)) continue;
      const fieldPath = `${path}.${property}`;
      const resolved = resolveField(type, property);
      if (!findings.has(fieldPath)) findings.set(fieldPath, { path: fieldPath, key: resolved?.key ?? `${type}.${property}`, mapping: resolved?.mapping });
      for (const ref of resolved ? refsOf(resolved.mapping) : [])
        descend(value, ref, fieldPath, (child, childPath) => walk(child, ref.type, childPath, ref.ignore));
    }
  };
  if (isRecord(automation)) walk(automation, root, 'automation');
  return [...findings.values()];
}

export function unconverted(findings: readonly FieldFinding[]): FieldFinding[] {
  return findings.filter(finding => !finding.mapping || !finding.mapping.converts);
}

export function owningTasks(findings: readonly FieldFinding[]): Owner[] {
  const owners = new Set<Owner>();
  for (const finding of unconverted(findings)) if (finding.mapping) owners.add(finding.mapping.owner);
  return [...owners].sort();
}
