import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { quantityField, stepper, type StepperConfig } from './stepper';
import { installFakeDom, type FakeElement } from '../test-support/fake-dom';

let dom: ReturnType<typeof installFakeDom>;
beforeEach(() => { dom = installFakeDom(); });
afterEach(() => vi.unstubAllGlobals());

const make = (config: Partial<StepperConfig> = {}) => {
  const onChange = vi.fn();
  const control = stepper({ value: 2, min: 0, max: 4, label: 'Hope', onChange, ...config });
  const root = control.element as unknown as FakeElement;
  const [decrease, increase] = root.querySelectorAll('button');
  const input = control.input as unknown as FakeElement;
  return { control, root, decrease, increase, input, onChange };
};
const key = (input: FakeElement, name: string) => {
  const event = { key: name, target: input, preventDefault: vi.fn() };
  for (const listener of input.listeners.get('keydown') ?? []) listener(event as never);
  return event;
};
const wheel = (input: FakeElement, deltaY: number) => {
  const event = { deltaY, target: input, preventDefault: vi.fn() };
  for (const listener of input.listeners.get('wheel') ?? []) listener(event as never);
  return event;
};

describe('stepper', () => {
  it('names its group and buttons after the label and shows the value in a number input', () => {
    const { root, decrease, increase, input } = make();
    expect([root.getAttribute('role'), root.getAttribute('aria-label')]).toEqual(['group', 'Hope']);
    expect([decrease.getAttribute('aria-label'), increase.getAttribute('aria-label')]).toEqual(['Decrease Hope', 'Increase Hope']);
    expect([input.type, input.value, input.getAttribute('aria-label')]).toEqual(['number', '2', 'Hope']);
  });

  it('steps with the buttons, stops at the limits and disables the button at a limit', async () => {
    const { control, decrease, increase, onChange } = make({ value: 3 });
    await increase.click();
    expect([control.value, increase.disabled, decrease.disabled]).toEqual([4, true, false]);
    await increase.click();
    expect(control.value).toBe(4);
    await decrease.click(); await decrease.click(); await decrease.click(); await decrease.click();
    expect([control.value, decrease.disabled, increase.disabled]).toEqual([0, true, false]);
    expect(onChange.mock.calls.map(call => call[0])).toEqual([4, 3, 2, 1, 0]);
  });

  it('clamps the initial value, a set value and the value under new limits without reporting a change', () => {
    const { control, input, increase, onChange } = make({ value: 9 });
    expect(control.value).toBe(4);
    control.value = -3;
    expect([control.value, input.value]).toEqual([0, '0']);
    control.value = 3;
    control.setLimits(0, 2);
    expect([control.value, input.max, increase.disabled]).toEqual([2, '2', true]);
    control.setLimits(1, Infinity);
    expect([control.value, input.min, input.max, increase.disabled]).toEqual([2, '1', '', false]);
    expect(onChange).not.toHaveBeenCalled();
  });

  it('commits a typed value clamped and snapped to the step, and reverts input that is not a number', async () => {
    const { control, input, onChange } = make();
    input.value = '7';
    await input.dispatch('change');
    expect([control.value, input.value]).toEqual([4, '4']);
    input.value = '1.4';
    await input.dispatch('change');
    expect(control.value).toBe(1);
    input.value = '';
    await input.dispatch('change');
    expect([control.value, input.value]).toEqual([1, '1']);
    expect(onChange.mock.calls.map(call => call[0])).toEqual([4, 1]);
  });

  it('commits the typed value on Enter, once', async () => {
    const { control, input, onChange } = make();
    input.value = '3';
    key(input, 'Enter');
    await input.dispatch('change');
    expect([control.value, onChange.mock.calls.length]).toEqual([3, 1]);
  });

  it('steps with Arrow Up and Down on the input, from a typed value', () => {
    const { control, input, onChange } = make();
    expect(key(input, 'ArrowUp').preventDefault).toHaveBeenCalled();
    expect(control.value).toBe(3);
    key(input, 'ArrowDown'); key(input, 'ArrowDown');
    expect(control.value).toBe(1);
    input.value = '3';
    key(input, 'ArrowUp');
    expect(control.value).toBe(4);
    expect(key(input, 'Tab').preventDefault).not.toHaveBeenCalled();
    expect(onChange.mock.calls.map(call => call[0])).toEqual([3, 2, 1, 4]);
  });

  it('steps with the mouse wheel only while the input has focus', () => {
    const { control, input } = make();
    expect(wheel(input, -100).preventDefault).not.toHaveBeenCalled();
    expect(control.value).toBe(2);
    input.focus();
    expect(dom.document.activeElement).toBe(input);
    expect(wheel(input, -100).preventDefault).toHaveBeenCalled();
    wheel(input, -100);
    wheel(input, 100);
    expect(control.value).toBe(3);
  });

  it('disables the input and both buttons while disabled', async () => {
    const { control, input, decrease, increase, onChange } = make({ disabled: true });
    expect([input.disabled, decrease.disabled, increase.disabled]).toEqual([true, true, true]);
    await increase.click();
    control.disabled = false;
    expect([input.disabled, decrease.disabled, increase.disabled]).toEqual([false, false, false]);
    expect(onChange).not.toHaveBeenCalled();
  });

  it('takes typed numbers while typing when live, keeping the typed text until it is committed', async () => {
    const { control, increase, input, onChange } = make({ live: true });
    input.value = '4';
    await input.dispatch('input');
    expect([control.value, onChange.mock.calls, increase.disabled]).toEqual([4, [[4]], true]);
    input.value = '';
    await input.dispatch('input');
    input.value = '9';
    await input.dispatch('input');
    expect([control.value, input.value, onChange.mock.calls]).toEqual([4, '9', [[4]]]);
    await input.dispatch('change');
    expect(input.value).toBe('4');
  });

  it('waits for Enter or blur without live', async () => {
    const { control, input, onChange } = make();
    input.value = '3';
    await input.dispatch('input');
    expect(control.value).toBe(2);
    expect(onChange).not.toHaveBeenCalled();
  });
});

describe('quantityField', () => {
  const field = (onChange = vi.fn()) => {
    const made = quantityField('Quantity (up to 240)', { value: 1, min: 1, max: 240, label: 'Quantity', onChange });
    const root = made.element as unknown as FakeElement;
    const slider = made.slider as unknown as FakeElement;
    return { ...made, root, slider, onChange };
  };

  it('puts a slider over the full range under the stepper, with the limits at its ends', () => {
    const { root, slider } = field();
    expect([slider.type, slider.min, slider.max, slider.value, slider.getAttribute('aria-label')]).toEqual(['range', '1', '240', '1', 'Quantity']);
    expect(root.querySelector('.stepper-field')).toBeTruthy();
    expect(root.querySelectorAll('.quantity-slider-ends span').map(span => span.textContent)).toEqual(['1', '240']);
  });

  it('moves the stepper with the slider and the slider with the stepper', async () => {
    const { control, slider, root, onChange } = field();
    slider.value = '120';
    await slider.dispatch('input');
    expect([control.value, control.input.value]).toEqual([120, '120']);
    const [, increase] = root.querySelectorAll('.stepper button');
    await increase.click();
    expect([control.value, slider.value]).toEqual([121, '121']);
    const input = control.input as unknown as FakeElement;
    input.value = '7';
    await input.dispatch('input');
    expect(slider.value).toBe('7');
    expect(onChange.mock.calls.map(call => call[0])).toEqual([120, 121, 7]);
  });
});
