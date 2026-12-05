import { testCatalog } from '../test-support/test-catalogs';
import { afterEach, expect, it, vi } from 'vitest';
import type { ResourceView, SourceView } from './automation/surfaces';
import { sourceRow } from './automation/widgets';
import type { CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived } from './engine';
import { renderSheetView } from './view';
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
  removeAttribute(name: string): void { delete this.attributes[name]; }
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

function stubDom(): void {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  vi.stubGlobal('HTMLInputElement', Element);
  vi.stubGlobal('HTMLTextAreaElement', Element);
}

// "Test Summoning Class" declares a resource per circle, grouped as one header widget; its subclass binds an entity to a circle.
const catalog: CompendiumFile = testCatalog('classes');
const CLASS = catalog.entries.find(e => e.id === 'test-summoning-class')!;
const SUBCLASS = catalog.entries.find(e => e.id === 'test-summoning-class-bound-path-foundation')!;
type ResourceStep = { type: string; id: string; label: string; group?: string };
const circles = CLASS.features!.flatMap(feature => (feature.automation as { rules?: Array<{ steps: ResourceStep[] }> } | undefined)?.rules ?? [])
  .flatMap(rule => rule.steps).filter(step => step.type === 'resource');
const LEVEL = 3;
/** The circles holding an entity (value 1); the others are empty. */
const FILLED = 2;

function summoner(): CharacterSheet {
  const c = emptyCharacter('Summoner');
  c.mancer = { done: true };
  c.className = CLASS.name;
  c.subclass = SUBCLASS.name;
  c.level = LEVEL;
  c.features = [CLASS, SUBCLASS]
    .flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '', source: `Class feature - ${e.name}` })));
  syncDerived(c);
  for (const circle of circles.slice(0, FILLED)) c.resources![circle.id] = 1;
  return c;
}

const flush = async () => { for (let i = 0; i < 40; i++) await new Promise(resolve => setTimeout(resolve, 0)); };
const groupsOf = (root: Element) => root.querySelectorAll('div').filter(d => d.className === 'dh-resource-group');
/** The circular widget structure: each `label.dh-resource-slot` holds a visually hidden `span.dh-resource-slot-label` and the input. */
const slots = (widget: Element) => widget.children.map(child => {
  const slot = child as Element;
  const [label, input] = slot.children as Element[];
  return { slot: `${slot.tag}.${slot.className}`, label: `${label.tag}.${label.className}`, text: label.text(), input: input.tag,
    aria: input.ariaLabel, value: input.value };
});

// A summoning class's header circles are the circular resource widget, its structure asserted as literals.
it("renders a v2 class's grouped circles in the header as the circular resource widget", async () => {
  stubDom();
  const v2 = renderSheetView({ character: summoner(), onRoll: () => true, onCommit: async () => true }) as unknown as Element;
  await flush();
  const v2Widgets = groupsOf(v2);
  expect(v2Widgets).toHaveLength(1);
  const [widget] = v2Widgets;
  const group = circles[0].group!;
  expect(circles.every(circle => circle.group === group)).toBe(true);
  expect(widget.ariaLabel).toBe(group);
  expect(widget.title).toBe(`${group}: ${FILLED} / ${LEVEL}`);
  expect(slots(widget)).toEqual(circles.map((circle, i) => ({ slot: 'label.dh-resource-slot',
    label: 'span.dh-resource-slot-label', text: circle.label, input: 'input', aria: circle.label, value: i < FILLED ? '1' : '0' })));
  // Every circle input sits in a fixed-size circular slot (daggerheart/sheet.css .dh-resource-slot: 36px, border-radius 50%); none is a
  // free label + default-width input, which spilled out of the header.
  const labels = circles.map(circle => circle.label);
  const circleInputs = v2.querySelectorAll('input').filter(i => labels.includes(i.ariaLabel));
  expect(circleInputs).toHaveLength(circles.length);
  expect(widget.querySelectorAll('input')).toEqual(circleInputs);
});

it('shows v2 grouped resources on a source row as v1\'s card row: the group name and its circles', () => {
  stubDom();
  const views: ResourceView[] = ['First', 'Second', 'Third', 'Fourth'].map((name, i) => ({ id: `circle-${i}`, label: `${name} Circle`,
    value: i < 2 ? 1 : 0, room: 1, group: 'Summoning circles', groupMax: 3 }));
  const view = { resources: views, modes: [], entities: [], effectCounters: [], stateFields: [], layout: { loose: [], groups: [], trailing: [] } };
  const row = sourceRow(view as unknown as SourceView, 'Summon Entity', async () => {}, undefined, 'resources') as unknown as Element;
  expect(row.children).toHaveLength(1);
  const group = row.children[0] as Element;
  expect(group.className).toBe('row');
  expect(group.children[0]).toBe('Summoning circles');
  const widget = group.children[1] as Element;
  expect(widget.className).toBe('dh-resource-group');
  expect(widget.title).toBe('Summoning circles: 2 / 3');
  expect(slots(widget).map(slot => [slot.slot, slot.label, slot.text, slot.value])).toEqual([
    ['label.dh-resource-slot', 'span.dh-resource-slot-label', 'First Circle', '1'],
    ['label.dh-resource-slot', 'span.dh-resource-slot-label', 'Second Circle', '1'],
    ['label.dh-resource-slot', 'span.dh-resource-slot-label', 'Third Circle', '0'],
    ['label.dh-resource-slot', 'span.dh-resource-slot-label', 'Fourth Circle', '0'],
  ]);
});
