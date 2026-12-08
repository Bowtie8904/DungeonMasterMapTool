// Automation workflow runtime. Contract: docs/AUTOMATION_V2_SCHEMA.md, "Runtime".
// Executes statically validated rules against a staged copy of the workflow state. Nothing is written to the caller's state:
// a completed run returns the staged state and an operation log for the owner to commit.
//
// Layout: context.ts (data model and frames), pools.ts (shared pool resolution), events.ts (event scopes and roll triggers),
// execution.ts (one staged run), steps/ (one handler per step type, registered in steps/index.ts), passive.ts (passive
// rules and stat folding) and api.ts (entry points). This module is the public API.

export { MAX_DICE, MAX_SIDES, CANCELLED, characterAncestry, counterMaxima, counterOverride, entityPoolSteps, formSteps,
  type AmountRequest, type BorrowChoice, type BorrowRequest, type ChatRollRequest, type ChoiceRequest, type DamageRequest,
  type DiceRequest, type EntityRequest, type HandlerApi, type Interactions, type NestedRuns, type Operation, type PartyMember,
  type RegisteredHandler, type RollDice, type RollRequest, type RunSegment, type RuntimeContext, type RuntimeDiagnostic, type RuntimeEvent,
  type RuntimeResult, type RuntimeSource, type SummonPool, type SummonRequest, type TargetRequest, type WorkflowState } from './context';
export { groupMembers, isSourcePoolKey, poolDeclarations, poolDefinitionByKey, poolUnavailable, resolvePool, sourcePoolKey,
  sourcePoolLabel, type GroupMember, type PoolDefinition } from './pools';
export { eventRules, eventValue, rollMatches, type RollMeta } from './events';
export { availableActions, counterUses, evaluateExpression, periodResourceResets, resourceCapacity, ruleBindings, ruleChoice,
  ruleCollect, ruleCondition, ruleReport, ruleValue, runRule, sharedPoolInitials, summonPools, summonUnavailable, watchTransitions,
  type PeriodResourceResets } from './api';
export { collectPassive, collectPassiveRollModifiers, collectPassiveStats, type PassiveRollModifier } from './passive';
export { cryptoDice, cryptoDie, dieByDie, plainRoll, replayDice, type RolledDice } from './steps/dice';
export { fillBoundTexts } from './steps/effects';
export { summonProblem } from './steps/entities';
export { literalTrackLine } from './steps/resources';
/** Defined beside the other rule classes in validate (the required texts depend on it). */
export { isPassiveRollModifier } from '../validate';
