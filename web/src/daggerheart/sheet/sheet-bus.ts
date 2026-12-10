// The contract between a rendered character sheet and the rest of the page: the roll request a sheet sends, the SheetBus
// through which chat cards, the compendium and keyboard shortcuts reach an open sheet, and the result types of the bus's
// automation hooks. This module holds types and the bus only, so that the chat and API code can use them without
// importing the sheet view.
import type { AdvantageDie, TraitName } from '../data';
import type { DamageType } from '../damage';
import type { ChatMessage, RollContribution, RollMessage, RollSource, ServerMessage, SpellDamageSpec, UsedRollOption } from '../../protocol';
import type { RollRewardBonus, RollRuleView } from '../automation/surfaces';
import type { SheetRollInput } from '../sheet-roll-event';
import type { ChatButtonStyle } from '../../automation/schema';

export interface RollRequest {
  helpAdvantage?: boolean;
  /**
   * The contributions of the helpers' dice (and the help effects' other contributions) and the help effects' source keys.
   * The host keeps only the highest of the roll's single advantage dice among them and its own "Advantage" die, and records the help on
   * the roll (`RollMessage.helpAlly`).
   */
  advantagePool?: { labels: string[]; sourceKeys: string[] };
  hostOptions?: Array<{ key: string; id: string; trait?: TraitName; helpAllyDie?: AdvantageDie }>;
  hostAction?: { key: string; id: string; amount?: number };
  deathrun?: { effectId: string; count: number };
  deathrunRemove?: number;
  weaponDamage?: { proficiency: number; proficiencyBonus: number; maximizeDie?: number; multiplier: number; options: Array<{ key: string; id: string }>;
    /** The selected options' source instance keys and rule IDs, whose outgoingDamage settings the host reads. */
    v2Options?: Array<{ source: string; rule: string }> };
  damageRules?: { comboDie?: number; maximumOnes?: boolean; rerollBelow?: number; matchingDice?: boolean;
    /** The labels of the host's maximum-ones and reroll-below breakdown notes (the sources that set them). */
    maximumOnesLabel?: string; rerollBelowLabel?: string;
    weaponRules?: { onesAs?: number; onesBonus?: number; explode?: 'once' | 'repeat'; label?: string; rollSource?: RollSource } };
  label: string;
  expression: string;
  kind?: 'duality';
  difficulty?: number;
  contributions?: RollContribution[];
  rollSource?: RollSource;
  /** The roll options used on this roll, which its chat card lists (`RollMessage.usedOptions`). */
  usedOptions?: UsedRollOption[];
  /** A line the host shows on the roll's card under the source's name; `{result}` becomes the total (automation). */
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
export type RollUpdate = Extract<ServerMessage, { type: 'rollUpdate' }>;

/** A half-Proficiency weapon damage roll for an action (a `requestDamage {halfProficiency}`). */
export interface WeaponDamageAction {
  submit: (request: RollRequest) => Promise<boolean>;
}

/** A roll this sheet sent, with the request and the roll input its after-roll triggers rebuild `event.roll` from. */
export interface SentSheetRoll {
  request: RollRequest;
  input: SheetRollInput;
}

/** A chat follow-up button of a report: its text, why it is disabled, and the run its click starts. */
export interface FollowUpButton { text: string; blocker?: string; rollSource?: RollSource;
  /** The rule's `presentation.chatButton`, which overrides the button's default style. */
  style?: ChatButtonStyle;
  run(): Promise<string> }

/** A chat report that offers benefits: its message identity and its `actionBenefits`. */
export interface ClaimMessage { id: string | number; ts: number; claims: NonNullable<ChatMessage['actionBenefits']>;
  /** The source of the inviting report, which the claim's own report names in chat. */
  rollSource?: RollSource }

/** A claim button of a chat report: why it is disabled, and the claim its click runs. */
export interface ClaimButton { blocker?: string;
  /** The claim rule's `presentation.chatButton`, which overrides the button's default style. */
  style?: ChatButtonStyle;
  /**
   * Runs and commits the claim; `claimed` once the host recorded it, else a message to show (none when the player cancelled).
   * `open` (`trigger.opens`) starts the action the claim opens on the sheet once it holds the claimed effect, and
   * resolves the message to show, if any.
   */
  run(): Promise<{ claimed: boolean; message?: string; open?: () => Promise<string> }> }

/** A die of a posted rest report (`ChatMessage.restDice`), by its position on the report. */
export interface RestReportDie { index: number; expression: string; value: number }

/** A `rest.reported` rule of the sheet offered on a rest report's die, with what blocks it now. */
export interface RestReroll { source: string; rule: string; name: string; blocker?: string;
  /** The rule's `presentation.chatButton`, which overrides the button's default style. */
  style?: ChatButtonStyle;
  /** Runs and commits the reroll; resolves "" once applied (or cancelled), else the message to show. */
  run(): Promise<string> }

/** An after-roll control for a roll's chat card, in its section. */
export interface ChatRollAction {
  section: RollRuleView['section'];
  element: HTMLElement;
  /** The control's button when its rule rolls damage (a `requestDamage` step); the Tag Team Roll panel clicks it. */
  damage?: HTMLButtonElement;
}

/** The attack a weapon damage roll belongs to: the weapon profile, a changed damage die and the rule that made the attack. */
export interface DamageAttack { profile?: string; thrown?: boolean; damageDie?: number; weaponRule?: { source: string; rule: string; effect?: string } }

/** Lets other parts of the page (chat cards, the compendium, shortcuts) reach an open sheet and have it refresh. */
export class SheetBus {
  artwork?: string;
  featureAction?: (name: string, id: string) => boolean;
  /** Opens a reaction roll of `trait`; `tags` are extra roll tags (a Group Action Roll's `groupSupport:<id>`). */
  reactionRoll?: (label: string, trait: TraitName, tags?: string[]) => boolean;
  /**
   * Opens an action roll of `trait` with extra roll `tags` and fixed breakdown `contributions` (a Group Action Roll's lead roll:
   * `groupLead:<id>` and one entry per judged supporter); it cannot be switched to a reaction roll.
   */
  actionRoll?: (label: string, trait: TraitName, tags: string[], contributions: RollContribution[]) => boolean;
  /** Opens incoming-damage mitigation without requiring a visible sheet, with `initial` damage filled in when given. */
  /** Opens the incoming-damage dialog, filled in with `initial` (`direct`: direct damage, which Armor Slots cannot reduce). */
  takeDamage?: (initial?: { damage: number; type: DamageType; direct?: true }) => boolean;
  private listeners: Array<(save?: boolean) => void> = [];
  /** Recently sent rolls by ref with their original identity details. */
  readonly sent = new Map<string, SentSheetRoll>();
  recordSent(ref: string, roll: SentSheetRoll): void {
    this.sent.set(ref, roll);
    if (this.sent.size > 60) this.sent.delete(this.sent.keys().next().value!);
  }
  /** Opens the damage dialog for an equipped weapon; set by the rendered sheet. */
  damage?: (weapon: string, critical?: boolean, attackFear?: number, proficiencyBonus?: number, linkedBonus?: number, action?: WeaponDamageAction, outcome?: 'hope' | 'fear' | 'critical', attack?: DamageAttack, linkedSource?: RollSource) => boolean;
  /** Opens the damage dialog for a spell; onSent runs once the roll was sent. */
  spellDamage?: (label: string, spec: SpellDamageSpec, critical: boolean, onSent: () => void, rollSource?: RollSource) => boolean;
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
    if (m) this.rollPosted?.(m);
  }
  private rollUpdateWatchers = new Set<(update: RollUpdate) => void>();
  /** Calls `listener` with each host update of a roll in chat. Returns an unsubscribe. */
  watchRollUpdates(listener: (update: RollUpdate) => void): () => void {
    this.rollUpdateWatchers.add(listener);
    return () => { this.rollUpdateWatchers.delete(listener); };
  }
  /** Delivers a host update of a roll in chat (its changed dice, total, outcome or claims). */
  deliverRollUpdate(update: RollUpdate): void {
    [...this.rollUpdateWatchers].forEach(listener => listener(update));
  }
  /** Automation after-roll controls for this sheet's own roll in chat; set by the rendered sheet. */
  rollActions?: (m: RollMessage, viewerPlayer?: string) => Promise<ChatRollAction[]>;
  /** A chat follow-up button of a report; set by the rendered sheet. */
  chatFollowUp?: (source: string, rule: string) => Promise<FollowUpButton | undefined>;
  /** Actions this sheet offers on another character's incoming-damage report; set by the rendered sheet. */
  allyDamageReactions?: () => Promise<Array<FollowUpButton & { key: string }>>;
  /** Automation roll reward bonuses of this sheet for its own roll in chat; set by the rendered sheet. */
  chatRollReward?: (m: RollMessage) => RollRewardBonus;
  /** A claim of a chat report's benefit for this sheet's character; set by the rendered sheet. */
  chatClaim?: (message: ClaimMessage, option: string) => Promise<ClaimButton | undefined>;
  /** This sheet's rerolls (`rest.reported` rules) of a die of a posted rest report; set by the rendered sheet. */
  restRerolls?: (message: { id: string | number; ts: number }, die: RestReportDie) => Promise<RestReroll[]>;
  /** Runs automatic after-roll triggers once this sheet's own roll is posted; set by the rendered sheet. */
  rollPosted?: (m: RollMessage) => void;
}
