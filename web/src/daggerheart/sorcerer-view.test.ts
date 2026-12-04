import { afterEach, describe, expect, it, vi } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
import { emptyCharacter, type CharacterSheet } from './data';
import type { CompendiumFile } from './compendium';
import { openRollDialog, renderSheetView, type RollRequest } from './view';
import { openHelpAlly } from './help-ally';
import { rollBonus } from './engine';
import { groupFeatures } from './feature-groups';
import { updateCharacterAutomation } from './persist';

class Element {
  className = '';
  private content = '';
  get textContent(): string { return this.content; }
  set textContent(value: string) { this.content = value; this.children = []; }
  value = '';
  checked = false;
  disabled = false;
  hidden = false;
  open = false;
  removed = false;
  ariaLabel = '';
  get ownerDocument() { return document; }
  style = { cssText: '', setProperty: () => {} };
  classList = { toggle: () => {}, add: () => {}, contains: (name: string) => this.className.split(' ').includes(name) };
  dataset: Record<string, string> = {};
  attributes: Record<string, string> = {};
  children: Array<Element | string> = [];
  listeners = new Map<string, () => unknown>();
  constructor(readonly tag: string) {}
  append(...children: Array<Element | string>): void { this.children.push(...children); }
  insertBefore(child: Element, before: Element | null): void {
    const index = before ? this.children.indexOf(before) : -1;
    if (index < 0) this.children.push(child); else this.children.splice(index, 0, child);
  }
  replaceChildren(...children: Array<Element | string>): void { this.children = children; }
  addEventListener(event: string, handler: () => unknown): void { this.listeners.set(event, handler); }
  setAttribute(name: string, value: string): void { this.attributes[name] = value; }
  showModal(): void { this.open = true; }
  close(): void { this.open = false; this.listeners.get('close')?.(); }
  remove(): void { this.removed = true; }
  focus(): void {}
  querySelector(selector: string): Element | null {
    if (!selector.startsWith('.')) return null;
    const name = selector.slice(1);
    for (const child of this.children) {
      if (typeof child === 'string') continue;
      if (child.className.split(' ').includes(name)) return child;
      const nested = child.querySelector(selector);
      if (nested) return nested;
    }
    return null;
  }
  querySelectorAll(selector: string): Element[] {
    const tags = selector.split(',');
    return this.children.flatMap(child => typeof child === 'string' ? [] :
      [...(tags.includes(child.tag) ? [child] : []), ...child.querySelectorAll(selector)]);
  }
  text(): string { return this.textContent + this.children.map(child => typeof child === 'string' ? child : child.text()).join(''); }
  click(): void { if (!this.disabled) this.listeners.get('click')?.(); }
}

afterEach(() => vi.unstubAllGlobals());

function setup() {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {}, removeEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  return body;
}

const settle = () => new Promise(resolve => setTimeout(resolve, 0));

// v1 die overrides (Runic Adrenaline, Lightheaded, helper dice), the Sorcerer dialogs and v1 help effects were retired (task M2).
describe('Automatic Duality dice', () => {
  function open(c: CharacterSheet, targets = ['action', 'trait:Agility']) {
    const body = setup();
    const requests: RollRequest[] = [];
    openRollDialog(body as unknown as HTMLElement, c, 'Agility', [{ label: 'Agility', expression: '3' }],
      rollBonus(c, targets, undefined, false), request => { requests.push(request); return false; }, () => {}, targets,
      undefined, undefined, undefined, false, undefined, undefined, undefined, 0,
      undefined, undefined, undefined, undefined, false, undefined, undefined, () => true);
    const dialog = body.querySelector('.dh-rolldlg')!;
    const button = (text: string) => dialog.querySelectorAll('button').find(item => item.text() === text)!;
    return { dialog, requests, button };
  }

  it('removes both die selectors while retaining the roll mode and standard d6 dice', () => {
    const { dialog, requests, button } = open(emptyCharacter('Hero'));
    expect(dialog.querySelectorAll('select').map(item => item.ariaLabel)).not.toContain('Advantage die');
    expect(dialog.querySelectorAll('select').map(item => item.ariaLabel)).not.toContain('Disadvantage die');
    expect(dialog.querySelectorAll('label').some(item => item.text().startsWith('Own advantage die'))).toBe(false);
    button('Advantage (+d6)').click();
    button('Roll to chat').click();
    button('Disadvantage (-d6)').click();
    button('Roll to chat').click();
    button('Normal').click();
    button('Roll to chat').click();
    expect(requests.map(request => request.expression)).toEqual(['2d12+1d6+3', '2d12-1d6+3', '2d12+3']);
    expect(requests[0].contributions).toContainEqual({ label: 'Advantage', expression: '1d6' });
    expect(requests[1].contributions).toContainEqual({ label: 'Disadvantage', expression: '-1d6' });
  });

});

describe('Grouped class features', () => {
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('classes'));

  it('groups only the four opted-in feature families, retaining Focus as its own feature', () => {
    const groups = catalog.entries.flatMap(entry => groupFeatures(entry.features ?? []))
      .filter(group => group.children.length);
    expect(groups.map(group => [group.feature.name, group.children.length])).toEqual([
      ['Gifted Performer', 3], ['Elemental Dominion', 4], ['Elemental Aura', 4], ['Elemental Incarnation', 4],
    ]);
    const martial = catalog.entries.find(e => e.id === 'brawler-martial-artist-foundation')!;
    expect(groupFeatures(martial.features!).map(group => group.feature.name)).toEqual(['Stance Fighter', 'Focus']);
  });

  it('does not hide missing, duplicate, or unrelated features', () => {
    const parent = { name: 'Parent', source: 'one', automation: { groupGrantedFeatures: true, grantsFeatures: ['Child', 'Missing'] } };
    const child = { name: 'Child', source: 'one' };
    const other = { name: 'Child', source: 'two' };
    expect(groupFeatures([other, parent, child])).toEqual([
      { feature: other, children: [] }, { feature: parent, children: [child] },
    ]);
    const duplicate = { ...child };
    expect(groupFeatures([parent, child, duplicate])).toEqual([
      { feature: parent, children: [] }, { feature: child, children: [] }, { feature: duplicate, children: [] },
    ]);
    const secondParent = { ...parent, name: 'Another parent' };
    expect(groupFeatures([parent, secondParent, child]).every(group => group.children.length === 0)).toBe(true);
  });

  it('refreshes legacy parent metadata and retains spent song uses', () => {
    const c = emptyCharacter('Bard');
    c.className = 'Bard';
    c.subclass = 'Troubadour';
    c.features = catalog.entries.find(e => e.id === 'bard-troubadour-foundation')!.features!
      .map(f => ({ ...structuredClone(f), source: 'Subclass foundation - Troubadour' }));
    delete c.features[0].automation!.groupGrantedFeatures;
    c.usage['feat:Relaxing Song'] = { used: 1, per: 'longRest' };
    updateCharacterAutomation(c, [catalog]);
    const group = groupFeatures(c.features).find(g => g.feature.name === 'Gifted Performer')!;
    expect(group.children).toHaveLength(3);
    expect(c.usage['feat:Relaxing Song'].used).toBe(1);
  });

  it('keeps individual song chat links on their own sections', () => {
    setup();
    const c = emptyCharacter('Bard');
    c.className = 'Bard';
    c.mancer = { done: true };
    c.features = catalog.entries.find(e => e.id === 'bard-troubadour-foundation')!.features!
      .map(f => ({ ...structuredClone(f), source: 'Subclass foundation - Troubadour' }));
    const onShare = vi.fn();
    const root = renderSheetView({ character: c, onRoll: () => false, onShare }) as unknown as Element;
    const sections = root.querySelectorAll('div').filter(e => e.className === 'feature-section');
    const song = sections.find(section => section.text().includes('Epic Song'))!;
    const share = song.querySelectorAll('button').find(button => button.attributes['aria-label'] === 'Post Epic Song to chat')!;
    share.click();
    expect(onShare).toHaveBeenCalledWith({ category: 'feature', item: c.features.find(f => f.name === 'Epic Song') });
  });
});

describe('Help an Ally dialogs', () => {
    it('selects an ally without die or description inputs or spending resources locally', async () => {
      const body = setup();
      const c = emptyCharacter('Helper');
      const send = vi.fn(async () => {});
      openHelpAlly(body as unknown as HTMLElement, c, () => [{ id: 'ally', name: 'Ally', ownerId: 'player' }], send);
      const dialog = body.querySelectorAll('dialog')[0];
      const target = dialog.querySelectorAll('select').find(e => e.ariaLabel === 'Ally to help')!;
      expect(dialog.querySelectorAll('select').map(e => e.ariaLabel)).toEqual(['Ally to help', 'Help feature']);
      expect(dialog.querySelectorAll('select').find(e => e.ariaLabel === 'Help feature')!.className).toBe('dh-help-feature');
      expect(dialog.querySelectorAll('textarea')).toHaveLength(0);
      expect(dialog.text()).toContain('d6 advantage die');
      target.value = 'ally';
      const hope = c.hope.on;
      dialog.querySelectorAll('button').find(e => e.text() === 'Help ally')!.click();
      await settle();
      expect(send).toHaveBeenCalledWith('ally', {});
      expect(c.hope.on).toBe(hope);
      expect(dialog.removed).toBe(true);
    });

    it('places standard Help directly below rest controls and disables it on older hosts', () => {
      setup();
      const c = emptyCharacter('Hero');
      c.mancer = { done: true };
      const root = renderSheetView({ character: c, onRoll: () => false }) as unknown as Element;
      const actions = root.querySelectorAll('div').filter(e => e.className === 'header-actions');
      expect(actions[0].text()).toContain('Short restLong rest');
      expect(actions[1].text()).toBe('Help an Ally');
      expect(actions[1].querySelectorAll('button')[0].disabled).toBe(true);
    });
});
