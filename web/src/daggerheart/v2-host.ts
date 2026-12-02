// Online Play wiring of the sheet's automation v2 commit path (backlog task F1): every commit request becomes one atomic host
// batch (G1) that also posts the request's chat reports, and the party is offered to v2 target selection.
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Host batch transactions (G1)" and "Sheet UI surfaces".

import type { CommittedSheetState } from '../api';
import { confirmDialog, noticeDialog } from '../dialogs';
import { hostCommit } from '../automation-v2/batch';
import type { PartyMember } from '../automation-v2/runtime';
import type { Actor } from '../protocol';
import type { SheetSave } from './persist';
import type { SheetViewOptions } from './view';

/**
 * Sheet options that commit v2 runs of character `actorId` through the host. `save` is the sheet's synchronizer (pending edits
 * are saved before a batch, and the committed sheet is shown after it or after a conflict). The party is every other active
 * player character; `connected` tells whether its player is online.
 */
export function v2HostSheetOptions(actorId: string, save: () => SheetSave | undefined, actors: () => readonly Actor[],
  connected: (playerId: string) => boolean): Pick<SheetViewOptions, 'onV2Commit' | 'v2CommitReports' | 'v2Party' | 'v2WatchSaves'> {
  const party = (): PartyMember[] => actors().filter(actor => !actor.disabled && actor.id !== actorId && !!actor.ownerId)
    .map(actor => ({ id: actor.id, name: actor.name, connected: connected(actor.ownerId) }));
  return {
    v2Party: party,
    v2CommitReports: true,
    // Task G3h: the sheet's browser-run watch rules run after each saved local change (the host runs its own, `isHostWatch`).
    v2WatchSaves: listener => save()?.onSaved?.(listener),
    onV2Commit: hostCommit({
      actors: () => ({ self: actorId, ...Object.fromEntries(party().map(member => [member.id, member.id])) }),
      prepare: async () => { await save()?.flush(); },
      refresh: async state => {
        const sheet = save();
        if (sheet && !(state && sheet.accept(state as CommittedSheetState))) await sheet.refresh();
      },
      notify: async (message, title) => { await noticeDialog(message, title); },
      confirm: (message, title) => confirmDialog(message, title, 'Send again'),
    }),
  };
}
