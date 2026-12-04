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
  /** Posts a short message (action results) to the shared chat. */
  onLog?: (text: string, rollSource?: RollSource, restDice?: import('../rest').RestDie[], incomingDamage?: boolean) => void;
  onDamageTaken?: (severity: number) => Promise<void>;
  onIncomingDamage?: (damage: NonNullable<import('../../api').FeatureRequest['incomingDamage']>,
    rebase?: (sheet: CharacterSheet) => NonNullable<import('../../api').FeatureRequest['incomingDamage']>) => Promise<void>;
  onDeathMove?: (move: DeathMove, extras?: DeathMoveExtras) => Promise<void>;
  onDeathOptions?: () => Promise<DeathOptions>;
  actorId?: string;
  onShare?: (entry: SharedEntry, offerQuantity?: number) => void;
  onPrepareShare?: () => Promise<void>;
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
   * Applies staged automation v2 results (Online Play: `hostCommit`, one atomic host batch per request). Without it the
   * sheet shows an in-app notice instead and applies nothing.
   */
  onCommit?: SheetCommit;
  /** `onCommit` posts each request's chat reports itself, with the commit; the sheet then does not log them. */
  commitPostsReports?: boolean;
  /** The party v2 `selectTargets` steps offer beside this character. */
  partyMembers?: () => readonly PartyMember[];
  /** Snapshots of the party members a v2 workflow can act on (their host-linked copies), by actor ID. */
  partyActors?: () => Record<string, import('../../automation/evaluate').ActorSnapshot>;
  /** This character's spent limited uses as its host-linked copy lists them (a v2 `restoreUse` offers them). */
  selfSpentUses?: () => readonly import('../../automation/schema').SpentUse[];
  /**
   * Registers the listener the sheet's synchronizer calls after each saved local change with the sheet as it was before
   * (the sheet runs its browser-run watch rules from it, `runWatchRules`). Without it no browser watch rule runs.
   */
  watchSaves?: (listener: (previous: CharacterSheet) => void) => void;
}

/** What the roll and dialog helpers of a rendered sheet work with. */
export interface SheetCore {
  /** The character the sheet shows and edits in place. */
  readonly c: CharacterSheet;
  readonly opts: SheetViewOptions;
  /** The sheet's root element, which dialogs opened from the sheet attach to. */
  readonly root: HTMLElement;
  /** The automation v2 options of this sheet (commit path, roll performers, read-only state). */
  readonly v2: AutomationSheetOptions;
  /** Rebuilds the sheet; `save` (default true) also reports a change to the host. */
  render(save?: boolean): void;
}
