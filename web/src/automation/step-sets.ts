// Step and dice-operation types grouped by where a rule may use them, shared by the validator (validate/) and the runtime's
// defensive mirror of its context rules (runtime/execution.ts).

/** Declarations and settings that belong in passive rules; a passive run skips them unevaluated. */
export const PASSIVE_ONLY_STEPS: ReadonlySet<string> = new Set(['resource', 'bindPool', 'counter', 'state', 'modify', 'experienceRefund',
  'damageRules', 'weaponProfile', 'generatedWeapon', 'weaponRestriction', 'reloading', 'attach', 'restConfig', 'deathMove', 'tokenLight',
  'tokenMovement', 'tokenAppearance', 'counterMax', 'entityPool', 'helpDie', 'helpExperiences', 'helpEvasion', 'tagTeamBonus', 'tagTeamWay', 'form',
  'formWaiver']);

/**
 * Declarations the host and the sheet read from a source without running its rules. The validator confines them to passive rules
 * like `PASSIVE_ONLY_STEPS`; the runtime never sees them in a validated rule and does not list them.
 */
export const READ_ONLY_DECLARATION_STEPS: ReadonlySet<string> = new Set(['companion', 'companionTraining', 'unarmoredBase', 'creation',
  'ignoreWeaponBurden']);

/** The control steps a passive rule runs besides its declarations. */
export const PASSIVE_CONTROL_STEPS: ReadonlySet<string> = new Set(['grant', 'let', 'branch', 'forEach', 'call']);

/**
 * Steps a claim rule may run: the claimant's sheet runs a rule of another character's source, so it changes only the claimant's own
 * tracks and effects, never the source's state, pools or the posted roll.
 */
export const CLAIM_STEPS: ReadonlySet<string> = new Set(['spend', 'change', 'applyEffect', 'removeEffect', 'report', 'roll', 'let',
  'branch', 'forEach', 'call', 'require', 'requestAmount', 'choose']);

/**
 * `dualityDice` operations of a before-roll rule. `extraDie` is in neither set: before a roll it adds a die of `size`, after a roll
 * the host rolls an extra Hope or Fear die.
 */
export const BEFORE_ROLL_DICE: ReadonlySet<string> = new Set(['advantage', 'disadvantage', 'ignoreDisadvantage', 'advantageDie',
  'disadvantageDie', 'replaceDie', 'helperDie']);

/** `dualityDice` operations of an after-roll rule. */
export const AFTER_ROLL_DICE: ReadonlySet<string> = new Set(['bonus', 'swap', 'reroll', 'repeat']);
