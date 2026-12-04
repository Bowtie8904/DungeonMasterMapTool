// Task TX2a: the shared player-visible texts file `texts.json` at the root of the catalog folder (dmmap-daggerheart), read by the
// browser from `GET /api/texts` and by the host (TextCatalog.java). Format (docs/DAGGERHEART_DATA.md, "Shared texts"):
//   {"format": "dmmap-daggerheart-texts", "version": 1, "texts": {"<key>": "<template>", ...}}
// Keys are flat dotted names. A template key holds one template with `{placeholder}`s (`{{` and `}}` are literal braces, as in
// `formatText`); a plural key `k` is stored as `k.one` (for exactly 1) and `k.many`; a join key holds a separator used verbatim
// (may be empty, no placeholders). Every key the code knows (`TEXT_KEYS`) must be present, no other key may be, and each template
// may use only its key's placeholders. A missing or malformed file or key is an error, never replaced by wording in code.
import { formatText, templatePlaceholders, type TextVars } from './texts';

export const TEXTS_FORMAT = 'dmmap-daggerheart-texts';
export const TEXTS_VERSION = 1;
/** The browser route serving the catalog folder's `texts.json`. */
export const TEXTS_ROUTE = '/api/texts';

export type TextKind = 'template' | 'plural' | 'join';
export interface TextKeySpec { kind: TextKind; placeholders: readonly string[] }

/**
 * The keys the code reads, with their kind and allowed placeholders. Must equal the shared fixture
 * `src/test/resources/daggerheart/texts-keys.json` and `TextCatalog.KEYS` on the host (text-catalog.test.ts and TextCatalogTest).
 * Task TX2c moves the shared phrasing here.
 */
export const TEXT_KEYS: Readonly<Record<string, TextKeySpec>> = {
  'actor.unnamed': { kind: 'template', placeholders: [] },
  'blocked.atLeast.entities': { kind: 'plural', placeholders: ['min', 'count', 'kind'] },
  'blocked.atLeast.options': { kind: 'plural', placeholders: ['min', 'count'] },
  'blocked.atLeast.targets': { kind: 'plural', placeholders: ['min', 'count'] },
  'blocked.chooseAmount': { kind: 'template', placeholders: ['label', 'min', 'max'] },
  'blocked.chooseOption': { kind: 'template', placeholders: ['label'] },
  'blocked.chooseTargets': { kind: 'plural', placeholders: ['prompt', 'count'] },
  'blocked.entityLimit': { kind: 'template', placeholders: [] },
  'blocked.exclusiveGroup': { kind: 'template', placeholders: [] },
  'blocked.invalidCost': { kind: 'template', placeholders: ['resource'] },
  'blocked.loadoutFixed': { kind: 'template', placeholders: [] },
  'blocked.noDiceToRemove': { kind: 'template', placeholders: ['source'] },
  'blocked.noUses.longRest': { kind: 'template', placeholders: [] },
  'blocked.noUses.rest': { kind: 'template', placeholders: [] },
  'blocked.noUses.scene': { kind: 'template', placeholders: [] },
  'blocked.noUses.session': { kind: 'template', placeholders: [] },
  'blocked.noneLeft': { kind: 'template', placeholders: [] },
  'blocked.notEnough': { kind: 'template', placeholders: ['resource'] },
  'blocked.notEnoughAvailable': { kind: 'template', placeholders: ['prompt'] },
  'blocked.notEnoughDice': { kind: 'template', placeholders: [] },
  'blocked.notEnoughFree': { kind: 'template', placeholders: ['resource'] },
  'blocked.notEnoughGold': { kind: 'template', placeholders: [] },
  'blocked.notEnoughGoldNeeded': { kind: 'plural', placeholders: ['needed'] },
  'blocked.notEnoughHope': { kind: 'template', placeholders: [] },
  'blocked.notEnoughItems': { kind: 'template', placeholders: ['item'] },
  'blocked.notEnoughUses': { kind: 'template', placeholders: ['source'] },
  'blocked.readOnly': { kind: 'template', placeholders: [] },
  'blocked.resourceUnavailable': { kind: 'template', placeholders: ['resource'] },
  'blocked.restoreUse.none': { kind: 'template', placeholders: [] },
  'blocked.severityGate': { kind: 'template', placeholders: ['severities'] },
  'blocked.severityJoin': { kind: 'join', placeholders: [] },
  'blocked.summon.perAction': { kind: 'plural', placeholders: ['amount'] },
  'blocked.summon.poolSpace': { kind: 'template', placeholders: ['label', 'amount', 'name'] },
  'blocked.summon.total': { kind: 'plural', placeholders: ['amount', 'room'] },
  'blocked.unavailableCondition': { kind: 'template', placeholders: ['problem'] },
  'blocked.unloaded': { kind: 'template', placeholders: ['weapon'] },
  'blocked.vaultEmpty': { kind: 'template', placeholders: [] },
  'blocked.withPrefix': { kind: 'template', placeholders: ['prefix', 'reason'] },
  'chat.banner.actionUsed': { kind: 'template', placeholders: [] },
  'chat.banner.damageTaken': { kind: 'template', placeholders: [] },
  'chat.banner.deathMove': { kind: 'template', placeholders: [] },
  'chat.banner.helpAlly': { kind: 'template', placeholders: [] },
  'chat.banner.longRest': { kind: 'template', placeholders: [] },
  'chat.banner.newSession': { kind: 'template', placeholders: [] },
  'chat.banner.sceneEnded': { kind: 'template', placeholders: [] },
  'chat.banner.shortRest': { kind: 'template', placeholders: [] },
  'chat.damage.hpMarked': { kind: 'template', placeholders: [] },
  'chat.damage.word': { kind: 'template', placeholders: [] },
  'chat.gmName': { kind: 'template', placeholders: [] },
  'chat.reactionPrompt': { kind: 'template', placeholders: ['trait'] },
  'companion.armoredMarked': { kind: 'template', placeholders: ['option'] },
  'companion.armoredMarkedFor': { kind: 'template', placeholders: ['option', 'source'] },
  'companion.armoredNeedsSlot': { kind: 'template', placeholders: ['option'] },
  'companion.notRescued': { kind: 'template', placeholders: ['option', 'companion', 'dice', 'count'] },
  'companion.rescued': { kind: 'template', placeholders: ['option', 'companion', 'dice', 'count'] },
  'companion.restClear': { kind: 'template', placeholders: ['companion', 'amount'] },
  'companion.returns': { kind: 'template', placeholders: ['companion'] },
  'companion.stressMarked': { kind: 'template', placeholders: ['companion'] },
  'companion.stressMarkedUnavailable': { kind: 'template', placeholders: ['companion'] },
  'companion.unavailableLongRest': { kind: 'template', placeholders: [] },
  'companion.weaponName': { kind: 'template', placeholders: ['companion', 'attack'] },
  'cost.join': { kind: 'join', placeholders: [] },
  'cost.part': { kind: 'template', placeholders: ['amount', 'resource'] },
  'cost.withCost': { kind: 'template', placeholders: ['text', 'cost'] },
  'counter.text': { kind: 'template', placeholders: ['uses', 'usesMax', 'period'] },
  'damage.armorMarked': { kind: 'template', placeholders: ['armor', 'marked'] },
  'damage.endCheckFailed': { kind: 'template', placeholders: ['effect', 'problem'] },
  'damage.facesJoin': { kind: 'join', placeholders: [] },
  'damage.gaveFear': { kind: 'template', placeholders: ['source', 'amount'] },
  'damage.mitigationFaces': { kind: 'template', placeholders: ['label', 'dice'] },
  'damage.mitigationQuantity': { kind: 'template', placeholders: ['label', 'qty'] },
  'damage.negated': { kind: 'template', placeholders: [] },
  'damage.note.doubleRolled': { kind: 'template', placeholders: [] },
  'damage.note.doubledTotal': { kind: 'template', placeholders: [] },
  'damage.note.explodeOnce': { kind: 'template', placeholders: [] },
  'damage.note.explodeRepeat': { kind: 'template', placeholders: [] },
  'damage.note.matched': { kind: 'template', placeholders: ['amount'] },
  'damage.note.matchedLabel': { kind: 'template', placeholders: [] },
  'damage.note.maximizedDie': { kind: 'template', placeholders: [] },
  'damage.note.maximumOnes': { kind: 'template', placeholders: [] },
  'damage.note.onesAs': { kind: 'template', placeholders: ['amount'] },
  'damage.note.onesBonus': { kind: 'template', placeholders: ['sides'] },
  'damage.note.rerollBelow': { kind: 'template', placeholders: ['amount'] },
  'damage.note.weaponFeature': { kind: 'template', placeholders: [] },
  'damage.paid': { kind: 'template', placeholders: ['cost'] },
  'damage.severity.major': { kind: 'template', placeholders: [] },
  'damage.severity.massive': { kind: 'template', placeholders: [] },
  'damage.severity.minor': { kind: 'template', placeholders: [] },
  'damage.severity.none': { kind: 'template', placeholders: [] },
  'damage.severity.severe': { kind: 'template', placeholders: [] },
  'damage.severityChange': { kind: 'template', placeholders: ['from', 'to'] },
  'damage.used': { kind: 'template', placeholders: ['text'] },
  'death.avoid.noScar': { kind: 'template', placeholders: ['amount'] },
  'death.avoid.scar': { kind: 'template', placeholders: ['amount'] },
  'death.blocked.allPermanent': { kind: 'template', placeholders: [] },
  'death.blocked.crossed': { kind: 'template', placeholders: [] },
  'death.blocked.pending': { kind: 'template', placeholders: [] },
  'death.contribution.hopeSpent': { kind: 'template', placeholders: ['source'] },
  'death.contribution.token': { kind: 'template', placeholders: ['source'] },
  'death.dialogTitle': { kind: 'template', placeholders: ['actor'] },
  'death.lifeWard.unknownCaster': { kind: 'template', placeholders: [] },
  'death.recovery.applied': { kind: 'template', placeholders: ['hp', 'stress'] },
  'death.refuse.allMarked': { kind: 'template', placeholders: [] },
  'death.refuse.bonusMoves': { kind: 'template', placeholders: [] },
  'death.refuse.bonusUnavailable': { kind: 'template', placeholders: [] },
  'death.refuse.choose': { kind: 'template', placeholders: [] },
  'death.refuse.claimed': { kind: 'template', placeholders: [] },
  'death.refuse.failedRisk': { kind: 'template', placeholders: [] },
  'death.refuse.notRisk': { kind: 'template', placeholders: [] },
  'death.refuse.overBudget': { kind: 'template', placeholders: [] },
  'death.refuse.overRecoverable': { kind: 'template', placeholders: [] },
  'death.refuse.pendingRisk': { kind: 'template', placeholders: [] },
  'death.refuse.unavailable': { kind: 'template', placeholders: [] },
  'death.refuse.unconscious': { kind: 'template', placeholders: [] },
  'death.reportTitle': { kind: 'template', placeholders: ['label'] },
  'death.risk.crit': { kind: 'template', placeholders: [] },
  'death.risk.fear': { kind: 'template', placeholders: [] },
  'death.risk.hope': { kind: 'template', placeholders: ['amount'] },
  'death.rollLabel': { kind: 'template', placeholders: ['actor', 'label'] },
  'death.rollSource': { kind: 'template', placeholders: [] },
  'death.stateLabel': { kind: 'template', placeholders: [] },
  'death.text.avoid': { kind: 'template', placeholders: [] },
  'death.text.blaze': { kind: 'template', placeholders: [] },
  'death.text.risk': { kind: 'template', placeholders: [] },
  'death.title.avoid': { kind: 'template', placeholders: [] },
  'death.title.blaze': { kind: 'template', placeholders: [] },
  'death.title.risk': { kind: 'template', placeholders: [] },
  'death.unconscious.name': { kind: 'template', placeholders: [] },
  'death.unconscious.text': { kind: 'template', placeholders: [] },
  'effect.ended': { kind: 'template', placeholders: ['effect'] },
  'effect.unloaded.name': { kind: 'template', placeholders: ['weapon'] },
  'effect.unloaded.reload': { kind: 'template', placeholders: [] },
  'effect.unloaded.text': { kind: 'template', placeholders: ['weapon'] },
  'effectCounter.inactive': { kind: 'template', placeholders: [] },
  'effectCounter.value': { kind: 'template', placeholders: ['amount', 'dice'] },
  'help.announce.actionHope': { kind: 'template', placeholders: ['actor', 'ally', 'die', 'amount'] },
  'help.announce.actionNoHope': { kind: 'template', placeholders: ['actor', 'ally', 'die'] },
  'help.announce.spellcastHope': { kind: 'template', placeholders: ['actor', 'ally', 'die', 'amount'] },
  'help.announce.spellcastNoHope': { kind: 'template', placeholders: ['actor', 'ally', 'die'] },
  'help.appliedLabel': { kind: 'template', placeholders: ['name', 'source'] },
  'help.blocked.chooseAlly': { kind: 'template', placeholders: [] },
  'help.blocked.gone': { kind: 'template', placeholders: [] },
  'help.blocked.noHope': { kind: 'template', placeholders: [] },
  'help.card.die': { kind: 'template', placeholders: ['die'] },
  'help.card.hopeSpent': { kind: 'template', placeholders: ['amount'] },
  'help.card.noHope': { kind: 'template', placeholders: [] },
  'help.card.spellcastOnly': { kind: 'template', placeholders: [] },
  'help.card.standard': { kind: 'template', placeholders: [] },
  'help.choice': { kind: 'template', placeholders: ['name', 'label', 'cost'] },
  'help.choiceFree': { kind: 'template', placeholders: ['name', 'label'] },
  'help.effect.description': { kind: 'template', placeholders: ['die'] },
  'help.effect.name': { kind: 'template', placeholders: ['actor'] },
  'help.effect.text': { kind: 'template', placeholders: ['die'] },
  'help.evasion.name': { kind: 'template', placeholders: [] },
  'help.evasion.text': { kind: 'template', placeholders: ['amount'] },
  'help.experience.none': { kind: 'template', placeholders: [] },
  'help.experience.option': { kind: 'template', placeholders: ['name', 'amount'] },
  'help.experience.prompt': { kind: 'template', placeholders: [] },
  'help.guidance.action': { kind: 'template', placeholders: ['die'] },
  'help.guidance.spellcast': { kind: 'template', placeholders: ['die'] },
  'help.helperArmor': { kind: 'template', placeholders: ['amount'] },
  'help.source': { kind: 'template', placeholders: [] },
  'help.standardOption': { kind: 'template', placeholders: [] },
  'notice.couldNotUse': { kind: 'template', placeholders: ['label', 'error'] },
  'notice.notAvailableNow': { kind: 'template', placeholders: ['label'] },
  'option.note.automatic': { kind: 'template', placeholders: [] },
  'option.note.consumes': { kind: 'template', placeholders: ['item', 'qty'] },
  'option.note.join': { kind: 'join', placeholders: [] },
  'option.note.required': { kind: 'template', placeholders: [] },
  'option.usesLeft': { kind: 'template', placeholders: ['uses', 'usesMax'] },
  'period.ended': { kind: 'template', placeholders: ['effects'] },
  'period.endedJoin': { kind: 'join', placeholders: [] },
  'period.eventsSkipped.scene': { kind: 'template', placeholders: [] },
  'period.eventsSkipped.session': { kind: 'template', placeholders: [] },
  'period.longRest': { kind: 'template', placeholders: [] },
  'period.none.scene': { kind: 'template', placeholders: [] },
  'period.none.session': { kind: 'template', placeholders: [] },
  'period.partsJoin': { kind: 'join', placeholders: [] },
  'period.reset': { kind: 'template', placeholders: ['label', 'amount'] },
  'period.rest': { kind: 'template', placeholders: [] },
  'period.scene': { kind: 'template', placeholders: [] },
  'period.session': { kind: 'template', placeholders: [] },
  'period.shortRest': { kind: 'template', placeholders: [] },
  'period.subtitle.scene': { kind: 'template', placeholders: [] },
  'period.subtitle.session': { kind: 'template', placeholders: [] },
  'period.tokensCleared': { kind: 'template', placeholders: ['effects'] },
  'period.usesRefreshed': { kind: 'plural', placeholders: ['count'] },
  'report.ancestry': { kind: 'template', placeholders: ['ancestry', 'feature'] },
  'report.card.swap': { kind: 'template', placeholders: ['card', 'take'] },
  'report.card.vault': { kind: 'template', placeholders: ['card'] },
  'report.card.vaultPermanent': { kind: 'template', placeholders: ['card'] },
  'report.chatRoll': { kind: 'template', placeholders: ['label', 'result'] },
  'report.clear': { kind: 'template', placeholders: ['amount', 'resource'] },
  'report.countdown': { kind: 'template', placeholders: ['name', 'amount'] },
  'report.damageRoll': { kind: 'template', placeholders: ['result'] },
  'report.damageRollTyped': { kind: 'template', placeholders: ['damageType', 'result'] },
  'report.editDice': { kind: 'template', placeholders: ['result'] },
  'report.effect.afflicted': { kind: 'template', placeholders: ['effect'] },
  'report.effect.ended': { kind: 'template', placeholders: ['effect'] },
  'report.effect.gained': { kind: 'template', placeholders: ['effect'] },
  'report.effect.left': { kind: 'template', placeholders: ['effect'] },
  'report.effectEndedTitle': { kind: 'template', placeholders: [] },
  'report.entity.added': { kind: 'template', placeholders: ['name'] },
  'report.entity.addedStats': { kind: 'template', placeholders: ['name', 'stats'] },
  'report.entity.removed': { kind: 'template', placeholders: ['name'] },
  'report.entity.stat': { kind: 'template', placeholders: ['stat', 'amount'] },
  'report.entity.statJoin': { kind: 'join', placeholders: [] },
  'report.entity.updated': { kind: 'template', placeholders: ['name'] },
  'report.entity.updatedStats': { kind: 'template', placeholders: ['name', 'stats'] },
  'report.fear.clear': { kind: 'template', placeholders: ['amount'] },
  'report.fear.gain': { kind: 'template', placeholders: ['amount'] },
  'report.fear.set': { kind: 'template', placeholders: ['amount'] },
  'report.gain': { kind: 'template', placeholders: ['amount', 'resource'] },
  'report.grantSlots.hp': { kind: 'plural', placeholders: ['amount'] },
  'report.grantSlots.stress': { kind: 'plural', placeholders: ['amount'] },
  'report.literal.clear': { kind: 'template', placeholders: ['label', 'amount', 'resource'] },
  'report.literal.gain': { kind: 'template', placeholders: ['label', 'amount', 'resource'] },
  'report.literal.mark': { kind: 'template', placeholders: ['label', 'amount', 'resource'] },
  'report.literal.set': { kind: 'template', placeholders: ['label', 'resource', 'amount'] },
  'report.mark': { kind: 'template', placeholders: ['amount', 'resource'] },
  'report.mode.entered': { kind: 'template', placeholders: ['effect'] },
  'report.otherActor': { kind: 'template', placeholders: ['actor', 'line'] },
  'report.permanentHp.lose': { kind: 'plural', placeholders: ['amount'] },
  'report.poolUnchanged': { kind: 'template', placeholders: ['label', 'amount'] },
  'report.refreshUses': { kind: 'plural', placeholders: ['count', 'through'] },
  'report.restoreUse': { kind: 'template', placeholders: ['actor', 'name'] },
  'report.roll': { kind: 'template', placeholders: ['label', 'result'] },
  'report.rollModifier': { kind: 'template', placeholders: ['amount'] },
  'report.rollOutcome.fear': { kind: 'template', placeholders: [] },
  'report.rollOutcome.hope': { kind: 'template', placeholders: [] },
  'report.rollTotal': { kind: 'template', placeholders: ['before', 'after'] },
  'report.rolledDice': { kind: 'template', placeholders: ['dice', 'result'] },
  'report.scars.gain': { kind: 'plural', placeholders: ['amount'] },
  'report.scars.heal': { kind: 'plural', placeholders: ['amount'] },
  'report.set': { kind: 'template', placeholders: ['resource', 'amount'] },
  'report.sourceLine': { kind: 'template', placeholders: ['source', 'line'] },
  'report.spend': { kind: 'template', placeholders: ['amount', 'resource'] },
  'report.spent': { kind: 'template', placeholders: ['cost'] },
  'report.summoned': { kind: 'template', placeholders: ['count', 'name', 'label'] },
  'report.table': { kind: 'template', placeholders: ['result', 'text'] },
  'report.tableDice': { kind: 'template', placeholders: ['dice', 'result', 'text'] },
  'report.used': { kind: 'template', placeholders: [] },
  'report.usedLabel': { kind: 'template', placeholders: ['label'] },
  'rest.blocked.forageCarry': { kind: 'template', placeholders: [] },
  'rest.blocked.forageItem': { kind: 'template', placeholders: [] },
  'rest.blocked.forageMissing': { kind: 'template', placeholders: [] },
  'rest.blocked.forageOnce': { kind: 'template', placeholders: [] },
  'rest.completed': { kind: 'template', placeholders: [] },
  'rest.crafted': { kind: 'template', placeholders: ['source', 'item'] },
  'rest.forage.choose': { kind: 'template', placeholders: [] },
  'rest.forage.option': { kind: 'template', placeholders: ['source', 'item'] },
  'rest.forage.roll': { kind: 'template', placeholders: ['source', 'dice', 'result'] },
  'rest.inventoryAdded': { kind: 'template', placeholders: ['item'] },
  'rest.lineJoin': { kind: 'join', placeholders: [] },
  'rest.reroll.cleared': { kind: 'template', placeholders: ['actor', 'amount', 'resource'] },
  'rest.reroll.clearedNone': { kind: 'template', placeholders: ['resource'] },
  'rest.reroll.noImprovement': { kind: 'template', placeholders: [] },
  'rest.reroll.report': { kind: 'template', placeholders: ['actor', 'dice', 'before', 'rolled', 'kept'] },
  'rest.reroll.resource.armor': { kind: 'template', placeholders: [] },
  'rest.reroll.resource.hp': { kind: 'template', placeholders: [] },
  'rest.reroll.resource.stress': { kind: 'template', placeholders: [] },
  'rest.ruleLine': { kind: 'template', placeholders: ['title', 'lines'] },
  'rest.ruleTitle': { kind: 'template', placeholders: ['source', 'label'] },
  'rest.table.repeat': { kind: 'plural', placeholders: ['source', 'dice', 'result', 'count'] },
  'rest.table.result': { kind: 'template', placeholders: ['source', 'dice', 'result', 'text'] },
  'roll.blocked.comboDiceLimit': { kind: 'template', placeholders: [] },
  'roll.breakdown.advantage': { kind: 'template', placeholders: [] },
  'roll.breakdown.damage': { kind: 'template', placeholders: [] },
  'roll.breakdown.dice': { kind: 'plural', placeholders: ['dice'] },
  'roll.breakdown.disadvantage': { kind: 'template', placeholders: [] },
  'roll.breakdown.fearDie': { kind: 'template', placeholders: [] },
  'roll.breakdown.hopeDie': { kind: 'template', placeholders: [] },
  'roll.breakdown.modifier': { kind: 'template', placeholders: [] },
  'roll.breakdown.other': { kind: 'template', placeholders: [] },
  'roll.die.fear': { kind: 'template', placeholders: [] },
  'roll.die.hope': { kind: 'template', placeholders: [] },
  'roll.difficulty.failure': { kind: 'template', placeholders: ['difficulty'] },
  'roll.difficulty.success': { kind: 'template', placeholders: ['difficulty'] },
  'roll.edit.addedDice': { kind: 'template', placeholders: ['dice', 'result'] },
  'roll.edit.addedValue': { kind: 'template', placeholders: ['amount'] },
  'roll.edit.die.doubled': { kind: 'template', placeholders: ['index', 'before', 'after'] },
  'roll.edit.die.rerolled': { kind: 'template', placeholders: ['index', 'before', 'after'] },
  'roll.edit.die.set': { kind: 'template', placeholders: ['index', 'before', 'after'] },
  'roll.edit.dieBonus': { kind: 'template', placeholders: ['amount', 'die', 'before'] },
  'roll.edit.extraDieKept': { kind: 'template', placeholders: ['label', 'die', 'extra', 'before'] },
  'roll.edit.extraDieReplaced': { kind: 'template', placeholders: ['label', 'die', 'extra', 'before'] },
  'roll.edit.outcome.fear': { kind: 'template', placeholders: [] },
  'roll.edit.outcome.hope': { kind: 'template', placeholders: [] },
  'roll.edit.rerolledDuality': { kind: 'template', placeholders: ['die', 'before', 'after', 'result'] },
  'roll.edit.swapped': { kind: 'template', placeholders: [] },
  'roll.note.dice.doubled': { kind: 'template', placeholders: ['before', 'after'] },
  'roll.note.dice.rerolled': { kind: 'template', placeholders: ['before', 'after'] },
  'roll.note.dice.set': { kind: 'template', placeholders: ['before', 'after'] },
  'roll.note.dieBonus': { kind: 'template', placeholders: ['amount', 'die', 'before'] },
  'roll.note.extraDieReplaced': { kind: 'template', placeholders: ['die', 'extra', 'before'] },
  'roll.note.rerolledDuality': { kind: 'template', placeholders: ['die', 'before', 'after'] },
  'roll.outcome.crit': { kind: 'template', placeholders: [] },
  'roll.outcome.fear': { kind: 'template', placeholders: [] },
  'roll.outcome.hope': { kind: 'template', placeholders: [] },
  'roll.reloading.loaded': { kind: 'template', placeholders: ['dice', 'result', 'weapon'] },
  'roll.reloading.name': { kind: 'template', placeholders: [] },
  'roll.reloading.unloaded': { kind: 'template', placeholders: ['dice', 'result', 'weapon'] },
  'roll.title.dice': { kind: 'template', placeholders: [] },
  'roll.title.duality': { kind: 'template', placeholders: [] },
  'roll.title.reaction': { kind: 'template', placeholders: ['title'] },
  'roll.title.secret': { kind: 'template', placeholders: [] },
  'rollDialog.blocked.hostBrawlerRolls': { kind: 'template', placeholders: [] },
  'rollDialog.blocked.hostMatchingDice': { kind: 'template', placeholders: [] },
  'rollDialog.blocked.oneCombo': { kind: 'template', placeholders: [] },
  'share.badge.armorScore': { kind: 'template', placeholders: ['amount'] },
  'share.badge.consumable': { kind: 'template', placeholders: [] },
  'share.badge.counted': { kind: 'template', placeholders: ['label', 'value'] },
  'share.badge.gear': { kind: 'template', placeholders: [] },
  'share.badge.labelled': { kind: 'template', placeholders: ['label', 'value'] },
  'share.badge.magic': { kind: 'template', placeholders: [] },
  'share.badge.oneHanded': { kind: 'template', placeholders: [] },
  'share.badge.physical': { kind: 'template', placeholders: [] },
  'share.badge.primary': { kind: 'template', placeholders: [] },
  'share.badge.secondary': { kind: 'template', placeholders: [] },
  'share.badge.thresholds': { kind: 'template', placeholders: ['major', 'severe'] },
  'share.badge.twoHanded': { kind: 'template', placeholders: [] },
  'share.blocked.entryGone': { kind: 'template', placeholders: [] },
  'share.blocked.goldLimit': { kind: 'template', placeholders: [] },
  'share.blocked.noMore': { kind: 'template', placeholders: [] },
  'share.blocked.noRoom': { kind: 'template', placeholders: ['held', 'cap', 'qty'] },
  'share.compendium': { kind: 'template', placeholders: [] },
  'share.domainsJoin': { kind: 'join', placeholders: [] },
  'share.field.level': { kind: 'template', placeholders: [] },
  'share.field.recall': { kind: 'template', placeholders: [] },
  'share.field.spellcastTrait': { kind: 'template', placeholders: [] },
  'share.field.startingEvasion': { kind: 'template', placeholders: [] },
  'share.field.startingHp': { kind: 'template', placeholders: [] },
  'share.field.tier': { kind: 'template', placeholders: [] },
  'sheet.blocked.deathMask': { kind: 'template', placeholders: [] },
  'sheet.blocked.lockedHp': { kind: 'template', placeholders: ['effect'] },
  'sheet.blocked.permanentHp': { kind: 'template', placeholders: [] },
  'track.armor': { kind: 'plural', placeholders: [] },
  'track.companionStress': { kind: 'plural', placeholders: [] },
  'track.gold': { kind: 'plural', placeholders: [] },
  'track.hope': { kind: 'plural', placeholders: [] },
  'track.hp': { kind: 'plural', placeholders: [] },
  'track.permanentHp': { kind: 'plural', placeholders: [] },
  'track.scars': { kind: 'plural', placeholders: [] },
  'track.stress': { kind: 'plural', placeholders: [] },
};

const KEY = /^[a-z][A-Za-z0-9]*(?:\.[a-z0-9][A-Za-z0-9]*)*$/;

/** The problems of a texts file against `keys`; empty when it is valid. Mirrors `TextCatalog.problems` (same order and wording). */
export function textsFileProblems(file: unknown, keys: Readonly<Record<string, TextKeySpec>> = TEXT_KEYS): string[] {
  if (!file || typeof file !== 'object' || Array.isArray(file)) return ['must be a JSON object'];
  const object = file as Record<string, unknown>;
  const problems: string[] = [];
  if (object.format !== TEXTS_FORMAT) problems.push(`format must be "${TEXTS_FORMAT}"`);
  if (object.version !== TEXTS_VERSION) problems.push(`version must be ${TEXTS_VERSION}`);
  const texts = object.texts;
  if (!texts || typeof texts !== 'object' || Array.isArray(texts)) {
    problems.push('texts must be an object of keys and texts');
    return problems;
  }
  const values = texts as Record<string, unknown>;
  const expected = new Map<string, string>();
  for (const key of Object.keys(keys).sort(byCodeUnit)) {
    if (!KEY.test(key)) problems.push(`key "${key}" is not a dotted name`);
    if (keys[key].kind === 'plural') { expected.set(`${key}.one`, key); expected.set(`${key}.many`, key); } else expected.set(key, key);
  }
  for (const stored of Object.keys(values).sort(byCodeUnit)) if (!expected.has(stored)) problems.push(`unknown text "${stored}"`);
  for (const [stored, key] of expected) {
    const spec = keys[key];
    const value = values[stored];
    if (value === undefined) { problems.push(`missing text "${stored}"`); continue; }
    if (typeof value !== 'string') { problems.push(`text "${stored}" must be a string`); continue; }
    if (spec.kind !== 'join' && !value.trim()) problems.push(`text "${stored}" must not be empty`);
    for (const name of templatePlaceholders(value))
      if (spec.kind === 'join' || !spec.placeholders.includes(name)) problems.push(`text "${stored}" uses unknown placeholder {${name}}`);
  }
  return problems;
}

function byCodeUnit(a: string, b: string): number {
  return a < b ? -1 : a > b ? 1 : 0;
}

/** A validated texts file. */
export class TextCatalog {
  private constructor(private readonly texts: Readonly<Record<string, string>>, private readonly keys: Readonly<Record<string, TextKeySpec>>) {}

  /** Validates a parsed texts file against `keys` (the code's `TEXT_KEYS`); throws an Error naming `where` and every problem. */
  static from(file: unknown, where = 'texts.json', keys: Readonly<Record<string, TextKeySpec>> = TEXT_KEYS): TextCatalog {
    const problems = textsFileProblems(file, keys);
    if (problems.length) throw new Error(`The shared texts file ${where} is invalid: ${problems.join('; ')}`);
    return new TextCatalog({ ...(file as { texts: Record<string, string> }).texts }, keys);
  }

  /** A template key's text with its placeholders filled. */
  text(key: string, vars: TextVars = {}): string {
    return formatText(this.stored(key, 'template', key), vars);
  }

  /** A plural key's text for `n` (`.one` for exactly 1, `.many` otherwise), with its placeholders filled. */
  plural(key: string, n: number, vars: TextVars = {}): string {
    return formatText(this.stored(key, 'plural', `${key}.${n === 1 ? 'one' : 'many'}`), vars);
  }

  /** A join key's separator. */
  join(key: string): string {
    return this.stored(key, 'join', key);
  }

  private stored(key: string, kind: TextKind, stored: string): string {
    if (this.keys[key]?.kind !== kind) throw new Error(`Unknown ${kind} text key "${key}"`);
    return this.texts[stored];
  }
}

/** The host refused the texts file; `status` is its HTTP status (401 before login). */
export class TextsLoadError extends Error {
  constructor(message: string, readonly status: number) {
    super(message);
  }
}

/**
 * Loads the catalog folder's texts from the host (`GET /api/texts`). Rejects with an Error naming the problem when the host has no
 * texts file, cannot serve it or serves an invalid one.
 */
export async function loadTextCatalog(fetcher: (path: string) => Promise<Response> = path => fetch(path, { credentials: 'same-origin' })): Promise<TextCatalog> {
  const response = await fetcher(TEXTS_ROUTE);
  if (!response.ok) {
    let reason = `HTTP ${response.status}`;
    try { reason = (await response.json() as { error?: string }).error ?? reason; } catch { /* not JSON */ }
    throw new TextsLoadError(`Could not load the shared texts file: ${reason}`, response.status);
  }
  let file: unknown;
  try { file = await response.json(); } catch { throw new Error('The shared texts file is not valid JSON'); }
  return TextCatalog.from(file);
}

// Task TX2c: the texts in use. A page loads them once when it connects (`installHostTexts`, before it shows anything); tests and
// command-line tools install the shipped file (text-catalog-node.ts). Every shared phrase is read through these helpers; a lookup
// before the texts are loaded is an error, never a fallback to wording in code.
let active: TextCatalog | undefined;

/** Makes `catalog` the texts every shared phrase is read from. */
export function useTextCatalog(catalog: TextCatalog): void {
  active = catalog;
}

/** The texts in use; throws when none are loaded. */
export function textCatalog(): TextCatalog {
  if (!active) throw new Error('The shared texts file is not loaded');
  return active;
}

/** A template key's text from the texts in use. */
export function sharedText(key: string, vars: TextVars = {}): string {
  return textCatalog().text(key, vars);
}

/** A plural key's text for `n` from the texts in use. */
export function sharedPlural(key: string, n: number, vars: TextVars = {}): string {
  return textCatalog().plural(key, n, vars);
}

/** A join key's separator from the texts in use. */
export function sharedJoin(key: string): string {
  return textCatalog().join(key);
}

let loading: Promise<TextCatalog> | undefined;

/**
 * Task TX2c: loads the host's texts once per page (`GET /api/texts` through `fetcher`, normally `hostFetch`) and makes them the
 * texts in use. Called when a page connects, before it shows anything, so no roll ever waits for it.
 */
export function installHostTexts(fetcher: (path: string) => Promise<Response>): Promise<TextCatalog> {
  // Texts installed otherwise (tests, command-line tools) are the texts in use.
  if (active && !loading) return Promise.resolve(active);
  loading ??= loadTextCatalog(fetcher).then(catalog => { useTextCatalog(catalog); return catalog; },
    error => { loading = undefined; throw error; });
  return loading;
}

/**
 * `load` (normally `() => installHostTexts(fetcher)`), retried after a failure (a network blip, a host restart, a 500) with the
 * connection's backoff `delay` until it succeeds; `onRetry` hears each failure before the wait. A refusal before login (401) is not
 * retried: it rejects for the caller's login handling.
 */
export async function retryTexts(load: () => Promise<TextCatalog>, onRetry: (error: Error, attempt: number) => void,
  delay: (attempt: number) => number, wait: (ms: number) => Promise<void> = ms => new Promise(resolve => setTimeout(resolve, ms))): Promise<TextCatalog> {
  for (let attempt = 0; ; attempt++) {
    try {
      return await load();
    } catch (error) {
      if (error instanceof TextsLoadError && error.status === 401) throw error;
      onRetry(error as Error, attempt);
      await wait(delay(attempt));
    }
  }
}
