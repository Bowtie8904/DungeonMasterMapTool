import { applyLinkedActors, type LinkedActors } from '../../daggerheart/online-sheet-options';
import type { SheetHandle } from '../sheet-host';
import type { MessageHandlerGroup } from '../message-router';

/** What the sheet and catalog messages need from the App shell. */
export interface SheetHandlersHost {
  readonly sheets: {
    readonly linkedActors: LinkedActors;
    readonly handles: ReadonlyMap<string, SheetHandle>;
    refreshInventoryRarities(): void;
  };
  readonly compendium: { reload(): Promise<void> };
  /** The party inventory window, which loads a newer revision while it is open. */
  readonly party: { revisionChanged(revision: number): void };
  toast(text: string): void;
}

/** Character sheets changed on the host, the party's linked sheets, the party inventory, and catalog changes. */
export function sheetHandlers(app: SheetHandlersHost) {
  const report = (error: Error) => app.toast(error.message);
  return {
    linkedActors: msg => applyLinkedActors(app.sheets.linkedActors, msg),
    partyInventory: msg => app.party.revisionChanged(msg.revision),
    sheetChanged: msg => {
      const handle = app.sheets.handles.get(msg.actorId);
      if (handle) void handle.save.refresh(msg.version).catch(report);
    },
    // A changed catalog can change every sheet: saved local edits are flushed before each sheet reloads.
    catalogChanged: () => {
      void app.compendium.reload().catch(report);
      app.sheets.refreshInventoryRarities();
      for (const handle of app.sheets.handles.values())
        void handle.save.flush().then(() => handle.save.refresh()).catch(report);
    },
  } satisfies MessageHandlerGroup;
}
