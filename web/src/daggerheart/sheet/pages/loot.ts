// The Loot page: gold and the inventory table with quantities, item uses, attachments and custom items.
import { el, openDialog } from '../../../core/dom';
import { sharedText } from '../../text-catalog';
import { INVENTORY_ITEM_ICONS } from '../../../item-artwork';
import { InventoryItem, Weapon } from '../../data';
import { cachedInventoryRarity } from '../../compendium';
import { gradedItemName, rarityGrade } from '../../inventory-grade';
import { rollSourceFor } from '../../roll-source';
import { attachmentDef, attachItem, attachTargets } from '../../attachments';
import { formatActionReport } from '../../action-summary';
import { iconButton } from '../../../icons';
import type { SheetCtx } from '../context';
import { offerEntry, share } from '../sharing';
import { actionRow, refreshActions } from '../automation-rows';
import { inventorySearch } from '../search';
import { equipWeapon } from './equipment';

export function addCustomItem(ctx: SheetCtx): void {
  const { c, opts } = ctx;
  const name = el('input', { type: 'text', required: true, maxLength: 120, ariaLabel: 'Item name' });
  const note = el('textarea', { rows: 3, maxLength: 2000, ariaLabel: 'Item description' }) as HTMLTextAreaElement;
  const type = el('select', { ariaLabel: 'Item type' }, ...(['loot', 'gear', 'consumable', 'class item'] as const).map(t => el('option', { value: t }, t)));
  type.value = 'loot';
  const amount = el('input', { type: 'number', min: '1', max: '99', step: '1', value: '1', required: true, ariaLabel: 'Quantity' });
  type.addEventListener('change', () => { amount.max = type.value === 'consumable' ? '5' : '99'; });
  const cancel = el('button', { type: 'button' }, 'Cancel');
  const submit = el('button', { type: 'submit', class: 'primary' }, sharedText('sheet.loot.custom.add'));
  const form = el('form', {}, el('h3', {}, sharedText('sheet.loot.custom.title')),
    el('label', {}, sharedText('sheet.loot.custom.name'), name), el('label', {}, sharedText('sheet.loot.custom.description'), note),
    el('label', {}, sharedText('sheet.loot.custom.type'), type), el('label', {}, sharedText('sheet.loot.custom.quantity'), amount), el('div', { class: 'row' }, cancel, submit));
  cancel.addEventListener('click', () => dialog.close());
  form.addEventListener('submit', e => {
    e.preventDefault();
    if (!name.value.trim()) name.value = '';
    if (!form.reportValidity()) return;
    const item: InventoryItem = { name: name.value.trim(), type: type.value as InventoryItem['type'], qty: amount.valueAsNumber, custom: true };
    item.image = INVENTORY_ITEM_ICONS[item.type];
    if (note.value.trim()) item.note = note.value.trim();
    c.inventory.push(item);
    dialog.close();
    opts.onChange?.();
    ctx.render();
  });
  const dialog = openDialog({ class: 'inventory-picker', body: [form] });
  name.focus();
}

export function qty(ctx: SheetCtx, item: InventoryItem): HTMLElement {
  const out = el('span', { class: 'qty' });
  const val = el('span', {}, String(item.qty));
  const step = (d: number) => {
    const b = el('button', { type: 'button' }, d < 0 ? '-' : '+');
    b.addEventListener('click', () => {
      item.qty = Math.max(0, Math.min(item.type === 'consumable' ? 5 : 99, item.qty + d));
      ctx.render();
    });
    return b;
  };
  out.append(step(-1), val, step(1));
  return out;
}

// Only using an item up removes it; the stepper may rest at 0 so accidental clicks lose nothing.
export function dropIfEmpty(ctx: SheetCtx, item: InventoryItem): void {
  const { c } = ctx;
  if (item.qty <= 0) c.inventory = c.inventory.filter(i => i !== item);
}

export function openAttachDialog(ctx: SheetCtx, item: InventoryItem): void {
  const { c, opts } = ctx;
  const def = attachmentDef(item);
  if (!def) return;
  const error = el('div', { class: 'error', role: 'alert' });
  const choices = el('div', { class: 'list dh-roll-options' });
  for (const gear of attachTargets(c, def)) {
    const equipped = gear === c.activeArmor || c.activeWeapons.includes(gear as Weapon);
    const button = el('button', { type: 'button', class: 'small' }, equipped ? sharedText('sheet.loot.attachTargetEquipped', { gear: gear.name }) : gear.name);
    button.addEventListener('click', () => {
      try {
        const lines = attachItem(c, item, gear);
        opts.onLog?.(formatActionReport({ title: sharedText('sheet.loot.attachReport', { item: item.name }), character: c.name, lines }), rollSourceFor(c, `item:${item.name}`));
        dialog.close();
        ctx.render();
      } catch (e) { error.textContent = (e as Error).message; }
    });
    choices.append(button);
  }
  const cancel = el('button', { type: 'button' }, 'Cancel');
  cancel.addEventListener('click', () => dialog.close());
  const dialog = openDialog({ class: 'dh dh-rolldlg dh-option-rolldlg', ariaLabel: sharedText('sheet.loot.attachTitle', { item: item.name }), heading: 'h4', title: sharedText('sheet.loot.attachTitle', { item: item.name }),
    body: [el('p', { class: 'muted' }, sharedText(def.to === 'weapon' ? 'sheet.loot.attachToWeaponPrompt' : 'sheet.loot.attachToArmorPrompt',
        { feature: def.feature?.name ?? (def.trait ? sharedText('sheet.loot.traitAttacks', { trait: def.trait }) : item.name) })),
      choices, error, cancel] });
}

export function itemActions(ctx: SheetCtx, i: InventoryItem, quick = false): HTMLElement {
  const { c, opts } = ctx;
    const matches = (w: Weapon) => !!w.pairedItem && (w.catalog?.id === i.pairedWeapon
      || w.pairedItem === i.catalog?.id || w.name === i.name);
    const active = i.pairedWeapon ? c.activeWeapons.find(matches) : undefined;
    const carried = i.pairedWeapon ? c.carriedWeapons.find(matches) : undefined;
    const equip = i.pairedWeapon ? el('button', { class: 'small', type: 'button' }, sharedText(active ? 'sheet.equip.unequip' : 'sheet.equip.equip')) : null;
    if (equip) {
      equip.disabled = !active && (i.qty <= 0 || !carried);
      equip.addEventListener('click', () => {
        if (active) {
          c.activeWeapons.splice(c.activeWeapons.indexOf(active), 1);
          c.carriedWeapons.push(active);
          ctx.render();
        } else if (carried) equipWeapon(ctx, carried);
      });
    }
    const use = i.use && !i.custom ? el('button', { class: 'small', type: 'button' }, sharedText('sheet.loot.use')) : null;
    if (use) {
      use.disabled = i.qty <= 0 || !!c.pendingDeathRoll;
      if (c.pendingDeathRoll) use.title = sharedText('sheet.blocked.pendingRiskTitle');
    }
    use?.addEventListener('click', () => {
      if (c.pendingDeathRoll) { opts.onLog?.(sharedText('sheet.blocked.pendingRisk')); return; }
      if (i.qty > 0) { i.qty--; dropIfEmpty(ctx, i); ctx.rolls.damage(i.name + (i.note ? ` (${i.note})` : ''), i.use!, rollSourceFor(c, `item:${i.name}`)); ctx.render(); }
    });
    const actions = i.custom ? null : actionRow(ctx, `item:${i.name}`, i.automation, i.name);
    const attachDef = quick ? undefined : attachmentDef(i);
    const attach = attachDef ? el('button', { class: 'small primary', type: 'button' }, sharedText('sheet.loot.attach')) : null;
    if (attach && attachDef) {
      attach.disabled = i.qty <= 0 || !attachTargets(c, attachDef).length;
      attach.title = sharedText(attach.disabled ? attachDef.to === 'weapon' ? 'sheet.loot.noWeaponTarget' : 'sheet.loot.noArmorTarget'
        : attachDef.to === 'weapon' ? 'sheet.loot.attachToWeapon' : 'sheet.loot.attachToArmor', { item: i.name });
      attach.addEventListener('click', () => openAttachDialog(ctx, i));
    }
    return el('div', { class: 'inventory-controls loot-actions' }, ...(equip ? [equip] : []), ...(use ? [use] : []), ...(attach ? [attach] : []), ...(actions ? [actions] : []));
}

export function lootPage(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const input = el('input', { type: 'number', value: String(c.gold), min: '0' });
  input.setAttribute('aria-label', sharedText('sheet.loot.goldAria'));
  input.addEventListener('change', () => { c.gold = Math.max(0, Math.floor(Number(input.value) || 0)); input.value = String(c.gold); refreshActions(ctx); });
  const adj = (d: number) => { const b = el('button', { type: 'button' }, d < 0 ? '-' : '+'); b.addEventListener('click', () => { c.gold = Math.max(0, c.gold + d); input.value = String(c.gold); refreshActions(ctx); }); return b; };
  const gold = el(
    'div', { class: 'card goldbar' },
    el('span', { class: 'coin' }), el('span', { class: 'cat' }, sharedText('sheet.loot.gold')),
    el('span', { class: 'qty' }, adj(-1), input, adj(1)),
    el('span', { class: 'muted', style: 'font-size:11.5px' }, sharedText('sheet.loot.goldHint')),
  );
  if (opts.onShare) {
    const transfer = iconButton('transfer', 'Offer gold for transfer', () => offerEntry(ctx, { category: 'gold', item: { name: sharedText('sheet.loot.gold') } }));
    transfer.classList.add('share-icon', 'gold-transfer');
    transfer.disabled = c.gold <= 0;
    input.addEventListener('change', () => { transfer.disabled = c.gold <= 0; });
    gold.querySelectorAll('.qty button').forEach(b => b.addEventListener('click', () => { transfer.disabled = c.gold <= 0; }));
    gold.append(transfer);
  }
  const items = [...c.inventory].sort((a, b) => a.name.localeCompare(b.name, 'en', { sensitivity: 'base' }));
  const rows = items.map((i) => {
    const grade = rarityGrade(cachedInventoryRarity(i));
    const name = el('div', { class: 'loot-name' }, el('b', {}, gradedItemName(i, grade, INVENTORY_ITEM_ICONS[i.type])));
    const description = i.note ? el('div', { class: 'loot-description muted' }, i.note) : null;
    const row = share(ctx, el('tr', {},
      el('td', {}, name, ...(description ? [description] : [])),
      el('td', {}, qty(ctx, i)),
      el('td', { class: 'usage-cell' }, itemActions(ctx, i)),
      el('td', { class: 'tools-cell' }, el('div', { class: 'inventory-controls inventory-row-tools', role: 'group', ariaLabel: `${i.name} tools` })),
    ), { category: 'item', item: i }, true, i.qty > 0);
    if (description) {
      const key = `${i.name}\n${i.note}`;
      const toggle = el('button', { type: 'button', class: 'loot-description-toggle' }, gradedItemName(i, grade, INVENTORY_ITEM_ICONS[i.type]));
      name.replaceChildren(toggle);
      row.classList.add('loot-expandable');
      const paint = () => {
        const expanded = ctx.state.expandedDescriptions.has(key);
        description.hidden = !expanded;
        toggle.setAttribute('aria-expanded', String(expanded));
        toggle.setAttribute('aria-label', `${expanded ? 'Hide' : 'Show'} ${i.name}'s description (${grade.label})`);
      };
      const expand = () => {
        if (ctx.state.expandedDescriptions.has(key)) ctx.state.expandedDescriptions.delete(key);
        else ctx.state.expandedDescriptions.add(key);
        paint();
      };
      toggle.addEventListener('click', expand);
      row.addEventListener('click', event => {
        if ((event.target as Element).closest('button, input, select, textarea, a, [role="button"]')) return;
        expand();
      });
      paint();
    }
    return row;
  });
  const search = inventorySearch(ctx, 'loot', rows.map((node, i) => ({ node, text: `${items[i].name} ${items[i].note ?? ''}` })));
  const addItem = iconButton('add', sharedText('sheet.loot.custom.title'), () => addCustomItem(ctx));
  addItem.classList.add('share-icon', 'add-custom-item');
  return el(
    'div', {}, gold,
    el(
      'div', { class: 'card', style: 'margin-top:14px' },         el('h3', {}, sharedText('sheet.loot.inventory'), el('span', { class: 'right inventory-tools' }, search.input, addItem)),
              el('table', { class: 't inventory-table loot-table' }, el('thead', {}, el('tr', {}, el('th', {}, sharedText('sheet.loot.column.item')), el('th', {}, sharedText('sheet.loot.column.quantity')), el('th', { class: 'usage-cell' }, sharedText('sheet.loot.column.usage')), el('th', { class: 'tools-cell' }, sharedText('sheet.loot.column.tools')))), el('tbody', {}, ...rows)),
      search.none,
      el('p', { class: 'muted', style: 'font-size:11.5px;margin:6px 0 0' }, sharedText('sheet.loot.note')),
    ),
  );
}
