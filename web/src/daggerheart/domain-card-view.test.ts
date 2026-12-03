import { readFileSync } from 'node:fs';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { afterEach, expect, it, vi } from 'vitest';
import { cardFrom, invalidateCompendium, refreshInventoryRarities, type CompendiumFile } from './compendium';
import { emptyCharacter, normalizeSheet, type CharacterSheet } from './data';
import { openRollDialog, renderSheetView, SheetBus, type RollRequest } from './view';
import * as artworkEditor from '../token-artwork';
import type { CardPreferences, CardPreferenceState } from './card-preferences';
import { addEffect, applyRest, derivedStats, isManualOverride, removeManualOverride, rollBonus, setManualStat, setTrackSlots, statBreakdown, syncDerived, traitTotal } from './engine';
import { emptyChoices } from './rules';

class Element {
  className = '';
  private content = '';
  get textContent(): string { return this.content; }
  set textContent(value: string) { this.content = value; this.children = []; }
  value = '';
  get valueAsNumber(): number { return Number(this.value); }
  checked = false;
  readOnly = false;
  validationMessage = '';
  files?: File[];
  disabled = false;
  hidden = false;
  isConnected = true;
  open = false;
  ariaLabel = '';
  src = '';
  title = '';
  style = { cssText: '', setProperty: () => {} };
  classList = { toggle: () => {}, add: () => {}, contains: (name: string) => this.className.split(' ').includes(name) };
  dataset: Record<string, string> = {};
  children: Array<Element | string> = [];
  get childElementCount(): number { return this.children.filter(child => typeof child !== 'string').length; }
  listeners = new Map<string, () => unknown>();
  attributes: Record<string, string> = {};
  constructor(readonly tag: string) {}
  get ownerDocument(): Document { return document; }
  append(...children: Array<Element | string>): void { this.children.push(...children); }
  insertBefore(child: Element, before: Element | null): void {
    const i = before ? this.children.indexOf(before) : -1;
    if (i < 0) this.append(child);
    else this.children.splice(i, 0, child);
  }
  replaceChildren(...children: Array<Element | string>): void { this.children = children; }
  addEventListener(event: string, handler: () => unknown): void { this.listeners.set(event, handler); }
  setAttribute(name: string, value: string): void { this.attributes[name] = value; if (name === 'aria-label') this.ariaLabel = value; }
  showModal(): void { this.open = true; }
  close(): void { this.open = false; this.listeners.get('close')?.(); }
  remove(): void {}
  focus(): void {}
  select(): void {}
  setCustomValidity(message: string): void { this.validationMessage = message; }
  reportValidity(): boolean { return !this.validationMessage; }
  querySelector(_selector: string): Element | null { return null; }
  matches(): boolean { return this.attributes.role === 'tab' || ['Card view', 'List view'].includes(this.ariaLabel) || this.className === 'feature-search'; }
  querySelectorAll(selector: string): Element[] {
    const tags = selector.split(',').map(tag => tag.trim());
    return this.children.flatMap(child => typeof child === 'string' ? [] :
      [...(tags.includes(child.tag) ? [child] : []), ...child.querySelectorAll(selector)]);
  }
  text(): string { return this.textContent + this.children.map(child => typeof child === 'string' ? child : child.text()).join(''); }
  async click(): Promise<void> { if (!this.disabled) await this.listeners.get('click')?.(); }
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

it.each(['card', 'list'] as const)('shows the shared Tempest instructions and three plain Spellcast buttons in %s view', async view => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  const entry = catalog.entries.find(item => item.id === 'tempest')!;
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.traits.find(trait => trait.name === 'Instinct')!.spellcast = true;
  c.loadout = [cardFrom(entry, c)];
  const requests: RollRequest[] = [];
  const cardPreferences: CardPreferences = {
    subscribe(listener) { listener({ view, pending: false, error: '' }); },
    load: async () => {},
    save: async () => {},
  };
  const root = renderSheetView({ character: c, cardPreferences, onRoll: request => { requests.push(request); return true; } }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  const card = view === 'card' ? root.querySelectorAll('div').find(node => node.className === 'dcard')! : root.querySelectorAll('details')[0];
  const sections = card.querySelectorAll('div').filter(node => node.className === 'dspell');
  expect(sections).toHaveLength(3);
  expect(card.text()).toContain('Choose one of the following tempests');
  expect(card.text()).toContain('until the GM spends a Fear on their turn to end this spell');
  expect(card.text().indexOf('Choose one')).toBeLessThan(card.text().indexOf('Blizzard'));
  expect(card.querySelectorAll('button').filter(button => button.text() === 'Spellcast roll')).toHaveLength(3);
  for (const [index, name] of ['Blizzard', 'Hurricane', 'Sandstorm'].entries()) {
    expect(sections[index].text()).toContain(name);
    const buttons = sections[index].querySelectorAll('button').filter(button => button.text() === 'Spellcast roll');
    expect(buttons.map(button => button.text())).toEqual(['Spellcast roll']);
    await buttons[0].click();
    await body.querySelectorAll('button').filter(button => button.text() === 'Roll to chat').at(-1)!.click();
    expect(requests.at(-1)?.label).toBe(`Spellcast (Instinct) - ${name}`);
    expect(requests.at(-1)?.source).toContain(`card:${name}`);
    expect(requests.at(-1)?.source).not.toContain('featureAction:');
    expect(requests.at(-1)?.rollSource?.name).toBe(name);
  }
  c.vault = c.loadout.splice(0);
  const vaulted = renderSheetView({ character: c, cardPreferences, onRoll: () => true }) as unknown as Element;
  await vaulted.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  const disabled = vaulted.querySelectorAll('button').filter(button => button.text() === 'Spellcast roll');
  expect(disabled).toHaveLength(3);
  expect(disabled.every(button => button.disabled)).toBe(true);
});

it('offers Create Character or Import from Demiplane only on an uncreated sheet and disables read-only import', () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  vi.stubGlobal('HTMLInputElement', Element);
  vi.stubGlobal('HTMLTextAreaElement', Element);
  const c = emptyCharacter('New actor');
  const root = renderSheetView({ character: c, actorId: 'new', onRoll: () => false, onImport: vi.fn() }) as unknown as Element;
  expect(root.querySelectorAll('button').find(button => button.text() === 'Create Character')).toBeDefined();
  expect(root.querySelectorAll('button').find(button => button.text() === 'Import from Demiplane')?.disabled).toBe(false);
  const readOnly = renderSheetView({ character: c, actorId: 'new', onRoll: () => false, onImport: vi.fn(), readOnly: () => true }) as unknown as Element;
  expect(readOnly.querySelectorAll('button').find(button => button.text() === 'Import from Demiplane')?.disabled).toBe(true);
});

it('separates loot tools from limited actions while preserving sharing, usage and deletion', async () => {
  const createElement = (tag: string) => {
    const node = new Element(tag);
    node.classList.add = (...names: string[]) => { node.className += ` ${names.join(' ')}`; };
    return node;
  };
  vi.stubGlobal('document', { body: new Element('body'), createElement,
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  vi.stubGlobal('HTMLElement', Element);
  const find = (node: Element, className: string): Element | null => {
    for (const child of node.children) {
      if (typeof child === 'string') continue;
      if (child.className.split(' ').includes(className)) return child;
      const nested = find(child, className);
      if (nested) return nested;
    }
    return null;
  };
  vi.spyOn(Element.prototype, 'querySelector').mockImplementation(function (this: Element, selector: string) {
    return selector.startsWith('.') ? find(this, selector.slice(1)) : null;
  });
  const c = emptyCharacter('Collector');
  c.mancer = { done: true };
  const label = 'Activate a particularly long special ability';
  c.inventory = [{ name: 'Wondrous item', type: 'loot', qty: 1, note: 'An item description.',
    automation: { uses: { max: 3, per: 'shortRest' }, actions: [{ id: 'activate', label }] } }];
  const share = vi.fn();
  const bus = new SheetBus();
  const root = renderSheetView({ character: c, bus, onRoll: () => true, onShare: share }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Loot')!.click();
  const table = find(root, 'loot-table')!;
  expect(table.querySelectorAll('th').map(cell => cell.text())).toEqual(['Item', 'Qty', 'Usage & actions', 'Tools']);
  const row = table.querySelectorAll('tbody')[0].querySelectorAll('tr')[0];
  const cells = row.querySelectorAll('td');
  expect(cells).toHaveLength(4);
  expect(cells[0].text()).toContain('Wondrous item');
  expect(cells[0].text()).not.toContain('loot');
  const actions = find(row, 'loot-actions')!;
  expect(actions.querySelectorAll('button').map(button => button.text())).toEqual([label]);
  expect(actions.text()).toContain('3/3 per short rest');
  const description = find(row, 'loot-description')!;
  const disclosure = find(row, 'loot-description-toggle')!;
  expect(description.hidden).toBe(true);
  expect(disclosure.attributes['aria-expanded']).toBe('false');
  await disclosure.click();
  expect(description.hidden).toBe(false);
  expect(description.text()).toBe('An item description.');
  expect(disclosure.attributes['aria-expanded']).toBe('true');
  Reflect.apply(row.listeners.get('click')!, row, [{ target: { closest: () => disclosure } }]);
  expect(description.hidden).toBe(false);
  Reflect.apply(row.listeners.get('click')!, row, [{ target: { closest: () => null } }]);
  expect(description.hidden).toBe(true);
  await disclosure.click();
  const tools = find(row, 'inventory-row-tools')!;
  expect(tools.querySelectorAll('button').map(button => button.ariaLabel)).toEqual([
    'Favorite Wondrous item', 'Post Wondrous item to chat', 'Offer Wondrous item for transfer', 'Delete Wondrous item',
  ]);
  await tools.querySelectorAll('button')[1].click();
  expect(share).toHaveBeenLastCalledWith({ category: 'item', item: c.inventory[0] });
  await tools.querySelectorAll('button')[2].click();
  expect(share).toHaveBeenLastCalledWith({ category: 'item', item: c.inventory[0] }, 1);
  c.usage['item:Wondrous item'] = { used: 2, per: 'shortRest' };
  bus.notify(false);
  await Promise.resolve();
  expect(find(root, 'loot-actions')!.text()).toContain('1/3 per short rest');
  expect(find(root, 'loot-description')!.hidden).toBe(false);
  await find(root, 'loot-description-toggle')!.click();
  expect(find(root, 'loot-description')!.hidden).toBe(true);
  const deletion = tools.querySelectorAll('button')[3].click();
  const dialog = (document.body as unknown as Element).querySelectorAll('dialog').at(-1)!;
  expect(dialog.text()).toContain('Delete Wondrous item');
  expect(c.inventory).toHaveLength(1);
  await dialog.querySelectorAll('button').find(button => button.text() === 'Delete')!.click();
  await deletion;
  expect(c.inventory).toHaveLength(0);
});

it('marks loot rarity and carried tiers but keeps active equipment names plain', async () => {
  const createElement = (tag: string) => {
    const node = new Element(tag);
    node.classList.add = (...names: string[]) => { node.className += ` ${names.join(' ')}`; };
    return node;
  };
  vi.stubGlobal('document', { body: new Element('body'), createElement,
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  let revision = '1';
  vi.stubGlobal('fetch', vi.fn(async (url: string) => new Response(JSON.stringify(url === '/api/compendium'
    ? { categories: [{ category: 'items', revision }, { category: 'consumables', revision: '1' }] }
    : url.endsWith('/items')
      ? { category: 'items', entries: [
        { id: 'plain', name: 'Plain', rarity: 'Common' },
        { id: 'relic', name: 'Relic', rarity: revision === '1' ? 'Uncommon' : 'Legendary' },
        { id: 'treasure', name: 'Treasure', rarity: 'Legendary' },
        { id: 'without-rarity', name: 'Without rarity' },
        { id: 'duplicate-a', name: 'Duplicate', rarity: 'Common' },
        { id: 'duplicate-b', name: 'Duplicate', rarity: 'Rare' },
      ] }
      : { category: 'consumables', entries: [
        { id: 'potion', name: 'Potion', rarity: 'Rare' },
        { id: 'herb', name: 'Herb', rarity: 'Foraged' },
      ] }))));
  await refreshInventoryRarities();
  const c = emptyCharacter('Collector');
  c.mancer = { done: true };
  c.inventory = [
    { name: 'Plain', type: 'gear', qty: 1, image: '/item-icons/lorc/potion-ball.svg' },
    { name: 'Relic', type: 'gear', qty: 1, note: 'Its description.' },
    { name: 'Potion', type: 'consumable', qty: 1 },
    { name: 'Treasure', type: 'loot', qty: 1 },
    { name: 'Herb', type: 'consumable', qty: 1 },
    { name: 'Duplicate', type: 'gear', qty: 1 },
    { name: 'Treasure', type: 'loot', qty: 1, custom: true },
    { name: 'Unknown', type: 'loot', qty: 1 },
    { name: 'Without rarity', type: 'loot', qty: 1, note: 'No assigned rarity.' },
  ];
  const weapon = (name: string, tier: number) => ({
    name, tier, slot: 'Primary' as const, damageType: 'phys' as const, trait: 'Agility' as const,
    range: 'Melee', damage: 'd6', hands: 1 as const, image: '/item-icons/lorc/broadsword.svg',
  });
  c.activeWeapons = [weapon('Equipped sword', 1)];
  c.activeArmor = { name: 'Equipped armor', score: 3, tier: 2, image: '/item-icons/lorc/breastplate.svg' };
  c.carriedWeapons = [weapon('Carried sword', 3)];
  c.carriedArmor = [{ name: 'Carried armor', score: 3, tier: 4, image: '/item-icons/lorc/breastplate.svg' }];
  const before = JSON.stringify(c.inventory);
  const changed = vi.fn();
  const bus = new SheetBus();
  const root = renderSheetView({ character: c, bus, onChange: changed, onRoll: () => true }) as unknown as Element;
  const grade = (node: Element) => node.querySelectorAll('span')
    .find(child => child.className.split(' ').includes('inventory-grade'));
  await root.querySelectorAll('button').find(button => button.text() === 'Equipment')!.click();
  for (const [name, level] of [['Equipped sword', 1], ['Equipped armor', 2], ['Carried sword', 3], ['Carried armor', 4]] as const) {
    const container = root.querySelectorAll(name.startsWith('Equipped') ? 'div' : 'tr')
      .find(node => (node.className === 'slot' || node.tag === 'tr') && node.text().includes(name))!;
    if (name.startsWith('Equipped')) {
      expect(grade(container)).toBeUndefined();
      expect(container.querySelectorAll('img')).toHaveLength(0);
    } else {
      expect(grade(container)?.className.split(' ')).toContain(`inventory-grade-${level}`);
      expect(grade(container)?.title).toBe(`Tier ${level}`);
      expect(grade(container)?.text()).toContain(`(Tier ${level})`);
      expect(container.querySelectorAll('img')).toHaveLength(1);
    }
  }
  for (const name of ['Equipped sword', 'Equipped armor']) {
    const active = root.querySelectorAll('div').find(node => node.className === 'slot' && node.text().includes(name))!;
    await active.querySelectorAll('button').find(button => button.text() === 'Unequip')!.click();
    const carried = root.querySelectorAll('tr').find(node => node.text().includes(name))!;
    expect(grade(carried)).toBeDefined();
    expect(carried.querySelectorAll('img')).toHaveLength(1);
    await carried.querySelectorAll('button').find(button => button.text() === 'Equip')!.click();
    const equipped = root.querySelectorAll('div').find(node => node.className === 'slot' && node.text().includes(name))!;
    expect(grade(equipped)).toBeUndefined();
    expect(equipped.querySelectorAll('img')).toHaveLength(0);
  }
  await root.querySelectorAll('button').find(button => button.text() === 'Loot')!.click();
  const rows = () => root.querySelectorAll('tr').filter(node => node.querySelectorAll('td').length);
  const sorted = ['Duplicate', 'Herb', 'Plain', 'Potion', 'Relic', 'Treasure', 'Treasure', 'Unknown', 'Without rarity'];
  sorted.forEach((name, i) => expect(rows()[i].text()).toContain(name));
  const classified = new Map([[2, 'inventory-grade-1'], [3, 'inventory-grade-3'], [4, 'inventory-grade-2'], [5, 'inventory-grade-4']]);
  for (const [index, expected] of classified) {
    expect(grade(rows()[index])?.className.match(/inventory-grade-[1-4]/)?.[0]).toBe(expected);
    expect(grade(rows()[index])?.title).not.toBe('Unclassified rarity');
  }
  for (const row of rows().filter((_, i) => !classified.has(i))) {
    expect(grade(row)?.className.split(' ')).toContain('inventory-grade-1');
    expect(grade(row)?.title).toBe('Unclassified rarity');
    expect(grade(row)?.text()).toContain('(Unclassified rarity)');
  }
  expect(rows()[4].querySelectorAll('img')[0].src).toBe('/item-icons/delapouite/backpack.svg');
  const toggle = rows()[4].querySelectorAll('button').find(button => button.className === 'loot-description-toggle')!;
  expect(toggle.ariaLabel).toBe("Show Relic's description (Uncommon rarity)");
  await toggle.click();
  expect(toggle.ariaLabel).toBe("Hide Relic's description (Uncommon rarity)");
  const unclassifiedToggle = rows()[8].querySelectorAll('button').find(button => button.className === 'loot-description-toggle')!;
  expect(unclassifiedToggle.ariaLabel).toBe("Show Without rarity's description (Unclassified rarity)");
  await unclassifiedToggle.click();
  expect(unclassifiedToggle.ariaLabel).toBe("Hide Without rarity's description (Unclassified rarity)");

  revision = '2';
  invalidateCompendium();
  await refreshInventoryRarities();
  changed.mockClear();
  bus.notify(false);
  await Promise.resolve();
  expect(grade(rows()[4])?.className.split(' ')).toContain('inventory-grade-4');
  expect(rows()[4].querySelectorAll('button').find(button => button.className === 'loot-description-toggle')?.ariaLabel)
    .toBe("Hide Relic's description (Legendary rarity)");
  expect(JSON.stringify(c.inventory)).toBe(before);
  expect(changed).not.toHaveBeenCalled();
});

it.each([
  ['loot', '/item-icons/delapouite/chest.svg'],
  ['gear', '/item-icons/delapouite/backpack.svg'],
  ['consumable', '/item-icons/lorc/standing-potion.svg'],
  ['class item', '/item-icons/lorc/gem-pendant.svg'],
] as const)('uses the %s category icon for new and existing custom loot', async (type, image) => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Collector');
  c.mancer = { done: true };
  const override = image === '/item-icons/delapouite/chest.svg'
    ? '/item-icons/delapouite/backpack.svg' : '/item-icons/delapouite/chest.svg';
  c.inventory = [
    { name: 'Old custom item', type, qty: 1, custom: true },
    { name: 'Custom artwork', type, qty: 1, custom: true, image: override },
    { name: 'Plain catalog item', type, qty: 1, note: 'Imported without artwork.' },
  ];
  const onChange = vi.fn();
  const onShare = vi.fn();
  const root = renderSheetView({ character: c, onRoll: () => true, onChange, onShare }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Loot')!.click();
  const row = (name: string) => root.querySelectorAll('tr').find(entry => entry.text().includes(name))!;
  expect(row('Old custom item').querySelectorAll('img')[0].src).toBe(image);
  expect(c.inventory[0].image).toBeUndefined();
  expect(row('Custom artwork').querySelectorAll('img')[0].src).toBe(override);
  expect(row('Plain catalog item').querySelectorAll('img')[0].src).toBe(image);
  expect(c.inventory[2].image).toBeUndefined();

  await root.querySelectorAll('button').find(button => button.ariaLabel === 'Add custom item')!.click();
  body.querySelectorAll('input').find(input => input.ariaLabel === 'Item name')!.value = 'New custom item';
  body.querySelectorAll('textarea')[0].value = 'A description.';
  body.querySelectorAll('select')[0].value = type;
  const form = body.querySelectorAll('form')[0];
  Reflect.apply(form.listeners.get('submit')!, form, [{ preventDefault() {} }]);
  const item = c.inventory.at(-1)!;
  expect(item).toEqual({ name: 'New custom item', note: 'A description.', type, qty: 1, custom: true, image });
  expect(normalizeSheet(JSON.parse(JSON.stringify(c)), 'Collector').inventory.at(-1))
    .toEqual({ ...item, instanceId: expect.stringMatching(/^item-/) });
  expect(onChange).toHaveBeenCalled();
  const newRow = row('New custom item');
  expect(newRow.querySelectorAll('img')[0].src).toBe(image);
  expect(newRow.querySelectorAll('button').find(button => button.className === 'loot-description-toggle')!.text())
    .toBe('New custom item (Unclassified rarity)');
  await newRow.querySelectorAll('button').find(button => button.ariaLabel === 'Post New custom item to chat')!.click();
  expect(onShare).toHaveBeenLastCalledWith({ category: 'item', item });
  await newRow.querySelectorAll('button').find(button => button.ariaLabel === 'Offer New custom item for transfer')!.click();
  expect(onShare).toHaveBeenLastCalledWith({ category: 'item', item }, 1);
});

it('offers matching inventory stacks together when only their artwork differs', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Collector');
  c.mancer = { done: true };
  const image = '/item-icons/delapouite/backpack.svg';
  const catalog = { category: 'items', id: 'supplies', values: { name: 'Supplies' } };
  c.inventory = [
    { name: 'Custom supplies', type: 'gear', qty: 1, custom: true },
    { name: 'Custom supplies', type: 'gear', qty: 1, custom: true, image },
    { name: 'Catalog supplies', type: 'gear', qty: 1, catalog },
    { name: 'Catalog supplies', type: 'gear', qty: 1, image, catalog: { ...catalog, values: { ...catalog.values, image } } },
  ];
  const onShare = vi.fn();
  const root = renderSheetView({ character: c, onRoll: () => true, onShare }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Loot')!.click();
  for (const [name, item] of [['Custom supplies', c.inventory[0]], ['Catalog supplies', c.inventory[2]]] as const) {
    await root.querySelectorAll('button').find(button => button.ariaLabel === `Offer ${name} for transfer`)!.click();
    const form = body.querySelectorAll('form').at(-1)!;
    expect(form.querySelectorAll('input')[0].value).toBe('2');
    Reflect.apply(form.listeners.get('submit')!, form, [{ preventDefault() {} }]);
    expect(onShare).toHaveBeenLastCalledWith({ category: 'item', item }, 2);
  }
});

it.each([['umbral-veil', 'Umbral Veil', 'rest'], ['dark-army', 'Dark Army', 'long rest']])(
  'shows and refreshes the host-owned use counter for %s', async (id, name, per) => {
    const body = new Element('body');
    vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
      createElementNS: (_namespace: string, tag: string) => new Element(tag),
      addEventListener: () => {}, removeEventListener: () => {} });
    vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
    vi.stubGlobal('requestAnimationFrame', () => {});
    const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
    const c = emptyCharacter('Caster');
    c.mancer = { done: true };
    c.loadout = [{ name, level: 8, domain: 'Dread', type: 'Spell', recall: 1, text: '',
      automation: catalog.entries.find(card => card.id === id)!.automation }];
    const bus = new SheetBus();
    const root = renderSheetView({ character: c, bus, onRoll: () => true }) as unknown as Element;
    await root.querySelectorAll('button').find(b => b.text() === 'Domain Cards')!.click();
    expect(root.text()).toContain(`1/1 per ${per}`);
    c.usage[`card:${name}`] = { used: 1, per: id === 'dark-army' ? 'longRest' : 'rest' };
    bus.notify(false);
    await Promise.resolve();
    expect(root.text()).toContain(`0/1 per ${per}`);
    expect(root.text()).not.toContain(`1/1 per ${per}`);
  });

it('opens the same Spellcast-trait Hideous Retribution reaction from its card and chat bus', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.traits.find(t => t.name === 'Instinct')!.spellcast = true;
  c.traits.find(t => t.name === 'Instinct')!.mod = 3;
  c.loadout = [{ name: 'Hideous Retribution', level: 2, domain: 'Dread', type: 'Spell', recall: 2, text: '',
    automation: catalog.entries.find(card => card.id === 'hideous-retribution')!.automation }];
  const bus = new SheetBus();
  const roll = vi.fn((_request: RollRequest) => true);
  const root = renderSheetView({ character: c, bus, onRoll: roll }) as unknown as Element;
  await root.querySelectorAll('button').find(b => b.text() === 'Domain Cards')!.click();
  expect(root.querySelectorAll('button').some(b => b.text().includes('Successful reaction'))).toBe(false);
  await root.querySelectorAll('button').find(b => b.text() === 'Reaction')!.click();
  const submit = async () => {
    await body.querySelectorAll('button').filter(b => b.text() === 'Roll to chat').at(-1)!.click();
    const request = roll.mock.calls.at(-1)![0] as unknown as RollRequest;
    expect(request.source?.split(',')).toEqual(expect.arrayContaining(['reaction', 'spellcast', 'trait:Instinct', 'featureAction:card:Hideous Retribution:reaction']));
    expect(request.source?.split(',')).not.toContain('action');
    expect(request.contributions).toContainEqual({ label: 'Instinct trait', expression: '3' });
  };
  await submit();
  expect(bus.featureAction?.('Hideous Retribution', 'reaction')).toBe(true);
  await submit();
});

it('task Z4: offers the live v2 Hideous Retribution reaction on an ally\'s damage and rolls it like v1\'s card reaction', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const catalog: CompendiumFile = JSON.parse(liveCatalogText('domain-cards'));
  const automation = catalog.entries.find(card => card.id === 'hideous-retribution')!.automation;
  expect(JSON.stringify(automation)).toContain('"offer":"allyDamage"');
  for (const spellcast of [true, false]) {
    const c = emptyCharacter('Caster');
    c.mancer = { done: true };
    c.traits.find(t => t.name === 'Instinct')!.spellcast = spellcast;
    c.traits.find(t => t.name === 'Instinct')!.mod = 3;
    c.loadout = [{ name: 'Hideous Retribution', level: 2, domain: 'Dread', type: 'Spell', recall: 2, text: '', automation: structuredClone(automation) }];
    const bus = new SheetBus();
    const roll = vi.fn((_request: RollRequest) => true);
    renderSheetView({ character: c, bus, onRoll: roll });
    const [reaction, ...others] = await bus.v2AllyDamageReactions!();
    expect(others).toEqual([]);
    // v1 titles the button like the trigger ("Hideous Retribution reaction") and disables it without a Spellcast trait.
    expect(reaction.text).toBe('Hideous Retribution reaction');
    expect(reaction.blocker ?? null).toBe(spellcast ? null : 'No Spellcast trait is available');
    if (!spellcast) continue;
    void reaction.run();
    for (let i = 0; i < 20 && !body.querySelectorAll('button').some(b => b.text() === 'Roll to chat'); i++)
      await new Promise(resolve => setTimeout(resolve, 0));
    await body.querySelectorAll('button').filter(b => b.text() === 'Roll to chat').at(-1)!.click();
    for (let i = 0; i < 20 && !roll.mock.calls.length; i++) await new Promise(resolve => setTimeout(resolve, 0));
    const request = roll.mock.calls.at(-1)![0] as unknown as RollRequest;
    expect(request.source?.split(',')).toEqual(expect.arrayContaining(['reaction', 'spellcast', 'trait:Instinct', 'featureAction:card:Hideous Retribution:reaction']));
    expect(request.source?.split(',')).not.toContain('action');
    expect(request.contributions).toContainEqual({ label: 'Instinct trait', expression: '3' });
  }
});

it('sends the selected Invigoration Hope amount to the host without paying or rolling locally', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.hope.on = 4;
  c.loadout = [{ name: 'Invigoration', level: 10, domain: 'Splendor', type: 'Spell', recall: 3, text: '',
    automation: { actions: [{ id: 'restore', label: 'Invigoration: roll Hope dice', hostOwned: true, resourceRoll: { resource: 'hope', sides: 6 } }] } }];
  const use = vi.fn(async () => {});
  const roll = vi.fn(() => true);
  const root = renderSheetView({ character: c, onRoll: roll, onFeature: use, supportsDomainCardAutomation: () => true }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  const clicking = root.querySelectorAll('button').find(button => button.text() === 'Invigoration: roll Hope dice')!.click();
  const dialog = body.querySelectorAll('dialog')[0];
  dialog.querySelectorAll('input')[0].value = '3';
  await dialog.querySelectorAll('button').find(button => button.text() === 'Continue')!.click();
  await clicking;
  expect(use).toHaveBeenCalledWith('card:Invigoration', 'restore', 3);
  expect(roll).not.toHaveBeenCalled();
  expect(c.hope.on).toBe(4);
});

it('uses Life Ward target selection without an extra confirmation dialog', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.hope.on = 6;
  c.loadout = [{ name: 'Life Ward', level: 4, domain: 'Splendor', type: 'Spell', recall: 1, text: '',
    automation: { deathMove: { kind: 'lifeWard' }, actions: [{ id: 'use', label: 'Life Ward', target: 'actor', cost: { hope: 3 } }] } }];
  const use = vi.fn(async () => {});
  const root = renderSheetView({ character: c, onRoll: () => true, onFeature: use }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  await root.querySelectorAll('button').find(button => button.text().startsWith('Life Ward ('))!.click();
  expect(use).toHaveBeenCalledWith('card:Life Ward', 'use');
  expect(body.querySelectorAll('dialog')).toHaveLength(0);
});

it('routes the single Second Wind card action to its shared picker and disables it on older hosts', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  const action = { id: 'use', label: 'Second Wind', splendorAction: 'secondWind' as const };
  c.loadout = [{ name: 'Second Wind', level: 3, domain: 'Splendor', type: 'Ability', recall: 2, text: '',
    automation: { uses: { max: 1, per: 'rest' }, actions: [action] } }];
  const picker = vi.fn(async () => {});
  const root = renderSheetView({ character: c, onRoll: () => true, onSplendor: picker, supportsSplendorAutomation: () => true }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  const buttons = root.querySelectorAll('button').filter(button => button.text() === 'Second Wind');
  expect(buttons).toHaveLength(1);
  await buttons[0].click();
  expect(picker).toHaveBeenCalledWith('card:Second Wind', action);
  const old = renderSheetView({ character: c, onRoll: () => true, onSplendor: picker }) as unknown as Element;
  await old.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  expect(old.querySelectorAll('button').find(button => button.text() === 'Second Wind')!.disabled).toBe(true);
});

it.each(['card', 'list'] as const)('does not offer recall for permanently vaulted Resurrection (%s view)', async view => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.vault = [{ name: 'Resurrection', level: 10, domain: 'Splendor', type: 'Spell', recall: 2, text: '', permanentlyVaulted: true }];
  const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  if (view === 'list') await root.querySelectorAll('button').find(button => button.ariaLabel === 'List view')!.click();
  expect(root.text()).toContain('Permanently vaulted');
  expect(root.querySelectorAll('button').some(button => button.text().includes('Recall to loadout'))).toBe(false);
  expect(c.loadout).toHaveLength(0);
});

it('positions visible cards before the next animation frame on initial render and sheet notifications', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('HTMLElement', Element);
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  const frames = vi.fn();
  vi.stubGlobal('requestAnimationFrame', frames);
  const cards = [new Element('article'), new Element('article')];
  const heights = [120, 80];
  const measured = cards.map((card, i) => Object.assign(card, {
    getBoundingClientRect: vi.fn(() => ({ height: heights[i] })),
  }));
  const grid = Object.assign(new Element('div'), { clientWidth: 700 });
  grid.append(...cards);
  const query = Element.prototype.querySelectorAll;
  vi.spyOn(Element.prototype, 'querySelectorAll').mockImplementation(function (this: Element, selector: string) {
    return selector === '.cards:not(.cards-list)' ? [grid] : query.call(this, selector);
  });
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  const bus = new SheetBus();
  let visible = true;
  renderSheetView({ character: c, bus, visible: () => visible, onRoll: () => true });
  const positioned = () => {
    expect(cards[0].style).toMatchObject({ width: '345px', left: '0px', top: '0px' });
    expect(cards[1].style).toMatchObject({ width: '345px', left: '355px', top: '0px' });
    expect(grid.style).toMatchObject({ height: '120px' });
  };
  positioned();
  expect(frames).toHaveBeenCalledTimes(1);
  for (const card of cards) Object.assign(card.style, { width: '', left: '', top: '' });
  bus.notify(false);
  await Promise.resolve();
  positioned();
  expect(frames).toHaveBeenCalledTimes(1);
  const reads = measured[0].getBoundingClientRect.mock.calls.length;
  visible = false;
  bus.notify(false);
  await Promise.resolve();
  expect(measured[0].getBoundingClientRect).toHaveBeenCalledTimes(reads);
});

it('keeps hidden nested roll controls hidden despite label layout styles', () => {
  const css = readFileSync(new URL('./sheet.css', import.meta.url), 'utf8');
  expect(css).toMatch(/\.dh-option-rolldlg\s+\[hidden\]\s*\{\s*display:\s*none\s*!important;\s*\}/);
});

it.each(['ordinary', 'initial', 'continuing'] as const)('shows Deathrun die removal only for a selected continuation (%s)', state => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const c = emptyCharacter('Hero');
  if (state !== 'ordinary') {
    const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
    const automation = catalog.entries.find(entry => entry.id === 'deathrun')!.automation!;
    addEffect(c, automation.actions![0].steps![0].effect!);
    if (state === 'continuing') {
      c.effects[0].deathrunRoll = { expression: '3d8', total: 12, rolls: [5, 4, 3] };
      c.effects[0].deathrunRemaining = [0, 2];
    }
  }
  const weapon = { name: 'Sword', slot: 'Primary' as const, trait: 'Strength' as const, range: 'Melee', damage: 'd8', damageType: 'phys' as const, hands: 1 as const, tier: 1 };
  openRollDialog(body as unknown as HTMLElement, c, 'Sword damage', [], rollBonus(c, ['damage'], weapon),
    () => true, () => {}, ['damage'], weapon);
  const control = body.querySelectorAll('label').find(label => label.text().includes('Remove one die from the first damage roll'));
  if (state !== 'continuing') {
    expect(control).toBeUndefined();
    return;
  }
  expect(control!.hidden).toBe(false);
  const select = control!.querySelectorAll('select')[0];
  expect(select.querySelectorAll('option').map(option => option.value)).toEqual(['0', '2']);
  expect(select.value).toBe('2');
  const row = body.querySelectorAll('div').find(div => div.className.includes('dh-deathrun-option-row'))!;
  expect(row.children[1]).toBe(control);
  expect(row.querySelectorAll('input')).toHaveLength(1);
  if (state === 'continuing') {
    const option = body.querySelectorAll('label').find(label => label.text().includes('Deathrun') && label.querySelectorAll('input').length)!;
    const checkbox = option.querySelectorAll('input')[0];
    checkbox.checked = false;
    checkbox.listeners.get('change')?.();
    expect(control!.hidden).toBe(true);
    checkbox.checked = true;
    checkbox.listeners.get('change')?.();
    expect(control!.hidden).toBe(false);
  }
});

it('previews mixed-pool Deathrun removal with doubled bonus damage', () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const c = emptyCharacter('Hero');
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  addEffect(c, catalog.entries.find(entry => entry.id === 'deathrun')!.automation!.actions![0].steps![0].effect!);
  c.effects[0].deathrunRoll = {
    expression: '(2d8+2d6+2)*2', total: 38, rolls: [3, 8, 2, 4],
    breakdown: [
      { label: 'Weapon', expression: '2d8+2d6', total: 17, rolls: [3, 8, 2, 4] },
      { label: 'Bonus', expression: '2', total: 2, rolls: [] },
      { label: 'Smite', expression: '19', total: 19, rolls: [] },
    ],
  };
  c.effects[0].deathrunRemaining = [0, 1, 2, 3];
  const weapon = { name: "Brawler's Strike", slot: 'Primary' as const, trait: 'Strength' as const, range: 'Melee', damage: 'd8+d6', damageType: 'phys' as const, hands: 1 as const, tier: 1 };
  openRollDialog(body as unknown as HTMLElement, c, 'Damage', [], rollBonus(c, ['damage'], weapon),
    () => true, () => {}, ['damage'], weapon);
  const preview = body.querySelectorAll('div').find(div => div.textContent.includes('Remaining damage:'))!;
  expect(preview.textContent).toContain('Remaining damage: 34.');
  const select = body.querySelectorAll('select').find(node => node.ariaLabel === 'Deathrun die to remove')!;
  select.value = '1';
  select.listeners.get('change')?.();
  expect(preview.textContent).toContain('Remaining damage: 22.');
});

it('preselects one Cruel Precision option and the highest current printed trait in weapon damage', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const c = emptyCharacter('Hero');
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  c.loadout = [{ name: 'Cruel Precision', level: 3, domain: 'Bone', type: 'Ability', recall: 1, text: '',
    automation: catalog.entries.find(entry => entry.id === 'cruel-precision')!.automation }];
  c.traits.find(trait => trait.name === 'Finesse')!.mod = 2;
  c.traits.find(trait => trait.name === 'Agility')!.mod = 1;
  addEffect(c, { name: 'Nimble', kind: 'buff', modifiers: [{ stat: 'trait.Agility', value: 3 }] });
  const weapon = { name: 'Sword', slot: 'Primary' as const, trait: 'Strength' as const, range: 'Melee', damage: 'd8', damageType: 'phys' as const, hands: 1 as const, tier: 1 };
  const rolls: RollRequest[] = [];
  openRollDialog(body as unknown as HTMLElement, c, 'Sword damage', [], rollBonus(c, ['damage'], weapon),
    request => { rolls.push(request); return true; }, () => {}, ['damage'], weapon);
  const option = body.querySelectorAll('label').find(label => label.text().includes('Cruel Precision') && label.querySelectorAll('input').length)!;
  expect(option.querySelectorAll('input')[0].checked).toBe(true);
  const traits = body.querySelectorAll('select').find(select => select.ariaLabel === 'Damage bonus trait')!;
  expect(traits.querySelectorAll('option').map(choice => choice.value)).toEqual(['Finesse', 'Agility']);
  expect(traits.value).toBe('Agility');
  traits.value = 'Finesse';
  traits.listeners.get('change')?.();
  await body.querySelectorAll('button').find(button => button.text() === 'Roll to chat')!.click();
  expect(rolls).toHaveLength(1);
  expect(rolls[0].contributions?.some(part => part.label.includes('Cruel Precision') && part.expression === '2')).toBe(true);
});

it('preserves ordinary option payments alongside a host-owned Deathrun activation', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const c = emptyCharacter('Hero');
  c.hope.on = 6;
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  c.loadout = [{ name: 'Deathrun', level: 10, domain: 'Bone', type: 'Ability', recall: 1, text: '',
    automation: catalog.entries.find(entry => entry.id === 'deathrun')!.automation }];
  c.features = [{ name: 'Ordinary option', source: 'Custom', text: '', automation: { rollOptions: [
    { id: 'bonus', label: 'Ordinary bonus', roll: 'attack', cost: { hope: 1 }, value: 1, defaultOn: true },
  ] } }];
  const weapon = { name: 'Sword', slot: 'Primary' as const, trait: 'Strength' as const, range: 'Melee', damage: 'd8', damageType: 'phys' as const, hands: 1 as const, tier: 1 };
  openRollDialog(body as unknown as HTMLElement, c, 'Attack', [], rollBonus(c, ['action', 'attack'], weapon),
    async request => {
      expect(request.hostOptions).toEqual([{ key: 'card:Deathrun', id: 'run', trait: undefined }]);
      c.hope.on -= 3;
      return true;
    }, () => {}, ['action', 'attack'], undefined, undefined, weapon);
  const run = body.querySelectorAll('label').find(label => label.text().includes('Deathrun') && label.querySelectorAll('input').length)!;
  run.querySelectorAll('input')[0].checked = true;
  run.querySelectorAll('input')[0].listeners.get('change')?.();
  await body.querySelectorAll('button').find(button => button.text() === 'Roll to chat')!.click();
  expect(c.hope.on).toBe(2);
});

it('keeps Vitality visible under Effects but removable only in edit mode, reversing its benefits', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.vitalityBenefits = ['hp', 'thresholds'];
  c.hp.slots = 7;
  const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as Element;
  await root.querySelectorAll('button').find(b => b.text() === 'Effects (1)')!.click();
  const remove = () => root.querySelectorAll('button').find(b => b.text() === 'Remove')!;
  expect(root.text()).toContain('Vitality');
  expect(remove().disabled).toBe(true);
  await remove().click();
  expect(c.hp.slots).toBe(7);
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  expect(remove().disabled).toBe(false);
  await remove().click();
  expect(c.hp.slots).toBe(6);
  expect(c.effects).toHaveLength(0);
  expect(c.vitalityBenefits).toEqual(['hp', 'thresholds']);
  expect(c.vitalityEffectRemoved).toBe(true);
});

it('shows Background pronouns in the header, synchronizes edits, and handles legacy mismatches', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.pronouns = 'she/her';
  c.description.Pronouns = 'they/them';
  let readOnly = false;
  const root = renderSheetView({ character: c, onRoll: () => true, readOnly: () => readOnly }) as unknown as Element;
  const header = () => root.querySelectorAll('p').find(p => p.className === 'name')!.text();
  const pronouns = () => root.querySelectorAll('textarea').find(input => input.ariaLabel === 'Pronouns')!;
  expect(header()).toBe('Hero (they/them)');
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  await root.querySelectorAll('button').find(b => b.text() === 'Background')!.click();
  expect(pronouns().value).toBe('they/them');
  pronouns().value = 'he/him';
  pronouns().listeners.get('input')?.();
  expect(header()).toContain(' (he/him)');
  expect(c.pronouns).toBe('he/him');
  expect(c.description.Pronouns).toBe('he/him');
  const saved = normalizeSheet(JSON.parse(JSON.stringify(c)), 'Hero');
  expect(saved.pronouns).toBe('he/him');
  expect(saved.description.Pronouns).toBe('he/him');
  pronouns().value = '';
  pronouns().listeners.get('input')?.();
  expect(header()).not.toContain('(');
  expect(c.pronouns).toBe('');
  expect(c.description.Pronouns).toBe('');
  c.pronouns = 'she/her';
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  expect(header()).toBe('Hero (she/her)');
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  expect(pronouns().value).toBe('she/her');
  readOnly = true;
  pronouns().value = 'blocked';
  pronouns().listeners.get('input')?.();
  expect(c.pronouns).toBe('she/her');
  expect(c.description.Pronouns).toBe('');
});

it('formats current class, multiclass and mixed heritage in the sheet header', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  vi.stubGlobal('HTMLInputElement', Element);
  vi.stubGlobal('HTMLTextAreaElement', Element);
  const c = emptyCharacter('Hero');
  Object.assign(c, { className: 'Wizard', subclass: 'School of Knowledge', domains: ['Codex', 'Splendor'],
    ancestry: 'Human / Giant', community: 'Highborne', transformation: 'Vampire', player: 'Player' });
  c.mancer = { done: true, choices: { ...emptyChoices(), ancestry: 'Human', ancestry2: 'Giant' } };
  c.levelUps = [{ level: 5, advancements: [{ type: 'multiclass',
    multiclass: { className: 'Ranger', subclass: 'Ranger: Wayfinder', domain: 'Sage' } }] }];
  const bus = new SheetBus();
  const changed = vi.fn();
  const root = renderSheetView({ character: c, bus, onRoll: () => true, onChange: changed }) as unknown as Element;
  const lines = (view: Element) => view.querySelectorAll('div').filter(div => div.className === 'sub').map(div => div.text());
  expect(lines(root)).toEqual([
    'Class: Wizard - School of Knowledge', 'Multiclass: Ranger - Wayfinder - Domain: Sage',
    'Domains: Codex & Splendor', 'Heritage: Highborne Vampire Human-Giant', 'Played by Player',
  ]);
  expect(c.ancestry).toBe('Human / Giant');
  const saves = changed.mock.calls.length;

  Object.assign(c, { className: 'Bard', subclass: 'Troubadour', ancestry: 'Simiah',
    community: 'Ridgeborne', transformation: 'Shapeshifter', ancestryFeature: 'Clamber' });
  bus.notify(false);
  await Promise.resolve();
  expect(lines(root)).toEqual([
    'Class: Bard - Troubadour', 'Multiclass: Ranger - Wayfinder - Domain: Sage',
    'Domains: Codex & Splendor', 'Heritage: Ridgeborne Shapeshifter Simiah', 'Played by Player',
  ]);
  expect(c.mancer.choices?.ancestry).toBe('Human');
  expect(c.mancer.choices?.ancestry2).toBe('Giant');
  expect(changed).toHaveBeenCalledTimes(saves);

  const readOnly = renderSheetView({ character: c, onRoll: () => true, onChange: changed, readOnly: () => true }) as unknown as Element;
  expect(lines(readOnly)).toEqual(lines(root));
  expect(changed).toHaveBeenCalledTimes(saves);
});

it('formats testing-character multiclasses without losing their domains', () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Tester');
  c.mancer = { done: true };
  Object.assign(c, { testingCharacter: true, className: 'Wizard', subclass: 'School',
    ancestry: 'Elf / Orc', community: 'Wildborne' });
  c.testingBuild = { className: 'Wizard', subclass: 'Wizard: School', stage: 'mastery', level: 10,
    ancestry: 'Elf', ancestry2: 'Orc', community: 'Wildborne', multiclasses: [
      { className: 'Bard', subclass: 'Bard: Troubadour', stage: 'foundation', domain: 'Grace' },
      { className: 'Warrior', subclass: 'Warrior: Call of the Brave', stage: 'mastery', domain: 'Blade' },
    ] };
  const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as Element;
  expect(root.querySelectorAll('div').filter(div => div.className === 'sub').map(div => div.text())).toEqual([
    'Class: Wizard - School', 'Multiclass: Bard - Troubadour - Domain: Grace',
    'Multiclass: Warrior - Call of the Brave - Domain: Blade', 'Domains: ', 'Heritage: Wildborne Elf-Orc',
  ]);
});

it('omits missing header identity parts and separators for incomplete and legacy sheets', () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const cases: Array<{ stored: Partial<CharacterSheet>; expected: string[] }> = [
    { stored: {}, expected: ['Domains: '] },
    { stored: { className: 'Ranger', ancestry: 'Human', community: 'Wildborne' },
      expected: ['Class: Ranger', 'Domains: ', 'Heritage: Wildborne Human'] },
    { stored: { subclass: 'Wayfinder', transformation: 'Ghost' },
      expected: ['Class: Wayfinder', 'Domains: ', 'Heritage: Ghost'] },
    { stored: { className: 'Druid', subclass: 'Circle: Ancient', ancestry: 'Elf / Human' },
      expected: ['Class: Druid - Circle: Ancient', 'Domains: ', 'Heritage: Elf-Human'] },
    { stored: { community: 'Underborne', transformation: 'Vampire' },
      expected: ['Domains: ', 'Heritage: Underborne Vampire'] },
    { stored: { className: 'Ranger', subclass: '  ', ancestry: '  ', community: '  ', transformation: '  ' },
      expected: ['Class: Ranger', 'Domains: '] },
    { stored: JSON.parse('{"className":null,"subclass":null,"ancestry":null,"community":null}'),
      expected: ['Domains: '] },
    { stored: JSON.parse('{"className":"Bard","levelUps":[{"level":5,"advancements":[{"type":"multiclass","multiclass":{"className":"Ranger"}}]}]}'),
      expected: ['Class: Bard', 'Multiclass: Ranger', 'Domains: '] },
  ];
  for (const { stored, expected } of cases) {
    const c = normalizeSheet(stored, 'Legacy');
    const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as Element;
    expect(root.querySelectorAll('div').filter(div => div.className === 'sub').map(div => div.text())).toEqual(expected);
  }
});

it('defaults edit mode off and gates base traits, Proficiency, names, background and Experiences', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hp.slots = 6;
  c.experiences = [{ name: 'Survivor', mod: 2 }];
  c.traits[0].mod = 3;
  addEffect(c, { name: 'Trait buff', kind: 'buff', modifiers: [{ stat: 'trait.Agility', value: 5 }] });
  const changed = vi.fn();
  const root = renderSheetView({ character: c, onRoll: () => true, onChange: changed }) as unknown as Element;
  const toggle = () => root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!;
  const prof = () => root.querySelectorAll('div').find(node => node.dataset.kind === 'prof')!;
  expect(toggle().attributes['aria-checked']).toBe('false');
  expect(root.querySelectorAll('span').find(node => node.text() === 'Edit mode')!.className).toBe('sheet-edit-label muted');
  expect(prof().querySelectorAll('button').every(b => b.disabled)).toBe(true);
  expect(root.querySelectorAll('button').some(b => b.text() === 'Add a transformation')).toBe(false);
  await root.querySelectorAll('button').find(b => b.text() === 'Background')!.click();
  expect(root.querySelectorAll('textarea').every(input => input.readOnly)).toBe(true);
  changed.mockClear();
  await toggle().click();
  expect(changed).not.toHaveBeenCalled();
  expect(toggle().attributes['aria-checked']).toBe('true');
  expect(root.querySelectorAll('span').find(node => node.text() === 'Edit mode')!.className).toBe('sheet-edit-label');
  expect(prof().querySelectorAll('button').every(b => !b.disabled)).toBe(true);
  expect(root.querySelectorAll('textarea').every(input => !input.readOnly)).toBe(true);
  const trait = root.querySelectorAll('input').find(input => input.ariaLabel === 'Agility base modifier')!;
  expect(trait.value).toBe('3');
  trait.value = '99';
  trait.listeners.get('change')?.();
  expect(c.traits[0].mod).toBe(99);
  expect(traitTotal(c, 'Agility')).toBe(104);
  const negative = root.querySelectorAll('input').find(input => input.ariaLabel === 'Agility base modifier')!;
  negative.value = '-99';
  negative.listeners.get('change')?.();
  expect(c.traits[0].mod).toBe(-99);
  const invalid = root.querySelectorAll('input').find(input => input.ariaLabel === 'Agility base modifier')!;
  for (const value of ['100', '-100', '1.5']) {
    invalid.value = value;
    invalid.listeners.get('change')?.();
    expect(c.traits[0].mod).toBe(-99);
    expect(invalid.validationMessage).toContain('-99 to +99');
  }
  const name = root.querySelectorAll('input').find(input => input.ariaLabel === 'Character name')!;
  name.value = 'Renamed';
  name.listeners.get('input')?.();
  expect(c.name).toBe('Hero');
  name.listeners.get('blur')?.();
  expect(c.name).toBe('Renamed');
  const experience = root.querySelectorAll('input').find(input => input.ariaLabel === 'Experience 1 name')!;
  experience.value = 'Explorer';
  experience.listeners.get('input')?.();
  const bonus = root.querySelectorAll('input').find(input => input.ariaLabel === 'Experience 1 bonus')!;
  bonus.value = '5';
  bonus.listeners.get('change')?.();
  expect(c.experiences[0]).toEqual({ name: 'Explorer', mod: 5 });
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Add Experience')!.click();
  expect(c.experiences).toHaveLength(2);
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Delete Experience 1')!.click();
  expect(c.experiences).toHaveLength(1);
  await toggle().click();
  expect(root.querySelectorAll('input').some(input => input.ariaLabel === 'Character name')).toBe(false);
  expect(root.querySelectorAll('textarea').every(input => input.readOnly)).toBe(true);
});

it('commits header and Background names only on blur, preserving other text edits and read-only gating', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.description.Name = 'Hero';
  let readOnly = false;
  const changed = vi.fn();
  const root = renderSheetView({ character: c, onRoll: () => true, onChange: changed,
    readOnly: () => readOnly }) as unknown as Element;
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  await root.querySelectorAll('button').find(b => b.text() === 'Background')!.click();
  for (const label of ['Character name', 'Name']) {
    const input = [...root.querySelectorAll('input'), ...root.querySelectorAll('textarea')].find(input => input.ariaLabel === label)!;
    const before = JSON.stringify(c);
    changed.mockClear();
    input.listeners.get('blur')?.();
    expect(changed).not.toHaveBeenCalled();
    for (const value of ['R', 'Ren', 'Renamed']) {
      input.value = value;
      input.listeners.get('input')?.();
      input.listeners.get('change')?.();
      expect(JSON.stringify(c)).toBe(before);
      expect(changed).not.toHaveBeenCalled();
    }
    input.value = `${label} finished`;
    input.listeners.get('blur')?.();
    expect(c.name).toBe(`${label} finished`);
    expect(c.description.Name).toBe(c.name);
    expect(changed).toHaveBeenCalledOnce();
    input.listeners.get('blur')?.();
    expect(changed).toHaveBeenCalledOnce();
    input.value = 'Hero';
    input.listeners.get('blur')?.();
    expect(c.name).toBe('Hero');
    expect(c.description.Name).toBe('Hero');
    expect(changed).toHaveBeenCalledTimes(2);
  }
  const other = root.querySelectorAll('textarea').find(input => input.ariaLabel in c.description && input.ariaLabel !== 'Name')!;
  other.value = 'Updated description';
  other.listeners.get('input')?.();
  expect(c.description[other.ariaLabel]).toBe('Updated description');
  const name = root.querySelectorAll('input').find(input => input.ariaLabel === 'Character name')!;
  changed.mockClear();
  name.value = 'Blocked rename';
  readOnly = true;
  name.listeners.get('blur')?.();
  expect(c.name).toBe('Hero');
  expect(changed).not.toHaveBeenCalled();
});

it('deletes domain cards only from this character in Card and List views', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.loadout = [{ name: 'Active', level: 1, domain: 'Blade', type: 'Ability', recall: 1, text: '' }];
  c.vault = [{ ...c.loadout[0], name: 'Vaulted' }];
  const other = structuredClone(c);
  const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as Element;
  await root.querySelectorAll('button').find(b => b.text() === 'Domain Cards')!.click();
  expect(root.querySelectorAll('button').some(b => b.ariaLabel.startsWith('Remove '))).toBe(false);
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Remove Active from this character')!.click();
  expect(c.loadout).toHaveLength(0);
  expect(other.loadout).toHaveLength(1);
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'List view')!.click();
  const summary = root.querySelectorAll('summary')[0];
  expect(summary.querySelectorAll('button').some(b => b.ariaLabel === 'Remove Vaulted from this character')).toBe(true);
  await summary.querySelectorAll('button').find(b => b.ariaLabel === 'Remove Vaulted from this character')!.click();
  expect(c.vault).toHaveLength(0);
  expect(other.vault).toHaveLength(1);
});

it('edits contiguous capacities and keeps Armor overrides additive and persistent across rests', () => {
  const c = emptyCharacter('Hero');
  c.hp.slots = 6;
  c.hp.on = 5;
  c.stress.on = 4;
  c.activeArmor = { name: 'Armor', score: 3, tier: 1 };
  addEffect(c, { name: 'Armor buff', kind: 'buff', modifiers: [{ stat: 'armorScore', value: 2 }] });
  setTrackSlots(c, 'hp', 9);
  expect(c.hp.slots).toBe(9);
  expect(c.hp.on).toBe(5);
  setTrackSlots(c, 'hp', 3);
  expect(c.hp).toEqual({ total: 12, slots: 3, on: 3 });
  c.permanentHp = 2;
  addEffect(c, { name: 'HP lock', kind: 'debuff', lockedHp: 1, until: 'rest' });
  setTrackSlots(c, 'hp', 0);
  expect(c.hp.slots).toBe(3);
  setTrackSlots(c, 'stress', 2);
  expect(c.stress).toEqual({ total: 12, slots: 2, on: 2 });
  setTrackSlots(c, 'armor', 6);
  expect(derivedStats(c).armorSlots).toBe(6);
  expect(statBreakdown(c).armor).toContainEqual({ label: 'Manual override', value: 1 });
  const restored = structuredClone(c);
  syncDerived(restored);
  applyRest(restored, 'long');
  expect(derivedStats(restored).armorSlots).toBe(6);
  restored.activeArmor!.score = 4;
  syncDerived(restored);
  expect(restored.armorTrack.slots).toBe(7);
  setTrackSlots(restored, 'armor', 4);
  expect(statBreakdown(restored).armor).toContainEqual({ label: 'Manual override', value: -2 });
  setTrackSlots(restored, 'armor', 6);
  expect(restored.effects.find(isManualOverride)?.modifiers).toEqual([]);
  expect(restored.effects.find(isManualOverride)?.manualChanges).toEqual({ hp: -3, stress: -4 });
});

it('combines all manual changes without double-counting and reverses only manual adjustments', () => {
  const c = emptyCharacter('Hero');
  c.hp.slots = 6;
  c.evasion = 10;
  c.activeArmor = { name: 'Armor', score: 3, tier: 1 };
  addEffect(c, { name: 'Buff', kind: 'buff', modifiers: [{ stat: 'trait.Agility', value: 5 }, { stat: 'evasion', value: 2 }] });
  setTrackSlots(c, 'hp', 8);
  setTrackSlots(c, 'stress', 4);
  setManualStat(c, 'proficiency', 3);
  setManualStat(c, 'trait.Agility', 5);
  setManualStat(c, 'evasion', 12);
  setTrackSlots(c, 'armor', 4);
  setManualStat(c, 'trait.Agility', 7);
  expect(c.effects.filter(isManualOverride)).toHaveLength(1);
  const effect = c.effects.find(isManualOverride)!;
  expect(effect.manualChanges).toEqual({ hp: 2, stress: -2, proficiency: 2, 'trait.Agility': 7, evasion: 2 });
  expect(effect.text).toContain('HP slots: +2');
  expect(effect.text).toContain('Stress slots: -2');
  expect(effect.text).toContain('Agility base trait: +7');
  expect(effect.text).toContain('Evasion: +2');
  expect(derivedStats(c)).toMatchObject({ evasion: 14, proficiency: 3, armorSlots: 4 });
  expect(traitTotal(c, 'Agility')).toBe(12);
  expect(statBreakdown(c).evasion).toContainEqual({ label: 'Manual override', value: 2 });
  const restored = structuredClone(c);
  applyRest(restored, 'long');
  expect(restored.effects.find(isManualOverride)?.manualChanges).toEqual(effect.manualChanges);
  c.hp.slots++;
  c.evasion++;
  c.traits[0].mod++;
  removeManualOverride(c, effect);
  expect(c.hp.slots).toBe(7);
  expect(c.stress.slots).toBe(6);
  expect(c.proficiency.on).toBe(1);
  expect(c.evasion).toBe(11);
  expect(c.traits[0].mod).toBe(1);
  expect(derivedStats(c).armorSlots).toBe(3);
  expect(c.effects.map(item => item.name)).toEqual(['Buff']);
});

it('clears reverted adjustments and migrates existing Armor-only overrides into the combined effect', () => {
  const c = emptyCharacter('Hero');
  setManualStat(c, 'trait.Strength', -5);
  setManualStat(c, 'trait.Strength', 0);
  expect(c.effects.filter(isManualOverride)).toHaveLength(0);
  addEffect(c, { name: 'Manual override', kind: 'debuff', modifiers: [{ stat: 'armorScore', value: -1 }] }, 'manual:armor-slots');
  setManualStat(c, 'evasion', 2);
  expect(c.effects.filter(isManualOverride)).toHaveLength(1);
  expect(c.effects.find(isManualOverride)?.modifiers).toEqual([{ stat: 'armorScore', value: -1 }]);
  setManualStat(c, 'evasion', 0);
  expect(c.effects.filter(isManualOverride)).toHaveLength(1);
  setTrackSlots(c, 'armor', 0);
  expect(c.effects.filter(isManualOverride)).toHaveLength(0);
});

it('presents a friendly manual source and hides only the override Armor badge', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  addEffect(c, { name: 'Armor buff', kind: 'buff', modifiers: [{ stat: 'armorScore', value: 2 }] }, 'Armor feature');
  setTrackSlots(c, 'armor', 3);
  const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as Element;
  await root.querySelectorAll('button').find(b => b.text() === 'Effects (2)')!.click();
  const cards = root.querySelectorAll('div').filter(node => node.className === 'feat hope');
  const manual = cards.find(node => node.text().includes('Manual override'))!;
  const other = cards.find(node => node.text().includes('Armor buff'))!;
  expect(manual.text()).toContain('from sheet edit mode');
  expect(manual.text()).not.toContain('manual:armor-slots');
  expect(manual.querySelectorAll('div').filter(node => node.className === 'badges')).toEqual([]);
  expect(other.text()).toContain('from Armor feature');
  expect(other.querySelectorAll('div').find(node => node.className === 'badges')!.text()).toContain('armorScore +2');
  expect(derivedStats(c).armorSlots).toBe(3);
  expect(statBreakdown(c).armor).toContainEqual({ label: 'Manual override', value: 1 });
});

it('edits base Evasion rather than its buffed total and records Proficiency pip edits', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.evasion = 10;
  addEffect(c, { name: 'Evasion buff', kind: 'buff', modifiers: [{ stat: 'evasion', value: 3 }] });
  const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as Element;
  expect(root.querySelectorAll('input').some(input => input.ariaLabel === 'Evasion base value')).toBe(false);
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  const evasion = root.querySelectorAll('input').find(input => input.ariaLabel === 'Evasion base value')!;
  expect(evasion.value).toBe('10');
  evasion.value = '15';
  evasion.listeners.get('change')?.();
  expect(derivedStats(c).evasion).toBe(18);
  const proficiency = root.querySelectorAll('div').find(node => node.dataset.kind === 'prof')!;
  await proficiency.querySelectorAll('button')[3].click();
  expect(c.proficiency.on).toBe(4);
  expect(c.effects.find(isManualOverride)?.manualChanges).toEqual({ evasion: 5, proficiency: 3 });
  await root.querySelectorAll('button').find(b => b.text() === 'Effects (2)')!.click();
  expect(root.text()).toContain('Evasion: +5');
  expect(root.text()).toContain('Proficiency: +3');
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  expect(root.querySelectorAll('button').find(b => b.text() === 'Remove')!.disabled).toBe(false);
  expect(root.querySelectorAll('button').filter(b => b.text() === 'Remove')[1].disabled).toBe(true);
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  await root.querySelectorAll('button').filter(b => b.text() === 'Remove')[1].click();
  expect(c.evasion).toBe(10);
  expect(c.proficiency.on).toBe(1);
  expect(c.effects.filter(isManualOverride)).toEqual([]);
});

it('uses resource pips for capacities only in edit mode and retains normal marking otherwise', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.hp.slots = 6;
  const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as Element;
  const track = (kind: string) => root.querySelectorAll('div').find(node => node.dataset.kind === kind)!;
  await track('hp').querySelectorAll('button')[2].click();
  expect(c.hp.on).toBe(3);
  expect(track('hp').querySelectorAll('button')[8].disabled).toBe(true);
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  await track('hp').querySelectorAll('button')[8].click();
  expect(c.hp.slots).toBe(9);
  expect(c.hp.on).toBe(3);
  await track('hp').querySelectorAll('button')[4].click();
  expect(c.hp.slots).toBe(4);
  await track('stress').querySelectorAll('button')[8].click();
  expect(c.stress.slots).toBe(9);
  await track('armor').querySelectorAll('button')[0].click();
  expect(c.armorTrack.slots).toBe(1);
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  await track('armor').querySelectorAll('button')[0].click();
  expect(c.armorTrack.on).toBe(1);
  expect(c.armorTrack.slots).toBe(1);
});

it('offers the token editor only in edit mode, refreshes artwork without saving the sheet and surfaces failures', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const edit = vi.spyOn(artworkEditor, 'editTokenArtwork').mockResolvedValueOnce('/a/new.png')
    .mockRejectedValueOnce(new Error('Invalid image'));
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  const bus = new SheetBus();
  const changed = vi.fn();
  const root = renderSheetView({ character: c, actorId: 'hero', bus, onChange: changed, onRoll: () => true }) as unknown as Element;
  expect(root.querySelectorAll('div').some(node => node.ariaLabel === 'Edit character image')).toBe(false);
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  const portrait = root.querySelectorAll('div').find(node => node.ariaLabel === 'Edit character image')!;
  expect(portrait.text()).toContain('Edit image');
  changed.mockClear();
  await portrait.click();
  await vi.waitFor(() => expect(root.querySelectorAll('img')).toHaveLength(1));
  expect(edit.mock.calls[0][0]).toBe('hero');
  expect(bus.artwork).toBe('/a/new.png');
  expect(changed).not.toHaveBeenCalled();
  bus.artwork = '/a/from-other-window.png';
  bus.notify(false);
  await Promise.resolve();
  expect(changed).not.toHaveBeenCalled();
  const next = root.querySelectorAll('div').find(node => node.ariaLabel === 'Edit character image')!;
  await next.click();
  await vi.waitFor(() => expect(root.text()).toContain('Could not update character image: Invalid image'));
  await root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!.click();
  expect(root.querySelectorAll('input').some(input => input.files)).toBe(false);
});

it('never lets edit mode bypass a disabled actor and restores it only after re-enabling', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  vi.stubGlobal('HTMLInputElement', Element);
  vi.stubGlobal('HTMLTextAreaElement', Element);
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  const bus = new SheetBus();
  let readOnly = false;
  const root = renderSheetView({ character: c, bus, readOnly: () => readOnly, onRoll: () => true }) as unknown as Element;
  const toggle = () => root.querySelectorAll('button').find(b => b.ariaLabel === 'Edit mode')!;
  await toggle().click();
  const staleInput = root.querySelectorAll('input').find(input => input.ariaLabel === 'Agility base modifier')!;
  readOnly = true;
  bus.notify();
  await Promise.resolve();
  expect(toggle().disabled).toBe(true);
  expect(toggle().attributes['aria-checked']).toBe('false');
  expect(root.querySelectorAll('input').some(input => input.ariaLabel === 'Agility base modifier')).toBe(false);
  staleInput.value = '99';
  staleInput.listeners.get('change')?.();
  expect(c.traits[0].mod).toBe(0);
  await toggle().click();
  expect(toggle().attributes['aria-checked']).toBe('false');
  readOnly = false;
  bus.notify();
  await Promise.resolve();
  expect(toggle().disabled).toBe(false);
  expect(toggle().attributes['aria-checked']).toBe('true');
});

it('switches both zones globally without saving character data and preserves expanded full cards', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  let state: CardPreferenceState = { view: 'card', pending: false, error: '' };
  const listeners: Array<(state: CardPreferenceState) => void> = [];
  const preferences: CardPreferences = {
    subscribe(listener) { listeners.push(listener); listener(state); },
    load: async () => {},
    save: async view => { state = { ...state, view }; listeners.forEach(listener => listener(state)); },
  };
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.loadout = [{ name: 'Active', level: 2, domain: 'Codex', type: 'Spell', recall: 1, text: 'Full active text',
    automation: { resources: [{ id: 'tokens', label: 'Tokens', max: 3, initial: 2 }] } }];
  c.resources = { tokens: 2 };
  c.vault = [{ name: 'Vaulted', level: 1, domain: 'Arcana', type: 'Ability', recall: 2, text: 'Full vaulted text' }];
  const changed = vi.fn();
  const share = vi.fn();
  const views = [c, structuredClone(c)].map(character => renderSheetView({
    character, onRoll: () => true, onChange: changed, onShare: share, cardPreferences: preferences,
  }) as unknown as Element);
  for (const root of views) await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  changed.mockClear();
  const [root] = views;
  expect(root.querySelectorAll('details')).toHaveLength(0);
  const switches = root.querySelectorAll('button').filter(button => ['Card view', 'List view'].includes(button.ariaLabel));
  expect(switches).toHaveLength(2);
  expect(switches[0].attributes['aria-pressed']).toBe('true');
  await switches[1].click();
  for (const view of views) {
    const rows = view.querySelectorAll('details');
    expect(rows).toHaveLength(2);
    expect(rows.every(row => !row.open)).toBe(true);
    const summaries = view.querySelectorAll('summary');
    expect(summaries.map(row => row.children.slice(0, 4).map(child => (child as Element).text())))
      .toEqual([['2', 'Active', 'Codex', '\u26A1 1'], ['1', 'Vaulted', 'Arcana', '\u26A1 2']]);
    expect(rows[0].text()).toContain('Full active text');
    expect(rows[0].querySelectorAll('input').length).toBeGreaterThan(0);
    expect(rows[1].text()).toContain('Full vaulted text');
  }
  const row = root.querySelectorAll('details')[0];
  row.open = true;
  row.listeners.get('toggle')?.();
  await root.querySelectorAll('button').find(button => button.ariaLabel === 'Post Active to chat')!.click();
  expect(row.open).toBe(true);
  expect(share).toHaveBeenCalledWith({ category: 'domain', item: c.loadout[0] });
  await root.querySelectorAll('button').find(button => button.ariaLabel === 'Card view')!.click();
  await root.querySelectorAll('button').find(button => button.ariaLabel === 'List view')!.click();
  expect(root.querySelectorAll('details')[0].open).toBe(true);
  const search = root.querySelectorAll('input').find(input => input.ariaLabel === 'Search vault cards')!;
  search.value = 'missing';
  search.listeners.get('input')?.();
  expect(root.querySelectorAll('details')[1].hidden).toBe(true);
  expect(changed).not.toHaveBeenCalled();
});

it('retains feature row expansion by name and source after authoritative sheet replacements', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Adventurer');
  c.mancer = { done: true };
  c.features = [
    { name: 'Shared name', source: 'Class: First', text: 'First description' },
    { name: 'Shared name', source: 'Class: Second', text: 'Second description' },
  ];
  c.heritage = [{ name: 'Heritage', source: 'Ancestry', text: 'Heritage description' }];
  const changed = vi.fn();
  const bus = new SheetBus();
  const root = renderSheetView({ character: c, bus, onChange: changed, onRoll: () => true }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.ariaLabel === 'List view')!.click();
  const rows = () => root.querySelectorAll('details');
  for (const index of [0, 2]) {
    rows()[index].open = true;
    rows()[index].listeners.get('toggle')?.();
  }
  changed.mockClear();
  Object.assign(c, structuredClone(c));
  c.features.reverse();
  c.features[1].text = 'Updated first description';
  bus.notify(false);
  await Promise.resolve();
  expect(rows().map(row => row.open)).toEqual([false, true, true]);
  expect(rows()[1].text()).toContain('Updated first description');
  rows()[1].open = false;
  rows()[1].listeners.get('toggle')?.();
  Object.assign(c, structuredClone(c));
  bus.notify(false);
  await Promise.resolve();
  expect(rows().map(row => row.open)).toEqual([false, false, true]);
  expect(changed).not.toHaveBeenCalled();
});

it('preserves expanded loadout and vault rows after Rune Ward and chat-triggered sheet replacements', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  const ward = catalog.entries.find(entry => entry.id === 'rune-ward')!;
  const stealth = catalog.entries.find(entry => entry.id === 'stealth-expertise')!;
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.loadout = [
    { name: ward.name, level: 1, domain: 'Arcana', type: 'Spell', recall: 0, text: ward.text!, automation: ward.automation },
    { name: stealth.name, level: 4, domain: 'Midnight', type: 'Ability', recall: 0, text: stealth.text!, automation: stealth.automation },
  ];
  c.vault = [{ name: 'Vaulted', level: 1, domain: 'Codex', type: 'Spell', recall: 1, text: 'Vault description' }];
  const bus = new SheetBus();
  const changed = vi.fn();
  const onFeature = vi.fn(async () => {
    Object.assign(c, structuredClone(c));
    c.resources!['rune-ward'] = 1;
    c.usage['card:Rune Ward'] = { used: 1, per: 'rest' };
  });
  const root = renderSheetView({ character: c, bus, onChange: changed, onRoll: () => true, onFeature,
    supportsDomainCardAutomation: () => true }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  await root.querySelectorAll('button').find(button => button.ariaLabel === 'List view')!.click();
  const rows = () => root.querySelectorAll('details');
  for (const row of rows()) {
    row.open = true;
    row.listeners.get('toggle')?.();
  }
  changed.mockClear();
  await root.querySelectorAll('button').find(button => button.text() === 'Infuse trinket')!.click();
  expect(onFeature).toHaveBeenCalledWith('card:Rune Ward', 'infuse', undefined);
  expect(rows().map(row => row.open)).toEqual([true, true, true]);
  expect(root.querySelectorAll('button').find(button => button.text() === 'Infuse trinket')!.disabled).toBe(true);

  rows()[0].open = false;
  rows()[0].listeners.get('toggle')?.();
  Object.assign(c, structuredClone(c), { stress: { ...c.stress, on: c.stress.on + 1 } });
  bus.notify(false);
  await Promise.resolve();
  expect(rows().map(row => row.open)).toEqual([false, true, true]);
  expect(changed).not.toHaveBeenCalled();
});

it('disables Teleport casts on unsupported hosts and after its long-rest use is spent', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  const entry = catalog.entries.find(item => item.id === 'teleport')!;
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.loadout = [{ name: entry.name, domain: 'Codex', level: 5, type: 'Spell', recall: 2,
    text: entry.text ?? '', spellcast: 'Knowledge', automation: entry.automation }];
  for (const [supported, spent, disabled] of [[false, false, true], [true, false, false], [true, true, true]]) {
    c.usage = spent ? { 'card:Teleport': { used: 1, per: 'longRest' } } : {};
    const root = renderSheetView({ character: c, onRoll: () => true, supportsDomainCardAutomation: () => supported }) as unknown as Element;
    await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
    expect(root.querySelectorAll('button').find(button => button.text() === 'Spellcast roll')!.disabled).toBe(disabled);
  }
});

it('displays loadout and vault cards by ascending level without reordering the sheet data', async () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  const card = (name: string, level: number) => ({
    name, level, domain: 'Codex', type: 'Ability' as const, recall: 1, text: '',
  });
  c.loadout = [card('Loadout 5', 5), card('Loadout 1', 1), card('Loadout 3', 3)];
  c.vault = [card('Vault 4', 4), card('Vault 2', 2)];
  const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  const names = root.querySelectorAll('div')
    .filter(element => element.className === 'dcard')
    .map(element => element.querySelectorAll('span').find(child => child.className === 'nm')!.text());
  expect(names).toEqual(['Loadout 1', 'Loadout 3', 'Loadout 5', 'Vault 2', 'Vault 4']);
  expect(c.loadout.map(item => item.name)).toEqual(['Loadout 5', 'Loadout 1', 'Loadout 3']);
  expect(c.vault.map(item => item.name)).toEqual(['Vault 4', 'Vault 2']);
});

it('rolls Arcane Barrage only after a successful send and charges the chosen Hope once', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  const entry = catalog.entries.find(item => item.id === 'book-of-illiat')!;
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.hope.on = 4;
  c.loadout = [{ name: entry.name, domain: 'Codex', level: 1, type: 'Grimoire', recall: 2, text: entry.text ?? '', spells: structuredClone(entry.spells) }];
  const requests: RollRequest[] = [];
  let connected = false;
  const root = renderSheetView({ character: c, onRoll: request => { requests.push(request); return connected; } }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  const barrage = root.querySelectorAll('button').find(button => button.text() === 'Arcane Barrage');
  expect(root.querySelectorAll('button').map(button => button.text()).filter(text => /Arcane|Telepathy|Recall/.test(text))).toContain('Arcane Barrage');
  await barrage!.click();
  const dialog = body.querySelectorAll('dialog')[0];
  const input = dialog.querySelectorAll('input')[0];
  const go = dialog.querySelectorAll('button').find(button => button.text() === 'Spend Hope and roll')!;
  input.value = '5';
  await go.click();
  expect(requests).toHaveLength(0);
  expect(c.hope.on).toBe(4);
  input.value = '3';
  await go.click();
  expect(c.hope.on).toBe(4);
  expect(c.usage['card:Book of Illiat/Arcane Barrage']).toBeUndefined();
  connected = true;
  await go.click();
  expect(requests.at(-1)?.expression).toBe('3d6');
  expect(c.hope.on).toBe(1);
  expect(c.usage['card:Book of Illiat/Arcane Barrage'].used).toBe(1);
});

it('gives Bloodbath one cast control and sends without duplicate browser-side payment', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  const entry = catalog.entries.find(item => item.id === 'bloodbath')!;
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.hope.on = 4;
  c.traits.find(trait => trait.name === 'Knowledge')!.spellcast = true;
  c.loadout = [{ name: entry.name, domain: 'Blood', level: 9, type: 'Spell', recall: 2,
    text: entry.text ?? '', spellcast: 'Knowledge', automation: entry.automation }];
  const requests: RollRequest[] = [];
  let connected = false;
  const root = renderSheetView({ character: c, onRoll: request => { requests.push(request); return connected; },
    supportsBloodAutomation: () => true, supportsPartyFeatures: () => true }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  expect(root.querySelectorAll('button').filter(button => button.text() === 'Spellcast roll')).toHaveLength(0);
  const cast = root.querySelectorAll('button').filter(button => button.text().startsWith('Bloodbath ('));
  expect(cast).toHaveLength(1);
  await cast[0].click();
  let send = body.querySelectorAll('button').find(button => button.text() === 'Roll to chat')!;
  await send.click();
  expect(c.hope.on).toBe(4);
  expect(c.usage['card:Bloodbath']).toBeUndefined();
  connected = true;
  await send.click();
  expect(requests.at(-1)?.source).toContain('featureAction:card:Bloodbath:use');
  expect(requests.at(-1)?.source).toContain('spellcast');
  expect(c.hope.on).toBe(4);
  expect(c.usage['card:Bloodbath']).toBeUndefined();
});

it('does not spend Hope or a rest use when Arcane Barrage is canceled', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  const entry = catalog.entries.find(item => item.id === 'book-of-illiat')!;
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.hope.on = 4;
  c.loadout = [{ name: entry.name, domain: 'Codex', level: 1, type: 'Grimoire', recall: 2, text: entry.text ?? '', spells: structuredClone(entry.spells) }];
  const onRoll = vi.fn(() => true);
  const root = renderSheetView({ character: c, onRoll }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  await root.querySelectorAll('button').find(button => button.text() === 'Arcane Barrage')!.click();
  const dialog = body.querySelectorAll('dialog')[0];
  await dialog.querySelectorAll('button').find(button => button.text() === 'Cancel')!.click();
  expect(dialog.open).toBe(false);
  expect(c.hope.on).toBe(4);
  expect(c.usage['card:Book of Illiat/Arcane Barrage']).toBeUndefined();
  expect(onRoll).not.toHaveBeenCalled();
});

it('disables Homet spells on old hosts and independently when their uses are exhausted', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  const entry = catalog.entries.find(item => item.id === 'book-of-homet')!;
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.loadout = [{ name: entry.name, domain: 'Codex', level: 7, type: 'Grimoire', recall: 0, text: entry.text ?? '',
    spellcast: 'Knowledge', spells: structuredClone(entry.spells) }];
  const old = renderSheetView({ character: c, onRoll: () => true }) as unknown as Element;
  await old.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  expect(old.querySelectorAll('button').filter(button => button.text() === 'Spellcast roll').every(button => button.disabled)).toBe(true);
  c.usage['card:Book of Homet/Pass Through'] = { used: 1, per: 'rest' };
  const supported = renderSheetView({ character: c, onRoll: () => true, supportsDomainCardAutomation: () => true }) as unknown as Element;
  await supported.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  const spells = supported.querySelectorAll('button').filter(button => button.text() === 'Spellcast roll');
  expect(spells).toHaveLength(2);
  expect(spells.map(button => button.disabled)).toEqual([true, false]);
});

it('allows Banish difficulty to be adjusted and cleared on the card', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  const entry = catalog.entries.find(item => item.id === 'banish')!;
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.loadout = [{ name: entry.name, domain: 'Codex', level: 6, type: 'Spell', recall: 0,
    text: entry.text ?? '', automation: entry.automation, banishDifficulty: 18 }];
  const onChange = vi.fn();
  const root = renderSheetView({ character: c, onRoll: () => true, onChange }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  onChange.mockClear();
  const input = root.querySelectorAll('input').find(element => element.ariaLabel === 'Banish difficulty')!;
  expect(input.value).toBe('18');
  input.value = '17';
  input.listeners.get('change')?.();
  expect(c.loadout[0].banishDifficulty).toBe(17);
  input.value = '';
  input.listeners.get('change')?.();
  expect(c.loadout[0].banishDifficulty).toBeUndefined();
  expect(onChange).toHaveBeenCalledTimes(2);
});

it('swaps Codex-Touched with the selected vault card without paying Recall', async () => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('domain-cards'));
  const entry = catalog.entries.find(item => item.id === 'codex-touched')!;
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.stress.on = 0;
  const card = (name: string, domain = 'Codex') => ({ name, domain, level: 1, type: 'Ability' as const, recall: 2, text: '' });
  c.loadout = [{ ...card(entry.name), automation: entry.automation }, card('two'), card('three'), card('four')];
  c.vault = [card('Replacement', 'Arcana')];
  const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as Element;
  await root.querySelectorAll('button').find(button => button.text() === 'Domain Cards')!.click();
  await root.querySelectorAll('button').find(button => button.text() === 'Swap with vault')!.click();
  const dialog = body.querySelectorAll('dialog')[0];
  const replacement = dialog.querySelectorAll('button').find(button => button.text() === 'Replacement')!;
  const fourth = c.loadout.pop()!;
  await replacement.click();
  expect(c.loadout[0].name).toBe('Codex-Touched');
  expect(c.usage['card:Codex-Touched:action:swap']).toBeUndefined();
  c.loadout.push(fourth);
  await replacement.click();
  expect(c.loadout.map(item => item.name)).toContain('Replacement');
  expect(c.vault.map(item => item.name)).toContain('Codex-Touched');
  expect(c.stress.on).toBe(0);
  expect(c.usage['card:Codex-Touched:action:swap']).toMatchObject({ used: 1, per: 'rest' });
});
