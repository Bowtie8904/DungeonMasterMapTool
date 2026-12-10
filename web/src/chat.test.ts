import { describe, expect, it, vi } from 'vitest';
import { adversaryDamageTaken, automationRollsView, keptRolls, renderLogEntry, rollDetails } from './chat';
import { setItemLinkClaimer } from './item-links';
import { installFakeDom, type FakeElement } from './test-support/fake-dom';
import type { ChatMessage, RollMessage } from './protocol';
import { sharedText } from './daggerheart/text-catalog';

const message: RollMessage = {
  id: 1, ts: 0, fromId: 'player', from: 'Player', kind: 'duality',
  expression: '2d12-1d6+3', rolls: [9, 4, -2], total: 14,
};

it('renders public and whispered emotes distinctly without interpreting their text as reports', () => {
  class Element {
    className = '';
    children: Array<Element | string> = [];
    append(...children: Array<Element | string>) { this.children.push(...children); }
    setAttribute() {}
    get text(): string { return this.children.map(child => typeof child === 'string' ? child : child.text).join(''); }
    find(cls: string): Element | undefined {
      return this.className.split(' ').includes(cls) ? this : this.children.flatMap(child => typeof child === 'string' ? [] : [child])
        .map(child => child.find(cls)).find(Boolean);
    }
  }
  vi.stubGlobal('document', { createElement: () => new Element(), createElementNS: () => new Element() });
  try {
    for (const toId of [undefined, 'dm']) {
      const m: ChatMessage = { id: 1, ts: 0, fromId: 'player', from: 'Mara', text: 'Mara says hello.', emote: true, toId };
      const card = renderLogEntry({ kind: 'chat', m }, 'player') as unknown as Element;
      expect(card.className).toContain('emote');
      expect(card.find('message-text')!.children).toEqual(['Mara says hello.']);
      expect(!!card.find('whisper-label')).toBe(!!toId);
      expect(card.className).not.toContain('action-report');
    }
    const regular = renderLogEntry({ kind: 'chat', m: {
      id: 2, ts: 0, fromId: 'player', from: 'Mara', text: 'Mara says hello.',
    } }, 'player') as unknown as Element;
    expect(regular.className).not.toContain('emote');

    const reaction = renderLogEntry({ kind: 'chat', m: {
      id: 3, ts: 0, fromId: 'dm', from: 'DM',
      text: 'Erzmagier Phylax · Agility Reaction - make an Agility Reaction Roll.',
      reactionPrompt: { trait: 'Agility' },
    } }, 'player') as unknown as Element;
    expect(reaction.find('reaction-banner')?.text).toBe(sharedText('chat.reactionPrompt', { trait: 'Agility' }));
    expect(reaction.text).not.toContain('Erzmagier Phylax');
    expect(reaction.text).not.toContain('Make an Agility Reaction Roll');

    const group = renderLogEntry({ kind: 'chat', m: {
      id: 4, ts: 0, fromId: 'dm', from: 'DM', text: 'Group Action Roll', groupActionPrompt: { id: 'grp123', trait: 'Agility' },
    } }, 'player') as unknown as Element;
    expect(group.className).toContain('group-action-report');
    expect(group.find('group-action-banner')?.text).toBe(sharedText('chat.groupActionPrompt', { trait: 'Agility' }));
  } finally { vi.unstubAllGlobals(); }
});

it('renders structured Help an Ally announcements as a themed card', () => {
  class Element {
    className = '';
    children: Array<Element | string> = [];
    append(...children: Array<Element | string>) { this.children.push(...children); }
    setAttribute() {}
    get text(): string { return this.children.map(child => typeof child === 'string' ? child : child.text).join(''); }
    find(cls: string): Element | undefined {
      return this.className.split(' ').includes(cls) ? this : this.children.flatMap(child => typeof child === 'string' ? [] : [child])
        .map(child => child.find(cls)).find(Boolean);
    }
  }
  vi.stubGlobal('document', { createElement: () => new Element(), createElementNS: () => new Element() });
  try {
    const card = renderLogEntry({ kind: 'chat', m: {
      id: 8, ts: 0, fromId: 'helper-id', from: 'Aria', text: 'legacy fallback',
      helpAlly: { helper: 'Aria', ally: 'Bram', die: 10, feature: 'Epic Poetry', hopeSpent: 1, evasion: 1 },
    } }, 'helper-id') as unknown as Element;
    expect(card.className).toContain('help-ally-report');
    expect(card.find('help-ally-banner')?.text).toBe(sharedText('chat.banner.helpAlly') + sharedText('help.card.die', { die: 10 }));
    expect(card.find('help-ally-pair')?.text).toBe('Aria→Bram');
    expect(card.find('help-ally-details')?.text).toContain('Epic Poetry');
    expect(card.find('help-ally-details')?.text).toContain(sharedText('help.card.hopeSpent', { amount: 1 }));
    expect(card.find('help-ally-bonus')?.text).toBe(sharedText('help.helperArmor', { amount: 1 }));
    expect(card.text).not.toContain('legacy fallback');
  } finally { vi.unstubAllGlobals(); }
});

it('renders a dice preset roll with only its report sentence, whose items are claimed once', async () => {
  installFakeDom();
  try {
    const claim = vi.fn();
    setItemLinkClaimer(claim);
    const preset = { command: 'forage', name: 'Forage', args: ['dark swamp', '1'],
      rows: [{ name: 'Find', sides: 6, values: [6], labels: ['Rope'], items: [0] }, { name: 'Portions', sides: 4, values: [3], total: 3 }],
      items: [{ name: 'Rope' }], report: 'In the dark swamp you find 3 portions of Rope.',
      reportParts: ['In the dark swamp you find 3 portions of ', { item: 0 }, '.'] };
    const roll: RollMessage = { id: 3, ts: 0, fromId: 'p1', from: 'Mara', expression: '1d6+1d4', rolls: [6, 3], total: 9, preset };
    const card = renderLogEntry({ kind: 'roll', m: roll }, 'p1') as unknown as FakeElement;
    expect(card.classList.contains('dice-preset-report')).toBe(true);
    expect(card.querySelector('.preset-banner')!.text()).toBe('Forage');
    expect(card.querySelector('.preset-tag')).toBeNull();
    expect(card.querySelector('.preset-subtitle')).toBeNull();
    expect(card.querySelector('.preset-sentence')!.text()).toBe('In the dark swamp you find 3 portions of Rope.');
    expect(card.querySelector('.preset-results')).toBeNull();
    await card.querySelector('.item-link.claimable')!.click();
    expect(claim).toHaveBeenCalledWith(roll, 0, 'Rope');
    // Only the player who rolled claims its items; the others see the name.
    const other = renderLogEntry({ kind: 'roll', m: roll }, 'p2') as unknown as FakeElement;
    expect(other.querySelector('.item-link.claimable')).toBeNull();
    expect(other.querySelector('.item-link')!.text()).toBe('Rope');
    const claimed = renderLogEntry({ kind: 'roll', m: { ...roll, preset: { ...preset, items: [{ name: 'Rope', claimedBy: { actorId: 'hero', name: 'Hero' } }] } } },
      'p1') as unknown as FakeElement;
    expect(claimed.querySelector('.item-link.claimable')).toBeNull();
    expect(claimed.querySelector('.item-link.claimed')!.text()).toBe('Rope');
  } finally { setItemLinkClaimer(undefined); vi.unstubAllGlobals(); }
});

it('links the items a rest report names, claimable by the resting player only', async () => {
  installFakeDom();
  try {
    const claim = vi.fn();
    setItemLinkClaimer(claim);
    const m: ChatMessage = { id: 4, ts: 0, fromId: 'p1', from: 'Mara',
      text: ['SHORT REST', 'Mara took 1 downtime move', '• Kit: 1d6 = 2: Rope', '• Kit: 1d6 = 3: Rope'].join('\n'),
      itemLinks: [{ line: 2, name: 'Rope' }, { line: 3, name: 'Rope', claimedBy: { actorId: 'hero', name: 'Hero' } }] };
    const card = renderLogEntry({ kind: 'chat', m }, 'p1') as unknown as FakeElement;
    const lines = card.querySelectorAll('.rest-moves li');
    expect(lines[0].text()).toBe('Kit: 1d6 = 2: Rope');
    await lines[0].querySelector('.item-link.claimable')!.click();
    expect(claim).toHaveBeenCalledWith(m, 0, 'Rope');
    expect(lines[1].querySelector('.item-link.claimable')).toBeNull();
    expect(lines[1].querySelector('.item-link.claimed')!.text()).toBe('Rope');
    const other = renderLogEntry({ kind: 'chat', m }, 'p2') as unknown as FakeElement;
    expect(other.querySelector('.item-link.claimable')).toBeNull();
  } finally { setItemLinkClaimer(undefined); vi.unstubAllGlobals(); }
});

it('renders a dice preset roll without a report as its rows: labels, and one total per row of numbers', () => {
  installFakeDom();
  try {
    const card = renderLogEntry({ kind: 'roll', m: { id: 4, ts: 0, fromId: 'p1', from: 'Mara', expression: '1d12+2d6', rolls: [5, 4, 5], total: 14,
      preset: { command: 'loot', name: 'Pocket loot', args: [],
        rows: [{ name: 'Item', sides: 12, values: [5], labels: ['Silver ring'] }, { name: 'Coins', sides: 6, values: [4, 5], total: 9 }] } } },
    'p1') as unknown as FakeElement;
    const results = card.querySelectorAll('.preset-result');
    expect(results.map(result => result.querySelector('.preset-face')!.text())).toEqual(['Silver ring', '9']);
    expect(results[1].querySelector('.preset-dice')!.text()).toBe('4 + 5');
    expect(card.querySelector('.preset-sentence')).toBeNull();
    expect(card.querySelector('.roll-total')).toBeNull();
  } finally { vi.unstubAllGlobals(); }
});

it('renders a dice preset of numbers alone without a report as an ordinary roll titled with the preset name', () => {
  installFakeDom();
  try {
    const card = renderLogEntry({ kind: 'roll', m: { id: 5, ts: 0, fromId: 'p1', from: 'Mara', expression: '2d6+1d4', rolls: [4, 5, 2], total: 11,
      preset: { command: 'brawl', name: 'Brawl', args: [], rows: [{ name: 'Fists', sides: 6, values: [4, 5], total: 9 }, { name: 'Kick', sides: 4, values: [2], total: 2 }] } } },
    'p1') as unknown as FakeElement;
    expect(card.classList.contains('dice-preset-report')).toBe(true);
    expect(card.querySelector('.preset-banner')).toBeNull();
    expect(card.querySelector('.roll-title')!.text()).toBe('Brawl');
    expect(card.querySelectorAll('.roll-die').length).toBe(3);
    expect(card.querySelector('.roll-total strong')!.text()).toBe('11');
    expect(card.querySelector('.preset-results')).toBeNull();
  } finally { vi.unstubAllGlobals(); }
});

it('renders a plain d2 as a coin with its number', () => {
  installFakeDom();
  try {
    const d2 = renderLogEntry({ kind: 'roll', m: { id: 4, ts: 0, fromId: 'p1', from: 'Mara', expression: '1d2', rolls: [2], total: 2 } },
      'p1') as unknown as FakeElement;
    expect(d2.querySelector('.die-face.d2 strong')!.text()).toBe('2');
    expect(d2.querySelector('.roll-total strong')!.text()).toBe('2');
  } finally { vi.unstubAllGlobals(); }
});

it('renders party inventory moves as a party card for players and on the DM chat page', () => {
  installFakeDom();
  try {
    const party = sharedText('party.event.party');
    for (const viewer of ['p1', 'dm']) {
      const put = renderLogEntry({ kind: 'chat', m: {
        id: 9, ts: 0, fromId: 'p1', from: 'Kaelen', text: 'legacy fallback',
        partyEvent: { direction: 'put', category: 'item', quantity: 2, item: { name: 'Stamina Potion', type: 'consumable', qty: 1 } },
      } }, viewer) as unknown as FakeElement;
      expect(put.className.split(' ')).toEqual(['entry', 'party-report']);
      expect(put.querySelector('.message-sender')!.text()).toBe('Kaelen');
      expect(put.querySelector('time')).not.toBeNull();
      expect(put.querySelector('.party-banner')!.text()).toBe(sharedText('party.title') + sharedText('party.event.put'));
      expect(put.querySelector('.party-pair')!.text()).toBe(`Kaelen→${party}`);
      expect(put.querySelector('.party-chest svg')).not.toBeNull();
      expect(put.querySelector('.party-arrow')!.ariaHidden).toBe('true');
      expect(put.querySelector('.party-item b')!.text()).toBe(sharedText('party.event.quantity', { quantity: 2 }));
      expect(put.querySelector('.party-item .item-name')!.text()).toContain('Stamina Potion');
      expect(put.querySelector('.party-item .inventory-grade')).toBeNull();
      expect(put.text()).not.toContain('legacy fallback');
      expect(put.querySelector('.message-text')).toBeNull();
    }
    const take = renderLogEntry({ kind: 'chat', m: {
      id: 10, ts: 0, fromId: 'p2', from: 'Mira', text: 'legacy fallback', partyEvent: { direction: 'take', category: 'gold', quantity: 15 },
    } }, 'p2') as unknown as FakeElement;
    expect(take.querySelector('.party-banner span')!.text()).toBe(sharedText('party.event.take'));
    expect(take.querySelector('.party-pair')!.text()).toBe(`${party}→Mira`);
    expect(take.querySelector('.party-item')!.text()).toBe(`15 ${sharedText('party.event.gold')}`);
    const armor = renderLogEntry({ kind: 'chat', m: {
      id: 11, ts: 0, fromId: 'dm', from: 'DM', text: 'legacy fallback',
      partyEvent: { direction: 'put', category: 'armor', quantity: 1, item: { name: 'Chainmail', score: 4, major: 7, severe: 15, tier: 3 } },
    } }, 'p1') as unknown as FakeElement;
    expect(armor.querySelector('.party-pair')!.text()).toBe(`${sharedText('chat.gmName')}→${party}`);
    expect(armor.querySelector('.party-item .item-name')!.text()).toContain('Chainmail');
    expect(armor.querySelector('.party-item .inventory-grade')).toBeNull();
    const whisper = renderLogEntry({ kind: 'chat', m: {
      id: 12, ts: 0, fromId: 'p2', from: 'Mira', toId: 'dm', text: 'whispered', partyEvent: { direction: 'take', category: 'gold', quantity: 1 },
    } }, 'p2') as unknown as FakeElement;
    expect(whisper.querySelector('.party-banner')).toBeNull();
  } finally { vi.unstubAllGlobals(); }
});

describe('roll breakdowns', () => {
  it('labels each mixed-pool die in attributed, legacy, doubled and secret rolls', () => {
    class Element {
      className = '';
      classList = { add() {}, remove() {}, contains: () => false };
      addEventListener() {}
      children: Array<Element | string> = [];
      attrs = new Map<string, string>();
      append(...children: Array<Element | string>) { this.children.push(...children); }
      setAttribute(key: string, value: string) { this.attrs.set(key, value); }
      get text(): string { return this.children.map(child => typeof child === 'string' ? child : child.text).join(''); }
      find(cls: string): Element | undefined {
        return this.className.split(' ').includes(cls) ? this : this.children.flatMap(child => typeof child === 'string' ? [] : [child])
          .map(child => child.find(cls)).find(Boolean);
      }
    }
    vi.stubGlobal('document', { createElement: () => new Element(), createElementNS: () => new Element() });
    try {
      const base = { ...message, kind: 'dice' as const, expression: '2d8+2d6+1', rolls: [7, 3, 5, 2], total: 18 };
      for (const roll of [
        { ...base, breakdown: [{ label: 'Brawler damage', expression: '2d8+2d6', rolls: [7, 3, 5, 2], total: 17 }] },
        base,
        { ...base, expression: '(2d8kh1+2d6)*2', total: 28,
          breakdown: [{ label: 'Brawler damage', expression: '2d8kh1+2d6', rolls: [7, 3, 5, 2], total: 14 }] },
        { ...base, secret: true },
      ]) {
        const card = renderLogEntry({ kind: 'roll', m: roll }, 'player') as unknown as Element;
        const dice = card.find('roll-dice')!.children as Element[];
        expect(dice.map(die => die.find('roll-die-name')!.text)).toEqual(['d8', 'd8', 'd6', 'd6']);
        expect(dice.map(die => die.attrs.get('aria-label'))).toEqual(roll.secret
          ? ['d8: secret', 'd8: secret', 'd6: secret', 'd6: secret']
          : roll.expression.includes('kh1')
            ? ['d8: 7', 'd8: 3 (discarded)', 'd6: 5', 'd6: 2']
            : ['d8: 7', 'd8: 3', 'd6: 5', 'd6: 2']);
      }
    } finally { vi.unstubAllGlobals(); }
  });

  it('shows the source on hover and the breakdown on click, both as top-layer popovers', () => {
    let rowBounds = { left: 570, top: 650, bottom: 680 };
    let sidebarLeft = 540;
    class Element {
      id = '';
      role = '';
      className = '';
      tabIndex = -1;
      children: Array<Element | string> = [];
      parentElement: Element | null = null;
      attrs = new Map<string, string>();
      listeners = new Map<string, Array<(event?: unknown) => void>>();
      style: Record<string, string> = {};
      popoverShown = false;
      classList = {
        add: (name: string) => { if (!this.classList.contains(name)) this.className += ` ${name}`; },
        remove: (name: string) => { this.className = this.className.split(' ').filter(value => value !== name).join(' '); },
        contains: (name: string) => this.className.split(' ').includes(name),
      };
      get isConnected() { return true; }
      append(...children: Array<Element | string>) {
        for (const child of children) if (typeof child !== 'string') child.parentElement = this;
        this.children.push(...children);
      }
      setAttribute(key: string, value: string) { this.attrs.set(key, value); }
      addEventListener(type: string, handler: (event?: unknown) => void) { this.listeners.set(type, [...this.listeners.get(type) ?? [], handler]); }
      fire(type: string, event: Record<string, unknown> = {}) {
        for (const handler of this.listeners.get(type) ?? []) handler({ target: this, preventDefault() {}, ...event });
      }
      showPopover() { this.popoverShown = true; }
      hidePopover() { this.popoverShown = false; }
      focus() {}
      contains(node: unknown): boolean { return node === this || this.children.some(child => typeof child !== 'string' && child.contains(node)); }
      querySelectorAll(selector: string): Element[] {
        const classes = selector.split('.').filter(Boolean);
        const all = (node: Element): Element[] => node.children.flatMap(child => typeof child === 'string' ? [] : [child, ...all(child)]);
        return all(this).filter(node => classes.every(name => node.classList.contains(name)));
      }
      closest(selector: string) {
        return selector === '.sidebar' ? { getBoundingClientRect: () => ({ left: sidebarLeft }) } : null;
      }
      getBoundingClientRect() {
        return { ...rowBounds, height: this.className.includes('roll-source-preview')
          ? Math.min(200, Number.parseFloat(this.style.maxHeight)) : rowBounds.bottom - rowBounds.top };
      }
      get textContent(): string { return this.children.map(child => typeof child === 'string' ? child : child.textContent).join(''); }
      find(cls: string): Element | undefined {
        return this.className.split(' ').includes(cls) ? this : this.children.flatMap(child => typeof child === 'string' ? [] : [child])
          .map(child => child.find(cls)).find(Boolean);
      }
    }
    vi.stubGlobal('document', { createElement: () => new Element(), createElementNS: () => new Element() });
    vi.stubGlobal('window', { innerWidth: 800, innerHeight: 700 });
    try {
      const card = renderLogEntry({ kind: 'roll', m: {
        ...message, kind: 'damage', expression: '1d8+5', rolls: [3, 4, 1], total: 8,
        rollSource: { name: 'Sword', text: 'Weapon rules', source: 'Weapon' },
        breakdown: [{ label: 'Combo Strike rolls', expression: '2d4', rolls: [4, 1], total: 5,
          rollSource: { name: 'Combo Strike', text: '**Combo rules**', source: 'Brawler' } }],
      } }, 'player') as unknown as Element;
      expect(card.find('roll-breakdown')).toBeUndefined();
      const area = card.find('roll-area')!;
      expect(area.find('roll-title')!.find('roll-source-preview')).toBeUndefined();
      const preview = area.find('roll-source-preview')!;
      expect(preview.attrs.get('popover')).toBe('manual');
      expect(preview.textContent).toBe(`WeaponSwordWeapon rules${sharedText('chat.roll.breakdownHint')}`);
      expect(area.attrs.get('aria-describedby')).toBe(preview.id);
      expect(area.attrs.get('role')).toBe('button');
      expect(area.tabIndex).toBe(0);

      area.fire('mouseenter');
      expect(preview.popoverShown).toBe(true);
      expect(preview.className).toContain('open');
      expect(preview.style.width).toBe('400px');
      expect(preview.style.left).toBe('132px');
      expect(preview.style.top).toBe('488px');
      area.fire('keydown', { key: 'Escape' });
      expect(preview.popoverShown).toBe(false);
      area.fire('focus');
      expect(preview.popoverShown).toBe(true);
      area.fire('blur');
      expect(preview.popoverShown).toBe(true);
      area.fire('mouseleave');
      expect(preview.popoverShown).toBe(false);

      area.fire('mouseenter');
      area.fire('click');
      const breakdown = area.find('roll-breakdown')!;
      expect(breakdown.attrs.get('popover')).toBe('manual');
      expect(breakdown.popoverShown).toBe(true);
      expect(area.attrs.get('aria-expanded')).toBe('true');
      expect(preview.popoverShown).toBe(false);
      expect(breakdown.find('roll-formula')!.textContent).toBe('1d8+5');
      const row = breakdown.find('has-row-source')!;
      // A row's own source is a card left of the breakdown, not the chat, and closes with it.
      const rowCard = row.find('roll-source-preview')!;
      expect(rowCard.attrs.get('popover')).toBe('manual');
      expect(rowCard.textContent).toBe('BrawlerCombo StrikeCombo rules');
      expect(row.tabIndex).toBe(0);
      expect(row.attrs.get('aria-describedby')).toBe(rowCard.id);
      row.fire('mouseenter');
      expect(rowCard.popoverShown).toBe(true);
      expect(rowCard.style.left).toBe(`${570 - 8 - 400}px`);
      row.fire('mouseleave');
      expect(rowCard.popoverShown).toBe(false);
      row.fire('mouseenter');
      expect(breakdown.find('roll-detail-total')!.textContent).toBe(`${sharedText('chat.roll.result')}8`);
      // A click inside the panel leaves it open; one on the roll closes it and the source returns.
      area.fire('click', { target: row });
      expect(breakdown.popoverShown).toBe(true);
      area.fire('click');
      expect(breakdown.popoverShown).toBe(false);
      expect(rowCard.popoverShown).toBe(false);
      expect(area.attrs.get('aria-expanded')).toBe('false');
      expect(preview.popoverShown).toBe(true);
      area.fire('keydown', { key: 'Enter' });
      expect(breakdown.popoverShown).toBe(true);
      breakdown.find('roll-breakdown-close')!.fire('click');
      expect(breakdown.popoverShown).toBe(false);

      sidebarLeft = 220;
      rowBounds = { left: 240, top: 30, bottom: 60 };
      area.fire('mouseenter');
      expect(preview.style.width).toBe('200px');
      expect(preview.style.left).toBe('12px');
      expect(preview.style.top).toBe('30px');
      sidebarLeft = 100;
      rowBounds = { left: 120, top: 30, bottom: 60 };
      area.fire('mouseenter');
      expect(preview.style.width).toBe('400px');
      expect(preview.style.top).toBe('68px');
      rowBounds = { left: 120, top: 650, bottom: 680 };
      area.fire('focus');
      expect(preview.style.top).toBe('442px');

      const secret = renderLogEntry({ kind: 'roll', m: { ...message, secret: true, rollSource: { name: 'Sword', text: 'Weapon rules', source: 'Weapon' } } },
        'player') as unknown as Element;
      expect(secret.find('roll-area')).toBeUndefined();
      expect(secret.find('roll-summary')!.find('roll-source-preview')!.textContent).toBe('WeaponSwordWeapon rules');

      const source = { name: 'Feature', text: '**Feature rules**', source: 'Class' };
      for (const [text, selector] of [
        ['ACTION USED\nFeature - Action\nPlayer\n• Done', 'action-title'],
        ['Rolled 1d4 [3]', 'message-text'],
      ]) {
        const action = renderLogEntry({ kind: 'chat', m: {
          id: 2, ts: 0, fromId: 'player', from: 'Player', text, rollSource: source,
        } }, 'player') as unknown as Element;
        const anchor = action.find(selector)!;
        const panel = anchor.find('roll-source-preview')!;
        expect(panel.textContent).toBe('ClassFeatureFeature rules');
        expect(anchor.attrs.get('aria-describedby')).toBe(panel.id);
        expect(anchor.tabIndex).toBe(0);
      }
      const legacy = renderLogEntry({ kind: 'roll', m: message }, 'player') as unknown as Element;
      expect(legacy.find('roll-source-preview')).toBeUndefined();
      expect(legacy.find('roll-area')).toBeDefined();
    } finally { vi.unstubAllGlobals(); }
  });
  it.each([
    ['long', true, false],
    ['short', true, false],
    ['short', false, true],
    ['short', true, true],
    ['long', false, false],
  ] as const)('renders %s rest actions with rewards=%s and recovery dice=%s', (kind, reward, dice) => {
    class Element {
      className = '';
      children: Array<Element | string> = [];
      append(...children: Array<Element | string>) { this.children.push(...children); }
      setAttribute() {}
    }
    vi.stubGlobal('document', { createElement: () => new Element(), createElementNS: () => new Element() });
    try {
      const m: ChatMessage = {
        id: 2, ts: 0, fromId: 'player', from: 'Player', actorId: 'forager',
        text: `${kind.toUpperCase()} REST\nForager completed downtime.\nForager: 1d6 = 6.`,
        ...(reward ? { actionBenefits: {
          options: [{ id: 'foraged-rune', label: 'Choose Arcane Rune', sourceOnly: true, exclusiveClaim: true,
            steps: [{ op: 'inventory', itemId: 'foraged-rune' }] }],
          actorIds: ['forager'], claimedBy: [], sessionId: 'session', allowSourceOwner: true,
        } } : {}),
        ...(dice ? { restDice: [{ line: 2, expression: '1d6', value: 6 }] } : {}),
      };
      const actions = document.createElement('div');
      const renderActions = vi.fn(() => actions);
      const card = renderLogEntry({ kind: 'chat', m }, 'player', undefined, undefined, renderActions) as unknown as Element;
      expect(card.className).toContain('rest-report');
      expect(renderActions).toHaveBeenCalledTimes(reward || dice ? 1 : 0);
      if (reward || dice) {
        expect(renderActions).toHaveBeenCalledWith(m);
        expect(card.children.filter(child => child === (actions as unknown as Element))).toHaveLength(1);
      }
    } finally { vi.unstubAllGlobals(); }
  });

  it('shows sender portraits for chat and rolls and falls back when artwork fails', () => {
    class Element {
      className = '';
      classList = { add() {}, remove() {}, contains: () => false };
      src = '';
      children: Array<Element | string> = [];
      listeners = new Map<string, () => void>();
      removed = false;
      append(...children: Array<Element | string>) { this.children.push(...children); }
      setAttribute() {}
      addEventListener(type: string, handler: () => void) { this.listeners.set(type, handler); }
      remove() { this.removed = true; }
      find(cls: string): Element | undefined {
        return this.className === cls ? this : this.children.flatMap(child => typeof child === 'string' ? [] : [child])
          .map(child => child.find(cls)).find(Boolean);
      }
    }
    vi.stubGlobal('document', { createElement: () => new Element(), createElementNS: () => new Element() });
    try {
      for (const entry of [
        { kind: 'chat' as const, m: { id: 1, ts: 0, fromId: 'player', from: 'Mara', text: 'Hello', fromArtwork: '/a/portrait.img' } },
        { kind: 'roll' as const, m: { ...message, fromArtwork: '/a/portrait.img' } },
      ]) {
        const avatar = (renderLogEntry(entry, 'player') as unknown as Element).find('message-avatar')!;
        expect(avatar.children).toHaveLength(1);
        const portrait = avatar.children[0] as Element;
        expect(portrait.src).toBe('/a/portrait.img');
        portrait.listeners.get('error')!();
        expect(portrait.removed).toBe(true);
        expect(avatar.children[1]).toBe(entry.m.from[0]);
      }
      const legacy = renderLogEntry({ kind: 'roll', m: message }, 'player') as unknown as Element;
      expect(legacy.find('message-avatar')!.children).toEqual(['P']);
      const dm = renderLogEntry({ kind: 'roll', m: { ...message, fromId: 'dm', fromArtwork: '/a/portrait.img' } }, 'player') as unknown as Element;
      expect(dm.find('message-avatar')!.children).toEqual([sharedText('chat.gmName').slice(0, 1).toUpperCase()]);
    } finally { vi.unstubAllGlobals(); }
  });
  it('explains doubled damage without treating the multiplier as another flat bonus', () => {
    const details = rollDetails({ ...message, kind: undefined, expression: '(3d8kh2+2+2d4+24)*2', rolls: [1, 8, 4, 2, 3], total: 86 });
    expect(details.map((d) => d.total)).toEqual([24, 4, 10, 48]);
    expect(details.flatMap((d) => d.rolls)).toEqual([1, 8, 4, 2, 3]);
    expect(details.map((d) => d.expression)).toEqual(['(3d8kh2)*2', '(+2)*2', '(+2d4)*2', '(+24)*2']);
    expect(keptRolls('(3d8kh2+2+2d4+24)*2', [1, 8, 4, 2, 3])).toEqual([false, true, true, true, true]);
  });

  it('shows only the feature consequence below the dice, without repeating its name or result', () => {
    class Element {
      className = '';
      classList = { add() {}, remove() {}, contains: () => false };
      addEventListener() {}
      children: Array<Element | string> = [];
      append(...children: Array<Element | string>) { this.children.push(...children); }
      setAttribute() {}
      get text(): string { return this.children.map(child => typeof child === 'string' ? child : child.text).join(''); }
      find(cls: string): Element | undefined {
        return this.className === cls ? this : this.children.flatMap(child => typeof child === 'string' ? [] : [child])
          .map(child => child.find(cls)).find(Boolean);
      }
    }
    vi.stubGlobal('document', { createElement: () => new Element(), createElementNS: () => new Element() });
    try {
      for (const [result, consequence] of [[1, 'Marked 1 Stress.'], [6, 'No Stress marked.']] as const) {
        const card = renderLogEntry({ kind: 'roll', m: {
          ...message, kind: 'dice', label: 'Unshakable', expression: '1d6', rolls: [result], total: result,
          featureRoll: { name: 'Unshakable', result, consequence },
        } }, 'player') as unknown as Element;
        const line = card.find('roll-feature-result')!;
        expect(line.text).toBe(consequence);
        expect(line.children).toEqual([consequence]);
        expect(card.find('roll-title')?.text).toBe('Unshakable');
      }
      const reaction = renderLogEntry({ kind: 'roll', m: {
        ...message, label: 'Agility', source: 'trait:Agility,reaction',
      } }, 'player') as unknown as Element;
      expect(reaction.find('roll-title')?.text).toBe(sharedText('roll.title.reaction', { title: 'Agility' }));
      const death = renderLogEntry({ kind: 'roll', m: {
        ...message, kind: 'dice', deathMove: 'risk', label: 'Aria - Risk It All',
        expression: '2d12', rolls: [9, 4], total: 13,
        breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [9], total: 9 },
          { label: 'Fear die', expression: '1d12', rolls: [4], total: 4 }],
        featureRoll: { name: 'Risk It All', result: 13, consequence: 'Clear 9 HP and/or Stress.' },
      } }, 'player') as unknown as Element;
      expect(death.find('roll-dice')?.text).toBe(`9${sharedText('roll.die.hope')}4${sharedText('roll.die.fear')}`);
      expect(death.find('roll-feature-result')?.text).toBe('Clear 9 HP and/or Stress.');
      const adjusted = renderLogEntry({ kind: 'roll', m: {
        ...message, kind: 'dice', deathMove: 'risk', expression: '2d12', rolls: [4, 5], total: 9,
        deathResult: { outcome: 'hope', hope: 4, fear: 5, adjustedHope: 5, bonus: 1, budget: 5, claimed: false, undying: false },
      } }, 'player') as unknown as Element;
      expect(adjusted.find('roll-dice')?.text).toBe(`4${sharedText('roll.die.hope')}5${sharedText('roll.die.fear')}`);
      expect(adjusted.find('roll-outcome hope')?.text).toBe(sharedText('roll.outcome.hope'));
      expect(adjusted.text).toContain(sharedText('chat.roll.deathResult', { hope: 5, bonus: '+1', budget: 5 }));
      const rawCrit = renderLogEntry({ kind: 'roll', m: {
        ...message, kind: 'dice', deathMove: 'risk', expression: '2d12', rolls: [5, 5], total: 10,
        deathResult: { outcome: 'crit', hope: 5, fear: 5, adjustedHope: 7, bonus: 2, budget: 7, claimed: false, undying: false },
      } }, 'player') as unknown as Element;
      expect(rawCrit.find('roll-dice')?.text).toBe(`5${sharedText('roll.die.hope')}5${sharedText('roll.die.fear')}`);
      expect(rawCrit.find('roll-outcome crit')?.text).toBe(sharedText('roll.outcome.crit'));
      expect(rawCrit.className).toContain('critical-roll');
      expect(rawCrit.find('roll-die shaped hope')).toBeDefined();
      expect(rawCrit.find('roll-die shaped fear')).toBeDefined();
      expect(adjusted.className).not.toContain('critical-roll');
      const dualityCrit = renderLogEntry({ kind: 'roll', m: {
        ...message, kind: 'duality', expression: '2d12', rolls: [6, 6], total: 12,
      } }, 'player') as unknown as Element;
      expect(dualityCrit.className).toContain('critical-roll');
      const dm = renderLogEntry({ kind: 'roll', m: { ...message, fromId: 'dm', from: 'DM' } }, 'player') as unknown as Element;
      expect(dm.find('message-sender')?.text).toBe(sharedText('chat.gmName'));
      expect(dm.find('message-avatar')?.text).toBe(sharedText('chat.gmName').slice(0, 1).toUpperCase());
      const scene = renderLogEntry({ kind: 'chat', m: {
        id: 2, ts: 0, fromId: 'dm', from: 'DM', system: 'sceneEnd',
        text: 'SCENE ENDED\nScene limits reset.\n• Aria: 1 use refreshed; ended Fury',
      } }, 'player') as unknown as Element;
      expect(scene.className).toContain('system-report');
      expect(scene.find('system-banner')?.text).toBe(sharedText('chat.banner.sceneEnded'));
      expect(scene.find('rest-moves')?.text).toBe('Aria: 1 use refreshed; ended Fury');
      const rest = renderLogEntry({ kind: 'chat', m: {
        id: 4, ts: 0, fromId: 'dm', from: 'DM', system: 'longRestFear',
        text: 'LONG REST\nThe GM gains Fear.\n• Rolled 1d4: 3',
      } }, 'player') as unknown as Element;
      expect(rest.className).toContain('system-report');
      expect(rest.find('system-banner')?.text).toBe(sharedText('chat.banner.longRest'));
      expect(rest.find('rest-moves')?.text).toBe('Rolled 1d4: 3');
      const forged = renderLogEntry({ kind: 'chat', m: { id: 3, ts: 0, fromId: 'player', from: 'P', system: 'newSession', text: 'NEW SESSION' } }, 'player') as unknown as Element;
      expect(forged.find('system-banner')).toBeUndefined();
    } finally { vi.unstubAllGlobals(); }
  });

  it('shows discarded dice without counting them, including ties and signed mixed pools', () => {
    expect(keptRolls('4d6kh3+1d8-3d4kh2+6', [2, 6, 2, 4, 8, -1, -3, -4])).toEqual([true, true, false, true, true, false, true, true]);
    const details = rollDetails({ ...message, kind: undefined, expression: '4d6kh3+6', rolls: [2, 6, 2, 4], total: 18 });
    expect(details.map((d) => d.total)).toEqual([12, 6]);
    expect(details.flatMap((d) => d.rolls)).toEqual([2, 6, 2, 4]);
  });
  it('uses the host-resolved sources without recomputing from a changed sheet', () => {
    const breakdown = [
      { label: 'Agility', expression: '2', rolls: [], total: 2 },
      { label: 'Control Potion', expression: '1', rolls: [], total: 1 },
    ];
    expect(rollDetails({ ...message, breakdown })).toBe(breakdown);
  });

  it('explains legacy duality dice, disadvantage and unnamed modifiers', () => {
    const details = rollDetails(message);
    expect(details.map(d => [d.label, d.total])).toEqual([
      [sharedText('roll.breakdown.hopeDie'), 9], [sharedText('roll.breakdown.fearDie'), 4], [sharedText('roll.breakdown.disadvantage'), -2], [sharedText('roll.breakdown.modifier'), 3],
    ]);
    expect(details.reduce((sum, d) => sum + d.total, 0)).toBe(message.total);
  });

  it('explains ordinary mixed dice, penalties and zero bonuses', () => {
    const details = rollDetails({ ...message, kind: undefined, expression: '2d6+1d4-3+0', rolls: [3, 5, 2], total: 7 });
    expect(details.map(d => d.total)).toEqual([8, 2, -3, 0]);
    expect(details.flatMap(d => d.rolls)).toEqual([3, 5, 2]);
  });
});

it('shows the rolls an automation batch committed on its action report, and ignores malformed entries', async () => {
  installFakeDom();
  vi.stubGlobal('window', { innerWidth: 800, innerHeight: 700 });
  try {
    const die = (face: number, sides: number, kept = true) => ({ face, sides, kept, source: 'Omen', pool: 'dice' });
    const roll = (total: number, dice: unknown[]) => ({ roll: { kind: 'plain', tags: [], total, dice } });
    const m: ChatMessage = { id: 4, ts: 0, fromId: 'player', from: 'Mara', actorId: 'hero',
      text: 'ACTION USED\nOmen\nMara\n• rolled 1d6 = 4: Calm', automationRolls: [
        { type: 'table', text: 'Calm', outcome: 0, roll: roll(4, [die(4, 6)]) },
        { type: 'chatRoll', label: 'Fortune', roll: roll(9, [die(6, 6), die(3, 6), die(1, 6, false)]) },
        { type: 'damageRoll', damageType: 'magic', roll: roll(7, [die(7, 8)]) },
        { type: 'requestRoll', roll: roll(15, []) },
        { type: 'table', text: 'Broken', roll: { roll: { total: 'x' } } },
        { type: 'unknown', roll: roll(1, []) },
      ] };
    const card = renderLogEntry({ kind: 'chat', m }, 'player') as unknown as FakeElement;
    expect(card.className).toContain('action-report');
    expect(card.querySelector('details')).toBeNull();
    const rolls = card.querySelector('div.roll-strip.automation-rolls.roll-area')!;
    const magic = sharedText('chat.rolls.typedDamage', { type: 'magic' });
    expect(rolls.querySelectorAll('div.roll-strip-row').map(row => row.text())).toEqual([
      'Calm4=4', 'Fortune631=9', `${magic}7=7`, `${sharedText('chat.rolls.requested')}15`]);
    expect(rolls.querySelectorAll('span.roll-strip-die.discarded').map(die => die.getAttribute('aria-label'))).toEqual(['d6: 1 (dropped)']);
    await rolls.click();
    const breakdown = rolls.querySelector('div.roll-breakdown')!;
    expect(breakdown.querySelector('.roll-breakdown-title')!.text()).toBe('Omen');
    expect(breakdown.querySelectorAll('div.roll-detail').map(row => row.text())).toEqual([
      'Calm[d6: 4]4', 'Fortune[d6: 6, d6: 3, d6: 1 (dropped)]9', `${magic}[d8: 7]7`, `${sharedText('chat.rolls.requested')}15`]);
    expect(automationRollsView(undefined)).toBeNull();
    expect(automationRollsView([{ type: 'roll', roll: { roll: { total: Infinity } } }])).toBeNull();
    const plain = renderLogEntry({ kind: 'chat', m: { ...m, automationRolls: undefined } }, 'player') as unknown as FakeElement;
    expect(plain.querySelector('.automation-rolls')).toBeNull();
  } finally { vi.unstubAllGlobals(); }
});
it('colours roll cards by outcome and draws standard dice as shapes', () => {
  installFakeDom();
  try {
    const duality = { id: 1, ts: 0, fromId: 'p', from: 'P', kind: 'duality' as const, expression: '2d12+2' };
    const card = (m: object) => renderLogEntry({ kind: 'roll', m: { ...duality, ...m } as RollMessage }, 'p') as unknown as FakeElement;
    expect(card({ rolls: [9, 4], total: 15, difficulty: 12 }).className.split(' ')).toEqual(['entry', 'roll', 'roll-success', 'with-hope']);
    expect(card({ rolls: [3, 10], total: 15, difficulty: 16 }).className.split(' ')).toEqual(['entry', 'roll', 'roll-failure', 'with-fear']);
    expect(card({ rolls: [8, 5], total: 15 }).className.split(' ')).toEqual(['entry', 'roll', 'with-hope']);
    expect(card({ rolls: [7, 7], total: 16, difficulty: 20 }).className.split(' ')).toEqual(['entry', 'roll', 'critical-roll']);
    expect(card({ rolls: [9, 4], total: 15, difficulty: 12 }).querySelectorAll('.die-face.d12')).toHaveLength(2);
    const dice = card({ kind: undefined, expression: '1d4+1d20+1d3', rolls: [2, 17, 1], total: 20 });
    expect(dice.className.split(' ')).toEqual(['entry', 'roll']);
    expect(dice.querySelectorAll('.roll-die.shaped').map(die => die.querySelector('.die-face')!.className)).toEqual(['die-face d4', 'die-face d20']);
    expect(dice.querySelectorAll('.roll-die')).toHaveLength(3);
  } finally { vi.unstubAllGlobals(); }
});

it('marks a GM adversary damage roll and tags its damage type, but not a secret one', () => {
  installFakeDom();
  try {
    const damage: RollMessage = { id: 7, ts: 0, fromId: 'dm', from: 'DM', label: 'Ogre · Club', source: 'damage', damageType: 'magic',
      expression: '2d10+4', rolls: [7, 6], total: 17 };
    const card = renderLogEntry({ kind: 'roll', m: damage }, 'player') as unknown as FakeElement;
    expect(card.className.split(' ')).toContain('adversary-damage');
    expect(card.querySelector('.roll-title.with-tag .damage-tag.magic')!.text()).toBe(sharedText('chat.adversaryDamage.type.magic'));
    const secret = renderLogEntry({ kind: 'roll', m: { ...damage, secret: true } }, 'player') as unknown as FakeElement;
    expect(secret.className.split(' ')).not.toContain('adversary-damage');
    expect(secret.querySelector('.damage-tag')).toBeNull();
    const player = renderLogEntry({ kind: 'roll', m: { ...damage, fromId: 'player' } }, 'player') as unknown as FakeElement;
    expect(player.className.split(' ')).not.toContain('adversary-damage');
  } finally { vi.unstubAllGlobals(); }
});

it('draws a player damage roll tagged takedamage as an adversary damage card every player can take, as direct damage', () => {
  installFakeDom();
  try {
    const potion: RollMessage = { id: 10, ts: 0, fromId: 'p1', from: 'Mira', label: 'Nightshade Mist · damage',
      source: 'damage,takedamage,directdamage', expression: '2d8', rolls: [5, 6], total: 11 };
    const card = renderLogEntry({ kind: 'roll', m: potion }, 'p2') as unknown as FakeElement;
    expect(card.className.split(' ')).toContain('adversary-damage');
    expect(card.querySelector('.damage-tag.physical')).not.toBeNull();
    expect(adversaryDamageTaken(potion)).toEqual({ damage: 11, type: 'physical', secret: false, direct: true });
    expect(adversaryDamageTaken({ ...potion, source: 'damage,magicdamage,takedamage' })).toEqual({ damage: 11, type: 'magic', secret: false });
    // A plain player damage roll stays a normal roll card.
    expect(adversaryDamageTaken({ ...potion, source: 'damage' })).toBeNull();
  } finally { vi.unstubAllGlobals(); }
});

it('never shows a secret adversary damage roll\'s hidden Take damage amount on its card', () => {
  installFakeDom();
  try {
    const secret: RollMessage = { id: 8, ts: 0, fromId: 'dm', from: 'DM', secret: true, expression: '2d10', rolls: [0, 0], total: 0,
      takeDamage: { damage: 4217, damageType: 'magic' } };
    const card = renderLogEntry({ kind: 'roll', m: secret }, 'player') as unknown as FakeElement;
    const shown = card.all().flatMap(node => [node.text(), node.title, node.ariaLabel, ...Object.values(node.attributes)]);
    expect(shown.some(value => value.includes('4217'))).toBe(false);
    expect(card.querySelector('.damage-tag')).toBeNull();
    expect(card.className.split(' ')).not.toContain('adversary-damage');
  } finally { vi.unstubAllGlobals(); }
});

it('keeps an adversary damage roll\'s statblock hover text for the GM only', () => {
  installFakeDom();
  try {
    const damage: RollMessage = { id: 9, ts: 0, fromId: 'dm', from: 'DM', label: 'Ogre · Club', source: 'damage', damageType: 'physical',
      expression: '2d10+4', rolls: [7, 6], total: 17, rollSource: { name: 'Ogre', text: 'Club: secret statblock text', source: 'Adversary' } };
    const player = renderLogEntry({ kind: 'roll', m: damage }, 'player') as unknown as FakeElement;
    expect(player.querySelector('.roll-title')!.text()).toContain('Ogre · Club');
    expect(player.querySelector('.roll-source-preview')).toBeNull();
    expect(player.querySelector('.has-source-preview')).toBeNull();
    const playerShown = player.all().flatMap(node => [node.text(), node.title, node.ariaLabel, ...Object.values(node.attributes)]);
    expect(playerShown.some(value => value.includes('secret statblock text'))).toBe(false);
    const gm = renderLogEntry({ kind: 'roll', m: damage }, 'dm') as unknown as FakeElement;
    expect(gm.querySelector('.roll-source-preview')!.text()).toContain('secret statblock text');
  } finally { vi.unstubAllGlobals(); }
});
