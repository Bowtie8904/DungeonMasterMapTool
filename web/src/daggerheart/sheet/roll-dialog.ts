// The roll dialog of the character sheet: advantage, Experience spend, the roll options of the roll and, for a damage
// roll, the weapon's damage with its critical and the options' outgoing-damage settings. It builds the roll request and
// hands it to the sheet's sender; options commit only after the roll was sent.
import { signed } from '../../core/util/format';
import { closeDialog, el, hideDialog, openDialog, showDialog } from '../../core/dom';
import { choiceField } from '../../core/choice';
import { damageTypeChoice } from '../game-choice';
import { noticeDialog } from '../../dialogs';
import type { RollContribution } from '../../protocol';
import { replayDice, type NestedRuns, type RolledDice } from '../../automation/runtime';
import { rollFaces } from '../../dice3d/physical-roll';
import { type Advantage, type CharacterSheet, type Experience, type TraitName, type Weapon, TRAIT_ORDER, dualityExpression } from '../data';
import { type ExperienceCost, type RollBonus, activeFeatures, criticalBonus, damageContributions, damagePool, damageRollFormula, derivedStats,
  EXPERIENCE_ROLL_TAG, experienceModifier, experienceResource, experienceRefundResult, experienceRefundSides, maximizableDamageDice, maximizeDamageDie, payExperience, replacedExperience,
  rollBonus, rollCostBlocker, rollOptionSourceIndex, rollTargets, signedDice, thrownRefundRoll, traitContributions, unflooredProficiency, weaponDamageRules } from '../engine';
import { comboDie } from '../brawler';
import { rollSourceFor } from '../roll-source';
import { sourceInstances } from '../automation-state';
import { addHelperDice } from '../help-ally';
import { sharedJoin, sharedText } from '../text-catalog';
import { addRollParts, type ModifierPart, type RollPanel, type RollStage } from './roll-panel';
import { usedOption } from '../automation/used-options';
import { experiencePicker } from './experience-picker';
import { rollOptionTag } from './automation-context';
import type { SheetRollInput } from '../sheet-roll-event';
import type { RollRequest } from './sheet-bus';

/**
 * A roll dialog's panel factory. `rollInput` describes the roll (tags and roll source) so the dialog recomputes
 * its roll bonus, including passive roll modifiers, for the same roll the panel evaluates.
 */
export type RollPanelFactory = ((tags: string[]) => RollPanel | undefined) & { rollInput?: (tags: string[]) => Pick<SheetRollInput, 'tags' | 'rollSource'> };
export type RollPanelSetup = RollPanelFactory & { rollInput: (tags: string[]) => Pick<SheetRollInput, 'tags' | 'rollSource'> };

/**
 * What an action needs from the damage dialog it opens: to hear when the dialog closes, to have the action's cost and blocker
 * enforced in it, and to have the dialog's options join the action (`nested`) so they commit with it as one batch.
 */
export interface DamageDialogHooks { onClose?: () => void; pending?: PendingAction; nested?: NestedRuns }

/**
 * An action a damage dialog pays for once its roll is sent: the action's cost beside the selected options', and why the action can
 * no longer run. `recheck` re-reads the sheet (the dialog stays open while it changes) and refreshes `cost` and `blocker`.
 */
export interface PendingAction { cost(): Record<string, number>; blocker(): string | undefined; recheck(): Promise<string | undefined>;
  /**
   * Called once the roll was sent and the dialog's options joined the action: the action goes on and commits its cost (with
   * the joined options) in the background. The dialog never waits for that commit and does not call this for an unsent roll.
   */
  sent?(): void }

/** The roll dialog's preview of a duality roll's modifier and extra dice. */
function previewModifier(modifier: string, dice: string[]): string {
  return dice.length ? sharedText('rollDialog.preview.extraDice', { modifier, dice: dice.join(sharedJoin('rollDialog.preview.diceJoin')) })
    : sharedText('rollDialog.preview.modifier', { modifier });
}

/** The breakdown label of a spent Experience (a companion's, doubled by Adept). */
function experienceLabelText(name: string, companion: boolean, adept: boolean): string {
  const label = sharedText(companion ? 'roll.breakdown.companionExperience' : 'roll.breakdown.experience', { name });
  return adept ? sharedText('roll.breakdown.adeptDoubled', { label }) : label;
}

/**
 * The roll's chosen Experiences, each with its modifier: a cost replacement applies to one of them (see
 * {@link replacedExperience}) and multiplies its modifier.
 */
function experienceUses(chosen: readonly Experience[], replacements: readonly ExperienceCost[]) {
  const replaced = replacedExperience(chosen.map(experience => experience.mod), replacements);
  return chosen.map((experience, i) => {
    const replacement = i === replaced ? replacements : [];
    return { experience, replacement, modifier: experienceModifier(experience.mod, replacement) };
  });
}

/** What {@link openRollDialog} rolls and where the roll goes. */
export interface RollDialogOptions {
  /** The element the dialog is appended to. */
  host: HTMLElement;
  character: CharacterSheet;
  label: string;
  trait: RollContribution[];
  bonus: RollBonus;
  onRoll: (r: RollRequest) => boolean | Promise<boolean>;
  onSent: () => void;
  targets: string[];
  /** Makes it a damage roll of this weapon. */
  weapon?: Weapon;
  actionWeapon?: Weapon;
  critical?: boolean;
  proficiencyBonus?: number;
  halfProficiency?: boolean;
  v2?: RollPanelFactory;
  onClose?: () => void;
  lockRequestedReaction?: boolean;
  v2Pending?: PendingAction;
  /** Entries the roll always adds after its own bonus, whatever options are chosen (a Group Action Roll's supporters). */
  fixedContributions?: readonly RollContribution[];
  /** The player picks the roll's trait in the dialog (a potion brewing roll); it starts on `trait`'s. */
  traitChoice?: true;
}

/** Small modal: advantage and Experience spend; posts the duality roll to the chat. */
export function openRollDialog(options: RollDialogOptions): void {
  const { host, character: c, label, trait, onRoll, onSent, targets, weapon, actionWeapon, critical = false,
    proficiencyBonus = 0, halfProficiency = false, v2, onClose, lockRequestedReaction = false, v2Pending, fixedContributions = [],
    traitChoice } = options;
  /** The roll bonus with the fixed entries added (every recomputed bonus gets them again). */
  const withFixed = (b: RollBonus): RollBonus => fixedContributions.length ? { ...b,
    value: b.value + fixedContributions.reduce((n, part) => n + Number(part.expression), 0),
    names: [...b.names, ...fixedContributions.map(part => part.label)], contributions: [...b.contributions, ...fixedContributions] } : b;
  let bonus = withFixed(options.bonus);
  const mod = trait.reduce((n, s) => n + Number(s.expression), 0);
  let reaction = targets.includes('reaction');
  const canChooseReaction = !lockRequestedReaction && !weapon && !targets.includes('attack') && targets.some((target) => target.startsWith('trait:'));
  const currentTargets = () => weapon ? targets : rollTargets(targets, reaction);
  let advantage = '0';
  const advButtons = [['1', sharedText('rollDialog.advantage', { die: 6 }), 'adv'], ['0', sharedText('rollDialog.normal'), 'norm'],
    ['-1', sharedText('rollDialog.disadvantage', { die: 6 }), 'dis']].map(([v, t, cls]) => {
    const b = el('button', { type: 'button', class: `dh-adv-btn ${cls}` }, t);
    b.addEventListener('click', () => { advantage = v; advButtons.forEach((x) => x.classList.toggle('on', x === b)); update(); });
    b.classList.toggle('on', v === advantage);
    return b;
  });
  const adv = el('div', { class: 'dh-adv', role: 'group', ariaLabel: sharedText('rollDialog.rollWith') }, ...advButtons);
  const ownAdvantage = el('input', { type: 'checkbox', ariaLabel: sharedText('rollDialog.ownAdvantageAria') });
  ownAdvantage.addEventListener('change', () => { suggest(true); update(); });
  const ownAdvantageRow = el('label', { class: 'dh-roll-option' }, ownAdvantage, sharedText('rollDialog.ownAdvantage'));
  let dialog: HTMLDialogElement | undefined;
  let sending = false;
  /** The Experience refund dice this dialog threw, replayed when a send is tried again. */
  const refundDice: RolledDice[] = [];
  let v2Panel: RollPanel | undefined;
  const v2Pools = () => v2Panel?.damagePools() ?? [];
  const crit = el('input', { type: 'checkbox' });
  crit.checked = critical;
  /**
   * Damage settings of the selected options (`outgoingDamage`): applied to a damage roll, carried by an attack roll. A
   * critical-only setting applies while the dialog's critical hit is set.
   */
  const v2Outgoing = () => (v2Panel?.outgoing() ?? []).filter(setting => !setting.critical || crit.checked);
  /** Option tags a weapon damage roll carries for the selected outgoing-damage options whose source reads them. */
  const damageOptionTags = () => [...new Set(v2Outgoing().flatMap(s => s.tag ? [s.tag] : []))];
  /** Selected options that start a Combo Strike: only one Combo cost can be chosen. */
  const combos = () => v2Outgoing().filter(s => s.combo).length;
  const close = () => { if (!sending) closeDialog(dialog); };
  const go = el('button', { class: 'primary', type: 'button' }, sharedText('rollDialog.go'));
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const error = el('div', { class: 'error', role: 'alert' });
  /** The trait the player picked in the dialog (`traitChoice`), which replaces the roll's own. */
  let pickedTrait: TraitName | undefined;
  /** The trait that replaces the roll's own: the first selected option's `rollTrait`, else the picked one. */
  const chosenRollTrait = (): TraitName | undefined => v2Panel?.rollTrait()?.trait as TraitName | undefined ?? pickedTrait;
  const currentTrait = () => {
    const chosen = chosenRollTrait();
    return chosen ? traitContributions(c, chosen) : trait;
  };
  const effectiveTargets = () => {
    const chosen = chosenRollTrait();
    return !chosen ? currentTargets() : [...currentTargets().filter(t => !t.startsWith('trait:')), `trait:${chosen}`];
  };
  const currentMod = () => currentTrait().reduce((n, s) => n + Number(s.expression), 0);
  const combined = () => chosenRollTrait()
    ? withFixed(rollBonus(c, effectiveTargets(), actionWeapon, false, v2?.rollInput?.(effectiveTargets()))) : bonus;
  /** The roll's bonus with the selected options' parts after it, in sheet source order. */
  const orderedBonus = (b: RollBonus, modern: readonly ModifierPart[] = []): RollBonus => {
    const instances = sourceInstances(c);
    const parts = [
      ...modern.map(part => ({
        rank: rollOptionSourceIndex(c, currentTargets(), {
          key: instances.find(source => source.key === part.source.key)?.legacyKey ?? part.source.key,
          automation: part.source.automation,
        }), contribution: part.contribution, dice: part.dice,
      })),
    ].sort((a, b) => a.rank - b.rank);
    return { ...b, contributions: [...b.contributions, ...parts.map(part => part.contribution)],
      dice: [...b.dice, ...parts.flatMap(part => part.dice)] };
  };
  const selectedOptionTags = (staged?: RollStage): string[] => {
    const instances = sourceInstances(c);
    const modern = (staged?.options ?? []).flatMap(option => {
      const key = instances.find(source => source.key === option.source.key)?.legacyKey;
      // Options of cards, items and effects; a feature's option too when a rule of it reads the tag.
      const tag = key ? rollOptionTag(c, option.source, option.optionId) : undefined;
      return key && tag ? [{ rank: rollOptionSourceIndex(c, currentTargets(), { key, automation: option.source.automation }), tag }] : [];
    });
    return modern.sort((a, b) => a.rank - b.rank).map(item => item.tag);
  };
  const suggest = (preserveOwn = false) => {
    const v2Balance = v2Panel?.votes().balance ?? 0;
    // A helper die votes for advantage but is not the roller's own advantage die.
    const v2Own = v2Balance - (v2Panel?.votes().helpers ?? 0);
    const ownSources = v2Own > 0 ? 1 : 0;
    if (!preserveOwn) ownAdvantage.checked = ownSources > 0;
    const balance = v2Balance + (preserveOwn && ownAdvantage.checked && !ownSources ? 1 : 0);
    advantage = String(balance > 0 ? 1 : balance < 0 ? -1 : 0);
    advButtons.forEach((button, i) => button.classList.toggle('on', ['1', '0', '-1'][i] === advantage));
  };
  const blocker = () => {
    if (combos() > 1) return sharedText('rollDialog.blocked.oneCombo');
    // A half-Proficiency roll (Glancing Blow) cannot start a multi-target run: the host refuses its Deathrun option there,
    // and the run's tag and unfloored Proficiency do not survive the half-Proficiency damage path.
    const halfRun = halfProficiency ? v2Outgoing().find(s => s.minimumProficiency === 0 || s.tag) : undefined;
    if (halfRun) return sharedText('rollDialog.blocked.halfProficiency', { label: halfRun.label });
    const v2Blocker = v2Panel?.blocker([]);
    if (v2Blocker) return v2Blocker;
    if (weapon && maximizing() && !maximizableDamageDice(damageText(combined()).text).length)
      return sharedText('rollDialog.blocked.noMaximizable');
    if (v2Pending) {
      const changed = v2Pending.blocker();
      if (changed) return changed;
    }
    // The roll's own costs: the Experience spend, the options' track costs and the cost of the action this roll belongs to.
    return rollCostBlocker(c, otherCosts(), chosenExperiences().length, v2Panel?.experiences());
  };
  /** The roll's own track costs besides its Experiences: the selected options' and the cost of the action it belongs to. */
  const otherCosts = (): Record<string, number> => {
    const costs: Record<string, number> = {};
    for (const part of v2Panel?.costs() ?? []) if ('track' in part.pool && part.pool.actor === 'self')
      costs[part.pool.track] = (costs[part.pool.track] ?? 0) + part.amount;
    for (const [res, n] of Object.entries(v2Pending?.cost() ?? {})) costs[res] = (costs[res] ?? 0) + n;
    return costs;
  };
  const experiences = experiencePicker({
    experiences: targets.includes('companion') ? c.companion?.experienceStats ?? [] : c.experiences,
    companion: targets.includes('companion'),
    offersReplacement: () => !!v2Panel?.offersExperience(),
    replacements: () => v2Panel?.experiences() ?? [],
    hopeAvailable: () => c.hope.on - (otherCosts().hope ?? 0),
    onChange: () => update(),
  });
  /** A damage roll uses no Experience. */
  const chosenExperiences = () => weapon ? [] : experiences.chosen();
  const preview = el('div', { class: 'muted' });
  /** A selected option maximizes a damage die: it reports the die its row chose. */
  const maximizing = () => v2Outgoing().some(s => s.maximizeDie);
  const maximizedDie = () => {
    const chosen = Number(v2Outgoing().find(s => s.maximizeDie)?.maximize);
    // A panel built without the dialog's weapon has no Damage die control; use the first die, which every control defaults to.
    return Number.isFinite(chosen) ? chosen : maximizableDamageDice(damageText(combined()).text)[0]?.index ?? 0;
  };
  const baseProficiency = () => halfProficiency ? Math.ceil(derivedStats(c).proficiency / 2) : derivedStats(c).proficiency;
  const proficiencyExtra = () => (halfProficiency ? baseProficiency() - derivedStats(c).proficiency : proficiencyBonus)
    + v2Outgoing().reduce((n, s) => n + (s.proficiency ?? 0), 0)
    // An option with `minimumProficiency: 0` scales by the unfloored Proficiency (Deathrun's floor of 0).
    + (v2Outgoing().some(s => s.minimumProficiency === 0) ? unflooredProficiency(c) - derivedStats(c).proficiency : 0);
  const magicDamage = () => v2Outgoing().some(s => s.magic);
  const damageType = damageTypeChoice(sharedText('rollDialog.damageTypeAria'), weapon?.damageType === 'magic' ? 'magic' : 'physical', undefined,
    { physical: sharedText('rollDialog.damageType.physical'), magic: sharedText('rollDialog.damageType.magic') });
  // The physical/magic choice of an active passive `damageRules typeChoice`.
  const otherworldly = () => !!weapon && !!v2Panel?.damageTypeChoice();
  const damageTypeField = choiceField(sharedText('rollDialog.damageTypeLabel'), damageType, 'dh-roll-field');
  damageTypeField.hidden = !otherworldly();
  const damageText = (b: RollBonus) => {
    const base = damageContributions(c, weapon!, b, proficiencyExtra(), v2Pools())
      .map(part => part.expression.replace(/^0\+|^\+/, '')).filter(expression => expression !== '0')
      .join('+').replace(/\+-/g, '-') || '0';
    const extra = crit.checked ? criticalBonus(base) : 0;
    return { base, extra, text: extra ? `${base}+${extra}` : base };
  };
  const damageParts = (b: RollBonus) => {
    const contributions: RollContribution[] = [...damageContributions(c, weapon!, b, proficiencyExtra(), v2Pools()), ...(damageText(b).extra ? [{ label: sharedText('roll.breakdown.criticalHit'), expression: String(damageText(b).extra) }] : [])];
    // A Proficiency option whose source reads its tag tags the weapon dice it scales (the first contribution), so the
    // source's after-roll rules can tell those dice apart (`event.roll.dice[].option`).
    const scaling = v2Outgoing().find(s => s.tag && s.proficiency);
    if (scaling && contributions[0] && !contributions[0].option) contributions[0] = { ...contributions[0], option: scaling.tag };
    let expression = damageText(b).text;
    if (maximizing()) {
      const index = maximizedDie();
      expression = maximizeDamageDie(expression, index);
      let offset = 0;
      for (const part of contributions) {
        const count = [...part.expression.matchAll(/(\d*)d\d+(?:kh\d+)?/gi)].reduce((n, match) => n + Number(match[1] || 1), 0);
        if (index >= offset && index < offset + count) {
          const sides = maximizableDamageDice(part.expression).find(die => die.index === index - offset)?.sides;
          part.expression = maximizeDamageDie(part.expression, index - offset);
          // The note names the option that maximized the die (its shown name), with the shared impact.
          const maximizer = v2Outgoing().find(s => s.maximizeDie);
          part.notes = [...(part.notes ?? []), { label: maximizer?.maximizeLabel ?? '', impact: sharedText('damage.note.maximizedDie') }];
          // On dice an option tags, the maximized die stays a die of the roll (at its maximum).
          if (part.option && sides) part.maximized = [...part.maximized ?? [], sides];
          break;
        }
        offset += count;
      }
    }
    return damageRollFormula(expression, contributions,
      v2Outgoing().flatMap(s => s.multiplier === 2 && s.doubled !== undefined ? [{ label: s.label, doubled: s.doubled }] : []));
  };
  /** An action's blocker and cost are re-read after every change of the dialog. */
  let rechecking = false;
  let recheckAgain = false;
  const refreshPending = (): void => {
    if (!v2Pending) return;
    // A change during a re-check is read by one more pass once it ends, so the shown error is never stale.
    if (rechecking) { recheckAgain = true; return; }
    rechecking = true;
    recheckAgain = false;
    void v2Pending.recheck().then(() => {
      rechecking = false;
      const invalid = blocker();
      error.textContent = invalid ?? '';
      go.disabled = sending || !!invalid;
      if (recheckAgain) refreshPending();
    }, () => { rechecking = false; });
  };
  const update = () => {
    refreshPending();
    experiences.refresh();
    const hasHelp = (v2Panel?.votes().helpers ?? 0) > 0;
    ownAdvantageRow.hidden = !hasHelp;
    const advantageDie = v2Panel?.votes().advantageDie ?? 6;
    advButtons[0].textContent = hasHelp ? ownAdvantage.checked ? sharedText('rollDialog.advantageHelpOwn', { die: advantageDie }) : sharedText('rollDialog.advantageHelp')
      : sharedText('rollDialog.advantage', { die: advantageDie });
    advButtons[2].textContent = sharedText('rollDialog.disadvantage', { die: v2Panel?.votes().disadvantageDie ?? 6 });
    if (weapon) v2Panel?.refreshMaximizable(maximizableDamageDice(damageText(combined()).text));
    const invalid = blocker();
    error.textContent = invalid ?? '';
    go.disabled = sending || !!invalid;
    if (invalid) return;
    const b = combined();
    const v2Bonus = v2Panel?.preview();
    const previewBonus = orderedBonus({ ...b, value: b.value + (v2Bonus?.value ?? 0) }, v2Bonus?.records);
    preview.textContent = weapon
      ? damageParts(previewBonus).expression
      : previewModifier(signed(currentMod() + previewBonus.value
        + experienceUses(chosenExperiences(), v2Panel?.experiences() ?? []).reduce((n, use) => n + use.modifier, 0)), previewBonus.dice);
    error.textContent = blocker() ?? '';
    go.disabled = sending || !!error.textContent;
  };
  crit.addEventListener('change', update);
  cancel.addEventListener('click', close);
  const setSending = (value: boolean) => {
    sending = value;
    go.disabled = cancel.disabled = optionFieldset.disabled = value;
    for (const control of [...advButtons, ownAdvantage, crit, damageType]) control.disabled = value;
    experiences.setDisabled(value);
    modeButtons.forEach(button => { button.disabled = value || !!v2Panel?.committed(); });
  };
  go.addEventListener('click', async () => {
    if (sending) return;
    const block = blocker();
    if (block) { error.textContent = block; go.disabled = true; return; }
    let closeOnFailure = false;
    /** Releases the automatic after-roll triggers held for this send's commit. */
    let settleV2: (() => void) | undefined;
    const panel = v2Panel;
    setSending(true);
    // The dialog gets out of the way while option and refund dice roll and the roll is sent; when the roll is not sent it comes back.
    hideDialog(dialog);
    try {
      if (v2Pending) {
        const changed = await v2Pending.recheck();
        if (changed) { error.textContent = changed; return; }
      }
      let staged: RollStage | undefined;
      if (panel) {
        const result = await panel.stage();
        if (typeof result === 'string') { error.textContent = result; return; }
        staged = result;
        const changed = blocker();
        if (changed) { error.textContent = changed; return; }
      }
      const fold = staged?.fold;
      const b = orderedBonus(combined(), staged?.modifier.merged);
      const refunds = panel?.refunds() ?? [];
      const refundFeature = [...activeFeatures(c), ...c.heritage].find(feature =>
        refunds.some(item => Object.is(item.source.automation, feature.automation)));
      const v2Refund = refunds.find(item => Object.is(item.source.automation, refundFeature?.automation));
      // Each Experience is its own use: it has its own breakdown line and its own refund roll. The refund dice of all uses are
      // thrown together before the roll is sent.
      const chosenUses = experienceUses(chosenExperiences(), staged?.experiences ?? []);
      const refundRule = refundFeature && v2Refund ? { dice: v2Refund.dice, min: v2Refund.min } : undefined;
      const refundFaces = refundRule
        ? await replayDice(refundDice, sides => rollFaces(sides))(chosenUses.flatMap(() => experienceRefundSides(refundRule.dice))) : [];
      const refundRoll = thrownRefundRoll(refundFaces);
      const uses = chosenUses.map(use => ({ ...use,
        refund: refundFeature && refundRule ? experienceRefundResult(refundFeature.name, refundRule, refundRoll, use.replacement) : undefined }));
      const total = currentMod() + b.value + (staged?.modifier.value ?? 0) + uses.reduce((n, use) => n + use.modifier, 0);
      const requestedAdvantage = Number(advantage) as Advantage;
      const actualAdvantage = requestedAdvantage === -1 && fold?.ignoreDisadvantage.length ? 0 : requestedAdvantage;
      // The helpers' dice, rolled in this roll beside the roller's own advantage die (the host keeps the highest).
      const v2Helpers = fold?.helperDice ?? [];
      const rolledAdvantage = v2Helpers.length && actualAdvantage === 1 && !ownAdvantage.checked ? 0 : actualAdvantage;
      const advantageDie = fold?.advantageDie ?? 6;
      const disadvantageDie = fold?.disadvantageDie ?? 6;
      const hopeDie = fold?.hopeD20 ? 20 : 12;
      const fearDie = fold?.fearD20 ? 20 : 12;
      const ignored = fold?.ignoreDisadvantage ?? [];
      const pools = v2Pools();
      const weaponRules = weapon ? weaponDamageRules(c, weapon, pools) : undefined;
      const v2RuleSource = weaponRules ? pools.find(p => (p.onesAs || p.explode || p.onesBonus) && p.label.slice(0, 60) === weaponRules.label)?.rollSource : undefined;
      const ruleEffect = weaponRules ? c.effects.find(effect => effect.name === weaponRules.label) : undefined;
      const ruleSource = weaponRules ? v2RuleSource ?? rollSourceFor(c, `feat:${weaponRules.label}`)
        ?? rollSourceFor(c, ruleEffect ? `effect:${ruleEffect.id}` : `weapon:${weapon!.name}`) : undefined;
      const request: RollRequest = weapon ? {
        label: magicDamage() ? `${label} (magic)`.slice(0, 80) : otherworldly() ? `${label} (${damageType.value})`.slice(0, 80) : label,
        ...(magicDamage() || damageOptionTags().length ? { source: ['damage', ...(magicDamage() || weapon.damageType === 'magic' ? ['magicdamage'] : []), ...(targets.includes('spelldamage') ? ['spelldamage'] : []), ...(weapon.profile ? [`weaponProfile:${weapon.profile}`] : []), ...(weapon.thrown ? ['thrown'] : []), ...(weapon.dieOverride ? [`damageDie:${weapon.dieOverride}`] : []),
          // The tags of the selected options whose source reads them (beside the weapon damage roll's own tags).
          ...damageOptionTags()].join(',') } : {}),
        ...(combos() > 0 || v2Outgoing().some(s => s.matchingDice) || staged?.rerollBelow !== undefined || damagePool(weapon, pools)?.maximumOnes || weaponRules ? { damageRules: {
          ...(v2Outgoing().some(s => s.matchingDice) ? { matchingDice: true } : {}),
          ...(combos() > 0 ? { comboDie: comboDie(c) } : {}),
          ...(damagePool(weapon, pools)?.maximumOnes ? { maximumOnes: true, ...damagePool(weapon, pools)?.maximumOnesLabel
            ? { maximumOnesLabel: damagePool(weapon, pools)!.maximumOnesLabel } : {} } : {}),
          ...(weaponRules ? { weaponRules: { ...weaponRules, rollSource: ruleSource } } : {}),
          // The options' value, evaluated when they were staged.
          ...(staged?.rerollBelow !== undefined ? { rerollBelow: staged.rerollBelow,
            // The host's reroll note is labelled by the option that set the value (its `texts.name`).
            ...staged.rerollBelowLabel !== undefined && { rerollBelowLabel: staged.rerollBelowLabel } } : {}),
        } } : {}),
        ...damageParts(b),
        ...(halfProficiency ? { weaponDamage: {
          proficiency: baseProficiency(),
          proficiencyBonus: proficiencyExtra() + derivedStats(c).proficiency - baseProficiency(),
          ...(maximizing() ? { maximizeDie: maximizedDie() } : {}),
          multiplier: v2Outgoing().some(s => s.multiplier === 2) ? 2 : 1,
          options: [],
          ...v2Outgoing().some(s => s.source && s.rule)
            ? { v2Options: v2Outgoing().flatMap(s => s.source && s.rule ? [{ source: s.source, rule: s.rule }] : []) } : {},
        } } : {}),
      } : {
        label,
        source: [...effectiveTargets(),
          ...(uses.length && !targets.includes('companion') ? [EXPERIENCE_ROLL_TAG] : []),
          ...selectedOptionTags(staged),
          ...(v2Outgoing().some(s => s.proficiency)
            ? [`proficiency:${v2Outgoing().reduce((n, s) => n + (s.proficiency ?? 0), 0)}`] : []),
          ...(v2Outgoing().some(s => s.damageDie)
            ? [`damageDie:${Math.max(...v2Outgoing().map(s => s.damageDie ?? 0))}`] : []),
          ...(staged?.linkedDamage !== undefined ? [`linkedDamage:${staged.linkedDamage}`] : []),
          ...(staged?.linkedDamageSource !== undefined ? [`linkedDamageSource:${staged.linkedDamageSource}`] : [])].join(','),
        expression: dualityExpression(total, rolledAdvantage, hopeDie, fearDie, advantageDie, disadvantageDie)
          + b.dice.map(signedDice).join(''),
        kind: 'duality',
        ...(fold?.difficulty === undefined ? {} : { difficulty: fold.difficulty }),
        contributions: [
          // The shared roll.breakdown texts; the host finds the advantage die by the same roll.breakdown.advantage text.
          { label: sharedText('roll.breakdown.hopeDie'), expression: `1d${hopeDie}` },
          { label: sharedText('roll.breakdown.fearDie'), expression: `1d${fearDie}` },
          ...(rolledAdvantage === 0 ? [] : [{ label: sharedText(rolledAdvantage === 1 ? 'roll.breakdown.advantage' : 'roll.breakdown.disadvantage'),
            expression: rolledAdvantage === 1 ? `1d${advantageDie}` : `-1d${disadvantageDie}` }]),
          ...(requestedAdvantage !== actualAdvantage ? [{ label: sharedText('roll.breakdown.disadvantageIgnored'), expression: '0',
            notes: ignored.map(name => ({ label: name, impact: sharedText('roll.breakdown.disadvantageNotRolled') })) }] : []),
          ...currentTrait(),
          ...b.contributions,
          ...uses.flatMap(use => [{ label: experienceLabelText(use.experience.name, targets.includes('companion'), use.replacement.length > 0).slice(0, 120),
            expression: String(use.modifier) }, ...use.refund ? [use.refund.contribution] : []]),
        ],
      };
      if (staged) addRollParts(request, staged.modifier.separate);
      // The card lists the selected options, then the Experiences (each 1 Hope, or 1 Stress with a replacement, unless refunded).
      const usedOptions = [...staged?.used ?? [], ...uses.map(use => usedOption(use.experience.name,
        use.refund?.refunded ? [] : [{ kind: experienceResource(use.replacement), amount: 1 }],
        { name: use.experience.name, text: signed(use.experience.mod), source: sharedText('chat.roll.used.experienceSource') }))];
      if (usedOptions.length) request.usedOptions = usedOptions;
      if (!weapon && v2Helpers.length) addHelperDice(c, request, v2Helpers, actualAdvantage === 1, staged?.modifier.merged ?? []);
      // Nothing host-bound comes before the dice: the roll is sent first, and the options (and the action
      // this dialog belongs to) commit afterwards. Their roll changes are already folded in from the staged state. The roll's
      // automatic after-roll triggers wait for that commit, so they start from the committed sheet.
      if (panel && staged) panel.holdTriggers(new Promise<void>(settle => { settleV2 = settle; }));
      const result = onRoll(request);
      const sent = typeof result === 'boolean' ? result : await result;
      if (sent) {
        // The Experiences are paid once the roll was sent (each unless its cost was refunded); the options commit below.
        for (const use of uses) if (!use.refund?.refunded) payExperience(c, use.replacement);
        const afterSend = async () => {
          try {
            if (panel && staged) {
              const problem = await panel.commit(staged);
              if (problem) await noticeDialog(sharedText('rollDialog.costsNotApplied', { problem }), label);
              // Table options run (and commit) only after a successful send.
              if (problem === null) await panel.afterSend(staged);
            }
          } catch (error) {
            await noticeDialog(sharedText('rollDialog.costsNotApplied', { problem: (error as Error).message }), label);
          } finally {
            // The action goes on with the roll in chat whatever its options did, and commits in the background.
            v2Pending?.sent?.();
          }
        };
        // Joining the action that waits for this roll is local, so it happens before the dialog closes and the action goes on;
        // a commit of its own (a host round trip) runs after the dialog closed.
        const v2Work = !!v2Pending || !!(panel && staged);
        const local = !!v2Pending || !!panel?.joins();
        if (v2Work && local) await afterSend();
        setSending(false);
        close();
        if (v2Work && !local) await afterSend();
        onSent();
      }
      else {
        error.textContent = sharedText('rollDialog.notConnected');
        closeOnFailure = lockRequestedReaction;
      }
    } catch (e) { error.textContent = (e as Error).message; }
    finally { settleV2?.(); setSending(false); if (closeOnFailure) close(); else showDialog(dialog); }
  });
  const optionFieldset = el('fieldset', {}, el('legend', {}, sharedText('rollDialog.optionsLegend')));
  optionFieldset.hidden = true;
  const optionContainer = el('div', { class: 'dh-roll-options' }, optionFieldset);
  optionContainer.hidden = optionFieldset.hidden;
  const mountV2 = () => {
    const panel = v2Panel = v2?.(currentTargets());
    if (!panel) return;
    optionFieldset.append(panel.element);
    panel.onToggle(advantage => {
      if (v2Panel !== panel) return;
      if (advantage) suggest();
      update();
    });
    void panel.ready.then(() => {
      if (v2Panel !== panel) return;
      damageTypeField.hidden = !otherworldly();
      if (panel.count()) optionFieldset.hidden = optionContainer.hidden = false;
      if (panel.votes().balance) suggest();
      update();
    });
  };
  mountV2();
  const appliedText = () => sharedText('rollDialog.applied', { names: bonus.names.join(sharedJoin('rollDialog.appliedJoin')) });
  const applied = el('div', { class: 'muted' }, appliedText());
  applied.hidden = bonus.names.length === 0;
  const bonusProblems = el('div', { class: 'dh-roll-problems' });
  const showBonusProblems = () => {
    bonusProblems.replaceChildren(...(bonus.problems ?? []).map(item =>
      el('div', { class: 'problem' }, sharedText('rollDialog.bonusProblem', { label: item.label, problem: item.problem }))));
    bonusProblems.hidden = !bonus.problems?.length;
  };
  showBonusProblems();
  const heading = el('h4', {}, sharedText('rollDialog.heading', { label, modifier: signed(mod + bonus.value) }));
  const modeButtons = [[false, sharedText('rollDialog.mode.normal')], [true, sharedText('rollDialog.mode.reaction')]].map(([value, text]) => {
    const isReaction = value === true;
    const button = el('button', { type: 'button', class: 'dh-adv-btn norm', ariaPressed: String(reaction === isReaction) }, String(text));
    button.classList.toggle('on', reaction === isReaction);
    button.addEventListener('click', () => {
      if (sending || v2Panel?.committed() || reaction === isReaction) return;
      reaction = isReaction;
      modeButtons.forEach((b, i) => {
        b.classList.toggle('on', i === (reaction ? 1 : 0));
        b.setAttribute('aria-pressed', String(i === (reaction ? 1 : 0)));
      });
      retarget();
    });
    return button;
  });
  /** The roll's targets changed (roll type, picked trait): its bonus and roll options are read again. */
  const retarget = () => {
    bonus = withFixed(rollBonus(c, effectiveTargets(), actionWeapon, false, v2?.rollInput?.(effectiveTargets())));
    optionFieldset.replaceChildren(el('legend', {}, sharedText('rollDialog.optionsLegend')));
    optionFieldset.hidden = true;
    optionContainer.hidden = optionFieldset.hidden;
    optionContainer.scrollTop = 0;
    mountV2();
    applied.textContent = appliedText();
    applied.hidden = bonus.names.length === 0;
    showBonusProblems();
    heading.textContent = sharedText('rollDialog.heading', { label, modifier: signed((pickedTrait ? currentMod() : mod) + bonus.value) });
    dialog?.setAttribute('aria-label', heading.textContent);
    suggest();
    update();
  };
  /** The trait select of a `traitChoice` roll: the six traits with their modifiers, starting on the roll's own trait. */
  const traitSelect = traitChoice ? (() => {
    const start = targets.find(target => target.startsWith('trait:'))?.slice(6);
    const select = el('select', { ariaLabel: sharedText('rollDialog.trait') });
    for (const name of TRAIT_ORDER) {
      const modifier = traitContributions(c, name).reduce((n, part) => n + Number(part.expression), 0);
      select.append(el('option', { value: name }, `${name} ${signed(modifier)}`));
    }
    if (start) select.value = start;
    select.addEventListener('change', () => {
      if (sending || v2Panel?.committed()) return;
      pickedTrait = select.value as TraitName;
      retarget();
    });
    return el('div', { class: 'dh-adv-row' }, el('span', {}, sharedText('rollDialog.trait')), select);
  })() : null;
  dialog = openDialog({ class: 'dh dh-rolldlg dh-option-rolldlg dh-roll-dialog', ariaLabel: heading.textContent,
    owner: host.ownerDocument, cancel, primary: go, onClose, actions: [cancel, go], body: [
      heading,
      applied,
      bonusProblems,
      ...(weapon ? [el('label', { class: 'dh-roll-option' }, crit, el('span', {}, sharedText('rollDialog.critical')))] : [
        el('div', { class: 'muted' }, sharedText('rollDialog.dualityHint')),
        ...traitSelect ? [traitSelect] : [],
        ownAdvantageRow,
        el('div', { class: 'dh-adv-row' }, el('span', {}, sharedText('rollDialog.rollWith')), adv),
        ...(canChooseReaction ? [el('div', { class: 'dh-adv-row' }, el('span', {}, sharedText('rollDialog.rollType')),
          el('div', { class: 'dh-adv dh-roll-type', role: 'group', ariaLabel: sharedText('rollDialog.rollType') }, ...modeButtons))] : []),
        experiences.element,
      ]),
      ...(weapon ? [damageTypeField] : []),
      optionContainer,
      preview,
      error,
    ] });
  update();
  go.focus();
}
