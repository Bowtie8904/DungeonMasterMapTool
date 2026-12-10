// Online Play wiring of the sheet's automation commit path: every commit request becomes one atomic host
// batch that also posts the request's chat reports, and the party is offered to target selection.
// Contract: docs/AUTOMATION_V2_SCHEMA.md, "Host batch transactions" and "Sheet UI surfaces".

import { checkPotion, tagTeamAction, tagTeamOptions, type CommittedSheetState } from '../api';
import { confirmDialog, noticeDialog } from '../dialogs';
import { hostCommit } from './automation/batch';
import type { PartyMember } from '../automation/runtime';
import { linkedActorSnapshot } from './automation/dispatch';
import { sheetlessActor } from '../automation/evaluate';
import type { Actor, GameState, LinkedActor, LinkedActorsMessage, TagTeam } from '../protocol';
import type { SheetSave } from './persist';
import type { SheetTagTeam, SheetViewOptions } from './sheet/options';
import { inTagTeam } from './tag-team-state';
import { sharedText } from './text-catalog';
import type { CharacterIdentities } from './game-choice';

/** This login's player and the roster's player colours, which the character pickers show. */
export interface PickerPlayers { playerId(): string; color(playerId: string): string | undefined }

/**
 * The portrait, owning player's colour and ownership of the actors, which the character pickers show. The colour is the
 * roster's for a connected player, else the one the actor carries: the roster lists only players with an open connection.
 */
export function actorIdentities(actors: () => readonly Actor[], players?: PickerPlayers): CharacterIdentities {
  return actorId => {
    const actor = actors().find(item => item.id === actorId);
    if (!actor) return undefined;
    const color = actor.ownerId ? players?.color(actor.ownerId) ?? actor.ownerColor : undefined;
    return { ...actor.artwork && { image: actor.artwork }, ...color && { color },
      ...!!actor.ownerId && actor.ownerId === players?.playerId() && { mine: true } };
  };
}

/**
 * Brewing potions for character `actorId` (Online Play): its potion in progress and that countdown's value from the map state,
 * and the host's name check of a potion to brew.
 */
export function potionSheetOptions(actorId: string, state: () => GameState | null | undefined):
  Pick<SheetViewOptions, 'potionProject' | 'potionCountdownValue' | 'checkPotion'> {
  return {
    potionProject: () => state()?.potionProjects?.find(project => project.actorId === actorId),
    potionCountdownValue: countdownId => state()?.countdowns?.find(countdown => countdown.id === countdownId)?.value,
    checkPotion,
  };
}

/**
 * The Tag Team requests of character `actorId` (Online Play): the sheet is saved before each (the host changes its Hope), a start
 * needs the connection (`connected`), and `teams` are the running Tag Teams of the map state.
 */
export function tagTeamSheetOption(actorId: string, save: () => SheetSave | undefined, connected: () => boolean,
  teams: () => readonly TagTeam[] | undefined): SheetTagTeam {
  return {
    options: async () => {
      await save()?.flush();
      return tagTeamOptions(actorId);
    },
    start: async (way, partners) => {
      if (!connected()) throw new Error(sharedText('tagTeam.dialog.notConnected'));
      await save()?.flush();
      await tagTeamAction({ actorId, action: 'start', way, partners });
    },
    busy: () => inTagTeam(teams(), actorId),
  };
}

/** This client's host-linked copies of the party members' sheets, by actor ID. */
export type LinkedActors = Map<string, LinkedActor>;

/** Applies a `linkedActors` message to the client's copies. */
export function applyLinkedActors(linked: LinkedActors, message: LinkedActorsMessage): void {
  if (message.full) linked.clear();
  for (const id of message.removed ?? []) linked.delete(id);
  for (const actor of message.actors ?? []) linked.set(actor.id, actor);
}

/**
 * Sheet options that commit runs of character `actorId` through the host. `save` is the sheet's synchronizer (pending edits
 * are saved before a batch, and the committed sheet is shown after it or after a conflict). The party is every other active
 * player character; `connected` tells whether its player is online. `players` gives the character pickers this login's player
 * and the player colours (`identities`).
 */
export function hostSheetOptions(actorId: string, save: () => SheetSave | undefined, actors: () => readonly Actor[],
  connected: (playerId: string) => boolean, linked?: LinkedActors, players?: PickerPlayers):
  Pick<SheetViewOptions, 'onCommit' | 'commitPostsReports' | 'partyMembers' | 'watchSaves' | 'partyActors' | 'selfSpentUses' | 'identities'> {
  const party = (): PartyMember[] => actors().filter(actor => !actor.disabled && actor.id !== actorId && !!actor.ownerId)
    .map(actor => ({ id: actor.id, name: actor.name, connected: connected(actor.ownerId) }));
  // Every other active actor, NPC tokens included; those without a host-linked copy are known by identity only
  // (`sheetless`, offered by `selectTargets from: "anyActor"` alone).
  const others = () => actors().filter(actor => !actor.disabled && actor.id !== actorId);
  return {
    partyMembers: party,
    identities: actorIdentities(actors, players),
    // The party members a workflow can act on, staged from their host-linked copies.
    ...linked && { partyActors: () => ({ ...Object.fromEntries(others().map(actor => [actor.id, sheetlessActor(actor.id, actor.name)])),
      ...Object.fromEntries(party().flatMap(member => {
        const copy = linked.get(member.id);
        return copy ? [[member.id, { ...linkedActorSnapshot(copy), name: member.name, connected: member.connected }]] : [];
      })) }) },
    // The character's own spent limited uses, as the host lists them in its copy.
    ...linked && { selfSpentUses: () => linked.get(actorId)?.spentUses ?? [] },
    commitPostsReports: true,
    // The sheet's browser-run watch rules run after each saved local change (the host runs its own, `isHostWatch`).
    watchSaves: listener => save()?.onSaved?.(listener),
    onCommit: hostCommit({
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
