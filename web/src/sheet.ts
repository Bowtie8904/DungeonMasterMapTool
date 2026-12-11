import { acceptSheetVersion, getSheet, damageTaken, takeDeathMove, getDeathOptions, dmSheetAuthorization, hostFetch } from './api';
import { installHostTexts, retryTexts, sharedText, TextsLoadError } from './daggerheart/text-catalog';
import { PhysicalRoller, afterDiceStill, setDiceStill, setRollFaces } from './dice3d/physical-roll';
import { backoffDelay, Connection } from './net';
import { el } from './core/dom';
import { showLogin } from './login';
import { Store } from './store';
import { CharacterSheet, emptyCharacter, normalizeSheet } from './daggerheart/data';
import { autosave, rememberLoadedCharacter, saveImportedCharacter, syncLoadedAutomationState, useSheetAction, type SheetSave } from './daggerheart/persist';
import { refreshCharacterAutomation } from './daggerheart/persist';
import { renderSheetView, SheetBus } from './daggerheart/view';
import { setLiveTagTeams } from './daggerheart/tag-team-state';
import { applyLinkedActors, hostSheetOptions, potionSheetOptions, tagTeamSheetOption, type LinkedActors } from './daggerheart/online-sheet-options';
import { postCard, postPartyCard } from './shared-cards';
import { PartyWindow } from './daggerheart/party/window';
import { addToSheet, needsInventoryRarityCatalogs, refreshInventoryRarities, type CompendiumEntry } from './daggerheart/compendium';
import { currentSession } from './core/session';
import { cardPreferences } from './daggerheart/card-preferences';
import { applyImportedPortrait } from './token-artwork';

declare global {
  interface Window { dmmtFlushSheet?: () => Promise<void> }
}

/**
 * The party inventory window of a player's pop-out sheet: takes go to this sheet's character, and rows of this sheet
 * dropped on it are put into the party. `sheet` is the loaded sheet while the character may receive entries.
 */
function popoutPartyWindow(actorId: string, sheet: () => { name: string; artwork?: string; save: SheetSave; bus: SheetBus } | undefined,
                           connected: () => boolean, report: (text: string) => void): PartyWindow {
  const loaded = (id: string) => id === actorId ? sheet() : undefined;
  return new PartyWindow({
    toast: report,
    receivers: () => {
      const current = sheet();
      return current ? [{ id: actorId, name: current.name, ...current.artwork && { artwork: current.artwork } }] : [];
    },
    sheet: async id => loaded(id),
    loadedSheet: loaded,
    share: async entry => {
      if (!connected()) throw new Error(sharedText('sheet.notConnected.card'));
      await postPartyCard(entry);
    },
    mount: element => document.body.append(element),
  });
}

export async function startSheet(root: HTMLElement, actorId: string): Promise<void> {
  // The page's session, started with the DM token for a DM sheet.
  const session = currentSession();
  const store = new Store();
  let unauthorized = false;
  let shown = false;
  let allowed = false;
  let character: CharacterSheet | undefined;
  let changed: SheetSave | undefined;
  const connectedPlayers = new Set<string>();
  // This login's player and the roster's player colours, which the character pickers show.
  let playerId = '';
  let playerColors = new Map<string, string>();
  // Host-linked copies of the party members' sheets, which workflows act on.
  const linkedActors: LinkedActors = new Map();
  const loadWarnings: string[] = [];
  let actorName = 'Character';
  let disabled = false;
  let artwork: string | undefined;
  const bus = new SheetBus();
  const additions = new Map<string, Promise<string | null>>();
  const party = dmSheetAuthorization() ? undefined : popoutPartyWindow(actorId, // a DM sheet has no party window
    () => character && changed && !disabled ? { name: character.name, artwork, save: changed, bus } : undefined, () => conn.isOpen, message => report(message));
  const report = (message: string) => {
    let error = root.querySelector<HTMLElement>('.sheet-error');
    if (!error) { error = el('div', { class: 'sheet-error error', role: 'alert' }); root.append(error); }
    error.textContent = message;
  };
  const refreshRarities = () => {
    if (!character) return;
    void refreshInventoryRarities().finally(() => bus.notify(false))
      .catch((error: Error) => report(sharedText('sheet.error.rarity', { problem: error.message })));
  };
  const ensureRarities = () => {
    if (character && needsInventoryRarityCatalogs(character.inventory)) refreshRarities();
  };
  const receiveEntry = async (category: string, entry: CompendiumEntry): Promise<string | null> => {
    if (!character || !changed || !allowed || unauthorized || disabled && !dmSheetAuthorization()) throw new Error('The receiving character sheet is not ready or is read-only.');
    const target = addToSheet(character, category, entry);
    if (target) { bus.notify(); changed(); ensureRarities(); await changed.flush(); }
    return target ? `${character.name}'s ${target}` : null;
  };
  const receive = (event: MessageEvent<{ type?: string; id?: string; actorId?: string; category?: string; entry?: CompendiumEntry }>) => {
    const request = event.data;
    if (event.origin !== location.origin || request?.type !== 'dmmt-compendium-add' || request.actorId !== actorId
      || typeof request.id !== 'string' || typeof request.category !== 'string'
      || !request.entry || typeof request.entry.name !== 'string' || !event.source || !changed) return;
    let operation = additions.get(request.id);
    if (!operation) {
      operation = receiveEntry(request.category, request.entry);
      additions.set(request.id, operation);
      if (additions.size > 200) additions.delete(additions.keys().next().value!);
    }
    const source = event.source;
    const reply = (target: string | null, error?: string) => {
      if ('postMessage' in source && 'closed' in source)
        source.postMessage({ type: 'dmmt-compendium-added', id: request.id, target, error }, event.origin);
    };
    void operation.then(target => reply(target), (error: Error) => { report(error.message); reply(null, error.message); });
  };
  window.addEventListener('message', receive);
  window.addEventListener('pagehide', () => window.removeEventListener('message', receive), { once: true });
  const refresh = () => {
    const actor = store.state?.actors.find((a) => a.id === actorId);
    if (shown || !allowed || !character) return;
    shown = true;
    const sheet = character;
    document.title = `${actor?.name ?? actorName} - Daggerheart`;
    const readOnly = () => disabled && !dmSheetAuthorization();
    changed = autosave(actorId, sheet, report, 700, readOnly);
    if (dmSheetAuthorization()) window.dmmtFlushSheet = () => changed!.flush();
    // A host change redraws the sheet once the player's own dice in the air stopped (this window shares the map page's thread,
    // so a redraw would make them stutter); other players' dice do not hold it up.
    const refreshed = afterDiceStill(() => {
      document.title = `${sheet.name} - Daggerheart`;
      bus.notify(false);
      ensureRarities();
    });
    document.addEventListener('dmmt-inventory-refreshed', (event) => {
      if ((event as CustomEvent<string>).detail === actorId) refreshed();
    });
    document.addEventListener('dmmt-feature-refreshed', (event) => {
      if ((event as CustomEvent<string>).detail === actorId) refreshed();
    });
    const view = renderSheetView({
      ...hostSheetOptions(actorId, () => changed, () => store.state?.actors ?? [], id => connectedPlayers.has(id), linkedActors,
        { playerId: () => playerId, color: id => playerColors.get(id) }),
      cardPreferences,
      character: sheet,
      gmFear: () => store.state?.fear ?? 0,
      readOnly,
      artwork: actor?.artwork ?? artwork,
      onChange: () => {
        document.title = `${sheet.name} - Daggerheart`;
        changed?.();
      },
      onImport: async (imported, portrait) => {
        await saveImportedCharacter(sheet, imported, changed!, () => !readOnly() && allowed && !unauthorized);
        const result = await applyImportedPortrait(actorId, portrait);
        if (result.artwork) bus.artwork = artwork = result.artwork;
        document.title = `${sheet.name} - Daggerheart`;
        bus.notify(false);
        return result.warning;
      },
      onHelpAlly: async (targetActorId, helpAlly) => {
        if (!conn.isOpen) throw new Error(sharedText('sheet.notConnected.helpAlly'));
        await changed!.flush();
        await useSheetAction(changed!, { actorId, key: '', actionId: 'help', targetActorId, helpAlly });
      },
      restActors: () => (store.state?.actors ?? []).filter(a => !a.disabled && a.id !== actorId && !!a.ownerId),
      ...potionSheetOptions(actorId, () => store.state),
      tagTeam: tagTeamSheetOption(actorId, () => changed, () => conn.isOpen, () => store.state?.tagTeams),
      onRest: async (rest, rebase) => {
        await changed!.flush();
        await useSheetAction(changed!, { actorId, key: '', actionId: 'rest', rest },
          rebase ? sheet => ({ actorId, key: '', actionId: 'rest', rest: rebase(sheet) }) : undefined);
      },
      onDamageTaken: async (severity) => {
        await changed!.flush();
        await damageTaken(actorId, severity);
      },
      onIncomingDamage: async (incomingDamage, rebase) => {
        await changed!.flush();
        await useSheetAction(changed!, { actorId, key: '', actionId: 'damage', incomingDamage },
          rebase ? sheet => ({ actorId, key: '', actionId: 'damage', incomingDamage: rebase(sheet) }) : undefined);
      },
      onDeathOptions: async () => {
        await changed!.flush();
        if (!conn.isOpen) throw new Error(sharedText('sheet.notConnected.deathOptions'));
        return getDeathOptions(actorId);
      },
      onDeathMove: async (move, extras) => {
        if (!conn.isOpen) throw new Error(sharedText('sheet.notConnected.deathMove'));
        await changed!.flush();
        await takeDeathMove(actorId, move, extras);
      },
      bus,
      actorId,
      onPrepareShare: () => changed!.flush(), ...party && { onOpenPartyInventory: () => party.open() },
      onShare: (entry, quantity) => {
        const share = async () => {
          if (!conn.isOpen) throw new Error(sharedText('sheet.notConnected.card'));
          await changed!.flush();
          await postCard(actorId, entry, undefined, quantity);
        };
        void share().catch((e: Error) => report(e.message));
      },
      onLog: (text, rollSource, restDice, incomingDamage, reportItems) => {
        const send = () => { if (!conn.send({ type: 'chat', text, rollSource, restDice, incomingDamage, reportItems, actorId, whisper: false })) report(sharedText('sheet.notConnected.report')); };
        if (restDice || reportItems) { changed!(); void changed!.flush().then(send).catch((e: Error) => report(e.message)); }
        else send();
      },
      onRoll: (r) => {
        if (r.hostOptions?.length || r.hostAction) {
          return (async () => {
            await changed!.flush();
            await useSheetAction(changed!, { actorId, key: '', actionId: 'roll', transactionalRoll: r });
            return true;
          })();
        }
        return conn.send({ type: 'roll', ...r });
      },
    });
    view.classList.add('dh-popout');
    root.replaceChildren(view);
    if (loadWarnings.length) report(loadWarnings.join(' '));
    changed();
  };
  root.replaceChildren(el('div', { class: 'center' }, el('p', { class: 'muted' }, 'Loading sheet...')));

  const conn = new Connection(
    {
      onOpen: () => {},
      onStatus: (s) => {
        if (s === 'closed' || s === 'kicked' || s === 'unauthorized') {
          bus.deliverRoll(null);
          physicalRoller.disconnected();
        }
        if (s === 'unauthorized' && !unauthorized) {
          unauthorized = true;
          if (dmSheetAuthorization()) report('The DM sheet session is unavailable. Close and reopen it while hosting.');
          else void showLogin(root, () => location.reload());
        }
      },
      onMessage: (m) => {
        if (m.type === 'hello') {
          playerId = m.playerId;
          refreshRarities();
          if (changed) void changed.refresh().catch((e: Error) => report(e.message));
          return;
        }
        if (m.type === 'linkedActors') {
          applyLinkedActors(linkedActors, m);
          return;
        }
        if (m.type === 'roster') {
          connectedPlayers.clear();
          for (const player of m.players) if (player.connections > 0) connectedPlayers.add(player.playerId);
          playerColors = new Map(m.players.flatMap(player => player.color ? [[player.playerId, player.color] as const] : []));
          return;
        }
        if (m.type === 'roll') {
          bus.deliverRoll(m);
          return;
        }
        if (m.type === 'throwResult') {
          physicalRoller.answered(m.requestId, m.values);
          return;
        }
        if (m.type === 'catalogChanged') {
          refreshRarities();
          if (changed) void changed.flush().then(() => changed!.refresh()).catch((error: Error) => report(error.message));
          return;
        }
        if (m.type === 'sheetChanged') {
          if (m.actorId === actorId && changed) void changed.refresh(m.version).catch((e: Error) => report(e.message));
          return;
        }
        if (m.type === 'error') { report(m.message); return; }
        if (m.type === 'partyInventory') { party?.revisionChanged(m.revision); return; }
        if (m.type === 'rollUpdate') {
          store.applyRollUpdate(m);
          bus.deliverRollUpdate(m);
          return;
        }
        if (m.type === 'snapshot') store.applySnapshot(m.seq, m.state);
        else if (m.type === 'delta') {
          if (store.applyDelta(m.seq, m.ops) === 'gap') conn.send({ type: 'resync', lastSeq: store.lastSeq });
        } else if (m.type === 'kicked') {
          allowed = false;
          conn.stop();
          root.replaceChildren(el('div', { class: 'center' }, el('p', { class: 'error' }, 'You were removed from the session.')));
          return;
        } else return;
        const actorsChanged = m.type === 'snapshot' || store.changed.has('actors');
        if (actorsChanged) session.disabledActors = new Set((store.state?.actors ?? []).filter(a => a.disabled).map(a => a.id));
        const actor = store.state?.actors.find(a => a.id === actorId);
        if (actor) disabled = !!actor.disabled;
        if (shown && actorsChanged) {
          bus.artwork = actor?.artwork;
          bus.notify();
          if (changed) void changed.refresh().catch((e: Error) => report(e.message));
        }
        session.setGmFear(store.state?.fear);
        setLiveTagTeams(store.state?.tagTeams);
        if (!unauthorized) refresh();
      },
    },
    () => store.lastSeq,
  );
  // The dice this sheet rolls for itself are thrown on the tray by the host; the player's map page simulates them.
  const physicalRoller = new PhysicalRoller(message => conn.send(message));
  setRollFaces(physicalRoller.roll);
  // The map page that opened this sheet runs the dice tray.
  setDiceStill(() => {
    try { return window.opener?.dmmtDiceStill?.() ?? Promise.resolve(); } catch { return Promise.resolve(); }
  });
  // The shared texts are loaded once, before the socket connects and the sheet shows (no round trip before a roll).
  try {
    await retryTexts(() => installHostTexts(path => hostFetch(path, { credentials: 'same-origin' })),
      error => root.replaceChildren(el('div', { class: 'center' }, el('p', { class: 'muted' }, `${error.message} Retrying...`))), backoffDelay);
  } catch (e) {
    if (e instanceof TextsLoadError && e.status === 401 && !dmSheetAuthorization()) void showLogin(root, () => location.reload());
    else root.replaceChildren(el('div', { class: 'center' }, el('p', { class: 'error' }, `Cannot load sheet: ${(e as Error).message}`)));
    return;
  }
  conn.start();
  try {
    const res = await getSheet(actorId);
    acceptSheetVersion(actorId, res.version, res.sheet);
    const name = store.state?.actors.find((a) => a.id === actorId)?.name ?? res.name ?? 'Character';
    actorName = name;
    disabled = store.state?.actors.find(a => a.id === actorId)?.disabled ?? res.disabled ?? false;
    artwork = res.artwork;
    character = res.sheet ? normalizeSheet(res.sheet, name) : emptyCharacter(name);
    character.testingCharacter = res.testingCharacter === true;
    if (res.sheet) {
      try { await refreshCharacterAutomation(character); }
      catch (e) { loadWarnings.push(`Could not refresh compendium rules; using saved rules: ${(e as Error).message}`); }
    }
    syncLoadedAutomationState(character, message => loadWarnings.push(message));
    rememberLoadedCharacter(character, res.sheet);
    allowed = true;
    if (!unauthorized) refresh();
  } catch (e) {
    if (!unauthorized) {
      root.replaceChildren(el('div', { class: 'center' }, el('p', { class: 'error' }, `Cannot load sheet: ${(e as Error).message}`)));
    }
  }
  window.addEventListener('pagehide', () => conn.stop(), { once: true });
}
