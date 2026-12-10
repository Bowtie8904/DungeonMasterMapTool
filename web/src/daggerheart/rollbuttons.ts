// Buttons shown under a roll in the chat, only to the player who rolled it, in three groups:
// roll results (Hope, weapon and feature damage), effects of the feature that made the roll, and other features' roll triggers.

import { el, setDisabledReason } from '../core/dom';
import { currentSession } from '../core/session';
import { sharedText } from './text-catalog';
import { actionPreview, adversaryDamageTaken } from '../chat';
import { icon } from '../icons';
import { applyDeathRecovery, claimRollReward } from '../api';
import { useSheetAction, type SheetSave } from './persist';
import { openDeathRecovery } from './death-view';
import { undyingTexts } from './death';
import type { ChatMessage, RollMessage, RollSource } from '../protocol';
import type { AdvantageDie, CharacterSheet } from './data';
import type { DamageType } from './damage';
import { rollSourceFor } from './roll-source';
import { actionButtonText, type RollActionSection, type RollContext } from './engine';
import type { RollRequest, SheetBus, ChatRollAction } from './sheet/sheet-bus';
import type { ChatButtonStyle } from '../automation/schema';
import { chatButtonClass, DICE_RESOURCE_NOTE, type RollRewardBonus } from './automation/surfaces';
import type { Actor } from '../protocol';
import { isTagTeamRoll, liveTagTeams, withTagTeamResult } from './tag-team-state';
import { groupActionButtons, liveGroupAction } from './group-action';
import { liveReactionRoll, reactionRollButtons } from './reaction-roll';

export interface RollButtonSheet {
  character: CharacterSheet;
  bus: SheetBus;
  save: (() => void) & { flush?: () => Promise<void>; refresh?: () => Promise<void>; action?: SheetSave['action'] };
}

export interface RollButtonHost {
  sheet(actorId: string): Promise<RollButtonSheet | undefined>;
  actorIds?(): string[];
  targetActors?(): Actor[];
  isActorActive?(actorId: string): boolean;
  send(roll: RollRequest): boolean;
  log(text: string, rollSource?: RollSource): void;
  toast(message: string): void;
  playerId?: string;
  sessionId?: () => string;
  /**
   * Opens the incoming-damage dialog of the player's active character with `damage` of `type` filled in (a GM's adversary
   * damage roll); returns a message to show when it could not be opened.
   */
  takeDamage?(damage: number, type: DamageType, direct?: boolean): Promise<string | undefined>;
}

/**
 * The tag of a plain chat roll a rule posted (`requestChatRoll` without damage or spent resource). Such a roll is neither a
 * duality nor a damage roll, so it has no roll context; its `featureAction:` tag selects the source's own after-roll rules.
 */
export const PLAIN_ROLL_TAG = 'v2plain';

/** Context of a finished duality or damage roll. */
export function rollContext(m: RollMessage): RollContext | null {
  if (m.deathMove) return null;
  const resourceOnes = (m.breakdown ?? []).filter(detail => detail.rolls.includes(1))
    .flatMap(detail => (detail.notes ?? []).filter(note => note.label === DICE_RESOURCE_NOTE).map(note => note.impact));
  if (m.kind !== 'duality' && m.source?.split(',').includes('damage')) {
    return { source: m.source, hope: 0, fear: 0, total: m.total, weapon: m.weapon, kind: 'damage', resourceOnes, dice: m.rolls as number[], deathrun: m.deathrun, damageSource: m.rollSource?.name };
  }
  const values = Array.isArray(m.rolls) ? m.rolls.filter((v): v is number => typeof v === 'number') : [];
  if (m.kind !== 'duality' || values.length < 2) return null;
  return { source: m.source ?? '', hope: values[0], fear: values[1], total: m.total, outcome: m.outcome, weapon: m.weapon, difficulty: m.difficulty, resourceOnes } as RollContext;
}

const sectionLabel = (section: RollActionSection): string => sharedText(`rollButtons.section.${section}`);

function newRef(): string {
  return Math.random().toString(36).slice(2, 12);
}

/** Attack-linked damage changes carried by source tags (Versatile profile, Devastating d20). */
export function attackDamageContext(m: Pick<RollMessage, 'source'>): { profile?: string; thrown?: boolean; damageDie?: number; weaponRule?: { source: string; rule: string; effect?: string } } | undefined {
  const tags = m.source?.split(',') ?? [];
  const profile = tags.find(tag => tag.startsWith('weaponProfile:'))?.slice('weaponProfile:'.length);
  const thrown = tags.includes('thrown');
  const die = Number(tags.find(tag => /^damageDie:\d+$/.test(tag))?.split(':')[1] ?? 0);
  const parsed = parseWeaponRuleTag(tags);
  const effectTag = tags.find(tag => tag.startsWith('v2weaponEffect:'));
  let effect: string | undefined;
  try { effect = effectTag ? decodeURIComponent(effectTag.slice('v2weaponEffect:'.length)) : undefined; } catch { effect = undefined; }
  const weaponRule = parsed && { ...parsed, ...effect && { effect } };
  return profile || thrown || die || weaponRule ? { ...(profile ? { profile } : {}), ...(thrown ? { thrown } : {}), ...(die ? { damageDie: die } : {}), ...weaponRule && { weaponRule } } : undefined;
}

/** The roll tag naming the damage rule (`requestRoll.weapon`) a requested attack carries as its weapon, by source instance key. */
export function weaponRuleTag(source: string, rule: string): string {
  return `v2weapon:${source}:${rule}`;
}

/**
 * The roll tag naming the effect (by key) whose rule is the attack's weapon (`requestRoll.weaponEffect`): the effect the
 * requesting rule applies, whose applied instance the chat Damage button runs. The key is URI-encoded, as tags are comma-separated.
 */
export function weaponEffectTag(effect: string): string {
  return `v2weaponEffect:${encodeURIComponent(effect)}`;
}

function parseWeaponRuleTag(tags: readonly string[]): { source: string; rule: string } | undefined {
  const tag = tags.find(item => item.startsWith('v2weapon:'));
  const body = tag?.slice('v2weapon:'.length) ?? '';
  const split = body.lastIndexOf(':');
  return split > 0 && split < body.length - 1 ? { source: body.slice(0, split), rule: body.slice(split + 1) } : undefined;
}

/**
 * A roll trigger's repeat of a posted roll: `title` names the trigger in the new roll's label, `source` names it in the advantage or
 * disadvantage contribution. `advantageDie`/`disadvantageDie` are the largest sizes the automation sources add.
 */
export interface RerollSpec { title: string; source: string; die: 'hope' | 'duality'; advantage?: boolean; disadvantage?: boolean;
  advantageDie?: AdvantageDie; disadvantageDie?: AdvantageDie }

/** The repeat of a posted roll described by `spec` (automation `dualityDice repeat`). */
export function rerollRequestFor(m: RollMessage, spec: RerollSpec, original?: RollRequest): RollRequest | null {
  const label = `${m.label ?? 'Roll'} - ${spec.title}`.slice(0, 80);
  const base = { ref: newRef(), actorId: m.actorId, weapon: m.weapon, rollSource: m.rollSource ?? original?.rollSource };
  if (spec.die === 'hope') return { ...base, label, expression: m.expression.startsWith('1d20+') ? '1d20' : '1d12',
    source: m.source?.split(',').includes('reaction') ? 'reroll,reaction' : 'reroll' };
  original ??= {
    label: m.label ?? 'Roll',
    expression: m.expression,
    kind: m.kind === 'duality' ? 'duality' : undefined,
    // A roll option's tag stays on its contribution, so its after-roll rules still find its dice on the repeat.
    // The host's breakdown names an absent source or note list as null; a request leaves them out (null is not a description).
    contributions: m.breakdown?.map(({ label: name, expression, notes, rollSource, option }) => ({ label: name, expression,
      ...notes && { notes }, ...rollSource && { rollSource }, ...option && { option } })),
    rollSource: m.rollSource,
    actorId: m.actorId,
    source: m.source,
    weapon: m.weapon,
  };
  if (m.helpAlly) {
    const used = new Set(m.helpAlly.sourceKeys);
    const contributions = original.contributions?.filter(part => !m.helpAlly!.labels.includes(part.label));
    original = { ...original, helpAdvantage: undefined,
      hostOptions: original.hostOptions?.filter(option => !used.has(option.key)),
      contributions,
      expression: contributions?.length ? contributions.map(part => part.expression).join('+').replace(/\+-/g, '-') : original.expression };
  }
  const advantage = spec.advantage;
  const disadvantage = !advantage && spec.disadvantage;
  const tags = (m.source ?? '').split(',').filter(tag => tag && !m.helpAlly?.sourceKeys.some(key => tag.startsWith(`option:${key}:`)));
  const advantageDie = spec.advantageDie ?? 6;
  const disadvantageDie = spec.disadvantageDie ?? 6;
  // The repeat pays nothing again, so its card lists no used options.
  return {
    ...original, ...base, label, usedOptions: undefined, source: (tags.includes('reroll') || !tags.length ? tags : [...tags, 'reroll']).join(','),
    expression: original.expression + (advantage ? `+1d${advantageDie}` : disadvantage ? `-1d${disadvantageDie}` : ''),
    contributions: [...(original.contributions ?? []), ...(advantage ? [{ label: `Advantage - ${spec.source}`.slice(0, 120), expression: `1d${advantageDie}` }]
      : disadvantage ? [{ label: `Disadvantage - ${spec.source}`.slice(0, 120), expression: `-1d${disadvantageDie}` }] : [])],
  };
}

function benefitButtons(m: ChatMessage | RollMessage, host: RollButtonHost): HTMLElement | null {
  const claims = m.actionBenefits;
  if (!claims || !host.playerId || m.fromId === host.playerId && !claims.allowSourceOwner
      || claims.sessionId !== host.sessionId?.()) return null;
  const box = el('div', { class: 'roll-actions' });
  let pending = false;
  const paint = async () => {
    const buttons: HTMLButtonElement[] = [];
    const controls: HTMLElement[] = [];
    if ((!m.actorId || host.isActorActive?.(m.actorId) !== false)
        && !claims.claimedBy.includes(host.playerId!) && !(claims.options.some(o => o.exclusiveClaim) && claims.claimedBy.length)
        && (claims.maxClaims === undefined || claims.claimedBy.length < claims.maxClaims)) {
      for (const actorId of host.actorIds?.() ?? []) {
        if (!claims.actorIds.includes(actorId)) continue;
        if (claims.excludeSourceActor && actorId === m.actorId) continue;
        const sheet = await host.sheet(actorId);
        if (!sheet) continue;
        for (const benefit of claims.options) {
          if (benefit.sourceOnly && actorId !== m.actorId) continue;
          // An automation option is a claim rule of the inviting character's source, which this sheet runs for its character.
          const v2 = benefit.source !== undefined && benefit.rule !== undefined;
          // Any other option is one the host builds itself with plain steps (Forager's choice of consumable): it is
          // claimed by its ID and the host applies it (claimActionBenefit). No catalog source offers such an option.
          const claim = v2 ? await sheet.bus.chatClaim?.({ id: m.id, ts: m.ts, claims, ...m.rollSource && { rollSource: m.rollSource } }, benefit.id)
            : hostOption(sheet, actorId, m, benefit.id);
          if (!claim) continue;
          // A claim option's button text is its required texts.chatButton (claim rules; the host's own options set it).
          if (!benefit.texts?.chatButton) {
            console.error(`Claim option "${benefit.id}" has no texts.chatButton; it is not offered.`);
            continue;
          }
          const button = el('button', { type: 'button', class: chatButtonClass(claim.style, 'secondary') },
            actionButtonText(benefit.texts.chatButton, { source: sheet.character.name, label: benefit.label, actor: sheet.character.name }, ''));
          setDisabledReason(button, claim.blocker);
          if (pending) button.disabled = true;
          button.addEventListener('click', async () => {
            if (pending) return;
            pending = true;
            buttons.forEach(b => { b.disabled = true; });
            try {
              await sheet.save.flush?.();
              const outcome = await claim.run();
              if (outcome.message) host.toast(outcome.message);
              if (!outcome.claimed) return;
              if (!claims.claimedBy.includes(host.playerId!)) claims.claimedBy.push(host.playerId!);
              // The action the claim opens starts on the sheet without holding up this card.
              if (outcome.open) void outcome.open().then(message => { if (message) host.toast(message); }, (e: Error) => host.toast(e.message));
            } catch (e) { host.toast((e as Error).message); }
            finally { pending = false; await paint(); }
          });
          buttons.push(button);
          controls.push(actionPreview(button, m.rollSource));
        }
      }
    }
    box.replaceChildren(...controls);
    box.hidden = !buttons.length;
  };
  box.addEventListener('refresh-roll-actions', () => { void paint().catch((e: Error) => host.toast(e.message)); });
  void paint().catch((e: Error) => host.toast(e.message));
  return box;
}

/** A host-built chat option (no claim rule): the host checks and applies it when it is claimed by its ID. */
function hostOption(sheet: RollButtonSheet, actorId: string, m: ChatMessage | RollMessage, benefitId: string)
  : { blocker?: string; style?: ChatButtonStyle; run(): Promise<{ claimed: boolean; message?: string; open?: () => Promise<string | undefined> }> } {
  return {
    run: async () => {
      await useSheetAction(sheet.save, { actorId, key: '', actionId: 'claim', benefitId, roll: { id: m.id, ts: m.ts } });
      return { claimed: true };
    },
  };
}

/**
 * A GM's adversary damage roll: every player gets "Take damage", which opens their active character's incoming-damage dialog
 * with the total and damage type filled in. Armor, mitigation and Apply stay the player's choice. A secret roll's button
 * fills in its hidden values but never names the amount (`rollButtons.takeDamage.secretTitle`).
 */
function takeDamageButtons(incoming: { damage: number; type: DamageType; secret: boolean; direct?: true }, host: RollButtonHost): HTMLElement | null {
  const takeDamage = host.takeDamage;
  if (!takeDamage || !host.playerId) return null;
  const box = el('div', { class: 'roll-actions' });
  const title = incoming.secret ? sharedText('rollButtons.takeDamage.secretTitle') : sharedText('rollButtons.takeDamage.title', { damage: incoming.damage });
  const button = el('button', { class: 'small primary take-damage', type: 'button', title },
    icon('shield'), sharedText('rollButtons.takeDamage.button'));
  button.addEventListener('click', () => {
    void (incoming.direct ? takeDamage(incoming.damage, incoming.type, true) : takeDamage(incoming.damage, incoming.type))
      .then(problem => { if (problem) host.toast(problem); }, (e: Error) => host.toast(e.message));
  });
  box.append(button);
  return box;
}

function chatDamageButtons(m: ChatMessage, host: RollButtonHost): HTMLElement | null {
  if (!m.actionDamage || !m.actorId || m.fromId !== host.playerId) return null;
  const box = el('div', { class: 'roll-actions' });
  const button = el('button', { class: 'small primary', type: 'button' }, m.actionDamage.label);
  button.addEventListener('click', async () => {
    try {
      const sheet = await host.sheet(m.actorId!);
      if (!sheet?.bus.spellDamage?.(m.rollSource?.name ?? sharedText('rollButtons.spellDamage'), m.actionDamage!.damage, false, () => {}, m.rollSource))
        host.toast(sharedText('rollButtons.openSheetSpell'));
    } catch (e) { host.toast((e as Error).message); }
  });
  box.append(actionPreview(button, m.rollSource));
  const refresh = () => { box.hidden = host.isActorActive?.(m.actorId!) === false; };
  box.addEventListener('refresh-roll-actions', refresh);
  refresh();
  return box;
}

function chatFollowUpButtons(m: ChatMessage, host: RollButtonHost): HTMLElement | null {
  const action = m.actionFollowUp;
  if (!action || !m.actorId || m.fromId !== host.playerId) return null;
  const box = el('div', { class: 'roll-actions' });
  const paint = async () => {
    box.replaceChildren();
    box.hidden = true;
    if (host.isActorActive?.(m.actorId!) === false) return;
    // A follow-up names its source instance and chat action rule; the button runs exactly that rule. A follow-up without a
    // source rule is not offered.
    if (action.source === undefined || action.rule === undefined) return;
    const sheet = await host.sheet(m.actorId!);
    const followUp = await sheet?.bus.chatFollowUp?.(action.source, action.rule);
    if (!followUp) return;
    const button = el('button', { type: 'button', class: chatButtonClass(followUp.style, 'primary') }, followUp.text);
    setDisabledReason(button, followUp.blocker);
    // One run at a time: its dice may still be rolling.
    let running = false;
    button.addEventListener('click', () => {
      if (running) return;
      running = true;
      button.disabled = true;
      void followUp.run().then(message => { if (message) host.toast(message); }, (e: Error) => host.toast(e.message))
        .finally(() => { running = false; button.disabled = !!followUp.blocker; });
    });
    box.append(actionPreview(button, followUp.rollSource));
    box.hidden = false;
  };
  box.addEventListener('refresh-roll-actions', () => { void paint().catch((e: Error) => host.toast(e.message)); });
  void paint().catch((e: Error) => host.toast(e.message));
  return box;
}

function restButtons(m: ChatMessage, host: RollButtonHost): HTMLElement | null {
  if (!m.restDice?.length || !m.actorId) return null;
  const box = el('div', { class: 'roll-actions' });
  let claiming = false;
  const paint = async () => {
    const buttons: HTMLButtonElement[] = [];
    const controls: HTMLElement[] = [];
    for (const actorId of host.isActorActive?.(m.actorId!) === false ? [] : host.actorIds?.() ?? []) {
      const sheet = await host.sheet(actorId);
      if (!sheet) continue;
      // A source's rest.reported rule offers each die of the report for a reroll, while it is usable.
      for (const [index, die] of m.restDice!.entries()) {
        if (die.used) continue;
        for (const reroll of await sheet.bus.restRerolls?.({ id: m.id, ts: m.ts }, { index, expression: die.expression, value: die.value }) ?? []) {
          if (reroll.blocker) continue;
          const resource = die.resource === 'hp' ? 'HP' : die.resource === 'stress' ? 'Stress' : die.resource === 'armor' ? 'Armor' : undefined;
          const button = el('button', { type: 'button', class: chatButtonClass(reroll.style, 'secondary') }, `${reroll.name}: reroll ${resource ?? `die ${index + 1}`} ${die.expression}`);
          button.disabled = claiming;
          button.addEventListener('click', async () => {
            if (claiming) return;
            claiming = true;
            buttons.forEach(b => { b.disabled = true; });
            try {
              await sheet.save.flush?.();
              const message = await reroll.run();
              if (message) host.toast(message);
            } catch (e) { host.toast((e as Error).message); }
            finally {
              claiming = false;
              await paint();
            }
          });
          buttons.push(button);
          controls.push(button);
        }
      }
    }
    box.replaceChildren(...controls);
    box.hidden = !buttons.length;
  };
  box.addEventListener('refresh-roll-actions', () => { void paint().catch((e: Error) => host.toast(e.message)); });
  void paint().catch((e: Error) => host.toast(e.message));
  return box;
}

function deathButtons(m: RollMessage, host: RollButtonHost): HTMLElement | null {
  if (m.deathMove !== 'risk' || !m.deathResult || !m.actorId || m.fromId !== host.playerId) return null;
  const box = el('div', { class: 'roll-actions' });
  let pending = false;
  const paint = async () => {
    const sheet = await host.sheet(m.actorId!);
    box.replaceChildren();
    const result = m.deathResult!;
    if (!sheet || result.claimed || ((sheet.character.permanentHp ?? 0) >= sheet.character.hp.slots)) return;
    const ref = sheet.character.pendingDeathRoll;
    if (!ref || ref.id !== m.id || ref.ts !== m.ts) return;
    const failed = result.outcome === 'fear' && !result.converted;
    if (failed && !result.undying) return;
    const button = el('button', { type: 'button', class: 'small primary' }, failed ? undyingTexts(m).title
      : sharedText(result.outcome === 'crit' ? 'death.recoveryDialog.clearAll' : 'death.recoveryDialog.apply'));
    button.disabled = pending;
    button.addEventListener('click', () => {
      if (pending || result.claimed) return;
      pending = true;
      button.disabled = true;
      openDeathRecovery(document.body, sheet.character, m, async recovery => {
        await sheet.save.flush?.();
        const current = sheet.character.pendingDeathRoll;
        if (!current || current.id !== m.id || current.ts !== m.ts) throw new Error(sharedText('rollButtons.deathNotPending'));
        await applyDeathRecovery(m.actorId!, { id: m.id, ts: m.ts }, recovery);
        if (recovery.undying) result.converted = true;
        else result.claimed = true;
        sheet.bus.notify();
      }, () => {
        pending = false;
        void paint().catch((e: Error) => host.toast(e.message));
      });
    });
    box.append(button);
  };
  box.addEventListener('refresh-roll-actions', () => { void paint().catch((e: Error) => host.toast(e.message)); });
  void paint().catch((e: Error) => host.toast(e.message));
  return box;
}

function incomingReactionButtons(m: ChatMessage, host: RollButtonHost): HTMLElement | null {
  if (!m.incomingDamage || !m.actorId) return null;
  const box = el('div', { class: 'roll-actions' });
  // Each reaction is used at most once per damage report and character on this connection.
  const usedAllyReactions = currentSession().usedAllyReactions;
  const paint = async () => {
    const buttons: HTMLElement[] = [];
    if (host.isActorActive?.(m.actorId!) !== false) for (const id of host.actorIds?.() ?? []) {
      if (id === m.actorId) continue;
      const sheet = await host.sheet(id);
      if (!sheet) continue;
      // The automation actions offered on an ally's damage (trigger `offer: "allyDamage"`). Each is used
      // at most once per damage report (and character), like the one claim of a roll's reaction.
      for (const reaction of await sheet.bus.allyDamageReactions?.() ?? []) {
        const used = `${m.id}:${m.ts}:${id}:${reaction.key}`;
        const button = el('button', { type: 'button', class: chatButtonClass(reaction.style, 'secondary') }, reaction.text);
        setDisabledReason(button, usedAllyReactions.has(used) ? sharedText('rollButtons.allyReactionUsed') : reaction.blocker,
          sharedText('rollButtons.allyReactionHint'));
        button.addEventListener('click', () => {
          if (usedAllyReactions.has(used)) return;
          usedAllyReactions.add(used);
          setDisabledReason(button, sharedText('rollButtons.allyReactionUsed'));
          void reaction.run().then(message => { if (message) host.toast(message); }, (e: Error) => {
            // A run that failed outright (nothing posted) may be tried again.
            usedAllyReactions.delete(used);
            button.disabled = false;
            host.toast(e.message);
          });
        });
        buttons.push(actionPreview(button, reaction.rollSource));
      }
    }
    box.replaceChildren(...buttons);
    box.hidden = !buttons.length;
  };
  box.addEventListener('refresh-roll-actions', () => { void paint().catch((e: Error) => host.toast(e.message)); });
  void paint().catch((e: Error) => host.toast(e.message));
  return box;
}

/** Whether a posted roll is a weapon attack, whose card offers the weapon's Damage button. */
export function isWeaponAttack(m: RollMessage): boolean {
  return !!m.weapon && !!m.source?.split(',').includes('attack');
}

/**
 * Opens the weapon damage roll of a weapon attack `m` on the roller's sheet (the roll card's Damage button, and the Tag Team
 * Roll panel's Roll damage): the attack's outcome, Fear die, Proficiency, linked damage and attack options carry over. A Tag
 * Team roll whose team picked a roll deals its damage with the picked roll's critical, Fear die and outcome.
 */
export function rollWeaponDamage(m: RollMessage, sheet: RollButtonSheet, host: Pick<RollButtonHost, 'toast'>): void {
  const ctx = rollContext(withTagTeamResult(m, liveTagTeams()));
  const critical = !!ctx && ctx.kind !== 'damage' && ctx.hope === ctx.fear;
  const proficiency = Number(m.source?.split(',').find(tag => /^proficiency:\d+$/.test(tag))?.split(':')[1] ?? 0);
  const linkedBonus = Number(m.source?.split(',').find(tag => /^linkedDamage:-?\d+$/.test(tag))?.split(':')[1] ?? 0);
  const attack = attackDamageContext(m);
  const fear = ctx?.kind !== 'damage' ? ctx?.fear : undefined;
  const outcome = critical ? 'critical' : ctx?.outcome ?? (ctx && ctx.hope > ctx.fear ? 'hope' : 'fear');
  const extra = attack ? [attack] as const : [] as const;
  const tags = m.source?.split(',') ?? [];
  // The option that added the linked damage names its source (`linkedDamageSource:<sheet key>`): the roll's own snapshot of
  // it, else the sheet's current one.
  const linkedKey = tags.find(tag => tag.startsWith('linkedDamageSource:'))?.slice('linkedDamageSource:'.length);
  const linkedName = linkedKey?.slice(linkedKey.indexOf(':') + 1).split('/').at(-1);
  const linkedSource = linkedBonus && linkedKey ? m.breakdown?.find(detail => detail.rollSource?.name === linkedName)?.rollSource
    ?? rollSourceFor(sheet.character, linkedKey) : undefined;
  const opened = linkedBonus && linkedSource
    ? sheet.bus.damage?.(m.weapon!, critical, fear, proficiency, linkedBonus, undefined, outcome, attack, linkedSource)
    : linkedBonus
    ? sheet.bus.damage?.(m.weapon!, critical, fear, proficiency, linkedBonus, undefined, outcome, ...extra)
    : sheet.bus.damage?.(m.weapon!, critical, fear, proficiency, undefined, undefined, outcome, ...extra);
  if (!opened) host.toast(`${m.weapon} is no longer equipped.`);
}

/** Reports a source whose roll reward bonus could not be evaluated once per connection: a card repaints often. */
function reportRewardProblem(host: RollButtonHost, key: string, message: string): void {
  const reportedRewardProblems = currentSession().reportedRewardProblems;
  if (reportedRewardProblems.has(key)) return;
  reportedRewardProblems.add(key);
  host.toast(sharedText('rollButtons.rewardsUnavailable', { problem: message }));
}

export function rollButtons(m: RollMessage | ChatMessage, host: RollButtonHost): HTMLElement | null {
  if ('text' in m) {
    const children = [reactionPromptButtons(m, host), groupPromptButtons(m, host), benefitButtons(m, host), restButtons(m, host), chatDamageButtons(m, host), chatFollowUpButtons(m, host), incomingReactionButtons(m, host)].filter((node): node is HTMLElement => !!node);
    return children.length === 1 ? children[0] : children.length ? el('div', {}, ...children) : null;
  }
  if (m.deathMove) return deathButtons(m, host);
  const incoming = adversaryDamageTaken(m);
  if (incoming) return takeDamageButtons(incoming, host);
  const actorId = m.actorId;
  const ctx = rollContext(m);
  if (!(ctx || actorId || host.actorIds?.().length)) return null;
  const box = el('div', { class: 'roll-actions' });
  let claiming = false;

  const paint = (sheets: Array<{ actorId: string; sheet: RollButtonSheet }>, v2: readonly ChatRollAction[] = []) => {
    const sections: Record<RollActionSection, HTMLElement[]> = { result: [], feature: [], other: [] };
    const buttons = sections.result;
    const rolledActor = actorId ? sheets.find((entry) => entry.actorId === actorId) : undefined;
    const critical = !!ctx && ctx.kind !== 'damage' && ctx.hope === ctx.fear;
    const withHope = !!ctx && ctx.kind !== 'damage' && !ctx.source.split(',').includes('reaction')
      && (critical || (ctx.outcome ?? (ctx.hope > ctx.fear ? 'hope' : 'fear')) === 'hope');
    // A Tag Team roll's Hope is claimed on the Tag Team Roll panel (the host refuses its roll reward).
    if (rolledActor && withHope && m.fromId === host.playerId && m.rewardClaimed === false && !isTagTeamRoll(m)) {
      const { character: c, save } = rolledActor.sheet;
      // Automation roll reward bonuses join the same claim; the host reads their amounts from the named rules.
      let bonus: RollRewardBonus = { hope: 0, stress: 0, rules: [] };
      try { bonus = rolledActor.sheet.bus.chatRollReward?.(m as RollMessage) ?? bonus; }
      catch (error) { reportRewardProblem(host, `sheet:${rolledActor.actorId}`, (error as Error).message); }
      for (const problem of bonus.problems ?? []) reportRewardProblem(host, `${rolledActor.actorId}:${problem.source}`, problem.message);
      const hope = 1 + bonus.hope;
      const stressBonus = critical ? bonus.stress : 0;
      const reward = el('button', { class: 'small primary', type: 'button' },
        critical ? sharedText('rollButtons.reward.critical', { hope, stress: 1 + stressBonus }) : sharedText('rollButtons.reward.hope', { hope }));
      reward.disabled = claiming || (c.hope.on >= c.hope.slots && (!critical || c.stress.on <= 0));
      reward.title = sharedText(reward.disabled ? 'rollButtons.reward.atMaximum' : 'rollButtons.reward.claim');
      reward.addEventListener('click', async () => {
        if (claiming || m.rewardClaimed) return;
        claiming = true;
        reward.disabled = true;
        try {
          await save.flush?.();
          await claimRollReward(rolledActor.actorId, { id: m.id, ts: m.ts }, undefined, bonus.rules);
          m.rewardClaimed = true;
          await paintFor();
        } catch (error) {
          host.toast((error as Error).message);
        } finally {
          claiming = false;
          if (!m.rewardClaimed) void paintFor().catch((error: Error) => host.toast(error.message));
        }

      });
      buttons.push(reward);
    }
    if (rolledActor && isWeaponAttack(m)) {
      const damage = el('button', { class: 'small primary', type: 'button', title: sharedText('rollButtons.damageTitle', { weapon: m.weapon! }) },
        sharedText('rollButtons.damage'));
      damage.addEventListener('click', () => rollWeaponDamage(m, rolledActor.sheet, host));
      buttons.push(actionPreview(damage, rollSourceFor(rolledActor.sheet.character, `weapon:${m.weapon}`)));
    }

    for (const action of v2) sections[action.section].push(action.element);
    const groups = (Object.keys(sections) as RollActionSection[]).filter(section => sections[section].length)
      .map(section => el('div', { class: `roll-action-group ${section}`, role: 'group', ariaLabel: sectionLabel(section) }, ...sections[section]));
    box.replaceChildren(...groups);
    box.hidden = groups.length === 0;
  };

  const paintFor = async () => {
    const ids = new Set([...(host.actorIds?.() ?? []), ...(actorId ? [actorId] : [])]);
    const values = await Promise.all([...ids].map(async (id) => {
      const sheet = await host.sheet(id);
      return sheet ? { actorId: id, sheet } : undefined;
    }));
    const sheets = values.filter((value): value is { actorId: string; sheet: RollButtonSheet } => !!value);
    // Automation after-roll triggers: each sheet this client controls offers its rules for the roll; the sheet selects them by
    // audience (self on its own roll, ally on another character's roll, any on both).
    const v2 = (await Promise.all(sheets.map(entry => entry.sheet.bus.rollActions?.(m, host.playerId).catch((error: Error) => {
      host.toast(sharedText('rollButtons.triggersUnavailable', { problem: error.message }));
      return [];
    }) ?? []))).flat();
    paint(sheets, v2);
  };

  box.hidden = true;
  box.addEventListener('refresh-roll-actions', () => { void paintFor().catch((error: Error) => host.toast(error.message)); });
  void paintFor().catch((error: Error) => host.toast(error.message));
  const benefits = benefitButtons(m, host);
  return benefits ? el('div', {}, box, benefits) : box;
}

/**
 * The Lead and Support buttons of a Group Action Roll prompt for the player's characters not yet in it; they follow the live
 * group action (map state `groupActions`) and are gone once it ended.
 */
function groupPromptButtons(m: ChatMessage, host: RollButtonHost): HTMLElement | null {
  const id = m.groupActionPrompt?.id;
  if (!id || !host.actorIds) return null;
  const box = el('div', { class: 'roll-actions group-action-prompt-actions' });
  const paint = () => {
    const group = liveGroupAction(id);
    const actorIds = host.actorIds?.() ?? [];
    const actors = (host.targetActors?.() ?? []).filter(actor => actorIds.includes(actor.id));
    const buttons = group ? groupActionButtons(group, { ownActors: () => actors, sheet: id => host.sheet(id), toast: text => host.toast(text) }) : [];
    box.replaceChildren(...buttons);
    box.hidden = !buttons.length;
  };
  box.addEventListener('refresh-roll-actions', paint);
  paint();
  return box;
}

/**
 * The roll buttons of a reaction prompt for the player's characters; while its reaction roll is open (map state `reactionRolls`)
 * they record the roll and go once a character rolled for it, afterwards they open a plain reaction roll.
 */
function reactionPromptButtons(m: ChatMessage, host: RollButtonHost): HTMLElement | null {
  const prompt = m.reactionPrompt;
  if (!prompt) return null;
  if (!(host.actorIds?.() ?? []).length) return null;
  const box = el('div', { class: 'roll-actions reaction-prompt-actions' });
  const paint = () => {
    const actorIds = host.actorIds?.() ?? [];
    const actors = host.targetActors?.() ?? [];
    const own = actorIds.map(id => actors.find(actor => actor.id === id) ?? { id, name: id } as Actor);
    const buttons = reactionRollButtons(prompt.trait, liveReactionRoll(prompt.id), { ownActors: () => own, sheet: id => host.sheet(id), toast: text => host.toast(text) });
    box.replaceChildren(...buttons);
    box.hidden = !buttons.length;
  };
  box.addEventListener('refresh-roll-actions', paint);
  paint();
  return box;
}
