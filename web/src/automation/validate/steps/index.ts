// The step validator table: one validator per step type of the schema, grouped like the runtime's step handlers
// (runtime/steps/). The mapped type makes it exhaustive, so a step type added to `Step` does not compile until it has a
// validator here (see "Add a step type" in docs/DEVELOPMENT.md).

import type { Step, ValueType } from '../../schema';
import type { Context, StepPlace } from '../scope';
import type { Checker } from '../checker';
import { checkBorrowCard, checkDeathMove, checkHelpAlly, checkMoveCard, checkReplaceAncestry, checkTransform } from './character';
import { checkChoose, checkRequestAmount, checkSelectDice, checkSelectEntities, checkSelectTargets } from './choices';
import { checkBranch, checkCall, checkDeclaration, checkForEach, checkHandler, checkLet, checkRequire } from './control';
import { checkChatRoll, checkDamageDice, checkDamageRoll, checkEditDice, checkRepostRoll, checkRoll, checkTable } from './dice';
import { checkClearMode, checkEffectStep, checkRemoveEffect } from './effects';
import { checkCreateEntity, checkRemoveEntity, checkSummonEntities, checkUpdateEntity } from './entities';
import { checkAdjustDamage, checkAttach, checkCompanion, checkCompanionIntercept, checkCompanionTraining, checkCounterMax,
  checkCreationDeclaration, checkDamageGate, checkDamageRules, checkDualityDice, checkEntityPool, checkExperienceCost,
  checkExperienceRefund, checkForm, checkFormWaiver, checkGeneratedWeapon, checkGrant, checkHelpMarker, checkModify,
  checkOutgoingDamage, checkReloading, checkRestConfig, checkRollDifficulty, checkRollModifier, checkRollReward, checkRollTrait,
  checkTagTeamMarker, checkTokenMarker, checkUnarmoredBase, checkWeaponProfile, checkWeaponRestriction } from './pipeline';
import { checkReport, checkStartCountdown } from './report';
import { checkRequestChatRoll, checkRequestDamage, checkRequestRoll } from './requests';
import { checkChangeFear, checkConsumeItem, checkSetState, checkSpendOrChange, checkUse } from './resources';

/**
 * Checks one step of type `T` at JSON Pointer `at` beyond its JSON Schema shape and its placement (`Validator.allowed`), and
 * returns the type its `as` binding gets (nothing: the step binds no value).
 */
export type StepValidator<T extends Step['type'] = Step['type']> = (v: Checker, step: Extract<Step, { type: T }>, at: string,
  context: Context, place: StepPlace) => ValueType | undefined | void;

/** Every step type with its validator. */
export type StepValidators = { readonly [T in Step['type']]: StepValidator<T> };

/** A step whose shape (the JSON Schema) and placement are all there is to check. */
const NO_CHECKS = (): undefined => undefined;

export const STEP_VALIDATORS: StepValidators = {
  // Declarations and control flow
  resource: checkDeclaration, bindPool: checkDeclaration, counter: checkDeclaration, state: checkDeclaration,
  require: checkRequire, let: checkLet, branch: checkBranch, forEach: checkForEach, call: checkCall, handler: checkHandler,
  // Resources, counters, state and inventory
  setState: checkSetState, spend: checkSpendOrChange, change: checkSpendOrChange, changeFear: checkChangeFear, use: checkUse,
  consumeItem: checkConsumeItem, gainItem: NO_CHECKS, refreshUses: NO_CHECKS, restoreUse: NO_CHECKS,
  // Dice
  roll: checkRoll, damageDice: checkDamageDice, chatRoll: checkChatRoll, damageRoll: checkDamageRoll, table: checkTable,
  editDice: checkEditDice, repostRoll: checkRepostRoll, rerollRestDie: NO_CHECKS,
  // Rolls the roll owner makes
  requestRoll: checkRequestRoll, requestChatRoll: checkRequestChatRoll, requestDamage: checkRequestDamage,
  // Player choices
  choose: checkChoose, selectTargets: checkSelectTargets, selectEntities: checkSelectEntities, selectDice: checkSelectDice,
  requestAmount: checkRequestAmount,
  // Effects and modes
  applyEffect: checkEffectStep, setMode: checkEffectStep, removeEffect: checkRemoveEffect, clearMode: checkClearMode,
  // Entities
  createEntity: checkCreateEntity, updateEntity: checkUpdateEntity, removeEntity: checkRemoveEntity, summonEntities: checkSummonEntities,
  // Core-resolved character changes
  transform: checkTransform, borrowCard: checkBorrowCard, moveCard: checkMoveCard, replaceAncestry: checkReplaceAncestry,
  helpAlly: checkHelpAlly, deathMove: checkDeathMove,
  // Text
  report: checkReport, startCountdown: checkStartCountdown,
  // Pipeline declarations
  restConfig: checkRestConfig, modify: checkModify, grant: checkGrant, experienceCost: checkExperienceCost,
  outgoingDamage: checkOutgoingDamage, experienceRefund: checkExperienceRefund, rollModifier: checkRollModifier, rollOutcome: NO_CHECKS,
  rollTrait: checkRollTrait, rollDifficulty: checkRollDifficulty, dualityDice: checkDualityDice, adjustDamage: checkAdjustDamage,
  damageGate: checkDamageGate, damageRules: checkDamageRules, weaponProfile: checkWeaponProfile, generatedWeapon: checkGeneratedWeapon,
  rollReward: checkRollReward, reloading: checkReloading, weaponRestriction: checkWeaponRestriction, attach: checkAttach,
  tokenLight: checkTokenMarker, tokenMovement: checkTokenMarker, tokenAppearance: checkTokenMarker, counterMax: checkCounterMax, entityPool: checkEntityPool,
  helpDie: NO_CHECKS, helpExperiences: checkHelpMarker, helpEvasion: checkHelpMarker, form: checkForm, formWaiver: checkFormWaiver,
  tagTeamBonus: checkTagTeamMarker, tagTeamWay: checkTagTeamMarker,
  // Declarations only the sheet or the host reads
  companion: checkCompanion, companionTraining: checkCompanionTraining, companionIntercept: checkCompanionIntercept,
  unarmoredBase: checkUnarmoredBase, creation: checkCreationDeclaration, ignoreWeaponBurden: checkCreationDeclaration,
};
