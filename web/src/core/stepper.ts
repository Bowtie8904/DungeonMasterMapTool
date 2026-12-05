// One number stepper for every amount a player picks: a pill with a decrease button, the value and an increase button. The
// value is a real number input styled as text, so the player can also type it.
import { isAnyKey, isKey } from '../keys';
import { icon } from '../icons';
import { el } from './dom';

export interface StepperConfig {
  value: number;
  /** The smallest value; `-Infinity` for none. */
  min: number;
  /** The largest value; `Infinity` for none. */
  max: number;
  /** The amount one button press, arrow key or wheel notch changes the value by; default 1. Typed values snap to it. */
  step?: number;
  /** The stepper's accessible name; the buttons are named "Decrease <label>" and "Increase <label>". */
  label: string;
  /** Runs with the new value after the player changed it; setting `value` or the limits does not run it. */
  onChange?: (value: number) => void;
  /**
   * Runs `onChange` while the player types, for every typed number (snapped and clamped; the input keeps the typed text
   * until Enter or blur commit it). Without it a typed value counts only once committed.
   */
  live?: boolean;
  disabled?: boolean;
  /** Class of the stepper element, beside the shared `stepper` class. */
  class?: string;
}

/** A stepper made by {@link stepper}. */
export interface StepperControl {
  readonly element: HTMLElement;
  /** The number input inside the stepper; it always shows the current value. */
  readonly input: HTMLInputElement;
  /** The current value. Setting it clamps it to the limits, without running `onChange`. */
  value: number;
  /** Whether the whole stepper is disabled. */
  disabled: boolean;
  /** Changes the limits and clamps the value to them, without running `onChange`. */
  setLimits(min: number, max: number): void;
  focus(): void;
}

/**
 * Builds a stepper. The buttons change the value by `step` and are disabled at the limits. A typed value is committed on
 * Enter or when the input loses focus: it snaps to `step` and is clamped to the limits, and anything that is not a number
 * reverts to the current value. Arrow Up and Down on the input step, and so does the mouse wheel over the focused input.
 * A `live` stepper also takes each typed number as it is typed.
 */
export function stepper(config: StepperConfig): StepperControl {
  const step = config.step ?? 1;
  let min = config.min;
  let max = config.max;
  let disabled = config.disabled ?? false;
  const clamp = (n: number) => Math.min(max, Math.max(min, n));
  let value = clamp(config.value);

  const input = el('input', { type: 'number', class: 'stepper-value', step: String(step) });
  input.setAttribute('aria-label', config.label);
  const control = (name: string, text: string, delta: number): HTMLButtonElement => {
    const node = el('button', { type: 'button', class: 'stepper-button' });
    node.setAttribute('aria-label', text);
    node.append(icon(name));
    node.addEventListener('click', () => commit(value + delta));
    return node;
  };
  const decrease = control('subtract', `Decrease ${config.label}`, -step);
  const increase = control('add', `Increase ${config.label}`, step);
  const element = el('div', { class: `stepper${config.class ? ` ${config.class}` : ''}` }, decrease, input, increase);
  element.setAttribute('role', 'group');
  element.setAttribute('aria-label', config.label);

  function paintButtons(): void {
    decrease.disabled = disabled || value <= min;
    increase.disabled = disabled || value >= max;
  }
  function paint(): void {
    input.value = String(value);
    input.min = Number.isFinite(min) ? String(min) : '';
    input.max = Number.isFinite(max) ? String(max) : '';
    input.disabled = disabled;
    paintButtons();
  }
  function commit(next: number): void {
    const clamped = clamp(next);
    if (clamped === value) { paint(); return; }
    value = clamped;
    paint();
    config.onChange?.(value);
  }
  /** Commits the typed value, snapped to `step`; a value that is not a number reverts. */
  const commitTyped = () => {
    const typed = input.valueAsNumber;
    if (!Number.isFinite(typed)) { paint(); return; }
    commit(Math.round(typed / step) * step);
  };
  /** The value an arrow key or wheel notch starts from: the typed one when it is a number. */
  const base = () => Number.isFinite(input.valueAsNumber) ? input.valueAsNumber : value;

  input.addEventListener('change', commitTyped);
  if (config.live) input.addEventListener('input', () => {
    const typed = input.valueAsNumber;
    if (!Number.isFinite(typed)) return;
    const next = clamp(Math.round(typed / step) * step);
    if (next === value) return;
    value = next;
    paintButtons();
    config.onChange?.(value);
  });
  input.addEventListener('keydown', event => {
    if (isKey(event, 'Enter')) { commitTyped(); return; }
    if (!isAnyKey(event, 'ArrowUp', 'ArrowDown')) return;
    event.preventDefault();
    commit(base() + (isKey(event, 'ArrowUp') ? step : -step));
  });
  input.addEventListener('wheel', event => {
    if (disabled || input.ownerDocument.activeElement !== input || !event.deltaY) return;
    event.preventDefault();
    commit(base() + (event.deltaY < 0 ? step : -step));
  }, { passive: false });

  paint();
  return {
    element,
    input,
    get value() { return value; },
    set value(next: number) { value = clamp(next); paint(); },
    get disabled() { return disabled; },
    set disabled(next: boolean) { disabled = next; paint(); },
    setLimits(nextMin, nextMax) {
      min = nextMin;
      max = nextMax;
      value = clamp(value);
      paint();
    },
    focus() { input.focus(); },
  };
}

/** A labelled stepper inside a dialog: the caption beside the stepper (a `div`, because a label would click its first button). */
export function stepperField(caption: string | Node, control: StepperControl, cls = ''): HTMLElement {
  return el('div', { class: `stepper-field${cls ? ` ${cls}` : ''}` }, el('span', { class: 'stepper-caption' }, caption), control.element);
}
