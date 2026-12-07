// The party inventory's content: the gold bar, the Items card (the Loot table without its Usage column) and the Equipment
// card (the carried equipment table with tools instead of Equip). It reuses the sheet's rows and tools; the rows have no
// favorite star, no use, equip, attach or automation buttons, and cannot be dragged.
import { el, loadingNote } from '../../core/dom';
import { iconButton } from '../../icons';
import type { SharedEntry } from '../../shared-cards';
import { carriedGearRow, gearTable, goldBar, lootItemRow, lootTable, type CarriedGear, type InventoryCtx, type InventoryViewState } from '../sheet/inventory-rows';
import { addCustomItem } from '../sheet/pages/loot';
import { inventorySearch } from '../sheet/search';
import { entryTools, offerEntry, type EntryTools } from '../sheet/sharing';
import { sharedText } from '../text-catalog';
import type { PartyState } from './api';
import type { PartyModel } from './model';

/** A party row holds at most this many units of any type. */
export const PARTY_MAX_QUANTITY = 99;

export interface PartyViewOptions {
  /** The DM's view: entries are offered for transfer instead of taken. */
  dm: boolean;
  /** Posts an entry to chat; with `offerQuantity` (DM) as a transfer offer. The caller reports failures. */
  share(entry: SharedEntry, offerQuantity?: number): void;
  /** Takes an entry into one of the player's characters (players only). */
  take?(entry: SharedEntry): void;
  /** Extra classes of the root element (`dh-popout` for a full page). */
  rootClass?: string;
}

/** The party inventory view, redrawn whenever the model's state is replaced. */
export function renderPartyView(model: PartyModel, options: PartyViewOptions): HTMLElement {
  const pages = el('div', { class: 'pages' });
  const root = el('div', { class: `dh party-inventory${options.rootClass ? ` ${options.rootClass}` : ''}` }, pages);
  const state: InventoryViewState = { inventoryQuery: { equipment: '', loot: '' }, expandedDescriptions: new Set() };
  const draw = () => {
    const party = model.state;
    if (!party) {
      pages.replaceChildren(loadingNote('', { centered: true }));
      return;
    }
    const ctx: InventoryCtx = {
      c: party, state, root,
      opts: { onChange: () => model.changed(), onShare: (entry, quantity) => options.share(entry, quantity) },
      render: (save = true) => {
        if (save) model.changed();
        draw();
      },
    };
    pages.replaceChildren(partyGold(ctx, party, options), itemsCard(ctx, party, options), equipmentCard(ctx, party, options));
  };
  model.subscribe(draw);
  draw();
  return root;
}

function partyGold(ctx: InventoryCtx, party: PartyState, options: PartyViewOptions): HTMLElement {
  const entry: SharedEntry = { category: 'gold', item: { name: sharedText('sheet.loot.gold') } };
  const tool = options.dm ? iconButton('transfer', 'Offer gold for transfer', () => offerEntry(ctx, entry))
    : options.take ? iconButton('take', sharedText('party.takeGold'), () => options.take!(entry)) : undefined;
  tool?.classList.add('share-icon', 'gold-transfer');
  const paint = () => { if (tool) tool.disabled = party.gold < 1; };
  paint();
  return goldBar(party, sharedText('party.goldHint'), () => {
    paint();
    ctx.opts.onChange?.();
  }, tool);
}

/** Post, then take (players) or offer (DM), then delete. */
function partyTools(options: PartyViewOptions, entry: SharedEntry, available: boolean): EntryTools {
  const item = entry.item.name;
  return {
    offer: options.dm && available,
    take: !options.dm && options.take ? { label: sharedText('party.take', { item }), disabled: !available, action: () => options.take!(entry) } : undefined,
    remove: () => ({ text: sharedText('party.deleteText', { item }), title: sharedText('party.deleteTitle'), button: sharedText('party.deleteButton') }),
  };
}

function itemsCard(ctx: InventoryCtx, party: PartyState, options: PartyViewOptions): HTMLElement {
  const items = [...party.inventory].sort((a, b) => a.name.localeCompare(b.name, 'en', { sensitivity: 'base' }));
  const rows = items.map(item => lootItemRow(ctx, item, { max: PARTY_MAX_QUANTITY,
    tools: (_row, box) => entryTools(ctx, box, { category: 'item', item }, partyTools(options, { category: 'item', item }, item.qty > 0)) }));
  const search = inventorySearch(ctx, 'loot', rows.map((node, i) => ({ node, text: `${items[i].name} ${items[i].note ?? ''}` })), sharedText('party.searchItems'));
  const add = iconButton('add', sharedText('sheet.loot.custom.title'), () => addCustomItem(ctx, PARTY_MAX_QUANTITY));
  add.classList.add('share-icon', 'add-custom-item');
  return el('div', { class: 'card', style: 'margin-top:14px' },
    el('h3', {}, sharedText('party.items'), el('span', { class: 'right inventory-tools' }, search.input, add)),
    rows.length ? lootTable(rows, false) : el('span', { class: 'muted' }, sharedText('party.noItems')),
    search.none);
}

function equipmentCard(ctx: InventoryCtx, party: PartyState, options: PartyViewOptions): HTMLElement {
  const gear: CarriedGear[] = [...party.carriedWeapons.map(item => ({ category: 'weapon' as const, item })),
    ...party.carriedArmor.map(item => ({ category: 'armor' as const, item }))];
  const rows = gear.map(entry => carriedGearRow(entry, [], [], box => entryTools(ctx, box, entry, partyTools(options, entry, true))));
  const search = inventorySearch(ctx, 'equipment', rows.map((node, i) =>
    ({ node, text: `${gear[i].item.name} ${gear[i].item.feature?.name ?? ''} ${gear[i].item.feature?.text ?? ''}` })), sharedText('party.searchEquipment'));
  return el('div', { class: 'card', style: 'margin-top:14px' },
    el('h3', {}, sharedText('party.equipment'), search.input),
    rows.length ? gearTable(rows, sharedText('sheet.loot.column.tools')) : el('span', { class: 'muted' }, sharedText('party.noEquipment')),
    search.none,
    el('p', { class: 'muted', style: 'font-size:11.5px;margin:6px 0 0' }, sharedText('party.equipmentNote')));
}
