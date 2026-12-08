import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { choice, choicePresentation, isLightColor, type ChoiceOption } from './choice';
import { installFakeDom, type FakeElement } from '../test-support/fake-dom';
import { choiceButtons, chosenLabels, optionLabels, pickChoice } from '../test-support/choice';

const plain = (...labels: string[]): ChoiceOption[] => labels.map(label => ({ id: label.toLowerCase(), label }));
const node = (control: { element: HTMLElement }) => control.element as unknown as FakeElement;
const press = (target: FakeElement, key: string) => {
  const box = target.parent!;
  const event = { key, target, preventDefault: vi.fn() };
  for (const listener of box.listeners.get('keydown') ?? []) listener(event as never);
  return event;
};

let dom: ReturnType<typeof installFakeDom>;
beforeEach(() => { dom = installFakeDom(); });
afterEach(() => vi.unstubAllGlobals());

describe('choice presentation', () => {
  it('uses segmented buttons for up to two short plain labels with one answer, and up to six with several', () => {
    expect(choicePresentation(plain('Agility', 'Strength'))).toBe('segmented');
    expect(choicePresentation(plain('Agility', 'Strength', 'Finesse', 'Instinct', 'Presence', 'Knowledge'), 2)).toBe('segmented');
  });

  it('uses a native select for more than two plain labels with one answer, and cards for a longer list with several answers', () => {
    expect(choicePresentation(plain('Agility', 'Strength', 'Finesse'))).toBe('select');
    expect(choicePresentation(plain('Agility', 'Strength', 'Finesse', 'Instinct', 'Presence', 'Knowledge'))).toBe('select');
    expect(choicePresentation(plain('A label much longer than a segment', 'B', 'C'))).toBe('select');
    const seven = plain('A', 'B', 'C', 'D', 'E', 'F', 'G');
    expect(choicePresentation(seven)).toBe('select');
    expect(choicePresentation(seven, 2)).toBe('cards');
  });

  it('uses cards for any description or meta line, and for long labels', () => {
    expect(choicePresentation([{ id: 'a', label: 'A', description: 'Text' }, { id: 'b', label: 'B' }])).toBe('cards');
    expect(choicePresentation([{ id: 'a', label: 'A', meta: 'Tier 1' }])).toBe('cards');
    expect(choicePresentation([{ id: 'a', label: 'A', description: 'Text' }, { id: 'b', label: 'B' }, { id: 'c', label: 'C' }])).toBe('cards');
    expect(choicePresentation(plain('A label much longer than a segment'))).toBe('cards');
    expect(choicePresentation(plain('A label much longer than a segment', 'B', 'C'), 2)).toBe('cards');
  });

  it('with toggleMax uses segmented buttons up to that many options and a select beyond, also after new options', () => {
    const picker = choice({ label: 'Die', toggleMax: 3, options: plain('A', 'B', 'C') });
    expect(picker.presentation).toBe('segmented');
    picker.setOptions(plain('A', 'B', 'C', 'D'));
    expect(picker.presentation).toBe('select');
  });

  it('renders each presentation with its roles and states', () => {
    const seg = choice({ label: 'Trait', options: plain('Agility', 'Strength'), value: ['strength'] });
    expect(node(seg).querySelector('.choice-seg')!.getAttribute('role')).toBe('group');
    expect(choiceButtons(node(seg)).map(button => button.getAttribute('aria-pressed'))).toEqual(['false', 'true']);

    const cards = choice({ label: 'Move', options: [{ id: 'a', label: 'A', description: 'Alpha', meta: 'Tier 1' }, { id: 'b', label: 'B', description: 'Beta' }] });
    const grid = node(cards).querySelector('.choice-cards')!;
    expect(grid.getAttribute('role')).toBe('radiogroup');
    expect(grid.getAttribute('aria-label')).toBe('Move');
    expect(choiceButtons(node(cards)).map(button => [button.getAttribute('role'), button.getAttribute('aria-checked'), button.text()]))
      .toEqual([['radio', 'false', 'ATier 1Alpha'], ['radio', 'false', 'BBeta']]);

    const select = choice({ label: 'Pick', options: plain('A', 'B', 'C', 'D', 'E', 'F', 'G'), placeholder: 'Choose...' });
    const list = node(select).querySelector('select')!;
    expect(list.getAttribute('aria-label')).toBe('Pick');
    expect(list.children.map(option => (option as FakeElement).text())).toEqual(['Choose...', 'A', 'B', 'C', 'D', 'E', 'F', 'G']);
    expect(select.value).toBe('');
  });
});

describe('choice selection', () => {
  it('chooses one option like a radio group and reports each change', async () => {
    const onChange = vi.fn();
    const control = choice({ label: 'Trait', options: plain('Agility', 'Strength', 'Finesse'), value: ['agility'], onChange });
    await pickChoice(node(control), 'Finesse');
    expect(control.value).toBe('finesse');
    expect(chosenLabels(node(control))).toEqual(['Finesse']);
    // A click on the chosen option keeps it: one answer is required.
    await pickChoice(node(control), 'Finesse');
    expect(onChange.mock.calls).toEqual([[['finesse']]]);
  });

  it('lets a single choice with min 0 be cleared', async () => {
    const control = choice({ label: 'Trait', options: plain('Agility', 'Strength'), value: ['agility'], min: 0 });
    await pickChoice(node(control), 'Agility');
    expect(control.values).toEqual([]);
  });

  it('chooses up to max options in option order and refuses more until one is cleared', async () => {
    const onChange = vi.fn();
    const control = choice({ label: 'Parts', options: plain('A', 'B', 'C', 'D', 'E', 'F', 'G'), max: 2, onChange, counter: (count, max) => `${count}/${max}` });
    expect(control.presentation).toBe('cards');
    const picker = node(control);
    expect(picker.querySelector('.choice-cards')!.getAttribute('role')).toBe('group');
    await pickChoice(picker, 'C');
    await pickChoice(picker, 'A');
    expect(control.values).toEqual(['a', 'c']);
    expect(picker.querySelector('.choice-counter')!.text()).toBe('2/2');
    const b = choiceButtons(picker)[1];
    expect([b.getAttribute('role'), b.getAttribute('aria-disabled')]).toEqual(['checkbox', 'true']);
    await pickChoice(picker, 'B');
    expect(control.values).toEqual(['a', 'c']);
    await pickChoice(picker, 'A');
    await pickChoice(picker, 'B');
    expect(control.values).toEqual(['b', 'c']);
    expect(onChange).toHaveBeenLastCalledWith(['b', 'c']);
  });

  it('keeps a disabled option listed with its reason and never chooses it', async () => {
    const onChange = vi.fn();
    const control = choice({ label: 'Card', onChange, options: [{ id: 'a', label: 'A', description: 'x' }, { id: 'b', label: 'B', description: 'y', disabled: 'Needs 3 Hope' }] });
    const b = choiceButtons(node(control))[1];
    expect([b.getAttribute('aria-disabled'), b.title, b.disabled]).toEqual(['true', 'Needs 3 Hope', false]);
    await pickChoice(node(control), 'B');
    expect(control.values).toEqual([]);
    expect(onChange).not.toHaveBeenCalled();
  });

  it('sets values without reporting them, replaces options and disables the whole picker', async () => {
    const onChange = vi.fn();
    const control = choice({ label: 'Die', options: plain('One', 'Two'), onChange });
    control.value = 'two';
    expect(chosenLabels(node(control))).toEqual(['Two']);
    control.setOptions(plain('Two', 'Three'));
    expect([optionLabels(node(control)), control.value]).toEqual([['Two', 'Three'], 'two']);
    control.disabled = true;
    expect(choiceButtons(node(control)).every(button => button.disabled)).toBe(true);
    await pickChoice(node(control), 'Three');
    expect(control.value).toBe('two');
    expect(onChange).not.toHaveBeenCalled();
  });
});

describe('choice search and keyboard', () => {
  const forms = Array.from({ length: 10 }, (_, i): ChoiceOption => ({ id: `f${i}`, label: `Form ${i}`, group: String(1 + i % 2),
    meta: i === 3 ? 'Agility +1' : undefined, description: i === 4 ? 'Swims fast' : 'Walks' }));

  it('shows a search box from nine options that filters label, meta and description, and a group filter', async () => {
    const control = choice({ label: 'Form', options: forms, groups: [{ id: '1', label: 'Tier 1' }, { id: '2', label: 'Tier 2' }], noMatch: 'None' });
    const picker = node(control);
    const search = picker.querySelector('input')!;
    const shown = () => choiceButtons(picker).filter(button => !button.hidden).map(button => button.children[0] as FakeElement).map(b => b.text());
    search.value = 'AGILITY';
    await search.dispatch('input');
    expect(shown()).toEqual(['Form 3']);
    search.value = 'swims';
    await search.dispatch('input');
    expect(shown()).toEqual(['Form 4']);
    search.value = 'nothing';
    await search.dispatch('input');
    expect(shown()).toEqual([]);
    expect(picker.querySelector('.choice-none')!.hidden).toBe(false);
    search.value = '';
    await search.dispatch('input');
    const groups = picker.querySelector('.choice-groups')!.querySelectorAll('button');
    expect(groups.map(button => button.text())).toEqual(['All', 'Tier 1', 'Tier 2']);
    await groups[2].click();
    expect(shown()).toEqual(['Form 1', 'Form 3', 'Form 5', 'Form 7', 'Form 9']);
    expect(groups.map(button => button.getAttribute('aria-pressed'))).toEqual(['false', 'false', 'true']);
  });

  it('has no search box for eight options', () => {
    expect(node(choice({ label: 'Form', options: forms.slice(0, 8) })).querySelector('input')).toBeNull();
  });

  it('moves and chooses with arrow keys in a single-choice card grid, with one Tab stop', () => {
    const control = choice({ label: 'Move', options: [{ id: 'a', label: 'A', description: 'x' }, { id: 'b', label: 'B', description: 'y', disabled: 'No' },
      { id: 'c', label: 'C', description: 'z' }], value: ['a'] });
    const [a, b, c] = choiceButtons(node(control));
    expect([a.tabIndex, b.tabIndex, c.tabIndex]).toEqual([0, -1, -1]);
    press(a, 'ArrowDown');
    // The disabled option takes focus but is not chosen.
    expect([dom.document.activeElement, control.value]).toEqual([b, 'a']);
    const event = press(b, 'ArrowRight');
    expect(event.preventDefault).toHaveBeenCalled();
    expect([dom.document.activeElement, control.value]).toEqual([c, 'c']);
    expect([a.tabIndex, c.tabIndex]).toEqual([-1, 0]);
    press(c, 'Home');
    expect(control.value).toBe('a');
    press(a, 'ArrowUp');
    expect(control.value).toBe('c');
  });

  it('moves focus without choosing between segmented buttons', () => {
    const control = choice({ label: 'Trait', options: plain('Agility', 'Strength'), value: ['agility'] });
    const [agility, strength] = choiceButtons(node(control));
    press(agility, 'ArrowRight');
    expect([dom.document.activeElement, control.value]).toEqual([strength, 'agility']);
  });
});

describe('portrait rows', () => {
  const people = (count: number): ChoiceOption[] => Array.from({ length: count }, (_, i) => ({ id: `p${i}`, label: `Person ${i}`, portrait: {} }));
  const rows = (control: { element: HTMLElement }) => node(control).querySelectorAll('.choice-person');

  it('lists characters as rows with a portrait image or initial, the name and a marker', () => {
    const control = choice({ label: 'Ally', options: [{ id: 'a', label: 'ava', portrait: { image: 'a.png', color: '#123456' } },
      { id: 'b', label: 'Bo', portrait: { color: '#654321' }, marker: '(you)' }] });
    expect(control.presentation).toBe('portraits');
    const list = node(control).querySelector('.choice-people')!;
    expect([list.getAttribute('role'), list.getAttribute('aria-label')]).toEqual(['radiogroup', 'Ally']);
    const [a, b] = rows(control);
    expect((a.querySelector('.choice-portrait img') as unknown as { src: string }).src).toBe('a.png');
    expect([b.querySelector('.choice-portrait')!.text(), b.querySelector('b')!.text(), b.querySelector('.choice-marker')!.text()]).toEqual(['B', 'Bo', '(you)']);
    expect(a.querySelector('.choice-check')).not.toBeNull();
  });

  it('chooses one row like a radio group with one Tab stop and arrow keys', () => {
    const control = choice({ label: 'Ally', options: [...people(2), { id: 'x', label: 'Gone', portrait: {}, disabled: 'Not on the map' }, ...people(4).slice(2)] });
    const [first, second, gone] = rows(control);
    expect(rows(control).map(row => [row.getAttribute('role'), row.getAttribute('aria-checked')])).toEqual(Array(5).fill(['radio', 'false']));
    expect([first.tabIndex, second.tabIndex]).toEqual([0, -1]);
    press(first, 'ArrowDown');
    expect([control.value, second.tabIndex, first.tabIndex]).toEqual(['p1', 0, -1]);
    expect(second.getAttribute('aria-checked')).toBe('true');
    press(second, 'ArrowDown');
    // The disabled row stays listed, greyed with its reason, and is never chosen.
    expect([dom.document.activeElement, control.value, gone.getAttribute('aria-disabled'), gone.title]).toEqual([gone, 'p1', 'true', 'Not on the map']);
    press(gone, 'ArrowDown');
    expect(control.value).toBe('p2');
  });

  it('chooses several rows as checkboxes up to max with a counter', async () => {
    const control = choice({ label: 'Targets', options: people(3), max: 2, counter: (count, max) => `${count} of ${max}` });
    const picker = node(control);
    expect(picker.querySelector('.choice-people')!.getAttribute('role')).toBe('group');
    await pickChoice(picker, 'Person 2');
    await pickChoice(picker, 'Person 0');
    expect(picker.querySelector('.choice-counter')!.text()).toBe('2 of 2');
    expect(rows(control).map(row => [row.getAttribute('role'), row.getAttribute('aria-checked'), row.getAttribute('aria-disabled')]))
      .toEqual([['checkbox', 'true', null], ['checkbox', 'false', 'true'], ['checkbox', 'true', null]]);
    await pickChoice(picker, 'Person 1');
    expect(control.values).toEqual(['p0', 'p2']);
  });

  it('gets a search box from nine rows', async () => {
    expect(node(choice({ label: 'Ally', options: people(8) })).querySelector('input')).toBeNull();
    const control = choice({ label: 'Ally', options: people(9) });
    const search = node(control).querySelector('input')!;
    search.value = 'person 7';
    await search.dispatch('input');
    expect(rows(control).filter(row => !row.hidden).map(row => row.querySelector('b')!.text())).toEqual(['Person 7']);
  });
});

describe('isLightColor', () => {
  it('treats white and yellow as light and saturated blue as dark', () => {
    expect(isLightColor('#ffffff')).toBe(true);
    expect(isLightColor('#ffd600')).toBe(true);
    expect(isLightColor('#2979ff')).toBe(false);
    expect(isLightColor('not a colour')).toBe(false);
  });
});
