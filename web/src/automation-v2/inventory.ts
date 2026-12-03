// Machine-checkable inventory: every property of every v1 automation interface and its v2 destination.
// Edit conventions:
//  - One entry per line, keyed "Interface.property". The first helper argument is the plain boolean `converts`;
//    flip it from false to true in the same commit that makes convert-v1.ts convert the field losslessly.
//    A converting entry is always owned by A2 (the helper forces it); wrap it in d2(...) when backlog task D2 delivered it.
//  - p = expressible with v2 primitives, h = needs a reusable code-backed handler, c = code-owned core rule or integration.
//  - kid(...) says the property value is (an array/map of) another inventoried interface so catalog walking can descend.
//  - OVERRIDES refines inherited ActionDef fields for descendants that do not accept them yet.
//  - UNDECLARED lists data-only fields that no TypeScript interface declares.
// Inline anonymous object types (for example Automation.damage or ActionDef.selectAmount) are mapped by their parent
// property only; their nested keys are not walked.

export type Owner = 'A2' | 'B' | 'C' | 'D' | 'E' | 'F' | 'G2' | 'G3' | 'H' | 'I' | 'J' | 'K' | 'L' | 'L2' | 'M' | 'N' | 'Q';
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
  /** Backlog task that delivered a converting field (ownership stays A2 once a field converts). */
  convertedBy?: Owner;
}

const make = (mapsTo: MapsTo, converts: boolean, target: string, owner: Owner, note?: string): FieldMapping =>
  ({ mapsTo, target, owner: converts ? 'A2' : owner, converts, ...(note ? { note } : {}) });
const p = (converts: boolean, target: string, owner: Owner, note?: string) => make('primitive', converts, target, owner, note);
const h = (converts: boolean, target: string, owner: Owner, note?: string) => make('handler', converts, target, owner, note);
const c = (converts: boolean, target: string, owner: Owner, note?: string) => make('core', converts, target, owner, note);
/** Marks a converting field delivered by backlog task D2 rather than by A2's original converter work. */
const d2 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'D' });
/** Marks a converting field delivered by backlog task G2 (posted-roll changes, subtask G2a). */
const g2 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'G2' });
const n2 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'N' });
/** Marks a converting field delivered by backlog task F (Brawler stances and Focus, subtask F2). */
const f2 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'F' });
/** Marks a converting field delivered by backlog task G3 (effect lifecycle, subtask G3a). */
const g3 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'G3' });
/** Marks a converting field delivered by backlog task K (DM custom effects, subtask K6). */
const k = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'K' });
/** Marks a converting field delivered by backlog task K (reactive armor, subtask K5). */
const k5 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'K' });
/** Marks a converting field delivered by backlog task I (Druid and effect groups, subtask I3). */
const i3 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'I' });
/** Marks a converting field delivered by backlog task H (multi-target dice, subtask H1). */
const h1 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'H' });
/** Marks a converting field delivered by backlog task I (special card actions and Vitality, subtask I5). */
const i5 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'I' });
/** Marks a converting field delivered by backlog task I (dice selection, dice of a pool and damage rerolls, subtask I4b). */
const i4 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'I' });
/** Marks a converting field delivered by backlog task I (effect tags and weapon expressions, subtask I7). */
const i7 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'I' });
/** Marks a converting field delivered by backlog task I (alternative roll rewards, subtask I8). */
const i8 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'I' });
/** Marks a converting field delivered by backlog task J (entities and summons, subtask J0). */
const j0 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'J' });
const SUMMON = 'step:entityPool + step:summonEntities + event:entities.summoned';
/** Marks a converting field delivered by backlog task J (card borrowing, subtask J3). */
const j3 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'J' });
/** Marks a converting field delivered by backlog task J (card vaulting, subtask J4). */
const j4 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'J' });
const MOVE_CARD = 'step:moveCard';
/** Marks a converting field delivered by backlog task J (transformation forms, subtask J1). */
const j1 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'J' });
/** Marks a converting field delivered by backlog task K (linked grants and source ends, subtask K2). */
const k2 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'K' });
/** Marks a converting field delivered by backlog task K (the Splendor workflow, subtask K3). */
const k3 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'K' });
/** Marks a converting field delivered by backlog task K (Help an Ally, subtask K1). */
const k1 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'K' });
const HELP = 'step:helpAlly + step:helpDie + step:helpExperiences + step:helpEvasion + step:dualityDice';
/** Marks a converting field delivered by backlog task L (the mitigation framework, subtask L1). */
const l1 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'L' });
/** Marks a converting field delivered by backlog task L (stored rolls and effect-coupled mitigation, subtask L2a). */
const l2a = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'L' });
/** Marks a converting field delivered by backlog task L (the remaining mitigation fields, subtask L2b). */
const l2b = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'L' });
/** Marks a converting field delivered by backlog task L (entry-level mitigation and dice pools, subtask L2c). */
const l2c = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'L' });
/** Marks a converting field delivered by backlog task Q (effect-instance data and the one-time data migration, subtask Q3). */
const q3 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'Q' });
const kid = (m: FieldMapping, type: string, shape: Shape = 'object', path?: string, ignore?: readonly string[]): FieldMapping => {
  const ref: ChildRef = { type, shape, ...(path ? { path } : {}), ...(ignore ? { ignore } : {}) };
  return m.child ? { ...m, more: [...(m.more ?? []), ref] } : { ...m, child: ref };
};

const DAMAGE_BEFORE = 'trigger:event + event:damage.before + step:adjustDamage';
const DEATH = 'core:death-resolution';
const COMPANION = 'handler:companion-lifecycle';
/** Marks a converting field delivered by backlog task J (the companion lifecycle, subtask J2). */
const j2 = (m: FieldMapping): FieldMapping => ({ ...m, convertedBy: 'J' });
/**
 * Task J2: the companion declaration the code-owned companion lifecycle (companion.ts, host CompanionDeclarations) reads; v1's
 * CompanionRules fields keep their meaning one to one.
 */
const COMPANION_STEP = 'step:companion';
const COMPANION_NOTE = 'Delivered by J2 with a declaration (no registered handler): the source\'s companion step, which companion.ts and the host\'s CompanionDeclarations read where they read v1 automation.companion (creation, level-up training, the companion weapon and page, sheet sources of trained options, stat folds).';
const LINKED = 'handler:linked-grant';
const PARTY = 'handler:party-grant';
const REACTIVE = 'handler:reactive-armor';
const MULTI_DICE = 'step:outgoingDamage + step:repostRoll + expr:optionTag';
const SPLENDOR = 'handler:splendor-workflow';
const MUTAGEN = 'handler:paired-mutagen';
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
  'Modifier.requiresArmor': p(true, 'rule.condition + expr:equipped', 'A2'),
  'Modifier.markedHpDivisor': p(true, 'step:modify + expr:actor + expr:floor', 'A2'),
  'Modifier.markedHpMultiplier': p(true, 'step:modify + expr:actor', 'A2'),
  'Modifier.markedStressMultiplier': p(true, 'step:modify + expr:actor', 'A2'),
  'Modifier.loadoutDomain': p(true, 'rule.condition + expr:loadoutCount', 'A2'),
  'Modifier.traitValue': p(true, 'step:modify + expr:actor', 'A2'),
  'Modifier.stat': p(true, 'step:modify', 'A2'),
  'Modifier.roll': p(true, 'trigger:roll + step:rollModifier', 'A2'),
  'Modifier.value': p(true, 'step:modify + step:rollModifier', 'A2'),
  'Modifier.dice': p(true, 'step:rollModifier', 'A2'),
  'Modifier.diceByLevel': p(true, 'step:rollModifier + expr:actor', 'A2'),
  'Modifier.consume': g3(p(true, 'trigger:roll + step:rollModifier + step:removeEffect', 'G3', 'Prepared bonus of an effect: an optional before-roll rule of the effect, on by default ("prepared", "ready - already used up"), that adds the bonus and removes the effect; it commits with the roll\'s other options after the send. A single prepared roll modifier per effect, without gates.')),
  'Modifier.requiresEffect': p(true, 'rule.condition + expr:hasEffect', 'A2'),
  'Modifier.armorFull': p(true, 'rule.condition + expr:track', 'A2'),
  'Modifier.weapon': p(true, 'rule.condition + expr:equipped', 'A2'),

  // ---- EffectDef ------------------------------------------------------------------------------------------------
  'EffectDef.helpAlly': k1(p(true, 'step:dualityDice + step:removeEffect', 'K', 'Delivered by K1 (convertV1HelpEffect; the host builds the same v2 instance, HelpAllyRules.v2Effect). Host-written on the ally\'s help effect, never authored (an authored effect rejects). The v2 help effect carries one optional before-roll rule, on by default, on the next action roll (Spellcast action roll for spellcastOnly; never a reaction or damage roll): dualityDice helperDie (the roll counts as advantage, the helper die is rolled beside the roller\'s own advantage die when the roller also has advantage, only the highest advantage die counts) and removeEffect of itself, committed with the roll\'s options after the send. The roll is sent first through the ordinary roll path (no host round trip before it, user decision); the host pools the dice the roll names (RollRequest.advantagePool, HelpAllyRules.refreshPool) instead of rolling the help die in a transactional roll. A stored v1 help effect stays on v1\'s transactional path until it is used or migrated.')),
  'EffectDef.disadvantageDie': p(true, 'effect.automation + step:dualityDice', 'A2'),
  'EffectDef.dmManaged': k(p(true, 'expr:hasEffect + step:removeEffect + step:applyEffect', 'K', 'Delivered by K6 (convertV1DmEffect; the host builds the same v2 instance, DmCustomEffects.create). Host-stamped instance data, never authored: it stays on the stored v2 instance as its protection marker, which the runtime reads as a protected effect (never replaced or removed by a rule, ignored by hasEffect(key, false)), the host batch refuses to remove or replace (403), and the host refuses a saved sheet that adds, changes or drops it (DmEffectProtection), as v1. An effect a source applies cannot carry it (v1 refuses that save), so the converter rejects it there. A DM effect with damage mitigation (L) or penalty dice (no subtracted rollModifier dice) stays a v1 instance.')),
  'EffectDef.dmUsesRemaining': k(p(true, 'step:state + effect.while', 'K', 'Delivered by K6: the effect\'s number state dmUses (initial the remaining uses) and while: state.dmUses > 0. Each option (one per roll: the options share the effect\'s selection group) and action of the effect requires and spends a use (setState), as v1\'s host consumed one; the host\'s effect lifecycle, which now runs a DM-managed effect\'s own while, removes it with its last use (the browser lifecycle leaves it to the host, since a player save cannot remove it).')),
  'EffectDef.dmUsesMax': k(p(true, 'step:state', 'K', 'Delivered by K6: the maximum of the dmUses state, shown as "N / max uses remaining" (dm-effects.ts) and in the DM dialog (DmCustomEffects.usesMax).')),
  'EffectDef.dmConsumeOnRoll': k(p(true, 'trigger:roll + step:setState', 'K', 'Delivered by K6: an automatic after-roll rule of the effect (dm-use-on-roll, no report, description "Expires after <roll> rolls") that spends a use on the holder\'s own roll with v1\'s matching: a Duality roll with the tag, or for a damage tag a non-Duality damage roll with it. It runs after the roll is visible and commits with the roll\'s other automatic triggers; options then spend no use, as v1.')),
  'EffectDef.unloadedWeapon': p(false, 'step:reloading + effect.automation', 'G3', 'Reloading creates/removes the Unloaded effect after a host-applied attack result; G owns that commit. G3h blocker (not trivial, no catalog user): only the host creates it (the reload debuff of a reloading weapon, OnlineSessionServer) and the browser attack blocker reads it by weapon name; converting it needs a generic weapon block read by both attack blockers (proposed: a passive weaponRestriction variant naming the blocked weapon), which nothing in the catalog would use.'),
  'EffectDef.endOnAction': g3(p(true, 'effect.ends + event:action.used', 'G3', 'Ends on action.used, which the host produces when the holder\'s action roll is posted (as v1\'s finishForms).')),
  'EffectDef.surgeResource': g3(p(true, 'effect.while + trigger:event + event:effect.expired + step:change + step:report', 'G3', 'Task G3h: the effect lasts while the pool is at most 6; its effect.expired consequences (applied by the effect lifecycle, browser and host) mark a Stress and set the pool to 0 when the pool passed 6 (cause lifecycle) or at a rest (cause duration), with v1\x27s lines.')),
  'EffectDef.maintainOnAction': g3(p(true, 'effect.ends + event:action.used', 'G3', 'Ends on action.used unless the roll selected the named option of the effect (its option:effect:<id>:<option> tag).')),
  'EffectDef.endOnAttack': g3(p(true, 'effect.ends + event:attack.made', 'G3', 'Ends on attack.made, which the host produces when the holder\'s attack roll is posted.')),
  'EffectDef.deathrun': h1(p(true, MULTI_DICE, 'H', 'Delivered by H1 with primitives (no handler): the run\'s deathrun option becomes an optional before-roll damage rule offered while state.counter == 0, with outgoingDamage {proficiency: 1, minimumProficiency: 0} (v1\'s Proficiency floor of 0); its option tag marks the roll and the weapon dice it scales (a die a feature maximized stays a die of the run, maximized). After-roll rules of the effect on a roll with the tag: "Continue <name>" posts the roll again without one chosen kept weapon die (repostRoll, host-built, no new faces) and counts the damage roll; an automatic rule ends a run whose roll keeps at most one weapon die, and the continuation ends it when it leaves one (v1 ended it before the next weapon damage roll). The run lives in the chat roll chain, not on the effect.')),
  'EffectDef.deathrunRoll': h1(p(true, MULTI_DICE, 'H', 'Host-written pool of a v1 run in progress, never authored: a converted run keeps its dice in its chat rolls (repostRoll), so the converter rejects it in a definition (v1-unsupported), as K6 rejects DM fields. v1 sources and stored v1 instances keep running on the v1 browser and host paths (BoneValorRules) until task M retires v1.')),
  'EffectDef.deathrunRemaining': h1(p(true, MULTI_DICE, 'H', 'Host-written with deathrunRoll; rejected in a definition like it. v2 reads the remaining weapon dice from the latest roll (event.roll.dice with the run\'s option tag).')),
  'EffectDef.consumeLongRestMove': p(false, 'step:restConfig + effect.ends', 'L2', 'Recovery: allows one long-rest move in a short rest, then ends on event rest.move.'),
  'EffectDef.vitality': i5(p(true, 'effect.duration + step:grant + step:modify', 'I', 'Delivered by I5 (convertV1VitalityEffect). Host-written instance data, never authored: the stored v1 Vitality effect becomes a v2 instance with the permanent lifetime (until "permanent": never expires, protected from rules like a DM-managed effect, removable only in sheet edit mode) whose permanentGrants record the HP/Stress slots v1 added (manualChanges); removing it in edit mode reverses them exactly as v1\'s removeVitality (permanent-effect.ts). The instance keeps the vitality marker and the sheet its vitalityBenefits, so migrateVitality never re-creates it; removal sets v1\'s vitalityEffectRemoved/vitalityRemoval markers and passes the host\'s v1 save check, which reads permanentGrants. Not called live: the one-time data migration (Q3, data-migration.ts) runs it on saved sheets. Its +2 thresholds modifier is a passive modify. A recorded permanent grant (grant {lifetime: permanent, record}) is the host batch operation that writes such a record. An effect a source applies cannot carry the field (v1\'s host refuses a save that adds the effect), so the converter rejects it there. The Vitality card action itself stays v1 for its card vaulting (ActionDef.specialAction, J4).')),
  'EffectDef.vitalityTotalChanges': i5(p(true, 'effect.duration + step:grant', 'I', 'Delivered by I5 with EffectDef.vitality: each permanent grant record keeps how much the track\'s total rose (v1 vitalityTotalChanges), which edit-mode removal takes back, never below the slots. A total change without granted slots, or above them, is rejected; on an authored effect it is rejected like vitality.')),
  'EffectDef.onlineCondition': g3(p(true, 'effect.onlineCondition', 'G3', 'Host token status icon bound to the effect: v2 effect.onlineCondition {id, iconId?}, stored on the effect instance and read by OnlineTokenConditions.')),
  'EffectDef.manualChanges': q3(p(true, 'effect.duration + step:modify', 'Q', 'Delivered by Q3 (convertV1EffectInstance, run by the one-time data migration, data-migration.ts). Instance data of the sheet edit mode\'s Manual override (source "manual:armor-slots"), never authored: the recorded sheet-edit deltas, already applied to the base fields and never folded as modifiers, stay verbatim on the converted v2 instance (manual duration) for display and reversal; its Armor adjustment becomes a passive modify, which sheet edit mode then edits in place (engine.ts setManualArmor). Rejected on an authored effect and on any other instance.')),
  'EffectDef.rest': kid(kid(p(false, 'step:restConfig + trigger:event + event:rest.started + event:rest.move', 'L2', REST_PASSIVE_NOTE), 'RestBenefit', 'array', 'passives'), 'RestMoveModifier', 'array', 'modifiers'),
  'EffectDef.exclusiveSource': k3(p(true, 'effect.stacking', 'K', 'Delivered by K8: stacking "replaceSourceEverywhere" (only on an applyEffect step of an action, roll or claim rule; TS and Java validators, conformance fixtures). The run replaces the effect on the holder as replaceSource; the host batch removes the same caster\'s effect of that key and source from every other active character\'s saved sheet (OnlineSessionServer loads the sheets that hold one, AutomationBatch.removeCasterEffects), as v1\'s removeSevereEffectsFromSource swept every actor before a host-run action applied it. A host-run action\'s endOnSourceSevere effect takes the same stacking (Eye of the Storm). A unique exclusive effect also removes any caster\'s effect of that name from the target first (a removeEffect step; the host accepts removing another caster\'s effect when the same batch replaces it on that character). Outside v1\'s host feature action (a sheet action, a claimed benefit, a Spellcast success) v1 never read the field: rejected.')),
  'EffectDef.endOnMarkedHpCount': g3(p(true, 'effect.ends + event:hp.marked', 'G3', 'Ends on hp.marked when event.marked.count reaches the value (the HP marked by one hit, as v1).')),
  'EffectDef.witchGrant': h(false, LINKED + ' + effect.linked', 'K', 'Task K2: the "circle" and "moonbeam" kinds convert to effect.linked {to: party, effect} (the host gives each party sheet the code-defined linked effect once per grant instance, LinkedGrants.java; the grant keeps v1\'s duration of its kind, and circle ends with its circle-of-power pool). Blocked (K8 re-checked): "talisman", "lifeblood", "runeWard" and "sprites" give their effect to the holder of a transferable item (witchTalisman) or spend the caster\'s pool from every recipient (talisman-tokens mirrors), and every one of those effects carries incoming-damage mitigation on an effect (EffectDef.mitigation, task L2c). Proposed after L2c: an item-held recipient form (linked.to "itemHolder" with a host-created item row) and a recipient pool binding to the grant holder\'s pool.'),
  'EffectDef.witchLinked': h(false, LINKED, 'K', 'Host-written marker of a recipient\'s copy (WitchEffects.linked); never authored. A v2 recipient copy carries linkedFrom instead (task K2). Converts with the item and token-mirror forms of witchGrant (same blocker).'),
  'EffectDef.activationId': h(false, LINKED, 'K', 'Host-stamped activation that ties a recipient effect to its caster effect. A v2 linked copy names its grant instance in linkedFrom (task K2). Converts with requiresSourceEffect (same blocker: the activation a claim records).'),
  'EffectDef.requiresSourceEffect': h(false, LINKED, 'K', 'A claimed benefit (Conjured Steeds, Vital Ward, Zone of Protection) that lasts while the inviting character holds the named effect, stamped with that effect\'s id (activationId) when the invitation is posted; a recast (a new marker) ends the earlier claims. Blocked (K8): hasSourceEffect(key) alone (the agreed primitive) cannot tell the marker of this cast from a later one, so claims of an earlier cast would survive a recast. Proposed reusable extension: the host stamps an invitation\'s claim rules with the inviting character\'s current instance id of each effect key a claim rule\'s effect names in hasSourceEffect, refuses a claim whose stamped instance is gone ("That circle has ended."), stores it on the claimed effect (sourceActivation), and evaluates hasSourceEffect(key) in the effect lifecycle (browser and host, conformance fixtures) against the applying character\'s sheet and that instance. Vital Ward and Zone of Protection are also held by L2c (effect mitigation) and L2 (resetValue).'),
  'EffectDef.resources': kid(g3(p(true, 'step:resource + effect.automation', 'G3', 'The effect\'s automation declares the resource as the character pool of its ID, as v1 keeps every resource in the one resources map.')), 'ResourceDef', 'array'),
  'EffectDef.tokenResource': g3(p(true, 'effect.while + expr:resource', 'G3', 'effect.while resources[<id>] > 0 (the effect declares or binds the pool); the lifecycle ends the effect when its state settles with the pool empty.')),
  'EffectDef.linkedTokenResource': h(false, LINKED, 'K', 'Host-owned tokens on the caster source card (Invisibility). Blocked (K8): the recipient\'s action roll option spends the caster\'s pool in the roll transaction (InvisibilityEffects.spendSelected) and the effect ends with the last token, which needs a recipient pool binding to the applying actor\'s pool (a resource handle of another character\'s source, spent by the recipient\'s roll commit). Its target (anyActor) and exclusiveSource convert since K8.'),
  'EffectDef.endOnMarkedHp': g3(p(true, 'effect.ends + event:hp.marked', 'G3', 'Ends on hp.marked (the browser\'s damage application, and the host when a saved sheet marks more HP). Preservation by a mitigation option is L\'s (MitigationOption.preserveEffect).')),
  'EffectDef.endOnDealtDamage': g3(p(true, 'effect.ends + event:damage.dealt', 'G3', 'Ends on damage.dealt, which the host produces when the holder\'s damage roll is posted; a preserving option of the effect becomes ends.unlessOption.')),
  'EffectDef.partyDowntimeGrant': h(false, PARTY, 'K', 'Never authored in a catalog: the host-written copy of the downtime action of Automation.partyDowntime on every other party sheet (WarriorAutomation.synchronizeDowntime). Blocked on RD1 with Automation.partyDowntime; see that row for the plan (an Effect.linked party grant whose effect carries the rest-dialog action).'),
  'EffectDef.dicePool': p(false, 'expr:state', 'L', 'References the pool of Automation.dicePool by id. Open after L2c (named blockers): the only user, the Seraph class entry, is blocked by these fields alone since K7 released its ActionDef.target. Next step: two reusable extensions: an effect whose key and name are templated from its bindings (one effect per kept die, "Prayer Dice <n> (<value>)"), and a step that ends the running effect instance itself (removeEffect removes every effect of a key); and the sheet\'s pool controls (spend a die for Hope, remove a die) as generic effect actions. Reassigned from N to L2c (N2 review).'),
  'EffectDef.requiresCompanion': j2(p(true, 'effect.while + expr:companionAvailable', 'J', 'Delivered by J2: the effect lasts while companionAvailable() (v1 syncEffectDependencies removes it while the companion is unavailable); the host lifecycle evaluates it too.')),
  'EffectDef.counter': d2(p(true, 'step:state + effect.automation', 'D', 'Persisted as effect-owned number state counter (initial = the v1 value); the derived maximum, with its level thresholds, is the state step max and is never saved.')),
  'EffectDef.earthAuraGrant': h(false, LINKED, 'K', 'Druid Earth aura grant. Never authored in a catalog: the host (DruidEffects.synchronizeEarth) gives every saved player-owned sheet of the campaign, offline actors and the caster included, an "Elemental Aura: Earth - Strength" effect with an unchecked +1 Strength option while a druid holds both Elemental Aura: Earth and Channeling: Earth, and removes it when that druid\'s effects end. Blocked (I3): a cross-actor grant whose lifetime follows another actor\'s effects, applied to offline sheets without a workflow, is the linked-grant handler (K2: exclusiveSource, witchLinked, requiresSourceEffect); the aura that drives it converts (ActionDef.aura, task I7) and keeps the effect names synchronizeEarth reads. K2 delivered the primitive: the Earth aura feature could carry a host-applied watch rule on hasEffect("Elemental Aura: Earth") && hasEffect("Channeling: Earth") that applies (enter) and removes (exit) a grant effect whose effect.linked {to: party} is the Earth - Strength effect, which LinkedGrants gives every party sheet. Blocked: that is new catalog content beside synchronizeEarth, which already serves the v2 aura and channel effects by name and would grant twice; it converts when synchronizeEarth is retired for v2 druid effects (task M\'s host v1 removal) together with that catalog change.'),
  'EffectDef.group': i3(p(true, 'effect.group', 'I', 'Task I3: v2 Effect.group, a named group of mutually exclusive effects: applying one first removes the holder\'s other effects of that group (v1 and v2, any name or source; DM-managed effects stay), as v1\'s addEffect, then its stacking applies. The runtime emits the removals as removeEffect operations and the host batch refuses a group member that is still held (stale, 409); host watch rules remove the group too (EffectLifecycle.removeGroup), and v1\'s addEffect also replaces a stored v2 instance of its group. v1\'s host ignores the group of a host-run action\'s effect, so such an effect is rejected (v1-host-stacking).')),
  'EffectDef.requiresEffect': g3(p(true, 'effect.while + expr:hasEffect', 'G3', 'effect.while hasEffect(<name>); the lifecycle ends dependent effects in turn.')),
  'EffectDef.endOnDamage': g3(p(true, 'effect.ends + event:damage.after', 'G3', 'Ends on damage.after when event.damage.amount > 0 (not negated) and event.damage.severity reaches the value.')),
  'EffectDef.endAfterIncomingDamage': g3(p(true, 'effect.ends + event:damage.after', 'G3', 'Ends on damage.after when event.damage.amount > 0 (damage taken, not negated). Preservation by a mitigation option is L\'s (preserveAfterIncomingDamage).')),
  'EffectDef.beastform': j1(p(true, 'effect.transformation', 'J', 'Task J1: `Effect.transformation {label}` (label "Beastform"): while held the holder cannot cast domain-card spells, the sheet shows the effect on its own page with a Drop button, and it ends when the last Hit Point is marked (browser syncEffectDependencies and damage.ts, host DruidEffects.normalize), as v1 reads beastform. Built by the transform step; a catalog effect carrying it converts too.')),
  'EffectDef.features': kid(j1(p(true, 'effect.features', 'J', 'Task J1: `Effect.features`, nested sources `effect:<id>/feature:<i>` (automation-state source instances, host AutomationBatch effectFeature), counted by activeFeatures/hasFeature and the host feature lookup as v1. Converted with their own automation; v1 ignores a feature\'s own damage rules (only weapons and effects carry them), so `damage`/`damageTypeChoice` there reject. On a Beastform effect, effects a feature\'s sheet action applies last only while the form is held (v1 requiresEffect, engine.ts runActionDetailed): their `while` gains `hasEffect(<form>)`. A feature\'s v2 state follows its name to the next effect that grants it, as v1 keys its usage `feat:<name>` (syncAutomationState). Cannonball (its only other catalog user) is held by ChatBenefit.featureAction (G3).')), 'Automation', 'object', '[].automation'),
  'EffectDef.weapon': kid(j1(p(true, 'effect.weapon', 'J', 'Task J1: `Effect.weapon` replaces the holder\'s active weapons while held (activeWeapons, host BrowserStatRules), stored with `generated: "effect"`. v1 weapon automation on it is not converted (unknown field).')), 'Automation', 'object', 'automation'),
  'EffectDef.stance': f2(p(true, 'step:setMode + effect.ends', 'F', `v1 marks the effect of every stance it shifts into (never authored; an authored stance flag rejects). A stance is the source's stance mode: setMode ends the previous stance's effect, and the effect ends on Severe damage that was not negated (damage.after, amount > 0 and severity >= 3) and when the last Hit Point is marked (hp.marked), as v1 drops it; those end conditions run with the effect lifecycle of G3. v1 also drops a stance the character no longer knows or whose tier is above theirs (syncDerived); v2 keeps such a mode until it ends.`)),
  'EffectDef.damageTypeChoice': f2(p(true, 'effect.automation + step:damageRules', 'F', `While the effect is active, successful attacks may deal physical or magic damage (the Otherworldly stance; v1 used to find that stance by name). Becomes damageRules typeChoice.`)),
  'EffectDef.mitigation': kid(l2c(p(true, DAMAGE_BEFORE, 'L', 'Delivered by L2c: the effect\'s options become its own damage.before rules mitigation-<id> (the converter\'s Automation.mitigation mapping in the effect\'s source), which the damage dialog reads from a held v2 instance\'s automation (availableMitigations) as v1 read the instance\'s mitigation. Options that keep the effect: preserveEffect and preserveAfterIncomingDamage.')), 'MitigationOption', 'array'),
  'EffectDef.damage': p(true, 'effect.automation + step:damageRules', 'A2'),
  'EffectDef.name': p(true, 'effect.name', 'A2'),
  'EffectDef.kind': p(true, 'effect.kind', 'A2'),
  'EffectDef.until': p(true, 'effect.duration', 'A2'),
  'EffectDef.text': p(true, 'effect.text', 'A2'),
  'EffectDef.modifiers': kid(p(true, 'effect.automation + step:modify', 'A2'), 'Modifier', 'array'),
  'EffectDef.blocksMovement': g3(p(true, 'step:tokenMovement', 'G3', 'Host prevents player token movement while the effect lasts: a passive tokenMovement {blocked: true} step in the effect automation, read by MoveValidator from the stored instance.')),
  'EffectDef.unconsciousHp': c(false, DEATH, 'L2'),
  'EffectDef.spectralHp': c(false, DEATH, 'L2'),
  'EffectDef.phaseMovement': c(false, DEATH, 'L2', 'Spectral Form wall phasing is a host token rule.'),
  'EffectDef.lifeWard': c(false, DEATH, 'L2'),
  'EffectDef.endOnSourceSevere': k2(p(true, 'effect.ends', 'K', 'Task K2: an end on the applying actor (ends actor "source") on damage.after when event.damage.severity >= 3. The host produces it from the applying actor\'s damage notification (/api/damage-taken, and the Bone/Valor damage path, where v1 also ends these) for every holder whose effect names that actor as sourceActorId; the event carries the severity only. On a host-run action it rejects (v1-host-stacking: v1\'s host replaces it on every character before applying it again).')),
  'EffectDef.sourceActorId': q3(p(true, 'expr:source', 'Q', 'Delivered by Q3 (convertV1EffectInstance). Runtime provenance written when an effect is applied, never authored: the applying character\'s ID stays on the converted v2 instance, as the host batch stores it (AutomationBatch.apply). Rejected on an authored effect.')),
  'EffectDef.sourceKey': q3(p(true, 'expr:source', 'Q', 'Delivered by Q3 (convertV1EffectInstance). Runtime provenance, never authored: v1 stores the applying source\'s v1 key (feat:<name>, card:<name>, effect:<id>...), v2 its instance key. The data migration maps the key through the applying sheet\'s source instances (sourceInstances legacyKey -> key, holder or sourceActorId in the same campaign); an instance whose key does not resolve to exactly one row with an instance ID stays v1 and is reported. Rejected on an authored effect.')),
  'EffectDef.unique': d2(p(true, 'effect.stacking + trigger:roll', 'D', 'Stacking follows the v1 path: browser self actions replace any same-named effect that is not DM-managed (replaceKey); host-run actions (target, check, chatBenefits) replace by name only when unique, otherwise only the same source (replaceSource). A unique effect also offers only its first roll option whose roll target the roll carries, as a gate on each option.')),
  'EffectDef.lockedHp': h(false, MUTAGEN, 'J', 'HP cost of extra mutagen benefits; also raises the core healing floor.'),
  'EffectDef.die': d2(kid(p(true, 'effect.bindings + step:rollModifier', 'D', 'The die is evaluated for the applying actor into the effect bindings dieCount/dieSides/dieBonus; "@die" in dice and roll amounts reads them as params. Inert in the browser v1 engine; the host resolves it, so diceByFeature matches the caster by feature name as the host does.'), 'RollOption')),
  'EffectDef.rollOptions': kid(p(true, 'effect.automation + trigger:roll + step:rollModifier', 'A2'), 'RollOption', 'array'),
  'EffectDef.rollTriggers': kid(p(true, 'effect.automation + trigger:roll', 'A2'), 'RollTrigger', 'array'),
  'EffectDef.actions': kid(p(true, 'effect.automation + trigger:action', 'A2'), 'ActionDef', 'array'),

  // ---- ChatBenefit ----------------------------------------------------------------------------------------------
  'ChatBenefit.texts': g3(p(true, 'rule.texts', 'G3', 'The claim rule\'s texts: chatButton words the claim button, reportTitle the claim report.')),
  'ChatBenefit.cost': g3(p(true, 'trigger:claim + step:spend', 'G3', 'The claimant pays it from their core tracks before the steps. A paid claim whose benefit first clears a fixed amount of HP clears it before paying and requires that something was cleared, with v1\'s message (v1 refuses it before paying when no HP can be recovered); other paid HP claims reject.')),
  'ChatBenefit.sourceOnly': g3(p(true, 'trigger:claim', 'G3', 'trigger.sourceOnly: only the character whose rule posted the report may claim it (the host checks it, as v1).')),
  'ChatBenefit.report': g3(p(true, 'step:report', 'G3', 'Its text is a report step after the benefit\'s steps.')),
  'ChatBenefit.transferStress': g3(p(true, 'trigger:claim + step:requestAmount + step:change', 'G3', 'The claim rule asks the claimant for a whole number of Stress (1 to their marked Stress and the inviting character free slots), clears it, and marks it and gains as much Hope on the inviting character with `change` steps targeting `event.claim.source` (G3c). The invitation carries the inviting character core tracks; the host applies the change to the live sheet and refuses a mark that does not fit (as v1 does). v1 ignores the steps of such a benefit, so they are rejected.')),
  'ChatBenefit.id': g3(p(true, 'rule.id', 'G3', 'The claim rule ID <inviting rule>-claim-<id> (actionBenefits: claim-<source tag>-<id>), which is also the chat option ID.')),
  'ChatBenefit.label': g3(p(true, 'rule.label', 'G3', 'The claim button and report title.')),
  'ChatBenefit.steps': kid(g3(p(true, 'trigger:claim + rule.steps', 'G3', 'Run by the claimant\'s sheet for the claimant (host effect stacking: replaceSource unless unique). An effect the source\'s own rules also apply rejects (v1 keeps the two apart).')), 'Step', 'array'),
  'ChatBenefit.featureAction': p(false, 'rule.id + expr:source', 'G3', 'Source tag featureAction:<key>:<id>; becomes the originating rule reference. Its only catalog user (Cannonball) opens the action of an effect-granted feature (EffectDef.features, I) inside a druid Beastform (J1), so G3b2 left it unconverted.'),
  'ChatBenefit.exclusiveClaim': g3(p(true, 'trigger:claim', 'G3', 'trigger.exclusive: the first claim of the report closes the others; the host checks it with the claims (G3b2).')),

  // ---- Step -----------------------------------------------------------------------------------------------------
  'Step.itemId': c(false, 'core:rest-lifecycle', 'L2', 'Host adds an approved consumable to the inventory (rest-chat craft); no catalog uses it.'),
  'Step.minimumAmount': p(true, 'step:change + expr:max', 'A2'),
  'Step.fallbackEffect': kid(g3(p(true, 'step:branch + expr:hasPool + step:applyEffect', 'G3', 'Task G3h: a branch on hasPool(<resource>) (an active source defines the character pool: a v1 resource definition or a v2 shared pool) that runs the step, else applies the fallback effect, as v1 runAction.')), 'EffectDef'),
  'Step.op': p(true, 'step:change + step:applyEffect', 'A2', 'Converts clear, gain, mark and effect; the inventory op (see itemId) is not converted.'),
  'Step.resource': p(true, 'step:change', 'A2', 'A custom resource is the character pool of its ID: the own declaration of the source shares it, any other ID is bound with write access (task N2). scars and permanentHp are the core tracks (gain and mark both mark them; clearing permanent HP, which v1 ignores, rejects).'),
  'Step.amount': p(true, 'step:change', 'A2'),
  'Step.effect': kid(p(true, 'step:applyEffect', 'A2'), 'EffectDef'),

  // ---- ActionDef ------------------------------------------------------------------------------------------------
  'ActionDef.helpAlly': k1(p(true, HELP, 'K', 'Delivered by K1. An action rule with the cost, uses and availability checks and a final helpAlly {die, spellcastOnly?} step (v1 die default 6); helpAlly.description becomes the rule description. The sheet runs it only from the core Help an Ally dialog (its button opens the dialog with it selected, as v1): the dialog picks the ally and the commit names it (helpAlly.ally); the host batch gives the ally the help effect with the die raised by the helper\'s helpDie declarations, adds the helper\'s Experiences (helpExperiences) and Evasion (helpEvasion), and posts v1\'s Help an Ally announcement instead of an action report. v1 opens the dialog and returns before sendRoll, report and steps, and its host reads only cost, uses and usesSource, so those fields are documented no-ops (a test proves v1 ignored them). The core standard help (1 Hope) stays a host request.')),
  'ActionDef.texts': p(true, 'rule.texts', 'A2'),
  'ActionDef.requiresResource': d2(p(true, 'rule.condition + expr:resource', 'A2', `Sheet action: disabled with "Requires <resource label>". Roll option and trigger: v1 filters the row out, so it stays a condition. Where v1 only checks this in actionBlocker the row is shown disabled with its message, so the converter emits a leading \`require\` step (in actionBlocker order, before uses and costs); where v1 filters the row out it stays a rule condition and the row is hidden. Delivered by D2-a.`)),
  'ActionDef.resourceEmpty': d2(p(true, 'rule.condition + expr:resource', 'A2', `Sheet action: disabled with "Only while <resource label> is empty". Roll option and trigger: v1 filters the row out, so it stays a condition. Where v1 only checks this in actionBlocker the row is shown disabled with its message, so the converter emits a leading \`require\` step (in actionBlocker order, before uses and costs); where v1 filters the row out it stays a rule condition and the row is hidden. Delivered by D2-a.`)),
  'ActionDef.summon': j0(p(true, SUMMON, 'J', 'Delivered by J0 with primitives (no handler): a summonEntities step after the action\'s cost, uses, steps and report. It asks v1\'s summon dialog for the entities per entityPool of the active sources (at most count in all, within each pool\'s maximum and the first pooled group\'s groupMax, v1 summonCircles/summonLimits/summonProblem), gains each pool as the declaring source and runs that source\'s entities.summoned rules; the commit splits into one run per source. "Your Entity limit is reached" blocks the button before the uses and the cost, as v1. Only the COMMON action fields may sit beside it (v1 ignores the rest).')),
  'ActionDef.table': d2(kid(p(true, 'step:table', 'A2'), 'Step', 'array', 'outcomes[].steps')),
  'ActionDef.minimumHope': d2(p(true, 'rule.condition + expr:actor', 'A2', `Disabled with "Not enough Hope" on a sheet action, roll option and roll trigger. Where v1 only checks this in actionBlocker the row is shown disabled with its message, so the converter emits a leading \`require\` step (in actionBlocker order, before uses and costs); where v1 filters the row out it stays a rule condition and the row is hidden. Delivered by D2-a.`)),
  'ActionDef.refreshUses': p(false, 'resource.reset + step:change', 'L2', 'Refreshes rest-limited uses as if a rest had been taken.'),
  'ActionDef.portions': g3(p(true, 'step:change + step:consumeItem + step:branch', 'G3', 'Delivered by G3d. Only a consumable reads it (v1 useConsumableUnit). A portions action keeps the unit while its pool is above 0 after the action was paid, and an emptied pool uses the unit up; using up a unit (by any action without keepItem) first sets every portion pool of the item\'s `actions` back to its initial value, then consumes the unit, so the inventory write and the refill commit together in one batch. A pool the item does not declare is rejected (v1 refills only declared pools).')),
  'ActionDef.keepItem': p(true, 'none:keep-item', 'A2', 'When keepItem is true, the converter omits step:consumeItem.'),
  'ActionDef.doomsday': kid(p(false, 'step:forEach + step:roll + step:applyEffect', 'L2', 'L must support bounded repeated local rolls, scar changes, healing floors and the terminal core-state/effect outcomes; the runtime has no scar mutation primitive.'), 'EffectDef', 'object', 'effect'),
  'ActionDef.splendorAction': k3(p(true, 'step:requestAmount + step:spend + step:roll + step:forEach + step:report + step:selectTargets + step:change + step:applyEffect + step:choose', 'K', 'Delivered by K3 for `sunlight` (Stunning Sunlight) on a roll trigger, with primitives (no handler): the sheet asks for a whole number of Hope (1 to the Hope held), spends it, rolls the two damage results (3d20+3 and 4d20+5) and reports them, after the Spellcast roll of its own card (not a reaction). Task K7 converts the healing kinds with the host-linked actor data: healingHands (a chosen other character, refused while it holds the Healing Hands recovery effect, which the rule applies until its long rest; 1 Stress; 2 or 1 cleared by the roll), secondWind (1 HP or 3 Stress, on a chosen character after a roll with Hope) and salvation (chosen wounded allies, one Stress per HP cleared). Task K8 converts resurrection: a rolled d6 and, on 5 or lower, moveCard {vault, permanent} of its own card; the host keeps a permanently vaulted card vaulted against a stale save by the card\'s mark (SplendorActions.preserveSave). The other kinds are rejected with code `v1-splendor` (owner K) and their entries stay v1: invigoration needs a cross-actor use restore (a batch operation restoring another character\'s v1 usage or v2 counter) and its host-rolled Hope dice; zone needs the requiresSourceEffect activation extension and task L2c (protectionZone mitigation), and its entry also L2 (resetValue).')),
  'ActionDef.otherPlayerOnly': k3(p(true, 'trigger:roll', 'K', 'Delivered by K8: an after-roll rule with audience "otherPlayer" (a roll another player posted: the sheet compares the message\'s fromId with the viewing player, the host the roll\'s fromId with the acting character\'s owner, "This feature only applies to another player\'s roll." 403), in the JSON Schema (both validators) and the conformance fixtures. On a trigger for the character\'s own roll (audience self) v1 never offered it: rejected.')),
  'ActionDef.benefitsPerAmount': h(false, SPLENDOR, 'K', 'Conjured Steeds: v1 limits the claims of the action\'s benefits to the Hope spent minus one (chatBenefitLimit from the amount). Blocked (K8): invite.maxClaims is a literal, and the claimed steed lasts while the caster holds this cast\'s marker (requiresSourceEffect, see that row). Proposed: an expression-valued invite.maxClaims evaluated when the run posts its report, with the requiresSourceEffect extension.'),
  'ActionDef.excludeSourceActor': k3(p(true, 'step:selectTargets', 'K', 'Delivered by K7 for a target action (selectTargets without the acting character) and Healing Hands (always another character), and by G3b2 for chat benefits (`invite.excludeSourceActor`).')),
  'ActionDef.selectAmount': d2(p(true, 'step:requestAmount + expr:results', 'A2')),
  'ActionDef.castTokens': p(false, 'step:requestAmount + step:spend + expr:results', 'G3', 'G3h blocker (record not built): the primitive needs the requested roll to carry per-source data through V2RollRequest, the roll request and the host\x27s roll message to the posted roll, and a typed event.roll.recorded (expression types have no open-keyed record, so its names must be typed per source from that source\x27s requestRoll records), plus host validation and conformance fixtures; Unleash Chaos, the only user, also stays held by L2 (session resources), so no catalog row would move. Blocked by a missing reusable primitive: v1 stores the amount spent on the cast roll itself (spentTokens on the roll message) and the matching spentTokenDamage trigger reads it for exactly that roll, even after a later cast. A v2 requested roll carries no per-roll data an after-roll rule can read, and source state is one slot that a second cast overwrites. Proposed extension (reusable): requestRoll {record: {name: number}}, stored by the host on the roll message and read as event.roll.recorded.name by after-roll rules of the same source.'),
  'ActionDef.selectedAmount': g3(p(true, 'expr:results', 'G3', 'Delivered by G3d. v1 sets it to the amount the player chose and replaces any authored value (sheet withSelectedAmount, host ArcanaSageRules.selectAmount), so beside selectAmount it converts to the results.amount of the run. Without a chosen amount the authored number would be a fixed {amount} and is rejected, as is a {amount} text beside it.')),
  'ActionDef.spentTokenDamage': p(false, 'step:requestChatRoll + expr:event', 'G3', 'Blocked with castTokens: needs the recorded amount of the roll (event.roll.recorded.<name>, see castTokens) to roll that many dice as fixed magic damage. v1 refuses a roll without the recorded tokens of the cast.'),
  'ActionDef.layerRoll': g3(p(true, 'step:roll + step:forEach + step:branch + step:change', 'G3', 'Delivered by G3d for a host-owned action without an action roll (the only form v1 rolls). The run rolls a d6 per layer of the pool, clears one layer when any die is 5 or higher and all of them otherwise, and reports the result and the remaining layers; the roll is shown with the report of the action in the commit that writes the pool (v1 posted a separate feature roll card), and the effect that carries the layers ends through its tokenResource while-condition. Rejected beside the other rolls, steps and reports of the host action, which share the card of v1 in an order v2 cannot reproduce.')),
  'ActionDef.hostOwned': g2(p(true, 'trigger:action + step:requestChatRoll + step:spend', 'G2', 'Delivered by G2c. v1 sends a host-owned action without an action roll to its host; v2 batches are host transactions for every action, so the flag selects only what v1\'s host does differently: it rolls the action\'s damage at once (fixed dice, else Proficiency dice or Spellcast dice times the count) as the feature\'s damage roll (a requestChatRoll damage roll with v1\'s "<type> damage. <description>" consequence and the featureAction tag, no report), rolls its sendRoll dice alone (Evasion named in the consequence "+N Evasion against this attack." instead of added to the total), adds a selected amount to the cost with "Selected N <resource>.", and applies effects with host stacking. A host-owned action\'s @amount (never substituted by v1\'s host) and resource roll (rolled by card name) reject. On a roll option and a roll trigger it is a no-op beside the trigger damage it makes host-rolled. Host report lines (formatted by the host) are the v2 report\'s lines; minor wording differences.')),
  'ActionDef.removeFear': g3(p(true, 'step:require + step:changeFear', 'G3', 'Delivered by G3e for roll triggers (v1 sheet actions never read it): `require gm.fear >= 1` ("There is no GM Fear to remove.", v1\'s host refusal; v2 shows the trigger disabled with it, v1 failed on the click) then `changeFear clear 1`, committed in the host batch with the rest of the run (the host checks its before value against the campaign Fear). The report line is the generic "cleared 1 Fear", not v1\'s "Removed 1 GM Fear." Only 1 converts, as the host refused other amounts; beside giveFear it is rejected (v1 nets them).')),
  'ActionDef.bloodAutomation': g3(p(true, 'rule.steps', 'G3', 'Delivered by G3e: the flag only made v1\'s client ask the host for its Blood capability ("Update the host to use Blood automation."); the host reads nothing else from it. Every v2 run commits through the host batch, which an older host answers with its own "update the host" error, so the field converts to nothing. The workflow it flags (chat benefits, Witch actions, mitigation) is owned by the fields that carry it.')),
  'ActionDef.deferSourceUse': g2(p(true, 'step:use', 'G2', 'Delivered by G2c: `use {counter: source, deferred: true}`: the action is blocked while the source has no use left, as v1\'s actionBlocker, but consumes none; the source\'s roll trigger that v1 charges consumes it (Mutual Suffering).')),
  'ActionDef.hostRollAction': g2(p(true, 'step:requestRoll + step:spend + step:dualityDice', 'G2', 'Delivered by G2c. On a sheet action roll v1\'s host pays the cost and the source\'s uses when it posts the roll and applies nothing else; the requested v2 roll\'s run pays the same right after the send (F1b), and steps, report, uses, usesSource, table, selectAmount and confirm beside it reject (v1 ignores them). On a roll trigger with reroll "duality" it is an after-roll dualityDice reroll of both dice of the posted roll, applied by the host (v1\'s host did this only for the card it named, Reassurance; the field now says it).')),
  'ActionDef.specialAction': i5(p(true, 'step:spend + step:startCountdown + step:requestAmount + step:changeFear + step:requestChatRoll', 'I', 'Delivered by I5. v1\'s host resolves the action by kind, paying only the source\'s uses. massDisguise: a Stress spend (v1 marks one Stress whatever the declared cost, so a cost must be absent or one Stress), startCountdown "Mass Disguise — <character>" at 8 (a new host batch operation: the host adds the countdown to the session in the batch\'s transaction) and v1\'s guidance line; the report reads "spent 1 Stress", "started the countdown ..." and the guidance instead of v1\'s one combined line. nightTerror: requestAmount of stolen Fear from 0 to gm.fear (button "Steal Fear and roll"), changeFear clear, then with Fear stolen a host-posted requestChatRoll (host: true, new) of that many d6 as a physical damage roll "Night Terror damage" whose consequence carries v1\'s lines (requestChatRoll.values, new; {fear} is the host\'s remaining Fear), else v1\'s two report lines (presentation.explicitReport: the roll card is the record). One request as v1\'s: the host checks the stolen Fear against the live pool (changeFear now applies to the live pool and refuses clearing more than it holds), pays the use and posts the roll together, so a refusal posts nothing. Fields v1\'s host ignores beside the kind (steps, report, action uses, other action fields, a Night Terror cost) reject. vitality (task J4): a Vitality card that is a domain card with no declared cost converts: `require` the saved `vitalityBenefits` state is empty and no Vitality effect is held ("Vitality has already been used permanently."), `choose` two of hp/stress/thresholds, a branch per combination applying the permanent effect Vitality (thresholds a passive `modify`) with a recorded permanent `grant` per chosen track, then `moveCard {operation: "vault", permanent: true}` (the card is marked permanently vaulted; a fixed testing loadout keeps it in place, marked). The report reads "permanently gained 1 Hit Point slot" and "moved Vitality to the vault permanently" instead of v1\'s lines.')),
  'ActionDef.toggleEffect': kid(g3(p(true, 'step:branch + step:applyEffect + step:removeEffect', 'G3', 'Delivered by G3e for sheet actions: a leading `branch hasEffect(<key>, false)` that removes the effect (DM-managed effects stay) or applies it (replaceKey, as v1\'s addEffect), then the action\'s steps; the cost is paid either way. The condition ignores DM-managed effects, as v1 tests only others. Roll options and triggers reject it (v1\'s host ignores it for triggers).')), 'EffectDef'),
  'ActionDef.copycat': j3(p(true, 'step:borrowCard + step:spend + step:use + step:report', 'J', 'Delivered by J3 with a reusable step (no registered handler). borrowCard asks the sheet\'s card picker (the host lists the other active characters\' loadout cards of level 1 to 8, v1\'s /api/copycat list) before anything is paid, binds {name, level, from} and emits the borrowing; the cost is Hope equal to half the card\'s printed level rounded up, then the source\'s once-per-long-rest use, then a report naming the card and its lender. The host checks the lender and the card against its own sheets and catalog, ends the card borrowed before (effects, pools, uses and saved state) and stores a copy of the catalog card on the source\'s row (CopycatCards.borrow). v1\'s host ignores every other field of the action and refuses any other source limit, so the converter rejects them.')),
  'ActionDef.giveFear': g3(p(true, 'step:changeFear', 'G3', 'Delivered by G3e for roll triggers (v1 sheet actions never read it): `changeFear gain 1`, committed in the host batch with the rest of the run (Fear stays capped at the host maximum). The report line is the generic "gained 1 Fear", not v1\'s "Gave the GM 1 Fear." Only 1 converts, as the host refused other amounts.')),
  'ActionDef.chatDamage': g2(p(true, 'rule.followUp + step:requestDamage', 'G2', 'Delivered by G2e. v1\'s host attaches a spell damage button (actionDamage) to the report of an action or roll trigger it runs; the button opens the damage dialog titled by the source (magic unless typed, spelldamage, not critical) and pays nothing. v2: a generated chat action rule <rule>-chat-damage (requestDamage spell: true) that the rule\'s followUp names; the host attaches it to the report as actionFollowUp and the button runs it. Rejected beside followUpAction (v1 shows both buttons), on an action v1 runs in the sheet (no button there) and on a rule without a report.')),
  'ActionDef.excludesEffect': d2(p(true, 'rule.condition + expr:hasEffect', 'A2', `Sheet action and roll trigger: disabled with "Effect is already active". Roll option: v1 filters the row out, so it stays a condition. Where v1 only checks this in actionBlocker the row is shown disabled with its message, so the converter emits a leading \`require\` step (in actionBlocker order, before uses and costs); where v1 filters the row out it stays a rule condition and the row is hidden. Delivered by D2-a.`)),
  'ActionDef.vaultSource': j4(p(true, MOVE_CARD, 'J', 'Delivered by J4 on a roll trigger of a domain card (v1\'s host vaults the card of a feature action after its roll): a last `moveCard {operation: "vault"}` step moves the source\'s own card (or the loadout row a borrowed source lives on) from the loadout to the vault with the run\'s commit; the host checks the card is still at that position of the saved loadout ("This card is no longer in your active loadout."). Rejected on an action or option (v1 ignores it) and on a source that is not a domain card.')),
  'ActionDef.resourceRoll': d2(p(true, 'step:requestAmount + step:requestChatRoll + step:spend', 'D', 'The amount dialog ("<Resource> to spend/mark", button "Spend/Mark <Resource> and roll") is followed by a host-rolled chat roll of that many dice (a damage roll with its tags and label when the action has a type, plus the flat bonus per die), then the amount is paid in place of any cost of that resource. v1 logs no report for it, so the rule carries presentation.noReport. When the roll cannot be sent v1 keeps its amount dialog open; v2 offers a Try again prompt for the same roll. A gold roll (task N2) chooses handfuls of 10 coins from the gold core track (prompt "Handfuls of gold to spend", button "Spend handfuls of gold and roll") and pays 10 coins per handful. Roll option and trigger forms stay unconverted.')),
  'ActionDef.codexSwap': j4(p(true, MOVE_CARD, 'J', 'Delivered by J4: a `moveCard {operation: "swap", prompt}` step asks (the `choose` interaction) for a vault card that is not permanently vaulted and exchanges it with the source\'s own loadout card, in the same position and without a Recall cost; a fixed testing loadout cannot swap ("The testing loadout cannot be changed."). The action\'s uses and gates convert as any action\'s. v1 handled codexSwap on its own path before every other field, so only the common action fields and confirm may sit beside it; a source that is not a domain card is rejected.')),
  'ActionDef.requiresZeroHope': d2(p(true, 'rule.condition + expr:actor', 'A2', `Disabled with "Requires zero Hope" on a sheet action, roll option and roll trigger. Where v1 only checks this in actionBlocker the row is shown disabled with its message, so the converter emits a leading \`require\` step (in actionBlocker order, before uses and costs); where v1 filters the row out it stays a rule condition and the row is hidden. Delivered by D2-a.`)),
  'ActionDef.loadoutDomain': d2(p(true, 'rule.condition + expr:loadoutCount', 'A2', `Sheet action: disabled with "Requires more matching domain cards in the active loadout". Roll option and trigger: v1 filters the row out, so it stays a condition. Where v1 only checks this in actionBlocker the row is shown disabled with its message, so the converter emits a leading \`require\` step (in actionBlocker order, before uses and costs); where v1 filters the row out it stays a rule condition and the row is hidden. Delivered by D2-a.`)),
  'ActionDef.hopeDice': d2(p(true, 'step:requestAmount + step:requestChatRoll + step:spend', 'D', 'A Hope-funded damage roll: the same amount dialog, chat roll and payment as resourceRoll with resource hope. v1 leaves the button enabled with no Hope and offers a dialog that cannot be submitted; v2 disables the button with "Not enough hope" instead. Roll option and trigger forms stay unconverted.')),
  'ActionDef.witchAction': h(false, LINKED, 'K', 'lunarRoll and lunarAdvance (Lunar Phases), talisman and lifeblood (host-created Enchanted and Lifeblood Talisman items). Blocked (K8 re-checked): the talisman forms create a transferable item whose holder receives a mitigation effect (EffectDef.mitigation, task L2c, and the item-held linked grant proposed under witchGrant); the lunar forms reduce to roll + branch + applyEffect (group lunar-phases, a face state), but their only entry is held by the face-1 effect\'s mitigation (L2c).'),
  'ActionDef.patronDice': p(true, 'step:requestAmount + step:spend + step:roll + step:forEach + step:change + step:report', 'I', `Delivered by I2 for a sheet action (a roll trigger or option rejects it): "heal", "ire" and "vengeance". The sheet asks for a whole number of Favor (Vengeance: of HP marked from the attack, 1 to the HP slots) with the v1 blocker "Not enough Favor", pays the Favor (Vengeance: only its declared cost of exactly 1; v1 reports a payment it never makes otherwise, so that rejects), rolls the dice in the run (a d6, a d8 from level 5: \`actor.level >= 5 ? 8 : 6\`, v1's patronSides) and applies the mode after the cost and uses: heal clears one marked HP per result of 4 or more (reporting the HP actually cleared), ire reports the highest face, vengeance how many attacker HP the 4+ results mark. The report keeps the cost line and the rule's own lines under presentation.explicitReport (not with steps, whose generated lines stay): "Rolled NdS: [faces].", then v1's mode line; v1's "Spent N Favor." is the generated cost line. The dice are rolled by the browser run and committed with the batch, where v1's host rolled them. v1's host runs these actions, so their effect steps use the host stacking rules. Beside selectAmount, actionRoll, resourceRoll, hopeDice, sendRoll, damage, target, check, chatBenefits, hostOwned, table, layerRoll, portions and the other fields v1 handles on its own path, and beside spendFavor, it rejects. The mitigation option form (Deadly Vengeance as a damage option) stays L's MitigationOption.patronDice.`),
  'ActionDef.spendFavor': p(true, 'step:requestAmount + step:spend + step:report', 'I', `Delivered by I2 on a sheet action and a roll trigger: the sheet asks how much Favor to spend (1 to the Favor held; v1 blocker "Not enough Favor"), pays it and reports the Stress the target marks ("After a successful action roll with Hope, the target marks N Stress."; v1 worded it "Spent N Favor after a successful ..."). On a roll trigger it is offered only while the roll's difficulty, when known, was met (\`!event.roll.successKnown || event.roll.total >= event.roll.difficulty\`, v1's availableRollTriggers) besides the trigger's own \`when\`. Nothing marks the Stress: v1 only reports it.`),
  'ActionDef.menacingReach': i7(p(true, 'step:require + step:applyEffect + step:report + expr:weaponName + expr:weaponRange + expr:hasEffect', 'I', 'Task I7: Warlock Menacing Reach, a host-run action in v1 (resolveWarlockAction). Row blockers in v1\'s order: an active Primary weapon (present(weaponName("primary")), "Equip a primary weapon first"), a known range ("The primary weapon has no supported range."), no "Menacing Reach" effect ("Menacing Reach is already active"); after the 1 Favor cost and uses, a manual "Menacing Reach" effect whose text fills {weapon}, {range} (one step further, Very Far at most) and {normal} from its bindings, and a report of the same line (explicit report: "spent 1 Favor" plus the line). Only a cost of exactly 1 Favor converts (v1 reports "Spent 1 Favor." whatever the cost).')),
  'ActionDef.usesSource': p(true, 'step:use', 'A2'),
  'ActionDef.magicOnly': d2(p(true, 'rule.condition + expr:event', 'D', 'Roll options and triggers gate on event.roll.magic (magic damage or spell damage tags, or an own magic weapon). An option converts only on a damage roll, where every weapon (companion included) carries the magicdamage tag; plain actions reject it as inert.')),
  'ActionDef.channelRawPower': kid(j4(p(true, `${MOVE_CARD} + step:choose + step:branch + step:applyEffect + step:change`, 'J', 'Delivered by J4 (Sorcerer Channel Raw Power, sorcerer.ts): `moveCard {operation: "vault", prompt, as: "card"}` (the player picks a loadout card, which goes to the vault and is bound as `{name, level, domain}`), a `choose` of the benefit, then a `branch`: Hope equal to the card level (`change gain`, capped at the Hope slots as v1) or the defined effect applied with its `@cardLevel` as the binding `bonus` (twice the level, read as `params.bonus` by the effect\'s own rules) and its text "<card> (level N): +B damage on one spell." (the effect\'s own text is replaced, as v1 did). Every roll option of the effect must declare `value: "@cardLevel"` (v1 overwrites all of them). v1 asked card and benefit in one dialog; v2 asks them one after the other and reports "moved <card> to the vault" and "gained N hope" or "applied Channel Raw Power" instead of v1\'s three lines.')), 'EffectDef'),
  'ActionDef.chooseEffects': kid(j4(p(true, 'step:choose + step:branch + step:applyEffect + step:report', 'J', 'Delivered by J4 (Sorcerer Transcendence, sorcerer.ts): a `choose` of exactly `count` different options, then for each option in order a `branch` on its choice that applies its effect and reports v1\'s line "Gained <effect>: <benefit>." (`presentation.explicitReport`). An option with `chooseTrait` also asks for a trait (a nested `choose`) and applies one effect per trait with `@choice` replaced in its modifiers and the trait appended to its name; only one option may ask for a trait (v1 shares one choice). v1 asked benefits and trait in one dialog; v2 asks the trait after the benefits and does not show v1\'s "They last until your next rest." sentence.')), 'EffectDef', 'object', 'options[].effect'),
  'ActionDef.rollDicePool': p(false, 'step:roll + step:setState', 'L', 'Rolls the persisted dice pool (Prayer Dice). Open after L2c (named blockers): the only user, the Seraph class entry, is blocked by these fields alone since K7 released its ActionDef.target. Next step: two reusable extensions: an effect whose key and name are templated from its bindings (one effect per kept die, "Prayer Dice <n> (<value>)"), and a step that ends the running effect instance itself (removeEffect removes every effect of a key); and the sheet\'s pool controls (spend a die for Hope, remove a die) as generic effect actions. Reassigned from N to L2c (N2 review).'),
  'ActionDef.weaponRanges': p(true, 'rule.condition + expr:event + expr:lower', 'A2', 'Only roll options (any selected weapon, not spell damage) and triggers (own active weapons only) read it, case-insensitively against event.roll.weaponRange; plain actions reject it as inert.'),
  'ActionDef.requiresCompanion': j2(p(true, 'step:require + expr:companionAvailable', 'J', 'Delivered by J2: a leading require "Your companion is unavailable", ranked after the Hope minimum and before the Druid aura as in v1\'s actionBlocker; on roll options and triggers the same row blocker.')),
  'ActionDef.confirm': d2(p(true, 'rule.presentation.confirm', 'A2')),
  'ActionDef.companion': j2(p(true, 'step:require + step:change + expr:companionAvailable', 'J', 'Delivered by J2 for sheet actions: the companion availability blocker, then (after cost and uses, before the steps, as v1 runAction) comfortHope gains one Hope and comfortStress clears one owner Stress and one companionStress (track) with v1\'s single report line (explicitReport; only fields v1 reports before it may sit beside it). v1 also runs it from roll options and local roll triggers (commitRollOptions, the chat card) but not on its host trigger path; those rows stay open (no catalog user).')),
  'ActionDef.beastform': j1(p(true, 'step:transform', 'J', 'Task J1: a transform step of the beastform family after the action\'s cost, uses, steps and report (v1 runs the action, then adds the form effect). The player picks a form of the character\'s tier or lower in v1\'s dialog; the declared Stress becomes the step\'s waivable `stress`, paid after the choice unless a formWaiver covers the form, plus a hybrid\'s Stress. Other action paths beside it reject.')),
  'ActionDef.assumeBeastform': j1(p(true, 'step:transform', 'J', 'Task J1: transform {form, catalog: true, duration: until}: the fixed ordinary form from the served class catalog (RuntimeContext.catalogForms, which reads v1 beastforms and v2 form steps), any tier, the action\'s own cost, "Transformed into <form> for the scene."')),
  'ActionDef.evolution': j1(p(true, 'step:transform', 'J', 'Task J1: transform {evolution: true}: the dialog also asks for a trait, raised by 1 while the form lasts; the cost stays a plain spend (no waiver), as v1.')),
  'ActionDef.channel': i7(p(true, 'step:applyEffect + effect.group + effect.tags', 'I', 'Task I7: Druid Elemental Incarnation (druid.ts channelElement). The action\'s steps must apply the channel effect (group "channel"), which carries the tags channel and channel:<element>; v1 benefits of other sources become their own host watch rules on the tag (Automation.channelBenefit), and the host links the benefits of v1 features to a new v2 channel effect (DruidEffects.linkLegacyChannelBenefits, requiresEffect = the channel effect\'s name, as v1). A v1 channel effect reads as tagged (group channel, element from its name, as v1\'s activateAura reads it). Its entry is also held by grantsFeatures (K4).')),
  'ActionDef.aura': i7(p(true, 'step:require + step:use + step:applyEffect + effect.group + effect.tags + expr:hasEffectTag', 'I', 'Task I7: Druid Elemental Aura (druid.ts activateAura): the row blocker hasEffectTag("channel") ("Channel an element first"), the once-per-rest use, then an aura request effect (named after the action, group aura, tag aura, while hasEffectTag("channel")). The aura feature of the channeled element is a host watch rule on hasEffectTag("aura") && hasEffectTag("channel:<element>") that applies its aura in group aura, replacing the request in the same host transaction (Automation.channelBenefit; it needs auraElement, which the catalog now names). Differences: the report has no "Gained <aura>." line, and without a matching aura feature the request stays instead of v1 refusing before the use. Its entry is also held by grantsFeatures (K4).')),
  'ActionDef.report': p(true, 'step:report', 'A2'),
  'ActionDef.weaponRange': p(true, 'rule.condition + expr:event + expr:lower', 'A2', 'Only roll options and triggers read it, case-insensitively against event.roll.weaponRange (companion weapons count); plain actions reject it as inert.'),
  'ActionDef.shiftStance': f2(p(true, 'step:choose + step:branch + step:setMode + step:report', 'F', `After the gates, costs and uses: a require ("Choose a known stance from your tier or below."), a choice of the known stances of the character's tier or below (state.knownStances, actor.tier), a Damage bonus trait choice for a chooseTrait stance, and setMode stance with the stance's effect until the end of the scene. The report is v1's "Shifted into <stance>[ (<trait>)]" under the source's name (presentation.explicitReport). v1 picks stance and trait in one dialog that shows the stance text; v2 asks in two choices with the stance names. v1 titles every shift "Stance Fighter"; v2 titles it with the source name, which is the same for the shipped feature. The dialog's section that saves missing stance choices of an existing character is not converted (character creation and level-ups fill state.knownStances).`)),
  'ActionDef.refocus': f2(p(true, 'step:roll + step:forEach + step:change + step:report', 'F', `After the gates, costs and uses: roll a d6 per point of Instinct (none at 0 or lower), set the focus pool to the highest face (0 without dice) and report v1's "Refocused: [faces]; N Focus" or "Focus cleared to 0 (Instinct is 0 or lower; no dice rolled)" under "Refocus" (presentation.explicitReport; report values list a roll's faces).`)),
  'ActionDef.requiresFeature': d2(p(true, 'rule.condition + expr:hasFeature', 'A2', `v1 hides a sheet action (when the sheet's own feature list lacks it: \`hasSheetFeature\`) and a roll option (\`hasFeature\`) without the feature; on a roll trigger only actionBlocker checks it, so it is disabled with "Required feature is not available". Where v1 only checks this in actionBlocker the row is shown disabled with its message, so the converter emits a leading \`require\` step (in actionBlocker order, before uses and costs); where v1 filters the row out it stays a rule condition and the row is hidden. Delivered by D2-a.`)),
  'ActionDef.excludesFeature': d2(p(true, 'rule.condition + expr:hasFeature', 'A2', `Sheet action and roll trigger: disabled with "This option has been replaced by another feature". Roll option: v1 filters the row out, so it stays a condition. Where v1 only checks this in actionBlocker the row is shown disabled with its message, so the converter emits a leading \`require\` step (in actionBlocker order, before uses and costs); where v1 filters the row out it stays a rule condition and the row is hidden. Delivered by D2-a.`)),
  'ActionDef.deathMove': c(false, DEATH, 'L2', 'Chooses a death move (risk or avoid); resolution stays code-owned.'),
  'ActionDef.id': p(true, 'rule.id', 'A2'),
  'ActionDef.label': p(true, 'rule.label', 'A2'),
  'ActionDef.timing': p(true, 'trigger:action', 'A2'),
  'ActionDef.chatOnly': p(true, 'trigger:action', 'A2'),
  'ActionDef.followUpAction': g2(p(true, 'rule.followUp', 'G2', 'Delivered by G2e. v1\'s host attaches actionFollowUp {name, id, label} to the report of a host-run action (the follow-up is a chatOnly actionRoll of the same automation); its chat button runs that action. v2: Rule.followUp names the converted chat action rule; the sheet sends it with the report, the host resolves it through the source\'s v2 automation (P4) and attaches actionFollowUp with the source key and rule, whose button runs the rule. Accepted difference: the v2 id is the rule ID (action-<id>).')),
  'ActionDef.downtime': c(false, 'core:rest-lifecycle + trigger:event + event:rest.move + step:table', 'L2', 'Downtime move metadata (rest kind, additional, consumeItem, host-added craft recipe, table).'),
  'ActionDef.cost': p(true, 'step:spend', 'A2', 'A gold cost spends the gold core track; another undeclared resource is a write-bound character pool (task N2).'),
  'ActionDef.costConditions': d2(kid(p(true, 'step:let + step:spend + expr:actor', 'A2', 'Delivered generically by D2 (no longer deferred to L): ordered per-resource replacements use existing sheet predicates and snapshot all costs before payment.'),
    'SheetCondition', 'array', undefined, ['cost'])),
  'ActionDef.mutagens': kid(h(false, MUTAGEN, 'J', 'Paired mutagen choices; benefits[].effect is walked.'), 'EffectDef', 'object', 'benefits[].effect'),
  'ActionDef.steps': kid(p(true, 'rule.steps', 'A2'), 'Step', 'array'),
  'ActionDef.uses': p(true, 'step:use + resource.reset', 'A2'),
  'ActionDef.sendRoll': d2(p(true, 'step:requestChatRoll', 'D', 'A plain roll the roll owner posts to the chat after any amount and confirmation, sourced like the action; the host rolls it so nothing is revealed before the send. The dice count may be a whole number or the @values v1 substituted (clamped as v1 clamped them), added to the Evasion when base is set. Only actions convert: v1 runs a trigger sendRoll on the host (task R ports that read).')),
  'ActionDef.actionRoll': d2(p(true, 'step:requestRoll', 'A2')),
  'ActionDef.ancestryChoice': p(false, 'step:choose + step:setState', 'I', 'Character-creation ancestry or feature choice. Blocked (I1): no primitive changes the character\'s ancestry (core ancestry, ancestryFeature and heritage rows, v1 replaceAncestry), expressions carry no ancestry feature collection for choose.optionsFrom, and v2 downtime actions have no rest dialog yet (RD1). Proposal: a core-owned replaceAncestry step plus an ancestry catalog collection.'),
  'ActionDef.endEffect': g3(p(true, 'step:removeEffect', 'G3', 'Delivered by G3e: a `removeEffect` of the effect\'s key (its name; DM-managed effects stay) after the steps of a sheet action or roll option, as v1\'s runAction (an option commits after the roll is sent), and before the steps of a host-run action, as v1\'s host. A roll trigger\'s endEffect is RollTrigger.endEffect (G2b). v1\'s host rejects an option roll whose prepared effect already ended; v2 ends nothing then. A check beside it is rejected (v1 never reaches it).')),
  'ActionDef.requiresEffect': d2(p(true, 'rule.condition + expr:hasEffect', 'A2', `Sheet action: disabled with "Required effect is not active". Roll option and trigger: v1 filters the row out, so it stays a condition. Where v1 only checks this in actionBlocker the row is shown disabled with its message, so the converter emits a leading \`require\` step (in actionBlocker order, before uses and costs); where v1 filters the row out it stays a rule condition and the row is hidden. Delivered by D2-a.`)),
  'ActionDef.damage': d2(p(true, 'step:requestDamage', 'D', 'A sheet action opens the damage dialog of a feature weapon built from {dice, fixed, extraDice, type, count: "spellcast"} (literal dice only), titled and sourced like the action, with the cost and blocker of the action enforced inside it. The dialog rolls and posts the damage, so nothing is revealed before the send; the action is charged after the send and v1 logs no report. Only sheet actions convert: v1 opens the damage of a trigger, option or effect action from the chat card, and reads the damage of a source with an attack action roll as the weapon of that attack.')),
  'ActionDef.target': k3(p(true, 'step:selectTargets + step:forEach + step:change + step:applyEffect', 'K', 'Delivered by K7 for `actor` with the host-linked actor data (schema reference, "Host-linked actors (K7)"): selectTargets of a connected party member (not the acting character with excludeSourceActor or transferHope) after the costs and uses, then the steps on it (forEach, each core track change and effect step naming the target); the batch applies them to the live sheet and refuses a stale copy (409). Only literal and dice amounts convert (v1 reads an @ amount from the target sheet). Task K8: `party` and `allActors` select every connected party member or every character with a saved sheet, the acting character included, without a prompt (selectTargets all: true); `anyActor` asks for any active actor (selectTargets from "anyActor"): an NPC token or a character without a saved sheet is known by identity only (sheetless), can receive effects (the host starts its sheet, as v1) and has no track to read or change.')),
  'ActionDef.chatBenefits': kid(g3(p(true, 'rule.invite + trigger:claim', 'G3', 'Delivered by G3b2: each benefit becomes a claim rule of the source that the action\'s or roll trigger\'s rule invites (rule.invite). The host attaches v1\'s actionBenefits to the run\'s report, and another character\'s claim is a batch the host checks (eligibility, one claim per player, exclusive and maxClaims) and records in the same transaction, authorized against the claim rules stored with the report. An action roll\'s benefits are offered on the run\'s report that follows the roll (v1: on the roll card). Not on a rule without a report.')), 'ChatBenefit', 'array'),
  'ActionDef.allowSourceOwner': g3(p(true, 'rule.invite', 'G3', 'Delivered by G3b2: invite.allowSourceOwner (read only beside chatBenefits, as v1).')),
  'ActionDef.transferHope': k3(p(true, 'step:selectTargets + step:requestAmount + step:spend + step:change', 'K', 'Delivered by K7: a connected party member other than the acting character, then 1 to the smaller of the character\'s Hope and the target\'s Hope room (v1 refuses an amount the target cannot receive), spent and gained by the target.')),
  'ActionDef.distributeHope': k3(p(true, 'step:selectTargets + step:forEach + step:requestAmount + step:change + step:require', 'K', 'Delivered by K7: 1 to N other characters with a saved sheet, each gaining 1 or more Hope within its Hope room, at most N in all (v1\'s host allocation checks), before the action\'s own steps.')),
  'ActionDef.check': p(true, 'step:roll + step:branch + step:change', 'F', 'Delivered by F3: a host-rolled single die, then the steps (success), a gain, or a marked track (unless). Effect-applying steps, and a roll option\x27s check (v1 never reads it), are documented below.'),

  // ---- ResourceDef ----------------------------------------------------------------------------------------------
  'ResourceDef.sessionReset': p(false, 'resource.reset', 'L2', 'Session lifecycle reset is a core progression/rest hook owned by L2.'),
  'ResourceDef.resetValue': p(false, 'resource.reset', 'L2', 'Rest reset values are applied by the core rest lifecycle owned by L2.'),
  'ResourceDef.minimumReset': p(false, 'resource.reset', 'L2', 'Minimum rest regeneration is enforced by the core rest lifecycle owned by L2.'),
  'ResourceDef.cardOnly': p(true, 'resource.cardOnly', 'A2'),
  'ResourceDef.group': p(true, 'resource.group', 'A2'),
  'ResourceDef.groupMax': p(true, 'resource.groupMax', 'A2', 'Enforced by the runtime and host batch and re-clamped on sync (task N2).'),
  'ResourceDef.whileEffect': g3(p(true, 'step:resource + resource.while + expr:hasEffect', 'G3', 'resource.while hasEffect(<name>): the lifecycle stores 0 in the shared pool while the effect is absent.')),
  'ResourceDef.sessionHope': p(false, 'resource.reset + trigger:event + event:session.started + step:change', 'I', 'Slayer Dice: unspent dice convert into capped Hope before the new session. Blocked (I1): nothing produces session.started yet (the host new-session path is v1 only) and the entry also needs ResourceDef.session (L2); its hopeReward converts (I8).'),
  'ResourceDef.id': p(true, 'step:resource', 'A2', 'Shares the character pool of that ID (resource.pool, task N2), as v1 keeps every custom resource in one map keyed by ID.'),
  'ResourceDef.label': p(true, 'step:resource', 'A2'),
  'ResourceDef.initial': p(true, 'resource.initial', 'A2'),
  'ResourceDef.max': p(true, 'resource.max', 'A2'),
  'ResourceDef.session': p(false, 'resource.reset', 'L2', 'Session-scoped resource resets belong to the core session lifecycle owned by L2.'),
  'ResourceDef.longRestLoss': p(true, 'resource.loss', 'A2'),
  'ResourceDef.resetOn': p(true, 'resource.reset', 'A2'),

  // ---- RollOption (extends ActionDef) ---------------------------------------------------------------------------
  'RollOption.helpAllyDie': k1(p(true, 'step:dualityDice', 'K', 'Delivered by K1 with EffectDef.helpAlly: host-written on the help effect\'s options (with hostOwned, advantage and the helper\'s Experience options), converted with the whole host-built instance (convertV1HelpEffect).')),
  'RollOption.dieSizes': d2(p(true, 'step:choose + step:rollModifier', 'A2', 'Inline selection replaces the final dice after quantity and conditional dice, including the first-size row fallback. Same-source passive stat modifiers reject; active v2 passive stat modifiers on other sources block the roll until sheet totals include them.')),
  'RollOption.expendOn': g2(p(true, 'trigger:roll + step:forEach + step:branch + step:change', 'G2', 'Delivered by G2e. v1\'s host empties an item option\'s requiresResource pool when a die of the option\'s own breakdown entry shows the face, with a line on the roll card. v2: the roll owner tags the option\'s contribution with its option: tag (RollDie.option); an automatic, repeatable after-roll rule <rule>-expend finds the option\'s dice (die.option == optionTag(id)) and sets the pool to 0, with v1\'s line as its report. Inert in v1, and a no-op here, outside an item\'s top-level rollOptions or without requiresResource. Accepted difference: the line is an ACTION USED report after the roll, not a line on the roll card.')),
  'RollOption.deathrun': h1(p(true, MULTI_DICE, 'H', 'Only the single damage option (weapon "any") of a deathrun effect; see EffectDef.deathrun. Elsewhere it is rejected.')),
  'RollOption.traitChoices': d2(p(true, 'step:choose + step:rollModifier', 'A2', 'An inline "Damage bonus trait" select lists the allowed traits with their totals ("Finesse (+2)"), defaults to the highest total (the first listed trait wins a tie) and adds the chosen total as the option value. Totals include v1 and v2 passive modifiers. Rejects beside chooseTrait, resourceMultiplier or effectValue, which v1 resolves differently.')),
  'RollOption.requiresRollOutcome': g2(p(true, 'rule.condition + expr:event', 'G2', 'Delivered by G2d: the condition `event.roll.attackOutcome` is hope or critical. `attackOutcome` is a new identity field of event.roll (empty by default) that the roll owner sets on a weapon damage roll opened from the chat card of the attack it follows, as v1 passes the attack outcome to the damage dialog; every other roll, including a damage dialog opened without an attack, leaves the option unavailable, as in v1.')),
  'RollOption.chooseTrait': d2(p(true, 'step:choose + step:rollTrait', 'A2', `An inline "Weapon trait" select lists all six traits with their totals and defaults to the highest. The selected trait replaces the weapon attack roll's trait (rollTrait): the roll dialog swaps the trait contribution and recomputes the roll bonus for the chosen trait, as v1 does; the posted roll keeps its original trait tag. Offered on a weapon attack only.`)),
  'RollOption.maximizeDie': d2(p(true, 'step:outgoingDamage', 'D', 'The roll dialog lists the dice of the damage expression it is building in a Damage die control on the row; the chosen die is replaced by its maximum before sending. Offered on damage rolls with a weapon only, and blocked like v1 when no die remains or the host cannot keep zero dice.')),
  'RollOption.linkedDamageTrait': d2(p(true, 'step:outgoingDamage + expr:actor', 'D', 'An attack (or any other duality roll) carries the summed multiplier times the trait total as the linkedDamage:N source tag that its chat card hands to the damage dialog; v1 ignores it on a damage roll.')),
  'RollOption.linkedDamageMultiplier': d2(p(true, 'step:outgoingDamage + expr:actor', 'D', 'Scaled by the chosen quantity like v1 (the multiplier defaults to 2); v1 reads it only beside linkedDamageTrait, so it rejects alone.')),
  'RollOption.allResourceDice': d2(p(true, 'step:rollModifier + step:require + expr:resource', 'D', 'Rolls every die of the named pool (it replaces each other dice field). v1 lets the row be ticked and then blocks the send with "<source>: no dice left"; v2 shows the row disabled with that message while the pool is empty.')),
  'RollOption.advantageDie': p(true, 'step:dualityDice', 'A2'),
  'RollOption.magicDamage': d2(p(true, 'step:outgoingDamage', 'D', 'A damage roll is labelled (magic) and tagged magicdamage; v1 ignores it on other rolls.')),
  'RollOption.rerollBelow': i4(p(true, 'step:outgoingDamage', 'I', 'Delivered by I4b: `outgoingDamage.rerollBelow`, a number value evaluated when the option is staged (like `linkedDamage`). A weapon damage roll carries the largest value over the selected v1 and v2 options as `damageRules.rerollBelow`, as v1 sends it, and the host rerolls every damage die below it once while it rolls (DiceRoller.rerollBelow, noting "Rerolled damage dice below Proficiency"). A falsy v1 value sends nothing, so 0 converts to no setting; a host without damage-die rerolls blocks the roll with v1\'s message.')),
  'RollOption.resourceMultiplier': d2(p(true, 'step:rollModifier + expr:resource', 'A2')),
  'RollOption.traitValue': p(true, 'step:rollModifier + expr:actor', 'A2'),
  'RollOption.derivedProficiency': p(true, 'step:rollModifier + expr:actor', 'A2'),
  'RollOption.experience': d2(p(true, 'step:experienceCost', 'A2', 'The roll panel substitutes the Experience cost and multiplier, checks combined costs and reports the result. Same-source passive stat modifiers reject; active v2 passive stat modifiers on other sources block the roll until sheet totals include them.')),
  'RollOption.preserveEffect': g3(p(true, 'effect.ends', 'G2', 'An option of the effect that names the effect becomes the unlessOption of its damage.dealt end (carried from G2d to G3a); the option keeps its own cost.')),
  'RollOption.condition': kid(p(true, 'rule.condition + expr:actor', 'A2'), 'SheetCondition'),
  'RollOption.secondaryWeaponDie': d2(p(true, 'step:rollModifier + expr:weaponDie', 'D', 'Adds one die of the active Secondary weapon (first damage die, via weaponDie("secondary")) and is offered only while that weapon has a die; it replaces every other dice field in v1, so those reject beside it.')),
  'RollOption.diceResource': i4(p(true, 'step:rollModifier + step:spend + expr:resource', 'I', 'Delivered by I4b: `rollModifier.diceResource` names the pool. The roll owner writes v1\'s "Dice resource" note on the contribution, the host keeps it on the breakdown entry (`RollDetail.notes`), and rules of any source read the dice as `event.roll.dice[].resource`; v1\'s readers (the chat card\'s rollContext and the host\'s WarriorAutomation) find the same note. An option without dice marks nothing in v1, so diceResource without dice rejects. The Slayer entries stay v1 for ResourceDef.sessionHope, hopeReward and partyDowntime.')),
  'RollOption.matchingDice': g2(p(true, 'step:outgoingDamage', 'G2', 'Delivered by G2d: the setting `matchingDice` of the option’s outgoingDamage step. v1 sends `damageRules.matchingDice` with the weapon damage request and the host doubles the matching dice when it rolls (it never edits a posted damage roll), so v2 carries the same flag on that request exactly as it does for `combo`, and blocks the roll on a host without Sacred Resonance. Offered on weapon damage rolls only.')),
  'RollOption.effectValue': d2(p(true, 'step:rollModifier + expr:state', 'D', 'Reads the effect-owned counter state as the option value (0 without a counter); inert and rejected outside effect-provided options.')),
  'RollOption.rerollBelowProficiency': i4(p(true, 'step:outgoingDamage + expr:actor', 'I', 'Delivered by I4b: `outgoingDamage.rerollBelow` with the value actor.stats.proficiency, evaluated when the option is staged (v1 reads the derived Proficiency at the send). Beside rerollBelow it rejects (v1 uses Proficiency and ignores rerollBelow). Deadly Raptor on the Druid card converts with the card\'s Beastform categories (J1); the card stays v1 for other owners\' fields.')),
  'RollOption.exclusive': d2(p(true, 'rule.presentation.selectionGroup', 'A2')),
  'RollOption.combo': d2(p(true, 'step:outgoingDamage', 'D', 'A weapon damage roll carries the Combo die (damageRules.comboDie) and needs a host that rolls Combo Strike; only one Combo cost may be chosen across v1 and v2 options. F retains the Brawler handler itself.')),
  'RollOption.proficiency': d2(p(true, 'step:outgoingDamage', 'D', 'A damage roll adds the Proficiency dice; any other roll (an attack) carries the sum as the proficiency:N tag that the attack chat card hands to the damage dialog.')),
  'RollOption.roll': p(true, 'trigger:roll', 'A2'),
  'RollOption.value': p(true, 'step:rollModifier', 'A2'),
  'RollOption.dice': p(true, 'step:rollModifier', 'A2'),
  'RollOption.diceByLevel': p(true, 'step:rollModifier + expr:actor', 'A2'),
  'RollOption.diceByFeature': d2(p(true, 'step:rollModifier + expr:hasFeature', 'A2')),
  'RollOption.diceConditions': d2(kid(p(true, 'step:rollModifier + rule.condition', 'A2'),
    'SheetCondition', 'array', undefined, ['dice', 'dieSize'])),
  'RollOption.excludeRolls': p(true, 'rule.condition + expr:event', 'A2'),
  'RollOption.multiplier': d2(p(true, 'step:outgoingDamage', 'D', 'A damage roll doubles its total and every contribution, and a host without roll multipliers blocks the roll; v1 ignores it on other rolls but still blocks them.')),
  'RollOption.description': p(true, 'rule.description', 'A2'),
  'RollOption.uses': p(true, 'step:use + resource.reset', 'A2'),
  'RollOption.consumeItem': p(true, 'step:consumeItem', 'A2'),
  'RollOption.effect': kid(g2(p(true, 'step:applyEffect + rule.condition + expr:hasEffect', 'G2', 'Delivered by G2d as two rules with disjoint conditions: the option (while the effect is absent: its costs, uses and item, then `applyEffect`) and its active variant (while the effect is present: ticked by default, contribution steps only, "active - no cost"), as v1 skips the blocker, cost, steps and effect for an active selection. The effect commits with the roll’s other options in one batch. v1 matches the effect by name, v2 by `hasEffect` (key or name). Rejected beside quantity, input, table, check, selectAmount, resourceRoll, hopeDice, actionRoll, sendRoll, timing, damage, report, uses, usesSource and costConditions, which v1 would apply differently to the first selection and to an active one.')), 'EffectDef'),
  'RollOption.weapon': p(true, 'rule.condition + expr:equipped', 'A2'),
  'RollOption.defaultOn': p(true, 'trigger:roll', 'A2'),
  'RollOption.advantage': p(true, 'step:dualityDice', 'A2'),
  'RollOption.ignoreDisadvantage': p(true, 'step:dualityDice', 'A2'),
  'RollOption.requiresEffect': p(true, 'rule.condition + expr:hasEffect', 'A2'),
  'RollOption.hopeDie': p(true, 'step:dualityDice', 'A2'),
  'RollOption.extraHopeDie': g2(p(true, 'trigger:roll + step:dualityDice + step:branch + step:change', 'G2', 'Delivered by G2e. v1\'s host (for a hostOwned option only) rolls an extra Hope die when it posts the roll, keeps the higher and sets the dismiss pool to 0 once the resource is empty. v2: an automatic after-roll rule <rule>-extra-hope-die on the option\'s tag (optionTag) with dualityDice extraDie (die hope, rolled by the host in PostedRollEdits.extraDualityDie, which v1 now shares) and the dismiss branch. Accepted difference: the die is rolled right after the roll is posted, in a second message update, not within the roll.')),
  'RollOption.fearDie': p(true, 'step:dualityDice', 'A2'),
  'RollOption.input': d2(p(true, 'step:requestAmount', 'A2', 'Inline numeric input uses its configured default or the valid preceding attack Fear face without editing that posted attack. Same-source passive stat modifiers reject; active v2 passive stat modifiers on other sources block the roll until sheet totals include them.')),
  'RollOption.quantity': d2(p(true, 'step:requestAmount + expr:results', 'A2')),
  'RollOption.required': p(true, 'trigger:roll', 'A2'),
  'RollOption.damageDie': d2(p(true, 'step:outgoingDamage', 'D', 'An attack carries the largest die as the damageDie:N tag that the attack chat card hands to the damage dialog; v1 ignores it on a damage roll.')),
  'RollOption.weaponName': p(true, 'rule.condition + expr:event', 'A2', 'Exact match on event.roll.weaponName when event.roll.ownWeapon is true.'),

  // ---- RollTrigger (extends ActionDef) --------------------------------------------------------------------------
  'RollTrigger.damageSource': p(true, 'rule.condition + expr:event', 'A2', 'Exact match on event.roll.damageSource for damage rolls.'),
  'RollTrigger.rerollAnyDie': i4(p(true, 'step:selectDice + step:forEach + step:branch + step:dualityDice + step:editDice', 'I', 'Delivered by I4b with damageDice "reroll": `selectDice` of exactly one die of any roll (no filter), then a picked Hope or Fear die is rerolled by `dualityDice reroll` and any other die by an `editDice` with `anyPool` (Combo Strike and subtracted dice included, as v1\'s luck charm). The host keeps the new face either way and recomputes the outcome. v1\'s host reports a rerolled Hope or Fear die as "Rerolled die N"; v2 uses the Duality reroll line. Rejected without damageDice "reroll".')),
  'RollTrigger.spellDomain': p(true, 'rule.condition + expr:event', 'A2', 'Exact match on event.roll.spellDomain, the domain of the active card that made the roll.'),
  'RollTrigger.weaponDamage': g2(p(true, 'rule.condition + expr:event', 'G2', 'Offered on a weapon damage roll: event.roll.kind is damage, event.roll.weapon is set and the tags have no spelldamage. v1 reads the message\'s weapon name; v2 reads the reconstructed weapon (active and companion weapons, or the sent request), so a weapon unequipped before the click no longer matches.')),
  'RollTrigger.containsDie': g2(p(true, 'rule.condition + expr:event', 'G2', 'contains(event.roll.faces, N): every posted face in order, kept and dropped, as v1 tests the message\'s rolls.')),
  'RollTrigger.deathrunResult': h1(p(true, 'trigger:roll + expr:optionTag + step:removeEffect', 'H', 'Delivered by H1: a source\'s trigger on a Deathrun result (with endEffect naming its deathrun effect) moves into that effect as an after-roll rule on rolls carrying the run\'s option tag, as F3 moves advanceEffect triggers.')),
  'RollTrigger.damageDiceBelow': i4(p(true, 'step:selectDice + step:editDice', 'I', 'Delivered by I4b with damageDice: the `selectDice` filter gains die.face > 0 && die.face < N (Not Good Enough), and the trigger is left off the chat card while no die qualifies, as v1 hides it. Rejected without damageDice (v1 ignores it) and beside rerollAnyDie.')),
  'RollTrigger.halfProficiencyDamage': g2(p(true, 'step:requestDamage', 'G2', 'Delivered by G2c: `requestDamage {weapon: event, halfProficiency: true}` before the spends opens the damage dialog of the failed attack\'s equipped weapon at half Proficiency (rounded up), sends it as the weapon\'s damage roll and pays the trigger afterwards, with the roll\'s claim and no report. v1\'s host validated and rolled it as "Glancing Blow - <weapon> damage" with the line "Marked 1 Stress. ... half Proficiency rounded up (N)." and a link to the attack; v2 posts the ordinary weapon damage roll (client-rolled under the roll trust boundary) to the attack\'s recipient, as v1 does, but without that line.')),
  'RollTrigger.rerollDualityDie': g2(p(true, 'step:dualityDice', 'G2', 'After-roll dualityDice reroll of the Hope or Fear die; the host rolls the new face and applies it to the posted roll. A roll without Duality dice shows the row disabled with v1\'s host message.')),
  'RollTrigger.criticalOnly': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.exclusiveRollGroup': g2(p(true, 'trigger:roll', 'G2', 'Claim group of the source (G2b): once one rule of the group is applied to a roll, no rule of the group applies to it again. The host records and checks the claim on the roll (featureUses), like v1.')),
  'RollTrigger.successIfKnown': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.banishDifficulty': n2(p(true, 'step:require + step:roll + step:forEach + step:setState + step:report', 'A2', 'Rolls Spellcast-total d20s and stores the highest in the optional state banishDifficulty of the same card, reporting "Banish difficulty: N." v1 ran it on the host from the chat button and showed its error on click; v2 runs it as a self after-roll trigger (client-staged roll, the G1 roll trust boundary) and disables the button with the same message.')),
  'RollTrigger.spendHopeAmount': g2(p(true, 'step:requestAmount + step:spend + step:report', 'G2', 'requestAmount "Hope to spend" (1 to the current Hope, button "Spend Hope") before the spends, then a Hope spend and v1\'s host line "Spent N Hope.". v1 opens its dialog at zero Hope with no valid amount; v2 shows the button disabled with "Not enough hope", and v1\'s dialog note is not shown.')),
  'RollTrigger.automatic': p(true, 'trigger:roll', 'A2'),
  'RollTrigger.failedOnly': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.rerollResourceDice': i4(p(true, 'step:editDice + expr:event', 'I', 'Delivered by I4b: on an attack or damage roll (condition), an `editDice` reroll of event.roll where die.resource is the pool and die.face == 1, which the host applies; the trigger is left off the chat card while no die matches, as v1 hides it. The source use is consumed as v1\'s host does. v1\'s host also refused pool dice that are not d6s and reported "Rerolled Slayer Die: 1 -> N."; v2 rerolls the matching dice whatever their size and uses the generic edit lines.')),
  'RollTrigger.primaryWeapon': p(true, 'trigger:roll', 'A2'),
  'RollTrigger.repeatable': g2(p(true, 'trigger:roll', 'G2', 'The rule takes no per-roll claim (G2b), so it can be applied to the same roll again, as v1 records no featureUses entry for it.')),
  'RollTrigger.magicAction': p(true, 'rule.condition + expr:event + expr:contains', 'A2', 'A spellcast roll, or an attack roll whose event.roll.magic is true.'),
  'RollTrigger.damageDice': i4(p(true, 'step:require + step:selectDice + step:editDice', 'I', 'Delivered by I4b: a leading `require` of a damage roll (v1\'s host: "Select dice from a damage roll."), a `selectDice` dice picker before the spends (the damage dice that are not Combo Strike or subtracted dice, each shown as dN with its face, discarded ones marked, v1\'s dialog text as prompt; any number to reroll, exactly one to double), then an `editDice` of the picked dice (`contains(results.dice, die.index)`) after the spends, which the host applies to the posted roll after its stale-roll check. The pick runs on the sheet after the roll is visible, never before it. v1\'s host words the lines "Rerolled damage die N" and "Damage total"; v2 uses the generic "Rerolled die N" and "Roll total". Rejected beside choices and rerollResourceDice. Volatile Magic (the Sorcerer card) stays v1 for channelRawPower (J).')),
  'RollTrigger.disadvantage': g2(p(true, 'step:dualityDice', 'G2', 'withDisadvantage on the dualityDice repeat of reroll: duality; rejected without it.')),
  'RollTrigger.choices': kid(g2(p(true, 'step:choose + step:branch', 'G2', 'A choose step titled with the trigger label before the spends, then one branch per benefit whose addDice and steps replace the trigger\'s, as v1\'s host does. v1 renames the report title and the added dice entry "label: benefit"; v2 keeps the rule label.')), 'Step', 'array', '[].steps'),
  'RollTrigger.dualityDieBonus': g2(p(true, 'step:dualityDice', 'G2', 'After-roll dualityDice bonus, applied by the host to the posted roll. v1\'s once-per-effect claim beside endEffect belongs to G2b\'s claims.')),
  'RollTrigger.advanceEffect': p(true, 'step:state + step:setState + step:removeEffect', 'F', 'Delivered by F3: the trigger becomes a roll trigger of the effect it names, which owns the number state counter.'),
  'RollTrigger.swapDuality': g2(p(true, 'step:dualityDice', 'G2', 'After-roll dualityDice swap, applied by the host; offered only on a Duality roll with different Hope and Fear dice.')),
  'RollTrigger.addDice': p(true, 'step:rollModifier', 'A2'),
  'RollTrigger.on': p(true, 'trigger:roll', 'A2', 'Roll-option selectors option:<card or item key>[:roll:<id>]:<id> keep their tag exactly as source:option:... (task N2).'),
  'RollTrigger.excludeRolls': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.when': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.difficulty': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.die': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.matchResource': p(true, 'rule.condition + expr:resource', 'A2'),
  'RollTrigger.reroll': g2(p(true, 'step:dualityDice', 'G2', 'dualityDice repeat: after the commit the roller\'s client posts the roll again (die duality) or a new Hope die (die hope), as v1 does. reroll fear (v1 repeats the whole roll) rejects; with hostRollAction (G2c) it is the host\'s in-place reroll of both Duality dice.')),
  'RollTrigger.advantage': g2(p(true, 'step:dualityDice', 'G2', 'withAdvantage on the dualityDice repeat of reroll: duality; rejected without it.')),
  'RollTrigger.requiresEffect': p(true, 'rule.condition + expr:hasEffect', 'A2'),
  'RollTrigger.endEffect': g2(p(true, 'step:removeEffect', 'G2', 'removeEffect of the effect name (a v1 effect\'s key) after the posted-roll changes and before the steps, as v1\'s host removes every effect of that name; DM-managed effects stay. Beside dualityDieBonus it is also v1\'s once-per-effect claim: an actor-wide claim group named after the effect.')),
  'RollTrigger.description': p(true, 'rule.description', 'A2'),
  'RollTrigger.audience': p(true, 'trigger:roll', 'A2'),
  'RollTrigger.outcome': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.weapon': p(true, 'rule.condition + expr:event', 'A2', 'Exact match on event.roll.weaponName.'),
  'RollTrigger.weaponAttack': p(true, 'rule.condition + expr:event', 'A2'),
  'RollTrigger.anyWeapon': p(true, 'trigger:roll', 'A2'),
  'RollTrigger.tokenGain': g2(p(true, 'step:requestAmount + step:change + step:report', 'G2', 'requestAmount "HP marked by the target" (1 to max), then the pool set to min(max, pool + amount) (a pool above max is lowered, as v1\'s host does) and v1\'s host line "Gained N <pool> (total/max).", where v1 always writes "Feed tokens" and v2 the label the entry declares for the pool (Vampire: "Feed tokens").')),
  'RollTrigger.rollSection': p(true, 'trigger:roll', 'A2'),

  // ---- Automation -----------------------------------------------------------------------------------------------
  'Automation.tokenLight': g3(p(true, 'step:tokenLight', 'G3', 'Passive tokenLight {preset: "torch"} step; the host lights the actor tokens while the weapon is equipped (ActorEquipmentLights).')),
  'Automation.tokenLightSettings': g3(p(true, 'step:tokenLight', 'G3', 'The settings are fields of the same tokenLight step (rangeTiles, color, brightness, flicker, flickerSpeed, castsShadows, revealMode).')),
  'Automation.helpAllyEvasion': k1(p(true, 'step:helpEvasion', 'K', 'Delivered by K1. A host-read marker helpEvasion {amount, counter: "source"} on armor (v1 reads it only on the active armor), which must have uses {max: 1, per: scene}. The first help with a Hope cost the character gives while the counter has a use left spends that use and gives both characters +amount Evasion until the end of the scene (v2 effects named Helper). The armor\'s own help action defers its source use (use deferred), which the host spends when it gives the Evasion, as v1 marks the armor use then.')),
  'Automation.helpAllyExperience': k1(p(true, 'step:helpExperiences', 'K', 'Delivered by K1. A host-read marker helpExperiences on a domain card (v1 reads it on loadout cards only): help the character gives also offers the ally each of the helper\'s Experiences for 1 Hope. Difference from v1: the Experiences are an inline choice on the help option row instead of separate exclusive rows, and the chosen one is labelled like the help option in the breakdown.')),
  'Automation.helpAllyDie': k1(p(true, 'step:helpDie + rule.condition', 'K', 'Delivered by K1. A passive helpDie {die} whose rule condition is actor.tracks.hp.marked >= markedHp; help the character gives uses the largest die of its active sources\' declarations and the help action\'s own (the host and the Help an Ally dialog read both v1 and v2 sources).')),
  'Automation.texts': p(true, 'automation.texts', 'A2'),
  'Automation.attach': kid(p(true, 'step:attach', 'A2'), 'AttachmentDef'),
  'Automation.hideSpellcast': d2(p(true, 'automation.presentation.hideProseControls', 'A2')),
  'Automation.spellcastSuccessSteps': kid(g2(p(true, 'trigger:roll + rule.condition + rule.steps', 'G2', 'Delivered by G2c: an automatic after-roll rule of the domain card on its own Spellcast action roll (not a reaction) that succeeds against the card\'s spellcastDifficulty or is critical, running the steps with host effect stacking and no report, as v1\'s host applied them silently when the roll was posted. v2 runs it on the roller\'s sheet right after the post and commits it as the roll\'s batch; v1\'s host also wrote the card\'s difficulty onto the roll message (v2 sends the card\'s prose difficulty with the roll, presentation.spellcastDifficulty). A card without a whole spellcastDifficulty (v1\'s host refuses the roll) and nested or non-card sources reject.')),
    'Step', 'array'),
  'Automation.unarmoredBase': l2c(p(true, 'step:unarmoredBase', 'L', 'Delivered by L2c: the code-owned declaration unarmoredBase {score, trait, thresholdsByTier} directly in an unconditional passive rule of a domain card, read by the stat derivation (browser derivedStat, host BrowserStatRules) from the first active loadout card that declares one, as v1. Only from domain cards (v1-ambiguous otherwise).')),
  'Automation.conditionalDamageRewards': l2c(p(true, 'trigger:event + event:damage.after + step:change + step:report', 'L', 'Delivered by L2c: each reward becomes an automatic damage.after rule damage-reward-<n> of the domain card (damage.after rules run only from domain cards): condition event.damage.markedHp >= max(1, minHp), loadoutCount for loadoutDomain and event.damage.armorMarked == 0 for noArmorMarked; steps change gain hope / change clear armor (Overflowing included, as every v1 Armor clear) with v1\'s report lines. The damage dialog applies them after the costs, in card order (applyV2DamageRules); the host\'s incoming-damage path reads them through MitigationRules.damageReward and refuses other steps.')),
  'Automation.banishDifficulty': n2(p(true, 'step:state + automation.presentation.stateFields', 'A2', 'The optional (clearable) number state banishDifficulty, edited as the "Banish difficulty" field of the card; the saved card field migrates into it (task B).')),
  'Automation.spellcastDifficulty': d2(p(true, 'automation.presentation.spellcastDifficulty', 'A2', 'Delivered generically by D2 (no longer deferred to G): supplies the outgoing prose Spellcast roll difficulty before sending, including nested spells; does not edit a posted roll.')),
  'Automation.automaticRestUse': p(false, 'trigger:event + event:rest.started + step:use', 'L2'),
  'Automation.automaticRestUseOnAttempt': p(false, 'trigger:event + event:rest.started + step:use', 'L2'),
  'Automation.conditionalRollTriggers': kid(p(true, 'rule.condition', 'A2'), 'RollTrigger', 'array'),
  'Automation.conditionalModifiers': kid(p(true, 'rule.condition', 'A2'), 'Modifier', 'array'),
  'Automation.conditionalRollOptions': kid(p(true, 'rule.condition', 'A2'), 'RollOption', 'array'),
  'Automation.conditionalActions': kid(p(true, 'rule.condition', 'A2'), 'ActionDef', 'array'),
  'Automation.conditionalMitigation': kid(l1(p(true, DAMAGE_BEFORE, 'L', 'Delivered by L1 (an L2c container row taken early, so the converted options reach the catalogs): v1 lists it after mitigation in one list, so its options become damage.before rules after those of mitigation. An attachment\'s mitigation stays rejected.')), 'MitigationOption', 'array'),
  'Automation.experienceRefund': d2(p(true, 'step:experienceRefund', 'A2', 'The first active feature or heritage refund rolls on Experience use and reports whether its selected resource was spent. Same-source passive stat modifiers reject; active v2 passive stat modifiers on other sources block the roll until sheet totals include them.')),
  'Automation.lunarPhases': kid(h(false, LINKED, 'K', 'Witch lunar roll faces to effects; may reduce to step:table + step:applyEffect. Converts with witchAction lunarRoll/lunarAdvance; its only entry (witch-moon-mastery) is held by the face-1 effect\'s mitigation (EffectDef.mitigation, task L2c).'), 'EffectDef', 'object', '[].effect'),
  'Automation.ignoreWeaponBurden': c(false, 'core:weapon-burden', 'L2', 'Core equipment rule toggle.'),
  'Automation.partyDowntime': h(false, PARTY, 'K', 'Blocked on RD1 (the v2 rest/downtime dialog, not merged). The only entry (Martial Preparation, Slayer mastery) is a `downtime` action that the party shares: the host (WarriorAutomation.synchronizeDowntime) gives every other party sheet a "partyDowntimeGrant" effect carrying a copy of the action, so each member can take it in their own rest dialog. A v2 action with that timing is hidden from the sheet and HOLD_BACK_RULES holds every non-`action` timing until RD1 lists v2 downtime actions in the rest dialog. Plan: after RD1, the feature declares its action `downtime` and the grant becomes a host-applied `Effect.linked` {to: party} (K2 LinkedGrants) whose effect carries the same rest-dialog action (RD1 reads downtime actions from active v2 effects as well as sources); synchronizeDowntime and the partyDowntimeGrant effect field then retire with v1 in task M. Slayer mastery (I4b) stays held until then.'),
  'Automation.classResourceOnly': d2(p(true, 'automation.presentation.resourceLayout', 'D', 'resourceLayout card keeps resources in the sheet header and on the compact source card but out of the action row; actions are never hidden.')),
  'Automation.entity': kid(j0(p(true, SUMMON, 'J', 'Delivered by J0: an entityPool declaration counting the named Entities in the circle resource (a write binding of the character pool, which v1 summons set), and the entity steps as an entities.summoned event rule of the source, run once per summon that adds to the circle (v1 runs them once per circle). Summons stay counted pools, so every reader of a circle (costs, requiresResource, @circle values) keeps v1\'s meaning; individual entity records (createEntity) remain for J1-J5.')), 'Step', 'array', 'steps'),
  'Automation.elementChoice': i3(p(true, 'step:state + automation.presentation.stateFields', 'I', 'Task I3 (Sorcerer Elementalist, not Druid): the optional enum state element (the reserved legacy slot of the sheet\'s element field, which seeds it) and a set-once "Element" choice field on the source row (presentation.stateFields once). The creation wizard and its validation read the choices from the state declaration (stateChoices), as they read v1 elementChoice. Class and subclass features only; each element is an ID.')),
  'Automation.dicePool': p(false, 'step:roll + step:setState', 'L', 'Persisted pool of rolled dice (Prayer Dice). Open after L2c (named blockers): the only user, the Seraph class entry, is blocked by these fields alone since K7 released its ActionDef.target. Next step: two reusable extensions: an effect whose key and name are templated from its bindings (one effect per kept die, "Prayer Dice <n> (<value>)"), and a step that ends the running effect instance itself (removeEffect removes every effect of a key); and the sheet\'s pool controls (spend a die for Hope, remove a die) as generic effect actions. Reassigned from N to L2c (N2 review).'),
  'Automation.hopeReward': i8(p(true, 'trigger:roll + step:rollReward + step:changeFear + step:change', 'I', `Delivered by I8: v1's second button on the roll card ("Gain a Favor instead of Hope", "Remove 1 Fear instead", "Gain a Slayer Die instead of Hope"), which grants the reward and marks the roll's one claim used. \`rollReward {instead: true}\` (a top-level step of an optional after-roll rule of the roller, audience self, not repeatable, with at least one other step, \`isInsteadRewardRule\`) marks the rule as an alternative claim; the other steps are the reward. The roll card offers it in the result section beside the claim button while the claim is open (a Hope or critical duality roll that is not a reaction and not claimed yet), and running it commits the rule's changes with the batch's \`rollReward {instead}\` operation, which the host (AutomationBatch) applies as a posted-roll change under the standard claim's checks (the roller's own duality roll with Hope, not critical, not a reaction, not claimed yet) and records as \`rewardClaimed\`, in the same transaction; a later standard claim or alternative is refused. The converter (v1 \`hopeReward {removeFear | favor | resource: "slayer-dice", amount, roll}\`) writes the rule with v1's gates as its condition (not critical, and for Favor and Fear a met known difficulty), a \`require\` for the pool's room (Slayer) or the GM's Fear, and v1's report lines; v1 reads only the \`slayer-dice\` and \`favor\` pools, so other pools reject. The v1 \`/api/roll-reward\` reward values stay for v1 sources until task M. Seraph Winged Sentinel converts and is released; the Warlock class entry converts but stays held by the rest/downtime hold-back rule (L2b), and the Slayer foundation by \`ResourceDef.session\` (L2) and \`ResourceDef.sessionHope\`.`)),
  'Automation.companion': kid(j2(p(true, COMPANION_STEP, 'J', COMPANION_NOTE)), 'CompanionRules'),
  'Automation.companionTraining': j2(p(true, 'step:companionTraining', 'J', 'Delivered by J2: a companionTraining declaration of the extra picks (0 converts to nothing, as v1 adds nothing).')),
  'Automation.effectCounters': d2(p(true, 'automation.presentation.effectCounters', 'D', 'Read-only "value / dMax" or "Inactive" of the first active effect with that name, on the source row and (unless cardOnly) the sheet header.')),
  'Automation.beastforms': kid(j1(p(true, 'step:form', 'J', 'Task J1: one form declaration of the beastform family per category (class and transformation features only). v1 ends a form holding a feature named Fragile on Major or greater damage (druid.ts); that feature\'s `ends` carry it.')), 'BeastformDef', 'array'),
  'Automation.beastformFree': j1(p(true, 'step:formWaiver', 'J', 'Task J1: formWaiver {group: beastform, forms} of an active inventory item (v1 freeBeastformItem reads items with quantity); v1 freeBeastformItem also reads a v2 item\'s formWaiver on a mixed sheet, and the runtime a v1 item\'s beastformFree (legacyFormWaivers).')),
  'Automation.channelBenefit': kid(i7(p(true, 'trigger:watch + step:applyEffect + effect.while + expr:hasEffectTag', 'I', 'Task I7: Druid channel benefits. A benefit of element <E> (Elemental Dominion) is a host-applied watch rule (G3h) entering on hasEffectTag("channel:<E>") that applies the effect (replaceKey, as v1 addEffect) with while hasEffectTag("channel:<E>") in place of v1\'s overridden requiresEffect. An aura benefit (element "aura") enters on hasEffectTag("aura") && hasEffectTag("channel:<A>") and applies its effect in group aura; v1 names its element only in the feature name, so it needs channelBenefit.auraElement: <A> (the catalog names it for the four Elemental Aura features; without it the converter rejects it, v1-aura-element). Class, heritage and transformation features only. Its entries are also held by grantsFeatures (K4) and the Earth Dominion mitigation (L).')), 'EffectDef', 'object', 'effect'),
  'Automation.unarmedWeapon': f2(p(true, 'step:generatedWeapon + step:state', 'F', 'Task F4: a generatedWeapon step (the active weapon while no other weapon is active) whose trait is the source state unarmedTrait (seeded from the legacy brawlerTrait; default the highest trait) and whose own modify step is v1\'s hard-coded +1 Evasion while it is active.')),
  'Automation.stances': f2(kid(p(true, 'step:state + step:setMode', 'F', `Declares the known stances as state.knownStances (string array, seeded from the legacy knownStances list); the stances themselves are the choices and setMode effects of the source's shiftStance actions. A shiftStance action of a source without stances rejects (v1-reference).`), 'EffectDef', 'object', '[].effect')),
  'Automation.criticalMelee': f2(p(true, 'step:rollReward + step:outgoingDamage', 'F', 'Task F4: a roll reward bonus rule (rollReward, folded into the roll\'s one reward claim) on a critical Melee attack, and a hidden automatic damage rule whose outgoingDamage Proficiency is critical-only.')),
  'Automation.grantsFeatures': k(p(true, 'automation.presentation.grantsFeatures', 'K', 'Task K4: names of the other features of the same source this feature grants (presentation only: the browser hydrates each from the catalog onto a character that holds this feature and refreshes its stored text, persist.ts). No handler: it is catalog presentation read by feature-groups.ts for a v1 or v2 feature alike. Class, subclass and heritage features only; a duplicate name is rejected. Entries that also carry other blocked fields stay held by those (Stance Fighter and the Earth Dominion mitigation, task L).')),
  'Automation.groupGrantedFeatures': k(p(true, 'automation.presentation.groupGrantedFeatures', 'K', 'Task K4: nests the unambiguously matched granted features under this feature on the sheet, the quick-access list, the compendium and the creation wizard (feature-groups.ts reads the v1 flag or the v2 presentation flag). A false v1 value reads as absent.')),
  'Automation.usesOverrides': g3(p(true, 'step:counterMax', 'G3', 'Task G3h: each entry is a passive counterMax of the named source\x27s `source` counter (v1 uses). The runtime, v1 usesMax and the host\x27s effectiveFeatureUses (through PassiveStatFold.counterOverride) read it, and the runtime also reads v1 usesOverrides for a v2 source, so mixed v1/v2 sheets keep the override.')),
  'Automation.actionBenefits': kid(g3(p(true, 'trigger:claim', 'G3', 'Map from action key to chat benefits (map keys are walked as *). Delivered by G3b2: each benefit becomes a claim rule with trigger.invitedBy set to the key (a source tag such as feat:Rally); the host offers it on the reports of that source of the same character, read from the character\'s class features as v1 does. Only on class features.')), 'ChatBenefit', 'map'),
  'Automation.deathMove': p(false, 'step:deathMove', 'L2', 'Death-state resolution stays code-owned (core:death-resolution).'),
  'Automation.restReroll': p(false, 'trigger:event + event:rest.move + step:rollOutcome', 'L2', 'Reroll a downtime die and keep the higher result.'),
  'Automation.rest': kid(kid(p(false, 'step:restConfig + trigger:event + event:rest.started + event:rest.move + event:rest.completed', 'L2', REST_PASSIVE_NOTE), 'RestBenefit', 'array', 'passives'), 'RestMoveModifier', 'array', 'modifiers'),
  'Automation.rollTriggers': kid(p(true, 'trigger:roll', 'A2'), 'RollTrigger', 'array'),
  'Automation.modifiers': kid(p(true, 'step:modify', 'A2'), 'Modifier', 'array'),
  'Automation.uses': p(true, 'step:use + resource.reset', 'A2'),
  'Automation.actions': kid(p(true, 'trigger:action', 'A2'), 'ActionDef', 'array'),
  'Automation.resources': kid(p(true, 'step:resource', 'A2'), 'ResourceDef', 'array'),
  'Automation.creation': c(false, 'core:sheet-creation', 'L2', 'Creation defaults for HP, Stress, Evasion, cards and domains.'),
  'Automation.rollOptions': kid(p(true, 'trigger:roll', 'A2'), 'RollOption', 'array'),
  'Automation.damage': p(true, 'step:damageRules', 'A2', 'Inline {extraDice,dropLowest,maximumOnes,proficiencyOnly,onesAs,onesBonus,explode,label}.'),
  'Automation.mitigation': kid(l1(p(true, DAMAGE_BEFORE, 'L', 'Delivered by L1 (an L2c container row taken early, so the converted options reach the catalogs): one damage.before rule mitigation-<id> per option, in v1\'s order. An attachment\'s mitigation stays rejected (v1 merges it into the gear).')), 'MitigationOption', 'array'),
  'Automation.alternateProfiles': kid(p(true, 'step:weaponProfile', 'A2'), 'WeaponProfile', 'array'),
  'Automation.damageTypeChoice': p(true, 'step:damageRules', 'A2', 'damageRules typeChoice.'),
  'Automation.requirement': p(true, 'step:weaponRestriction', 'A2'),
  'Automation.reloading': p(true, 'step:reloading', 'A2'),
  'Automation.overflowHope': h(false, 'handler:resource-overflow', 'K', 'Armor clear that exceeds the marked slots gains Hope. K5 blocker: needs an armor-clear event carrying the requested and cleared counts, emitted by every armor clear path (see AUTOMATION_V2_SCHEMA.md K5).'),
  'Automation.equipEffect': kid(g3(p(true, 'trigger:watch + step:applyEffect + step:removeEffect + expr:equipped', 'G3', 'Task G3h: two host-applied watch rules on equipped("armor", source.id): enter applies the effect unless hasEffect(<name>), exit removes the effect of that key the armor applied (removeEffect fromSource). The host runs them from HostEffectLifecycle.afterChange on every normalized sheet change, as v1 ArmorFeatureRules.normalize.')), 'EffectDef'),
  'Automation.armorFullEffect': kid(k5(p(true, 'trigger:watch + step:applyEffect + step:removeEffect + expr:equipped + expr:actor', 'K', 'Task K5: host-applied watch rules (G3h producer) on equipped("armor", source.id) and the Armor track: enter (the track becomes full) applies the effect unless hasEffect(<name>); exit (the armor stops being equipped) removes the one the armor applied.')), 'EffectDef'),
  'Automation.armorHalfEffect': kid(k5(p(true, 'trigger:watch + step:applyEffect + step:removeEffect + expr:equipped + expr:actor', 'K', 'Task K5: host-applied watch rules (G3h producer) on equipped("armor", source.id) and the Armor track: enter (at least half the Armor Slots marked) applies the effect, exit removes the one the armor applied.')), 'EffectDef'),
  'Automation.armorFullHeldEffect': kid(k5(p(true, 'trigger:watch + step:applyEffect + step:removeEffect + expr:equipped + expr:actor', 'K', 'Task K5: host-applied watch rules (G3h producer) on equipped("armor", source.id) and the Armor track: enter (every Armor Slot marked) applies the effect, exit (a slot is cleared or the armor is unequipped) removes the one the armor applied.')), 'EffectDef'),
  'Automation.zeroHopeClearArmor': h(false, REACTIVE, 'K', 'Armor Slots cleared when Hope drops to 0. K5 blocker: the clear must run on the host for every Hope drop (v1 normalizes each stored sheet), but a host-applied watch rule admits only applyEffect/removeEffect; a browser-run rule would miss host-made Hope changes. Needs the host-literal change step extension (see AUTOMATION_V2_SCHEMA.md K5).'),

  // ---- AttachmentDef --------------------------------------------------------------------------------------------
  'AttachmentDef.to': p(true, 'step:attach', 'A2'),
  'AttachmentDef.requires': p(true, 'step:attach', 'A2'),
  'AttachmentDef.feature': p(true, 'step:attach', 'A2'),
  'AttachmentDef.automation': kid(p(true, 'step:attach', 'A2'), 'Automation'),
  'AttachmentDef.trait': p(true, 'step:attach', 'A2'),

  // ---- WeaponProfile --------------------------------------------------------------------------------------------
  'WeaponProfile.label': p(true, 'step:weaponProfile', 'A2'),
  'WeaponProfile.trait': p(true, 'step:weaponProfile', 'A2'),
  'WeaponProfile.range': p(true, 'step:weaponProfile', 'A2'),
  'WeaponProfile.damage': p(true, 'step:weaponProfile', 'A2'),
  'WeaponProfile.damageType': p(true, 'step:weaponProfile', 'A2'),

  // ---- BeastformDef ---------------------------------------------------------------------------------------------
  'BeastformDef.name': j1(p(true, 'step:form', 'J')),
  'BeastformDef.tier': j1(p(true, 'step:form', 'J')),
  'BeastformDef.examples': j1(p(true, 'step:form', 'J')),
  'BeastformDef.trait': j1(p(true, 'step:form', 'J')),
  'BeastformDef.bonus': j1(p(true, 'step:form', 'J')),
  'BeastformDef.evasion': j1(p(true, 'step:form', 'J')),
  'BeastformDef.damage': j1(p(true, 'step:form', 'J')),
  'BeastformDef.range': j1(p(true, 'step:form', 'J')),
  'BeastformDef.advantages': j1(p(true, 'step:form', 'J')),
  'BeastformDef.features': kid(j1(p(true, 'step:form + effect.features', 'J', 'Task J1: form features, each converted as its own source (FormFeature); the composed effect grants the chosen ones and keeps the damage rules of the first that has any (druid.ts copies one feature\'s damage).')), 'Automation', 'object', '[].automation'),
  'BeastformDef.evolved': j1(p(true, 'step:form', 'J')),
  'BeastformDef.hybrid': j1(p(true, 'step:form', 'J')),

  // ---- RestBenefit (extends ActionDef) --------------------------------------------------------------------------
  'RestBenefit.chooseAlly': p(false, 'trigger:event + event:rest.started + step:selectTargets', 'L2'),
  'RestBenefit.castBeforeRest': p(false, 'trigger:event + event:rest.started + step:call', 'L2', 'Names the host action to perform before the rest.'),
  'RestBenefit.defaultOn': p(false, 'trigger:event + event:rest.started', 'L2', 'Event trigger defaultOn.'),
  'RestBenefit.rest': p(false, 'trigger:event + event:rest.started + rule.condition', 'L2', 'Short, long or any rest.'),
  'RestBenefit.extraMoves': p(false, 'step:restConfig', 'L2'),
  'RestBenefit.reroll': p(false, 'trigger:event + event:rest.move + step:rollOutcome', 'L2'),
  'RestBenefit.consumeItem': p(false, 'trigger:event + event:rest.started + step:consumeItem', 'L2'),
  'RestBenefit.move': p(false, 'trigger:event + event:rest.move', 'L2'),
  'RestBenefit.bonus': p(false, 'trigger:event + event:rest.started + step:modify', 'L2'),
  'RestBenefit.condition': p(false, 'rule.condition + expr:track', 'L2', 'noRecovery, armorMarked or noArmorMarked.'),
  'RestBenefit.minHope': p(false, 'rule.condition + expr:actor', 'L2', 'Skipped with a report when Hope is lower.'),

  // ---- RestMoveModifier -----------------------------------------------------------------------------------------
  'RestMoveModifier.repairAllies': p(false, 'trigger:event + event:rest.move + step:selectTargets + step:change', 'L2', 'Clears marked Armor Slots on eligible allies.'),
  'RestMoveModifier.move': p(false, 'trigger:event + event:rest.move', 'L2'),
  'RestMoveModifier.rest': p(false, 'trigger:event + event:rest.move + rule.condition', 'L2'),
  'RestMoveModifier.target': p(false, 'trigger:event + event:rest.move + step:selectTargets', 'L2'),
  'RestMoveModifier.bonus': p(false, 'trigger:event + event:rest.move + step:modify', 'L2'),
  'RestMoveModifier.steps': kid(p(false, 'trigger:event + event:rest.move + rule.steps', 'L2'), 'Step', 'array'),
  'RestMoveModifier.note': p(false, 'rule.description', 'L2'),

  // ---- SheetCondition -------------------------------------------------------------------------------------------
  'SheetCondition.markedHp': p(true, 'rule.condition + expr:actor', 'A2'),
  'SheetCondition.feature': p(true, 'rule.condition + expr:hasFeature', 'A2'),
  'SheetCondition.unmarkedHp': p(true, 'rule.condition + expr:actor', 'A2'),
  'SheetCondition.stressFull': p(true, 'rule.condition + expr:track', 'A2'),

  // ---- MitigationWhen (damage.ts) -------------------------------------------------------------------------------
  'MitigationWhen.type': l1(p(true, 'step:require + expr:event', 'L', 'Delivered by L1: a require step on event.damage.type with v1\'s "Magic damage only"/"Physical damage only" blocker.')),
  'MitigationWhen.severity': l1(p(true, 'step:damageGate', 'L', 'Delivered by L1: damageGate severity (the incoming severity after damage reductions); the option takes no part in the damage reductions, as in v1.')),
  'MitigationWhen.armor': l1(p(true, 'step:damageGate', 'L', 'Delivered by L1: damageGate armorMarked.')),
  'MitigationWhen.lastArmor': l1(p(true, 'step:damageGate', 'L', 'Delivered by L1: damageGate lastArmor.')),
  'MitigationWhen.armorFull': l1(p(true, 'step:require + expr:actor', 'L', 'Delivered by L1: a require step on the Armor track with v1\'s blocker.')),
  'MitigationWhen.lastHp': l1(p(true, 'step:damageGate', 'L', 'Delivered by L1: damageGate lastHp.')),
  'MitigationWhen.hpUnmarkedMax': l1(p(true, 'step:require + expr:actor', 'L', 'Delivered by L1: a require step on the HP track with v1\'s blocker.')),
  'MitigationWhen.min': l1(p(true, 'step:require + expr:actor', 'L', 'Delivered by L1: a require step (value >= at) with v1\'s "Requirement not met".')),
  'MitigationWhen.markingHp': l1(p(true, 'step:damageGate', 'L', 'Delivered by L1: damageGate markingHp.')),
  'MitigationWhen.minMarkedHp': l1(p(true, 'step:damageGate', 'L', 'Delivered by L1: damageGate minMarkedHp with the amount (0 is no gate, as in v1).')),
  'MitigationWhen.avoidsAll': l1(p(true, 'step:damageGate', 'L', 'Delivered by L1: damageGate avoidsAll.')),

  // ---- MitigationRoll (damage.ts) -------------------------------------------------------------------------------
  'MitigationRoll.count': l2a(p(true, 'step:damageDice + expr:event', 'L', 'Delivered by L2a: damageDice dice.count; "hp" is event.damage.markedHp read with the HP the stage counts, "quantity" 1 (an option without quantity), "@hp" 0 (v1 reads no HP there), default 1.')),
  'MitigationRoll.sides': l2a(p(true, 'step:damageDice', 'L', 'Delivered by L2a: damageDice dice.sides (2 to 1000).')),
  'MitigationRoll.success': l2a(p(true, 'step:damageDice', 'L', 'Delivered by L2a: damageDice success; without it the dice total is a damage reduction, with it the hits scale severity, hp and saveArmor.')),
  'MitigationRoll.each': l2a(p(true, 'step:damageDice', 'L', 'Delivered by L2a: damageDice each (every hit counts); without success v1 ignores it.')),

  // ---- MitigationOption (damage.ts) -----------------------------------------------------------------------------
  'MitigationOption.texts': l1(p(true, 'rule.texts', 'L', 'Delivered by L1 (an L2b row taken early, since every option but a few has texts): the rule\'s texts, read by the damage dialog as v1 reads them (name, option, button).')),
  'MitigationOption.protectionZone': p(false, 'step:adjustDamage + step:createEntity', 'L', 'Open (L2b blocker, rejected with v1-unsupported): v1 advances the shared Zone of Protection value of every ally on the host (SplendorActions, K1\'s zone), and only host-generated effects carry it (no catalog source does). No damage declaration for a shared zone is defined; proposed: it converts with the zone entity handler of K1/L2c (an entity pool the host advances), not as a mitigation step of its own.'),
  'MitigationOption.destroyResourceOnMax': l2b(p(true, 'step:branch + step:change + step:report + expr:contains', 'L', 'Delivered by L2b: a branch on contains(results.dice.faces, <sides>) around change clear all on the pool and v1\'s line; the damageDice binds its dice with as. The pool must be one of the automation\'s own resources without a group (v1-unsupported otherwise). Without a roll v1 never fires, so nothing is emitted.')),
  'MitigationOption.reportRoll': l2b(p(true, 'step:damageDice', 'L', 'Delivered by L2b: damageDice post, after the damage the dialog posts the counted dice\'s total to the chat under the option\'s name. An option without a roll is rejected (v1 posts a total of 0).')),
  'MitigationOption.giveFear': l2b(p(true, 'step:changeFear', 'L', 'Delivered by L2b: changeFear gain with the whole amount, which the dialog declares and the host grants with the damage (MitigationRules.legacyOption reads it as giveFear); 0 is a no-op as in v1.')),
  'MitigationOption.clearStress': l2b(p(true, 'step:change + step:report + step:damageGate', 'L', 'Delivered by L2b: a damageGate marksHp (v1 drops the option when no HP is marked after replacements) and a change clear of the Stress track with v1\'s line; the dialog commits through the host, which reads the amount as clearStress.')),
  'MitigationOption.hiddenRoll': l2b(p(true, 'step:damageDice', 'L', 'Delivered by L2b: damageDice hidden (no faces in the dialog; the host rolls the dice itself). Only the shape the host hard-codes converts: Proficiency d6, success 6, with saveArmor 1 (v1-unsupported otherwise).')),
  'MitigationOption.gainTokens': l2b(p(true, 'step:branch + step:change + step:report', 'L', 'Delivered by L2b: a branch on event.damage.markedHp > 0 around change gain of the pool (amount, or markedHp x perHp) capped by its maximum as v1 capped it, with v1\'s line naming the source. The pool must be one of the automation\'s own resources without a group (v1-unsupported otherwise).')),
  'MitigationOption.endEffectIfNoHp': p(false, 'step:removeEffect + rule.condition', 'L', 'Open after L2c: its only user, Shield Aura, is held by ActionDef.target and exclusiveSource (K). v1 ends the effect only when this option is what keeps every HP unmarked, a counterfactual resolution without the option. Proposed: a damage.before consequence-scope value event.damage.markedHpWithout (the HP the damage would mark without this option) read by a branch around removeEffect.'),
  'MitigationOption.loadoutDomain': l2b(p(true, 'step:require + expr:loadoutCount', 'L', 'Delivered by L2b: the first require step, loadoutCount(domain) >= min with v1\'s blocker (the row stays listed and blocked, as in v1).')),
  'MitigationOption.preserveEffect': l2c(p(true, 'step:damageGate + effect.ends', 'L', 'Delivered by L2c: an option of the effect itself gets damageGate preserveOnHp (dropped with v1\'s "No HP will be marked; the effect is already maintained") and presentation.optionId; the effect\'s hp.marked end (endOnMarkedHp) names it in unlessOption, and applyDamage passes the applied options\' tags (option:effect:<instance id>:<option>) to the damage.after/hp.marked events. Another source\'s effect (v1-unsupported: a cross-source lifecycle binding) or an effect without endOnMarkedHp (v1-ambiguous) reject.')),
  'MitigationOption.preserveAfterIncomingDamage': l2c(p(true, 'step:damageGate + effect.ends', 'L', 'Delivered by L2c: as preserveEffect, with damageGate preserveOnDamage ("No damage is being taken; the effect is already maintained") on the endAfterIncomingDamage end (damage.after); Conjure Swarm.')),
  'MitigationOption.patronDice': l2b(p(true, 'step:roll + step:forEach + step:report + step:damageGate', 'L', 'Delivered by L2b (Deadly Vengeance): a damageGate marksHp and, after the damage, a roll of event.damage.markedHp Patron Dice (a d8 from level 5), collect-only forEach steps for the faces and the 4+ hits, and v1\'s line.')),
  'MitigationOption.companionIntercept': j2(p(true, 'step:require + step:companionIntercept + expr:companionAvailable', 'J', 'Delivered by J2 on L1\'s damage.before interface: a require "Your companion is unavailable" before the use (v1 blocker order) and a companionIntercept declaration the dialog reads as v1\'s option (one intercept at a time; the companion marks one Stress on apply).')),
  'MitigationOption.companionArmored': j2(p(true, 'step:require + step:companionIntercept + expr:companionTraining', 'J', 'Delivered by J2: a require companionTraining("armored") > 0 "Your companion has not learned Armored" (v1 reads the option ID), and companionIntercept.armored beside an intercept (the option\'s own cost marks the owner Armor Slot; the report names the trained Armored option and the source).')),
  'MitigationOption.markedHpOnly': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: with hp, adjustDamage markedHp (added after the HP cap); without hp v1 ignores it.')),
  'MitigationOption.reflectHp': l2b(p(true, 'step:report', 'L', 'Delivered by L2b: v1 only reports the HP marked, so the rule reports event.damage.markedHp.')),
  'MitigationOption.finalSevere': l1(p(true, 'step:damageGate', 'L', 'Delivered by L1: damageGate finalSevere (only on Severe or worse final damage that is not negated).')),
  'MitigationOption.recoveryChoice': l2b(p(true, 'step:choose + step:branch + step:change + step:report', 'L', 'Delivered by L2b: an inline choose (Gain 1 Hope or Clear 1 Stress, default by the Hope track) the damage dialog renders, with a branch gaining Hope or clearing Stress and v1\'s lines; the host reads the choose as recoveryChoice.')),
  'MitigationOption.insteadOfArmor': l1(p(true, 'step:damageGate', 'L', 'Delivered by L1: damageGate noArmorSlot (not together with the base Armor Slot).')),
  'MitigationOption.id': l1(p(true, 'rule.id', 'L', 'Delivered by L1: the rule mitigation-<id>; its own use counter has the same ID.')),
  'MitigationOption.label': l1(p(true, 'rule.label', 'L')),
  'MitigationOption.description': l1(p(true, 'rule.description', 'L')),
  'MitigationOption.passive': l1(p(true, 'trigger:event', 'L', 'Delivered by L1: damage.before activation automatic (else optional).')),
  'MitigationOption.defaultOn': l1(p(true, 'trigger:event', 'L', 'Delivered by L1: damage.before defaultOn of an optional rule; v1 ignores it on a passive option.')),
  'MitigationOption.requiresEffect': l2a(p(true, 'rule.condition + step:require + expr:hasEffect', 'L', 'Delivered by L2a: the rule condition hasEffect(<name>), which hides the row while the effect is not active, as v1 lists the option only then, and a require step with v1\'s "Required effect is no longer active" for an effect that ended after the options were listed.')),
  'MitigationOption.endEffect': l2a(p(true, 'step:removeEffect', 'L', 'Delivered by L2a: a removeEffect consequence the damage resolution applies after the damage (DM-managed effects stay, as for every v2 removal since G3e).')),
  'MitigationOption.when': kid(l1(p(true, 'step:require + step:damageGate', 'L', 'Delivered by L1: sheet conditions become require steps, stage conditions damageGate steps.')), 'MitigationWhen'),
  'MitigationOption.cost': l1(p(true, 'step:spend + expr:event', 'L', 'Delivered by L1: spend steps paid when the damage is applied; "@hp" is event.damage.markedHp (the HP the damage marks before replacements).')),
  'MitigationOption.uses': l1(p(true, 'step:use', 'L', 'Delivered by L1: the counter mitigation-<id>, or "source" for the source\'s uses (nothing when the source declares none, as in v1).')),
  'MitigationOption.consumeItem': l2b(p(true, 'step:consumeItem', 'L', 'Delivered by L2b: a consumeItem step of 1 after the uses; the resolution blocks the row with "None left" without an item and removes one item when the damage is applied.')),
  'MitigationOption.quantity': l2b(p(true, 'step:requestAmount', 'L', 'Delivered by L2b: an inline requestAmount (1 to 20) the dialog renders; costs, reductions and hits scale with the amount, and "quantity" dice counts read results.quantity. The host multiplies the costs by it.')),
  'MitigationOption.halve': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation halve.')),
  'MitigationOption.double': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation double.')),
  'MitigationOption.effect': kid(l2a(p(true, 'step:applyEffect', 'L', 'Delivered by L2a: an applyEffect consequence (stacking replaceKey, as v1 addEffect) the damage resolution applies to the damaged sheet after the damage.')), 'EffectDef'),
  'MitigationOption.excludesEffect': l2a(p(true, 'step:require + expr:hasEffect', 'L', 'Delivered by L2a: a leading require !hasEffect(<name>) with v1\'s "Effect is already active".')),
  'MitigationOption.reduce': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation reduce ("@armorScore" is actor.stats.armorScore).')),
  'MitigationOption.negate': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation negate.')),
  'MitigationOption.thresholds': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation thresholds.')),
  'MitigationOption.severity': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation severity.')),
  'MitigationOption.hp': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation hp (markedHp with markedHpOnly).')),
  'MitigationOption.replaceHp': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation replaceHp.')),
  'MitigationOption.armorSlots': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation armorSlots, or anyArmorSlots for "any".')),
  'MitigationOption.armorSeverity': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation armorSeverity.')),
  'MitigationOption.armorCost': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation armorCost with its resource, charged per Armor Slot the damage marks.')),
  'MitigationOption.armorBlocked': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation blockArmor.')),
  'MitigationOption.saveArmor': l1(p(true, 'step:adjustDamage', 'L', 'Delivered by L1: operation saveArmor.')),
  'MitigationOption.roll': kid(l2a(p(true, 'step:damageDice', 'L', 'Delivered by L2a: a damageDice declaration the resolution rolls at v1\'s stages (the dialog keeps and shows the dice as v1).')), 'MitigationRoll'),
  'MitigationOption.followUp': l2a(p(true, 'step:roll + step:report', 'L', 'Delivered by L2a: a roll (as followUp) and a report "<label>: rolled {total} (<text>)" on the damage report, after the damage.')),
  'MitigationOption.storeHalvedDamage': kid(p(false, 'step:applyEffect + step:setState', 'L', 'Channeling: stores the halved damage in the named effect. Open after L2c (not built): v1 adds the halved damage to the stored value of an effect of that name the character already holds, which no expression can read. Proposed: an expression effectParam(key, name, default) reading a held effect\'s params (browser, host evaluator and the evaluation conformance fixtures), bound into the replacing effect.'), 'EffectDef'),
  'MitigationOption.storeRoll': kid(p(false, 'step:damageDice + step:applyEffect + step:report', 'L', 'Capacitor: stores the rolled reduction as the stored roll option value. Open after L2c (not built): the target is damageDice {as: "dice"} and an applyEffect binding stored = results.dice.total, whose "stored" roll option adds params.stored (all available since L2a), but a held v2 effect instance\'s automation is validated without params (dispatch.ts validationProblem, the host\'s SourceAutomation.validate), so its option rule would be invalid. Proposed: validate an effect instance\'s automation with params typed from its saved params, in the browser and on the host, with conformance fixtures.'), 'EffectDef'),
  'MitigationOption.storeDamage': l2a(p(true, 'step:change + step:report', 'L', 'Delivered by L2a (Lightning Scarab): change gain event.damage.amount on the pool and v1\'s report line. The pool must be declared by the same automation without a max (v1 never clamps it).')),
  'MitigationOption.gainHope': l2b(p(true, 'step:change + step:report', 'L', 'Delivered by L2b: a change gain of the Hope track (capped at the Hope slots) with v1\'s line; the host reads the whole amount as gainHope.')),
  'MitigationOption.report': l2b(p(true, 'step:report', 'L', 'Delivered by L2b: a report step of "<label>: <text>" (an empty text adds no line, as in v1).')),
  'MitigationOption.markStress': l2b(p(true, 'step:adjustDamage', 'L', 'Delivered by L2b: adjustDamage markStress, resolved with the costs (Stress that cannot be marked marks HP instead); the host reads it as markStress.')),

  // ---- CompanionRules / CompanionOption (companion.ts) ----------------------------------------------------------
  'CompanionRules.evasion': j2(p(true, COMPANION_STEP, 'J')),
  'CompanionRules.stress': j2(p(true, COMPANION_STEP, 'J')),
  'CompanionRules.maxStress': j2(p(true, COMPANION_STEP, 'J')),
  'CompanionRules.damage': j2(p(true, COMPANION_STEP, 'J')),
  'CompanionRules.range': j2(p(true, COMPANION_STEP, 'J')),
  'CompanionRules.dice': j2(p(true, COMPANION_STEP, 'J', 'A ladder of 1-32 distinct steps; a repeated step rejects (v1 steps up from its first position only).')),
  'CompanionRules.ranges': j2(p(true, COMPANION_STEP, 'J', 'A ladder of 1-32 distinct steps, as dice.')),
  'CompanionRules.options': kid(j2(p(true, COMPANION_STEP, 'J')), 'CompanionOption', 'array'),
  'CompanionOption.id': j2(p(true, COMPANION_STEP, 'J', 'The IDs v1 hard-coded become the option\'s declared capabilities: light-in-the-dark stat hope value 1, armored the armored flag, bonded the rescue flag (companion.ts optionCapabilities keeps the ID reading for v1 rules only).')),
  'CompanionOption.name': j2(p(true, COMPANION_STEP, 'J')),
  'CompanionOption.text': j2(p(true, COMPANION_STEP, 'J')),
  'CompanionOption.max': j2(p(true, COMPANION_STEP, 'J')),
  'CompanionOption.choose': j2(p(true, COMPANION_STEP, 'J')),
  'CompanionOption.stat': j2(p(true, COMPANION_STEP, 'J', 'stress (default value 1) and evasion (default 0) as v1; hope only on light-in-the-dark (v1 ignores it elsewhere and adds Light in the Dark\'s Hope slot beside any other stat, both rejected).')),
  'CompanionOption.value': j2(p(true, COMPANION_STEP, 'J')),
  'CompanionOption.automation': kid(j2(p(true, COMPANION_STEP, 'J', 'The option\'s automation converts as its own source (kind training, category classes), run while the option is trained.')), 'Automation'),
};

/** Fields that appear in catalog data (and in the converter) but are not declared by any v1 TypeScript interface. */
export const UNDECLARED: Readonly<Record<string, FieldMapping>> = {
  'Automation.manual': p(true, 'automation.notes', 'A2', 'Prose notes shown with the source; not declared in the v1 interface.'),
  'ActionDef.description': p(true, 'rule.description', 'A2', 'Action tooltip text; catalog data only (RollOption and RollTrigger declare their own).'),
};

const withoutAttribution = ({ convertedBy: _, ...mapping }: FieldMapping): FieldMapping => mapping;

/** Concrete blockers for inherited action-only fields, from v1 applyRollOptions/runAction and the chat trigger path. */
const INHERITED_ACTION_NOTES: Record<string, Record<string, string>> = {
  RollOption: {
    table: 'Delivered by F1: v1 rolls the table once after a successful send and applies its outcome silently. v2 cuts the option before its table: the steps before it (bonus and cost) fold into the roll and commit with the other options once the roll was sent (F1b: nothing host-bound comes before the dice), and the table onward runs after a successful send in the post-send commit (or joins the requesting workflow while it waits for its roll), with no report. Its dice replay the faces staging drew, so nothing is revealed before the send and a retried send or a retried declined commit never rolls again.',
    costConditions: 'Delivered by D2: v1 scales only the base cost by quantity while a matched condition cost replaces it unscaled; the converted spends snapshot the conditioned amounts and the roll row keeps previewing the base cost through spend.preview.',
    selectAmount: `Delivered by D2: only sheet action buttons open the amount dialog, but actionBlocker disables the option row while the resource is below min (default 1) with "Not enough <resource>". A min above 0 converts to a leading \`require\` step on the resource, so the row is shown disabled with that message; min 0 or lower is a no-op.`,
    confirm: 'Documented no-op delivered by D2: only sheet action buttons confirm, so v1 ignores it on a roll option and the conversion adds no confirmation.',
    resourceRoll: `Delivered by D2: v1 never rolls it from a roll option, but actionBlocker disables the option row ("Not enough <resource>") while that resource is empty. The option converts to a leading \`require\` step on the resource, so the row is shown disabled with that message. A beside selectAmount uses the selectAmount resource and minimum, as v1 does.`,
    hopeDice: 'Documented no-op delivered by D2: only the sheet action button reads hopeDice (no blocker or option path does), so v1 ignores it on a roll option.',
    sendRoll: `Delivered by D2 as a documented no-op: neither the sheet nor the host reads a roll option's sendRoll (the host resolves sendRoll only from sheet actions and roll triggers). v1 only reads it in actionBlocker, which disables the row with "Requires a positive Spellcast trait to roll dice" while dice using @spellcast have no positive Spellcast value; that converts to a leading \`require\` step.`,
    actionRoll: `Delivered by D2: only sheet action buttons request a roll, but actionBlocker disables a Spellcast actionRoll row while no Spellcast trait exists ("No Spellcast trait is available"). That converts to a leading \`require\` step on \`actor.hasSpellcast\`; other traits are a no-op.`,
  },
  RollTrigger: {
    table: 'Documented no-op delivered by G2b: v1 rolls an action table only in the sheet (runAction); the host that runs a chat roll trigger never reads it.',
    costConditions: 'Delivered by G2b: v1 disables the chat button while the conditioned cost (actionCost) cannot be paid, with costBlocker\'s message, but its host pays only the declared cost. Each conditioned resource becomes a require step of the conditioned amount before the spends of the declared cost.',
    selectAmount: 'Delivered by G2b: requestAmount of the resource (min, default 1, to what is available) before the spends, added to the cost of that resource, with v1\'s "Not enough <resource>" blocker and host line "Selected N <resource>."; store refills the pool (amount + base) before the steps and addToRoll adds the amount to the roll in chat. The heal form (Siphon Essence, delivered by G2c) asks for the HP the adversary marked (from min to 1000; v1\'s dialog has no maximum), reports "Selected N hp." and clears that many marked HP after the steps instead of charging them, as v1\'s host does.',
    confirm: 'Documented no-op delivered by G2b: only sheet action buttons confirm, so v1 ignores it on a chat roll trigger.',
    actionRoll: 'Delivered by G2b: v1 requests no roll from a chat roll trigger, but actionBlocker disables a Spellcast actionRoll trigger without a Spellcast trait ("No Spellcast trait is available"); that converts to a leading require step and other traits are a no-op.',
    resourceRoll: 'Delivered by G2c. v1\'s chat card asks for the amount ("Stress to mark" / "Hope to spend", from 1 to what is available, with v1\'s "Not enough <resource>" blocker), and its host adds it to the cost and rolls that many dice (plus the bonus per die) as fixed damage, magic unless typed: a requestAmount, a requestChatRoll damage roll of the trigger\'s label with v1\'s "<type> damage. <description>" consequence and the featureAction tag, then the spend, with the roll\'s claim and no report (v1\'s damage roll replaced its "Selected N" line). A gold resource roll, another selectAmount or a declared cost of the rolled resource beside it reject.',
    hopeDice: 'Documented no-op delivered by D2: only the sheet action button reads hopeDice, so v1 ignores it on a roll trigger.',
    sendRoll: 'Delivered by G2c. v1\'s host rolls a trigger\'s sendRoll (only @total_proficiency is substituted; Evasion is not added) with the trigger\'s label and the featureAction tag, and shows "+N Evasion against this attack." (base evasion) or its report lines under the source\'s name on the roll\'s card: a requestChatRoll with that consequence (`{result}` is the total the host rolled) before the spends, with the roll\'s claim and no report. Report amount sources and fields that add more host lines (steps, selectAmount, spendHopeAmount, tokenGain, choices, addDice, posted-roll changes) beside it reject.',
  },
};

const NOT_CONVERTED_REST = 'Rest benefits are not converted yet; the inherited ActionDef mapping applies once Automation.rest converts.';

/**
 * Inherited ActionDef fields that a descendant does not accept yet although ActionDef converts them. Derived from the
 * ActionDef entries so that they stay in step when ActionDef fields are flipped.
 */
export const OVERRIDES: Readonly<Record<string, FieldMapping>> = (() => {
  const result: Record<string, FieldMapping> = {};
  for (const type of ['RollOption', 'RollTrigger'])
    for (const key of ['timing', 'chatOnly', 'keepItem', 'report']) {
      if (key === 'report') result[`${type}.${key}`] = { ...INVENTORY[`ActionDef.${key}`], converts: true, owner: 'A2' };
      else if (key === 'keepItem') result[`${type}.${key}`] = type === 'RollTrigger'
        ? g2({ ...withoutAttribution(INVENTORY[`ActionDef.${key}`]), converts: true, owner: 'A2',
          note: 'Documented no-op delivered by G2b: v1 consumes an item only after a sheet action (useConsumableUnit); its host never consumes one for a chat roll trigger, and the conversion adds no consumeItem step.' })
        : g2({ ...withoutAttribution(INVENTORY[`ActionDef.${key}`]), converts: true, owner: 'A2',
          note: 'Documented no-op delivered by G2d: v1 consumes an option’s item only through `consumeItem` (commitRollOptions) and reads `keepItem` only when a sheet action uses up a consumable (useConsumableUnit), so the flag changes nothing on a roll option and the conversion adds or omits no consumeItem step for it.' });
      else if (key === 'chatOnly') result[`${type}.${key}`] = d2({ ...INVENTORY[`ActionDef.${key}`], converts: true, owner: 'A2',
        note: 'Delivered by D2: v1 filters chat-only entries only from sheet action buttons, so the flag is a documented no-op on roll options and triggers.' });
      else result[`${type}.${key}`] = d2({ ...INVENTORY[`ActionDef.${key}`], converts: true, owner: 'A2',
        note: 'Delivered by D2: timing "action" (the default) is a no-op. v1 disables a roll option or trigger with downtime or rest timing with "Choose this move in the rest dialog"; v2 converts it to a leading `require` step that is never satisfied, so the row is shown disabled with that message.' });
    }
  for (const type of ['RollOption', 'RollTrigger'])
    for (const key of ['table', 'selectAmount', 'actionRoll', 'confirm', 'costConditions']) {
      const inherited = withoutAttribution(INVENTORY[`ActionDef.${key}`]);
      result[`${type}.${key}`] = type === 'RollOption' && key === 'table'
        ? { ...inherited, converts: true, owner: 'A2', note: INHERITED_ACTION_NOTES[type][key] }
        : type === 'RollOption'
        ? d2({ ...inherited, converts: true, owner: 'A2', note: INHERITED_ACTION_NOTES[type][key] })
        : g2({ ...inherited, converts: true, owner: 'A2', note: INHERITED_ACTION_NOTES[type][key] });
    }
  for (const type of ['RollOption', 'RollTrigger']) {
    result[`${type}.resourceRoll`] = type === 'RollOption'
      ? d2({ ...INVENTORY['ActionDef.resourceRoll'], converts: true, owner: 'A2', note: INHERITED_ACTION_NOTES[type].resourceRoll })
      : g2({ ...withoutAttribution(INVENTORY['ActionDef.resourceRoll']), target: 'step:requestAmount + step:requestChatRoll + step:spend', converts: true, owner: 'A2', note: INHERITED_ACTION_NOTES[type].resourceRoll });
    result[`${type}.hopeDice`] = d2({ ...withoutAttribution(INVENTORY['ActionDef.hopeDice']), converts: true, owner: 'A2',
      note: INHERITED_ACTION_NOTES[type].hopeDice });
    result[`${type}.damage`] = type === 'RollOption'
      ? g2({ ...withoutAttribution(INVENTORY['ActionDef.damage']), converts: true, owner: 'A2',
        note: 'Documented no-op delivered by G2e: neither v1\'s sheet (availableRollOptions, actionBlocker, commitRollOptions, the chat card) nor its host (hostOptions, damage option checks) reads a roll option\'s damage, so the conversion only checks its shape and adds no step.' })
      : g2({ ...withoutAttribution(INVENTORY['ActionDef.damage']), target: 'step:requestDamage + step:requestChatRoll', converts: true, owner: 'A2',
        note: 'Delivered by G2c. v1\'s chat card opens a trigger\'s damage in the spell damage dialog (titled by the trigger, magic unless typed, tagged spelldamage, critical when the posted roll is) and pays the trigger once it was sent: requestDamage {spell: true, critical: event.roll.critical} before the spends, with the roll\'s claim and no report. Fixed or host-owned damage is rolled by v1\'s host at once (fixed dice, else Proficiency dice or Spellcast dice times the count; extraDice ignored, so it rejects): a requestChatRoll damage roll of the trigger\'s label with v1\'s "<type> damage. <description>" consequence and the featureAction tag. v1 recorded the dialog form\'s claim on its own client only; v2 records it on the host (G2b). The trigger\'s report and step lines are dropped, as v1\'s damage roll replaces them.' });
    result[`${type}.sendRoll`] = type === 'RollOption'
      ? d2({ ...INVENTORY['ActionDef.sendRoll'], converts: true, owner: 'A2', note: INHERITED_ACTION_NOTES[type].sendRoll })
      : g2({ ...withoutAttribution(INVENTORY['ActionDef.sendRoll']), converts: true, owner: 'A2', note: INHERITED_ACTION_NOTES[type].sendRoll });
  }
  // Task G3b2: v1 offers chat benefits only from the report of an action its host runs or a roll trigger; it never reads them on a
  // roll option, and the converter rejects them there. No maintained catalog writes them on an option.
  for (const key of ['chatBenefits', 'allowSourceOwner'])
    result[`RollOption.${key}`] = { ...withoutAttribution(INVENTORY[`ActionDef.${key}`]), converts: false, owner: 'G3',
      note: 'v1 offers chat benefits only from an action report or a roll trigger and never reads them on a roll option; the converter rejects them there (no maintained catalog uses them).' };
  // Task I2: v1 resolves Patron Dice only for a sheet action and a Favor spend for a sheet action or a roll trigger; the converter
  // rejects them anywhere else (no maintained catalog writes them there).
  for (const [type, key] of [['RollOption', 'patronDice'], ['RollTrigger', 'patronDice'], ['RollOption', 'spendFavor']])
    result[`${type}.${key}`] = { ...withoutAttribution(INVENTORY[`ActionDef.${key}`]), converts: false, owner: 'I',
      note: `v1's host resolves ${key === 'patronDice' ? 'Patron Dice' : 'a Favor spend'} only for ${key === 'patronDice' ? 'a sheet action' : 'a sheet action or a roll trigger'}; the converter rejects it on a ${type === 'RollOption' ? 'roll option' : 'roll trigger'}.` };
  // Task J0: v1 opens the summon dialog only from a sheet action button; on a roll option or trigger it only blocks the row while the
  // Entity limit is reached (actionBlocker). The converter rejects it there (no maintained catalog writes it there).
  for (const type of ['RollOption', 'RollTrigger'])
    result[`${type}.summon`] = { ...withoutAttribution(INVENTORY['ActionDef.summon']), converts: false, owner: 'J',
      note: `v1 summons only from a sheet action; on a ${type === 'RollOption' ? 'roll option' : 'roll trigger'} summon only blocks the row while the Entity limit is reached, and the converter rejects it there.` };
  // Task J2: v1 runs a roll option's and a local roll trigger's companion action through runAction (commitRollOptions, the chat
  // card) but not on its host trigger path; the converter rejects it there (no maintained catalog writes it there).
  for (const type of ['RollOption', 'RollTrigger'])
    result[`${type}.companion`] = { ...withoutAttribution(INVENTORY['ActionDef.companion']), mapsTo: 'handler', target: COMPANION,
      converts: false, owner: 'J',
      note: `v1 runs a ${type === 'RollOption' ? 'roll option\'s companion action when the roll commits (commitRollOptions)' : 'roll trigger\'s companion action on its local chat card path but not on its host path'}; the converter rejects it there (no maintained catalog uses it).` };
  for (const [key, mapping] of Object.entries(INVENTORY))
    if (key.startsWith('ActionDef.') && mapping.converts)
      result[`RestBenefit.${key.slice('ActionDef.'.length)}`] = { ...withoutAttribution(mapping), converts: false, owner: 'L2', note: NOT_CONVERTED_REST };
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
