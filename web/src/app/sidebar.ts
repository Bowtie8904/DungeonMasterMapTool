import { el } from '../core/dom';
import { closeButton, iconButton } from '../icons';

export type SidebarSection = 'chat' | 'actors' | 'notes' | 'files' | 'presets';

const RAIL = [['chat', 'Chat'], ['actors', 'My actors'], ['notes', 'Notes'], ['compendium', 'Compendium'], ['files', 'Files'],
  ['presets', 'Dice presets'], ['settings', 'Settings']] as const;

/** What the sidebar needs from the App shell. */
export interface SidebarHost {
  /** The stage, marked while the sidebar is open. */
  readonly stageEl: HTMLElement;
  readonly chat: { readonly panel: { readonly logEl: HTMLElement; chatScrollTop: number; setVisible(visible: boolean): void } };
  readonly notes: { open(): Promise<void> };
  /** The Files section's browser, told when the section opens or closes (closing marks new files as seen). */
  readonly handouts: { setVisible(visible: boolean): void };
  /** Opens or closes the Compendium window, which the rail lists among the sections. */
  toggleCompendium(): void;
  /** Opens or closes the Settings window (the gear at the bottom of the rail). */
  toggleSettings(): void;
}

/**
 * The right sidebar: a rail of section buttons and the panel of the open section (one at a time, or none). Chat is open
 * at the start; Files appears once the host accepted the login. The Compendium and Settings buttons open their windows.
 */
export class Sidebar {
  section: SidebarSection | null = 'chat';
  compendiumButton?: HTMLButtonElement;
  settingsButton?: HTMLButtonElement;
  private readonly panel = el('aside', { class: 'sidebar', id: 'player-sidebar' });
  private readonly sectionTitle = el('h2', {}, 'Chat');
  private readonly sections = new Map<string, HTMLElement>();
  private readonly sectionButtons = new Map<string, HTMLButtonElement>();

  constructor(private readonly host: SidebarHost) {}

  build(sections: Record<SidebarSection, HTMLElement>): HTMLElement {
    const rail = el('nav', { class: 'section-rail' });
    rail.setAttribute('aria-label', 'Sidebar sections');
    for (const [id, element] of Object.entries(sections)) this.sections.set(id, element);
    for (const [id, label] of RAIL) {
      if (id === 'compendium') {
        const button = iconButton(id, label, () => this.host.toggleCompendium());
        button.setAttribute('aria-pressed', 'false');
        this.compendiumButton = button;
        rail.append(button);
        continue;
      }
      if (id === 'settings') {
        const button = iconButton(id, 'Settings (Esc)', () => this.host.toggleSettings());
        button.setAttribute('aria-label', label);
        button.setAttribute('aria-haspopup', 'dialog');
        button.setAttribute('aria-pressed', 'false');
        this.settingsButton = button;
        rail.append(button);
        continue;
      }
      const button = iconButton(id, label, () => this.show(this.section === id ? null : id));
      button.setAttribute('aria-controls', 'player-sidebar');
      this.sectionButtons.set(id, button);
      rail.append(button);
      this.sections.get(id)!.classList.toggle('hidden', id !== 'chat');
    }
    this.sectionButtons.get('files')?.classList.add('hidden');
    this.panel.append(el('header', { class: 'panel-heading' }, this.sectionTitle,
      closeButton(() => {
        const previous = this.section; this.show(null);
        if (previous) this.sectionButtons.get(previous)?.focus();
      })), ...this.sections.values());
    this.show('chat');
    return el('div', { class: 'right-sidebar' }, rail, this.panel);
  }

  show(section: SidebarSection | null): void {
    const chat = this.host.chat.panel;
    if (this.section === 'chat' && chat.logEl.clientHeight) chat.chatScrollTop = chat.logEl.scrollTop;
    this.section = section;
    this.panel.classList.toggle('hidden', section === null);
    this.host.stageEl.classList.toggle('sidebar-open', section !== null);
    for (const [id, button] of this.sectionButtons) {
      button.setAttribute('aria-pressed', String(id === section));
      button.setAttribute('aria-expanded', String(id === section));
      this.sections.get(id)!.classList.toggle('hidden', id !== section);
      if (id === section) this.sectionTitle.textContent = button.title;
    }
    chat.setVisible(section === 'chat');
    if (section === 'notes') void this.host.notes.open();
    this.host.handouts.setVisible(section === 'files');
  }

  setChatUnread(unread: boolean): void {
    const button = this.sectionButtons.get('chat');
    button?.classList.toggle('has-unread', unread);
    button?.setAttribute('aria-label', unread ? 'Chat (new messages)' : 'Chat');
  }

  /** Marks the Files rail button while a shared file is new to the player. */
  setFilesUnread(unread: boolean): void {
    const button = this.sectionButtons.get('files');
    button?.classList.toggle('has-unread', unread);
    button?.setAttribute('aria-label', unread ? 'Files (new files)' : 'Files');
  }

  /** Shows the Files section button, once the host accepted the login. */
  showFiles(): void {
    this.sectionButtons.get('files')?.classList.remove('hidden');
  }
}
