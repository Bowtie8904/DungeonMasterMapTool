import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { afterEach, expect, it, vi } from 'vitest';
import type { ResourceView, SourceView } from '../automation-v2/surfaces';
import { sourceRow } from '../automation-v2/widgets';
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

it('shows the four Summoning circles as one header widget with a level-capped total', () => {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  vi.stubGlobal('HTMLInputElement', Element);
  vi.stubGlobal('HTMLTextAreaElement', Element);
  const catalog: CompendiumFile = JSON.parse(v1CatalogText('classes'));
  const c = emptyCharacter('Summoner');
  c.mancer = { done: true };
  c.className = 'Summoner';
  c.subclass = 'Necromancy';
  c.level = 3;
  c.features = catalog.entries.filter(e => e.id === 'summoner' || e.id === 'summoner-necromancy-foundation')
    .flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '', source: `Class feature - ${e.name}` })));
  syncDerived(c);
  c.resources!['summoner-circle-1'] = 1;
  c.resources!['summoner-circle-2'] = 1;
  const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as Element;
  const widgets = root.querySelectorAll('div').filter(d => d.className === 'dh-resource-group');
  expect(widgets).toHaveLength(1);
  const widget = widgets[0];
  expect(widget.ariaLabel).toBe('Summoning circles');
  expect(widget.querySelectorAll('span').map(s => s.text())).toEqual(['First Circle', 'Second Circle', 'Third Circle', 'Fourth Circle']);
  const inputs = widget.querySelectorAll('input');
  expect(inputs.map(i => i.value)).toEqual(['1', '1', '0', '0']);
  expect(widget.querySelectorAll('output')).toHaveLength(0);
  expect(widget.title).toBe('Summoning circles: 2 / 3');
  inputs[2].value = '5';
  inputs[2].listeners.get('change')?.();
  expect(c.resources!['summoner-circle-3']).toBe(1);
  expect(root.querySelectorAll('input').filter(i => i.ariaLabel === 'Fourth Circle')).toHaveLength(1);
});

function stubDom(): void {
  vi.stubGlobal('document', { body: new Element('body'), createElement: (tag: string) => new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag), addEventListener: () => {} });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  vi.stubGlobal('HTMLInputElement', Element);
  vi.stubGlobal('HTMLTextAreaElement', Element);
}

function summoner(text: string): CharacterSheet {
  const catalog: CompendiumFile = JSON.parse(text);
  const c = emptyCharacter('Summoner');
  c.mancer = { done: true };
  c.className = 'Summoner';
  c.subclass = 'Necromancy';
  c.level = 3;
  c.features = catalog.entries.filter(e => e.id === 'summoner' || e.id === 'summoner-necromancy-foundation')
    .flatMap(e => (e.features ?? []).map(f => ({ ...structuredClone(f), text: f.text ?? '', source: `Class feature - ${e.name}` })));
  syncDerived(c);
  c.resources!['summoner-circle-1'] = 1;
  c.resources!['summoner-circle-2'] = 1;
  return c;
}

const flush = async () => { for (let i = 0; i < 40; i++) await new Promise(resolve => setTimeout(resolve, 0)); };
const groupsOf = (root: Element) => root.querySelectorAll('div').filter(d => d.className === 'dh-resource-group');
/** v1's circular widget structure: each `label.dh-resource-slot` holds a visually hidden `span.dh-resource-slot-label` and the input. */
const slots = (widget: Element) => widget.children.map(child => {
  const slot = child as Element;
  const [label, input] = slot.children as Element[];
  return { slot: `${slot.tag}.${slot.className}`, label: `${label.tag}.${label.className}`, text: label.text(), input: input.tag,
    aria: input.ariaLabel, value: input.value };
});

it('renders a v2 Summoner\'s circles in the header as the same circular widget as v1', async () => {
  stubDom();
  const v1 = renderSheetView({ character: summoner(v1CatalogText('classes')), onRoll: () => true }) as unknown as Element;
  const v2 = renderSheetView({ character: summoner(liveCatalogText('classes')), onRoll: () => true, onV2Commit: async () => true }) as unknown as Element;
  await flush();
  const [v1Widget] = groupsOf(v1);
  const v2Widgets = groupsOf(v2);
  expect(v2Widgets).toHaveLength(1);
  const [widget] = v2Widgets;
  expect(widget.ariaLabel).toBe(v1Widget.ariaLabel);
  expect(widget.title).toBe(v1Widget.title);
  expect(widget.title).toBe('Summoning circles: 2 / 3');
  expect(slots(widget)).toEqual(slots(v1Widget));
  expect(slots(widget).map(slot => slot.value)).toEqual(['1', '1', '0', '0']);
  // Every circle input sits in a fixed-size circular slot (style.css .dh-resource-slot: 36px, border-radius 50%); none is a
  // free label + default-width input, which spilled out of the header.
  const circleInputs = v2.querySelectorAll('input').filter(i => /Circle$/.test(i.ariaLabel));
  expect(circleInputs).toHaveLength(4);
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
