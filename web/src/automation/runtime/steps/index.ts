// The step handler table: one handler per step type of the schema. The mapped type makes it exhaustive, so a step type
// added to `Step` does not compile until it has a handler here (see "Add a step type" in docs/DEVELOPMENT.md).

import type { RuntimeValue } from '../../evaluate';
import type { Step } from '../../schema';
import type { Frame } from '../context';
import type { Execution } from '../execution';
import { borrowCardStep, deathMoveStep, helpAllyStep, moveCardStep, replaceAncestryStep, transformStep } from './character';
import { chooseStep, requestAmountStep, selectDiceStep, selectEntitiesStep, selectTargetsStep } from './choices';
import { branchStep, callStep, declarationStep, forEachStep, handlerStep, letStep, requireStep } from './control';
import { chatRollStep, damageDiceStep, damageRollStep, editDiceStep, repostRollStep, rerollRestDieStep, rollStep, tableStep } from './dice';
import { applyEffectStep, clearModeStep, removeEffectStep, setModeStep } from './effects';
import { createEntityStep, removeEntityStep, summonEntitiesStep, updateEntityStep } from './entities';
import { emitDeclaration, restConfigStep, unsupportedStep } from './pipeline';
import { reportStep, startCountdownStep } from './report';
import { requestChatRollStep, requestDamageStep, requestRollStep } from './requests';
import { changeFearStep, changeStep, consumeItemStep, gainItemStep, refreshUsesStep, restoreUseStep, setStateStep, spendStep, useStep } from './resources';

/** Runs one step of type `T` in `frame`; its result is what the step binds with `as` (undefined: nothing). */
export type StepHandler<T extends Step['type'] = Step['type']> = (ex: Execution, frame: Frame, step: Extract<Step, { type: T }>,
  path: string) => RuntimeValue | undefined | Promise<RuntimeValue | undefined>;

/** Every step type with its handler. */
export type StepHandlers = { readonly [T in Step['type']]: StepHandler<T> };

export const STEP_HANDLERS: StepHandlers = {
  // Declarations and control flow
  resource: declarationStep, bindPool: declarationStep, counter: declarationStep, state: declarationStep,
  require: requireStep, let: letStep, branch: branchStep, forEach: forEachStep, call: callStep, handler: handlerStep,
  // Resources, counters, state and inventory
  setState: setStateStep, spend: spendStep, change: changeStep, changeFear: changeFearStep, use: useStep,
  consumeItem: consumeItemStep, gainItem: gainItemStep, refreshUses: refreshUsesStep, restoreUse: restoreUseStep,
  // Dice
  roll: rollStep, damageDice: damageDiceStep, chatRoll: chatRollStep, damageRoll: damageRollStep, table: tableStep,
  editDice: editDiceStep, repostRoll: repostRollStep, rerollRestDie: rerollRestDieStep,
  // Rolls the roll owner makes
  requestRoll: requestRollStep, requestChatRoll: requestChatRollStep, requestDamage: requestDamageStep,
  // Player choices
  choose: chooseStep, selectTargets: selectTargetsStep, selectEntities: selectEntitiesStep, selectDice: selectDiceStep,
  requestAmount: requestAmountStep,
  // Effects and modes
  applyEffect: applyEffectStep, removeEffect: removeEffectStep, setMode: setModeStep, clearMode: clearModeStep,
  // Entities
  createEntity: createEntityStep, updateEntity: updateEntityStep, removeEntity: removeEntityStep, summonEntities: summonEntitiesStep,
  // Core-resolved character changes
  transform: transformStep, borrowCard: borrowCardStep, moveCard: moveCardStep, replaceAncestry: replaceAncestryStep,
  helpAlly: helpAllyStep, deathMove: deathMoveStep,
  // Text
  report: reportStep, startCountdown: startCountdownStep,
  // Pipeline declarations, emitted with their values evaluated
  restConfig: restConfigStep, modify: emitDeclaration, grant: emitDeclaration, experienceCost: emitDeclaration,
  outgoingDamage: emitDeclaration, experienceRefund: emitDeclaration, rollModifier: emitDeclaration, rollOutcome: emitDeclaration,
  rollTrait: emitDeclaration, rollDifficulty: emitDeclaration, dualityDice: emitDeclaration, adjustDamage: emitDeclaration,
  damageGate: emitDeclaration, damageRules: emitDeclaration, weaponProfile: emitDeclaration, generatedWeapon: emitDeclaration,
  rollReward: emitDeclaration, reloading: emitDeclaration, weaponRestriction: emitDeclaration, attach: emitDeclaration,
  tokenLight: emitDeclaration, tokenMovement: emitDeclaration, tokenAppearance: emitDeclaration, counterMax: emitDeclaration, entityPool: emitDeclaration,
  helpDie: emitDeclaration, helpExperiences: emitDeclaration, helpEvasion: emitDeclaration, form: emitDeclaration,
  formWaiver: emitDeclaration, tagTeamBonus: emitDeclaration, tagTeamWay: emitDeclaration,
  // Declarations only the sheet or the host reads; no run supports them
  companion: unsupportedStep, companionTraining: unsupportedStep, companionIntercept: unsupportedStep,
  unarmoredBase: unsupportedStep, creation: unsupportedStep, ignoreWeaponBurden: unsupportedStep,
};
