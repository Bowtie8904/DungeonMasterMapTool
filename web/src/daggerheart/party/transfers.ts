// Moving units between the party inventory and a player's character: Take (party row -> character) and dropping a
// sheet row on the party window (character -> party). Both save the character's sheet first and reload it after.
import { pickActor, type ActorChoice } from '../../actor-picker';
import { INVENTORY_DRAG, pickQuantity, waitForInventoryDrag, type SharedEntry } from '../../shared-cards';
import { sharedText } from '../text-catalog';
import { putIntoParty, takeFromParty, type PartyCategory } from './api';
import type { PartyModel } from './model';

/** A loaded character sheet a take or put changes on the host. */
export interface PartySheet {
  save: { flush(): Promise<void>; refresh(): Promise<void> };
  bus: { notify(): void };
}

/** What takes and puts need from the page. */
export interface PartyTransferHost {
  toast(text: string): void;
  /** The player's characters that can receive a taken entry (one is chosen without asking). */
  receivers(): ActorChoice[];
  /** The sheet of one of those characters, loaded if needed. */
  sheet(actorId: string): Promise<PartySheet | undefined>;
  /** The sheet of a character when this page has it loaded. */
  loadedSheet(actorId: string): PartySheet | undefined;
}

/** What a sheet row dropped on the party window carries (`share` in sheet/sharing.ts). */
export interface InventoryDrop { actorId: string; entry: SharedEntry; token: string }

function partyCategory(entry: SharedEntry): PartyCategory | null {
  return entry.category === 'gold' || entry.category === 'item' || entry.category === 'weapon' || entry.category === 'armor' ? entry.category : null;
}

/** Takes units of a party entry into one of the player's characters, asking how many when there is more than one. */
export async function takeEntry(model: PartyModel, host: PartyTransferHost, entry: SharedEntry): Promise<void> {
  const party = model.state;
  const category = partyCategory(entry);
  if (!party || !category) return;
  const item = entry.item.name;
  const max = entry.category === 'gold' ? Math.floor(party.gold) : entry.category === 'item' ? entry.item.qty : 1;
  if (max <= 0) return;
  const actors = host.receivers();
  if (!actors.length) throw new Error(sharedText('party.error.noCharacter'));
  const quantity = await pickQuantity({ max, start: 1, title: sharedText('party.takeTitle', { item }), label: sharedText('party.quantity', { max }),
    confirm: sharedText('party.takeButton') });
  if (quantity === null) return;
  const actor = await pickActor(actors, sharedText('party.takeTitle', { item }), sharedText('party.takeButton'));
  if (!actor) return;
  const sheet = await host.sheet(actor.id);
  if (sheet) await sheet.save.flush();
  await model.flush();
  const result = await takeFromParty({ actorId: actor.id, category, item: entry.item, quantity });
  model.accept(result.party);
  if (sheet) {
    await sheet.save.refresh();
    sheet.bus.notify();
  }
  host.toast(sharedText('party.taken', { quantity: result.quantity, item, character: actor.name }));
}

/** Puts units of a dropped sheet row into the party, asking how many (all by default) when there is more than one. */
export async function putDropped(model: PartyModel, host: PartyTransferHost, drop: InventoryDrop): Promise<void> {
  await waitForInventoryDrag(drop.token);
  const { entry } = drop;
  const category = partyCategory(entry);
  if (!category) return;
  const item = entry.item.name;
  const max = entry.category === 'item' ? entry.item.qty : 1;
  if (max <= 0) return;
  const quantity = await pickQuantity({ max, start: max, title: sharedText('party.toPartyTitle', { item }), label: sharedText('party.quantity', { max }),
    confirm: sharedText('party.putButton') });
  if (quantity === null) return;
  const sheet = host.loadedSheet(drop.actorId);
  if (sheet) await sheet.save.flush();
  await model.flush();
  const result = await putIntoParty({ actorId: drop.actorId, category, item: entry.item, quantity });
  model.accept(result.party);
  if (sheet) {
    await sheet.save.refresh();
    sheet.bus.notify();
  }
  host.toast(sharedText('party.put', { quantity: result.quantity, item }));
}

/** Lets sheet rows be dropped on `target` (marked as a drop target while one is dragged over it). */
export function acceptInventoryDrops(target: HTMLElement, onDrop: (drop: InventoryDrop) => Promise<void>, report: (text: string) => void): void {
  target.addEventListener('dragover', (e) => {
    if (!e.dataTransfer?.types.includes(INVENTORY_DRAG)) return;
    e.preventDefault();
    e.dataTransfer.dropEffect = 'copy';
    target.classList.add('inventory-drop-target');
  });
  target.addEventListener('dragleave', (e) => {
    if (!(e.relatedTarget instanceof Node) || !target.contains(e.relatedTarget)) target.classList.remove('inventory-drop-target');
  });
  target.addEventListener('drop', (e) => {
    target.classList.remove('inventory-drop-target');
    if (!e.dataTransfer?.types.includes(INVENTORY_DRAG)) return;
    e.preventDefault();
    const drop = JSON.parse(e.dataTransfer.getData(INVENTORY_DRAG)) as InventoryDrop;
    void onDrop(drop).catch((error: Error) => report(error.message));
  });
}
