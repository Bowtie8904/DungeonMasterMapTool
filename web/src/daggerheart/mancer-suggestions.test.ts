// The Character Mancer's suggestions and background fields: a class of the code guides (CLASS_GUIDES) gets its suggested gear
// marked, a class without one (the test classes) falls back to the generic guide. The guided class is a copy of "Test Class"
// named after a guide, with starter gear renamed to the guide's suggestions; its names are read from the guide.
import { afterEach, expect, it, vi } from 'vitest';
import { COMMON_BACKGROUND_FIELDS, emptyCharacter } from './data';
import { openLevelUp, openMancer } from './mancer';
import { buildCharacter, creationUnarmedWeapon, elementChoices, emptyChoices, subclassCard, guideFor, loadRulesData, shortSubclass, startingCards, subclassesOf, suggestedTraits, type RulesData } from './rules';
import { testEntry, testRulesData } from '../test-support/test-catalogs';
import { CLASS_GUIDES } from './guide';
import { stanceCatalog } from './creation-declarations';
import { sharedText } from './text-catalog';
import type { CompendiumEntry } from './compendium';

vi.mock('./rules', async importOriginal => ({
  ...await importOriginal<typeof import('./rules')>(),
  loadRulesData: vi.fn(),
}));

class Element {
  className = '';
  value = '';
  disabled = false;
  classList = { toggle() {} };
  textContent = '';
  children: Array<Element | string> = [];
  parent?: Element;
  listeners: Record<string, (event: { key?: string; preventDefault(): void }) => void> = {};
  constructor(readonly tag: string) {}
  append(...nodes: Array<Element | string>) {
    for (const node of nodes) {
      if (node instanceof Element) node.parent = this;
      this.children.push(node);
    }
  }
  replaceChildren(...nodes: Array<Element | string>) { this.children = []; this.append(...nodes); }
  addEventListener(type: string, handler: (event: { key?: string; preventDefault(): void }) => void) { this.listeners[type] = handler; }
  remove() { if (this.parent) this.parent.children = this.parent.children.filter(child => child !== this); }
  querySelector(selector: string): Element | null {
    return this.all().find(node => selector.startsWith('.') && node.className.split(' ').includes(selector.slice(1))) ?? null;
  }
  all(): Element[] { return [this, ...this.children.flatMap(child => child instanceof Element ? child.all() : [])]; }
  text(): string { return this.textContent + this.children.map(child => typeof child === 'string' ? child : child.text()).join(''); }
  click() { this.listeners.click?.({ preventDefault() {} }); }
}

const data: RulesData = testRulesData();
const CLASS = 'Test Class';
const SECOND_CLASS = 'Test Second Class';
const heading = (body: Element) => body.all().find(node => node.tag === 'h2')?.text();
const row = (body: Element, name: string) => body.all().find(node => node.tag === 'tr' && node.text().startsWith(name))!;
const SUGGESTED = 'suggested';

afterEach(() => { vi.unstubAllGlobals(); vi.clearAllMocks(); });

/** The class's first subclass without an element choice, with its first two tier 1 stances when it declares stances. */
function subclassChoices(d: RulesData, className: string): { subclass: string; stances?: string[] } {
  const features = (name: string) => subclassCard(d, name, 'foundation')?.features ?? [];
  const subclass = subclassesOf(d, className).find(name => !features(name).some(f => elementChoices(f.automation).length))!;
  const stances = features(subclass).flatMap(f => stanceCatalog(f.automation)).filter(st => st.tier <= 1).slice(0, 2).map(st => st.name);
  return { subclass, ...(stances.length ? { stances } : {}) };
}

async function open(className: string, d: RulesData = data) {
  const body = new Element('body');
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag), addEventListener() {}, removeEventListener() {} });
  vi.mocked(loadRulesData).mockResolvedValue(d);
  const choices = { ...emptyChoices(), className, ...subclassChoices(d, className), ancestry: d.ancestries[0].name, community: d.communities[0].name };
  const character = emptyCharacter('Hero');
  character.mancer = { done: false, choices };
  await openMancer({ ownerDocument: { body } } as unknown as HTMLElement, character, vi.fn());
  const button = (label: string) => body.all().find(node => node.tag === 'button' && node.text() === label)!;
  const primaryTitle = sharedText('mancer.step.primary.title');
  for (let i = 0; i < 10 && heading(body) !== primaryTitle; i++) button('Next').click();
  expect(heading(body)).toBe(primaryTitle);
  return { body, heading: () => heading(body), button };
}

/**
 * The test data with a copy of "Test Class" (and its subclasses) named after a class of the code guides that suggests a primary
 * weapon, a secondary weapon and armor, and the starter gear renamed to the guide's suggestions; an extra unsuggested starter
 * weapon of each slot and an unsuggested starter armor stay as they are.
 */
function guidedData() {
  const [className, guide] = Object.entries(CLASS_GUIDES).find(([, g]) => g.primary && g.secondary && g.armor)!;
  const d = structuredClone(data);
  const copy = (e: CompendiumEntry): CompendiumEntry => ({ ...structuredClone(e), id: `${e.id}-guided`,
    name: e.kind === 'class' ? className : e.name.replace(`${CLASS}:`, `${className}:`), ...(e.parent ? { parent: className } : {}) });
  d.classes.push(...d.classes.filter(e => e.name === CLASS || e.parent === CLASS).map(copy));
  const rename = (list: CompendiumEntry[], id: string, name: string) => {
    const original = structuredClone(list.find(e => e.id === id)!);
    list.push({ ...original, id: `${id}-guided`, name });
  };
  rename(d.weapons, 'test-blade', guide.primary!);
  rename(d.weapons, 'test-starter-shield', guide.secondary!);
  rename(d.armor, 'test-armor', guide.armor!);
  return { d, className, guide };
}

it('highlights the guide\'s primary, secondary and armor suggestions without selecting them', async () => {
  const { d, className, guide } = guidedData();
  const { body, heading, button } = await open(className, d);
  const primaryRow = row(body, guide.primary!);
  expect(primaryRow.text()).toContain(SUGGESTED);
  expect(primaryRow.className).not.toContain('sel');
  expect(row(body, testEntry('weapons', 'test-blade').name).text()).not.toContain(SUGGESTED);
  primaryRow.click();
  button('Next').click();
  expect(heading()).toBe(sharedText('mancer.step.secondary.title'));
  const secondaryRow = row(body, guide.secondary!);
  expect(secondaryRow.text()).toContain(SUGGESTED);
  expect(secondaryRow.className).not.toContain('sel');
  secondaryRow.click();
  button('Next').click();
  expect(heading()).toBe(sharedText('mancer.step.armor.title'));
  expect(row(body, guide.armor!).text()).toContain(SUGGESTED);
  expect(row(body, testEntry('armor', 'test-armor').name).text()).not.toContain(SUGGESTED);
});

it('does not offer the generated unarmed weapon in creation and requires an ordinary weapon', async () => {
  const stanceClass = 'Test Stance Class';
  const unarmed = creationUnarmedWeapon(data, { ...emptyChoices(), className: stanceClass })!;
  const { body, heading, button } = await open(stanceClass);
  expect(body.text()).not.toContain(unarmed.name);
  row(body, testEntry('weapons', 'test-blade').name).click();
  button('Next').click();
  expect(heading()).toBe(sharedText('mancer.step.secondary.title'));
  row(body, testEntry('weapons', 'test-starter-shield').name).click();
  button('Next').click();
  expect(heading()).toBe(sharedText('mancer.step.armor.title'));
});

it('suggests nothing for a class without a guide and skips the secondary step for a two-handed weapon', async () => {
  const { body, heading, button } = await open(CLASS);
  expect(body.text()).not.toContain(SUGGESTED);
  row(body, testEntry('weapons', 'test-two-handed-starter-weapon').name).click();
  button('Next').click();
  expect(heading()).toBe(sharedText('mancer.step.armor.title'));
});

function backgroundWizardSetup() {
  const body = new Element('body');
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag), addEventListener() {}, removeEventListener() {} });
  const d = structuredClone(data);
  d.classes.find(e => e.kind === 'class' && e.name === CLASS)!.backgroundFields = ['Instrument'];
  d.classes.find(e => e.kind === 'class' && e.name === SECOND_CLASS)!.backgroundFields = ['instrument', 'Patron', 'Age', 'Sphere of influence'];
  vi.mocked(loadRulesData).mockResolvedValue(d);
  const guide = guideFor(CLASS);
  const choices = { ...emptyChoices(), name: 'Hero', className: CLASS, ...subclassChoices(d, CLASS),
    ancestry: d.ancestries[0].name, community: d.communities[0].name, traits: suggestedTraits(guide),
    primary: testEntry('weapons', 'test-two-handed-starter-weapon').name, armor: testEntry('armor', 'test-armor').name, experiences: ['Singer', 'Traveler'],
    classItem: guide.classItems[0].charAt(0).toUpperCase() + guide.classItems[0].slice(1),
    cards: startingCards(d, CLASS).slice(0, 2).map(e => e.name) };
  const character = buildCharacter(d, choices);
  const heading = () => body.all().find(node => node.tag === 'h2')?.text();
  const button = (label: string) => body.all().find(node => node.tag === 'button' && node.text() === label)!;
  const input = (label: string) => body.all().find(node => node.tag === 'label' && node.text().startsWith(label))!
    .all().find(node => node.tag === 'input')!;
  const fill = (label: string, value: string) => {
    const node = input(label);
    node.value = value;
    node.listeners.input?.({ preventDefault() {} });
  };
  return { body, d, character, heading, button, input, fill, host: { ownerDocument: { body } } as unknown as HTMLElement };
}

it('offers all shared and configured fields in creation and applies optional answers only on completion', async () => {
  const { body, character, heading, button, fill, host } = backgroundWizardSetup();
  character.mancer!.done = false;
  const done = vi.fn();
  await openMancer(host, character, done);
  const identity = sharedText('mancer.step.identity.title');
  for (let i = 0; i < 20 && heading() !== identity; i++) button('Next').click();
  expect(heading()).toBe(identity);
  const labels = body.all().filter(node => node.tag === 'label').map(node => node.text());
  for (const field of [...COMMON_BACKGROUND_FIELDS, 'Instrument']) expect(labels.some(label => label.startsWith(field))).toBe(true);
  fill('Physique', 'Tall');
  fill('Instrument', 'Lute');
  expect(character.description.Instrument).toBe('');
  button('Next').click();
  button(sharedText('mancer.finish')).click();
  expect(character.description).toMatchObject({ Physique: 'Tall', Instrument: 'Lute', Attitude: '' });
  expect(done).toHaveBeenCalledOnce();
});

it('offers only new non-duplicate multiclass fields, keeps edits local, and accepts blank answers', async () => {
  const { body, d, character, heading, button, fill, host } = backgroundWizardSetup();
  character.level = 4;
  character.description.Instrument = 'Lute';
  const before = structuredClone(character);
  const done = vi.fn();
  await openLevelUp(host, character, done);
  fill('New Experience', 'Witch hunter');
  button('Next').click();
  body.all().find(node => node.tag === 'button' && node.text().startsWith(sharedText('mancer.advance.multiclass.title')))!.click();
  button('Next').click();
  body.all().find(node => node.tag === 'button' && node.text().startsWith(SECOND_CLASS))!.click();
  button(d.classes.find(e => e.kind === 'class' && e.name === SECOND_CLASS)!.domains![0]).click();
  const { subclass } = subclassChoices(d, SECOND_CLASS);
  body.all().find(node => node.tag === 'button' && node.text().startsWith(shortSubclass(subclass)))!.click();
  button('Next').click();
  expect(heading()).toBe('Your new class background');
  expect(body.all().filter(node => node.tag === 'label').map(node => node.text())).toEqual(['Patron', 'Sphere of influence']);
  fill('Patron', 'The moon');
  expect(character).toEqual(before);
  button('Next').click();
  expect(heading()).toBe('Take a new domain card');
  body.all().find(node => node.tag === 'button' && node.className.startsWith('cho'))!.click();
  button('Next').click();
  button('Next').click();
  button('Level up!').click();
  expect(done).toHaveBeenCalledOnce();
  expect(character.description).toMatchObject({ Instrument: 'Lute', Patron: 'The moon', 'Sphere of influence': '' });
});
