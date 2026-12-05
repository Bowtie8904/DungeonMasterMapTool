// SheetCtx: everything the parts of one rendered character sheet share. renderSheetView (view.ts) creates it once per
// sheet; the page, header and control builders take it as their first argument instead of a long parameter list.
import { awaitsRetainedAncestryFeature } from '../ancestry-swap';
import type { DomainCardView } from '../../api';
import type { CardPreferenceState } from '../card-preferences';
import type { CharacterSheet, DomainCard } from '../data';
import type { SheetDialogs } from './dialogs';
import type { SheetLayout } from './layout';
import type { SheetCore } from './options';
import type { SheetRolls } from './rolls';

/** The sheet's tab pages. */
export type Page = 'char' | 'companion' | 'beastform' | 'equip' | 'loot' | 'cards' | 'effects' | 'bg';

/** View state of one rendered sheet that survives its rebuilds (the character itself lives in `SheetCtx.c`). */
export interface SheetViewState {
  page: Page;
  /** Edit mode as the player switched it; `SheetCtx.canEdit` also checks that the sheet is not read-only. */
  editMode: boolean;
  /** Why the last character image change failed, shown under the portrait until the next try. */
  portraitError: string;
  /** The pronouns beside the name in the header, which the background page updates while the player types. */
  pronounsDisplay?: HTMLElement;
  inventoryQuery: { equipment: string; loot: string };
  /** Loot rows whose description is expanded (`<name>\n<note>`). */
  expandedDescriptions: Set<string>;
  /** Quick Access entries whose description is expanded, by favorite key. */
  expandedQuickDescriptions: Set<string>;
  featureView: DomainCardView;
  featureQuery: string;
  expandedFeatures: Set<string>;
  /** The Character page's content element, rebuilt alone when the feature view changes. */
  featurePage?: HTMLElement;
  cardQuery: { loadout: string; vault: string };
  expandedCards: Set<string>;
  cardState: CardPreferenceState;
  /** The Domain Cards page's content element, rebuilt alone when the card view or its preference changes. */
  cardPage?: HTMLElement;
  /** The domain card being dragged between loadout and vault. */
  draggedCard: { card: DomainCard; fromLoadout: boolean } | null;
  /** Re-evaluate the rendered automation rows without rebuilding the sheet; reset on every rebuild. */
  actionRefreshers: Array<() => void>;
}

export interface SheetCtx extends SheetCore {
  readonly state: SheetViewState;
  readonly layout: SheetLayout;
  readonly rolls: SheetRolls;
  readonly dialogs: SheetDialogs;
  /** Edit mode is on and the sheet is not read-only. */
  canEdit(): boolean;
  /** The host shows the sheet read-only (a disabled character, a DM view without control). */
  readOnly(): boolean;
}

export function initialViewState(): SheetViewState {
  return {
    page: 'char', editMode: false, portraitError: '',
    inventoryQuery: { equipment: '', loot: '' }, expandedDescriptions: new Set(), expandedQuickDescriptions: new Set(),
    featureView: 'card', featureQuery: '', expandedFeatures: new Set(),
    cardQuery: { loadout: '', vault: '' }, expandedCards: new Set(), cardState: { view: 'card', pending: false, error: '' },
    draggedCard: null, actionRefreshers: [],
  };
}

/** Character creation is finished, and a transformation that swaps the ancestry chose the ancestry feature it retains. */
export function sheetReady(c: CharacterSheet): boolean {
  return c.mancer?.done !== false && !awaitsRetainedAncestryFeature(c);
}

/** The pronouns of the background page, else the ones chosen at creation. */
export function displayedPronouns(c: CharacterSheet): string {
  return c.description.Pronouns?.trim() ? c.description.Pronouns : c.pronouns;
}

/** The pronouns as the header shows them after the name. */
export const pronounsText = (value: string) => value.trim() ? ` (${value})` : '';
