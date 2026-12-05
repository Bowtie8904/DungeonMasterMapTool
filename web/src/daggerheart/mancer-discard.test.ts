// Closing the Character Mancer or the level-up guide (X or Escape) after a choice asks before the choices are dropped;
// a wizard without a choice closes at once.
import { afterEach, expect, it, vi } from 'vitest';
import { emptyCharacter } from './data';
import { openLevelUp, openMancer } from './mancer';
import { buildCharacter, emptyChoices, guideFor, loadRulesData, startingCards, subclassesOf, suggestedTraits } from './rules';
import { testEntry, testRulesData } from '../test-support/test-catalogs';
import { sharedText } from './text-catalog';
import { confirmDialog } from '../dialogs';

vi.mock('./rules', async importOriginal => ({ ...await importOriginal<typeof import('./rules')>(), loadRulesData: vi.fn() }));
vi.mock('../dialogs', async importOriginal => ({ ...await importOriginal<typeof import('../dialogs')>(), confirmDialog: vi.fn() }));

type Handler = (event: { key?: string; preventDefault(): void }) => void;

class Element {
  className = '';
  value = '';
  disabled = false;
  classList = { toggle() {}, add: (name: string) => { this.className = `${this.className} ${name}`.trim(); } };
  textContent = '';
  children: Array<Element | string> = [];
  parent?: Element;
  listeners: Record<string, Handler> = {};
  constructor(readonly tag: string) {}
  append(...nodes: Array<Element | string>) {
    for (const node of nodes) {
      if (node instanceof Element) node.parent = this;
      this.children.push(node);
    }
  }
  replaceChildren(...nodes: Array<Element | string>) { this.children = []; this.append(...nodes); }
  addEventListener(type: string, handler: Handler) { this.listeners[type] = handler; }
  remove() { if (this.parent) this.parent.children = this.parent.children.filter(child => child !== this); }
  querySelector(selector: string): Element | null {
    return this.all().find(node => selector.startsWith('.') && node.className.split(' ').includes(selector.slice(1))) ?? null;
  }
  all(): Element[] { return [this, ...this.children.flatMap(child => child instanceof Element ? child.all() : [])]; }
  text(): string { return this.textContent + this.children.map(child => typeof child === 'string' ? child : child.text()).join(''); }
  click() { this.listeners.click?.({ preventDefault() {} }); }
  focus() {}
  setAttribute() {}
  showModal() {}
  close() { this.listeners.close?.({ preventDefault() {} }); }
  contains() { return true; }
}

afterEach(() => { vi.unstubAllGlobals(); vi.clearAllMocks(); });

function setup() {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag), createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener() {}, removeEventListener() {} });
  const d = testRulesData();
  vi.mocked(loadRulesData).mockResolvedValue(d);
  const host = { ownerDocument: { body } } as unknown as HTMLElement;
  const wizard = () => body.all().find(node => node.tag === 'dialog' && node.className.includes('dh-wiz'));
  const close = () => wizard()!.querySelector('.dh-wiz-x')!.click();
  const escape = () => wizard()!.listeners.cancel({ preventDefault() {} });
  const settle = () => new Promise(resolve => setTimeout(resolve, 0));
  return { body, d, host, wizard, close, escape, settle };
}

it('closes a level-up without a choice at once, and asks after a choice: Keep editing stays, Discard closes', async () => {
  const { d, host, wizard, close, escape, settle } = setup();
  const className = 'Test Class';
  const guide = guideFor(d, className);
  const character = buildCharacter(d, { ...emptyChoices(), name: 'Hero', className, subclass: subclassesOf(d, className)[0],
    ancestry: d.ancestries[0].name, community: d.communities[0].name, traits: suggestedTraits(guide),
    primary: testEntry('weapons', 'test-two-handed-starter-weapon').name, armor: testEntry('armor', 'test-armor').name, experiences: ['Singer', 'Traveler'],
    classItem: guide.classItems[0].charAt(0).toUpperCase() + guide.classItems[0].slice(1), cards: startingCards(d, className).slice(0, 2).map(e => e.name) });
  character.level = 4;

  await openLevelUp(host, character, vi.fn());
  close();
  await settle();
  expect(confirmDialog).not.toHaveBeenCalled();
  expect(wizard()).toBeUndefined();

  await openLevelUp(host, character, vi.fn());
  const experience = wizard()!.all().find(node => node.tag === 'input')!;
  experience.value = 'Witch hunter';
  experience.listeners.input({ preventDefault() {} });
  vi.mocked(confirmDialog).mockResolvedValueOnce(false);
  close();
  await settle();
  expect(confirmDialog).toHaveBeenCalledWith(sharedText('mancer.discard.text'), sharedText('mancer.discard.levelUpTitle'),
    sharedText('mancer.discard.confirm'), expect.objectContaining({ danger: true, cancelLabel: sharedText('mancer.discard.keep') }));
  expect(wizard()).toBeDefined();
  vi.mocked(confirmDialog).mockResolvedValueOnce(true);
  escape();
  await settle();
  expect(confirmDialog).toHaveBeenCalledTimes(2);
  expect(wizard()).toBeUndefined();
});

it('asks before discarding a character in creation only once a choice was made', async () => {
  const { d, host, wizard, close, settle } = setup();
  const character = emptyCharacter('Hero');
  character.mancer = { done: false, choices: emptyChoices() };
  await openMancer(host, character, vi.fn());
  const next = () => wizard()!.all().find(node => node.tag === 'button' && node.text() === 'Next');
  expect(next()).toBeDefined();
  close();
  await settle();
  expect(confirmDialog).not.toHaveBeenCalled();
  expect(wizard()).toBeUndefined();

  await openMancer(host, character, vi.fn());
  wizard()!.all().find(node => node.tag === 'button' && node.className.startsWith('cho') && node.text().startsWith(d.classes.find(e => e.kind === 'class')!.name))!.click();
  vi.mocked(confirmDialog).mockResolvedValueOnce(true);
  close();
  await settle();
  expect(vi.mocked(confirmDialog).mock.calls[0][1]).toBe(sharedText('mancer.discard.creationTitle'));
  expect(wizard()).toBeUndefined();
  expect(character.mancer.done).toBe(false);
});
