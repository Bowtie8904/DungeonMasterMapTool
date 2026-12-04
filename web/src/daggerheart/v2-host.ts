// Online Play wiring of the sheet's automation v2 commit path (backlog task F1): every commit request becomes one atomic host
// batch (G1) that also posts the request's chat reports, and the party is offered to v2 target selection.
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Host batch transactions (G1)" and "Sheet UI surfaces".

import type { CommittedSheetState } from '../api';
import { confirmDialog, noticeDialog } from '../dialogs';
import { hostCommit } from '../automation-v2/batch';
import type { PartyMember } from '../automation-v2/runtime';
import { linkedActorSnapshot } from '../automation-v2/dispatch';
import { sheetlessActor } from '../automation-v2/evaluate';
import type { Actor, LinkedActor, LinkedActorsMessage } from '../protocol';
import type { SheetSave } from './persist';
import type { SheetViewOptions } from './sheet/options';

/** Task K7: this client's host-linked copies of the party members' sheets, by actor ID. */
export type LinkedActors = Map<string, LinkedActor>;

/** Applies a `linkedActors` message to the client's copies. */
export function applyLinkedActors(linked: LinkedActors, message: LinkedActorsMessage): void {
  if (message.full) linked.clear();
  for (const id of message.removed ?? []) linked.delete(id);
  for (const actor of message.actors ?? []) linked.set(actor.id, actor);
}

/**
 * Sheet options that commit v2 runs of character `actorId` through the host. `save` is the sheet's synchronizer (pending edits
 * are saved before a batch, and the committed sheet is shown after it or after a conflict). The party is every other active
 * player character; `connected` tells whether its player is online.
 */
export function v2HostSheetOptions(actorId: string, save: () => SheetSave | undefined, actors: () => readonly Actor[],
  connected: (playerId: string) => boolean, linked?: LinkedActors): Pick<SheetViewOptions, 'onV2Commit' | 'v2CommitReports' | 'v2Party' | 'v2WatchSaves' | 'v2Actors' | 'v2SelfUses'> {
  const party = (): PartyMember[] => actors().filter(actor => !actor.disabled && actor.id !== actorId && !!actor.ownerId)
    .map(actor => ({ id: actor.id, name: actor.name, connected: connected(actor.ownerId) }));
  // Task K8: every other active actor, NPC tokens included; those without a host-linked copy are known by identity only
  // (`sheetless`, offered by `selectTargets from: "anyActor"` alone, as v1's anyActor picker lists the campaign's actors).
  const others = () => actors().filter(actor => !actor.disabled && actor.id !== actorId);
  return {
    v2Party: party,
    // Task K7: the party members a workflow can act on, staged from their host-linked copies.
    ...linked && { v2Actors: () => ({ ...Object.fromEntries(others().map(actor => [actor.id, sheetlessActor(actor.id, actor.name)])),
      ...Object.fromEntries(party().flatMap(member => {
        const copy = linked.get(member.id);
        return copy ? [[member.id, { ...linkedActorSnapshot(copy), name: member.name, connected: member.connected }]] : [];
      })) }) },
    // Task Z5: the character's own spent limited uses, as the host lists them in its copy.
    ...linked && { v2SelfUses: () => linked.get(actorId)?.spentUses ?? [] },
    v2CommitReports: true,
    // Task G3h: the sheet's browser-run watch rules run after each saved local change (the host runs its own, `isHostWatch`).
    v2WatchSaves: listener => save()?.onSaved?.(listener),
    onV2Commit: hostCommit({
      actors: () => ({ self: actorId, ...Object.fromEntries(others().map(actor => [actor.id, actor.id])) }),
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
