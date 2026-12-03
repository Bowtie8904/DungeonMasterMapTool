// Buttons shown under a roll in the chat, only to the player who rolled it, in three groups:
// roll results (Hope, weapon and feature damage), effects of the feature that made the roll, and other features' roll triggers.

import { el } from '../login';
import { sourcePreview } from '../chat';
import { applyDeathRecovery, claimRollReward } from '../api';
import { useSheetAction, type SheetSave } from './persist';
import { openDeathRecovery } from './death-view';
import type { ChatMessage, RollMessage, RollSource } from '../protocol';
import type { AdvantageDie, CharacterSheet } from './data';
import { formatText } from './texts';
import { actionBlocker, actionButtonText, actionTextVars, activeFeatures, activeWeapons, automationSources, availableRollOptions, availableRollTriggers, costText, evalValue, resourceDefinitions, rollAdvantageDie, rollDisadvantageDie, rollTriggerSection, runAction, usesLeft } from './engine';
import { activeCardSources } from './copycat';
import { rollSourceFor } from './roll-source';
import type { Automation, AvailableRollTrigger, RollActionSection, RollContext } from './engine';
import type { RollRequest, SheetBus } from './view';
import type { V2ChatAction } from './v2-sheet';
import type { RollRewardBonus } from '../automation-v2/surfaces';
import { criticalMeleeBonus } from './brawler';
import { chooseRollModification, damageDieChoices } from './sorcerer-view';
import { chooseWarlockAmount } from './warlock-view';
import { chooseActionAmount } from './amount-view';
import { openSplendorAction } from './splendor-view';
import { pickActor } from '../actor-picker';
import type { Actor } from '../protocol';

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
  supportsRollRewards?: () => boolean;
  supportsPartyFeatures?: () => boolean;
  supportsGuardianRolls?: () => boolean;
  supportsDualityDieBonus?: () => boolean;
  supportsSeraphAutomation?: () => boolean;
  supportsSorcererAutomation?: () => boolean;
  supportsWarlockAutomation?: () => boolean;
  supportsWitchAutomation?: () => boolean;
  supportsDomainCardAutomation?: () => boolean;
  supportsSplendorAutomation?: () => boolean;
  supportsBloodAutomation?: () => boolean;
  supportsGlancingBlowDamage?: () => boolean;
  supportsWarriorAutomation?: () => boolean;
  supportsWeaponAutomation?: () => boolean;
  sessionId?: () => string;
  supportsDeathMoveOptions?: () => boolean;
}

/**
 * Task Z5: the tag of a plain chat roll a v2 rule posted (`requestChatRoll` without damage or spent resource), which v1's
 * card-named roll contexts below never claim: the v2 Invigoration's Hope dice carry v1's `featureAction:` tag for its own trigger.
 */
export const V2_PLAIN_ROLL_TAG = 'v2plain';

/** Context of a finished duality or damage roll. */
export function rollContext(m: RollMessage): RollContext | null {
  if (m.deathMove) return null;
  const resourceOnes = (m.breakdown ?? []).filter(detail => detail.rolls.includes(1))
    .flatMap(detail => (detail.notes ?? []).filter(note => note.label === 'Dice resource').map(note => note.impact));
  if (m.kind !== 'duality' && m.source?.split(',').includes('damage')) {
    return { source: m.source, hope: 0, fear: 0, total: m.total, weapon: m.weapon, kind: 'damage', resourceOnes, dice: m.rolls as number[], deathrun: m.deathrun, damageSource: m.rollSource?.name };
  }
  if (m.kind !== 'duality' && !m.source?.split(',').includes(V2_PLAIN_ROLL_TAG) && (m.source?.includes('featureAction:card:Redirect:use')
      || m.source?.split(',').some(tag => tag === 'card:Invigoration' || tag.endsWith('/Invigoration'))
      || m.source?.split(',').some(tag => tag.startsWith('featureAction:') && tag.includes('Invigoration:'))))
    return { source: m.source, hope: 0, fear: 0, total: m.total, kind: 'damage', dice: m.rolls as number[] };
  const values = Array.isArray(m.rolls) ? m.rolls.filter((v): v is number => typeof v === 'number') : [];
  if (m.kind !== 'duality' || values.length < 2) return null;
  return { source: m.source ?? '', hope: values[0], fear: values[1], total: m.total, outcome: m.outcome, weapon: m.weapon, difficulty: m.difficulty, resourceOnes } as RollContext;
}

const SECTION_BUTTON_CLASS: Record<RollActionSection, string> = { result: 'small primary', feature: 'small', other: 'small related' };
const SECTION_LABEL: Record<RollActionSection, string> = { result: 'Roll result', feature: 'Feature effects', other: 'Other features' };

function actionPreview(button: HTMLButtonElement, source: RollSource | undefined): HTMLElement {
  if (!source?.text?.trim()) return button;
  const detail = button.title;
  if (detail) button.setAttribute('data-chat-action-detail', detail);
  button.title = '';
  const anchor = el('div', { class: 'action-source-anchor' }, button);
  sourcePreview(anchor, source, button, detail.trim() === source.name.trim() ? undefined : detail);
  if (button.disabled) {
    anchor.tabIndex = 0;
    anchor.setAttribute('aria-label', `${button.textContent}. Unavailable`);
    anchor.setAttribute('aria-describedby', button.getAttribute('aria-describedby')!);
  }
  return anchor;
}

function rewardSource(c: CharacterSheet, reward: NonNullable<Automation['hopeReward']>): RollSource | undefined {
  const feature = [...activeFeatures(c), ...c.heritage].find(item => item.automation?.hopeReward === reward);
  return feature ? rollSourceFor(c, `feat:${feature.name}`) : undefined;
}

function newRef(): string {
  return Math.random().toString(36).slice(2, 12);
}

function triggerVars(t: AvailableRollTrigger) {
  return actionTextVars({ source: t.source, action: t.trigger });
}

function openTokenGain(t: AvailableRollTrigger, cost: string, submit: (amount: number) => Promise<void>, onClose: () => void): void {
  const max = t.trigger.tokenGain!.max;
  const dialog = el('dialog', { class: 'dh dh-rolldlg', ariaLabel: t.trigger.label });
  const amount = el('input', { type: 'number', min: '1', max: String(max), step: '1', value: '1', ariaLabel: 'HP marked by the target' });
  const error = el('div', { class: 'error', role: 'alert' });
  const cancel = el('button', { type: 'button' }, 'Cancel');
  const go = el('button', { type: 'button', class: 'primary' }, actionButtonText(t.trigger.texts?.chatButton, t.trigger.label, triggerVars(t), cost));
  let pending = false;
  cancel.addEventListener('click', () => dialog.close());
  dialog.addEventListener('cancel', (event) => { if (pending) event.preventDefault(); });
  dialog.addEventListener('close', () => { dialog.remove(); onClose(); }, { once: true });
  go.addEventListener('click', async () => {
    if (pending) return;
    const n = amount.valueAsNumber;
    if (!Number.isInteger(n) || n < 1 || n > max) {
      error.textContent = `Enter a whole number from 1 to ${max}.`;
      return;
    }
    pending = true;
    go.disabled = cancel.disabled = amount.disabled = true;
    error.textContent = '';
    try { await submit(n); dialog.close(); }
    catch (e) { error.textContent = (e as Error).message; }
    finally { pending = false; go.disabled = cancel.disabled = amount.disabled = false; }
  });
  dialog.append(el('h4', {}, actionButtonText(t.trigger.texts?.chatButton, t.trigger.label, triggerVars(t), '')),
    el('p', { class: 'muted' }, t.trigger.description ?? 'Enter the tokens gained.'),
    el('label', {}, `HP marked by the target (1-${max})`, amount), error, el('div', { class: 'acts' }, cancel, go));
  document.body.append(dialog);
  dialog.showModal();
  amount.focus();
  amount.select();
}

function openHopeAmount(t: AvailableRollTrigger, c: CharacterSheet, submit: (amount: number) => Promise<void>, onClose: () => void): void {
  const dialog = el('dialog', { class: 'dh dh-rolldlg', ariaLabel: t.trigger.label });
  const amount = el('input', { type: 'number', min: '1', max: String(c.hope.on), step: '1', value: '1', ariaLabel: 'Hope to spend' });
  const error = el('div', { class: 'error', role: 'alert' });
  const cancel = el('button', { type: 'button' }, 'Cancel');
  const go = el('button', { type: 'button', class: 'primary' }, 'Spend Hope');
  let pending = false;
  cancel.addEventListener('click', () => dialog.close());
  dialog.addEventListener('cancel', event => { if (pending) event.preventDefault(); });
  dialog.addEventListener('close', () => { dialog.remove(); onClose(); }, { once: true });
  go.addEventListener('click', async () => {
    if (pending) return;
    const n = amount.valueAsNumber;
    if (!Number.isInteger(n) || n < 1 || n > c.hope.on) {
      error.textContent = `Enter a whole number from 1 to ${c.hope.on}.`;
      return;
    }
    pending = true;
    go.disabled = cancel.disabled = amount.disabled = true;
    error.textContent = '';
    try { await submit(n); dialog.close(); }
    catch (e) { error.textContent = (e as Error).message; }
    finally { pending = false; go.disabled = cancel.disabled = amount.disabled = false; }
  });
  dialog.append(el('h4', {}, actionButtonText(t.trigger.texts?.chatButton, t.trigger.label, triggerVars(t), '')), el('p', { class: 'muted' }, 'Spend 1 Hope for yourself and 1 additional Hope for each willing creature.'),
    el('label', {}, 'Hope to spend', amount), error, el('div', { class: 'acts' }, cancel, go));
  document.body.append(dialog);
  dialog.showModal();
  amount.focus();
  amount.select();
}

/** Attack-linked damage changes carried by source tags (Versatile profile, Devastating d20). */
export function attackDamageContext(m: Pick<RollMessage, 'source'>): { profile?: string; damageDie?: number; v2Weapon?: { source: string; rule: string; effect?: string } } | undefined {
  const tags = m.source?.split(',') ?? [];
  const profile = tags.find(tag => tag.startsWith('weaponProfile:'))?.slice('weaponProfile:'.length);
  const die = Number(tags.find(tag => /^damageDie:\d+$/.test(tag))?.split(':')[1] ?? 0);
  const parsed = parseV2WeaponTag(tags);
  const effectTag = tags.find(tag => tag.startsWith('v2weaponEffect:'));
  let effect: string | undefined;
  try { effect = effectTag ? decodeURIComponent(effectTag.slice('v2weaponEffect:'.length)) : undefined; } catch { effect = undefined; }
  const v2Weapon = parsed && { ...parsed, ...effect && { effect } };
  return profile || die || v2Weapon ? { ...(profile ? { profile } : {}), ...(die ? { damageDie: die } : {}), ...v2Weapon && { v2Weapon } } : undefined;
}

/** The roll tag naming the v2 damage rule (`requestRoll.weapon`) a requested attack carries as its weapon, by source instance key (G2c). */
export function v2WeaponTag(source: string, rule: string): string {
  return `v2weapon:${source}:${rule}`;
}

/**
 * The roll tag naming the effect (by key) whose rule is the attack's weapon (task G2e, `requestRoll.weaponEffect`): the effect the
 * requesting rule applies, whose applied instance the chat Damage button runs. The key is URI-encoded, as tags are comma-separated.
 */
export function v2WeaponEffectTag(effect: string): string {
  return `v2weaponEffect:${encodeURIComponent(effect)}`;
}

function parseV2WeaponTag(tags: readonly string[]): { source: string; rule: string } | undefined {
  const tag = tags.find(item => item.startsWith('v2weapon:'));
  const body = tag?.slice('v2weapon:'.length) ?? '';
  const split = body.lastIndexOf(':');
  return split > 0 && split < body.length - 1 ? { source: body.slice(0, split), rule: body.slice(split + 1) } : undefined;
}

/**
 * A roll trigger's repeat of a posted roll: `title` names the trigger in the new roll's label, `source` names it in the advantage or
 * disadvantage contribution. `advantageDie`/`disadvantageDie` are the largest sizes automation v2 sources add to v1's own.
 */
export interface RerollSpec { title: string; source: string; die: 'hope' | 'duality'; advantage?: boolean; disadvantage?: boolean;
  advantageDie?: AdvantageDie; disadvantageDie?: AdvantageDie }

/** Request repeating the roll (optionally with advantage) or rolling only the Hope Die again. */
export function rerollRequest(m: RollMessage, t: AvailableRollTrigger, original?: RollRequest, roller?: CharacterSheet): RollRequest | null {
  return rerollRequestFor(m, { title: t.trigger.texts?.roll ? formatText(t.trigger.texts.roll, triggerVars(t)) : t.trigger.label,
    source: t.source, die: t.trigger.reroll === 'hope' ? 'hope' : 'duality', advantage: t.trigger.advantage, disadvantage: t.trigger.disadvantage },
  original, roller);
}

/** The repeat of a posted roll described by `spec`: v1 roll triggers and automation v2 `dualityDice repeat` post the same request. */
export function rerollRequestFor(m: RollMessage, spec: RerollSpec, original?: RollRequest, roller?: CharacterSheet): RollRequest | null {
  const label = `${m.label ?? 'Roll'} - ${spec.title}`.slice(0, 80);
  const base = { ref: newRef(), actorId: m.actorId, weapon: m.weapon, rollSource: m.rollSource ?? original?.rollSource };
  if (spec.die === 'hope') return { ...base, label, expression: m.expression.startsWith('1d20+') ? '1d20' : '1d12',
    source: m.source?.split(',').includes('reaction') ? 'reroll,reaction' : 'reroll' };
  original ??= {
    label: m.label ?? 'Roll',
    expression: m.expression,
    kind: m.kind === 'duality' ? 'duality' : undefined,
    // A roll option's tag stays on its contribution (task G2e), so its after-roll rules still find its dice on the repeat.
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
  const targets = tags.includes('action') || tags.includes('reaction') ? tags : ['action', ...tags];
  const weapon = roller && advantage ? activeWeapons(roller).find(candidate => candidate.name === m.weapon) : undefined;
  const selected = roller && advantage ? availableRollOptions(roller, targets, weapon).filter(option =>
    (option.option.required || tags.includes(`option:${option.key}:${option.option.id}`))
      && !actionBlocker(roller, option.key, option.automation, option.option)) : [];
  const advantageDie = rollAdvantageDie(selected, spec.advantageDie);
  const disadvantageDie = roller ? rollDisadvantageDie(roller, spec.disadvantageDie) : spec.disadvantageDie ?? 6;
  return {
    ...original, ...base, label, source: (tags.includes('reroll') || !tags.length ? tags : [...tags, 'reroll']).join(','),
    expression: original.expression + (advantage ? `+1d${advantageDie}` : disadvantage ? `-1d${disadvantageDie}` : ''),
    contributions: [...(original.contributions ?? []), ...(advantage ? [{ label: `Advantage - ${spec.source}`.slice(0, 120), expression: `1d${advantageDie}` }]
      : disadvantage ? [{ label: `Disadvantage - ${spec.source}`.slice(0, 120), expression: `-1d${disadvantageDie}` }] : [])],
  };
}

function benefitButtons(m: ChatMessage | RollMessage, host: RollButtonHost): HTMLElement | null {
  const claims = m.actionBenefits;
  if (!claims || !host.supportsPartyFeatures?.() || !host.playerId || m.fromId === host.playerId && !claims.allowSourceOwner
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
          // Task G3b2: a v2 option is a claim rule of the inviting character's source, which this sheet runs for its character.
          const v2 = benefit.source !== undefined && benefit.rule !== undefined;
          const claim = v2 ? await sheet.bus.v2Claim?.({ id: m.id, ts: m.ts, claims }, benefit.id) : undefined;
          if (v2 && !claim) continue;
          if (!v2 && (benefit.sourceOnly || benefit.cost || benefit.steps.some(step => step.effect?.requiresSourceEffect))
              && !host.supportsBloodAutomation?.()) continue;
          if (!v2 && (benefit.transferStress || benefit.steps.some(step => step.effect?.rest)) && !host.supportsDomainCardAutomation?.()) continue;
          const button = el('button', { type: 'button', class: 'small' },
            actionButtonText(benefit.texts?.chatButton, benefit.label, { source: sheet.character.name, label: benefit.label, actor: sheet.character.name }, ''));
          const blocker = claim ? claim.blocker : actionBlocker(sheet.character, '', {}, { id: benefit.id, label: benefit.label, cost: benefit.cost });
          button.disabled = pending || !!blocker;
          if (blocker) button.title = blocker;
          button.addEventListener('click', async () => {
            if (pending) return;
            pending = true;
            buttons.forEach(b => { b.disabled = true; });
            try {
              if (claim) {
                await sheet.save.flush?.();
                const outcome = await claim.run();
                if (outcome.message) host.toast(outcome.message);
                if (!outcome.claimed) return;
                if (!claims.claimedBy.includes(host.playerId!)) claims.claimedBy.push(host.playerId!);
                // Task G3x: the action the claim opens (v1's featureAction) starts on the sheet without holding up this card.
                if (outcome.open) void outcome.open().then(message => { if (message) host.toast(message); }, (e: Error) => host.toast(e.message));
                return;
              }
              let amount: number | undefined;
              if (benefit.transferStress) {
                amount = await chooseStressTransfer(Math.min(sheet.character.stress.on, claims.stressCapacity ?? 0));
                if (amount === undefined) return;
              }
              await sheet.save.flush?.();
              await useSheetAction(sheet.save, { actorId, key: '', actionId: 'claim', benefitId: benefit.id, amount, roll: { id: m.id, ts: m.ts } });
              if (!claims.claimedBy.includes(host.playerId!)) claims.claimedBy.push(host.playerId!);
              if (benefit.featureAction) {
                if (!sheet.bus.featureAction?.(benefit.featureAction.name, benefit.featureAction.id))
                  host.toast('Cannonball is prepared. Open its effect on your sheet to make the throw.');
              }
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

function chooseStressTransfer(max: number): Promise<number | undefined> {
  return new Promise(resolve => {
    const dialog = el('dialog', { class: 'dh dh-rolldlg', ariaLabel: 'Transfer Stress' });
    const amount = el('input', { type: 'number', min: '1', max: String(max), step: '1', value: '1', ariaLabel: 'Stress to transfer' });
    const error = el('div', { class: 'error', role: 'alert' });
    const cancel = el('button', { type: 'button' }, 'Cancel');
    const go = el('button', { type: 'button', class: 'primary', disabled: max < 1 }, 'Transfer Stress');
    let selected: number | undefined;
    cancel.addEventListener('click', () => dialog.close());
    go.addEventListener('click', () => {
      if (!Number.isInteger(amount.valueAsNumber) || amount.valueAsNumber < 1 || amount.valueAsNumber > max) {
        error.textContent = `Enter a whole number from 1 to ${max}.`;
        return;
      }
      selected = amount.valueAsNumber;
      dialog.close();
    });
    dialog.addEventListener('close', () => { dialog.remove(); resolve(selected); }, { once: true });
    dialog.append(el('h4', {}, 'Share the Burden'), el('p', {}, `Transfer up to ${max} marked Stress. The caster gains 1 Hope per Stress received.`),
      amount, error, el('div', { class: 'acts' }, cancel, go));
    document.body.append(dialog);
    dialog.showModal();
  });
}

function chatDamageButtons(m: ChatMessage, host: RollButtonHost): HTMLElement | null {
  if (!m.actionDamage || !m.actorId || m.fromId !== host.playerId || !host.supportsDomainCardAutomation?.()) return null;
  const box = el('div', { class: 'roll-actions' });
  const button = el('button', { class: 'small primary', type: 'button' }, m.actionDamage.label);
  button.addEventListener('click', async () => {
    try {
      const sheet = await host.sheet(m.actorId!);
      if (!sheet?.bus.spellDamage?.(m.rollSource?.name ?? 'Spell damage', m.actionDamage!.damage, false, () => {}, m.rollSource))
        host.toast('Open this character sheet to roll spell damage.');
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
  if (!action || !m.actorId || m.fromId !== host.playerId || !host.supportsDomainCardAutomation?.()) return null;
  const box = el('div', { class: 'roll-actions' });
  const paint = async () => {
    box.replaceChildren();
    box.hidden = true;
    if (host.isActorActive?.(m.actorId!) === false) return;
    const sheet = await host.sheet(m.actorId!);
    if (action.source !== undefined && action.rule !== undefined) {
      // A v2 follow-up (task G2e) names its source instance and chat action rule; the button runs exactly that rule.
      const followUp = await sheet?.bus.v2FollowUp?.(action.source, action.rule);
      if (!followUp) return;
      const button = el('button', { type: 'button', class: 'small primary' }, followUp.text);
      button.disabled = !!followUp.blocker;
      button.title = followUp.blocker ?? '';
      button.addEventListener('click', () => {
        void followUp.run().then(message => { if (message) host.toast(message); }, (e: Error) => host.toast(e.message));
      });
      box.append(actionPreview(button, followUp.rollSource));
      box.hidden = false;
      return;
    }
    const source = sheet && activeCardSources(sheet.character).find(source => source.name === action.name);
    const definition = source?.auto?.actions?.find(candidate => candidate.id === action.id && candidate.chatOnly && candidate.actionRoll);
    if (!sheet || !source?.auto || !definition) return;
    const button = el('button', { type: 'button', class: 'small primary' }, actionButtonText(definition.texts?.chatButton, action.label, actionTextVars({ actor: sheet.character.name, source: source.name, action: definition }), ''));
    const blocked = actionBlocker(sheet.character, source.key, source.auto, definition);
    button.disabled = !!blocked;
    button.title = blocked ?? '';
    button.addEventListener('click', () => {
      if (!sheet.bus.featureAction?.(action.name, action.id))
        host.toast('This follow-up roll is no longer available.');
    });
    box.append(actionPreview(button, rollSourceFor(sheet.character, source.key)));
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
      for (const feature of [...sheet.character.features, ...sheet.character.heritage].filter(f => f.automation?.restReroll)) {
        const key = `feat:${feature.name}`;
        if (usesLeft(sheet.character, key, feature.automation!) === 0) continue;
        m.restDice!.forEach((die, index) => {
          if (die.used) return;
          const resource = die.resource === 'hp' ? 'HP' : die.resource === 'stress' ? 'Stress' : die.resource === 'armor' ? 'Armor' : undefined;
          const button = el('button', { type: 'button', class: 'small' },
            `${feature.name}: reroll ${resource ?? `die ${index + 1}`} ${die.expression}`);
          button.disabled = claiming;
          button.addEventListener('click', async () => {
            if (claiming) return;
            claiming = true;
            buttons.forEach(b => { b.disabled = true; });
            try {
              await sheet.save.flush?.();
              await useSheetAction(sheet.save, { actorId, key, actionId: 'reroll', roll: { id: m.id, ts: m.ts }, restDie: index });
              die.used = true;
            } catch (e) { host.toast((e as Error).message); }
            finally {
              claiming = false;
              await paint();
            }
          });
          buttons.push(button);
          controls.push(actionPreview(button, rollSourceFor(sheet.character, key)));
        });
      }
      // Task Z2: a v2 source's rest.reported rule (v1 restReroll) offers each die of the report the same way, while it is usable.
      for (const [index, die] of m.restDice!.entries()) {
        if (die.used) continue;
        for (const reroll of await sheet.bus.v2RestRerolls?.({ id: m.id, ts: m.ts }, { index, expression: die.expression, value: die.value }) ?? []) {
          if (reroll.blocker) continue;
          const resource = die.resource === 'hp' ? 'HP' : die.resource === 'stress' ? 'Stress' : die.resource === 'armor' ? 'Armor' : undefined;
          const button = el('button', { type: 'button', class: 'small' }, `${reroll.name}: reroll ${resource ?? `die ${index + 1}`} ${die.expression}`);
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
  if (m.deathMove !== 'risk' || !m.deathResult || !m.actorId || m.fromId !== host.playerId || !host.supportsDeathMoveOptions?.()) return null;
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
    const button = el('button', { type: 'button', class: 'small primary' }, failed ? "Won't Stay Dead" : result.outcome === 'crit' ? 'Clear all HP and Stress' : 'Apply recovery');
    button.disabled = pending;
    button.addEventListener('click', () => {
      if (pending || result.claimed) return;
      pending = true;
      button.disabled = true;
      openDeathRecovery(document.body, sheet.character, m, async recovery => {
        await sheet.save.flush?.();
        const current = sheet.character.pendingDeathRoll;
        if (!current || current.id !== m.id || current.ts !== m.ts) throw new Error('This death roll is no longer pending. Refresh the sheet and check chat for the resolved result.');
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

/** Task Z4: v2 ally-damage reactions used from a damage report (`<message id>:<ts>:<actor>:<source>/<rule>`), this client session. */
const usedAllyReactions = new Set<string>();

function incomingReactionButtons(m: ChatMessage, host: RollButtonHost): HTMLElement | null {
  if (!m.incomingDamage || !m.actorId) return null;
  const box = el('div', { class: 'roll-actions' });
  const paint = async () => {
    const buttons: HTMLElement[] = [];
    if (host.isActorActive?.(m.actorId!) !== false) for (const id of host.actorIds?.() ?? []) {
      if (id === m.actorId) continue;
      const sheet = await host.sheet(id);
      if (!sheet) continue;
      for (const t of availableRollTriggers(sheet.character, { source: 'incomingDamage', hope: 0, fear: 0, total: 0, kind: 'damage' })) {
        if (t.trigger.audience !== 'ally' || !t.trigger.actionRoll) continue;
        const button = el('button', { type: 'button', class: 'small' },
          actionButtonText(t.trigger.texts?.chatButton, t.trigger.label, triggerVars(t), ''));
        const blocked = actionBlocker(sheet.character, t.key, t.automation, t.trigger);
        button.disabled = !!blocked;
        button.title = blocked ?? 'Use when this ally is within Close range and you can see the attacker.';
        button.addEventListener('click', () => {
          if (!sheet.bus.featureAction?.(t.source, t.trigger.id)) host.toast('This reaction is no longer available.');
        });
        buttons.push(actionPreview(button, rollSourceFor(sheet.character, t.key)));
      }
      // Task Z4: the v2 actions offered on an ally's damage (trigger `offer: "allyDamage"`), after the v1 reactions. Each is used
      // at most once per damage report (and character), like the one claim of a roll's reaction.
      for (const reaction of await sheet.bus.v2AllyDamageReactions?.() ?? []) {
        const used = `${m.id}:${m.ts}:${id}:${reaction.key}`;
        const button = el('button', { type: 'button', class: 'small' }, reaction.text);
        button.disabled = !!reaction.blocker || usedAllyReactions.has(used);
        button.title = usedAllyReactions.has(used) ? 'Already used for this damage.'
          : reaction.blocker ?? 'Use when this ally is within Close range and you can see the attacker.';
        button.addEventListener('click', () => {
          if (usedAllyReactions.has(used)) return;
          usedAllyReactions.add(used);
          button.disabled = true;
          button.title = 'Already used for this damage.';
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

/** Sources whose roll reward bonus could not be evaluated, already reported this session (task F4): a card repaints often. */
const reportedRewardProblems = new Set<string>();

function reportRewardProblem(host: RollButtonHost, key: string, message: string): void {
  if (reportedRewardProblems.has(key)) return;
  reportedRewardProblems.add(key);
  host.toast(`Automation v2 roll rewards are unavailable: ${message}`);
}

export function rollButtons(m: RollMessage | ChatMessage, host: RollButtonHost): HTMLElement | null {
  if ('text' in m) {
    const children = [reactionPromptButtons(m, host), benefitButtons(m, host), restButtons(m, host), chatDamageButtons(m, host), chatFollowUpButtons(m, host), incomingReactionButtons(m, host)].filter((node): node is HTMLElement => !!node);
    return children.length === 1 ? children[0] : children.length ? el('div', {}, ...children) : null;
  }
  if (m.deathMove) return deathButtons(m, host);
  const actorId = m.actorId;
  const ctx = rollContext(m);
  const isAttack = m.source?.split(',').includes('attack');
  if (!(ctx || actorId || host.actorIds?.().length)) return null;
  const box = el('div', { class: 'roll-actions' });
  let claiming = false;

  const paint = (sheets: Array<{ actorId: string; sheet: RollButtonSheet }>, v2: readonly V2ChatAction[] = []) => {
    const sections: Record<RollActionSection, HTMLElement[]> = { result: [], feature: [], other: [] };
    const buttons = sections.result;
    const rolledActor = actorId ? sheets.find((entry) => entry.actorId === actorId) : undefined;
    const critical = !!ctx && ctx.kind !== 'damage' && ctx.hope === ctx.fear;
    const withHope = !!ctx && ctx.kind !== 'damage' && !ctx.source.split(',').includes('reaction')
      && (critical || (ctx.outcome ?? (ctx.hope > ctx.fear ? 'hope' : 'fear')) === 'hope');
    if (rolledActor && withHope && m.fromId === host.playerId && host.supportsRollRewards?.() && m.rewardClaimed === false) {
      const { character: c, save } = rolledActor.sheet;
      const extra = criticalMeleeBonus(c, m.weapon, critical, attackDamageContext(m)?.profile);
      // Task F4: v2 roll reward bonuses join the same claim; the host reads their amounts from the named rules.
      let bonus: RollRewardBonus = { hope: 0, stress: 0, rules: [] };
      try { bonus = rolledActor.sheet.bus.v2RollReward?.(m as RollMessage) ?? bonus; }
      catch (error) { reportRewardProblem(host, `sheet:${rolledActor.actorId}`, (error as Error).message); }
      for (const problem of bonus.problems ?? []) reportRewardProblem(host, `${rolledActor.actorId}:${problem.source}`, problem.message);
      const hope = 1 + extra.hope + bonus.hope;
      const stressBonus = critical ? bonus.stress : 0;
      const reward = el('button', { class: 'small primary', type: 'button' },
        critical ? `Gain ${hope} Hope / Clear ${1 + extra.stress + stressBonus} Stress` : `Gain ${hope} Hope`);
      reward.disabled = claiming || (c.hope.on >= c.hope.slots && (!critical || c.stress.on <= 0));
      reward.title = reward.disabled ? 'Already at maximum Hope with no available reward' : 'Claim this roll reward once';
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
      const slayer = !critical && automationSources(c).map(a => a.hopeReward)
        .find(r => r?.resource === 'slayer-dice' && ctx!.source.split(',').includes(r.roll));
      if (slayer) {
        const definition = resourceDefinitions(c).find(r => r.id === slayer.resource);
        const full = !!definition && definition.max !== undefined && (c.resources?.[definition.id] ?? 0) >= evalValue(definition.max, c);
        const gain = el('button', { class: 'small primary', type: 'button' }, 'Gain a Slayer Die instead of Hope');
        gain.disabled = claiming || full || !host.supportsWarriorAutomation?.();
        gain.title = full ? 'Slayer Dice pool is full' : !host.supportsWarriorAutomation?.() ? 'Update the host to use Warrior automation.' : 'Claim this roll reward once';
        gain.addEventListener('click', async () => {
          if (claiming || m.rewardClaimed) return;
          claiming = true;
          gain.disabled = true;
          try {
            await save.flush?.();
            await claimRollReward(rolledActor.actorId, { id: m.id, ts: m.ts }, 'slayer');
            m.rewardClaimed = true;
          } catch (e) { host.toast((e as Error).message); }
          finally { claiming = false; await paintFor(); }
        });
        buttons.push(actionPreview(gain, rewardSource(c, slayer)));
      }
      const alternative = !critical && (ctx!.difficulty === undefined || ctx!.total >= ctx!.difficulty) && automationSources(c).map(a => a.hopeReward)
        .find(r => r?.removeFear && ctx!.source.split(',').includes(r.roll));
      if (alternative) {
        const remove = el('button', { class: 'small primary', type: 'button' }, `Remove ${alternative.removeFear} Fear instead`);
        remove.disabled = claiming || !host.supportsSeraphAutomation?.();
        remove.title = host.supportsSeraphAutomation?.() ? 'Only on a successful Presence roll with Hope' : 'Update the host to use Seraph automation.';
        remove.addEventListener('click', async () => {
          if (claiming || m.rewardClaimed) return;
          claiming = true;
          remove.disabled = true;
          try {
            await save.flush?.();
            await claimRollReward(rolledActor.actorId, { id: m.id, ts: m.ts }, 'removeFear');
            m.rewardClaimed = true;
          } catch (e) { host.toast((e as Error).message); }
          finally { claiming = false; await paintFor(); }
        });
        buttons.push(actionPreview(remove, rewardSource(c, alternative)));
      }
      const favor = !critical && (ctx!.difficulty === undefined || ctx!.total >= ctx!.difficulty) && automationSources(c).map(a => a.hopeReward)
        .find(r => r?.favor && ctx!.source.split(',').includes(r.roll));
      if (favor) {
        const gain = el('button', { class: 'small primary', type: 'button' }, `Gain ${favor.favor} Favor instead of Hope`);
        gain.disabled = claiming || !host.supportsWarlockAutomation?.();
        gain.title = host.supportsWarlockAutomation?.() ? 'Only on a successful action roll with Hope' : 'Update the host to use Warlock automation.';
        gain.addEventListener('click', async () => {
          if (claiming || m.rewardClaimed) return;
          claiming = true;
          gain.disabled = true;
          try {
            await save.flush?.();
            await claimRollReward(rolledActor.actorId, { id: m.id, ts: m.ts }, 'favor');
            m.rewardClaimed = true;
          } catch (e) { host.toast((e as Error).message); }
          finally { claiming = false; await paintFor(); }
        });
        buttons.push(actionPreview(gain, rewardSource(c, favor)));
      }
    }
    if (rolledActor && isAttack && m.weapon) {
      const damage = el('button', { class: 'small primary', type: 'button', title: `Roll damage for ${m.weapon}` }, 'Damage');
      damage.addEventListener('click', () => {
        const proficiency = Number(m.source?.split(',').find(tag => /^proficiency:\d+$/.test(tag))?.split(':')[1] ?? 0);
        const linkedBonus = Number(m.source?.split(',').find(tag => /^linkedDamage:-?\d+$/.test(tag))?.split(':')[1] ?? 0);
        const attack = attackDamageContext(m);
        const fear = ctx?.kind !== 'damage' ? ctx?.fear : undefined;
        const outcome = critical ? 'critical' : ctx?.outcome ?? (ctx && ctx.hope > ctx.fear ? 'hope' : 'fear');
        const extra = attack ? [attack] as const : [] as const;
        const tags = m.source?.split(',') ?? [];
        const linkedKey = tags.includes('option:card:Copycat/Rage Up:rage1') ? 'card:Copycat/Rage Up' : 'card:Rage Up';
        const linkedSource = linkedBonus ? m.breakdown?.find(detail => detail.rollSource?.name === 'Rage Up')?.rollSource
          ?? rollSourceFor(rolledActor.sheet.character, linkedKey) : undefined;
        const opened = linkedBonus && linkedSource
          ? rolledActor.sheet.bus.damage?.(m.weapon!, critical, fear, proficiency, linkedBonus, undefined, outcome, attack, linkedSource)
          : linkedBonus
          ? rolledActor.sheet.bus.damage?.(m.weapon!, critical, fear, proficiency, linkedBonus, undefined, outcome, ...extra)
          : rolledActor.sheet.bus.damage?.(m.weapon!, critical, fear, proficiency, undefined, undefined, outcome, ...extra);
        if (!opened) host.toast(`${m.weapon} is no longer equipped.`);
      });
      buttons.push(actionPreview(damage, rollSourceFor(rolledActor.sheet.character, `weapon:${m.weapon}`)));
    }

    const canContinueDeathrun = (c: CharacterSheet) => !!m.deathrun && c.effects.some(effect =>
      effect.deathrun && effect.id === m.deathrun!.effectId && !!effect.deathrunRoll
      && effect.counter?.value === m.deathrun!.count + 1 && (effect.deathrunRemaining?.length ?? 0) > 1);
    if (rolledActor && ctx?.kind === 'damage' && m.weapon && m.fromId === host.playerId
        && host.supportsDomainCardAutomation?.() && canContinueDeathrun(rolledActor.sheet.character)) {
      const next = el('button', { class: 'small primary', type: 'button' }, 'Continue Deathrun');
      next.addEventListener('click', async () => {
        next.disabled = true;
        try {
          const current = await host.sheet(rolledActor.actorId);
          if (!current || !canContinueDeathrun(current.character))
            throw new Error('This Deathrun result is no longer current. Continue from its latest damage result.');
          if (!current.bus.damage?.(m.weapon!)) throw new Error(`${m.weapon} is no longer equipped.`);
        } catch (error) { host.toast((error as Error).message); }
        finally { next.disabled = false; }
      });
      buttons.push(actionPreview(next, rollSourceFor(rolledActor.sheet.character, `effect:${m.deathrun!.effectId}`)));
    }

    for (const { actorId: featureActorId, sheet } of sheets) {
      const c = sheet.character;
      for (const t of availableRollTriggers(c, ctx ?? { source: m.source ?? '', hope: 0, fear: 0, total: m.total, kind: 'damage' })) {
        if (t.trigger.damageDiceBelow && !damageDieChoices(m).some(die => die.value > 0 && die.value < t.trigger.damageDiceBelow!)) continue;
        if (!ctx && t.trigger.on !== 'any') continue;
        if (usesLeft(c, t.key, t.automation) === 0) continue;
        const trigger = t.trigger as typeof t.trigger & {
          audience?: string; outcome?: 'hope' | 'fear'; target?: 'actor' | 'party';
        };
        const actualOutcome = ctx ? (ctx.hope === ctx.fear ? 'crit' : ctx.outcome ?? (ctx.hope > ctx.fear ? 'hope' : 'fear')) : undefined;
        if (trigger.outcome && (actualOutcome === 'crit' || actualOutcome === trigger.outcome)) continue;
        const audience = trigger.audience ?? 'self';
        if (t.trigger.otherPlayerOnly && m.fromId === host.playerId) continue;
        if (audience === 'self' && featureActorId !== actorId) continue;
        if (audience === 'ally' && featureActorId === actorId) continue;
        if (!t.trigger.repeatable && m.featureUses?.includes(`${featureActorId}:${t.key}:${t.trigger.id}`)) continue;
        if (t.trigger.exclusiveRollGroup && m.featureUses?.includes(`${featureActorId}:${t.key}:group:${t.trigger.exclusiveRollGroup}`)) continue;
        if (trigger.dualityDieBonus && trigger.endEffect
            && m.featureUses?.includes(`${featureActorId}:effectBonus:${trigger.endEffect}`)) continue;
        const cost = costText(t.trigger.cost, c);
        const section = rollTriggerSection(t, m.source ?? '');
        const b = el('button', { class: SECTION_BUTTON_CLASS[section], type: 'button' },
          actionButtonText(t.trigger.texts?.chatButton, t.trigger.label, { ...triggerVars(t), actor: c.name }, cost));
        const blocked = actionBlocker(c, t.key, t.automation, t.trigger);
        const unsupported = t.trigger.splendorAction && !host.supportsSplendorAutomation?.()
          ? 'Update the host to use Splendor automation.'
          : t.trigger.bloodAutomation && !host.supportsBloodAutomation?.()
          ? 'Update the host to use Blood automation.'
          : t.trigger.halfProficiencyDamage && !host.supportsGlancingBlowDamage?.()
          ? 'Update the host to resolve paid Glancing Blow damage.'
          : (t.automation.conditionalRollTriggers?.includes(t.trigger)
          || t.trigger.target === 'anyActor' || t.trigger.giveFear || t.trigger.chatDamage || t.trigger.rerollDualityDie
          || t.trigger.steps?.some(step => step.effect?.linkedTokenResource)) && !host.supportsDomainCardAutomation?.()
          ? 'Update the host to use this domain-card action.'
          : (t.trigger.steps?.some(s => s.effect?.tokenResource || s.effect?.endOnMarkedHp) && !host.supportsWitchAutomation?.())
          ? 'Update the host to use Witch roll actions.'
          : t.trigger.rerollResourceDice && !host.supportsWarriorAutomation?.()
          ? 'Update the host to reroll Slayer Dice.'
          : (t.trigger.spendFavor || t.trigger.primaryWeapon || t.trigger.repeatable && !t.trigger.damageDiceBelow) && !host.supportsWarlockAutomation?.()
          ? 'Update the host to use Warlock automation.'
          : (t.trigger.damageDice || t.trigger.choices) && !host.supportsSorcererAutomation?.()
          ? 'Update the host to use Sorcerer roll actions.'
          : t.key.startsWith('effect:pool-') && !host.supportsSeraphAutomation?.()
          ? 'Update the host to spend Prayer Dice on chat rolls.'
          : (t.trigger.advanceEffect || t.trigger.swapDuality) && !host.supportsGuardianRolls?.()
          ? 'Update the host to use Guardian roll actions.'
          : t.trigger.dualityDieBonus && !host.supportsDualityDieBonus?.() ? 'Update the host to adjust Duality dice after a roll.'
          : (t.trigger.check && !t.trigger.check.gain && t.trigger.check.success !== undefined || t.trigger.choices?.some(choice => choice.steps))
            && !host.supportsWeaponAutomation?.() ? 'Update the host to use this weapon feature.'
          : t.trigger.addDice && !host.supportsPartyFeatures?.() ? 'Update the host to add dice to finished rolls.' : undefined;
        b.disabled = !!blocked || !!unsupported;
        b.title = unsupported ?? blocked ?? t.trigger.description ?? t.source;
        b.addEventListener('click', async () => {
          if (b.disabled) return;
          b.disabled = true;
          if (t.trigger.splendorAction) {
            try {
              await sheet.save.flush?.();
              await openSplendorAction(c, featureActorId, t.trigger, host.targetActors?.() ?? [], async choice => {
                await sheet.save.flush?.();
                await useSheetAction(sheet.save, { actorId: featureActorId, key: t.key, actionId: t.trigger.id,
                  roll: { id: m.id, ts: m.ts }, ...choice });
              }, ctx ?? undefined);
            } catch (e) { host.toast((e as Error).message); }
            finally { b.disabled = false; }
            return;
          }
          if (t.trigger.selectAmount || t.trigger.resourceRoll) {
            try {
              const amount = await chooseActionAmount(c, t.trigger);
              if (amount === undefined) return;
              await sheet.save.flush?.();
              await useSheetAction(sheet.save, { actorId: featureActorId, key: t.key, actionId: t.trigger.id, roll: { id: m.id, ts: m.ts }, amount });
            } catch (e) { host.toast((e as Error).message); }
            finally { b.disabled = false; }
            return;
          }
          if (t.trigger.halfProficiencyDamage) {
            const opened = m.weapon && sheet.bus.damage?.(m.weapon, false, ctx?.fear, 0, 0, {
              pending: { key: t.key, automation: t.automation, action: t.trigger, blocker: () =>
                !t.trigger.repeatable && m.featureUses?.includes(`${featureActorId}:${t.key}:${t.trigger.id}`)
                  ? 'This feature was already used on this roll.'
                  : availableRollTriggers(c, ctx!).some(current => current.key === t.key && current.trigger.id === t.trigger.id)
                    ? null : 'The feature is no longer available for this roll.' },
              submit: async damage => {
                await sheet.save.flush?.();
                await useSheetAction(sheet.save, { actorId: featureActorId, key: t.key, actionId: t.trigger.id,
                  roll: { id: m.id, ts: m.ts }, damage });
                m.featureUses ??= [];
                m.featureUses.push(`${featureActorId}:${t.key}:${t.trigger.id}`);
                return true;
              },
            });
            if (!opened) host.toast(`${m.weapon} is no longer equipped.`);
            b.disabled = false;
            return;
          }
          if (t.trigger.spendHopeAmount) {
            openHopeAmount(t, c, async amount => {
              await sheet.save.flush?.();
              await useSheetAction(sheet.save, { actorId: featureActorId, key: t.key, actionId: t.trigger.id, roll: { id: m.id, ts: m.ts }, amount });
            }, () => { b.disabled = false; });
            return;
          }
          if (t.trigger.spendFavor) {
            chooseWarlockAmount(c, t.trigger, async amount => {
              await sheet.save.flush?.();
              await useSheetAction(sheet.save, { actorId: featureActorId, key: t.key, actionId: t.trigger.id, roll: { id: m.id, ts: m.ts }, amount });
            }, () => { b.disabled = false; });
            return;
          }
          if (t.trigger.damageDice || t.trigger.choices) {
            chooseRollModification(m, t.trigger, async choice => {
              await sheet.save.flush?.();
              await useSheetAction(sheet.save, { actorId: featureActorId, key: t.key, actionId: t.trigger.id, roll: { id: m.id, ts: m.ts },
                ...choice });
            }, () => { b.disabled = false; });
            return;
          }
          if (t.trigger.damage && !t.trigger.damage.fixed && !t.trigger.hostOwned) {
            const opened = sheet.bus.spellDamage?.(t.trigger.label, t.trigger.damage, critical, () => {
              const report = runAction(c, t.key, t.automation, t.trigger, t.source);
              if (!report) throw new Error('The feature payment changed before the damage roll completed.');
              m.featureUses ??= [];
              m.featureUses.push(`${featureActorId}:${t.key}:${t.trigger.id}`);
              if (t.trigger.exclusiveRollGroup) m.featureUses.push(`${featureActorId}:${t.key}:group:${t.trigger.exclusiveRollGroup}`);
              sheet.save();
            }, m.rollSource, { key: t.key, automation: t.automation, action: t.trigger, blocker: () => {
              if (!t.trigger.repeatable && m.featureUses?.includes(`${featureActorId}:${t.key}:${t.trigger.id}`))
                return 'This feature was already used on this roll.';
              return availableRollTriggers(c, ctx ?? { source: m.source ?? '', hope: 0, fear: 0, total: m.total, kind: 'damage' })
                .some(current => current.key === t.key && current.trigger.id === t.trigger.id)
                ? null : 'The feature is no longer available for this roll.';
            } });
            if (!opened) host.toast('Open this character sheet to roll feature damage.');
            b.disabled = false;
            return;
          }
          if (t.trigger.tokenGain) {
            openTokenGain(t, cost, async (amount) => {
              await sheet.save.flush?.();
              await useSheetAction(sheet.save, { actorId: featureActorId, key: t.key, actionId: t.trigger.id, roll: { id: m.id, ts: m.ts }, amount });
            }, () => { b.disabled = false; });
            return;
          }
          try {
            if (t.trigger.reroll === 'duality' && !t.trigger.hostRollAction
                && (t.trigger.advantage || t.trigger.disadvantage) && !rolledActor)
              throw new Error("The rolling character's sheet is unavailable. Ask its player to make the reroll.");
            let targetActorId: string | undefined;
            if (t.trigger.target === 'actor' || t.trigger.target === 'anyActor') {
              const targets = (host.targetActors?.() ?? []).filter(actor => !actor.disabled
                && (!t.trigger.excludeSourceActor || actor.id !== featureActorId));
              const target = await pickActor(targets, 'Choose a character', 'Apply spell', true);
              if (!target) { b.disabled = false; return; }
              targetActorId = target.id;
            }
            await sheet.save.flush?.();
            await useSheetAction(sheet.save, {
              actorId: featureActorId,
              key: t.key,
              actionId: t.trigger.id,
              targetActorId,
              roll: { id: m.id, ts: m.ts },
            });
            if (t.trigger.reroll && !t.trigger.hostRollAction) {
              const request = rerollRequest(m, t, undefined, rolledActor?.sheet.character);
              if (!request) throw new Error('The original roll is no longer available to repeat.');
              if (!host.send(request)) throw new Error('Not connected. The reroll was not sent.');
              if (rolledActor && request.ref) {
                const original = m.ref ? rolledActor.sheet.bus.sent.get(m.ref) : undefined;
                const rollSource = request.rollSource ?? original?.input.rollSource;
                rolledActor.sheet.bus.recordSent(request.ref, { request, input: {
                  tags: request.source?.split(',').filter(Boolean) ?? [],
                  ...original?.input.weapon && { weapon: original.input.weapon },
                  ...rollSource && { rollSource },
                } });
              }
            }
          } catch (error) {
            host.toast((error as Error).message);
            b.disabled = false;
          }
        });
        sections[section].push(actionPreview(b, rollSourceFor(c, t.key)));
      }
    }
    for (const action of v2) sections[action.section].push(action.element);
    const groups = (Object.keys(sections) as RollActionSection[]).filter(section => sections[section].length)
      .map(section => el('div', { class: `roll-action-group ${section}`, role: 'group', ariaLabel: SECTION_LABEL[section] }, ...sections[section]));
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
    // Automation v2 after-roll triggers: each sheet this client controls offers its rules for the roll; the sheet selects them by
    // audience (self on its own roll, ally on another character's roll, any on both), as v1's loop over the sheets does.
    const v2 = (await Promise.all(sheets.map(entry => entry.sheet.bus.v2RollActions?.(m, host.playerId).catch((error: Error) => {
      host.toast(`Automation v2 roll triggers are unavailable: ${error.message}`);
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

function reactionPromptButtons(m: ChatMessage, host: RollButtonHost): HTMLElement | null {
  const trait = m.reactionPrompt?.trait;
  if (!trait) return null;
  const actorIds = host.actorIds?.() ?? [];
  if (!actorIds.length) return null;
  const actors = host.targetActors?.() ?? [];
  const box = el('div', { class: 'roll-actions reaction-prompt-actions' });
  for (const actorId of actorIds) {
    const actor = actors.find(value => value.id === actorId);
    const label = `${actor?.name ?? actorId} · ${trait} Reaction`;
    const button = el('button', { class: 'small primary', type: 'button' },
      actorIds.length === 1 ? `Roll ${trait} Reaction` : label);
    button.title = actorIds.length === 1 ? `Roll a ${trait} Reaction for ${actor?.name ?? actorId}` : label;
    button.addEventListener('click', async () => {
      button.disabled = true;
      try {
        const sheet = await host.sheet(actorId);
        if (!sheet?.bus.reactionRoll) throw new Error('Open a Daggerheart character sheet to make this reaction roll.');
        if (!sheet.bus.reactionRoll(trait, trait)) throw new Error('The reaction roll could not be opened.');
        button.disabled = false;
      } catch (error) {
        host.toast((error as Error).message);
        button.disabled = false;
      }
    });
    box.append(button);
  }
  return box;
}
