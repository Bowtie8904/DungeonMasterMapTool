// The rolls of a rendered sheet: sending a roll for this sheet's character, the trait and weapon damage roll dialogs, and
// the roll performers rules use (requested rolls, plain chat rolls, damage requests, card borrowing). `connect`
// installs the performers in the sheet's options and the roll hooks on its SheetBus.
import { afterDiceStill } from '../../dice3d/physical-roll';
import { noticeDialog, confirmDialog } from '../../dialogs';
import type { RollContribution, RollSource, SpellDamageSpec } from '../../protocol';
import type { RollData } from '../../automation/evaluate';
import type { RollGate } from '../automation/interactions';
import type { NestedRuns, RollRequest as V2RollRequest } from '../../automation/runtime';
import type { Step as V2Step } from '../../automation/schema';
import { sheetSources } from '../automation/dispatch';
import type { TraitName, Weapon } from '../data';
import { activeWeapons, evalValue, rollBonus, rollWeaponNamed, traitContributions, traitTotal } from '../engine';
import { rollSourceFor } from '../roll-source';
import { sourceInstances } from '../automation-state';
import { companionAvailable, companionWeapon } from '../companion';
import { countText, damageRollLabel } from '../texts';
import { sharedText } from '../text-catalog';
import { pickCopycatCard } from '../copycat-view';
import { rerollRequestFor, PLAIN_ROLL_TAG, weaponEffectTag, weaponRuleTag } from '../rollbuttons';
import { postedRoll } from './posted-roll';
import { requestedRollTags, requestedRollTrait } from './automation-context';
import { automaticRollTriggers, sourceRollRewardBonus, rollTriggerActions } from './roll-triggers';
import { weaponDamageRule, runSourceAction } from './sheet-actions';
import { buildRollPanel, type RollPanel } from './roll-panel';
import type { SheetRollInput } from '../sheet-roll-event';
import { openRollDialog, type DamageDialogHooks, type RollPanelSetup } from './roll-dialog';
import type { RollRequest, SheetBus, WeaponDamageAction } from './sheet-bus';
import type { SheetCore } from './options';
import { DIRECT_DAMAGE_TAG, TAKE_DAMAGE_TAG } from '../damage-tags';

type Submit = (request: RollRequest) => boolean | Promise<boolean>;

export class SheetRolls {
  /**
   * Commits still to come for rolls this sheet already sent (rolls go out before their costs commit): a roll posted meanwhile
   * runs its automatic after-roll triggers only once they settled, so the triggers start from the committed sheet.
   */
  private readonly holds = new Set<Promise<unknown>>();

  /**
   * Redraws the sheet after a roll was sent, once its dice stopped: a roll with a cost commits it while the dice are in the air,
   * and redrawing then would make them stutter.
   */
  private readonly renderAfterRoll = afterDiceStill(() => this.sheet.render());

  constructor(private readonly sheet: SheetCore) {}

  /** Holds the automatic after-roll triggers of rolls posted from now until `until` settles. */
  holdTriggers(until: Promise<unknown>): void {
    this.holds.add(until);
    const release = () => { this.holds.delete(until); };
    void until.then(release, release);
  }

  /** Settles once every hold registered so far settled. */
  async triggersReady(): Promise<void> {
    await Promise.allSettled([...this.holds]);
  }

  /**
   * A sender of rolls for this sheet: it tags the request with its source tags, roll source, weapon and the sheet's actor,
   * records it on the bus (so its after-roll triggers can rebuild it) and submits it, by default to the host's roll log.
   */
  send(source: string, weapon?: string, rollSource?: RollSource, onRef?: (ref: string) => void,
    details?: SheetRollInput, submit: Submit = this.sheet.opts.onRoll) {
    const { c, opts } = this.sheet;
    return (r: RollRequest): boolean | Promise<boolean> => {
      if (c.pendingDeathRoll) { opts.onLog?.(sharedText('sheet.blocked.pendingRisk')); return false; }
      const ref = Math.random().toString(36).slice(2, 12);
      const full: RollRequest = { ...r, ref, source: r.source ?? source, ...(rollSource ? { rollSource } : {}), ...(weapon ? { weapon } : {}), ...(opts.actorId ? { actorId: opts.actorId } : {}) };
      onRef?.(ref);
      // Recorded before the send: a transactional roll (host-owned options) is broadcast by the host before it answers, and
      // the roll's automatic triggers (bus.rollPosted) only run for a roll this sheet has recorded. An unsent roll is forgotten.
      if (opts.bus) {
        const input = details ? { ...details, tags: full.source?.split(',').filter(Boolean) ?? details.tags }
          : { tags: full.source?.split(',').filter(Boolean) ?? [], ...(full.rollSource && { rollSource: full.rollSource }) };
        opts.bus.recordSent(ref, { request: full, input });
      }
      const sent = submit(full);
      const remember = (ok: boolean) => {
        if (!ok) opts.bus?.sent.delete(ref);
        return ok;
      };
      return typeof sent === 'boolean' ? remember(sent) : sent.then(remember, (error: unknown) => { remember(false); throw error; });
    };
  }

  /** Roll options for a roll dialog; `tags` are the dialog's current roll tags. */
  v2Roll(input: Omit<SheetRollInput, 'tags'>, extraTags: (tags: string[]) => string[] = tags => tags, nested?: NestedRuns): RollPanelSetup {
    const { c, v2 } = this.sheet;
    return Object.assign((tags: string[]): RollPanel | undefined => buildRollPanel(c, v2, { ...input, tags: extraTags(tags) }, nested),
      { rollInput: (tags: string[]) => ({ tags: extraTags(tags), ...input.rollSource && { rollSource: input.rollSource } }) });
  }

  /** Opens the roll dialog of a duality action roll (a trait, an attack, a spellcast). */
  duality(label: string, trait: TraitName | null, targets: string[], weapon?: Weapon, rollSource?: RollSource, difficulty?: number,
    fixed?: { contributions: readonly RollContribution[]; lockAction: boolean; traitChoice?: true }, after?: () => void): void {
    const { c, root } = this.sheet;
    const allTargets = [...targets, 'action', ...(weapon?.profile ? [`weaponProfile:${weapon.profile}`] : []), ...(weapon?.thrown ? ['thrown'] : [])];
    const source = rollSource ?? (targets.includes('companion') ? rollSourceFor(c, 'companion') : weapon ? rollSourceFor(c, `weapon:${weapon.name}`) : undefined);
    const v2 = this.v2Roll({ ...(weapon ? { weapon } : {}), ...(source ? { rollSource: source } : {}) });
    const bonus = rollBonus(c, allTargets, weapon, false, v2.rollInput(allTargets));
    const send = this.send(allTargets.join(','), weapon?.name, source, undefined, { tags: allTargets, ...(weapon && { weapon }), ...(source && { rollSource: source }) });
    openRollDialog({ host: root, character: c, label, trait: trait ? traitContributions(c, trait) : [], bonus,
      onRoll: request => send(request.difficulty !== undefined || difficulty === undefined ? request : { ...request, difficulty }),
      onSent: () => { after?.(); this.renderAfterRoll(); }, targets: allTargets, actionWeapon: weapon, v2,
      ...fixed && { fixedContributions: fixed.contributions, lockRequestedReaction: fixed.lockAction, ...fixed.traitChoice && { traitChoice: true } } });
  }

  /** Sends a plain damage roll (an item's use). */
  damage(label: string, expression: string, rollSource?: RollSource): boolean | Promise<boolean> {
    return this.send('damage', undefined, rollSource, undefined, { tags: ['damage'], ...(rollSource && { rollSource }) })({ label, expression });
  }

  /** Opens the damage roll dialog of a weapon (an equipped weapon, a feature's damage weapon, a spell). */
  weaponDamage(w: Weapon, critical = false, targets = ['damage'], after?: () => void, rollSource?: RollSource, attackFear?: number, proficiencyBonus = 0, linkedBonus = 0, action?: WeaponDamageAction, outcome?: 'hope' | 'fear' | 'critical', linkedSource?: RollSource, hooks?: DamageDialogHooks): void {
    const { c, opts, root } = this.sheet;
    const title = `${w.name}${w.profile ? ` (${w.profile})` : ''}`;
    const tags = ['damage', ...(w.damageType === 'magic' ? ['magicdamage'] : []), ...(targets.includes('spelldamage') ? ['spelldamage'] : []), ...(w.profile ? [`weaponProfile:${w.profile}`] : []), ...(w.thrown ? ['thrown'] : []), ...(w.dieOverride ? [`damageDie:${w.dieOverride}`] : [])];
    const source = rollSource ?? rollSourceFor(c, `weapon:${w.name}`);
    const v2 = this.v2Roll({ weapon: w, ...(source ? { rollSource: source } : {}), ...(attackFear !== undefined && { attackFear }),
      ...(outcome && { attackOutcome: outcome }) }, () => tags, hooks?.nested);
    const bonus = rollBonus(c, targets, w, false, v2.rollInput(targets));
    if (linkedBonus) {
      bonus.value += linkedBonus;
      bonus.contributions.push({ label: sharedText('sheet.roll.rageUp'), expression: String(linkedBonus), rollSource: linkedSource });
      bonus.names.push(sharedText('sheet.roll.rageUp'));
    }
    const sendDamage = this.send(tags.join(','), w.name, source, undefined, { tags, weapon: w, ...(source && { rollSource: source }) },
      action ? request => action.submit(request) : opts.onRoll);
    openRollDialog({ host: root, character: c, label: w.generated === 'feature' ? damageRollLabel(title) : sharedText('sheet.roll.weaponDamage', { weapon: title }), trait: [], bonus,
      onRoll: sendDamage, onSent: () => { after?.(); this.renderAfterRoll(); }, targets, weapon: w, critical, proficiencyBonus, halfProficiency: !!action,
      v2, onClose: hooks?.onClose, v2Pending: hooks?.pending });
  }

  /** The weapon a damage request rolls with (a damage rule's feature weapon, a spell's damage). */
  featureWeapon(label: string, spec: SpellDamageSpec): Weapon {
    const { c } = this.sheet;
    const spellcast = c.traits.find(trait => trait.spellcast);
    const count = spellcast ? Math.max(0, Math.floor(traitTotal(c, spellcast.name))) : 0;
    const dice = (spec.count === 'spellcast'
      ? spec.dice.replace(/(\d*)d(\d+)/gi, (_term, diceCount: string, sides: string) => count > 0 ? `${Number(diceCount || 1) * count}d${sides}` : '0')
      : spec.dice).replace(/@([a-z_][\w-]*?)(?=d\d)/gi, (value) => String(Math.max(0, evalValue(value, c))));
    return { name: label, generated: 'feature', slot: 'Primary', damageType: spec.type === 'magic' ? 'magic' : 'phys', trait: 'Instinct',
      range: '', damage: dice, hands: 1, tier: 0, fixedDice: spec.fixed || spec.count === 'spellcast',
      ...(spec.extraDice ? { featureExtraDice: spec.extraDice } : {}) };
  }

  /**
   * The feature weapon a source's damage rule makes (`requestRoll.weapon`), named after the source's row; undefined when
   * the source or rule is gone.
   */
  private v2FeatureWeapon(sourceKey: string, ruleId: string, label: string, effect?: { rule?: string; key: string }): Weapon | undefined {
    const own = sheetSources(this.sheet.c).sources.find(source => source.key === sourceKey)?.automation.rules;
    // The weapon rule of the effect the requesting rule applies (`requestRoll.weaponEffect`).
    const rules = effect ? own?.find(item => item.id === effect.rule)?.steps
      .find((step): step is Extract<V2Step, { type: 'applyEffect' }> => step.type === 'applyEffect' && step.effect.key === effect.key)?.effect.automation?.rules
      : own;
    const rule = rules?.find(item => item.id === ruleId);
    const damage = rule?.steps.find(step => step.type === 'requestDamage' && typeof step.dice?.count === 'number');
    if (damage?.type !== 'requestDamage' || !damage.dice) return undefined;
    const { count, sides } = damage.dice;
    const bonus = typeof damage.dice.bonus === 'number' ? damage.dice.bonus : 0;
    return this.featureWeapon(label, { dice: `${count}d${sides}${bonus ? `${bonus > 0 ? '+' : ''}${bonus}` : ''}`,
      ...damage.fixed && { fixed: true }, ...damage.extraDice && { extraDice: damage.extraDice },
      ...damage.damageType && { type: damage.damageType }, ...damage.spellcastCount && { count: 'spellcast' as const } });
  }

  /**
   * A rule's requested roll: opens the roll dialog titled `title` and resolves the roll once the host posts this sheet's
   * roll with the sent ref. Closing the dialog without sending, or losing the connection, cancels.
   */
  private performRoll(bus: SheetBus, request: V2RollRequest, title: string, requestedBy?: RollSource, nested?: RollGate): Promise<RollData | undefined> {
    const { c, opts, root } = this.sheet;
    let trait: TraitName | undefined;
    try { trait = requestedRollTrait(c, request.trait); }
    catch (error) { return Promise.reject(error); }
    const targets = requestedRollTags(c, request);
    // A requested attack carries the feature weapon of the source's damage rule.
    const sourceName = sourceInstances(c).find(instance => instance.key === request.origin?.source)?.name;
    const weapon = request.weapon !== undefined && request.origin
      ? this.v2FeatureWeapon(request.origin.source, request.weapon, sourceName ?? requestedBy?.name ?? title,
        request.weaponEffect !== undefined ? { rule: request.origin.rule, key: request.weaponEffect } : undefined) : undefined;
    if (request.weapon !== undefined && !weapon) return Promise.reject(new Error(sharedText('sheet.requestedRoll.damageGone')));
    // The roll names the damage rule by source instance key, so its chat Damage button runs exactly that rule; a rule of an
    // effect the action applies is named with the effect's key, and the button runs it on the applied effect.
    if (weapon && request.origin && request.weapon !== undefined) targets.push(weaponRuleTag(request.origin.source, request.weapon),
      ...request.weaponEffect !== undefined ? [weaponEffectTag(request.weaponEffect)] : []);
    const v2 = this.v2Roll({ ...(weapon && { weapon }), ...(requestedBy && { rollSource: requestedBy }) }, tags => tags, nested);
    const bonus = rollBonus(c, targets, weapon, false, v2.rollInput(targets));
    return new Promise(resolve => {
      let ref: string | undefined;
      let sent = false;
      let done = false;
      let timeout: ReturnType<typeof setTimeout> | undefined;
      // The dialog's post-send options join the requesting run before it continues with the posted roll.
      let dialogSettled!: () => void;
      const dialogDone = new Promise<void>(settle => { dialogSettled = settle; });
      const finish = (roll: RollData | undefined) => {
        if (done) return;
        done = true;
        if (timeout) clearTimeout(timeout);
        stop();
        if (roll === undefined) resolve(roll);
        else void dialogDone.then(() => resolve(roll));
      };
      const stop = bus.watchRolls(m => {
        if (!m) finish(undefined);
        else if (ref && m.ref === ref && (!opts.actorId || m.actorId === opts.actorId))
          finish(postedRoll(c, m, bus.sent.get(ref))?.roll);
      });
      const send = this.send(targets.join(','), weapon?.name, requestedBy, next => { ref = next; },
        { tags: targets, ...(weapon && { weapon }), ...(requestedBy && { rollSource: requestedBy }) });
      // The roll is sent first; the requesting run commits what it staged so far (its costs and the joined options') only
      // afterwards (`RollGate.posted`), so nothing host-bound comes before the dice.
      const roll = async (r: RollRequest) => {
        try {
          const outgoing = r.difficulty !== undefined || request.difficulty === undefined ? r : { ...r, difficulty: request.difficulty };
          // The roll's automatic triggers wait for the requesting run's commits.
          if (nested?.settled) this.holdTriggers(nested.settled);
          const result = await send(outgoing);
          sent = result;
          if (!result) {
            void noticeDialog(sharedText('sheet.requestedRoll.rejected'), title);
            finish(undefined);
            return false;
          }
          if (!done) timeout = setTimeout(() => {
            void noticeDialog(sharedText('sheet.requestedRoll.timeout'), title);
            finish(undefined);
          }, 30000);
          return true;
        } catch (error) {
          void noticeDialog(sharedText('sheet.requestedRoll.failed', { problem: (error as Error).message }), title);
          finish(undefined);
          return false;
        }
      };
      // The dialog closes once its options joined the run (a local step), so the run's prefix commit starts with them.
      openRollDialog({ host: root, character: c, label: title, trait: trait ? traitContributions(c, trait as TraitName) : [], bonus,
        onRoll: roll, onSent: () => { this.renderAfterRoll(); }, targets, actionWeapon: weapon, v2,
        onClose: () => { if (sent) nested?.posted?.(); dialogSettled(); if (!sent) finish(undefined); }, lockRequestedReaction: true });
    });
  }

  /** A rule's plain chat roll, sent for this sheet with the source's own roll source. */
  private async performChatRoll(request: Parameters<NonNullable<SheetCore['v2']['performChatRoll']>>[0], rollSource?: RollSource,
    sourceLabel?: string, prefixPaid = false): Promise<boolean> {
    const { c, opts } = this.sheet;
    if (c.pendingDeathRoll) { opts.onLog?.(sharedText('sheet.blocked.pendingRisk')); return false; }
    // The run commits its cost only after the roll was sent, so an unsent roll spent nothing more; only costs up to an earlier
    // requested roll of the run may already be paid.
    const notSent = sharedText(prefixPaid ? 'sheet.notConnected.chatRollPaid' : 'sheet.notConnected.chatRoll');
    const unsent = () => sharedText(prefixPaid ? 'sheet.notConnected.rollNotSentPaid' : 'sheet.notConnected.rollNotSent');
    const legacyKey = sourceInstances(c).find(instance => instance.key === request.origin.source)?.legacyKey;
    // Rolls made for a feature action are tagged `featureAction:<key>:<action>`, which roll triggers select.
    const actionTag = request.action !== undefined && legacyKey ? [`featureAction:${legacyKey}:${request.action}`] : [];
    const consequence = request.consequence !== undefined ? { consequence: request.consequence } : {};
    if (request.spent === undefined && request.damage !== undefined) {
      // A damage roll of the feature (fixed damage, a resource roll of a chat trigger): its dice as written, tagged like a feature
      // damage roll, with the line shown under the source's name.
      const expression = `${request.count === 0 ? '0' : `${request.count}d${request.sides}`}${request.bonus ? `+${request.bonus}` : ''}`;
      // A damage roll every player can take carries TAKE_DAMAGE_TAG (and DIRECT_DAMAGE_TAG for direct damage).
      const tags = ['damage', ...request.damage === 'magic' ? ['magicdamage'] : [], ...actionTag,
        ...request.takeDamage ? [TAKE_DAMAGE_TAG] : [], ...request.takeDamage && request.direct ? [DIRECT_DAMAGE_TAG] : []];
      const sent = await this.send(tags.join(','), undefined, rollSource, undefined,
        { tags, ...(rollSource && { rollSource }) })({ label: request.label.slice(0, 80), expression, ...consequence,
        contributions: [{ label: `${sourceLabel ?? rollSource?.name ?? request.label} ${expression}`.slice(0, 120), expression }] });
      if (!sent) opts.onLog?.(unsent());
      return sent;
    }
    if (request.spent !== undefined) {
      // A resource roll: the dice the player paid for, a damage roll when it has a type.
      const key = sourceInstances(c).find(instance => instance.key === request.origin.source)?.legacyKey;
      const expression = `${request.count}d${request.sides}${request.bonus ? `+${request.bonus}` : ''}`;
      // "1 handful of gold", "2 handfuls of gold".
      const breakdown = countText(request.count, request.spentOne ?? request.spent, request.spent);
      const post = () => this.send(request.damage
        ? `damage,${request.damage === 'magic' ? `magicdamage${key?.startsWith('card:') ? ',spelldamage' : ''}` : 'physicaldamage'}`
        : key ?? '', undefined, rollSource)({
        label: request.damage ? damageRollLabel(request.label) : request.label, expression,
        contributions: [{ label: breakdown, expression }],
      });
      // The amount is already chosen, so a retry offers the same roll.
      while (!await post())
        if (!await confirmDialog(notSent, request.label, sharedText('sheet.notConnected.retry'))) return false;
      return true;
    }
    const dice = request.count === 0 ? '0' : request.sides === undefined ? String(request.count)
      : `${request.count}d${request.sides}${request.keep === undefined ? '' : `kh${request.keep}`}`;
    const base = request.base?.value ?? 0;
    // A roll tagged for a feature action is marked as a plain roll (`PLAIN_ROLL_TAG`): neither a duality nor a damage roll,
    // so rollbuttons.ts rollContext gives it no roll context.
    const plainTags = actionTag.length ? [...actionTag, PLAIN_ROLL_TAG] : actionTag;
    const post = () => this.send(plainTags.join(','), undefined, rollSource, undefined, { tags: plainTags, ...(rollSource && { rollSource }) })({
      label: request.label.slice(0, 80), expression: `${base}+${dice}`, ...consequence,
      contributions: [...(request.base ? [{ label: request.base.label, expression: String(base) }] : []),
        { label: `${sourceLabel ?? rollSource?.name ?? request.label} ${dice}`.slice(0, 120), expression: dice }],
    });
    const sent = await post();
    if (!sent) opts.onLog?.(unsent());
    return sent;
  }

  /**
   * A rule's damage request: opens the damage dialog of a sheet damage action, titled with the source's row label
   * and charging the action's cost beside the selected options'. Resolves true once the roll was sent, false when the dialog closed
   * unsent or could not open; nothing is spent or applied before the send.
   */
  private performDamage(...[request, rollSource, sourceLabel, pending]: Parameters<NonNullable<SheetCore['v2']['performDamage']>>): Promise<boolean> {
    const { c, opts } = this.sheet;
    return new Promise<boolean>(resolve => {
      // The weapon form: the damage dialog of the posted roll's equipped weapon, at half Proficiency.
      const equipped = request.weapon === undefined ? undefined : request.weapon === companionWeapon(c)?.name ? companionWeapon(c)
        : activeWeapons(c).find(weapon => weapon.name === request.weapon);
      if (request.weapon !== undefined && !equipped) {
        opts.onLog?.(sharedText('sheet.roll.weaponUnequipped', { weapon: request.weapon }));
        resolve(false);
        return;
      }
      const dice = request.dice ?? { count: 0, sides: 2 };
      const { count, sides, bonus } = dice;
      const spec: SpellDamageSpec = { dice: `${count}d${sides}${bonus ? `${bonus > 0 ? '+' : ''}${bonus}` : ''}`,
        ...request.fixed !== undefined && { fixed: request.fixed }, ...request.extraDice !== undefined && { extraDice: request.extraDice },
        // A spell's damage is magic unless typed.
        ...request.damageType !== undefined ? { type: request.damageType } : request.spell ? { type: 'magic' as const } : {},
        ...request.spellcastCount && { count: 'spellcast' as const } };
      let paid: Record<string, number> = {};
      let blocked: string | undefined;
      const recheck = async () => {
        const current = await pending.check();
        paid = {};
        for (const part of current.cost) {
          const key = 'track' in part.pool ? part.pool.actor === 'self' ? part.pool.track : undefined : 'pool' in part.pool ? part.pool.pool : part.pool.resource;
          if (key) paid[key] = (paid[key] ?? 0) + part.amount;
        }
        blocked = current.blocker;
        return blocked;
      };
      let sent = false;
      void recheck().then(() => {
        if (blocked) { resolve(false); return; }
        const hooks: DamageDialogHooks = { onClose: () => queueMicrotask(() => resolve(sent)), nested: pending.nested,
          pending: { cost: () => paid, blocker: () => blocked, recheck, sent: () => pending.sent?.() } };
        const after = () => { sent = true; };
        // The dialog closes before it reports a sent roll, so settle once that report had its turn.
        // A half-Proficiency roll is an ordinary damage roll (no host-side Glancing Blow resolution), so the host context is left out.
        const halfProficiency: WeaponDamageAction = { submit: async ({ weaponDamage: _context, ...roll }) =>
          await opts.onRoll({ ...roll, ...request.recipient !== undefined && { toId: request.recipient } }) };
        if (equipped) this.weaponDamage(equipped, request.critical === true, ['damage'], after, undefined, request.attackFear, 0, 0,
          request.halfProficiency ? halfProficiency : undefined, undefined, undefined, hooks);
        else this.weaponDamage(this.featureWeapon(sourceLabel ?? rollSource?.name ?? sharedText('sheet.roll.damageFallback'), spec), request.critical === true,
          request.spell ? ['damage', 'spelldamage'] : ['damage'], after, rollSource,
          request.attackFear, 0, 0, undefined, undefined, undefined, hooks);
      }, (error: Error) => { opts.onLog?.(sharedText('sheet.error.couldNotUse', { label: sourceLabel ?? sharedText('sheet.error.thisAction'), problem: error.message })); resolve(false); });
    });
  }

  /** Installs the roll performers in the sheet's options and the roll hooks on its bus. */
  connect(): void {
    const { c, opts, v2 } = this.sheet;
    /** A rule's `borrowCard` step opens Copycat's card picker over the host's list of the other characters' cards. */
    if (opts.actorId) v2.performBorrow = async request => {
      const picked = await pickCopycatCard(c, opts.actorId!, request.maxLevel);
      return picked && { actor: picked.actorId, from: picked.actorName, name: picked.card.name, level: picked.card.level };
    };
    v2.performChatRoll = (request, rollSource, sourceLabel, prefixPaid) => this.performChatRoll(request, rollSource, sourceLabel, prefixPaid);
    v2.performDamage = (...args) => this.performDamage(...args);
    v2.holdRollTriggers = until => this.holdTriggers(until);
    v2.rollTriggersReady = () => this.triggersReady();
    if (opts.bus) this.connectBus(opts.bus);
  }

  private connectBus(bus: SheetBus): void {
    const { c, opts, v2 } = this.sheet;
    bus.reactionRoll = (label, trait, tags = []) => {
      this.duality(label, trait, ['reaction', ...tags]);
      return true;
    };
    bus.actionRoll = (label, trait, tags, contributions) => {
      this.duality(label, trait, [`trait:${trait}`, ...tags], undefined, undefined, undefined, { contributions, lockAction: true });
      return true;
    };
    v2.performRoll = (request, title, requestedBy, nested) => this.performRoll(bus, request, title, requestedBy, nested);
    bus.rollActions = (m, viewerPlayer) => {
      const posted = postedRoll(c, m, m.ref ? bus.sent.get(m.ref) : undefined, opts.actorId, viewerPlayer);
      return posted ? rollTriggerActions(c, v2, posted) : Promise.resolve([]);
    };
    bus.chatRollReward = m => {
      const posted = postedRoll(c, m, m.ref ? bus.sent.get(m.ref) : undefined, opts.actorId);
      return posted ? sourceRollRewardBonus(c, v2, posted) : { hope: 0, stress: 0, rules: [] };
    };
    /** The chat-card reroll of a roll trigger, posted for a rule's `dualityDice repeat` before its run commits. */
    v2.repeatRoll = async (m, repeat) => {
      const request = rerollRequestFor(m, repeat);
      if (!request) return false;
      const sent = await opts.onRoll(request);
      if (sent && request.ref) {
        const original = m.ref ? bus.sent.get(m.ref) : undefined;
        const rollSource = request.rollSource ?? original?.input.rollSource;
        bus.recordSent(request.ref, { request, input: { tags: request.source?.split(',').filter(Boolean) ?? [],
          ...original?.input.weapon && { weapon: original.input.weapon }, ...rollSource && { rollSource } } });
      }
      return sent;
    };
    bus.rollPosted = m => {
      if (!m.ref || !bus.sent.has(m.ref)) return;
      // The commits of what was sent with this roll (its options, the action that asked for it) settle first, then the
      // roll's automatic triggers run on the committed sheet, so neither batch stales the other.
      const hold = Promise.allSettled([...this.holds]);
      const ref = m.ref;
      void hold.then(async () => {
        const posted = postedRoll(c, m, bus.sent.get(ref));
        if (posted) await automaticRollTriggers(c, v2, posted, next => postedRoll(c, next, bus.sent.get(ref)));
      });
    };
    // The next host update of a roll in chat: automatic rules that do not change the roll wait for the ones that do.
    v2.rollUpdated = m => new Promise(resolve => {
      const stop = bus.watchRollUpdates(update => {
        if (update.id !== m.id || update.ts !== m.ts) return;
        clearTimeout(timer);
        stop();
        const { type: _type, ...changes } = update;
        resolve({ ...m, ...changes });
      });
      const timer = setTimeout(() => { stop(); resolve(undefined); }, 15000);
    });
    bus.spellDamage = (label, spec, critical, onSent, rollSource) => {
      const spell = this.featureWeapon(label, { ...spec, type: spec.type ?? 'magic' });
      this.weaponDamage(spell, critical, ['damage', 'spelldamage'], onSent, rollSource);
      return true;
    };
    bus.damage = (name, critical, attackFear, proficiencyBonus, linkedBonus, action, outcome, attack, linkedSource) =>
      this.busDamage(name, critical, attackFear, proficiencyBonus, linkedBonus, action, outcome, attack, linkedSource);
  }

  /** The chat Damage button of an attack: the damage dialog of its weapon, or the damage rule the attack carried. */
  private busDamage(...[name, critical, attackFear, proficiencyBonus, linkedBonus, action, outcome, attack, linkedSource]: Parameters<NonNullable<SheetBus['damage']>>): boolean {
    const { c, opts, v2 } = this.sheet;
    const companion = companionWeapon(c);
    // A thrown attack's weapon has left the active slots: it is found among carried weapons and rolls as thrown.
    const profiled = companion?.name === name ? companion : rollWeaponNamed(c, name, attack);
    const w = profiled && attack?.damageDie ? { ...profiled, damage: profiled.damage.replace(/(\d*)d\d+/i, `$1d${attack.damageDie}`), dieOverride: attack.damageDie } : profiled;
    if (w?.generated === 'companion' && !companionAvailable(c)) { opts.onLog?.(sharedText('companion.unavailable')); return false; }
    if (w) this.weaponDamage(w, critical, ['damage'], undefined, undefined, attackFear, proficiencyBonus, linkedBonus, action, outcome, linkedSource);
    else {
      if (action) return false;
      // A source's attack carries the feature weapon of one of its damage rules (`requestRoll.weapon`): the chat Damage
      // button runs that rule as the attack's damage, with its critical and Fear die. The roll names the rule by source key; a roll
      // without that tag is resolved by the weapon's name.
      const runV2 = (found: { sourceKey: string; ruleId: string }) => {
        void runSourceAction(c, v2, { ...found, changed: name, rowLabel: name,
          damage: { critical: critical === true, ...attackFear !== undefined && { attackFear } } })
          .then(message => { if (message) void noticeDialog(message, name); }, (error: Error) => { void noticeDialog(error.message, name); });
        return true;
      };
      const found = weaponDamageRule(c, name, attack?.weaponRule);
      return found ? runV2(found) : false;
    }
    return true;
  }
}
