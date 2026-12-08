import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import type { DiceDesigns } from '../dice3d/types';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { DESIGN_SAVE_DELAY_MS, DiceSettings, type DiceSettingsDeps } from './dice-settings';

const DESIGNS: DiceDesigns = {
  hope: { body: '#d9a93a', ink: '#3a2606', finish: 'gloss' },
  fear: { body: '#4b3279', ink: '#eadcff', finish: 'gloss' },
  other: { body: '#2b3747', ink: '#e2edfa', finish: 'matte' },
};

let storage: Map<string, string>;

beforeEach(() => {
  installFakeDom();
  storage = new Map();
  vi.stubGlobal('localStorage', { getItem: (key: string) => storage.get(key) ?? null, setItem: (key: string, value: string) => storage.set(key, value) });
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

function fixture() {
  const tray = { setShow3d: vi.fn(), setQuality: vi.fn() };
  const toast = vi.fn();
  let onChange: (designs: DiceDesigns) => void = () => {};
  const editor = { element: document.createElement('div'), setDesigns: vi.fn(), dispose: vi.fn() };
  const createEditor = vi.fn((opts: { designs: DiceDesigns; onChange(designs: DiceDesigns): void }) => {
    onChange = opts.onChange;
    return editor;
  });
  const deps = {
    loadDesigns: vi.fn(async () => DESIGNS),
    saveDesigns: vi.fn(async (designs: DiceDesigns) => designs),
    loadEditor: vi.fn(async () => createEditor),
  } satisfies DiceSettingsDeps;
  const dice = new DiceSettings({ tray, toast }, deps);
  const root = dice.element as unknown as FakeElement;
  const checkbox = root.querySelector('input')!;
  const quality = (label: string) => root.buttons(label)[0];
  const open = async (isOpen: boolean) => {
    root.open = isOpen;
    await root.dispatch('toggle');
    await settle();
  };
  return { dice, root, tray, toast, deps, editor, createEditor, checkbox, quality, open, change: (d: DiceDesigns) => onChange(d) };
}

it('rolls the dice below the windows by default and over them once chosen, stored on this device', async () => {
  const f = fixture();
  const html = (document as unknown as { documentElement: FakeElement }).documentElement;
  const above = f.root.querySelectorAll('input').find(input => input.parentElement?.text().includes('Roll dice over windows'))!;
  expect([above.checked, html.classList.contains('dice-above-windows')]).toEqual([false, false]);
  await above.toggle(true);
  expect(storage.get('dmmt.diceAboveWindows')).toBe('1');
  expect(html.classList.contains('dice-above-windows')).toBe(true);
  await f.checkbox.toggle(false);
  expect(above.disabled).toBe(true);
});

it('shows 3D dice in high quality by default and stores both choices on this device', async () => {
  const f = fixture();
  expect(f.checkbox.checked).toBe(true);
  expect(f.quality('High').getAttribute('aria-pressed')).toBe('true');
  expect(f.quality('Low').getAttribute('aria-pressed')).toBe('false');
  await f.quality('Low').click();
  expect(storage.get('dmmt.diceQuality')).toBe('low');
  expect(f.tray.setQuality).toHaveBeenCalledWith('low');
  expect(f.quality('Low').getAttribute('aria-pressed')).toBe('true');
  await f.checkbox.toggle(false);
  expect(storage.get('dmmt.show3dDice')).toBe('0');
  expect(f.tray.setShow3d).toHaveBeenCalledWith(false);
  expect(f.quality('High').disabled).toBe(true);
  storage.set('dmmt.show3dDice', '0');
  expect(fixture().checkbox.checked).toBe(false);
});

it('hides the 3D controls and loads no editor while the table has physical dice off', async () => {
  const f = fixture();
  await f.open(true);
  const [offLine, controls] = (f.root.querySelector('.settings-fold-body')!.children as FakeElement[]);
  expect(controls.classList.contains('hidden')).toBe(true);
  expect(offLine.classList.contains('hidden')).toBe(false);
  expect(f.deps.loadEditor).not.toHaveBeenCalled();
  f.dice.setTable(true);
  await settle();
  expect(controls.classList.contains('hidden')).toBe(false);
  expect(offLine.classList.contains('hidden')).toBe(true);
  expect(f.createEditor).toHaveBeenCalledWith(expect.objectContaining({ designs: DESIGNS }));
});

it('loads "My dice" when the group opens, saves changes after a pause and frees the editor when it closes', async () => {
  const f = fixture();
  f.dice.setTable(true);
  expect(f.deps.loadEditor).not.toHaveBeenCalled();
  await f.open(true);
  expect(f.root.querySelector('.dice-design-editor')!.children).toEqual([f.editor.element]);
  vi.useFakeTimers();
  const blue = { ...DESIGNS, other: { ...DESIGNS.other, body: '#0000ff' } };
  f.change({ ...DESIGNS, other: { ...DESIGNS.other, body: '#ff0000' } });
  f.change(blue);
  vi.advanceTimersByTime(DESIGN_SAVE_DELAY_MS - 1);
  expect(f.deps.saveDesigns).not.toHaveBeenCalled();
  vi.advanceTimersByTime(1);
  expect(f.deps.saveDesigns.mock.calls).toEqual([[blue]]);
  f.change(DESIGNS);
  vi.useRealTimers();
  await f.open(false);
  expect(f.deps.saveDesigns).toHaveBeenLastCalledWith(DESIGNS);
  expect(f.editor.dispose).toHaveBeenCalledOnce();
  await f.open(true);
  expect(f.deps.loadDesigns).toHaveBeenCalledOnce();
  expect(f.createEditor).toHaveBeenLastCalledWith(expect.objectContaining({ designs: DESIGNS }));
});

it('tells the player when the designs could not be saved', async () => {
  const f = fixture();
  f.deps.saveDesigns.mockRejectedValueOnce(new Error('offline'));
  f.dice.setTable(true);
  await f.open(true);
  f.change(DESIGNS);
  f.dice.dispose();
  await settle();
  expect(f.toast).toHaveBeenCalledWith('Your dice were not saved: offline');
});
