import { el } from '../login';
import { randomId } from '../random-id';
import { INVENTORY_ITEM_ICONS } from '../item-artwork';
import { confirmDialog, noticeDialog } from '../dialogs';
import { editTokenArtwork } from '../token-artwork';
import {
  Advantage, Armor, CharacterSheet, DomainCard, Feature, InventoryItem, Spell, Track, TRAIT_ACTIONS, TRAIT_ORDER, TraitName, Weapon,
  dualityExpression, handsUsed, ignoresWeaponBurden, isSourceWeapon, multiclassesOf, signed, tierOf,
} from './data';
import { ActiveEffect, RollBonus, StatSource, actionButtonText, activeFeatures, activeWeapons, asksSpellcastRoll, criticalBonus, damageContributions, damageRollFormula, derivedStats, unflooredProficiency, evalValue, EXPERIENCE_ROLL_TAG, experienceModifier, experienceRefundResult, rollBonus, damagePool, maximizeDamageDie, maximizableDamageDice, rollLocal, rollOptionSourceIndex, payExperience, rollCostBlocker, rollTargets, setTrackSlots, signedDice, statBreakdown, syncDerived, withDerivedValues, traitContributions, traitTotal } from './engine';
import { comboDie } from './brawler';
import { canCastDomain } from './druid';
import { effectFeatures, isTransformationEffect, transformationLabel } from './engine';
import { cachedInventoryRarity, syncPairedEquipment } from './compendium';
import { gradedItemName, rarityGrade, tierGrade } from './inventory-grade';
import type { RollContribution, RollMessage, RollSource } from '../protocol';
import { rollSourceFor } from './roll-source';
import { assignInstanceIds, hasUnassignedV2Row, sourceInstances } from './automation-state';
import { dmEffectModifierTags, dmEffectUses } from './dm-effects';
import { characterFeatureGroups } from './feature-groups';
import { isManualOverride, removeManualOverride, setManualStat } from './engine';
import { weaponAttackBlocker, weaponDamageRules, weaponProfiles, weaponWithProfile } from './engine';
import { rerollRequestFor, V2_PLAIN_ROLL_TAG, v2WeaponEffectTag, v2WeaponTag } from './rollbuttons';
import type { Step as V2Step } from '../automation-v2/schema';
import { attachmentDef, attachItem, attachTargets, detachItem } from './attachments';
import { isVitalityEffect, removeVitality } from './vitality';
import { isPermanentEffect, removePermanentEffect } from './permanent-effect';
import { openDemiplaneImport } from './demiplane-view';

import { openCompanionMancer, openLevelUp, openMancer, openTransformation } from './mancer';
import { companionAvailable, companionFeatures, companionRules, companionWeapon, armoredOptionName, armoredTraining, companionHopeTraining, markCompanionDamage, resolveBonded } from './companion';
import { inline, rich } from './rich';
import { MAX_LEVEL, shortSubclass } from './rules';
import { openTestingEditor } from './testing-view';
import { openRestDialog } from './rest-view';
import { reportedRestDice } from './rest';
import { addHelperDice, openHelpAlly, type HelpAllyRequest, type V2HelpChoice } from './help-ally';
import { openDamageDialog } from './damage-view';
import { canMakeDeathMove, hpHealingFloor, type DeathMove, type DeathMoveExtras, type DeathOptions } from './death';
import { openDeathDialog, openScarsDialog } from './death-view';
import { countText, damageRollLabel } from './texts';
import { sharedJoin, sharedText } from './text-catalog';
import { formatActionReport } from './action-summary';
import { iconButton } from '../icons';
import { INVENTORY_DRAG, prepareInventoryDrag, transferable, type SharedEntry } from '../shared-cards';
import { actorAutomationAvailable, copiedCardAvailable } from './copycat';
import { pickCopycatCard } from './copycat-view';
import type { CardPreferences, CardPreferenceState } from './card-preferences';
import type { DomainCardView } from '../api';
import { favoriteKey, isFavorite, quickAccessEntries, type FavoriteCategory } from './quick-access';
import { automationKind, storedV1EffectAutomation, UNCONVERTED_AUTOMATION, unconvertedAutomation } from '../automation-v2/catalog';
import { sheetContext, sheetSources, spellcastCounterBlocker } from '../automation-v2/dispatch';
import { takeLifecycleReports } from '../automation-v2/lifecycle';
import { effectCounterViews, headerResources, resourceViews } from '../automation-v2/surfaces';
import { inlineMessage, resourceField, resourceGroupField } from '../automation-v2/widgets';
import type { RollRewardBonus, V2Commit } from '../automation-v2/surfaces';
import type { RollData } from '../automation-v2/evaluate';
import type { NestedRuns, PartyMember, RollRequest as V2RollRequest } from '../automation-v2/runtime';
import type { RollGate } from '../automation-v2/interactions';
import { addRollParts, postedRoll, v2AdjustResource, v2AutomaticRollTriggers, v2RollPanel, v2RollTriggers, v2SourceRow, type SentSheetRoll, type SheetRollInput, type V2ChatAction,
  requestedRollTrait, requestedRollTags, v2AllyDamageReactions, v2DamageRule, v2HelpAlly, v2HelpChoices, v2HelpDie, v2RollRewardBonus, v2RunAction, v2OptionTag, v2FollowUp, v2Claim, v2RestRerolls, v2SetState, v2WatchRules, type V2ModifierPart, type V2RollPanel, type V2RollStage, type V2SheetOptions } from './v2-sheet';
import { GENERATED_WEAPON_EFFECT, generatedWeaponEffectModifiers, generatedWeaponTraitChoice } from './generated-weapon';
import { dicePoolEffectKeys, dicePoolLayout, dicePoolViews, hasDicePools, isPoolDie, type PoolView } from './dice-pool-v2';
import type { ActionDef, Automation } from '../automation-v2/v1-types';
import { isAnyKey, isKey } from '../keys';

const CARD_DRAG = 'application/x-dmmt-domain-card';
export interface RollRequest {
  helpAdvantage?: boolean;
  /**
   * Task K1: the contributions of the v2 helpers' dice (and the help effects' other contributions) and the help effects' source keys.
   * The host keeps only the highest of the roll's single advantage dice among them and its own "Advantage" die, and records the help on
   * the roll (`RollMessage.helpAlly`), as v1's transactional help roll did.
   */
  advantagePool?: { labels: string[]; sourceKeys: string[] };
  hostOptions?: Array<{ key: string; id: string; trait?: TraitName; helpAllyDie?: import('./data').AdvantageDie }>;
  hostAction?: { key: string; id: string; amount?: number };
  deathrun?: { effectId: string; count: number };
  deathrunRemove?: number;
  weaponDamage?: { proficiency: number; proficiencyBonus: number; maximizeDie?: number; multiplier: number; options: Array<{ key: string; id: string }>;
    /** The selected v2 options' source instance keys and rule IDs, whose outgoingDamage settings the host reads (task R2). */
    v2Options?: Array<{ source: string; rule: string }> };
  damageRules?: { comboDie?: number; maximumOnes?: boolean; rerollBelow?: number; matchingDice?: boolean;
    /** Task TX3c: the labels of the host's maximum-ones and reroll-below breakdown notes (the sources that set them). */
    maximumOnesLabel?: string; rerollBelowLabel?: string;
    weaponRules?: { onesAs?: number; onesBonus?: number; explode?: 'once' | 'repeat'; label?: string; rollSource?: RollSource } };
  label: string;
  expression: string;
  kind?: 'duality';
  difficulty?: number;
  contributions?: RollContribution[];
  rollSource?: RollSource;
  /** A line the host shows on the roll's card under the source's name; `{result}` becomes the total (automation v2, G2c). */
  consequence?: string;
  /** Chat recipient (a player ID or `dm`); absent posts to everyone. */
  toId?: string;
  /** Hints echoed by the host so the roller's chat card can offer Damage and reroll buttons. */
  ref?: string;
  actorId?: string;
  source?: string;
  weapon?: string;
}

/** A host update of a roll in chat. */
export type RollUpdate = Extract<import('../protocol').ServerMessage, { type: 'rollUpdate' }>;

/** Lets other parts of the page (the compendium) change a sheet and have an open view refresh. */
export class SheetBus {
  artwork?: string;
  featureAction?: (name: string, id: string) => boolean;
  reactionRoll?: (label: string, trait: TraitName) => boolean;
  /** Opens incoming-damage mitigation without requiring a visible sheet. */
  takeDamage?: () => boolean;
  private listeners: Array<(save?: boolean) => void> = [];
  /** Recently sent rolls by ref with their original identity details. */
  readonly sent = new Map<string, SentSheetRoll>();
  recordSent(ref: string, roll: SentSheetRoll): void {
    this.sent.set(ref, roll);
    if (this.sent.size > 60) this.sent.delete(this.sent.keys().next().value!);
  }
  /** Opens the damage dialog for an equipped weapon; set by the rendered sheet. */
  damage?: (weapon: string, critical?: boolean, attackFear?: number, proficiencyBonus?: number, linkedBonus?: number, action?: WeaponDamageAction, outcome?: 'hope' | 'fear' | 'critical', attack?: { profile?: string; damageDie?: number; v2Weapon?: { source: string; rule: string; effect?: string } }, linkedSource?: RollSource) => boolean;
  /** Opens the damage dialog for a spell; onSent runs once the roll was sent. */
  spellDamage?: (label: string, spec: NonNullable<ActionDef['damage']>, critical: boolean, onSent: () => void, rollSource?: RollSource) => boolean;
  subscribe(fn: (save?: boolean) => void): void { this.listeners.push(fn); }
  notify(save = true): void { this.listeners.forEach((fn) => fn(save)); }
  private rollWatchers = new Set<(m: RollMessage | null) => void>();
  /** Calls `listener` with each live roll message, and with null once the connection closes. Returns an unsubscribe. */
  watchRolls(listener: (m: RollMessage | null) => void): () => void {
    this.rollWatchers.add(listener);
    return () => { this.rollWatchers.delete(listener); };
  }
  /** Delivers a live roll message from the host, or null when the connection closed. */
  deliverRoll(m: RollMessage | null): void {
    [...this.rollWatchers].forEach(listener => listener(m));
    if (m) this.v2RollPosted?.(m);
  }
  private rollUpdateWatchers = new Set<(update: RollUpdate) => void>();
  /** Calls `listener` with each host update of a roll in chat (task G2e). Returns an unsubscribe. */
  watchRollUpdates(listener: (update: RollUpdate) => void): () => void {
    this.rollUpdateWatchers.add(listener);
    return () => { this.rollUpdateWatchers.delete(listener); };
  }
  /** Delivers a host update of a roll in chat (its changed dice, total, outcome or claims). */
  deliverRollUpdate(update: RollUpdate): void {
    [...this.rollUpdateWatchers].forEach(listener => listener(update));
  }
  /** Automation v2 after-roll controls for this sheet's own roll in chat; set by the rendered sheet. */
  v2RollActions?: (m: RollMessage, viewerPlayer?: string) => Promise<V2ChatAction[]>;
  /** A v2 chat follow-up button of a report (task G2e, `actionFollowUp` with a source and rule); set by the rendered sheet. */
  v2FollowUp?: (source: string, rule: string) => Promise<import('./v2-sheet').V2FollowUp | undefined>;
  /** Task Z4: v2 actions this sheet offers on another character's incoming-damage report; set by the rendered sheet. */
  v2AllyDamageReactions?: () => Promise<Array<import('./v2-sheet').V2FollowUp & { key: string }>>;
  /** Automation v2 roll reward bonuses of this sheet for its own roll in chat (task F4); set by the rendered sheet. */
  v2RollReward?: (m: RollMessage) => RollRewardBonus;
  /** A v2 claim of a chat report's benefit for this sheet's character (task G3b2); set by the rendered sheet. */
  v2Claim?: (message: import('./v2-sheet').V2ClaimMessage, option: string) => Promise<import('./v2-sheet').V2Claim | undefined>;
  /** Task Z2: this sheet's v2 rerolls (`rest.reported` rules) of a die of a posted rest report; set by the rendered sheet. */
  v2RestRerolls?: (message: { id: string | number; ts: number }, die: import('./v2-sheet').V2RestDie) => Promise<import('./v2-sheet').V2RestReroll[]>;
  /** Runs automatic v2 after-roll triggers once this sheet's own roll is posted; set by the rendered sheet. */
  v2RollPosted?: (m: RollMessage) => void;
}

/** A half-Proficiency weapon damage roll for an action (a v2 `requestDamage {halfProficiency}`). */
export interface WeaponDamageAction {
  submit: (request: RollRequest) => Promise<boolean>;
}

export interface SheetViewOptions {
  supportsHelpAlly?: () => boolean;
  onHelpAlly?: (targetActorId: string, help: HelpAllyRequest) => Promise<void>;
  /** Hidden windows retain their live model and dialog handlers without building sheet DOM. */
  visible?: () => boolean;
  gmFear?: () => number;
  supportsDomainCardAutomation?: () => boolean;
  supportsWeaponAutomation?: () => boolean;
  supportsSeraphAutomation?: () => boolean;
  supportsDruidAutomation?: () => boolean;
  supportsBrawlerRolls?: () => boolean;
  character: CharacterSheet;
  readOnly?: () => boolean;
  cardPreferences?: CardPreferences;
  artwork?: string;
  /** Sends a roll to the shared roll log; returns false when it could not be sent. */
  onRoll: (roll: RollRequest) => boolean | Promise<boolean>;
  onRest?: (rest: NonNullable<import('../api').FeatureRequest['rest']>,
    rebase?: (sheet: CharacterSheet) => NonNullable<import('../api').FeatureRequest['rest']>) => Promise<void>;
  restActors?: () => import('../protocol').Actor[];
  /** Posts a short message (action results) to the shared chat. */
  onLog?: (text: string, rollSource?: RollSource, restDice?: import('./rest').RestDie[], incomingDamage?: boolean) => void;
  onDamageTaken?: (severity: number) => Promise<void>;
  onIncomingDamage?: (damage: NonNullable<import('../api').FeatureRequest['incomingDamage']>,
    rebase?: (sheet: CharacterSheet) => NonNullable<import('../api').FeatureRequest['incomingDamage']>) => Promise<void>;
  onDeathMove?: (move: DeathMove, extras?: DeathMoveExtras) => Promise<void>;
  onDeathOptions?: () => Promise<DeathOptions>;
  actorId?: string;
  onShare?: (entry: SharedEntry, offerQuantity?: number) => void;
  onPrepareShare?: () => Promise<void>;
  bus?: SheetBus;
  /** Called after anything on the sheet may have changed (the host debounces and saves). */
  onChange?: () => void;
  onImport?: (character: CharacterSheet, portrait?: string) => Promise<string | void>;
  supportsKeptDice?: () => boolean;
  supportsZeroKeptDice?: () => boolean;
  supportsRollMultipliers?: () => boolean;
  supportsPartyFeatures?: () => boolean;
  /** Receives a compact Evasion and traits strip after every render (the floating window shows it on its minimised bar). */
  onMiniStrip?: (strip: HTMLElement | null) => void;
  miniVisible?: () => boolean;
  quickAccessVisible?: () => boolean;
  onQuickAccess?: (content: HTMLElement | null) => void;
  onEditControl?: (control: HTMLElement) => void;
  /**
   * Applies staged automation v2 results (Online Play: `hostCommit`, one atomic host batch per request). Without it the
   * sheet shows an in-app notice instead and applies nothing.
   */
  onV2Commit?: V2Commit;
  /** `onV2Commit` posts each request's chat reports itself, with the commit; the sheet then does not log them. */
  v2CommitReports?: boolean;
  /** The party v2 `selectTargets` steps offer beside this character. */
  v2Party?: () => readonly PartyMember[];
  /** Task K7: snapshots of the party members a v2 workflow can act on (their host-linked copies), by actor ID. */
  v2Actors?: () => Record<string, import('../automation-v2/evaluate').ActorSnapshot>;
  /** Task Z5: this character's spent limited uses as its host-linked copy lists them (a v2 `restoreUse` offers them). */
  v2SelfUses?: () => readonly import('../automation-v2/schema').SpentUse[];
  /**
   * Task G3h: registers the listener the sheet's synchronizer calls after each saved local change with the sheet as it was before
   * (the sheet runs its browser-run watch rules from it, `v2WatchRules`). Without it no browser watch rule runs.
   */
  v2WatchSaves?: (listener: (previous: CharacterSheet) => void) => void;
}

/**
 * A roll dialog's v2 panel factory. `rollInput` describes the roll (tags and roll source) so the dialog recomputes
 * its roll bonus, including passive v2 roll modifiers, for the same roll the panel evaluates.
 */
type V2RollPanelFactory = ((tags: string[]) => V2RollPanel | undefined) & { rollInput?: (tags: string[]) => Pick<SheetRollInput, 'tags' | 'rollSource'> };
type V2RollSetup = V2RollPanelFactory & { rollInput: (tags: string[]) => Pick<SheetRollInput, 'tags' | 'rollSource'> };

type Page = 'char' | 'companion' | 'beastform' | 'equip' | 'loot' | 'cards' | 'effects' | 'bg';
const PAGES: Array<[Page, string]> = [
  ['char', 'Character'], ['companion', 'Companion'], ['beastform', 'Beastform'], ['cards', 'Domain Cards'], ['equip', 'Equipment'], ['loot', 'Loot'], ['bg', 'Background'], ['effects', 'Effects'],
];

export function pips(track: Track, kind: string, color: string, round = false, onChange?: () => void, scars = 0, permanent = 0, temporary = 0, onSlotEdit?: (slots: number) => void, interactive = true, availableOnly = false): HTMLElement {
  const box = el('div', { class: 'pips' });
  box.dataset.kind = kind;
  box.style.setProperty('--c', color);
  const btns: HTMLButtonElement[] = [];
  const paint = () => btns.forEach((b, i) => b.classList.toggle('on', i < track.on));
  for (let i = 0; i < (availableOnly ? Math.min(track.slots, track.total - scars) : track.total); i++) {
    const locked = i >= track.slots || i < permanent + temporary;
    const scarred = i >= track.total - scars;
    const b = el('button', { type: 'button', disabled: !interactive || locked && (!onSlotEdit || i < permanent + temporary), class: `pip${round ? ' round' : ''}${locked ? ' locked' : ''}${scarred ? ' scarred' : ''}${i < permanent ? ' permanent-hp' : ''}`, title: i < permanent ? 'Permanently marked HP — cannot be healed' : scarred ? 'Crossed out by a permanent scar' : onSlotEdit ? (i >= track.slots ? `Enable ${kind} slots through ${i + 1}` : `Disable ${kind} slot ${i + 1} and later slots`) : locked ? 'Locked - gained through advancement' : '' }, i < permanent ? '×' : scarred ? 'X' : '');
    b.setAttribute('aria-label', `${kind} ${i + 1}`);
    if (i >= permanent && i < permanent + temporary) {
      b.title = 'Marked HP locked by Volatile Toxins until your next rest';
      b.textContent = 'X';
    }
    b.addEventListener('click', () => {
      if (!interactive) return;
      if (onSlotEdit) {
        if (i < permanent + temporary) return;
        onSlotEdit(i >= track.slots ? i + 1 : i);
        return;
      }
      if (locked) return;
      track.on = Math.max(permanent + temporary, track.on === i + 1 ? i : i + 1);
      paint();
      onChange?.();
    });
    btns.push(b);
    box.append(b);
  }
  paint();
  return box;
}

const tag = (text: string, cls = '') => el('span', { class: `tag ${cls}`.trim() }, text);

function weaponBadges(w: Weapon): HTMLElement {
  return el('div', { class: 'badges' }, tag(w.damageType, w.damageType), tag(w.slot), tag(w.trait), tag(w.range), tag(w.damage), tag(`${w.hands}H`), tag(`T${w.tier}`));
}

function armorBadges(a: Armor): HTMLElement {
  const base = a.major !== undefined && a.severe !== undefined ? [tag(`${a.major} / ${a.severe}`)] : [];
  return el('div', { class: 'badges' }, tag(`Score ${a.score}`), ...base, tag(`T${a.tier}`));
}

/**
 * Whether a feature's automation offers its own actions, which replace the plain Hope "Use" button: an action rule, which the
 * feature's v2 row renders.
 */
function offersActions(automation: Automation | undefined): boolean {
  if (automationKind(automation) !== 'v2') return false;
  const rules = (automation as { rules?: unknown }).rules;
  return Array.isArray(rules) && rules.some(rule => (rule as { trigger?: { type?: unknown } } | null)?.trigger?.type === 'action');
}

/**
 * The Use button of a Hope feature without a v2 action (it only spends its Hope): the feature's own `texts.button`, else the
 * generic word (task TX2c moves generic phrasing into texts.json).
 */
function hopeUseText(f: Feature): string {
  return f.automation?.texts?.button ?? 'Use';
}

function featureCard(f: Feature, onUse?: () => void): HTMLElement {
  const name = el('div', { class: 'ft' }, el('span', { class: 'feature-name' }, f.name));
  if (onUse) {
    const b = el('button', { class: 'small', type: 'button', textContent: actionButtonText(hopeUseText(f), { source: f.name }, `${f.cost ?? 0} Hope`) });
    b.addEventListener('click', onUse);
    name.append(b);
  }
  return el('div', { class: `feat${f.hope ? ' hope' : ''}` }, el('div', { class: 'src' }, f.source), name, rich(f.text));
}

export function renderSheetView(opts: SheetViewOptions): HTMLElement {
  const c = opts.character;
  let page: Page = 'char';
  let editMode = false;
  const canEdit = () => editMode && !opts.readOnly?.();
  const displayedPronouns = () => c.description.Pronouns?.trim() ? c.description.Pronouns : c.pronouns;
  const pronounsText = (value: string) => value.trim() ? ` (${value})` : '';
  let portraitErrorMessage = '';
  let pronounsDisplay: HTMLElement;
  const root = el('div', { class: 'dh' });
  root.addEventListener('click', event => {
    if (!opts.readOnly?.()) return;
    const target = event.target as Element;
    if (target.closest('.tabs [role="tab"], .loot-description-toggle, .card-view-switch button, .feature-search')
      || target.closest('.loot-table tr') && !target.closest('button, input, select, textarea, a, [role="button"]')
      || target.closest('.domain-list-summary') && !target.closest('button')) return;
    event.preventDefault();
    event.stopImmediatePropagation();
  }, true);
  for (const type of ['dragstart', 'dragover', 'drop']) {
    root.addEventListener(type, event => {
      if (opts.readOnly?.()) { event.preventDefault(); event.stopImmediatePropagation(); }
    }, true);
  }
  const deathDialog = (initial?: string) => openDeathDialog(document.body, c, async (move, extras) => {
    if (!opts.onDeathMove) throw new Error('This host does not support death moves. Update the host.');
    await opts.onDeathMove(move, extras);
  }, opts.onDeathOptions, initial);
  /**
   * The core Help an Ally dialog. Task K1: it also lists the sheet's v2 help rules and reads its v2 helper dice, loaded before it opens
   * (the sheet's own state, no host request); a v2 help commits through the v2 commit path with the chosen ally.
   */
  const helpDialog = (choice?: Pick<V2HelpChoice, 'source' | 'rule'>): Promise<void> => {
    const open = (choices: V2HelpChoice[], die: number) => openHelpAlly(root, c, () => opts.restActors?.() ?? [], async (target, help) => {
      if (!opts.supportsHelpAlly?.() || !opts.onHelpAlly) throw new Error('Update the host to use Help an Ally.');
      await opts.onHelpAlly(target, help);
    }, choice, { choices, die, send: async (target, selected) => {
      if (!opts.supportsHelpAlly?.()) throw new Error('Update the host to use Help an Ally.');
      const message = await v2HelpAlly(c, v2Options, selected, target);
      if (message) throw new Error(message);
      render();
    } });
    // A sheet without v2 sources opens the dialog at once, as before.
    if (!sheetSources(c).sources.length) { open([], 0); return Promise.resolve(); }
    return Promise.all([v2HelpChoices(c, v2Options), v2HelpDie(c, v2Options)]).then(([choices, die]) => open(choices, die));
  };
  const openDamage = (host: HTMLElement = root) => openDamageDialog(host, c, (summary, severity, incomingDamage) => {
    opts.onLog?.(summary, undefined, undefined, incomingDamage);
    opts.onChange?.();
    render();
    if (severity >= 3 && opts.onDamageTaken) {
      void opts.onDamageTaken(severity).catch((e: Error) => opts.onLog?.(`Could not expire damage-linked effects: ${e.message}`));
    }
  }, undefined, opts.onIncomingDamage, (label, value) => opts.onLog?.(`${label}\nWard Die: 1d8 = ${value}\nIncoming damage reduced by ${value}.${value === 8 ? ' The Rune Ward trinket is destroyed.' : ''}`));
  const isReady = () => c.mancer?.done !== false && !(c.transformation === 'Shapeshifter' && !c.ancestryFeature);
  if (opts.bus) opts.bus.takeDamage = () => {
    if (opts.readOnly?.() || !isReady()) return false;
    openDamage(document.body);
    return true;
  };
  const inventoryQuery = { equipment: '', loot: '' };
  const expandedDescriptions = new Set<string>();
  const expandedQuickDescriptions = new Set<string>();

  function favoriteButton(category: FavoriteCategory, item: { name: string; source?: string }): HTMLButtonElement {
    const selected = isFavorite(c, category, item);
    const button = el('button', { type: 'button', class: 'favorite-button share-icon', disabled: !!opts.readOnly?.(),
      title: `${selected ? 'Remove' : 'Add'} ${item.name} ${selected ? 'from' : 'to'} Quick Access`,
      ariaLabel: `Favorite ${item.name}` }, selected ? '\u2605' : '\u2606');
    button.setAttribute('aria-pressed', String(selected));
    button.addEventListener('click', event => {
      event.preventDefault();
      event.stopPropagation();
      if (opts.readOnly?.()) return;
      const key = favoriteKey(category, item);
      c.quickAccessFavorites = selected ? (c.quickAccessFavorites ?? []).filter(value => value !== key)
        : [...(c.quickAccessFavorites ?? []), key];
      render();
    });
    return button;
  }

  function quickEntry(category: FavoriteCategory, item: { name: string; source?: string }, meta: Node | string, description: Node[], controls: Node[]): HTMLElement {
    const key = favoriteKey(category, item);
    const { toggle, text } = quickDescription(key, item.name, description);
    const row = el('article', { class: 'quick-entry' },
      el('div', { class: 'quick-entry-heading' }, toggle, favoriteButton(category, item)),
      el('div', { class: 'quick-meta muted' }, meta), text, ...controls);
    row.dataset.quickKey = key;
    return row;
  }

  function quickDescription(key: string, name: string, description: Node[]): { toggle: HTMLButtonElement; text: HTMLElement } {
    const text = el('div', { class: 'quick-description' }, ...description);
    const toggle = el('button', { type: 'button', class: 'quick-description-toggle' }, name);
    if (!text.textContent?.trim()) {
      text.hidden = true;
      toggle.disabled = true;
      toggle.classList.add('no-description');
      return { toggle, text };
    }
    const paint = () => {
      text.hidden = !expandedQuickDescriptions.has(key);
      toggle.setAttribute('aria-expanded', String(!text.hidden));
      toggle.title = `${text.hidden ? 'Show' : 'Hide'} ${name}'s description`;
    };
    toggle.addEventListener('click', () => {
      if (expandedQuickDescriptions.has(key)) expandedQuickDescriptions.delete(key);
      else expandedQuickDescriptions.add(key);
      paint();
    });
    paint();
    return { toggle, text };
  }

  function quickAccess(): HTMLElement {
    return withDerivedValues(c, buildQuickAccess);
  }

  function buildQuickAccess(): HTMLElement {
    const entries = quickAccessEntries(c);
    const sections: HTMLElement[] = [];
    const section = (name: string, rows: HTMLElement[]) => {
      if (rows.length) sections.push(el('section', { class: 'quick-section', ariaLabel: name }, el('h3', {}, name), ...rows));
    };
    section('Weapons', entries.weapons.map(w => weaponSlot(w, true)));
    section('Domain Cards', entries.cards.map(d => dcard(d, true, false, true)));
    section('Character Features', entries.features.map(({ feature, children }) => characterFeatureCard(feature, children, true)));
    section('Items', entries.items.map(i => quickEntry('item', i, `${i.type} \u00b7 \u00d7${i.qty}`,
      [el('p', {}, i.note || 'No description.')], [itemActions(i, true)])));
    const content = el('div', { class: 'quick-content' }, ...(sections.length ? sections : [
      el('p', { class: 'muted' }, 'No active favorites. Star entries on your sheet; weapons must be equipped and domain cards in your loadout.'),
    ]));
    if (opts.readOnly?.()) {
      content.querySelectorAll<HTMLInputElement | HTMLButtonElement | HTMLSelectElement>('button, input, select').forEach(control => {
        if (!control.matches('.quick-description-toggle')) control.disabled = true;
      });
    }
    return content;
  }
  let layoutPending = false;
  const scheduleLayout = () => {
    if (layoutPending || opts.visible?.() === false) return;
    layoutPending = true;
    requestAnimationFrame(() => {
      layoutPending = false;
      if (opts.visible?.() === false) return;
      layoutCards();
      root.querySelectorAll<HTMLTextAreaElement>('.bg-textarea').forEach(sizeBackgroundArea);
    });
  };
  const descriptionObserver = new ResizeObserver(scheduleLayout);
  descriptionObserver.observe(root);
  const cardLayoutObserver = new ResizeObserver(scheduleLayout);
  function layoutCards(): void {
    root.querySelectorAll<HTMLElement>('.cards:not(.cards-list)').forEach(grid => {
      const width = grid.clientWidth;
      if (!width) return;
      const gap = 10;
      const columns = width >= 610 ? 2 : 1;
      const cardWidth = (width - gap * (columns - 1)) / columns;
      const cards = [...grid.children].filter((node): node is HTMLElement => node instanceof HTMLElement && !node.hidden);
      for (const node of cards) node.style.width = `${cardWidth}px`;
      const heights = cards.map(node => node.getBoundingClientRect().height);
      const bottoms = Array<number>(columns).fill(0);
      cards.forEach((node, i) => {
        const column = columns === 2 && bottoms[1] < bottoms[0] ? 1 : 0;
        node.style.left = `${column * (cardWidth + gap)}px`;
        node.style.top = `${bottoms[column]}px`;
        bottoms[column] += heights[i] + gap;
      });
      const height = `${Math.max(0, ...bottoms.map(bottom => bottom - gap))}px`;
      if (grid.style.height !== height) grid.style.height = height;
    });
  }
  let sourceTooltip: HTMLElement | undefined;
  const hideSourceTooltip = () => {
    sourceTooltip?.remove();
    sourceTooltip = undefined;
  };
  root.addEventListener('scroll', hideSourceTooltip, true);
  root.addEventListener('keydown', (e) => {
    if (isKey(e, 'Escape')) hideSourceTooltip();
  });

  function share(node: HTMLElement, entry: SharedEntry, offer = false, canOffer = offer): HTMLElement {
    const header = (node.classList.contains('slot') ? node.querySelector('.top') : node.querySelector('.inventory-row-tools') ?? node.querySelector('.inventory-controls')) ?? (entry.category === 'feature'
      ? node.querySelector('.src') ?? node
      : node.querySelector('td, .ft, .top, .hd') ?? node);
    const remove = offer ? iconButton('delete', `Delete ${entry.item.name}`, async () => {
      const quantity = entry.category === 'item' && entry.item.qty > 1 ? ` (all ${entry.item.qty})` : '';
      if (!await confirmDialog(`Delete ${entry.item.name}${quantity} from this character's inventory?`, 'Delete item', 'Delete')) return;
      if (opts.readOnly?.() || !root.isConnected) return;
      const list = (entry.category === 'item' ? c.inventory : entry.category === 'weapon' ? c.carriedWeapons : c.carriedArmor) as unknown[];
      const index = list.indexOf(entry.item);
      if (index < 0) return;
      list.splice(index, 1);
      render();
    }) : undefined;
    remove?.classList.add('share-icon', 'delete-item');
    if (entry.category === 'domain' && canEdit()) header.append(deleteCardButton(entry.item));
    if (entry.category === 'weapon' && entry.item.generated !== 'companion' || entry.category === 'domain'
      || entry.category === 'feature' && (c.features.includes(entry.item) || c.heritage.includes(entry.item)) || entry.category === 'item')
      header.append(favoriteButton(entry.category, entry.item));
    if (opts.onShare) {
      const button = iconButton('chat', `Post ${entry.item.name} to chat`, () => opts.onShare!(entry));
      button.classList.add('share-icon');
      header.append(button);
      if (canOffer) {
        const transfer = iconButton('transfer', `Offer ${entry.item.name} for transfer`, () => offerEntry(entry));
        transfer.classList.add('share-icon');
        header.append(transfer);
      }
    }
    if (remove) header.append(remove);
    if (!opts.onShare) return node;
    if (transferable(entry) && opts.actorId && opts.onPrepareShare) {
      node.draggable = true;
      node.classList.add('inventory-draggable');
      node.addEventListener('dragstart', (e) => {
        if (!e.dataTransfer) return;
        const token = prepareInventoryDrag(opts.onPrepareShare!);
        e.dataTransfer.effectAllowed = 'copy';
        e.dataTransfer.setData(INVENTORY_DRAG, JSON.stringify({ actorId: opts.actorId, entry, token }));
      });
    }
    return node;
  }

  function offerEntry(entry: SharedEntry): void {
    const identity = (item: SharedEntry['item']) => {
      const fields = Object.fromEntries(Object.entries(item).filter(([key]) => key !== 'qty' && key !== 'image' && key !== 'instanceId'));
      if ('catalog' in item && item.catalog?.values) {
        fields.catalog = { ...item.catalog, values: Object.fromEntries(
          Object.entries(item.catalog.values).filter(([key]) => key !== 'image'),
        ) };
      }
      return JSON.stringify(fields, (_key, value: unknown) => value && typeof value === 'object' && !Array.isArray(value)
        ? Object.fromEntries(Object.entries(value).sort(([a], [b]) => a.localeCompare(b))) : value);
    };
    const available = entry.category === 'gold' ? Math.max(0, Math.floor(c.gold))
      : (entry.category === 'item' ? c.inventory : entry.category === 'weapon' ? c.carriedWeapons : c.carriedArmor)
        .filter(item => identity(item) === identity(entry.item))
        .reduce((n, item) => n + ('qty' in item ? item.qty : 1), 0);
    if (available <= 0) return;
    if (available <= 1) { opts.onShare?.(entry, 1); return; }
    const dialog = el('dialog', { class: 'inventory-picker' });
    const input = el('input', { type: 'number', min: '1', max: String(available), step: '1', value: String(available), required: true, ariaLabel: 'Quantity to offer' });
    const cancel = el('button', { type: 'button' }, 'Cancel');
    const submit = el('button', { type: 'submit', class: 'primary' }, 'Offer transfer');
    const form = el('form', {}, el('h3', {}, `Offer ${entry.item.name}`),
      el('label', {}, `Quantity (up to ${available})`, input), el('div', { class: 'row' }, cancel, submit));
    cancel.addEventListener('click', () => dialog.close());
    form.addEventListener('submit', e => {
      e.preventDefault();
      if (!form.reportValidity()) return;
      opts.onShare?.(entry, input.valueAsNumber);
      dialog.close();
    });
    dialog.addEventListener('close', () => dialog.remove(), { once: true });
    dialog.append(form);
    document.body.append(dialog);
    dialog.showModal();
    input.focus();
    input.select();
  }

  function addCustomItem(): void {
    const dialog = el('dialog', { class: 'inventory-picker' });
    const name = el('input', { type: 'text', required: true, maxLength: 120, ariaLabel: 'Item name' });
    const note = el('textarea', { rows: 3, maxLength: 2000, ariaLabel: 'Item description' }) as HTMLTextAreaElement;
    const type = el('select', { ariaLabel: 'Item type' }, ...(['loot', 'gear', 'consumable', 'class item'] as const).map(t => el('option', { value: t }, t)));
    type.value = 'loot';
    const amount = el('input', { type: 'number', min: '1', max: '99', step: '1', value: '1', required: true, ariaLabel: 'Quantity' });
    type.addEventListener('change', () => { amount.max = type.value === 'consumable' ? '5' : '99'; });
    const cancel = el('button', { type: 'button' }, 'Cancel');
    const submit = el('button', { type: 'submit', class: 'primary' }, 'Add item');
    const form = el('form', {}, el('h3', {}, 'Add custom item'),
      el('label', {}, 'Name', name), el('label', {}, 'Description (optional)', note),
      el('label', {}, 'Type', type), el('label', {}, 'Quantity', amount), el('div', { class: 'row' }, cancel, submit));
    cancel.addEventListener('click', () => dialog.close());
    form.addEventListener('submit', e => {
      e.preventDefault();
      if (!name.value.trim()) name.value = '';
      if (!form.reportValidity()) return;
      const item: InventoryItem = { name: name.value.trim(), type: type.value as InventoryItem['type'], qty: amount.valueAsNumber, custom: true };
      item.image = INVENTORY_ITEM_ICONS[item.type];
      if (note.value.trim()) item.note = note.value.trim();
      c.inventory.push(item);
      dialog.close();
      opts.onChange?.();
      render();
    });
    dialog.addEventListener('close', () => dialog.remove(), { once: true });
    dialog.append(form);
    document.body.append(dialog);
    dialog.showModal();
    name.focus();
  }

  const v2Options: V2SheetOptions = {
    onLog: (text, rollSource) => opts.onLog?.(text, rollSource),
    gmFear: () => opts.gmFear?.() ?? 0,
    readOnly: () => opts.readOnly?.() === true,
    ...opts.onV2Commit && { commit: opts.onV2Commit },
    ...opts.v2CommitReports && { commitReports: true },
    ...opts.v2Party && { party: opts.v2Party },
    ...opts.v2Actors && { actors: opts.v2Actors },
    ...opts.v2SelfUses && { selfUses: opts.v2SelfUses },
    rollBlocker: () => c.pendingDeathRoll ? 'Resolve pending Risk It All recovery in chat before rolling.' : undefined,
    ...opts.actorId && { actorId: opts.actorId },
    // Task K1: a v2 help rule's button opens the core Help an Ally dialog with it selected.
    helpAlly: choice => { void helpDialog(choice).catch((e: Error) => opts.onLog?.(`Could not open Help an Ally: ${e.message}`)); },
    // Task RD4: a v2 death-move action opens the core death-move dialog with its move chosen.
    deathMove: move => deathDialog(move),
  };
  opts.v2WatchSaves?.(previous => { void v2WatchRules(c, v2Options, previous).catch(error => console.warn('Watch rules:', error)); });
  /** v2 roll options for a roll dialog; `tags` are the dialog's current roll tags. */
  const v2Roll = (input: Omit<SheetRollInput, 'tags'>, extraTags: (tags: string[]) => string[] = tags => tags, nested?: NestedRuns): V2RollSetup =>
    Object.assign((tags: string[]): V2RollPanel | undefined => v2RollPanel(c, v2Options, { ...input, tags: extraTags(tags) }, nested),
      { rollInput: (tags: string[]) => ({ tags: extraTags(tags), ...input.rollSource && { rollSource: input.rollSource } }) });

  const sendRoll = (source: string, weapon?: string, rollSource?: RollSource, onRef?: (ref: string) => void,
    details?: SheetRollInput, submit: (request: RollRequest) => boolean | Promise<boolean> = opts.onRoll) => (r: RollRequest): boolean | Promise<boolean> => {
    if (c.pendingDeathRoll) { opts.onLog?.('Resolve pending Risk It All recovery in chat before rolling.'); return false; }
    const ref = Math.random().toString(36).slice(2, 12);
    const full: RollRequest = { ...r, ref, source: r.source ?? source, ...(rollSource ? { rollSource } : {}), ...(weapon ? { weapon } : {}), ...(opts.actorId ? { actorId: opts.actorId } : {}) };
    onRef?.(ref);
    // Recorded before the send (task K6): a transactional roll (host-owned options) is broadcast by the host before it answers, and
    // the roll's automatic v2 triggers (bus.v2RollPosted) only run for a roll this sheet has recorded. An unsent roll is forgotten.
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
  /** Task J3: a v2 rule's `borrowCard` step opens Copycat's card picker over the host's list of the other characters' cards. */
  if (opts.actorId) v2Options.performBorrow = async request => {
    const picked = await pickCopycatCard(c, opts.actorId!, request.maxLevel);
    return picked && { actor: picked.actorId, from: picked.actorName, name: picked.card.name, level: picked.card.level };
  };
  /** A v2 rule's plain chat roll: the v1 `sendRoll` request, sent for this sheet with the source's own roll source. */
  v2Options.performChatRoll = async (request, rollSource, sourceLabel, prefixPaid = false) => {
    if (c.pendingDeathRoll) { opts.onLog?.('Resolve pending Risk It All recovery in chat before rolling.'); return false; }
    // The run commits its cost only after the roll was sent, so an unsent roll spent nothing more; only costs up to an earlier
    // requested roll of the run may already be paid.
    const paidBefore = 'Its costs up to the requested roll were already paid; nothing more was spent.';
    const notSent = prefixPaid ? `Not connected. ${paidBefore}` : 'Not connected. Nothing was spent.';
    const legacyKey = sourceInstances(c).find(instance => instance.key === request.origin.source)?.legacyKey;
    // v1's host tagged the rolls it made for a feature action `featureAction:<key>:<action>`, which roll triggers select (G2c).
    const actionTag = request.action !== undefined && legacyKey ? [`featureAction:${legacyKey}:${request.action}`] : [];
    const consequence = request.consequence !== undefined ? { consequence: request.consequence } : {};
    if (request.spent === undefined && request.damage !== undefined) {
      // A damage roll v1's host rolled for the feature (fixed or host-owned damage, a resource roll of a chat trigger): its dice as
      // written, tagged like the host's feature damage roll, with the line it showed under the source's name.
      const expression = `${request.count === 0 ? '0' : `${request.count}d${request.sides}`}${request.bonus ? `+${request.bonus}` : ''}`;
      const tags = ['damage', ...request.damage === 'magic' ? ['magicdamage'] : [], ...actionTag];
      const sent = await sendRoll(tags.join(','), undefined, rollSource, undefined,
        { tags, ...(rollSource && { rollSource }) })({ label: request.label.slice(0, 80), expression, ...consequence,
        contributions: [{ label: `${sourceLabel ?? rollSource?.name ?? request.label} ${expression}`.slice(0, 120), expression }] });
      if (!sent) opts.onLog?.(prefixPaid ? `Not connected. The roll was not sent. ${paidBefore}` : 'Not connected. The roll was not sent and nothing was spent.');
      return sent;
    }
    if (request.spent !== undefined) {
      // A resource roll: the dice the player paid for, a damage roll when it has a type (v1's resource-roll dialog).
      const key = sourceInstances(c).find(instance => instance.key === request.origin.source)?.legacyKey;
      const expression = `${request.count}d${request.sides}${request.bonus ? `+${request.bonus}` : ''}`;
      // Task TX0b: "1 handful of gold", "2 handfuls of gold".
      const breakdown = countText(request.count, request.spentOne ?? request.spent, request.spent);
      const post = () => sendRoll(request.damage
        ? `damage,${request.damage === 'magic' ? `magicdamage${key?.startsWith('card:') ? ',spelldamage' : ''}` : 'physicaldamage'}`
        : key ?? '', undefined, rollSource)({
        label: request.damage ? damageRollLabel(request.label) : request.label, expression,
        contributions: [{ label: breakdown, expression }],
      });
      // v1 keeps its amount dialog open with this message so the player can retry; the amount is already chosen here, so retry offers the same roll.
      while (!await post())
        if (!await confirmDialog(notSent, request.label, 'Try again')) return false;
      return true;
    }
    const dice = request.count === 0 ? '0' : request.sides === undefined ? String(request.count)
      : `${request.count}d${request.sides}${request.keep === undefined ? '' : `kh${request.keep}`}`;
    const base = request.base?.value ?? 0;
    // Task Z5: a roll tagged for a feature action is marked as a v2 plain roll, which v1's card-named roll contexts
    // (rollbuttons.ts rollContext) leave alone.
    const plainTags = actionTag.length ? [...actionTag, V2_PLAIN_ROLL_TAG] : actionTag;
    const post = () => sendRoll(plainTags.join(','), undefined, rollSource, undefined, { tags: plainTags, ...(rollSource && { rollSource }) })({
      label: request.label.slice(0, 80), expression: `${base}+${dice}`, ...consequence,
      contributions: [...(request.base ? [{ label: request.base.label, expression: String(base) }] : []),
        { label: `${sourceLabel ?? rollSource?.name ?? request.label} ${dice}`.slice(0, 120), expression: dice }],
    });
    const sent = await post();
    if (!sent) opts.onLog?.(prefixPaid ? `Not connected. The roll was not sent. ${paidBefore}` : 'Not connected. The roll was not sent and nothing was spent.');
    return sent;
  };
  /**
   * A v2 rule's damage request: opens the damage dialog of a sheet damage action exactly as v1 does, titled with the source's row label
   * and charging the action's cost beside the selected options'. Resolves true once the roll was sent, false when the dialog closed
   * unsent or could not open; nothing is spent or applied before the send.
   */
  v2Options.performDamage = (request, rollSource, sourceLabel, pending) => new Promise<boolean>(resolve => {
    // The weapon form (G2c, v1 Glancing Blow): the damage dialog of the posted roll's equipped weapon, at half Proficiency.
    const equipped = request.weapon === undefined ? undefined : request.weapon === companionWeapon(c)?.name ? companionWeapon(c)
      : activeWeapons(c).find(weapon => weapon.name === request.weapon);
    if (request.weapon !== undefined && !equipped) {
      opts.onLog?.(`${request.weapon} is no longer equipped.`);
      resolve(false);
      return;
    }
    const dice = request.dice ?? { count: 0, sides: 2 };
    const { count, sides, bonus } = dice;
    const spec: NonNullable<ActionDef['damage']> = { dice: `${count}d${sides}${bonus ? `${bonus > 0 ? '+' : ''}${bonus}` : ''}`,
      ...request.fixed !== undefined && { fixed: request.fixed }, ...request.extraDice !== undefined && { extraDice: request.extraDice },
      // A spell's damage is magic unless typed, as v1's chat-card feature damage (spellDamage).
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
      // A v2 half-Proficiency roll is an ordinary damage roll (no host-side Glancing Blow resolution), so the host context is left out.
      const halfProficiency: WeaponDamageAction = { submit: async ({ weaponDamage: _context, ...roll }) =>
        await opts.onRoll({ ...roll, ...request.recipient !== undefined && { toId: request.recipient } }) };
      if (equipped) openWeaponDamage(equipped, request.critical === true, ['damage'], after, undefined, request.attackFear, 0, 0,
        request.halfProficiency ? halfProficiency : undefined, undefined, undefined, hooks);
      else openWeaponDamage(featureWeapon(sourceLabel ?? rollSource?.name ?? 'Damage', spec), request.critical === true,
        request.spell ? ['damage', 'spelldamage'] : ['damage'], after, rollSource,
        request.attackFear, 0, 0, undefined, undefined, undefined, hooks);
    }, (error: Error) => { opts.onLog?.(`Could not use ${sourceLabel ?? 'this action'}: ${error.message}`); resolve(false); });
  });
  const rollDuality = (label: string, trait: TraitName | null, targets: string[], weapon?: Weapon, rollSource?: RollSource, difficulty?: number) => {
    const allTargets = [...targets, 'action', ...(weapon?.profile ? [`weaponProfile:${weapon.profile}`] : [])];
    const source = rollSource ?? (targets.includes('companion') ? rollSourceFor(c, 'companion') : weapon ? rollSourceFor(c, `weapon:${weapon.name}`) : undefined);
    const v2 = v2Roll({ ...(weapon ? { weapon } : {}), ...(source ? { rollSource: source } : {}) });
    const bonus = rollBonus(c, allTargets, weapon, false, v2.rollInput(allTargets));
    const send = sendRoll(allTargets.join(','), weapon?.name, source, undefined, { tags: allTargets, ...(weapon && { weapon }), ...(source && { rollSource: source }) });
    openRollDialog(root, c, label, trait ? traitContributions(c, trait) : [], bonus, request => send(request.difficulty !== undefined || difficulty === undefined ? request : { ...request, difficulty }), () => { render(); }, allTargets, undefined, undefined, weapon, false, undefined, undefined, undefined, 0, undefined, undefined, opts.supportsDomainCardAutomation, undefined, false, undefined, undefined, opts.supportsHelpAlly,
      v2);
  };
  if (opts.bus) opts.bus.reactionRoll = (label, trait) => {
    rollDuality(label, trait, ['reaction']);
    return true;
  };
  /**
   * A v2 rule's requested roll: opens the roll dialog titled `title` and resolves the roll once the host posts
   * this sheet's roll with the sent ref. Closing the dialog without sending, or losing the connection, cancels.
   */
  /**
   * Commits still to come for rolls this sheet already sent (rolls go out before their costs commit): a roll posted meanwhile
   * runs its automatic after-roll triggers only once they settled, so the triggers start from the committed sheet.
   */
  const rollHolds = new Set<Promise<unknown>>();
  const holdRollTriggers = (until: Promise<unknown>) => {
    rollHolds.add(until);
    const release = () => { rollHolds.delete(until); };
    void until.then(release, release);
  };
  v2Options.holdRollTriggers = holdRollTriggers;
  v2Options.rollTriggersReady = async () => { await Promise.allSettled([...rollHolds]); };
  /**
   * The feature weapon a v2 source's damage rule makes (G2c, `requestRoll.weapon`), named like v1's feature weapon after the source's
   * row; undefined when the source or rule is gone.
   */
  const v2FeatureWeapon = (sourceKey: string, ruleId: string, label: string, effect?: { rule?: string; key: string }): Weapon | undefined => {
    const own = sheetSources(c).sources.find(source => source.key === sourceKey)?.automation.rules;
    // Task G2e: the weapon rule of the effect the requesting rule applies (`requestRoll.weaponEffect`).
    const rules = effect ? own?.find(item => item.id === effect.rule)?.steps
      .find((step): step is Extract<V2Step, { type: 'applyEffect' }> => step.type === 'applyEffect' && step.effect.key === effect.key)?.effect.automation?.rules
      : own;
    const rule = rules?.find(item => item.id === ruleId);
    const damage = rule?.steps.find(step => step.type === 'requestDamage' && typeof step.dice?.count === 'number');
    if (damage?.type !== 'requestDamage' || !damage.dice) return undefined;
    const { count, sides } = damage.dice;
    const bonus = typeof damage.dice.bonus === 'number' ? damage.dice.bonus : 0;
    return featureWeapon(label, { dice: `${count}d${sides}${bonus ? `${bonus > 0 ? '+' : ''}${bonus}` : ''}`,
      ...damage.fixed && { fixed: true }, ...damage.extraDice && { extraDice: damage.extraDice },
      ...damage.damageType && { type: damage.damageType }, ...damage.spellcastCount && { count: 'spellcast' as const } });
  };
  const performRoll = (bus: SheetBus) => (request: V2RollRequest, title: string, requestedBy?: RollSource, nested?: RollGate): Promise<RollData | undefined> => {
    let trait: TraitName | undefined;
    try { trait = requestedRollTrait(c, request.trait); }
    catch (error) { return Promise.reject(error); }
    const targets = requestedRollTags(c, request);
    // A requested attack carries the feature weapon of the source's damage rule, as v1's action roll does (G2c).
    const sourceName = sourceInstances(c).find(instance => instance.key === request.origin?.source)?.name;
    const weapon = request.weapon !== undefined && request.origin
      ? v2FeatureWeapon(request.origin.source, request.weapon, sourceName ?? requestedBy?.name ?? title,
        request.weaponEffect !== undefined ? { rule: request.origin.rule, key: request.weaponEffect } : undefined) : undefined;
    if (request.weapon !== undefined && !weapon) return Promise.reject(new Error('The damage of this attack is no longer available.'));
    // The roll names the damage rule by source instance key, so its chat Damage button runs exactly that rule (G2c); a rule of an
    // effect the action applies is named with the effect's key, and the button runs it on the applied effect (G2e).
    if (weapon && request.origin && request.weapon !== undefined) targets.push(v2WeaponTag(request.origin.source, request.weapon),
      ...request.weaponEffect !== undefined ? [v2WeaponEffectTag(request.weaponEffect)] : []);
    const v2 = v2Roll({ ...(weapon && { weapon }), ...(requestedBy && { rollSource: requestedBy }) }, tags => tags, nested);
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
      const send = sendRoll(targets.join(','), weapon?.name, requestedBy, next => { ref = next; },
        { tags: targets, ...(weapon && { weapon }), ...(requestedBy && { rollSource: requestedBy }) });
      // The roll is sent first, as v1 sends it; the requesting run commits what it staged so far (its costs and the joined
      // options') only afterwards (`RollGate.posted`), so nothing host-bound comes before the dice.
      const roll = async (r: RollRequest) => {
        try {
          const outgoing = r.difficulty !== undefined || request.difficulty === undefined ? r : { ...r, difficulty: request.difficulty };
          // The roll's automatic triggers wait for the requesting run's commits.
          if (nested?.settled) holdRollTriggers(nested.settled);
          const result = await send(outgoing);
          sent = result;
          if (!result) {
            void noticeDialog('The requested roll was rejected or could not be sent. The action was cancelled and nothing was applied.', title);
            finish(undefined);
            return false;
          }
          if (!done) timeout = setTimeout(() => {
            void noticeDialog('The requested roll was not received before the timeout. The action was cancelled.', title);
            finish(undefined);
          }, 30000);
          return true;
        } catch (error) {
          void noticeDialog(`The requested roll could not be sent: ${(error as Error).message}. The action was cancelled and nothing was applied.`, title);
          finish(undefined);
          return false;
        }
      };
      // The dialog closes once its options joined the run (a local step), so the run's prefix commit starts with them.
      openRollDialog(root, c, title, trait ? traitContributions(c, trait as TraitName) : [], bonus, roll, () => { render(); }, targets, undefined, undefined, weapon, false, undefined, undefined, undefined, 0, undefined, undefined, opts.supportsDomainCardAutomation, undefined, false, undefined, undefined, opts.supportsHelpAlly,
        v2, () => { if (sent) nested?.posted?.(); dialogSettled(); if (!sent) finish(undefined); }, true);
    });
  };
  if (opts.bus) {
    const bus = opts.bus;
    v2Options.performRoll = performRoll(bus);
    bus.v2RollActions = (m, viewerPlayer) => {
      const posted = postedRoll(c, m, m.ref ? bus.sent.get(m.ref) : undefined, opts.actorId, viewerPlayer);
      return posted ? v2RollTriggers(c, v2Options, posted) : Promise.resolve([]);
    };
    bus.v2RollReward = m => {
      const posted = postedRoll(c, m, m.ref ? bus.sent.get(m.ref) : undefined, opts.actorId);
      return posted ? v2RollRewardBonus(c, v2Options, posted) : { hope: 0, stress: 0, rules: [] };
    };
    /** v1's chat-card reroll of a roll trigger, posted for a v2 rule's `dualityDice repeat` before its run commits. */
    v2Options.repeatRoll = async (m, repeat) => {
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
    bus.v2RollPosted = m => {
      if (!m.ref || !bus.sent.has(m.ref)) return;
      // The commits of what was sent with this roll (its options, the v2 action that asked for it) settle first, then the
      // roll's automatic triggers run on the committed sheet, so neither batch stales the other.
      const hold = Promise.allSettled([...rollHolds]);
      const ref = m.ref;
      void hold.then(async () => {
        const posted = postedRoll(c, m, bus.sent.get(ref));
        if (posted) await v2AutomaticRollTriggers(c, v2Options, posted, next => postedRoll(c, next, bus.sent.get(ref)));
      });
    };
    // The next host update of a roll in chat (task G2e): automatic rules that do not change the roll wait for the ones that do.
    v2Options.rollUpdated = m => new Promise(resolve => {
      const stop = bus.watchRollUpdates(update => {
        if (update.id !== m.id || update.ts !== m.ts) return;
        clearTimeout(timer);
        stop();
        const { type: _type, ...changes } = update;
        resolve({ ...m, ...changes });
      });
      const timer = setTimeout(() => { stop(); resolve(undefined); }, 15000);
    });
  }
  const rollDamage = (label: string, expression: string, rollSource?: RollSource) =>
    sendRoll('damage', undefined, rollSource, undefined, { tags: ['damage'], ...(rollSource && { rollSource }) })({ label, expression });
  const openWeaponDamage = (w: Weapon, critical = false, targets = ['damage'], after?: () => void, rollSource?: RollSource, attackFear?: number, proficiencyBonus = 0, linkedBonus = 0, action?: WeaponDamageAction, outcome?: 'hope' | 'fear' | 'critical', linkedSource?: RollSource, hooks?: DamageDialogHooks) => {
    const title = `${w.name}${w.profile ? ` (${w.profile})` : ''}`;
    const tags = ['damage', ...(w.damageType === 'magic' ? ['magicdamage'] : []), ...(targets.includes('spelldamage') ? ['spelldamage'] : []), ...(w.profile ? [`weaponProfile:${w.profile}`] : []), ...(w.dieOverride ? [`damageDie:${w.dieOverride}`] : [])];
    const source = rollSource ?? rollSourceFor(c, `weapon:${w.name}`);
    const v2 = v2Roll({ weapon: w, ...(source ? { rollSource: source } : {}), ...(attackFear !== undefined && { attackFear }),
      ...(outcome && { attackOutcome: outcome }) }, () => tags, hooks?.nested);
    const bonus = rollBonus(c, targets, w, false, v2.rollInput(targets));
    if (linkedBonus) {
      bonus.value += linkedBonus;
      bonus.contributions.push({ label: 'Rage Up', expression: String(linkedBonus), rollSource: linkedSource });
      bonus.names.push('Rage Up');
    }
    const sendDamage = sendRoll(tags.join(','), w.name, source, undefined, { tags, weapon: w, ...(source && { rollSource: source }) },
      action ? request => action.submit(request) : opts.onRoll);
    openRollDialog(root, c, w.generated === 'feature' ? damageRollLabel(title) : `${title} damage`, [], bonus, sendDamage,
      () => { after?.(); render(); }, targets, w, opts.supportsKeptDice, undefined, critical, opts.supportsRollMultipliers, attackFear, opts.supportsBrawlerRolls, proficiencyBonus, opts.supportsDruidAutomation, opts.supportsSeraphAutomation, opts.supportsDomainCardAutomation, opts.supportsZeroKeptDice, !!action, outcome, opts.supportsWeaponAutomation, opts.supportsHelpAlly,
      v2, hooks?.onClose, false, hooks?.pending);
  };
  if (opts.bus) opts.bus.spellDamage = (label, spec, critical, onSent, rollSource) => {
    const spell = featureWeapon(label, { ...spec, type: spec.type ?? 'magic' });
    openWeaponDamage(spell, critical, ['damage', 'spelldamage'], onSent, rollSource);
    return true;
  };
  if (opts.bus) opts.bus.damage = (name, critical, attackFear, proficiencyBonus, linkedBonus, action, outcome, attack, linkedSource) => {
    const companion = companionWeapon(c);
    const equipped = companion?.name === name ? companion : activeWeapons(c).find((x) => x.name === name);
    const profiled = equipped && attack?.profile ? weaponWithProfile(equipped, attack.profile) : equipped;
    const w = profiled && attack?.damageDie ? { ...profiled, damage: profiled.damage.replace(/(\d*)d\d+/i, `$1d${attack.damageDie}`), dieOverride: attack.damageDie } : profiled;
    if (w?.generated === 'companion' && !companionAvailable(c)) { opts.onLog?.(sharedText('companion.unavailable')); return false; }
    if (w) openWeaponDamage(w, critical, ['damage'], undefined, undefined, attackFear, proficiencyBonus, linkedBonus, action, outcome, linkedSource);
    else {
      if (action) return false;
      // A v2 source's attack carries the feature weapon of one of its damage rules (G2c, `requestRoll.weapon`): the chat Damage
      // button runs that rule as the attack's damage, with its critical and Fear die. The roll names the rule by source key; a roll
      // without that tag is resolved by the weapon's name after every v1 source of that name.
      const runV2 = (found: { sourceKey: string; ruleId: string }) => {
        void v2RunAction(c, v2Options, { ...found, changed: name, rowLabel: name,
          damage: { critical: critical === true, ...attackFear !== undefined && { attackFear } } })
          .then(message => { if (message) void noticeDialog(message, name); }, (error: Error) => { void noticeDialog(error.message, name); });
        return true;
      };
      const found = v2DamageRule(c, name, attack?.v2Weapon);
      return found ? runV2(found) : false;
    }
    return true;
  };
  let renderPending = false;
  let renderSave = false;
  opts.bus?.subscribe((save = true) => {
    renderSave ||= save;
    if (renderPending) return;
    renderPending = true;
    queueMicrotask(() => {
      renderPending = false;
      const save = renderSave;
      renderSave = false;
      render(save);
    });
  });
  if (opts.bus) opts.bus.v2FollowUp = (source, rule) => v2FollowUp(c, v2Options, source, rule);
  if (opts.bus) opts.bus.v2AllyDamageReactions = () => v2AllyDamageReactions(c, v2Options);
  if (opts.bus) opts.bus.v2Claim = (message, option) => v2Claim(c, v2Options, message, option);
  if (opts.bus) opts.bus.v2RestRerolls = (message, die) => v2RestRerolls(c, v2Options, message, die);
  for (const ev of ['click', 'input', 'change']) root.addEventListener(ev, event => {
    const target = event.target as Element;
    if (target.closest('.tabs, .card-view-switch, .feature-search, .sheet-edit-control')
      || ev === 'click' && target.closest('.domain-list-summary') && !target.closest('button')) return;
    if (!opts.readOnly?.()) opts.onChange?.();
  });

  const v2HidesProse = (automation: unknown) => sheetSources(c).sources.some(source =>
    source.automation === automation && source.automation.presentation?.hideProseControls === true);
  // Task M5: only a v2 source's presentation names a Spellcast Difficulty; v1 automation runs nowhere.
  const spellcastDifficulty = (automation: Automation | undefined) => automationKind(automation) === 'v2'
    ? sheetSources(c).sources.find(source => source.automation === automation)?.automation.presentation?.spellcastDifficulty
    : undefined;
  /** Re-evaluates rendered action buttons after a resource changes without re-rendering the sheet. */
  let actionRefreshers: Array<() => void> = [];
  const refreshActions = () => actionRefreshers.forEach((fn) => fn());
  /**
   * The automation row of a source: a v2 source's actions, resources and state (D1 surfaces). Task M2: there is no v1 engine;
   * a source whose automation is still v1 (it could not convert on load) offers nothing and says so on the sheet.
   */
  function actionRow(_key: string, a: Automation | undefined, label: string): HTMLElement | null {
    if (automationKind(a) === 'v2')
      return v2SourceRow(c, v2Options, { automation: a, label, register: refresh => actionRefreshers.push(refresh), onAdjusted: () => render(false) })?.element ?? null;
    return a !== undefined && unconvertedAutomation(a) ? el('div', { class: 'error' }, `${label}: ${UNCONVERTED_AUTOMATION}`) : null;
  }

  /** The weapon a damage request rolls with (a v2 damage rule's feature weapon, a spell's damage). */
  function featureWeapon(label: string, spec: NonNullable<ActionDef['damage']>): Weapon {
    const spellcast = c.traits.find(trait => trait.spellcast);
    const count = spellcast ? Math.max(0, Math.floor(traitTotal(c, spellcast.name))) : 0;
    const dice = (spec.count === 'spellcast'
      ? spec.dice.replace(/(\d*)d(\d+)/gi, (_term, diceCount: string, sides: string) => count > 0 ? `${Number(diceCount || 1) * count}d${sides}` : '0')
      : spec.dice).replace(/@([a-z_][\w-]*?)(?=d\d)/gi, (value) => String(Math.max(0, evalValue(value, c))));
    return { name: label, generated: 'feature', slot: 'Primary', damageType: spec.type === 'magic' ? 'magic' : 'phys', trait: 'Instinct',
      range: '', damage: dice, hands: 1, tier: 0, fixedDice: spec.fixed || spec.count === 'spellcast',
      ...(spec.extraDice ? { featureExtraDice: spec.extraDice } : {}) };
  }

  let previousEquipment = structuredClone({ inventory: c.inventory, activeWeapons: c.activeWeapons, carriedWeapons: c.carriedWeapons });
  const render = (save = true) => {
    // Task G3h: consequence lines of the sheet's own effect settling, posted once this render (which settles too) is done.
    queueMicrotask(() => {
      const lines = takeLifecycleReports(c);
      if (lines.length && !opts.readOnly?.()) opts.onLog?.(formatActionReport({ title: sharedText('report.effectEndedTitle'), character: c.name, lines }));
    });
    hideSourceTooltip();
    cardLayoutObserver.disconnect();
    const scroll = root.querySelector('.pages')?.scrollTop ?? 0;
    const sidebarScroll = root.querySelector('.sheet-sidebar')?.scrollTop ?? 0;
    const readOnly = opts.readOnly?.() === true;
    const bonded = readOnly ? null : resolveBonded(c, rollLocal);
    if (bonded) opts.onLog?.(bonded);
    syncPairedEquipment(c, previousEquipment);
    previousEquipment = structuredClone({ inventory: c.inventory, activeWeapons: c.activeWeapons, carriedWeapons: c.carriedWeapons });
    // A row just added from the compendium (since R3 often a v2 source) folds into derived values only with an instance ID;
    // the autosave's state sync would give it one only after this render.
    if (hasUnassignedV2Row(c)) assignInstanceIds(c);
    syncDerived(c);
    const ready = isReady();
    if (opts.visible?.() === false) {
      actionRefreshers = [];
      if (opts.miniVisible?.()) opts.onMiniStrip?.(ready ? miniStrip() : null);
      if (opts.miniVisible?.() || opts.quickAccessVisible?.()) opts.onQuickAccess?.(ready && opts.quickAccessVisible?.() ? quickAccess() : null);
      if (!readOnly && save) opts.onChange?.();
      return;
    }
    actionRefreshers = [];
    const editControl = editSwitch();
    opts.onEditControl?.(editControl);
    root.classList.toggle('edit-mode', canEdit());
    // One derived-value memo scope for the page build: building only reads the sheet (handlers run later).
    root.replaceChildren(...withDerivedValues(c, () => [...(opts.onEditControl ? [] : [el('div', { class: 'sheet-title' }, el('h2', {}, 'Daggerheart sheet'), editControl)]), header(), ...(c.mancer?.done === false ? [startBanner()] : c.transformation === 'Shapeshifter' && !c.ancestryFeature ? [ancestryBanner()] : [
      el('div', { class: 'sheet-layout' },
        el('aside', { class: 'sheet-sidebar', ariaLabel: 'Traits' }, traits()),
        el('div', { class: 'sheet-main' }, tabs(), pages())),
    ])]));
    root.querySelectorAll<HTMLElement>('.cards, .cards > .dcard, .cards > .feat').forEach(node => cardLayoutObserver.observe(node));
    layoutCards();
    root.querySelectorAll<HTMLTextAreaElement>('.bg-textarea').forEach(sizeBackgroundArea);
    opts.onMiniStrip?.(c.mancer?.done === false || (c.transformation === 'Shapeshifter' && !c.ancestryFeature) ? null : miniStrip());
    if (opts.quickAccessVisible?.()) opts.onQuickAccess?.(ready ? quickAccess() : null);
    if (readOnly) {
      applyReadOnlyControls();
    } else if (save) opts.onChange?.();
    const p = root.querySelector('.pages');
    if (p) p.scrollTop = scroll;
    const sidebar = root.querySelector('.sheet-sidebar');
    if (sidebar) sidebar.scrollTop = sidebarScroll;
    scheduleLayout();
  };

  function editSwitch(): HTMLElement {
    const button = el('button', { type: 'button', class: 'sheet-edit-switch', role: 'switch', disabled: opts.readOnly?.() === true, ariaLabel: 'Edit mode' },
      el('span', { class: 'switch-track', ariaHidden: 'true' }, el('span', { class: 'switch-thumb' })),
      el('span', {}, canEdit() ? 'On' : 'Off'));
    button.setAttribute('aria-checked', String(canEdit()));
    button.addEventListener('click', () => {
      if (opts.readOnly?.()) return;
      editMode = !editMode;
      render(false);
    });
    return el('div', { class: 'sheet-edit-control' }, el('span', { class: canEdit() ? 'sheet-edit-label' : 'sheet-edit-label muted' }, 'Edit mode'), button);
  }

  function textEdit(label: string, value: string, set: (value: string) => void, commitOnBlur = false): HTMLInputElement {
    const input = el('input', { type: 'text', value, ariaLabel: label, readOnly: !canEdit() });
    let committed = value;
    input.addEventListener(commitOnBlur ? 'blur' : 'input', () => {
      if (!canEdit() || commitOnBlur && input.value === committed) return;
      set(input.value);
      committed = input.value;
      if (commitOnBlur) opts.onChange?.();
    });
    return input;
  }

  function numberEdit(label: string, value: number, set: (value: number) => void, limit?: number): HTMLInputElement {
    const input = el('input', { type: 'number', ...(limit === undefined ? {} : { min: String(-limit), max: String(limit) }), step: '1', value: String(value), ariaLabel: label });
    input.addEventListener('click', event => event.stopPropagation());
    input.addEventListener('change', () => {
      if (!canEdit()) return;
      if (!Number.isSafeInteger(input.valueAsNumber) || limit !== undefined && Math.abs(input.valueAsNumber) > limit) {
        input.setCustomValidity(limit === undefined ? 'Enter a whole number.' : `Enter a whole number from -${limit} to +${limit}.`);
        input.reportValidity();
        return;
      }
      input.setCustomValidity('');
      set(input.valueAsNumber);
      render();
    });
    return input;
  }

  function slotEditor(kind: 'hp' | 'stress' | 'armor'): ((slots: number) => void) | undefined {
    return canEdit() ? slots => {
      if (!canEdit()) return;
      setTrackSlots(c, kind, slots);
      render();
    } : undefined;
  }

  function applyReadOnlyControls(): void {
    root.querySelectorAll<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement | HTMLButtonElement>('input, textarea, select, button').forEach(control => {
      if (control.matches('.tabs [role="tab"], .loot-description-toggle, .card-view-switch button, .feature-search')) return;
      if (control instanceof HTMLInputElement && ['text', 'number', 'search'].includes(control.type) || control instanceof HTMLTextAreaElement)
        control.readOnly = true;
      else control.disabled = true;
    });
    root.querySelectorAll<HTMLElement>('[draggable="true"]').forEach(node => { node.draggable = false; });
  }

  const launchMancer = () => { void openMancer(root, c, () => render()); };
  const launchLevelUp = () => { void openLevelUp(root, c, () => render()); };

  function ancestryBanner(): HTMLElement {
    const choose = el('button', { class: 'primary', type: 'button' }, 'Choose retained ancestry feature');
    choose.addEventListener('click', () => {
      if (c.testingCharacter) void openTestingEditor(root, c, () => render());
      else void openTransformation(root, c, () => render());
    });
    return card('Only Skin Deep', null, 'Choose the single ancestry feature your Shapeshifter retains before using the sheet.', choose);
  }

  function startBanner(): HTMLElement {
    const go = el('button', { class: 'primary', type: 'button' }, 'Create Character');
    go.addEventListener('click', launchMancer);
    const importButton = el('button', { type: 'button', disabled: !opts.actorId || !opts.onImport || opts.readOnly?.() === true }, 'Import from Demiplane');
    importButton.addEventListener('click', () => {
      if (!opts.actorId || !opts.onImport || opts.readOnly?.()) return;
      openDemiplaneImport(opts.actorId, () => !opts.readOnly?.() && c.mancer?.done === false && !c.className, async (imported, portrait) => {
        try { return await opts.onImport!(imported, portrait); }
        finally { render(false); }
      });
    });
    return el(
      'div', { class: 'dh-start' },
      el('h2', {}, 'Create your character'),
      el('p', {}, 'This sheet is empty. The Character Mancer guides you step by step through class, heritage, traits, gear and more - it only takes a few minutes.'),
      el('div', { class: 'acts' }, go, el('span', { class: 'muted' }, 'or'), importButton),
    );
  }

  function header(): HTMLElement {
    const hidden = new Set<string>();
    const portrait = el('div', { class: 'portrait', title: canEdit() ? 'Edit character image' : 'Character image' });
    const artwork = opts.bus?.artwork ?? opts.artwork;
    if (artwork) portrait.append(el('img', { src: artwork, alt: '' }));
    else portrait.textContent = c.name.slice(0, 1).toUpperCase();
    const portraitError = el('span', { class: 'error portrait-error', role: 'alert' }, portraitErrorMessage);
    if (canEdit() && opts.actorId) {
      portrait.classList.add('editable-portrait');
      portrait.tabIndex = 0;
      portrait.setAttribute('role', 'button');
      portrait.setAttribute('aria-label', 'Edit character image');
      portrait.append(el('span', { class: 'portrait-edit-indicator' }, 'Edit image'));
      let editing = false;
      const edit = async () => {
        if (editing || !canEdit()) return;
        editing = true;
        portraitErrorMessage = '';
        try {
          const artwork = await editTokenArtwork(opts.actorId!, canEdit);
          if (artwork) {
            opts.artwork = artwork;
            if (opts.bus) opts.bus.artwork = artwork;
            render(false);
          }
        } catch (error) {
          portraitErrorMessage = `Could not update character image: ${(error as Error).message}`;
          render(false);
        }
        finally { editing = false; }
      };
      portrait.addEventListener('click', () => { void edit(); });
      portrait.addEventListener('keydown', event => {
        if ((isAnyKey(event, 'Enter', ' ')) && canEdit()) { event.preventDefault(); void edit(); }
      });
    }
    const sub = (label: string, ...bold: string[]) => el('div', { class: 'sub' }, label, ...bold.map((b) => el('b', {}, b)));
    const classText = (className?: string, subclass?: string) => [className?.trim(), subclass?.trim()].filter(Boolean).join(' - ');
    const primaryClass = classText(c.className, c.subclass);
    const ancestry = (c.ancestry ?? '').split(' / ').map(name => name.trim()).filter(Boolean).join('-');
    const transformation = c.transformation?.trim();
    const heritage = [c.community?.trim(), transformation, ancestry].filter(Boolean).join(' ');
    const death = el('button', { class: 'small', type: 'button', title: 'Choose a death move when all HP are marked' }, 'Death move...');
    death.disabled = !canMakeDeathMove(c);
    death.addEventListener('click', () => deathDialog());
    const scars = el('button', { class: 'small', type: 'button' }, `Scars (${c.scars ?? 0})`);
    scars.addEventListener('click', () => openScarsDialog(root, c, render));
    const restActions = el(
      'div', { class: 'header-actions' },
      ...([['Short rest', 'short', 'Short rest: refreshes short-rest abilities and ends effects lasting until a rest'], ['Long rest', 'long', 'Long rest: refreshes all rest abilities and ends effects lasting until a rest']] as const)
        .map(([label, kind, title]) => {
          const b = el('button', { class: 'small', type: 'button', title }, label);
          b.addEventListener('click', () => openRestDialog(root, c, kind, (summary, result) => { opts.onLog?.(summary, undefined, kind === 'short' ? reportedRestDice(result) : undefined); opts.onChange?.(); render(); },
            opts.onRest, {
              // Task Z2: the other characters' host-linked copies, and the action a rest choice casts before the rest (restConfig cast).
              ...opts.v2Actors && { actors: opts.v2Actors },
              ...opts.onV2Commit && { cast: async (sourceKey: string, ruleId: string) => {
                const source = sheetSources(c).sources.find(item => item.key === sourceKey);
                const name = source?.name ?? 'The spell';
                const message = await v2RunAction(c, v2Options, { sourceKey, ruleId, changed: name, rowLabel: name });
                if (message) throw new Error(message);
              } },
            }));
          return b;
        }),
      death,
    );
    const help = el('button', { class: 'small', type: 'button', disabled: !opts.supportsHelpAlly?.(),
      title: opts.supportsHelpAlly?.() ? 'Spend 1 Hope to help an ally make an action roll' : 'Update the host to use Help an Ally' }, 'Help an Ally');
    help.addEventListener('click', () => { void helpDialog().catch((e: Error) => opts.onLog?.(`Could not open Help an Ally: ${e.message}`)); });
    return el(
      'header', { class: 'ident' },
      el(
        'div', { class: 'ident-profile' },
        el(
          'div', { class: 'profile-top' },
          el('div', { class: 'portrait-wrap' }, portrait, portraitError),
          el(
            'div', { class: 'ident-main' },
            el('p', { class: 'name' }, canEdit() ? textEdit('Character name', c.name, value => {
              c.name = value;
              if ('Name' in c.description) c.description.Name = value;
            }, true) : c.name, pronounsDisplay = el('span', { class: 'muted', style: 'font-size:13px;font-weight:400' }, pronounsText(displayedPronouns())),
              ...(opts.readOnly?.() ? [el('span', { class: 'tag', style: 'margin-left:8px', role: 'status' }, 'Disabled - read-only')] : [])),
            ...(c.testingCharacter ? [tag('TESTING CHARACTER - unrestricted', 'hope')] : []),
            ...(primaryClass ? [sub('Class: ', primaryClass)] : []),
            ...multiclassesOf(c).flatMap((m) => {
              const domain = m.domain?.trim();
              const details = [classText(m.className, shortSubclass(m.subclass ?? '')), domain ? `Domain: ${domain}` : ''].filter(Boolean).join(' - ');
              return details ? [sub('Multiclass: ', details)] : [];
            }),
            sub('Domains: ', c.domains.join(' & ')),
            ...(heritage ? [sub('Heritage: ', heritage)] : []),
            ...(c.player ? [sub('Played by ', c.player)] : []),
            restActions,
            el('div', { class: 'header-actions' }, help),
            ...(c.pendingDeathRoll ? [el('p', { class: 'muted' }, 'Risk recovery pending — resolve the result in chat before rolling.')] : []),
            ...(c.deathNarrative ? [el('p', { class: 'muted' }, c.deathNarrative)] : []),
          ),
        ),
        ...(c.mancer?.done === false ? [] : [el('div', { class: 'header-vitals-row' }, vitals())]),
      ),
      el(
        'div', { class: 'ident-right' },
        el(
          'div', { class: 'lvl-row' },
          levelBox(c.level, 'Level'), levelBox(tierOf(c.level), 'Tier'),
          levelUpButton(),
        ),
        vital('Hope', el('div', {}, hopePips(), scars)),
        vital('Proficiency', proficiencyPips()),
        (() => {
          const host = el('div', { class: 'v2-header-resources', style: 'display:contents' });
          const errorMessage = inlineMessage('');
          errorMessage.hidden = true;
          const sources = sheetSources(c).sources;
          const featureAutomations = new Set<unknown>([...activeFeatures(c), ...c.heritage].map(f => f.automation));
          void Promise.all(sources.map(async source => {
            const ctx = { ...sheetContext(c, { sources, fear: { value: opts.gmFear?.() ?? 0, max: 12 } }), ...opts.actorId && { ownActor: opts.actorId } };
            return { source, resources: await resourceViews(ctx, source),
              counters: featureAutomations.has(source.automation) ? await effectCounterViews(ctx, source) : [] };
          })).then(rows => {
            // v1's placement: a card's or item's resources show on that card, class and other resources here.
            const resources = headerResources(rows).filter(entry => !hidden.has(entry.resource.id));
            const groups = new Map<string, typeof resources>();
            for (const entry of resources) if (entry.resource.group) {
              const key = `${entry.source.key}:${entry.resource.group}`;
              groups.set(key, [...groups.get(key) ?? [], entry]);
            }
            const grouped = new Set([...groups.values()].flat());
            // Set by hand like a v1 resource input, committed through the v2 commit path; read-only without one.
            const adjust = (sourceKey: string) => opts.onV2Commit && !opts.readOnly?.() ? async (resource: { id: string }, value: number) => {
              await v2AdjustResource(c, v2Options, sourceKey, resource.id, value);
              render(false);
            } : undefined;
            host.replaceChildren(
              ...resources.filter(entry => !grouped.has(entry)).map(entry => vital(entry.resource.label, resourceField(entry.resource, adjust(entry.source.key)))),
              // v1's circular group widget (resourceGroupControls), in the same vital box.
              ...[...groups.values()].map(entries => vital(entries[0].resource.group!,
                resourceGroupField(entries.map(entry => entry.resource), adjust(entries[0].source.key)), 'resource-group-vital')),
              ...rows.flatMap(row => row.counters.filter(counter => !counter.cardOnly))
                .map(counter => vital(counter.label, el('output', { ariaLabel: counter.label }, counter.text))),
            );
            host.hidden = host.childElementCount === 0;
          }).catch((error: Error) => {
            errorMessage.textContent = `Automation v2 resources are unavailable: ${error.message}`;
            errorMessage.hidden = false;
            host.replaceChildren(errorMessage);
            host.hidden = false;
          });
          return host;
        })(),
        // Task Z3: a v2 source's dice pools (presentation.dicePools), in the same vital box.
        ...activeFeatures(c).flatMap(f => v2DicePoolBoxes(f.automation).map(pool => vital(pool.label, pool.box))),
      ),
    );
  }

  /**
   * Task Z3: the boxes of a v2 source's dice pools, laid out like v1's (dicePoolControls): each die shows its face and the die
   * effect's own sheet actions as its buttons (`texts.button`, titled by the description), committed like any v2 action.
   */
  function v2DicePoolBoxes(automation: unknown): { label: string; box: HTMLElement }[] {
    if (!hasDicePools(automation)) return [];
    const pools = (automation as Automation & { presentation: { dicePools: { label: string }[] } }).presentation.dicePools;
    // The dice are drawn at once from the sheet (their controls disabled until their blockers are read), so a re-render never shows
    // an empty box; the blockers then fill only a box that is still the current one (a later render replaced any other).
    const layout = dicePoolLayout(c, automation);
    const boxes = pools.map((pool, i) => el('div', { class: 'dh-dice-pool', ariaLabel: pool.label }, ...v2PoolDice(layout[i])));
    const effects = c.effects;
    const current = (box: HTMLElement) => box.isConnected && c.effects === effects;
    void dicePoolViews(c, automation, opts.gmFear?.() ?? 0)
      .then(views => views.forEach((view, i) => { if (boxes[i] && current(boxes[i])) boxes[i].replaceChildren(...v2PoolDice(view)); }))
      .catch((error: Error) => boxes.forEach(box => { if (current(box)) box.replaceChildren(inlineMessage(`Automation v2 dice are unavailable: ${error.message}`)); }));
    return boxes.map((box, i) => ({ label: pools[i].label, box }));
  }

  function v2PoolDice(view: PoolView): HTMLElement[] {
    if (!view.dice.length) return [el('span', { class: 'muted' }, 'No dice rolled')];
    return view.dice.map(die => el('span', { class: 'dh-pool-die' }, el('strong', {}, String(die.face)), ...die.actions.map(action => {
      const button = el('button', { type: 'button', class: `dh-die-action dh-die-${action.rule.id}`, title: action.title, ariaLabel: action.label }, action.text);
      button.disabled = !!action.pending || !!action.blocker || v2Options.readOnly?.() === true;
      button.addEventListener('click', async () => {
        if (button.disabled) return;
        button.disabled = true;
        try {
          const message = await v2RunAction(c, v2Options, { sourceKey: die.sourceKey, ruleId: action.rule.id, changed: action.label, rowLabel: view.label });
          if (message) opts.onLog?.(`${view.label}: ${message}`);
        } catch (error) {
          opts.onLog?.(`Could not use ${action.label}: ${(error as Error).message}`);
        }
        render(false);
      });
      return button;
    })));
  }

  function levelUpButton(): HTMLElement {
    if (c.testingCharacter) {
      const edit = el('button', { class: 'primary small', type: 'button' }, 'Edit testing build');
      edit.addEventListener('click', () => { void openTestingEditor(root, c, () => render()); });
      return edit;
    }
    const max = c.level >= MAX_LEVEL;
    const unfinished = c.mancer?.done === false;
    const b = el('button', { class: 'primary small', type: 'button', title: unfinished ? 'Complete character creation before leveling up' : max ? 'Maximum level reached' : `Level up to ${c.level + 1}` }, 'Level up');
    b.disabled = unfinished || max;
    b.addEventListener('click', launchLevelUp);
    return b;
  }

  const levelBox = (v: number, l: string) => el('div', { class: 'level-box' }, el('div', { class: 'v' }, String(v)), el('div', { class: 'l' }, l));
  const vital = (label: string, body: HTMLElement, cls = '') => el('div', { class: `vital ${cls}`.trim() }, el('div', { class: 'lbl' }, label), body);

  function hopePips(compact = false): HTMLElement {
    const track = pips(c.hope, 'hope', 'var(--hope)', true, render, c.scars, 0, 0, undefined, !compact || opts.readOnly?.() !== true, compact);
    // Task J2: the Hope slots trained companion options give (v1 Light in the Dark: the last slot).
    let index = c.hope.slots;
    for (const option of companionHopeTraining(c)) for (let n = 0; n < option.slots; n++) {
      const slot = track.children[--index] as HTMLElement | undefined;
      if (slot) {
        slot.classList.add('companion-hope');
        slot.textContent = '\u2726';
        slot.title = `${option.name} - ${c.companion!.name}${slot.classList.contains('scarred') ? ' (crossed out by a scar)' : ''}`;
        slot.setAttribute('aria-label', slot.title);
      }
    }
    return track;
  }

  function proficiencyPips(): HTMLElement {
    const draft = { ...c.proficiency };
    return pips(draft, 'prof', 'var(--accent)', true, () => {
      if (!canEdit()) return;
      setManualStat(c, 'proficiency', draft.on);
      render();
    }, 0, 0, 0, undefined, canEdit());
  }

  function tabs(): HTMLElement {
    const nav = el('nav', { class: 'tabs' });
    nav.setAttribute('role', 'tablist');
    for (const [id, label] of PAGES) {
      if (id === 'companion' && !companionRules(c)) continue;
      // The transformation page is named by its form's label (task J1; "Beastform" for v1).
      if (id === 'beastform' && !c.effects.some(isTransformationEffect)) continue;
      const poolKeys = dicePoolEffectKeys(c);
      const effectCount = c.effects.filter(e => !isPoolDie(e, poolKeys)).length;
      const count = id === 'effects' && effectCount ? ` (${effectCount})` : '';
      const b = el('button', { class: 'tab', type: 'button' }, (id === 'beastform' ? transformationLabel(c)! : label) + count);
      b.setAttribute('role', 'tab');
      b.setAttribute('aria-selected', String(id === page));
      b.addEventListener('click', () => { page = id; render(false); });
      nav.append(b);
    }
    return nav;
  }

  function traits(): HTMLElement {
    const traits = el('div', { class: 'traits', title: 'Click a trait to roll it. Circular marks are updated automatically by level-ups (marked traits cannot be raised again this tier).' });
    for (const name of TRAIT_ORDER) {
      const t = c.traits.find((x) => x.name === name)!;
      const mark = el('span', {
        class: `trait-mark${t.marked ? ' marked' : ''}`,
        role: 'img',
        title: 'Updated automatically by level-ups; marked traits cannot be raised again this tier.',
      });
      mark.setAttribute('aria-label', `${name}: ${t.marked ? 'marked' : 'unmarked'}`);
      mark.addEventListener('click', (e) => e.stopPropagation());
      const th2 = el('div', { class: 'th' }, el('span', { class: 'nm' }, name));
      if (t.spellcast) th2.append(el('span', { class: 'spell', title: 'Subclass Spellcast trait' }, '\u2726'));
      const total = traitTotal(c, name);
      const md = canEdit() ? numberEdit(`${name} base modifier`, t.mod, value => { setManualStat(c, `trait.${name}`, value); }, 99)
        : el('span', { class: 'md', title: total !== t.mod ? `Base ${signed(t.mod)}, modified by equipment and effects` : '' }, signed(total));
      md.classList.add('md');
      if (!canEdit() && total !== t.mod) md.style.color = total > t.mod ? 'var(--hope, #4a9)' : 'var(--hp, #c55)';
      const tile = el('div', { class: 'trait' }, mark, th2, md, el('span', { class: 'vb' }, TRAIT_ACTIONS[name]));
      tile.addEventListener('click', () => rollDuality(name, name, [`trait:${name}`]));
      traits.append(tile);
    }
    return traits;
  }

  function miniStrip(): HTMLElement {
    return withDerivedValues(c, buildMiniStrip);
  }

  function buildMiniStrip(): HTMLElement {
    const interactive = opts.readOnly?.() !== true;
    const resources = el('div', { class: 'mini-resources', role: 'group', ariaLabel: 'Character resources' },
      vital('HP', pips(c.hp, 'hp', 'var(--hp)', false, render, 0, c.permanentHp, hpHealingFloor(c) - (c.permanentHp ?? 0), undefined, interactive, true)),
      vital('Stress', pips(c.stress, 'stress', 'var(--stress)', false, render, 0, 0, 0, undefined, interactive, true)),
      vital('Armor', pips(c.armorTrack, 'armor', 'var(--armor)', false, render, 0, 0, 0, undefined, interactive, true)),
      vital('Hope', hopePips(true)));
    const strip = el('div', { class: 'mini-strip' });
    const evasion = el('div', { class: 'mini-evasion', title: 'Evasion' },
      el('span', { class: 'nm' }, 'Evasion'), el('span', { class: 'md' }, String(derivedStats(c).evasion)));
    const group = el('div', { class: 'mini-traits', role: 'group', ariaLabel: 'Traits' });
    for (const name of TRAIT_ORDER) {
      const base = c.traits.find((x) => x.name === name)!.mod;
      const total = traitTotal(c, name);
      const md = el('span', { class: 'md' }, signed(total));
      if (total !== base) md.style.color = total > base ? 'var(--hope, #4a9)' : 'var(--hp, #c55)';
      const tile = el('button', { type: 'button', class: 'mini-trait', title: `Roll ${name}`, disabled: opts.readOnly?.() === true }, el('span', { class: 'nm' }, name), md);
      tile.addEventListener('click', () => rollDuality(name, name, [`trait:${name}`]));
      group.append(tile);
    }
    const damage = iconButton('shield', 'Take damage: calculate HP to mark and mitigation', () => openDamage(document.body));
    damage.classList.add('mini-damage');
    damage.disabled = opts.readOnly?.() === true;
    strip.append(evasion, damage, el('span', { class: 'mini-sep', ariaHidden: 'true' }), group);
    return el('div', { class: 'mini-summary dh' }, resources, strip);
  }

  function experiences(): HTMLElement {
    const add = iconButton('add', 'Add Experience', () => {
      if (!canEdit()) return;
      c.experiences.push({ name: 'New Experience', mod: 2 });
      render();
    });
    return card('Experiences', canEdit() ? add : null, el('div', { class: 'list' }, ...c.experiences.map((x, i) => {
      if (!canEdit()) return el('div', { class: 'row exp' }, el('span', { class: 'grow' }, x.name), el('span', { class: 'mod' }, signed(x.mod)));
      const remove = iconButton('delete', `Delete Experience ${i + 1}`, () => {
        if (!canEdit()) return;
        c.experiences.splice(c.experiences.indexOf(x), 1);
        render();
      });
      return el('div', { class: 'row exp' }, textEdit(`Experience ${i + 1} name`, x.name, value => { x.name = value; }),
        numberEdit(`Experience ${i + 1} bonus`, x.mod, value => { x.mod = value; }), remove);
    })));
  }

  function vitals(): HTMLElement {
    const th = derivedStats(c);
    const thr = (n: string, t: string) => el('div', { class: 'thr' }, el('div', { class: 'n' }, n), el('div', { class: 't' }, t));
    const sep = () => el('span', { class: 'thr-sep' }, '|');
    const srcs = statBreakdown(c);
    const withSources = (v: HTMLElement, rows: StatSource[], total: number | string, note = '') => {
      v.classList.add('has-src');
      v.tabIndex = 0;
      const row = (r: StatSource) => r.problem
        ? el('div', { class: 'sr problem', title: r.problem }, el('span', {}, `${r.label}: ${r.problem}`), el('b', {}, '⚠'))
        : el('div', { class: 'sr' }, el('span', {}, r.label), el('b', {}, signed(r.value)));
      const tooltip = el('div', { class: 'stat-tooltip', role: 'tooltip' }, ...rows.map(row), el('div', { class: 'sr tot' }, el('span', {}, note || 'Total'), el('b', {}, String(total))));
      if (rows.some(r => r.problem)) v.classList.add('src-problem');
      tooltip.id = `stat-source-${Math.random().toString(36).slice(2)}`;
      v.setAttribute('aria-describedby', tooltip.id);
      const show = () => {
        hideSourceTooltip();
        root.append(tooltip);
        sourceTooltip = tooltip;
        const bounds = root.getBoundingClientRect();
        const anchor = v.getBoundingClientRect();
        const left = anchor.left - bounds.left;
        const below = anchor.bottom - bounds.top + 4;
        const above = anchor.top - bounds.top - tooltip.offsetHeight - 4;
        tooltip.style.left = `${Math.max(0, Math.min(left, root.clientWidth - tooltip.offsetWidth))}px`;
        tooltip.style.top = `${Math.max(0, Math.min(below + tooltip.offsetHeight <= root.clientHeight ? below : above, root.clientHeight - tooltip.offsetHeight))}px`;
      };
      v.addEventListener('mouseenter', show);
      v.addEventListener('focus', show);
      v.addEventListener('mouseleave', hideSourceTooltip);
      v.addEventListener('blur', hideSourceTooltip);
      return v;
    };
    const thresholds = vital('Thresholds', el('div', { class: 'thresholds' }, thr(`< ${th.major}`, 'Minor'), sep(), thr(String(th.major), 'Major'), sep(), thr(String(th.severe), 'Severe')), 'v-th');
    const damageButton = iconButton('shield', 'Take damage: calculate HP to mark and mitigation', () => openDamage());
    damageButton.classList.add('dh-dmg-btn');
    damageButton.addEventListener('click', (e) => e.stopPropagation());
    thresholds.querySelector('.lbl')?.append(damageButton);
    return el(
      'section', { class: 'vitals' },
      el(
        'div', { class: 'v-left' },
        withSources(vital('Evasion', canEdit() ? numberEdit('Evasion base value', c.evasion, value => { setManualStat(c, 'evasion', value); })
          : el('div', { class: 'big' }, String(th.evasion)), 'v-e'), srcs.evasion, th.evasion),
        withSources(vital('Armor', pips(c.armorTrack, 'armor', 'var(--armor)', false, refreshActions, 0, 0, 0, slotEditor('armor')), 'v-a'), srcs.armor, th.armorSlots, 'Armor slots'),
        withSources(thresholds,
          [...srcs.major.map((r) => ({ ...r, label: `${r.label} (major)` })), ...srcs.severe.map((r) => ({ ...r, label: `${r.label} (severe)` }))], `${th.major} / ${th.severe}`, 'Total (major / severe)'),
        vital('HP', pips(c.hp, 'hp', 'var(--hp)', false, render, 0, c.permanentHp, hpHealingFloor(c) - (c.permanentHp ?? 0), slotEditor('hp')), 'v-hp'),
        vital('Stress', pips(c.stress, 'stress', 'var(--stress)', false, render, 0, 0, 0, slotEditor('stress')), 'v-st'),
      ),
    );
  }

  function pages(): HTMLElement {
    const wrap = el('div', { class: 'pages' });
    // Dragover fires continuously while dragging, so scroll when the pointer is near the top or bottom edge.
    wrap.addEventListener('dragover', (e) => {
      const r = wrap.getBoundingClientRect();
      const zone = Math.min(70, r.height / 4);
      if (e.clientY < r.top + zone) wrap.scrollTop -= Math.ceil((r.top + zone - e.clientY) / 4);
      else if (e.clientY > r.bottom - zone) wrap.scrollTop += Math.ceil((e.clientY - (r.bottom - zone)) / 4);
    });
    if (page === 'beastform' && !c.effects.some(isTransformationEffect)) page = 'char';
    if (page === 'companion' && !companionRules(c)) page = 'char';
    wrap.append(page === 'char' ? charPage() : page === 'companion' ? companionPage() : page === 'beastform' ? beastformPage() : page === 'effects' ? effectsPage() : page === 'equip' ? equipPage() : page === 'loot' ? lootPage() : page === 'cards' ? cardsPage() : bgPage());
    return wrap;
  }

  function companionPage(): HTMLElement {
    const pet = c.companion;
    if (!pet) {
      const create = el('button', { type: 'button', class: 'primary' },sharedText('companion.page.create'));
      create.addEventListener('click', () => { void openCompanionMancer(root, c, render); });
      return el('div', { class: 'dh-start' }, create);
    }
    const w = companionWeapon(c)!;
    const available = companionAvailable(c);
    const edit = (label: string, value: string, set: (value: string) => void) => {
      const input = el('input', { value, ariaLabel: label, required: true });
      input.addEventListener('change', () => {
        if (!input.value.trim()) { input.value = value; opts.onLog?.(sharedText('companion.page.emptyField', { label })); return; }
        set(input.value.trim()); render();
      });
      return el('label', { class: 'field' }, label, input);
    };
    const command = el('button', { type: 'button', class: 'small primary', disabled: !available }, sharedText('companion.page.command'));
    command.addEventListener('click', () => rollDuality(sharedText('companion.page.commandRoll', { companion: pet.name }), w.trait, ['companion', 'spellcast', `trait:${w.trait}`]));
    const takeDamage = el('button', { type: 'button', class: 'small', disabled: !available }, sharedText('companion.page.takeDamage'));
    takeDamage.addEventListener('click', () => openCompanionDamage());
    const stress = pips(pet.stress, sharedText('companion.page.stressPips'), 'var(--stress)', false, render);
    if (!available) stress.querySelectorAll<HTMLButtonElement>('button').forEach(b => { b.disabled = true; });
    const learned = companionFeatures(c).map(f => {
      const feature = featureCard(f);
      const count = pet.training.filter(t => companionRules(c)!.options.find(o => o.id === t.id)?.name === f.name).length;
      if (count > 1) feature.querySelector('.ft')?.append(tag(sharedText('companion.page.trainingCount', { count })));
      const actions = actionRow(`feat:${f.name}`, f.automation, f.name);
      if (actions) feature.append(actions);
      return feature;
    });
    return el('div', { class: 'cols companion-page' },
      el('div', {},
        card(sharedText('companion.page.card.companion'), null, el('div', { class: 'fields' },
          edit(sharedText('companion.page.field.name'), pet.name, value => { pet.name = value; }),
          edit(sharedText('companion.page.field.animal'), pet.animal, value => { pet.animal = value; })),
          el('div', { class: 'row' }, vital(sharedText('companion.page.field.evasion'), el('div', { class: 'big' }, String(pet.evasion))),
            vital(sharedText('companion.page.field.stress'), stress)),
          el('p', { class: available ? 'muted' : 'error' }, sharedText(available ? 'companion.page.available' : 'companion.page.unavailable')),
          el('div', { class: 'actions' }, command, takeDamage)),
        card(sharedText('companion.page.card.attack'), null, weaponSlot(w),
          edit(sharedText('companion.page.field.attack'), pet.attack, value => { pet.attack = value; })),
        card(sharedText('companion.page.card.experiences'), null, ...pet.experienceStats.map((experience, i) =>
          el('div', { class: 'row exp' }, edit(sharedText('companion.page.field.experience', { number: i + 1 }), experience.name, value => { experience.name = value; }),
            el('span', { class: 'mod' }, signed(experience.mod)))))),
      el('div', {}, card(sharedText('companion.page.card.training'), null, ...(learned.length ? learned : [el('p', { class: 'muted' }, sharedText('companion.page.noTraining'))])),
        card(sharedText('companion.page.card.together'), null, rich(sharedText('companion.page.together')))));
  }

  function openCompanionDamage(): void {
    const dialog = el('dialog', { class: 'dh dh-rolldlg', ariaLabel: sharedText('companion.damageDialog.ariaLabel') });
    const amount = el('input', { type: 'number', min: '1', step: '1', value: '1', ariaLabel: sharedText('damageDialog.amountLabel') });
    const type = el('select', { ariaLabel: sharedText('companion.damageDialog.typeLabel') },
      el('option', { value: 'physical' }, sharedText('damageDialog.type.physical')), el('option', { value: 'magic' }, sharedText('damageDialog.type.magic')));
    const armoredName = armoredTraining(c);
    const armored = el('input', { type: 'checkbox', disabled: !armoredName || c.armorTrack.on >= c.armorTrack.slots });
    const error = el('div', { class: 'error', role: 'alert' });
    const apply = el('button', { type: 'button', class: 'primary' }, sharedText('dialog.apply'));
    const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
    cancel.addEventListener('click', () => dialog.close());
    apply.addEventListener('click', () => {
      if (!Number.isInteger(amount.valueAsNumber) || amount.valueAsNumber < 1) { error.textContent = sharedText('companion.damageDialog.invalidAmount'); return; }
      if (!companionAvailable(c)) { error.textContent = sharedText('companion.unavailable'); return; }
      try {
        const summary = markCompanionDamage(c, armored.checked);
        opts.onLog?.(summary);
        dialog.close(); render();
      }
      catch (e) { error.textContent = (e as Error).message; }
    });
    dialog.addEventListener('close', () => dialog.remove(), { once: true });
    dialog.append(el('h4', {}, sharedText('companion.damageDialog.title')),
      el('label', {}, sharedText('damageDialog.amountLabel'), amount), type,
      // Task TX3c: named by the companion declaration's armored option (trained or not), not by code.
      el('label', { class: 'dh-roll-option' }, armored, el('span', {}, sharedText('companion.damageDialog.armored', { option: armoredOptionName(c) }))),
      error, el('div', { class: 'acts' }, cancel, apply));
    document.body.append(dialog);
    dialog.showModal();
  }

  function effectsPage(): HTMLElement {
    const effectKindText = (e: ActiveEffect) => sharedText(e.kind === 'buff' ? 'effects.kind.buff' : 'effects.kind.debuff');
    const untilText = (e: ActiveEffect) => sharedText(isVitalityEffect(e) ? 'effects.until.permanent'
      : e.dmManaged && (!e.until || e.until === 'manual') ? 'effects.until.dm' : `effects.until.${e.until ?? 'manual'}`);
    const poolKeys = dicePoolEffectKeys(c);
    const rows = c.effects.filter(e => !isPoolDie(e, poolKeys)).map((e) => {
      const dismiss = el('button', { class: 'small', type: 'button' }, sharedText('effects.remove'));
      const manual = isManualOverride(e);
      // A v1 Vitality effect and (task I5) any v2 permanent effect are removed only in edit mode, which reverses their grants.
      const vitality = isVitalityEffect(e) || isPermanentEffect(e);
      const weaponBuff = e.id === GENERATED_WEAPON_EFFECT;
      const partyGrant = !!e.partyGrantFrom || !!e.earthAuraGrant;
      dismiss.disabled = !!e.dmManaged || !!e.lockedHp || partyGrant || weaponBuff || (manual || vitality) && !canEdit();
      if (e.dmManaged) dismiss.title = sharedText('effects.dismiss.dm');
      if (weaponBuff) dismiss.title = sharedText('effects.dismiss.weaponBuff', { weapon: e.source ?? sharedText('effects.dismiss.generatedWeapon') });
      if (manual && !canEdit()) dismiss.title = sharedText('effects.dismiss.manual');
      if (vitality && !canEdit()) dismiss.title = sharedText('effects.dismiss.vitality', { effect: e.name });
      // Task TX3c: a party grant's copy says why by its grant's `dismiss` text.
      if (e.partyGrantDismiss) dismiss.title = e.partyGrantDismiss;
      if (e.lockedHp) dismiss.title = sharedText('effects.dismiss.lockedHp');
      dismiss.addEventListener('click', () => {
        if (e.dmManaged || weaponBuff || (manual || vitality) && !canEdit()) return;
        if (isPermanentEffect(e)) removePermanentEffect(c, e, canEdit());
        else if (vitality) removeVitality(c, e, canEdit());
        else if (manual) removeManualOverride(c, e);
        else c.effects.splice(c.effects.indexOf(e), 1);
        render();
      });
      const mods = [...generatedWeaponEffectModifiers(c, e).map(m => `${m.stat.replace('trait.', '')} ${signed(m.value)}`), ...dmEffectModifierTags(e)];
      const dmUses = dmEffectUses(c, e);
      return el(
        'div', { class: `feat${e.kind === 'buff' ? ' hope' : ''}`, style: e.kind === 'debuff' ? 'border-left:3px solid var(--hp, #c55)' : '' },
        el('div', { class: 'src' }, e.source
          ? sharedText('effects.lineFrom', { kind: effectKindText(e), until: untilText(e), source: manual ? sharedText('effects.fromEditMode') : e.source })
          : sharedText('effects.line', { kind: effectKindText(e), until: untilText(e) })),
        el('div', { class: 'ft' }, e.name, el('span', { style: 'float:right' }, dismiss)),
        rich(e.text),
        ...(dmUses
          ? [el('div', { class: 'badges' }, tag(sharedText('effects.dmUses', { remaining: dmUses.remaining, max: dmUses.max })),
            ...(dmUses.expires ? [tag(dmUses.expires)] : []))] : []),
        ...(mods.length ? [el('div', { class: 'badges' }, ...mods.map((m) => tag(m)))] : []),
        ...(isTransformationEffect(e) || !actorAutomationAvailable(e.sourceActorId) ? [] : effectFeatures(e)).map(f => {
          const node = featureCard(f);
          const actions = actionRow(`feat:${f.name}`, f.automation, f.name);
          if (actions) node.append(actions);
          return node;
        }),
        // A v2 effect carries its actions in its own automation. Task M2: a stored v1 effect's own `actions` no longer run.
        ...(automationKind((e as { automation?: Automation }).automation) === 'v2' && actorAutomationAvailable(e.sourceActorId)
          ? [actionRow(`effect:${e.id}`, (e as { automation?: Automation }).automation, e.name)].flatMap(row => row ? [row] : []) : []),
        // Task M5: any stored v1 effect automation (actions, modifiers, roll options, ...) shows the notice, since none of it runs.
        ...(storedV1EffectAutomation(e) ? [el('div', { class: 'error' }, `${e.name}: ${UNCONVERTED_AUTOMATION}`)] : []),
      );
    });
    const name = el('input', { placeholder: sharedText('effects.add.namePlaceholder') });
    const kind = el('select', {}, el('option', { value: 'debuff' }, sharedText('effects.kind.debuff')), el('option', { value: 'buff' }, sharedText('effects.kind.buff')));
    const text = el('input', { placeholder: sharedText('effects.add.textPlaceholder') });
    const add = el('button', { class: 'small', type: 'button' }, sharedText('effects.add.button'));
    add.addEventListener('click', () => {
      if (!name.value.trim()) return;
      // A plain v2 effect instance (task M2): no automation, kept until it is dismissed.
      const effectName = name.value.trim();
      c.effects = c.effects.filter(effect => effect.dmManaged || effect.name !== effectName);
      c.effects.push({ id: `e${randomId()}`, key: effectName, name: effectName, kind: kind.value as 'buff' | 'debuff', stacking: 'replaceKey',
        text: text.value.trim(), until: 'manual', source: 'Manual' } as unknown as ActiveEffect);
      render();
    });
    return el(
      'div', {},
      card(sharedText('effects.title'), el('span', { class: 'muted' }, sharedText('effects.subtitle')), ...(rows.length ? rows : [el('span', { class: 'muted' }, sharedText('effects.empty'))])),
      card(sharedText('effects.add.title'), null, el('div', { class: 'row', style: 'gap:6px;flex-wrap:wrap' }, name, kind, text, add)),
    );
  }

  function card(title: string, right: Node | null, ...body: Array<Node | string>): HTMLElement {
    const h = el('h3', {}, title);
    if (right) h.append(el('span', { class: 'right' }, right));
    return el('div', { class: 'card' }, h, ...body);
  }

  let featureView: DomainCardView = 'card';
  let featureQuery = '';
  const expandedFeatures = new Set<string>();
  let featurePage: HTMLElement | undefined;

  function charPage(): HTMLElement {
    featurePage = el('div', {}, featurePanel());
    return featurePage;
  }

  function characterFeatureCard(f: Feature, children: Feature[] = [], quick = false): HTMLElement {
    const use = f.hope && !offersActions(f.automation) ? () => {
      if (c.hope.on < (f.cost ?? 0)) return;
      c.hope.on -= f.cost ?? 0;
      render();
    } : undefined;
    const useButton = quick && use ? el('button', { type: 'button', class: 'small', disabled: c.hope.on < (f.cost ?? 0) }, actionButtonText(hopeUseText(f), { actor: c.name, source: f.name }, `${f.cost ?? 0} Hope`)) : undefined;
    if (useButton && use) useButton.addEventListener('click', use);
    const node = quick ? quickEntry('feature', f, f.source, [rich(f.text)], useButton ? [useButton] : []) : featureCard(f, use);
    const actions = actionRow(`feat:${f.name}`, f.automation, f.name);
    if (actions) node.append(actions);
    if (quick && automationKind(f.automation) === 'v2' && (f.automation as { presentation?: { resourceLayout?: string } }).presentation?.resourceLayout === 'card') {
      const resources = v2SourceRow(c, v2Options, { automation: f.automation, label: f.name, part: 'resources', onAdjusted: () => render(false) });
      if (resources) node.append(resources.element);
    }
    if (quick) node.append(...v2DicePoolBoxes(f.automation).map(pool => pool.box));
    for (const child of children) {
      if (quick) {
        node.append(characterFeatureCard(child, [], true));
        continue;
      }
      const section = el('div', { class: 'feature-section' },
        el('div', { class: 'src' }, el('span', { class: 'feature-section-name' }, child.name)),
        rich(child.text));
      const childActions = actionRow(`feat:${child.name}`, child.automation, child.name);
      if (childActions) section.append(childActions);
      node.append(share(section, { category: 'feature', item: child }));
    }
    return quick ? node : share(node, { category: 'feature', item: f });
  }

  function featurePanel(): HTMLElement {
    const tf = el('button', { class: 'small', type: 'button', title: 'A character can have one transformation; it counts as heritage' }, c.transformation ? `Transformation: ${c.transformation} (change)` : 'Add a transformation');
    tf.addEventListener('click', () => {
      if (!canEdit()) return;
      if (c.testingCharacter) void openTestingEditor(root, c, () => render());
      else void openTransformation(root, c, () => render());
    });
    const nodes = characterFeatureGroups(c.features, c.heritage).map(({ feature, children }) => {
      const full = characterFeatureCard(feature, children);
      if (featureView === 'card') return { feature, children, node: full };
      const key = favoriteKey('feature', feature);
      const details = el('details', { class: 'domain-list-row feature-list-row', open: expandedFeatures.has(key) });
      const chat = el('span', { class: 'list-chat' }, favoriteButton('feature', feature));
      if (opts.onShare) {
        const button = iconButton('chat', `Post ${feature.name} to chat`, () => opts.onShare!({ category: 'feature', item: feature }));
        button.classList.add('share-icon');
        chat.append(button);
      }
      const summary = el('summary', { class: 'domain-list-summary feature-list-summary', title: `Expand or collapse ${feature.name}` },
        el('span', { class: 'list-name' }, feature.name),
        el('span', { class: 'list-domain' }, feature.source), chat);
      summary.addEventListener('click', event => {
        if ((event.target as Element).closest('button')) event.preventDefault();
      });
      details.addEventListener('toggle', () => {
        if (details.open) expandedFeatures.add(key);
        else expandedFeatures.delete(key);
      });
      details.append(summary, full);
      return { feature, children, node: details };
    });
    const search = el('input', { class: 'feature-search', type: 'search', placeholder: 'Search name, source, text', value: featureQuery, ariaLabel: 'Search features' });
    search.style.width = '190px';
    const grid = el('div', { class: `cards feature-cards${featureView === 'list' ? ' cards-list' : ''}` }, ...nodes.map(n => n.node));
    const none = el('p', { class: 'muted' }, 'No features match the search.');
    const apply = () => {
      featureQuery = search.value;
      let shown = 0;
      for (const { feature, children, node } of nodes) {
        node.hidden = !textMatches([feature, ...children].map(f => `${f.name} ${f.source} ${f.text}`).join(' '), featureQuery);
        if (!node.hidden) shown++;
      }
      none.hidden = shown > 0 || !featureQuery.trim();
      layoutCards();
    };
    search.addEventListener('input', apply);
    apply();
    const viewSwitch = cardViewSwitch(featureView, false, 'Feature view', view => {
      featureView = view;
      cardLayoutObserver.disconnect();
      featurePage?.replaceChildren(featurePanel());
      if (opts.readOnly?.()) applyReadOnlyControls();
      root.querySelectorAll<HTMLElement>('.cards, .cards > .feat').forEach(node => cardLayoutObserver.observe(node));
      layoutCards();
    });
    return el('div', { class: 'card' },
      el('h3', { class: 'card-zone-header' }, 'Features', el('span', { class: 'right' }, search, ...(canEdit() ? [tf] : []), viewSwitch)), grid, none);
  }

  function beastformPage(): HTMLElement {
    const form = c.effects.find(isTransformationEffect)!;
    const drop = el('button', { type: 'button', class: 'small' }, `Drop ${transformationLabel(c)!}`);
    drop.addEventListener('click', () => { c.effects = c.effects.filter(e => e !== form); render(); });
    // A v2 form's features are nested sources of the effect (task J1); a v1 form's are keyed by name.
    const rows = effectFeatures(form).map((f, i) => {
      const node = featureCard(f);
      const actions = actionRow(automationKind(f.automation) === 'v2' ? `effect:${form.id}/feature:${i}` : `feat:${f.name}`, f.automation, f.name);
      if (actions) node.append(actions);
      // Posted as the sheet stores it (the host finds an effect's features on the sheet), without the displayed source.
      return share(node, { category: 'feature', item: form.features![i] });
    });
    return card(form.name, drop, ...(form.weapon ? [weaponSlot(form.weapon)] : []), ...rows);
  }

  function weaponSlot(w: Weapon, quick = false): HTMLElement {
    const companion = w.generated === 'companion';
    const attackButton = (weapon: Weapon) => {
      const mod = traitTotal(c, weapon.trait);
      const attack = el('button', { class: 'primary small', type: 'button' }, `Attack ${signed(mod)}`);
      const blocked = weaponAttackBlocker(c, weapon);
      attack.disabled = companion && !companionAvailable(c) || !!blocked;
      if (blocked) attack.title = blocked;
      attack.addEventListener('click', () => rollDuality(`Attack - ${weapon.name}${weapon.profile ? ` (${weapon.profile}, ${weapon.trait})` : ` (${weapon.trait})`}`, weapon.trait, [...(companion ? ['companion', 'spellcast'] : []), 'attack', `trait:${weapon.trait}`], weapon));
      return attack;
    };
    const attack = attackButton(w);
    const dmg = el('button', { class: 'small', type: 'button' }, 'Damage');
    dmg.disabled = companion && !companionAvailable(c);
    dmg.addEventListener('click', () => openWeaponDamage(w));
    const profiles = weaponProfiles(w).map(profile => {
      const alternate = weaponWithProfile(w, profile.label);
      const damage = el('button', { class: 'small', type: 'button' }, 'Damage');
      damage.addEventListener('click', () => openWeaponDamage(alternate));
      return el('div', { class: 'weapon-profile' },
        el('span', { class: 'muted' }, `${profile.label}: ${alternate.trait}, ${alternate.range}, ${alternate.damage}${alternate.damageType === 'magic' ? ' magic' : ' phy'}`),
        el('div', { class: 'inventory-controls' }, attackButton(alternate), damage));
    });
    const unequip = el('button', { class: 'small', type: 'button' }, 'Unequip');
    unequip.hidden = !!w.generated;
    unequip.addEventListener('click', () => { c.activeWeapons.splice(c.activeWeapons.indexOf(w), 1); c.carriedWeapons.push(w); render(); });
    const actions = actionRow(`weapon:${w.name}`, w.automation, w.feature?.name ?? w.name);
    // The host's Unloaded effect of a reloading weapon (a v2 instance, task M2): its Reload action sits beside the attack.
    const unloaded = c.effects.find(e => e.unloadedWeapon === w.name && actorAutomationAvailable(e.sourceActorId));
    const reload = unloaded ? actionRow(`effect:${unloaded.id}`, (unloaded as { automation?: Automation }).automation, unloaded.name) : null;
    // A source-granted weapon's trait choice (task F4): the v1 sheet field, or the granting v2 source's declared state.
    const choice = isSourceWeapon(w) ? generatedWeaponTraitChoice(c) : undefined;
    const traitChoice = choice ? el('select', { ariaLabel: `${w.name} trait` }, ...TRAIT_ORDER.map(name => el('option', { value: name }, name))) : undefined;
    if (traitChoice && choice) {
      traitChoice.value = w.trait;
      traitChoice.disabled = opts.readOnly?.() === true;
      traitChoice.addEventListener('change', () => {
        traitChoice.disabled = true;
        void v2SetState(c, v2Options, choice.automation, choice.state, traitChoice.value).then(async message => {
          if (message) await noticeDialog(message, `${w.name} trait`);
          render();
        }, async (error: Error) => { await noticeDialog(error.message, `${w.name} trait`); render(); });
      });
    }
    if (quick) return quickEntry('weapon', w, weaponBadges(w),
      [...(w.feature ? [el('b', {}, w.feature.name), rich(w.feature.text)] : []),
        ...(w.attachments ?? []).map(attachment => el('p', {}, `Attached: ${attachment.item.name}`))],
      [...(traitChoice ? [el('label', {}, 'Attack trait', traitChoice)] : []),
        el('div', { class: 'inventory-controls' }, attack, dmg, ...(reload ? [reload] : []), ...(actions ? [actions] : [])), ...profiles]);
    return share(el(
      'div', { class: 'slot' },
      el('div', { class: 'top' }, el('span', { class: 'cat' }, w.slot), el('span', { class: 'nm' }, w.name)),
      weaponBadges(w),
      ...(traitChoice ? [el('label', {}, 'Attack trait', traitChoice)] : []),
      ...(w.feature ? [el('div', { class: 'feat', style: 'margin-top:6px' }, el('div', { class: 'ft' }, w.feature.name), rich(w.feature.text))] : []),
      ...(attachmentControls(w) ? [attachmentControls(w)!] : []),
      el('div', { class: 'inventory-controls' }, attack, dmg, ...(reload ? [reload] : []), ...(actions ? [actions] : []), unequip),
      ...profiles,
    ), { category: 'weapon', item: w });
  }

  function equipPage(): HTMLElement {
    const used = handsUsed(c);
    const hands = ignoresWeaponBurden(c)
      ? el('span', { class: 'right hands muted' }, 'Weapon burden ignored')
      : el('span', { class: 'right hands', title: 'Max burden is 2 hands' }, el('span', { class: 'muted' }, 'Hands'), el('span', { class: `hand${used >= 1 ? ' on' : ''}` }), el('span', { class: `hand${used >= 2 ? ' on' : ''}` }), el('span', { class: 'muted' }, `${used} / 2`));
    const weapons = el('div', { class: 'card' }, el('h3', {}, 'Active weapons', hands));
    const primary = activeWeapons(c).find((w) => w.slot === 'Primary');
    const secondary = activeWeapons(c).find((w) => w.slot === 'Secondary');
    const emptySlot = (name: string) => el('div', { class: 'slot empty' }, el('div', { class: 'top' }, el('span', { class: 'cat' }, name), el('span', { class: 'nm', style: 'font-weight:400' }, 'Empty')));
    weapons.append(primary ? weaponSlot(primary) : emptySlot('Primary'));
    if (secondary) weapons.append(weaponSlot(secondary));
    else if (used < 2) weapons.append(emptySlot('Secondary'));

    const armorBody: Array<Node | string> = [];
    if (c.activeArmor) {
      const a = c.activeArmor;
      const un = el('button', { class: 'small', type: 'button' }, 'Unequip');
      un.addEventListener('click', () => { c.carriedArmor.push(a); c.activeArmor = undefined; render(); });
      const actions = actionRow(`armor:${a.name}`, a.automation, a.feature?.name ?? a.name);
      armorBody.push(share(el('div', { class: 'slot' }, el('div', { class: 'top' }, el('span', { class: 'nm' }, a.name)), armorBadges(a), ...(a.feature ? [el('div', { class: 'feat', style: 'margin-top:6px' }, el('div', { class: 'ft' }, a.feature.name), rich(a.feature.text))] : []),
        ...(attachmentControls(a) ? [attachmentControls(a)!] : []),
        el('div', { class: 'inventory-controls' }, ...(actions ? [actions] : []), un)), { category: 'armor', item: a }));
    } else {
      armorBody.push(el('div', { class: 'slot empty' }, 'No armor equipped'));
    }

    const rows: HTMLElement[] = [];
    const equipBtn = (fn: () => void) => { const b = el('button', { class: 'small', type: 'button' }, 'Equip'); b.addEventListener('click', fn); return b; };
    for (const w of c.carriedWeapons) {
      rows.push(share(el('tr', {}, el('td', {}, el('b', {}, gradedItemName(w, tierGrade(w.tier))), weaponBadges(w), ...(attachmentControls(w) ? [attachmentControls(w)!] : [])), featureCell(w.feature), el('td', { class: 'controls-cell' }, el('div', { class: 'inventory-controls' }, equipBtn(() => equipWeapon(w))))), { category: 'weapon', item: w }, true));
    }
    for (const a of c.carriedArmor) {
      rows.push(share(el('tr', {}, el('td', {}, el('b', {}, gradedItemName(a, tierGrade(a.tier))), armorBadges(a), ...(attachmentControls(a) ? [attachmentControls(a)!] : [])), featureCell(a.feature), el('td', { class: 'controls-cell' }, el('div', { class: 'inventory-controls' }, equipBtn(() => equipArmor(a))))), { category: 'armor', item: a }, true));
    }
    const table = el('table', { class: 't inventory-table equipment-table' }, el('thead', {}, el('tr', {}, el('th', {}, 'Name'), el('th', {}, 'Feature'), el('th', { class: 'controls-cell' }, 'Actions'))), el('tbody', {}, ...rows));
    const entries = [...c.carriedWeapons, ...c.carriedArmor];
    const search = inventorySearch('equipment', rows.map((node, i) => ({ node, text: `${entries[i].name} ${entries[i].feature?.name ?? ''} ${entries[i].feature?.text ?? ''}` })));
    return el('div', {}, el('div', { class: 'eq-top' }, weapons, card('Active armor', null, ...armorBody)), el('div', { class: 'card', style: 'margin-top:14px' }, el('h3', {}, 'Carried, not equipped', search.input), rows.length ? table : el('span', { class: 'muted' }, 'Nothing carried'), search.none));
  }

  function featureCell(f?: { name: string; text: string }): HTMLElement {
    return f ? el('td', {}, el('b', {}, f.name), ' ', el('span', { class: 'muted' }, ...inline(f.text))) : el('td', { class: 'muted' }, '-');
  }

  function equipWeapon(w: Weapon): void {
    // a two-handed weapon replaces everything; otherwise make room for it
    c.activeWeapons = c.activeWeapons.filter(x => !x.generated);
    if (ignoresWeaponBurden(c)) {
      c.carriedWeapons.push(...c.activeWeapons.filter(x => x.slot === w.slot));
      c.activeWeapons = c.activeWeapons.filter(x => x.slot !== w.slot);
    } else if (w.hands === 2) c.carriedWeapons.push(...c.activeWeapons.splice(0));
    else {
      c.carriedWeapons.push(...c.activeWeapons.filter((x) => x.hands === 2 || x.slot === w.slot));
      c.activeWeapons = c.activeWeapons.filter((x) => x.hands !== 2 && x.slot !== w.slot);
    }
    c.carriedWeapons.splice(c.carriedWeapons.indexOf(w), 1);
    c.activeWeapons.push(w);
    render();
  }

  function equipArmor(a: Armor): void {
    if (c.activeArmor) c.carriedArmor.push(c.activeArmor);
    c.carriedArmor.splice(c.carriedArmor.indexOf(a), 1);
    c.activeArmor = a;
    render();
  }

  function qty(item: InventoryItem): HTMLElement {
    const out = el('span', { class: 'qty' });
    const val = el('span', {}, String(item.qty));
    const step = (d: number) => {
      const b = el('button', { type: 'button' }, d < 0 ? '-' : '+');
      b.addEventListener('click', () => {
        item.qty = Math.max(0, Math.min(item.type === 'consumable' ? 5 : 99, item.qty + d));
        render();
      });
      return b;
    };
    out.append(step(-1), val, step(1));
    return out;
  }

  // Only using an item up removes it; the stepper may rest at 0 so accidental clicks lose nothing.
  function dropIfEmpty(item: InventoryItem): void {
    if (item.qty <= 0) c.inventory = c.inventory.filter(i => i !== item);
  }

  function openAttachDialog(item: InventoryItem): void {
    const def = attachmentDef(item);
    if (!def) return;
    const dialog = el('dialog', { class: 'dh dh-rolldlg dh-option-rolldlg', ariaLabel: `Attach ${item.name}` });
    const error = el('div', { class: 'error', role: 'alert' });
    const choices = el('div', { class: 'list dh-roll-options' });
    for (const gear of attachTargets(c, def)) {
      const equipped = gear === c.activeArmor || c.activeWeapons.includes(gear as Weapon);
      const button = el('button', { type: 'button', class: 'small' }, `${gear.name}${equipped ? ' (equipped)' : ''}`);
      button.addEventListener('click', () => {
        try {
          const lines = attachItem(c, item, gear);
          opts.onLog?.(formatActionReport({ title: `${item.name} - Attach`, character: c.name, lines }), rollSourceFor(c, `item:${item.name}`));
          dialog.close();
          render();
        } catch (e) { error.textContent = (e as Error).message; }
      });
      choices.append(button);
    }
    const cancel = el('button', { type: 'button' }, 'Cancel');
    cancel.addEventListener('click', () => dialog.close());
    dialog.addEventListener('close', () => dialog.remove(), { once: true });
    dialog.append(el('h4', {}, `Attach ${item.name}`),
      el('p', { class: 'muted' }, `Choose ${def.to === 'weapon' ? 'a weapon' : 'armor'} to receive ${def.feature?.name ?? (def.trait ? `${def.trait} attacks` : item.name)}.`),
      choices, error, cancel);
    document.body.append(dialog);
    dialog.showModal();
  }

  /** Attachment chips with Detach buttons, shown on weapon and armor cards. */
  function attachmentControls(gear: Weapon | Armor): HTMLElement | null {
    if (!gear.attachments?.length) return null;
    return el('div', { class: 'badges gear-attachments' }, ...gear.attachments.map((attachment, index) => {
      const detach = el('button', { class: 'small', type: 'button', title: `Detach ${attachment.item.name} and return it to the inventory` }, 'Detach');
      detach.disabled = !!opts.readOnly?.();
      detach.addEventListener('click', () => {
        try {
          const lines = detachItem(c, gear, index);
          opts.onLog?.(formatActionReport({ title: `${attachment.item.name} - Detach`, character: c.name, lines }), rollSourceFor(c, `item:${attachment.item.name}`));
          render();
        } catch (e) { opts.onLog?.((e as Error).message); }
      });
      return el('span', { class: 'tag' }, `Attached: ${attachment.item.name}`, detach);
    }));
  }

  function itemActions(i: InventoryItem, quick = false): HTMLElement {
      const matches = (w: Weapon) => !!w.pairedItem && (w.catalog?.id === i.pairedWeapon
        || w.pairedItem === i.catalog?.id || w.name === i.name);
      const active = i.pairedWeapon ? c.activeWeapons.find(matches) : undefined;
      const carried = i.pairedWeapon ? c.carriedWeapons.find(matches) : undefined;
      const equip = i.pairedWeapon ? el('button', { class: 'small', type: 'button' }, active ? 'Unequip' : 'Equip') : null;
      if (equip) {
        equip.disabled = !active && (i.qty <= 0 || !carried);
        equip.addEventListener('click', () => {
          if (active) {
            c.activeWeapons.splice(c.activeWeapons.indexOf(active), 1);
            c.carriedWeapons.push(active);
            render();
          } else if (carried) equipWeapon(carried);
        });
      }
      const use = i.use && !i.custom ? el('button', { class: 'small', type: 'button' }, 'Use') : null;
      if (use) {
        use.disabled = i.qty <= 0 || !!c.pendingDeathRoll;
        if (c.pendingDeathRoll) use.title = 'Resolve pending Risk It All recovery in chat before rolling';
      }
      use?.addEventListener('click', () => {
        if (c.pendingDeathRoll) { opts.onLog?.('Resolve pending Risk It All recovery in chat before rolling.'); return; }
        if (i.qty > 0) { i.qty--; dropIfEmpty(i); rollDamage(i.name + (i.note ? ` (${i.note})` : ''), i.use!, rollSourceFor(c, `item:${i.name}`)); render(); }
      });
      const actions = i.custom ? null : actionRow(`item:${i.name}`, i.automation, i.name);
      const attachDef = quick ? undefined : attachmentDef(i);
      const attach = attachDef ? el('button', { class: 'small primary', type: 'button' }, 'Attach to\u2026') : null;
      if (attach && attachDef) {
        attach.disabled = i.qty <= 0 || !attachTargets(c, attachDef).length;
        attach.title = attach.disabled ? `No ${attachDef.to === 'weapon' ? 'weapon' : 'armor'} can receive ${i.name}.` : `Attach ${i.name} to ${attachDef.to === 'weapon' ? 'a weapon' : 'armor'}`;
        attach.addEventListener('click', () => openAttachDialog(i));
      }
      return el('div', { class: 'inventory-controls loot-actions' }, ...(equip ? [equip] : []), ...(use ? [use] : []), ...(attach ? [attach] : []), ...(actions ? [actions] : []));
  }

  function lootPage(): HTMLElement {
    const input = el('input', { type: 'number', value: String(c.gold), min: '0' });
    input.setAttribute('aria-label', 'Gold coins');
    input.addEventListener('change', () => { c.gold = Math.max(0, Math.floor(Number(input.value) || 0)); input.value = String(c.gold); refreshActions(); });
    const adj = (d: number) => { const b = el('button', { type: 'button' }, d < 0 ? '-' : '+'); b.addEventListener('click', () => { c.gold = Math.max(0, c.gold + d); input.value = String(c.gold); refreshActions(); }); return b; };
    const gold = el(
      'div', { class: 'card goldbar' },
      el('span', { class: 'coin' }), el('span', { class: 'cat' }, 'Gold'),
      el('span', { class: 'qty' }, adj(-1), input, adj(1)),
      el('span', { class: 'muted', style: 'font-size:11.5px' }, 'coins (10 coins = 1 handful, 10 handfuls = 1 bag, 10 bags = 1 chest)'),
    );
    if (opts.onShare) {
      const transfer = iconButton('transfer', 'Offer gold for transfer', () => offerEntry({ category: 'gold', item: { name: 'Gold' } }));
      transfer.classList.add('share-icon', 'gold-transfer');
      transfer.disabled = c.gold <= 0;
      input.addEventListener('change', () => { transfer.disabled = c.gold <= 0; });
      gold.querySelectorAll('.qty button').forEach(b => b.addEventListener('click', () => { transfer.disabled = c.gold <= 0; }));
      gold.append(transfer);
    }
    const items = [...c.inventory].sort((a, b) => a.name.localeCompare(b.name, 'en', { sensitivity: 'base' }));
    const rows = items.map((i) => {
      const grade = rarityGrade(cachedInventoryRarity(i));
      const name = el('div', { class: 'loot-name' }, el('b', {}, gradedItemName(i, grade, INVENTORY_ITEM_ICONS[i.type])));
      const description = i.note ? el('div', { class: 'loot-description muted' }, i.note) : null;
      const row = share(el('tr', {},
        el('td', {}, name, ...(description ? [description] : [])),
        el('td', {}, qty(i)),
        el('td', { class: 'usage-cell' }, itemActions(i)),
        el('td', { class: 'tools-cell' }, el('div', { class: 'inventory-controls inventory-row-tools', role: 'group', ariaLabel: `${i.name} tools` })),
      ), { category: 'item', item: i }, true, i.qty > 0);
      if (description) {
        const key = `${i.name}\n${i.note}`;
        const toggle = el('button', { type: 'button', class: 'loot-description-toggle' }, gradedItemName(i, grade, INVENTORY_ITEM_ICONS[i.type]));
        name.replaceChildren(toggle);
        row.classList.add('loot-expandable');
        const paint = () => {
          const expanded = expandedDescriptions.has(key);
          description.hidden = !expanded;
          toggle.setAttribute('aria-expanded', String(expanded));
          toggle.setAttribute('aria-label', `${expanded ? 'Hide' : 'Show'} ${i.name}'s description (${grade.label})`);
        };
        const expand = () => {
          if (expandedDescriptions.has(key)) expandedDescriptions.delete(key);
          else expandedDescriptions.add(key);
          paint();
        };
        toggle.addEventListener('click', expand);
        row.addEventListener('click', event => {
          if ((event.target as Element).closest('button, input, select, textarea, a, [role="button"]')) return;
          expand();
        });
        paint();
      }
      return row;
    });
    const search = inventorySearch('loot', rows.map((node, i) => ({ node, text: `${items[i].name} ${items[i].note ?? ''}` })));
    const addItem = iconButton('add', 'Add custom item', addCustomItem);
    addItem.classList.add('share-icon', 'add-custom-item');
    return el(
      'div', {}, gold,
      el(
        'div', { class: 'card', style: 'margin-top:14px' },         el('h3', {}, 'Inventory', el('span', { class: 'right inventory-tools' }, search.input, addItem)),
                el('table', { class: 't inventory-table loot-table' }, el('thead', {}, el('tr', {}, el('th', {}, 'Item'), el('th', {}, 'Qty'), el('th', { class: 'usage-cell' }, 'Usage & actions'), el('th', { class: 'tools-cell' }, 'Tools'))), el('tbody', {}, ...rows)),
        search.none,
        el('p', { class: 'muted', style: 'font-size:11.5px;margin:6px 0 0' }, 'Consumables are single-use; at most 5 of each. Loot stays until sold, discarded or lost.'),
      ),
    );
  }

  function inventorySearch(key: 'equipment' | 'loot', rows: Array<{ node: HTMLElement; text: string }>): { input: HTMLInputElement; none: HTMLElement } {
    const input = el('input', { type: 'search', class: 'inventory-search', placeholder: 'Search name, description', value: inventoryQuery[key], ariaLabel: key === 'loot' ? 'Search inventory' : 'Search carried equipment' });
    const none = el('p', { class: 'muted' }, 'No items match the search.');
    const apply = () => {
      inventoryQuery[key] = input.value;
      rows.forEach(({ node, text }) => { node.hidden = !textMatches(text, input.value); });
      none.hidden = !input.value.trim() || rows.some(({ node }) => !node.hidden);
    };
    input.addEventListener('input', apply);
    apply();
    return { input, none };
  }

  /** A grimoire spell: its own text, Spellcast roll and automation buttons, independent of the other spells. */
  function spellBlock(d: DomainCard, s: Spell, loadout: boolean, cardKey = `card:${d.name}`, quick = false, introduction = ''): HTMLElement {
    const acts = el('div', { class: 'act' });
    if (d.spellcast && !v2HidesProse(d.automation) && !v2HidesProse(s.automation)
      && asksSpellcastRoll(`${introduction}\n\n${s.text}`)) {
      const sp = el('button', { class: 'small primary', type: 'button' }, 'Spellcast roll');
      const spent = spellcastCounterBlocker(c, s.automation); // task RD3: a v2 card's Spellcast counter
      sp.disabled = !loadout || !canCastDomain(c) || !!spent;
      if (spent) sp.title = spent;
      sp.addEventListener('click', () => rollDuality(`Spellcast (${d.spellcast}) - ${s.name}`.slice(0, 80), d.spellcast!, ['spellcast', `trait:${d.spellcast}`, cardKey, cardKey.startsWith('card:Copycat/') ? `${cardKey}/${s.name}` : `card:${s.name}`], undefined, rollSourceFor(c, `${cardKey}/${s.name}`), spellcastDifficulty(s.automation)));
      acts.append(sp);
    }
    if (loadout) {
      const actions = actionRow(`${cardKey}/${s.name}`, s.automation, s.name);
      if (actions) acts.append(actions);
    }
    const description = quick ? quickDescription(`${cardKey}/${s.name}`, s.name, [rich(s.text)]) : undefined;
    return el('div', { class: 'dspell' }, ...(description ? [description.toggle, description.text] : [el('span', { class: 'sn' }, s.name), rich(s.text)]), ...(acts.childElementCount ? [acts] : []));
  }

  function dcard(d: DomainCard, loadout: boolean, embedded = false, quick = false): HTMLElement {
    const cardKey = embedded ? `card:Copycat/${d.name}` : `card:${d.name}`;
    const acts = el('div', { class: 'act' });
    const spells = d.spells?.length ? d.spells : null;
    const paragraphs = spells ? d.text.split(/\n\s*\n/) : [];
    const firstSpell = paragraphs.findIndex(paragraph => spells?.some(spell => paragraph.includes(spell.name)));
    const introduction = spells ? (firstSpell < 0 ? d.text : paragraphs.slice(0, firstSpell).join('\n\n')).trim() : '';
    if (!spells && d.spellcast && !v2HidesProse(d.automation)
      && asksSpellcastRoll(d.text)) {
      const sp = el('button', { class: 'small primary', type: 'button' }, 'Spellcast roll');
      const spent = spellcastCounterBlocker(c, d.automation); // task RD3
      sp.disabled = !loadout || !canCastDomain(c) || !!spent;
      if (spent) sp.title = spent;
      sp.addEventListener('click', () => rollDuality(`Spellcast (${d.spellcast}) - ${d.name}`.slice(0, 80), d.spellcast!, ['spellcast', `trait:${d.spellcast}`, cardKey], undefined, rollSourceFor(c, cardKey), spellcastDifficulty(d.automation)));
      acts.append(sp);
    }
    // A v2 grimoire's own rules (task R3: Tempest's three casts, converted from the card's v1 actions, with the prose Spellcast
    // buttons of its spells hidden) render on the card; a v1 grimoire keeps only its spells' controls, as before.
    if (loadout && (!spells || automationKind(d.automation) === 'v2')) {
      const actions = actionRow(cardKey, d.automation, d.name);
      if (actions) acts.append(actions);
    }
    if (quick) {
      const copied = d.name === 'Copycat' && d.borrowedCard ? [
        el('p', { class: 'muted' }, `Copied from ${d.borrowedCard.sourceActorName}. Ends on rest or source vaulting.${copiedCardAvailable(d) ? '' : ' Source disabled; copied card is unavailable.'}`),
        ...(copiedCardAvailable(d) ? [dcard(d.borrowedCard.card, loadout, true, true)] : []),
      ] : [];
      const description = [rich(d.text)];
      const controls = [acts, ...(spells ? spells.map(s => spellBlock(d, s, loadout, cardKey, true, introduction)) : []), ...copied];
      if (embedded) {
        const { toggle, text } = quickDescription(cardKey, d.name, description);
        return el('div', { class: 'dspell' }, toggle, text, ...controls);
      }
      return quickEntry('domain', d, `Level ${d.level} \u00b7 ${d.domain} \u00b7 ${d.type}`, description, controls);
    }
    if (embedded) {
      return el('div', { class: 'dspell copycat-borrowed' }, el('div', { class: 'hd' }, `Level ${d.level} · ${d.domain} · ${d.type}`),
        el('span', { class: 'sn' }, d.name), ...(spells ? [...(introduction ? [rich(introduction)] : []), ...spells.map(s => spellBlock(d, s, loadout, cardKey, false, introduction))] : [rich(d.text)]), acts);
    }
    const move = () => {
      if (c.testingCharacter || d.permanentlyVaulted) return;
      if (loadout) { c.loadout.splice(c.loadout.indexOf(d), 1); c.vault.push(d); }
      else if (!(d.name === 'Vitality' && c.vitalityBenefits?.length) && c.loadout.length < derivedStats(c).loadoutMax) { c.vault.splice(c.vault.indexOf(d), 1); c.loadout.push(d); }
      render();
    };
    let control: HTMLElement;
    if (d.permanentlyVaulted || d.name === 'Vitality' && c.vitalityBenefits?.length) control = tag(c.testingCharacter ? 'Permanently used · fixed testing loadout' : 'Permanently vaulted');
    else if (loadout) control = c.testingCharacter ? tag('Always active') : cardMenu('Move to vault', move);
    else {
      control = el('button', { class: 'small', type: 'button' }, `Recall to loadout (mark ${d.recall} Stress)`);
      control.addEventListener('click', move);
      acts.append(control);
    }
    if (!loadout && d.permanentlyVaulted) acts.append(control);
    const hd = el('div', { class: 'hd' }, el('span', { class: 'lv' }, String(d.level)), el('span', { class: 'dm' }, d.domain), el('span', { class: 'rc' }, `\u26A1 ${d.recall}`), ...(loadout ? [control] : []));
    const copied = d.name === 'Copycat' && d.borrowedCard ? [
      el('p', { class: 'muted' }, `Copied from ${d.borrowedCard.sourceActorName}. Ends on rest or source vaulting.${copiedCardAvailable(d) ? '' : ' Source disabled; copied card is unavailable.'}`),
      ...(copiedCardAvailable(d) ? [dcard(d.borrowedCard.card, loadout, true)] : []),
    ] : [];
    const node = share(el('div', { class: 'dcard' }, hd, el('span', { class: 'ty' }, d.type), el('span', { class: 'nm' }, d.name), ...(spells ? [...(introduction ? [rich(introduction)] : []), ...spells.map(s => spellBlock(d, s, loadout, cardKey, false, introduction))] : [rich(d.text)]), acts, ...copied), { category: 'domain', item: d });
    return draggableCard(node, d, loadout);
  }

  function draggableCard(node: HTMLElement, d: DomainCard, loadout: boolean): HTMLElement {
    node.draggable = !c.testingCharacter && !d.permanentlyVaulted && !opts.readOnly?.();
    node.classList.add('inventory-draggable');
    node.addEventListener('dragstart', (e) => {
      draggedCard = { card: d, fromLoadout: loadout };
      if (e.dataTransfer) { e.dataTransfer.effectAllowed = 'copyMove'; e.dataTransfer.setData(CARD_DRAG, d.name); }
    });
    node.addEventListener('dragend', () => { draggedCard = null; });
    return node;
  }

  let draggedCard: { card: DomainCard; fromLoadout: boolean } | null = null;

  function cardMenu(label: string, action: () => void): HTMLElement {
    const wrap = el('div', { class: 'card-menu' });
    const toggle = el('button', { class: 'card-menu-btn', type: 'button', title: 'Card actions', ariaLabel: 'Card actions', ariaHasPopup: 'menu' }, '\u22EE');
    const list = el('div', { class: 'card-menu-list', role: 'menu' });
    list.hidden = true;
    const item = el('button', { type: 'button', role: 'menuitem' }, label);
    const close = () => { list.hidden = true; document.removeEventListener('pointerdown', outside, true); };
    const outside = (e: Event) => { if (!wrap.contains(e.target as Node)) close(); };
    toggle.addEventListener('click', () => {
      if (!list.hidden) { close(); return; }
      list.hidden = false;
      document.addEventListener('pointerdown', outside, true);
    });
    item.addEventListener('click', () => { close(); action(); });
    list.append(item);
    wrap.append(toggle, list);
    return wrap;
  }

  /** Accepts dragged domain cards that currently live in the opposite zone and moves them into `toLoadout`. */
  function cardDropTarget(node: HTMLElement, toLoadout: boolean): HTMLElement {
    const accepts = () => !c.testingCharacter && !!draggedCard && !draggedCard.card.permanentlyVaulted && !(draggedCard.card.name === 'Vitality' && c.vitalityBenefits?.length)
      && draggedCard.fromLoadout !== toLoadout && (!toLoadout || c.loadout.length < derivedStats(c).loadoutMax);
    node.addEventListener('dragover', (e) => {
      if (!accepts()) return;
      e.preventDefault();
      if (e.dataTransfer) e.dataTransfer.dropEffect = 'move';
      node.classList.add('drop-active');
    });
    node.addEventListener('dragleave', (e) => {
      if (!node.contains(e.relatedTarget as Node | null)) node.classList.remove('drop-active');
    });
    node.addEventListener('drop', (e) => {
      node.classList.remove('drop-active');
      if (!accepts()) return;
      e.preventDefault();
      const d = draggedCard!.card;
      draggedCard = null;
      const [from, to] = toLoadout ? [c.vault, c.loadout] : [c.loadout, c.vault];
      const i = from.indexOf(d);
      if (i < 0) return;
      from.splice(i, 1);
      to.push(d);
      render();
    });
    return node;
  }

  const cardQuery = { loadout: '', vault: '' };
  const expandedCards = new Set<string>();
  let cardState: CardPreferenceState = { view: 'card', pending: false, error: '' };
  let cardPage: HTMLElement | undefined;

  function updateCardPage(): void {
    if (page !== 'cards' || !cardPage) return;
    cardLayoutObserver.disconnect();
    cardPage.replaceChildren(...cardPageContents());
    if (opts.readOnly?.()) applyReadOnlyControls();
    root.querySelectorAll<HTMLElement>('.cards, .cards > .dcard').forEach(node => cardLayoutObserver.observe(node));
    layoutCards();
  }

  function cardViewSwitch(current = cardState.view, pending = cardState.pending, label = 'Domain card view', onSelect?: (view: DomainCardView) => void): HTMLElement {
    const buttons = (['card', 'list'] as DomainCardView[]).map(view => {
      const button = iconButton(view === 'card' ? 'cards' : 'list', view === 'card' ? 'Card view' : 'List view', () => {
        if (view === current || pending) return;
        if (onSelect) onSelect(view);
        else if (opts.cardPreferences) void opts.cardPreferences.save(view);
        else { cardState = { ...cardState, view }; updateCardPage(); }
      });
      button.setAttribute('aria-pressed', String(current === view));
      button.disabled = pending;
      return button;
    });
    return el('span', { class: 'card-view-switch', role: 'group', ariaLabel: label }, ...buttons);
  }

  function cardListRow(d: DomainCard, loadout: boolean): HTMLElement {
    const key = favoriteKey('domain', d);
    const details = el('details', { class: 'domain-list-row', open: expandedCards.has(key) });
    const move = () => {
      if (c.testingCharacter || d.permanentlyVaulted || opts.readOnly?.()) return;
      if (loadout) { c.loadout.splice(c.loadout.indexOf(d), 1); c.vault.push(d); }
      else if (!(d.name === 'Vitality' && c.vitalityBenefits?.length) && c.loadout.length < derivedStats(c).loadoutMax) { c.vault.splice(c.vault.indexOf(d), 1); c.loadout.push(d); }
      render();
    };
    const menu = d.permanentlyVaulted || d.name === 'Vitality' && c.vitalityBenefits?.length ? tag(c.testingCharacter ? 'Permanently used' : 'Permanently vaulted')
      : c.testingCharacter ? el('span', { class: 'list-menu' }) : cardMenu(
      loadout ? 'Move to vault' : `Recall to loadout (mark ${d.recall} Stress)`, move);
    const chat = el('span', { class: 'list-chat' }, favoriteButton('domain', d));
    if (opts.onShare) {
      const button = iconButton('chat', `Post ${d.name} to chat`, () => opts.onShare!({ category: 'domain', item: d }));
      button.classList.add('share-icon');
      chat.append(button);
    }
    if (canEdit()) chat.append(deleteCardButton(d));
    const summary = draggableCard(el('summary', { class: 'domain-list-summary', title: `Expand or collapse ${d.name}` },
      el('span', { class: 'list-level', title: 'Level' }, String(d.level)),
      el('span', { class: 'list-name' }, d.name),
      el('span', { class: 'list-domain' }, d.domain),
      el('span', { class: 'list-recall', title: 'Recall cost', ariaLabel: `Recall cost: ${d.recall}` }, `\u26A1 ${d.recall}`),
      menu, chat), d, loadout);
    summary.addEventListener('click', event => {
      if ((event.target as Element).closest('button, .card-menu-list')) event.preventDefault();
    });
    details.addEventListener('toggle', () => {
      if (details.open) expandedCards.add(key);
      else expandedCards.delete(key);
    });
    details.append(summary, dcard(d, loadout));
    return details;
  }

  function cardMatches(d: DomainCard, q: string): boolean {
    return textMatches(`${d.name} ${d.domain} ${d.type} ${d.text}`, q);
  }

  function deleteCardButton(d: DomainCard): HTMLButtonElement {
    const button = iconButton('delete', `Remove ${d.name} from this character`, () => {
      if (!canEdit()) return;
      const list = c.loadout.includes(d) ? c.loadout : c.vault;
      const index = list.indexOf(d);
      if (index < 0) return;
      list.splice(index, 1);
      expandedCards.delete(favoriteKey('domain', d));
      render();
    });
    button.classList.add('share-icon', 'delete-domain-card');
    return button;
  }

  function textMatches(text: string, q: string): boolean {
    const words = q.toLowerCase().split(/\s+/).filter(Boolean);
    const hay = text.toLowerCase();
    return words.every((w) => hay.includes(w));
  }

  /** Card panel with a header search box; filtering toggles visibility in place so typing is not interrupted by a re-render. */
  function cardZone(key: 'loadout' | 'vault', title: string, info: string, cards: DomainCard[], extras: HTMLElement[]): HTMLElement {
    const nodes = [...cards].sort((a, b) => a.level - b.level).map((d) => ({
      d, node: cardState.view === 'list' ? cardListRow(d, key === 'loadout') : dcard(d, key === 'loadout'),
    }));
    const search = el('input', { type: 'search', placeholder: 'Search name, domain, text', value: cardQuery[key], ariaLabel: `Search ${title.toLowerCase()} cards` });
    search.style.width = '190px';
    const grid = el('div', { class: `cards${cardState.view === 'list' ? ' cards-list' : ''}` }, ...nodes.map((n) => n.node), ...extras);
    const none = el('p', { class: 'muted', style: 'font-size:12px;margin:6px 0 0' }, 'No cards match the search.');
    const apply = () => {
      const q = search.value.trim();
      cardQuery[key] = search.value;
      let shown = 0;
      for (const { d, node } of nodes) { const ok = !q || cardMatches(d, q); node.hidden = !ok; if (ok) shown++; }
      for (const x of extras) x.hidden = !!q;
      none.hidden = !q || shown > 0 || nodes.length === 0;
      layoutCards();
    };
    search.addEventListener('input', apply);
    apply();
    return el('div', { class: 'card drop-zone' }, el('h3', { class: 'card-zone-header' }, title,
      el('span', { class: 'right muted' }, search, info, ...(key === 'loadout' ? [cardViewSwitch()] : []))), grid, none);
  }

  function cardPageContents(): HTMLElement[] {
    const error = el('p', { class: 'error card-view-error', role: 'alert' }, cardState.error);
    error.hidden = !cardState.error;
    if (c.testingCharacter) return [error, cardZone('loadout', 'Testing loadout', `${c.loadout.length} active - no limit`, c.loadout, [])];
    const max = derivedStats(c).loadoutMax;
    const empties = Array.from({ length: Math.max(0, max - c.loadout.length) }, () => el('div', { class: 'dcard empty' }, 'Empty loadout slot'));
    return [
      error,
      cardDropTarget(cardZone('loadout', 'Loadout', `${c.loadout.length} / ${max} active`, c.loadout, empties), true),
      cardDropTarget(cardZone('vault', 'Vault', 'Inactive cards', c.vault, []), false),
      el('p', { class: 'muted', style: 'font-size:12px' }, 'Subclass, ancestry and community cards are always active and do not count towards loadout or vault (see the Character tab).'),
    ];
  }

  function cardsPage(): HTMLElement {
    cardPage = el('div', {}, ...cardPageContents());
    return cardPage;
  }

  function sizeBackgroundArea(t: HTMLTextAreaElement): void {
    if (!t.clientWidth) return;
    const borderHeight = t.offsetHeight - t.clientHeight;
    t.style.height = 'auto';
    t.style.height = `${t.scrollHeight + borderHeight}px`;
  }

  function bgPage(): HTMLElement {
    const area = (value: string, set: (v: string) => void, placeholder = '', label = '', commitOnBlur = false) => {
      const t = el('textarea', { class: 'bg-textarea', rows: 1, wrap: 'soft', value, placeholder, ariaLabel: label, readOnly: !canEdit() });
      let committed = value;
      t.addEventListener('input', () => {
        sizeBackgroundArea(t);
        if (canEdit() && !commitOnBlur) set(t.value);
      });
      if (commitOnBlur) t.addEventListener('blur', () => {
        if (!canEdit() || t.value === committed) return;
        set(t.value);
        committed = t.value;
        opts.onChange?.();
      });
      return t;
    };
    const fields = el('div', { class: 'fields' }, ...Object.keys(c.description).map((k) => {
      const i = area(k === 'Pronouns' ? displayedPronouns() : c.description[k], value => {
        c.description[k] = value;
        if (k === 'Name') c.name = value;
        if (k === 'Pronouns') {
          c.pronouns = value;
          pronounsDisplay.textContent = pronounsText(value);
        }
      }, '', k, k === 'Name');
      return el('label', { class: 'field' }, k, i);
    }));
    const qa = (list: string[], prefix: string) => el('div', { class: 'qa' }, ...list.map((v, i) => el('label', { class: 'q' }, `${prefix} ${i + 1}`, area(v, (x) => { list[i] = x; }))));
    return el(
      'div', { class: 'cols' },
      el(
        'div', {},
        experiences(),
        card('Character description', null, fields, el('label', { class: 'field', style: 'margin-top:8px' }, 'Other details', area(c.otherDetails, (v) => { c.otherDetails = v; }))),
        card('Notes', null, area(c.notes, (v) => { c.notes = v; }, 'Free notes', 'Notes')),
      ),
      el('div', {}, card('Background questions', el('span', { class: 'muted' }, 'From the class guide'), qa(c.backgroundQuestions, 'Question')), card('Connections', el('span', { class: 'muted' }, 'Relationships with other PCs'), qa(c.connections, 'Connection question'))),
    );
  }

  render();
  opts.cardPreferences?.subscribe(state => {
    if (state.view === cardState.view && state.pending === cardState.pending && state.error === cardState.error) return;
    cardState = state;
    updateCardPage();
  });
  void opts.cardPreferences?.load();
  return root;
}

/**
 * What a v2 action needs from the damage dialog it opens: to hear when the dialog closes, to have the action's cost and blocker
 * enforced in it, and to have the dialog's v2 options join the action (`nested`) so they commit with it as one batch.
 */
export interface DamageDialogHooks { onClose?: () => void; pending?: V2Pending; nested?: NestedRuns }

/**
 * A v2 action a damage dialog pays for once its roll is sent: the cost v1 charges beside the selected options', and why the action can
 * no longer run. `recheck` re-reads the sheet (the dialog stays open while it changes) and refreshes `cost` and `blocker`.
 */
export interface V2Pending { cost(): Record<string, number>; blocker(): string | undefined; recheck(): Promise<string | undefined>;
  /**
   * Called once the roll was sent and the dialog's options joined the action: the action goes on and commits its cost (with
   * the joined options) in the background. The dialog never waits for that commit and does not call this for an unsent roll.
   */
  sent?(): void }

/** Dialog that splits exactly `total` Hope among other characters and submits the allocations. */
export function openHopeDistribution(host: HTMLElement, title: string, total: number, actors: Array<{ id: string; name: string }>,
  send: (allocations: Array<{ actorId: string; amount: number }>) => Promise<void>): void {
  const dialog = el('dialog', { class: 'dh dh-rolldlg dh-summon', ariaLabel: title });
  const error = el('div', { class: 'error', role: 'alert' });
  const status = el('p', { class: 'muted', role: 'status' });
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const go = el('button', { type: 'button', class: 'primary' }, sharedText('hopeDialog.give'));
  const rows = actors.map(actor => {
    const input = el('input', { type: 'number', min: '0', max: String(total), step: '1', value: '0', ariaLabel: sharedText('hopeDialog.inputAria', { actor: actor.name }) }) as HTMLInputElement;
    return { actor, input, node: el('label', { class: 'dh-summon-row' }, el('span', {}, actor.name), input) };
  });
  const values = () => rows.map(row => ({ actorId: row.actor.id, amount: row.input.valueAsNumber || 0 }));
  const sum = () => values().reduce((n, v) => n + v.amount, 0);
  const valid = () => values().every(v => Number.isInteger(v.amount) && v.amount >= 0) && sum() >= 1 && sum() <= total;
  const refresh = () => {
    status.textContent = sharedText('hopeDialog.status', { sum: sum(), total });
    go.disabled = !valid();
  };
  for (const row of rows) row.input.addEventListener('input', refresh);
  cancel.addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', () => dialog.remove(), { once: true });
  go.addEventListener('click', async () => {
    if (!valid()) return;
    go.disabled = true;
    error.textContent = '';
    try { await send(values().filter(v => v.amount > 0)); dialog.close(); }
    catch (e) { error.textContent = (e as Error).message; refresh(); }
  });
  dialog.append(el('h4', {}, title), status, ...rows.map(row => row.node),
    ...(rows.length ? [] : [el('p', { class: 'muted' }, sharedText('hopeDialog.nobody'))]),
    error, el('div', { class: 'acts' }, cancel, go));
  host.ownerDocument.body.append(dialog);
  dialog.showModal();
  refresh();
}

/** Task TX4: the roll dialog's preview of a duality roll's modifier and extra dice. */
function previewModifier(modifier: string, dice: string[]): string {
  return dice.length ? sharedText('rollDialog.preview.extraDice', { modifier, dice: dice.join(sharedJoin('rollDialog.preview.diceJoin')) })
    : sharedText('rollDialog.preview.modifier', { modifier });
}

/** Task TX4: the breakdown label of a spent Experience (a companion's, doubled by Adept). */
function experienceLabelText(name: string, companion: boolean, adept: boolean): string {
  const label = sharedText(companion ? 'roll.breakdown.companionExperience' : 'roll.breakdown.experience', { name });
  return adept ? sharedText('roll.breakdown.adeptDoubled', { label }) : label;
}

/** Small modal: advantage and Experience spend; posts the duality roll to the chat. */
export function openRollDialog(host: HTMLElement, c: CharacterSheet, label: string, trait: RollContribution[], bonus: RollBonus, onRoll: (r: RollRequest) => boolean | Promise<boolean>, onSent: () => void, targets: string[], weapon?: Weapon, supportsKeptDice?: () => boolean, actionWeapon?: Weapon, critical = false, supportsRollMultipliers?: () => boolean, _attackFear?: number, supportsBrawlerRolls?: () => boolean, proficiencyBonus = 0, supportsDruidAutomation?: () => boolean, supportsSeraphAutomation?: () => boolean, _supportsDomainCardAutomation?: () => boolean, supportsZeroKeptDice?: () => boolean, halfProficiency = false, _outcome?: 'hope' | 'fear' | 'critical', supportsWeaponAutomation?: () => boolean, _supportsHelpAlly?: () => boolean,
  v2?: V2RollPanelFactory, onClose?: () => void, lockRequestedReaction = false, v2Pending?: V2Pending): void {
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
  const experiences = targets.includes('companion') ? c.companion?.experienceStats ?? [] : c.experiences;
  const exp = el('select', {}, el('option', { value: '' }, sharedText('rollDialog.noExperience')),
    ...experiences.map((x, i) => el('option', { value: String(i) }, sharedText('rollDialog.experienceOption', { name: x.name, modifier: signed(x.mod) }))));
  const experienceLabel = el('span');
  const backdrop = el('div', { class: 'dh dh-rolldlg-backdrop' });
  let sending = false;
  let v2Panel: V2RollPanel | undefined;
  const v2Pools = () => v2Panel?.damagePools() ?? [];
  const crit = el('input', { type: 'checkbox' });
  crit.checked = critical;
  /**
   * Damage settings of the selected v2 options (`outgoingDamage`): applied to a damage roll, carried by an attack roll. A
   * critical-only setting (task F4) applies while the dialog's critical hit is set.
   */
  const v2Outgoing = () => (v2Panel?.outgoing() ?? []).filter(setting => !setting.critical || crit.checked);
  /** Task H1: option tags a weapon damage roll carries for the selected v2 outgoing-damage options whose source reads them. */
  const damageOptionTags = () => [...new Set(v2Outgoing().flatMap(s => s.tag ? [s.tag] : []))];
  /** Selected options that start a Combo Strike: only one Combo cost can be chosen. */
  const combos = () => v2Outgoing().filter(s => s.combo).length;
  const close = () => { if (!sending) { backdrop.remove(); document.removeEventListener('keydown', onKey); onClose?.(); } };
  const onKey = (e: KeyboardEvent) => { if (isKey(e, 'Escape')) close(); };
  const go = el('button', { class: 'primary', type: 'button' }, sharedText('rollDialog.go'));
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const error = el('div', { class: 'error', role: 'alert' });
  /** The trait that replaces the roll's own: the first selected v2 option's `rollTrait`. */
  const chosenRollTrait = (): TraitName | undefined => v2Panel?.rollTrait()?.trait as TraitName | undefined;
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
    ? rollBonus(c, effectiveTargets(), actionWeapon, false, v2?.rollInput?.(effectiveTargets())) : bonus;
  /** The roll's bonus with the selected v2 options' parts after it, in sheet source order. */
  const orderedBonus = (b: RollBonus, modern: readonly V2ModifierPart[] = []): RollBonus => {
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
  const selectedOptionTags = (staged?: V2RollStage): string[] => {
    const instances = sourceInstances(c);
    const modern = (staged?.options ?? []).flatMap(option => {
      const key = instances.find(source => source.key === option.source.key)?.legacyKey;
      // Options of cards, items and effects; a feature's option too when a rule of it reads the tag (task G2e, `optionTag`).
      const tag = key ? v2OptionTag(c, option.source, option.optionId) : undefined;
      return key && tag ? [{ rank: rollOptionSourceIndex(c, currentTargets(), { key, automation: option.source.automation }), tag }] : [];
    });
    return modern.sort((a, b) => a.rank - b.rank).map(item => item.tag);
  };
  const suggest = (preserveOwn = false) => {
    const v2Balance = v2Panel?.votes().balance ?? 0;
    // Task K1: a v2 helper die votes for advantage but is not the roller's own advantage die.
    const v2Own = v2Balance - (v2Panel?.votes().helpers ?? 0);
    const ownSources = v2Own > 0 ? 1 : 0;
    if (!preserveOwn) ownAdvantage.checked = ownSources > 0;
    const balance = v2Balance + (preserveOwn && ownAdvantage.checked && !ownSources ? 1 : 0);
    advantage = String(balance > 0 ? 1 : balance < 0 ? -1 : 0);
    advButtons.forEach((button, i) => button.classList.toggle('on', ['1', '0', '-1'][i] === advantage));
  };
  const blocker = () => {
    if (combos() > 1) return sharedText('rollDialog.blocked.oneCombo');
    // Task H1: a half-Proficiency roll (Glancing Blow) cannot start a multi-target run: v1's host refused its Deathrun option there,
    // and the run's tag and unfloored Proficiency do not survive the half-Proficiency damage path.
    const halfRun = halfProficiency ? v2Outgoing().find(s => s.minimumProficiency === 0 || s.tag) : undefined;
    if (halfRun) return sharedText('rollDialog.blocked.halfProficiency', { label: halfRun.label });
    const v2Blocker = v2Panel?.blocker([]);
    if (v2Blocker) return v2Blocker;
    if (weapon && damagePool(weapon, v2Pools())?.dropLowest && !supportsKeptDice?.()) return sharedText('rollDialog.blocked.hostKeptDice');
    if (v2Outgoing().some(s => s.rerollBelow) && !supportsDruidAutomation?.()) return sharedText('rollDialog.blocked.hostRerollBelow');
    if (v2Outgoing().some(s => s.matchingDice) && !supportsSeraphAutomation?.()) return sharedText('rollDialog.blocked.hostMatchingDice');
    if (weapon && (damagePool(weapon, v2Pools())?.maximumOnes || combos() > 0) && !supportsBrawlerRolls?.()) return sharedText('rollDialog.blocked.hostBrawlerRolls');
    if (weapon && weaponDamageRules(c, weapon, v2Pools()) && !supportsWeaponAutomation?.()) return sharedText('rollDialog.blocked.hostWeaponRules', { label: weaponDamageRules(c, weapon, v2Pools())!.label });
    if (v2Outgoing().some(s => s.multiplier) && !supportsRollMultipliers?.()) return sharedText('rollDialog.blocked.hostMultipliers');
    if (weapon && maximizing() && !maximizableDamageDice(damageText(combined()).text).length)
      return sharedText('rollDialog.blocked.noMaximizable');
    if (weapon && maximizing()
        && /kh0\b/i.test(maximizeDamageDie(damageText(combined()).text, maximizedDie()))
        && !supportsZeroKeptDice?.()) return sharedText('rollDialog.blocked.hostZeroKept');
    if (v2Pending) {
      const changed = v2Pending.blocker();
      if (changed) return changed;
    }
    // The roll's own costs: the Experience spend, the v2 options' track costs and the cost of the v2 action this roll belongs to.
    const costs: Record<string, number> = {};
    for (const part of v2Panel?.costs() ?? []) if ('track' in part.pool && part.pool.actor === 'self')
      costs[part.pool.track] = (costs[part.pool.track] ?? 0) + part.amount;
    for (const [res, n] of Object.entries(v2Pending?.cost() ?? {})) costs[res] = (costs[res] ?? 0) + n;
    return rollCostBlocker(c, costs, !weapon && exp.value !== '', v2Panel?.experiences());
  };
  const preview = el('div', { class: 'muted' });
  /** A selected v2 option maximizes a damage die: it reports the die its row chose. */
  const maximizing = () => v2Outgoing().some(s => s.maximizeDie);
  const maximizedDie = () => {
    const chosen = Number(v2Outgoing().find(s => s.maximizeDie)?.maximize);
    // A v2 panel built without the dialog's weapon has no Damage die control; use the first die, which every control defaults to.
    return Number.isFinite(chosen) ? chosen : maximizableDamageDice(damageText(combined()).text)[0]?.index ?? 0;
  };
  const baseProficiency = () => halfProficiency ? Math.ceil(derivedStats(c).proficiency / 2) : derivedStats(c).proficiency;
  const proficiencyExtra = () => (halfProficiency ? baseProficiency() - derivedStats(c).proficiency : proficiencyBonus)
    + v2Outgoing().reduce((n, s) => n + (s.proficiency ?? 0), 0)
    // Task H1: an option with `minimumProficiency: 0` scales by the unfloored Proficiency (Deathrun's floor of 0).
    + (v2Outgoing().some(s => s.minimumProficiency === 0) ? unflooredProficiency(c) - derivedStats(c).proficiency : 0);
  const magicDamage = () => v2Outgoing().some(s => s.magic);
  const damageType = el('select', { ariaLabel: sharedText('rollDialog.damageTypeAria') },
    el('option', { value: 'physical' }, sharedText('rollDialog.damageType.physical')), el('option', { value: 'magic' }, sharedText('rollDialog.damageType.magic')));
  damageType.value = weapon?.damageType === 'magic' ? 'magic' : 'physical';
  // The physical/magic choice of an active passive v2 `damageRules typeChoice` (task F2; the v1 stance and weapon flags retired in M2).
  const otherworldly = () => !!weapon && !!v2Panel?.damageTypeChoice();
  const damageTypeField = el('label', { class: 'dh-roll-field' }, sharedText('rollDialog.damageTypeLabel'), damageType);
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
    // Task H1: a v2 Proficiency option whose source reads its tag tags the weapon dice it scales (the first contribution), so the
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
          // Task TX3c: the note names the option that maximized the die (its shown name), with the shared impact.
          const maximizer = v2Outgoing().find(s => s.maximizeDie);
          part.notes = [...(part.notes ?? []), { label: maximizer?.maximizeLabel ?? '', impact: sharedText('damage.note.maximizedDie') }];
          // Task H1: on dice an option tags, the maximized die stays a die of the roll (at its maximum), as v1's Deathrun kept it.
          if (part.option && sides) part.maximized = [...part.maximized ?? [], sides];
          break;
        }
        offset += count;
      }
    }
    return damageRollFormula(expression, contributions,
      v2Outgoing().flatMap(s => s.multiplier === 2 && s.doubled !== undefined ? [{ label: s.label, doubled: s.doubled }] : []));
  };
  /** A v2 action's blocker and cost are re-read after every change of the dialog. */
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
    experienceLabel.textContent = sharedText(targets.includes('companion') ? 'rollDialog.companionExperience' : 'rollDialog.experience',
      { cost: sharedText(v2Panel?.offersExperience() ? 'rollDialog.experienceCostAdept' : 'rollDialog.experienceCost') });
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
      : previewModifier(signed(currentMod() + previewBonus.value + experienceModifier(exp.value === '' ? 0 : experiences[Number(exp.value)]?.mod ?? 0, v2Panel?.experiences())),
        previewBonus.dice);
    error.textContent = blocker() ?? '';
    go.disabled = sending || !!error.textContent;
  };
  exp.addEventListener('change', update);
  crit.addEventListener('change', update);
  cancel.addEventListener('click', close);
  const setSending = (value: boolean) => {
    sending = value;
    go.disabled = cancel.disabled = optionFieldset.disabled = value;
    for (const control of [...advButtons, ownAdvantage, exp, crit, damageType]) control.disabled = value;
    modeButtons.forEach(button => { button.disabled = value || !!v2Panel?.committed(); });
  };
  go.addEventListener('click', async () => {
    if (sending) return;
    const block = blocker();
    if (block) { error.textContent = block; go.disabled = true; return; }
    let closeOnFailure = false;
    /** Releases the automatic after-roll triggers held for this send's v2 commit. */
    let settleV2: (() => void) | undefined;
    const panel = v2Panel;
    setSending(true);
    try {
      if (v2Pending) {
        const changed = await v2Pending.recheck();
        if (changed) { error.textContent = changed; return; }
      }
      let staged: V2RollStage | undefined;
      if (panel) {
        const result = await panel.stage();
        if (typeof result === 'string') { error.textContent = result; return; }
        staged = result;
        const changed = blocker();
        if (changed) { error.textContent = changed; return; }
      }
      const fold = staged?.fold;
      const e = weapon || exp.value === '' ? undefined : experiences[Number(exp.value)];
      const b = orderedBonus(combined(), staged?.modifier.merged);
      const replacement = staged?.experiences ?? [];
      const expMod = experienceModifier(e?.mod ?? 0, replacement);
      const refunds = panel?.refunds() ?? [];
      const refundFeature = e ? [...activeFeatures(c), ...c.heritage].find(feature =>
        refunds.some(item => Object.is(item.source.automation, feature.automation))) : undefined;
      const v2Refund = refunds.find(item => Object.is(item.source.automation, refundFeature?.automation));
      const refund = refundFeature && v2Refund ? experienceRefundResult(refundFeature.name, { dice: v2Refund.dice, min: v2Refund.min }, undefined, replacement) : undefined;
      const total = currentMod() + b.value + (staged?.modifier.value ?? 0) + expMod;
      const requestedAdvantage = Number(advantage) as Advantage;
      const actualAdvantage = requestedAdvantage === -1 && fold?.ignoreDisadvantage.length ? 0 : requestedAdvantage;
      // Task K1: the v2 helpers' dice, rolled in this roll beside the roller's own advantage die (the host keeps the highest).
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
      const ruleEffect = weaponRules ? c.effects.find(effect => effect.name === weaponRules.label || effect.damage?.label === weaponRules.label) : undefined;
      const ruleSource = weaponRules ? v2RuleSource ?? rollSourceFor(c, `feat:${weaponRules.label}`)
        ?? rollSourceFor(c, ruleEffect ? `effect:${ruleEffect.id}` : `weapon:${weapon!.name}`) : undefined;
      const request: RollRequest = weapon ? {
        label: magicDamage() ? `${label} (magic)`.slice(0, 80) : otherworldly() ? `${label} (${damageType.value})`.slice(0, 80) : label,
        ...(magicDamage() || damageOptionTags().length ? { source: ['damage', ...(magicDamage() || weapon.damageType === 'magic' ? ['magicdamage'] : []), ...(targets.includes('spelldamage') ? ['spelldamage'] : []), ...(weapon.profile ? [`weaponProfile:${weapon.profile}`] : []), ...(weapon.dieOverride ? [`damageDie:${weapon.dieOverride}`] : []),
          // Task H1: the tags of the selected v2 options whose source reads them (the weapon damage roll's tags are otherwise v1's).
          ...damageOptionTags()].join(',') } : {}),
        ...(combos() > 0 || v2Outgoing().some(s => s.matchingDice) || staged?.rerollBelow !== undefined || damagePool(weapon, pools)?.maximumOnes || weaponRules ? { damageRules: {
          ...(v2Outgoing().some(s => s.matchingDice) ? { matchingDice: true } : {}),
          ...(combos() > 0 ? { comboDie: comboDie(c) } : {}),
          ...(damagePool(weapon, pools)?.maximumOnes ? { maximumOnes: true, ...damagePool(weapon, pools)?.maximumOnesLabel
            ? { maximumOnesLabel: damagePool(weapon, pools)!.maximumOnesLabel } : {} } : {}),
          ...(weaponRules ? { weaponRules: { ...weaponRules, rollSource: ruleSource } } : {}),
          // The v2 options' value, evaluated when they were staged (task I4b).
          ...(staged?.rerollBelow !== undefined ? { rerollBelow: staged.rerollBelow,
            // Task TX3c: the host's reroll note is labelled by the option that set the value (its `texts.name`).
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
          ...(e && !targets.includes('companion') ? [EXPERIENCE_ROLL_TAG] : []),
          ...selectedOptionTags(staged),
          ...(v2Outgoing().some(s => s.proficiency)
            ? [`proficiency:${v2Outgoing().reduce((n, s) => n + (s.proficiency ?? 0), 0)}`] : []),
          ...(v2Outgoing().some(s => s.damageDie)
            ? [`damageDie:${Math.max(...v2Outgoing().map(s => s.damageDie ?? 0))}`] : []),
          ...(staged?.linkedDamage !== undefined ? [`linkedDamage:${staged.linkedDamage}`] : [])].join(','),
        expression: dualityExpression(total, rolledAdvantage, hopeDie, fearDie, advantageDie, disadvantageDie)
          + b.dice.map(signedDice).join(''),
        kind: 'duality',
        ...(fold?.difficulty === undefined ? {} : { difficulty: fold.difficulty }),
        contributions: [
          // Task TX2c: the shared roll.breakdown texts; the host finds the advantage die by the same roll.breakdown.advantage text.
          { label: sharedText('roll.breakdown.hopeDie'), expression: `1d${hopeDie}` },
          { label: sharedText('roll.breakdown.fearDie'), expression: `1d${fearDie}` },
          ...(rolledAdvantage === 0 ? [] : [{ label: sharedText(rolledAdvantage === 1 ? 'roll.breakdown.advantage' : 'roll.breakdown.disadvantage'),
            expression: rolledAdvantage === 1 ? `1d${advantageDie}` : `-1d${disadvantageDie}` }]),
          ...(requestedAdvantage !== actualAdvantage ? [{ label: sharedText('roll.breakdown.disadvantageIgnored'), expression: '0',
            notes: ignored.map(name => ({ label: name, impact: sharedText('roll.breakdown.disadvantageNotRolled') })) }] : []),
          ...currentTrait(),
          ...b.contributions,
          ...(e ? [{ label: experienceLabelText(e.name, targets.includes('companion'), replacement.length > 0).slice(0, 120), expression: String(expMod) }] : []),
          ...(refund ? [refund.contribution] : []),
        ],
      };
      if (staged) addRollParts(request, staged.modifier.separate);
      if (!weapon && v2Helpers.length) addHelperDice(c, request, v2Helpers, actualAdvantage === 1, staged?.modifier.merged ?? []);
      // Nothing host-bound comes before the dice: the roll is sent first, and the v2 options (and the v2 action
      // this dialog belongs to) commit afterwards. Their roll changes are already folded in from the staged state. The roll's
      // automatic after-roll triggers wait for that commit, so they start from the committed sheet.
      if (panel && staged) panel.holdTriggers(new Promise<void>(settle => { settleV2 = settle; }));
      const result = onRoll(request);
      const sent = typeof result === 'boolean' ? result : await result;
      if (sent) {
        // The Experience is paid once the roll was sent (unless its cost was refunded); the v2 options commit below.
        if (e && !refund?.refunded) payExperience(c, replacement);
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
            // The v2 action goes on with the roll in chat whatever its options did, and commits in the background.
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
    finally { settleV2?.(); setSending(false); if (closeOnFailure) close(); }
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
      bonus = rollBonus(c, currentTargets(), actionWeapon, false, v2?.rollInput?.(currentTargets()));
      optionFieldset.replaceChildren(el('legend', {}, sharedText('rollDialog.optionsLegend')));
      optionFieldset.hidden = true;
      optionContainer.hidden = optionFieldset.hidden;
      optionContainer.scrollTop = 0;
      mountV2();
      applied.textContent = appliedText();
      applied.hidden = bonus.names.length === 0;
      showBonusProblems();
      heading.textContent = sharedText('rollDialog.heading', { label, modifier: signed(mod + bonus.value) });
      suggest();
      update();
    });
    return button;
  });
  backdrop.addEventListener('click', (ev) => { if (ev.target === backdrop) close(); });
  backdrop.append(
    el(
      'div', { class: 'dh-rolldlg dh-option-rolldlg' },
      heading,
      applied,
      bonusProblems,
      ...(weapon ? [el('label', { class: 'dh-roll-option' }, crit, el('span', {}, sharedText('rollDialog.critical')))] : [
        el('div', { class: 'muted' }, sharedText('rollDialog.dualityHint')),
        ownAdvantageRow,
        el('div', { class: 'dh-adv-row' }, el('span', {}, sharedText('rollDialog.rollWith')), adv),
        ...(canChooseReaction ? [el('div', { class: 'dh-adv-row' }, el('span', {}, sharedText('rollDialog.rollType')),
          el('div', { class: 'dh-adv dh-roll-type', role: 'group', ariaLabel: sharedText('rollDialog.rollType') }, ...modeButtons))] : []),
        el('label', { class: 'dh-roll-field' }, experienceLabel, exp),
      ]),
      ...(weapon ? [damageTypeField] : []),
      optionContainer,
      preview,
      error,
      el('div', { class: 'acts' }, cancel, go),
    ),
  );
  document.addEventListener('keydown', onKey);
  (host.ownerDocument.body).append(backdrop);
  update();
  go.focus();
}
