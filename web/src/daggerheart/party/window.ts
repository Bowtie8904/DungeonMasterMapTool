// The player's party inventory window: one floating window per page (the map page, a pop-out sheet), opened from a
// sheet's Loot page. It loads the party inventory each time it opens, follows the host's change messages while open,
// takes entries into the player's characters and accepts sheet rows dropped on it.
import type { SharedEntry } from '../../shared-cards';
import { sharedText } from '../text-catalog';
import { ToolWindow } from '../window';
import { PartyModel } from './model';
import { acceptInventoryDrops, putDropped, takeEntry, type PartyTransferHost } from './transfers';
import { renderPartyView } from './view';

/** What the party window needs from its page. */
export interface PartyWindowHost extends PartyTransferHost {
  /** Posts a party entry as a chat card; throws when it could not be posted. */
  share(entry: SharedEntry): Promise<void>;
  /** Adds the window to the page. */
  mount(element: HTMLElement): void;
}

export class PartyWindow {
  readonly model: PartyModel;
  private window?: ToolWindow;

  constructor(private readonly host: PartyWindowHost) {
    this.model = new PartyModel(text => host.toast(text));
  }

  get isOpen(): boolean {
    return this.window?.isOpen === true;
  }

  /** Opens the window (created on first use) and loads the current party inventory. */
  open(): void {
    if (!this.window) {
      this.window = this.create();
      this.host.mount(this.window.element);
    }
    this.window.setOpen(true);
    void this.model.load().catch((error: Error) => this.host.toast(error.message));
  }

  /** The host changed the party inventory (`partyInventory` message); an open window loads the new revision. */
  revisionChanged(revision: number): void {
    if (this.isOpen) this.model.revisionChanged(revision);
  }

  private create(): ToolWindow {
    const report = (error: Error) => this.host.toast(error.message);
    const view = renderPartyView(this.model, {
      dm: false,
      share: entry => { void this.model.flush().then(() => this.host.share(entry)).catch(report); },
      take: entry => { void takeEntry(this.model, this.host, entry).catch(report); },
    });
    acceptInventoryDrops(view, drop => putDropped(this.model, this.host, drop), text => this.host.toast(text));
    return new ToolWindow(sharedText('party.title'), view, open => {
      if (!open) void this.model.flush().catch(() => {});
    }, 'party-win');
  }
}
