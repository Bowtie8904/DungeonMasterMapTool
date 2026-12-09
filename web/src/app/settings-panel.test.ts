import { afterEach, expect, it, vi } from 'vitest';
import { SettingsPanel } from './settings-panel';
import { confirmDialog, noticeDialog } from '../dialogs';
import { CHAT_FILTER_KINDS } from '../chat-filter';
import { installFakeDom, type FakeElement } from '../test-support/fake-dom';

afterEach(() => vi.unstubAllGlobals());

function fixture(stored: Record<string, string> = {}) {
  const { body } = installFakeDom();
  const storage = { getItem: vi.fn((key: string) => stored[key] ?? null), setItem: vi.fn() };
  vi.stubGlobal('localStorage', storage);
  const host = { audio: { running: true }, chatFilterChanged: vi.fn(), settingsOpenChanged: vi.fn(), tray: {},
    presetPanel: { element: document.createElement('div') } };
  const panel = new SettingsPanel(host as never);
  const section = panel.element as unknown as FakeElement;
  const tabs = () => section.all().filter(node => node.getAttribute('role') === 'tab');
  const panes = () => section.all().filter(node => node.getAttribute('role') === 'tabpanel');
  const shownPane = () => panes().filter(pane => !pane.classList.contains('hidden'));
  const tab = (title: string) => tabs().find(node => node.text() === title)!;
  return { panel, section, body, storage, host, tabs, panes, shownPane, tab };
}

const listed = (node: FakeElement) => !node.classList.contains('hidden');

it('lists every section in a navigation and shows Display first', () => {
  const f = fixture();
  expect(f.tabs().filter(listed).map(node => node.text())).toEqual(['Audio', 'Display', 'Performance', 'Dice designs', 'Dice roll presets', 'Chat', 'Shortcuts']);
  expect(f.shownPane().map(pane => pane.text())).toEqual([expect.stringMatching(/^Display/)]);
  expect(f.tab('Display').getAttribute('aria-selected')).toBe('true');
  expect(f.storage.setItem).not.toHaveBeenCalled();
});

it('shows the chosen section, remembers it and opens on it again', async () => {
  const f = fixture();
  await f.tab('Chat').click();
  expect(f.shownPane().map(pane => (pane.children[0] as FakeElement).text())).toEqual(['Chat']);
  expect(f.tab('Chat').getAttribute('aria-selected')).toBe('true');
  expect(f.tab('Display').getAttribute('aria-selected')).toBe('false');
  expect(f.storage.setItem).toHaveBeenCalledWith('dmmt.settingsSection', 'chat');
  const again = fixture({ 'dmmt.settingsSection': 'chat' });
  expect(again.shownPane().map(pane => (pane.children[0] as FakeElement).text())).toEqual(['Chat']);
});

it('always offers the dice volume under Audio and the music and ambience volumes only while the host plays audio', async () => {
  const f = fixture({ 'dmmt.settingsSection': 'audio' });
  expect(f.shownPane().map(pane => (pane.children[0] as FakeElement).text())).toEqual(['Audio']);
  const pane = f.shownPane()[0];
  const slider = (label: string) => pane.all().find(node => node.getAttribute('aria-label') === label)!;
  const visible = (node: FakeElement) => { for (let n: FakeElement | null = node; n; n = n.parent) if (n.classList.contains('hidden')) return false; return true; };
  expect(visible(slider('Dice volume'))).toBe(true);
  expect(visible(slider('Music volume'))).toBe(false);
  f.panel.setAudioAvailable(true);
  expect(visible(slider('Music volume'))).toBe(true);
  slider('Dice volume').value = '0.25';
  await slider('Dice volume').dispatch('input');
  expect(f.storage.setItem).toHaveBeenCalledWith('dmmt.diceVolume', '0.25');
});

it('opens as a dialog with Log out in its footer and tells the host while it is open', () => {
  const f = fixture();
  f.panel.toggle();
  const dialog = f.body.all().find(node => node.tag === 'dialog')!;
  expect(dialog.open).toBe(true);
  expect(f.panel.isOpen).toBe(true);
  expect(f.host.settingsOpenChanged).toHaveBeenLastCalledWith(true);
  const footer = dialog.all().find(node => node.tag === 'footer')!;
  expect(footer.all().filter(node => node.tag === 'button').map(node => node.text())).toEqual(['Log out']);
  f.panel.open();
  expect(f.body.all().filter(node => node.tag === 'dialog')).toHaveLength(1);
  f.panel.toggle();
  expect(dialog.open).toBe(false);
  expect(f.panel.isOpen).toBe(false);
  expect(f.host.settingsOpenChanged).toHaveBeenLastCalledWith(false);
});

it('lists the shortcuts, Escape for Settings first', () => {
  const f = fixture();
  const pane = f.panes().find(node => (node.children[0] as FakeElement).text() === 'Shortcuts')!;
  expect(pane.all().some(node => node.tag === 'button')).toBe(false);
  const items = pane.all().filter(node => node.tag === 'li').map(node => node.text());
  expect(items[0]).toBe('Esc - Open or close Settings.');
  for (const key of ['C', 'F', 'D', 'R', 'Space', 'P', 'Arrow keys', 'Ctrl+Z / Cmd+Z', 'Delete / Backspace']) {
    expect(items.some(item => item.startsWith(`${key} -`))).toBe(true);
  }
});

it('offers see all, see mine and see none per chat message kind in groups and stores the choice', async () => {
  const f = fixture();
  const chat = f.panes().find(node => (node.children[0] as FakeElement).text() === 'Chat')!;
  const groups = chat.all().filter(node => node.tag === 'section');
  expect(groups.map(group => (group.children[0] as FakeElement).text())).toEqual(['Rolls', 'GM', 'Reports and cards', 'Prompts']);
  const selects = chat.all().filter(node => node.tag === 'select');
  expect(selects).toHaveLength(CHAT_FILTER_KINDS.length);
  const options = (select: FakeElement) => select.children.map(option => (option as FakeElement).value);
  CHAT_FILTER_KINDS.forEach((kind, index) => {
    expect(selects[index].getAttribute('aria-label')).toBe(kind.label);
    expect(options(selects[index])).toEqual(kind.mine ? ['all', 'mine', 'none'] : ['all', 'none']);
    expect(selects[index].value).toBe('all');
  });
  const party = selects[CHAT_FILTER_KINDS.findIndex(kind => kind.key === 'partyInventory')];
  party.value = 'mine';
  await party.dispatch('change');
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
