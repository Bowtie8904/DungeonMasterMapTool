// The options a host passes to renderSheetView, and SheetCore, the part of a rendered sheet's context that the roll and
// dialog helpers need (SheetCtx in context.ts adds the view state and the page helpers).
import type { CharacterSheet } from '../data';
import type { RollSource } from '../../protocol';
import type { HelpAllyRequest } from '../help-ally';
import type { DeathMove, DeathMoveExtras, DeathOptions } from '../death';
import type { SharedEntry } from '../../shared-cards';
import type { CardPreferences } from '../card-preferences';
import type { SheetCommit } from '../automation/surfaces';
import type { PartyMember } from '../../automation/runtime';
import type { AutomationSheetOptions } from './automation-context';
import type { RollRequest, SheetBus } from './sheet-bus';

export interface SheetViewOptions {
  onHelpAlly?: (targetActorId: string, help: HelpAllyRequest) => Promise<void>;
  /** Hidden windows retain their live model and dialog handlers without building sheet DOM. */
  visible?: () => boolean;
  gmFear?: () => number;
  character: CharacterSheet;
  readOnly?: () => boolean;
  cardPreferences?: CardPreferences;
  artwork?: string;
  /** Sends a roll to the shared roll log; returns false when it could not be sent. */
  onRoll: (roll: RollRequest) => boolean | Promise<boolean>;
  onRest?: (rest: NonNullable<import('../../api').FeatureRequest['rest']>,
    rebase?: (sheet: CharacterSheet) => NonNullable<import('../../api').FeatureRequest['rest']>) => Promise<void>;
  restActors?: () => import('../../protocol').Actor[];
  /** The character's potion in progress (Online Play map state `potionProjects`). */
  potionProject?: () => import('../potion-recipe').PotionProject | undefined;
  /** The current value of a countdown, or undefined when it is gone. */
  potionCountdownValue?: (countdownId: string) => number | undefined;
  /** The host's check of a potion's name and effects. */
  checkPotion?: (brew: import('../potion-recipe').PotionBrew) => Promise<import('../potion-recipe').PotionCheck>;
  /** The host's Tag Team Rolls of this character (Online Play); without it the header's Tag Team button is unavailable. */
  tagTeam?: SheetTagTeam;
  /**
   * Posts a short message (action results) to the shared chat. A rest report carries its short-rest dice (`restDice`) and the
   * items its lines name (`reportItems`, which the host turns into the message's item links).
   */
  onLog?: (text: string, rollSource?: RollSource, restDice?: import('../rest').RestDie[], incomingDamage?: boolean,
    reportItems?: import('../rest').RestReportItem[]) => void;
  onDamageTaken?: (severity: number) => Promise<void>;
  onIncomingDamage?: (damage: NonNullable<import('../../api').FeatureRequest['incomingDamage']>,
    rebase?: (sheet: CharacterSheet) => NonNullable<import('../../api').FeatureRequest['incomingDamage']>) => Promise<void>;
  onDeathMove?: (move: DeathMove, extras?: DeathMoveExtras) => Promise<void>;
  onDeathOptions?: () => Promise<DeathOptions>;
  actorId?: string;
  onShare?: (entry: SharedEntry, offerQuantity?: number) => void;
  onPrepareShare?: () => Promise<void>;
  /** Opens the campaign's party inventory (a player's sheet in Online Play); without it the Loot page has no party button. */
  onOpenPartyInventory?: () => void;
  bus?: SheetBus;
  /** Called after anything on the sheet may have changed (the host debounces and saves). */
  onChange?: () => void;
  onImport?: (character: CharacterSheet, portrait?: string) => Promise<string | void>;
  /** Receives a compact Evasion and traits strip after every render (the floating window shows it on its minimised bar). */
  onMiniStrip?: (strip: HTMLElement | null) => void;
  miniVisible?: () => boolean;
  quickAccessVisible?: () => boolean;
  onQuickAccess?: (content: HTMLElement | null) => void;
  onEditControl?: (control: HTMLElement) => void;
  /**
   * Applies staged automation results (Online Play: `hostCommit`, one atomic host batch per request). Without it the
   * sheet shows an in-app notice instead and applies nothing.
   */
  onCommit?: SheetCommit;
  /** `onCommit` posts each request's chat reports itself, with the commit; the sheet then does not log them. */
  commitPostsReports?: boolean;
  /** The portrait, player colour and ownership of an actor by ID, which the character pickers show. */
  identities?: import('../game-choice').CharacterIdentities;
  /** The party `selectTargets` steps offer beside this character. */
  partyMembers?: () => readonly PartyMember[];
  /** Snapshots of the party members a workflow can act on (their host-linked copies), by actor ID. */
  partyActors?: () => Record<string, import('../../automation/evaluate').ActorSnapshot>;
  /** This character's spent limited uses as its host-linked copy lists them (a `restoreUse` offers them). */
  selfSpentUses?: () => readonly import('../../automation/schema').SpentUse[];
  /**
   * Registers the listener the sheet's synchronizer calls after each saved local change with the sheet as it was before
   * (the sheet runs its browser-run watch rules from it, `runWatchRules`). Without it no browser watch rule runs.
   */
  watchSaves?: (listener: (previous: CharacterSheet) => void) => void;
  /** The token conditions the Effects tab toggles (Online Play). Without it the tab shows no condition toggles. */
  conditions?: SheetConditions;
}

/** The Tag Team requests of a sheet's character, sent to the host after the sheet is saved. */
export interface SheetTagTeam {
  /** The host's options for a new Tag Team (`GET /api/tag-team/options`). */
  options(): Promise<import('../../api').TagTeamOptions>;
  /** Starts a Tag Team with `partners` the `way` way; throws the host's message when it did not start. */
  start(way: string, partners: string[]): Promise<void>;
  /** Whether the character already takes part in a running Tag Team (map state `tagTeams`). */
  busy(): boolean;
}

/** The conditions of the character's tokens on the current map, set with the same command as the token menu. */
export interface SheetConditions {
  /** Whether the character has a token on the current map; the toggles need one. */
  hasToken(): boolean;
  /** Whether one of those tokens has the condition of this type. */
  active(type: string): boolean;
  /** Turns a built-in condition on or off on each of those tokens. */
  toggle(type: string, enabled: boolean): void;
  /** Opens the token menu's custom condition dialog for those tokens. */
  addCustom(): void;
}

/** What the roll and dialog helpers of a rendered sheet work with. */
export interface SheetCore {
  /** The character the sheet shows and edits in place. */
  readonly c: CharacterSheet;
  readonly opts: SheetViewOptions;
  /** The sheet's root element, which dialogs opened from the sheet attach to. */
  readonly root: HTMLElement;
  /** The automation options of this sheet (commit path, roll performers, read-only state). */
  readonly v2: AutomationSheetOptions;
  /** Rebuilds the sheet; `save` (default true) also reports a change to the host. */
  render(save?: boolean): void;
}
