import { afterEach, describe, expect, it, vi } from 'vitest';
import { testCatalog, testEntry } from '../test-support/test-catalogs';
import { emptyCharacter, type CharacterSheet } from './data';
import type { CompendiumEntry, CompendiumFile } from './compendium';
import { openRollDialog, renderSheetView, type RollRequest } from './view';
import { openHelpAlly } from './help-ally';
import { rollBonus } from './engine';
import { groupFeatures } from './feature-groups';
import { updateCharacterAutomation } from './persist';
import { sharedText } from './text-catalog';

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
  removeAttribute(name: string): void { delete this.attributes[name]; }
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

describe('Automatic Duality dice', () => {
  function open(c: CharacterSheet, targets = ['action', 'trait:Agility']) {
    const body = setup();
    const requests: RollRequest[] = [];
    openRollDialog({ host: body as unknown as HTMLElement, character: c, label: 'Agility', trait: [{ label: 'Agility', expression: '3' }],
      bonus: rollBonus(c, targets, undefined, false), onRoll: request => { requests.push(request); return false; }, onSent: () => {},
      targets });
    const dialog = body.querySelector('.dh-rolldlg')!;
    const button = (text: string) => dialog.querySelectorAll('button').find(item => item.text() === text)!;
    return { dialog, requests, button };
  }

  it('removes both die selectors while retaining the roll mode and standard d6 dice', () => {
    const { dialog, requests, button } = open(emptyCharacter('Hero'));
    // No die-size selector: the own advantage row (shown only with Help) is a checkbox, and no select offers a die.
    const own = dialog.querySelectorAll('label').find(item => item.text() === sharedText('rollDialog.ownAdvantage'))!;
    expect(own.hidden).toBe(true);
    expect(own.querySelectorAll('select')).toEqual([]);
    expect(dialog.querySelectorAll('select').flatMap(item => item.querySelectorAll('option')).some(option => /^d\d+$/.test(option.value))).toBe(false);
    const go = sharedText('rollDialog.go');
    button(sharedText('rollDialog.advantage', { die: 6 })).click();
    button(go).click();
    button(sharedText('rollDialog.disadvantage', { die: 6 })).click();
    button(go).click();
    button(sharedText('rollDialog.normal')).click();
    button(go).click();
    expect(requests.map(request => request.expression)).toEqual(['2d12+1d6+3', '2d12-1d6+3', '2d12+3']);
    expect(requests[0].contributions).toContainEqual({ label: sharedText('roll.breakdown.advantage'), expression: '1d6' });
    expect(requests[1].contributions).toContainEqual({ label: sharedText('roll.breakdown.disadvantage'), expression: '-1d6' });
  });

  it('adds fixed entries (the supporters of a Group Action Roll lead roll) to the total and the breakdown, and keeps the roll an action roll', () => {
    const body = setup();
    const requests: RollRequest[] = [];
    const targets = ['action', 'trait:Agility', 'groupLead:grp123'];
    const fixed = [{ label: 'Group action: Bex', expression: '1' }, { label: 'Group action: Cor', expression: '1' },
      { label: 'Group action: Dax', expression: '-1' }];
    openRollDialog({ host: body as unknown as HTMLElement, character: emptyCharacter('Hero'), label: 'Agility',
      trait: [{ label: 'Agility', expression: '3' }], bonus: rollBonus(emptyCharacter('Hero'), targets, undefined, false),
      onRoll: request => { requests.push(request); return false; }, onSent: () => {}, targets, fixedContributions: fixed, lockRequestedReaction: true });
    const dialog = body.querySelector('.dh-rolldlg')!;
    dialog.querySelectorAll('button').find(item => item.text() === sharedText('rollDialog.go'))!.click();
    expect(requests[0].expression).toBe('2d12+4');
    for (const entry of fixed) expect(requests[0].contributions).toContainEqual(entry);
    expect(requests[0].source ?? 'action').not.toContain('reaction');
  });

});

// "Test Grouped Feature Class": "Test Feature Family" grants three features and groups them under itself (the first has a long-rest
// use); "Test Ungrouped Grant" grants a feature without grouping it.
describe('Grouped class features', () => {
  const catalog: CompendiumFile = testCatalog('classes');
  const CLASS = testEntry<CompendiumEntry>('classes', 'test-grouped-feature-class');
  const feature = (name: string) => CLASS.features!.find(f => f.name === name)!;
  const PARENT = 'Test Feature Family';
  const children = () => (feature(PARENT).automation as { presentation: { grantsFeatures: string[] } }).presentation.grantsFeatures;
  const classFeatures = () => CLASS.features!.map(f => ({ ...structuredClone(f), text: f.text ?? '', source: `Class feature - ${CLASS.name}`,
    origin: { kind: 'class' as const, name: CLASS.name } }));

  it('groups only features that opt in, keeping an ungrouped grant as its own feature', () => {
    const groups = groupFeatures(CLASS.features!);
    expect(groups.filter(group => group.children.length).map(group => [group.feature.name, group.children.map(child => child.name)]))
      .toEqual([[PARENT, children()]]);
    expect(groups.map(group => group.feature.name)).toEqual(CLASS.features!.map(f => f.name).filter(name => !children().includes(name)));
  });

  it('does not hide missing, duplicate, or unrelated features', () => {
    const parent = { name: 'Parent', source: 'one', automation: { rules: [], presentation: { groupGrantedFeatures: true as const, grantsFeatures: ['Child', 'Missing'] } } };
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

  it('refreshes missing parent metadata and granted features without duplicates, retaining spent uses', () => {
    const c = emptyCharacter('Grouped');
    c.className = CLASS.name;
    c.features = classFeatures().filter(f => f.name !== children()[1]);
    delete (c.features.find(f => f.name === PARENT)!.automation as { presentation: { groupGrantedFeatures?: true } }).presentation.groupGrantedFeatures;
    const used = `feat:${children()[0]}`;
    c.usage[used] = { used: 1, per: 'longRest' };
    updateCharacterAutomation(c, [catalog]);
    updateCharacterAutomation(c, [catalog]);
    const group = groupFeatures(c.features).find(g => g.feature.name === PARENT)!;
    expect(group.children.map(child => child.name).sort()).toEqual([...children()].sort());
    expect(c.features.filter(f => children().includes(f.name))).toHaveLength(children().length);
    expect(c.usage[used].used).toBe(1);
  });

  it('keeps individual granted features\' chat links on their own sections', () => {
    setup();
    const c = emptyCharacter('Grouped');
    c.className = CLASS.name;
    c.mancer = { done: true };
    c.features = classFeatures();
    const onShare = vi.fn();
    const root = renderSheetView({ character: c, onRoll: () => false, onShare }) as unknown as Element;
    const sections = root.querySelectorAll('div').filter(e => e.className === 'feature-section');
    const name = children()[2];
    const section = sections.find(item => item.text().includes(name))!;
    const share = section.querySelectorAll('button').find(button => button.attributes['aria-label'] === `Post ${name} to chat`)!;
    share.click();
    expect(onShare).toHaveBeenCalledWith({ category: 'feature', item: c.features.find(f => f.name === name) });
  });
});

describe('Help an Ally dialogs', () => {
    it('selects an ally without die or description inputs or spending resources locally', async () => {
      const body = setup();
      const c = emptyCharacter('Helper');
      const send = vi.fn(async () => {});
      openHelpAlly(body as unknown as HTMLElement, c, () => [{ id: 'ally', name: 'Ally', ownerId: 'player' }], send);
      const dialog = body.querySelectorAll('dialog')[0];
      const [allyAria, featureAria] = [sharedText('help.dialog.allyAria'), sharedText('help.dialog.featureAria')];
      // The ally is a character picker: a row per ally with its portrait and name.
      const target = dialog.querySelectorAll('div').find(e => e.attributes['aria-label'] === allyAria)!;
      expect(dialog.querySelectorAll('select')).toHaveLength(0);
      expect(target.querySelectorAll('button').map(e => [e.attributes.role, e.attributes['aria-checked']])).toEqual([['radio', 'false']]);
      // The help choice is the shared picker: here only the standard help.
      const feature = dialog.querySelectorAll('div').find(e => e.attributes['aria-label'] === featureAria)!;
      expect(feature.querySelectorAll('button').map(e => [e.text(), e.attributes['aria-pressed']])).toEqual([[sharedText('help.standardOption'), 'true']]);
      expect(dialog.querySelectorAll('textarea')).toHaveLength(0);
      expect(dialog.text()).toContain(sharedText('help.guidance.action', { die: 6 }));
      target.querySelectorAll('button')[0].click();
      const hope = c.hope.on;
      dialog.querySelectorAll('button').find(e => e.text() === sharedText('help.dialog.go'))!.click();
      await settle();
      expect(send).toHaveBeenCalledWith('ally', {});
      expect(c.hope.on).toBe(hope);
      expect(dialog.removed).toBe(true);
    });

    it('places standard Help directly below rest controls and disables it without a help callback', () => {
      setup();
      const c = emptyCharacter('Hero');
      c.mancer = { done: true };
      const root = renderSheetView({ character: c, onRoll: () => false }) as unknown as Element;
      const actions = root.querySelectorAll('div').filter(e => e.className === 'header-actions');
      expect(actions[0].text()).toContain(sharedText('sheet.header.shortRest') + sharedText('sheet.header.longRest'));
      expect(actions[1].text()).toBe(sharedText('sheet.header.helpAlly') + sharedText('sheet.header.tagTeam'));
      expect(actions[1].querySelectorAll('button')[0].disabled).toBe(true);
    });
});
