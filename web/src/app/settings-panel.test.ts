import { afterEach, expect, it, vi } from 'vitest';
import { SettingsPanel } from './settings-panel';
import { confirmDialog, noticeDialog } from '../dialogs';
import { CHAT_FILTER_KINDS } from '../chat-filter';

class Element {
  className = '';
  children: Array<Element | string> = [];
  attributes = new Map<string, string>();
  listeners = new Map<string, () => void>();
  isConnected = true;
  open = false;
  tabIndex = -1;
  focus = vi.fn();
  constructor(readonly tag: string) {}
  append(...nodes: Array<Element | string>): void { this.children.push(...nodes); }
  replaceChildren(...nodes: Array<Element | string>): void { this.children = nodes; }
  setAttribute(name: string, value: string): void { this.attributes.set(name, value); }
  addEventListener(type: string, listener: () => void): void { this.listeners.set(type, listener); }
  click(): void { this.listeners.get('click')?.(); }
  showModal(): void { this.open = true; }
  close(): void { this.open = false; this.listeners.get('close')?.(); }
  remove(): void { this.isConnected = false; }
  get lastElementChild(): Element | null { return [...this.children].reverse().find((node): node is Element => typeof node !== 'string') ?? null; }
  all(): Element[] { return [this, ...this.children.flatMap(node => typeof node === 'string' ? [] : node.all())]; }
  text(): string { return this.children.map(node => typeof node === 'string' ? node : node.text()).join(''); }
}

afterEach(() => vi.unstubAllGlobals());

/** The Audio group as the panel's field initializer builds it (the fixture skips the constructor). */
function audioFold(): Element {
  const fold = Object.assign(new Element('details'), { className: 'settings-group settings-fold' });
  const summary = new Element('summary');
  summary.append('Audio');
  fold.append(summary, new Element('div'));
  return fold;
}

function fixture() {
  const body = new Element('body');
  const documentStub = { body, activeElement: null as Element | null, createElement: (tag: string) => new Element(tag), addEventListener: vi.fn() };
  vi.stubGlobal('document', documentStub);
  vi.stubGlobal('HTMLElement', Element);
  const storage = { getItem: vi.fn(() => null), setItem: vi.fn() };
  vi.stubGlobal('localStorage', storage);
  const host = { audio: {}, chatFilterChanged: vi.fn() };
  const panel = Object.assign(Object.create(SettingsPanel.prototype) as SettingsPanel, {
    host, audioGesture: vi.fn(), updateSoundUi: vi.fn(),
    audioSection: audioFold(), volumeBox: new Element('div'),
    soundBtn: new Element('button'), soundToggle: new Element('input'),
  });
  const section = Reflect.get(SettingsPanel.prototype, 'build').call(panel) as Element;
  return { section, body, documentStub, storage, host };
}

it('collapses every settings group by default and lists the shortcuts in their own group', () => {
  const f = fixture();
  const folds = f.section.children.filter((node): node is Element => typeof node !== 'string' && node.tag === 'details');
  expect(folds.map(fold => (fold.children[0] as Element).text())).toEqual(['Shortcuts', 'Audio', 'Display', 'Performance', 'Dice', 'Chat']);
  for (const fold of folds) {
    expect(fold.className.split(' ')).toContain('settings-fold');
    expect(fold.open).toBe(false);
  }
  const shortcuts = folds[0];
  expect(shortcuts.all().some(node => node.tag === 'button')).toBe(false);
  const items = shortcuts.all().filter(node => node.tag === 'li').map(node => node.text());
  for (const key of ['C', 'F', 'D', 'R', 'Space', 'P', 'Arrow keys', 'Ctrl+Z / Cmd+Z', 'Delete / Backspace']) {
    expect(items.some(item => item.startsWith(`${key} -`))).toBe(true);
  }
  expect(shortcuts.text()).not.toContain('Escape -');
  expect(f.storage.setItem).not.toHaveBeenCalled();
});

it('offers see all, see mine and see none per chat message kind and stores the choice', () => {
  const f = fixture();
  const chat = f.section.all().find(node => node.tag === 'details' && (node.children[0] as Element).text() === 'Chat')!;
  const selects = chat.all().filter(node => node.tag === 'select');
  expect(selects).toHaveLength(CHAT_FILTER_KINDS.length);
  const options = (select: Element) => select.children.map(option => (option as Element & { value: string }).value);
  CHAT_FILTER_KINDS.forEach((kind, index) => {
    expect(selects[index].attributes.get('aria-label')).toBe(kind.label);
    expect(options(selects[index])).toEqual(kind.mine ? ['all', 'mine', 'none'] : ['all', 'none']);
    expect((selects[index] as Element & { value: string }).value).toBe('all');
  });
  const party = selects[CHAT_FILTER_KINDS.findIndex(kind => kind.key === 'partyInventory')] as Element & { value: string };
  party.value = 'mine';
  party.listeners.get('change')!();
  expect(f.storage.setItem).toHaveBeenCalledWith('dmmt.chatFilter.partyInventory', 'mine');
  expect(f.host.chatFilterChanged).toHaveBeenCalledOnce();
});

it('preserves plain-text notices and cancellable confirmation dialogs', async () => {
  const f = fixture();
  const notice = noticeDialog('Plain <text>', 'Notice');
  const dialog = f.body.all().find(node => node.tag === 'dialog')!;
  expect(dialog.all().find(node => node.tag === 'p')!.text()).toBe('Plain <text>');
  dialog.all().find(node => node.tag === 'button')!.click();
  expect(await notice).toBe(true);
  const confirmation = confirmDialog('Keep the existing behavior?', 'Confirm', 'Continue');
  const confirm = f.body.all().filter(node => node.tag === 'dialog').at(-1)!;
  const buttons = confirm.all().filter(node => node.tag === 'button');
  expect(buttons.map(node => node.text())).toEqual(['Cancel', 'Continue']);
  buttons[0].click();
  expect(await confirmation).toBe(false);
});
