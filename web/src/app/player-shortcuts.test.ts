import { afterEach, describe, expect, it, vi } from 'vitest';
import { PlayerShortcuts } from './player-shortcuts';
import { ToolsPanel } from './tools-panel';
import type { Actor } from '../protocol';

class Target {
  isContentEditable = false;
  constructor(readonly editable = false, readonly interactive = false) {}
  closest(selector: string): Target | null {
    return this.editable && selector.startsWith('input') || this.interactive && selector.startsWith('button') ? this : null;
  }
}

afterEach(() => vi.unstubAllGlobals());

function fixture() {
  let modal = false;
  vi.stubGlobal('HTMLElement', Target);
  vi.stubGlobal('document', { querySelector: () => modal ? {} : null });
  const actor: Actor = { id: 'hero', ownerId: 'player', name: 'Hero' };
  const win = {
    isOpen: false, minimised: false,
    get isMinimised() { return this.isOpen && this.minimised; },
    setOpen: vi.fn((open: boolean) => { win.isOpen = open; win.minimised = false; }),
    toggleMinimised: vi.fn(() => { win.minimised = !win.minimised; }),
    toggleQuickAccess: vi.fn(), closeQuickAccess: vi.fn(),
  };
  const handle = { bus: { takeDamage: vi.fn(() => { modal = true; return true; }) } };
  const other = { closeQuickAccess: vi.fn() };
  let toolsHidden = true;
  const view = { tool: 'draw', measureMode: 'radius', paused: false, focusActor: vi.fn(() => true) };
  const measure = { disabled: false, click: vi.fn(() => { view.tool = 'measure'; toolsHidden = false; }) };
  const distance = { click: vi.fn(() => { view.tool = 'measure'; view.measureMode = 'distance'; }) };
  const toolButtons = new Map([['measure', measure]]);
  const closeTools = vi.fn();
  const tools = Object.create(ToolsPanel.prototype) as ToolsPanel;
  Object.assign(tools, { host: { view }, toolButtons, distanceRulerButton: distance,
    flyout: { classList: { contains: () => toolsHidden } }, closeTools });
  const context = {
    myActors: [{ ...actor, id: 'disabled', disabled: true }, actor],
    sheets: {
      ensureSheet: vi.fn().mockResolvedValue(handle),
      windows: new Map<string, typeof win | typeof other>([[actor.id, win], ['other', other]]),
      quickAccessButton: new Target(),
    },
    view, tools, toast: vi.fn(), undoDrawing: vi.fn(), openSettings: vi.fn(), toggleLightButtons: vi.fn(),
    activeActor: () => context.myActors.find(a => !a.disabled),
  };
  const shortcuts = new PlayerShortcuts(context as never);
  const press = (key: string, overrides: Partial<KeyboardEvent> = {}) => {
    const event = { key, target: new Target(), preventDefault: vi.fn(), ...overrides };
    const handled = shortcuts.characterShortcut(event as never);
    return { handled, event };
  };
  const settle = async () => { await Promise.resolve(); await Promise.resolve(); };
  const escape = (overrides: Partial<KeyboardEvent> = {}) => {
    const event = { key: 'Escape', target: new Target(), preventDefault: vi.fn(), ...overrides };
    return { handled: shortcuts.settingsShortcut(event as never), event };
  };
  return { actor, context, toolButtons, closeTools, win, other, handle, measure, distance, press, escape, settle, modal: (open: boolean) => { modal = open; } };
}

describe('player character shortcuts', () => {
  it('opens the active sheet, then alternates condensed and expanded without closing it', async () => {
    const f = fixture();
    for (const [key, condensed] of [['c', false], ['c', true], ['C', false]] as const) {
      const { handled, event } = f.press(key);
      await f.settle();
      expect(handled).toBe(true);
      expect(event.preventDefault).toHaveBeenCalledOnce();
      expect(f.win.isOpen).toBe(true);
      expect(f.win.isMinimised).toBe(condensed);
    }
    expect(f.context.sheets.ensureSheet).toHaveBeenCalledWith(f.actor);
    expect(f.win.setOpen).toHaveBeenCalledTimes(1);
    expect(f.win.toggleMinimised).toHaveBeenCalledTimes(2);
  });

  it('uses the condensed-sheet tray only while that active sheet is open and condensed', async () => {
    const f = fixture();
    for (const [open, condensed, expected] of [
      [false, false, f.context.sheets.quickAccessButton],
      [true, false, f.context.sheets.quickAccessButton],
      [true, true, undefined],
      [false, true, f.context.sheets.quickAccessButton],
    ] as const) {
      f.win.isOpen = open;
      f.win.minimised = condensed;
      f.press('f');
      await f.settle();
      expect(f.win.toggleQuickAccess).toHaveBeenLastCalledWith(expected);
      expect(f.win.isOpen).toBe(open);
      expect(f.win.minimised).toBe(condensed);
    }
    expect(f.other.closeQuickAccess).toHaveBeenCalledTimes(4);
  });

  it('opens incoming-damage mitigation without opening the sheet or stacking queued dialogs', async () => {
    const f = fixture();
    f.press('d');
    f.press('d');
    await f.settle();
    expect(f.handle.bus.takeDamage).toHaveBeenCalledOnce();
    expect(f.win.setOpen).not.toHaveBeenCalled();
    expect(f.press('d').handled).toBe(false);
  });

  it.each(['c', 'f', 'd', 'r', ' '])('ignores %s while typing, composing, modified, repeated, handled or in a dialog', key => {
    const f = fixture();
    for (const overrides of [
      { target: new Target(true) }, { target: Object.assign(new Target(), { isContentEditable: true }) },
      { ctrlKey: true }, { metaKey: true }, { altKey: true }, { shiftKey: true },
      { repeat: true }, { isComposing: true }, { defaultPrevented: true },
    ]) {
      expect(f.press(key, overrides as Partial<KeyboardEvent>).handled).toBe(false);
    }
    f.modal(true);
    expect(f.press(key).handled).toBe(false);
    expect(f.context.sheets.ensureSheet).not.toHaveBeenCalled();
    expect(f.measure.click).not.toHaveBeenCalled();
    expect(f.distance.click).not.toHaveBeenCalled();
    expect(f.context.view.focusActor).not.toHaveBeenCalled();
  });

  it('ignores missing active characters and unrelated keys', () => {
    const f = fixture();
    expect(f.press('p').handled).toBe(false);
    f.context.myActors = [{ ...f.actor, disabled: true }];
    for (const key of ['c', 'f', 'd', ' ']) expect(f.press(key).handled).toBe(false);
    expect(f.context.sheets.ensureSheet).not.toHaveBeenCalled();
  });

  it('activates Distance ruler without a character, and never closes already-open measure options', () => {
    const f = fixture();
    f.context.myActors = [];
    expect(f.press('r').handled).toBe(true);
    expect(f.context.view.tool).toBe('measure');
    expect(f.context.view.measureMode).toBe('distance');
    expect(f.measure.click).toHaveBeenCalledOnce();
    for (const previous of ['radius', 'cone', 'rect']) {
      f.context.view.measureMode = previous;
      f.press('R');
      expect(f.context.view.measureMode).toBe('distance');
    }
    expect(f.measure.click).toHaveBeenCalledOnce();
    expect(f.distance.click).toHaveBeenCalledTimes(4);
    expect(f.context.sheets.ensureSheet).not.toHaveBeenCalled();
  });

  it('does not activate the ruler when paused or measurements are unavailable', () => {
    const f = fixture();
    f.context.view.paused = true;
    expect(f.press('r').handled).toBe(false);
    f.context.view.paused = false;
    f.measure.disabled = true;
    expect(f.press('r').handled).toBe(false);
    f.toolButtons.clear();
    expect(f.press('r').handled).toBe(false);
    expect(f.measure.click).not.toHaveBeenCalled();
    expect(f.distance.click).not.toHaveBeenCalled();
  });

  it('centers and selects only the active character, including while paused', () => {
    const f = fixture();
    const { handled, event } = f.press(' ');
    expect(handled).toBe(true);
    expect(event.preventDefault).toHaveBeenCalledOnce();
    expect(f.context.view.focusActor).toHaveBeenCalledWith(f.actor.id);
    expect(f.closeTools).toHaveBeenCalledOnce();
    f.context.view.paused = true;
    f.press(' ');
    expect(f.context.view.focusActor).toHaveBeenCalledTimes(2);
    expect(f.context.sheets.ensureSheet).not.toHaveBeenCalled();
  });

  it('leaves tools unchanged with no token and preserves Space activation on interactive controls', () => {
    const f = fixture();
    f.context.view.focusActor.mockReturnValue(false);
    f.press(' ');
    expect(f.closeTools).not.toHaveBeenCalled();
    const { handled, event } = f.press(' ', { target: new Target(false, true) as unknown as EventTarget });
    expect(handled).toBe(false);
    expect(event.preventDefault).not.toHaveBeenCalled();
    expect(f.context.view.focusActor).toHaveBeenCalledOnce();
  });

  it('does not act if the active character changes or a dialog opens during loading', async () => {
    const f = fixture();
    f.press('c');
    f.context.myActors = [];
    await f.settle();
    expect(f.win.setOpen).not.toHaveBeenCalled();
    f.context.myActors = [f.actor];
    f.press('f');
    f.modal(true);
    await f.settle();
    expect(f.win.toggleQuickAccess).not.toHaveBeenCalled();
  });

  it('reports load failures and unavailable damage actions', async () => {
    const f = fixture();
    f.context.sheets.ensureSheet.mockRejectedValueOnce(new Error('Not connected'));
    f.press('c');
    await f.settle();
    expect(f.context.toast).toHaveBeenCalledWith('Cannot load the character sheet: Not connected');
    f.handle.bus.takeDamage.mockReturnValue(false);
    f.press('d');
    await f.settle();
    expect(f.context.toast).toHaveBeenLastCalledWith('Finish character creation and ancestry selection before taking damage.');
  });
});

describe('Escape', () => {
  it('opens Settings, also while typing, but not over a dialog or when something else took the key', () => {
    const f = fixture();
    const first = f.escape();
    expect(first.handled).toBe(true);
    expect(first.event.preventDefault).toHaveBeenCalled();
    expect(f.context.openSettings).toHaveBeenCalledOnce();
    expect(f.escape({ target: new Target(true) as never }).handled).toBe(true);
    expect(f.escape({ defaultPrevented: true }).handled).toBe(false);
    expect(f.escape({ repeat: true }).handled).toBe(false);
    f.modal(true);
    expect(f.escape().handled).toBe(false);
    expect(f.context.openSettings).toHaveBeenCalledTimes(2);
  });
});

describe('L', () => {
  it('toggles the light buttons, but not with modifiers, on repeat or over a dialog', () => {
    const f = fixture();
    vi.stubGlobal('HTMLInputElement', class {});
    const shortcuts = new PlayerShortcuts(f.context as never);
    const press = (overrides: Partial<KeyboardEvent> = {}) => {
      const event = { key: 'l', target: new Target(), preventDefault: vi.fn(), ...overrides };
      shortcuts.onKeyDown(event as never);
      return event;
    };
    expect(press().preventDefault).toHaveBeenCalled();
    press({ key: 'L' });
    expect(f.context.toggleLightButtons).toHaveBeenCalledTimes(2);
    press({ ctrlKey: true }); press({ repeat: true }); press({ defaultPrevented: true });
    f.modal(true);
    press();
    expect(f.context.toggleLightButtons).toHaveBeenCalledTimes(2);
  });
});
